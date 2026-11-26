// Story mode E2E: host plays the draft as a story; family gets the curated story after the host accepts.
const { chromium, devices } = require("playwright");
const fs = require("fs"), path = require("path");
const BASE = process.env.BASE || "http://localhost:3000";
const { TOKEN, DATA } = process.env;
const results = [];
const check = (name, ok, detail = "") => { results.push({ ok }); console.log(`${ok ? "PASS" : "FAIL"}  ${name}${detail ? "  — " + detail : ""}`); };
const api = async (p, opts = {}) => (await fetch(`${BASE}/api/v1${p}`, { ...opts, headers: { Authorization: `Bearer ${TOKEN}`, "content-type": "application/json", ...(opts.headers || {}) } })).json();

(async () => {
  const album = await api("/albums", { method: "POST", body: JSON.stringify({ title: "Maya turns 30", eventType: "birthday" }) });
  const dir = path.join(DATA, "smoke_album", "photos");
  const files = [...fs.readdirSync(dir).sort().map((f) => path.join(dir, f)), path.join(__dirname, "../ai-worker/tests/fixtures/scene.jpg")];
  for (const f of files) {
    const fd = new FormData(); fd.append("file", new Blob([fs.readFileSync(f)]), path.basename(f));
    await fetch(`${BASE}/api/v1/albums/${album.id}/assets`, { method: "POST", headers: { Authorization: `Bearer ${TOKEN}` }, body: fd });
  }
  const links = await api(`/albums/${album.id}/links`);
  const rt = links.find((l) => l.kind === "receive").token;
  const browser = await chromium.launch();
  const { defaultBrowserType, ...pixel } = devices["Pixel 5"];
  const ctx = await browser.newContext({ ...pixel }); await ctx.addInitScript((t) => localStorage.setItem("token", t), TOKEN);
  const page = await ctx.newPage();
  const errors = []; page.on("pageerror", (e) => errors.push(e.message));

  await page.goto(`${BASE}/albums/${album.id}/draft`);
  await page.locator(".bk-page").first().waitFor({ timeout: 120000 });
  check("chapter titles are neutral (no Hindi subtitle)", (await page.locator(".bk-hi").count()) === 0);
  await page.getByRole("button", { name: /Play as story/ }).click();
  await page.locator(".story").waitFor();
  check("story opens full screen with progress segments", (await page.locator(".story-bars i").count()) >= 2);
  await page.locator(".story-cover-cap").waitFor();
  await page.waitForTimeout(1500);
  await page.screenshot({ path: "/tmp/e2e/story-cover.png" });
  await page.waitForTimeout(2200);                                   // auto-advances from the cover to chapter 1
  await page.locator(".story-slide.story-chapter").waitFor({ timeout: 5000 });
  check("auto-advances to a chapter card", true, await page.locator(".story-slide.story-chapter h2").textContent());
  await page.waitForTimeout(900);
  await page.screenshot({ path: "/tmp/e2e/story-chapter.png" });
  await page.mouse.click(330, 400);                                  // tap right = next
  await page.locator(".story-slide.story-photo img").waitFor();
  check("tap right shows the next photo", true);
  await page.waitForTimeout(1600);
  await page.screenshot({ path: "/tmp/e2e/story-photo.png" });
  await page.mouse.move(330, 400); await page.mouse.down(); await page.waitForTimeout(600);
  check("press and hold pauses", await page.locator(".story-paused").isVisible());
  await page.mouse.up();
  await page.keyboard.press("Escape");
  check("Escape closes the story", (await page.locator(".story").count()) === 0);

  // Family: no story before acceptance; after acceptance a curated story and "save the best" default.
  const fam = await browser.newContext({ ...pixel });
  const fp = await fam.newPage();
  await fp.goto(`${BASE}/r/${rt}`); await fp.locator("h1").waitFor(); await fp.waitForTimeout(800);
  check("family sees no story before the host accepts", (await fp.locator(".story-launch").count()) === 0);
  await page.getByRole("button", { name: /accept album/ }).click();
  await page.getByText("Your album is ready").waitFor({ timeout: 10000 });
  await fp.reload();
  await fp.locator(".story-launch").waitFor({ timeout: 10000 });
  const draft = await api(`/albums/${album.id}/draft`);
  const picked = draft.draft.stats.picked;
  check("family page offers 'Watch the album'", true);
  await fp.waitForFunction(() => { const b = document.querySelector("button.btn-hero"); return b && !b.disabled; }, null, { timeout: 30000 });
  const label = await fp.locator("button.btn-hero").textContent();
  check("save button defaults to the best photos", label.includes(`Save the ${picked} best photos`), label);
  await fp.screenshot({ path: "/tmp/e2e/story-family.png" });
  await fp.locator(".story-launch").click();
  await fp.locator(".story").waitFor();
  for (let i = 0; i < picked + 10 && (await fp.locator(".story-slide.story-end").count()) === 0; i++) { await fp.keyboard.press("ArrowRight"); await fp.waitForTimeout(120); }
  check("family can watch to the end card", await fp.locator(".story-slide.story-end").isVisible());
  await fp.waitForTimeout(700);
  await fp.screenshot({ path: "/tmp/e2e/story-end.png" });
  await fp.waitForTimeout(500);
  const ev = await api(`/albums/${album.id}`);  // touch
  check("no uncaught page errors", errors.length === 0, errors.join(" | "));
  await browser.close();
  const failed = results.filter((r) => !r.ok).length;
  console.log(`\n${results.length - failed}/${results.length} passed`);
  process.exit(failed ? 1 : 0);
})().catch((e) => { console.error(e); process.exit(2); });
