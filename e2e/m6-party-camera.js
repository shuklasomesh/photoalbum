// Party Camera E2E with Chromium's fake camera. Needs TOKEN (owner session).
const { chromium, devices } = require("playwright");
const BASE = process.env.BASE || "http://localhost:3000";
const { TOKEN } = process.env;
const results = [];
const check = (name, ok, detail = "") => { results.push({ ok }); console.log(`${ok ? "PASS" : "FAIL"}  ${name}${detail ? "  — " + detail : ""}`); };
const api = async (p, opts = {}) => (await fetch(`${BASE}/api/v1${p}`, { ...opts, headers: { Authorization: `Bearer ${TOKEN}`, "content-type": "application/json", ...(opts.headers || {}) } })).json();

(async () => {
  const album = await api("/albums", { method: "POST", body: JSON.stringify({ title: "Sangeet night", eventType: "wedding" }) });
  const links = await api(`/albums/${album.id}/links`);
  const ct = links.find((l) => l.kind === "contribute").token, rt = links.find((l) => l.kind === "receive").token;
  const browser = await chromium.launch({ args: ["--use-fake-ui-for-media-stream", "--use-fake-device-for-media-stream"] });
  const { defaultBrowserType, ...pixel } = devices["Pixel 5"];
  const ctx = await browser.newContext({ ...pixel, permissions: ["camera"] });
  const page = await ctx.newPage();
  const errors = []; page.on("pageerror", (e) => errors.push(e.message));

  await page.goto(`${BASE}/g/${ct}`);
  const camBtn = page.getByRole("button", { name: "Open the party camera" });
  await camBtn.waitFor();
  check("camera button locked until consent is ticked", await camBtn.isDisabled());
  await page.getByRole("checkbox").check();
  await camBtn.click();
  await page.waitForFunction(() => { const v = document.querySelector(".pcam video"); return v && v.videoWidth > 0; }, null, { timeout: 15000 });
  check("camera opens (fake device) and the counter starts at 27", (await page.getByTestId("shots-left").textContent()) === "27");
  for (let i = 0; i < 3; i++) { await page.getByRole("button", { name: "Take photo" }).click(); await page.waitForTimeout(700); }
  await page.waitForFunction(() => document.querySelector('[data-testid="shots-left"]').textContent === "24", null, { timeout: 15000 });
  check("3 shots taken, counter shows 24", true);
  await page.screenshot({ path: "/tmp/e2e/pcam-camera.png" });
  await page.getByRole("button", { name: "Close" }).click();
  await page.getByText("3 of 27 shots taken").waitFor({ timeout: 15000 });
  check("guest page shows the roll status", true);
  await page.screenshot({ path: "/tmp/e2e/pcam-guest.png" });

  const fam = await (await fetch(`${BASE}/api/v1/receive/${rt}`)).json();
  check("family cannot see shots before they develop", fam.count === 0);
  const hostAssets = await api(`/albums/${album.id}/assets`);
  check("host sees the shots immediately (camera badge source)", hostAssets.length === 3 && hostAssets.every((a) => a.source === "camera"));

  await page.getByRole("link", { name: /My roll/ }).click();
  await page.getByTestId("countdown").waitFor();
  const cd = await page.getByTestId("countdown").textContent();
  check("roll page shows a live countdown while developing", /^\d\d:\d\d:\d\d$/.test(cd), cd);
  await page.screenshot({ path: "/tmp/e2e/pcam-developing.png" });

  await api(`/albums/${album.id}/camera/reveal`, { method: "POST", body: JSON.stringify({ at: "now" }) });
  for (let i = 0; i < 60; i++) { const a = await api(`/albums/${album.id}/assets`); if (a.every((x) => x.proxyStatus === "ready")) break; await new Promise((r) => setTimeout(r, 300)); }
  await page.reload();
  await page.locator(".print img").first().waitFor({ timeout: 15000 });
  check("after the host develops, the prints appear", await page.locator(".print").count() === 3);
  await page.waitForTimeout(3200);
  await page.screenshot({ path: "/tmp/e2e/pcam-developed.png" });

  // The film look and the orange date stamp are really in the saved photo (bottom-right corner).
  const href = await page.locator(".print").first().getAttribute("href");
  const stamp = await page.evaluate(async (u) => {
    const im = new Image(); im.src = u; await im.decode();
    const c = document.createElement("canvas"); c.width = im.naturalWidth; c.height = im.naturalHeight;
    const g = c.getContext("2d"); g.drawImage(im, 0, 0);
    const d = g.getImageData(Math.floor(c.width * 0.6), Math.floor(c.height * 0.85), Math.floor(c.width * 0.4), Math.floor(c.height * 0.15)).data;
    let orange = 0; for (let i = 0; i < d.length; i += 4) if (d[i] > 200 && d[i + 1] > 100 && d[i + 1] < 200 && d[i + 2] < 120) orange++;
    return orange;
  }, href);
  check("saved photo carries the orange film date stamp", stamp > 50, `${stamp} orange px`);
  const fam2 = await (await fetch(`${BASE}/api/v1/receive/${rt}`)).json();
  check("family sees the shots once developed", fam2.count === 3);
  check("no uncaught page errors", errors.length === 0, errors.join(" | "));

  // Host view of the album with the Party Camera card.
  const host = await browser.newContext({ ...pixel }); await host.addInitScript((t) => localStorage.setItem("token", t), TOKEN);
  const hp = await host.newPage(); await hp.goto(`${BASE}/albums/${album.id}`); await hp.getByText("Party Camera").waitFor(); await hp.waitForTimeout(1500);
  await hp.screenshot({ path: "/tmp/e2e/pcam-host.png" });
  await browser.close();
  const failed = results.filter((r) => !r.ok).length;
  console.log(`\n${results.length - failed}/${results.length} passed`);
  process.exit(failed ? 1 : 0);
})().catch((e) => { console.error(e); process.exit(2); });
