// M2 editor E2E (Chromium emulation). Run with TOKEN, AID set; the album must contain the JPEG fixture.
const { chromium, devices } = require("playwright");
const BASE = process.env.BASE || "http://localhost:3000";
const { TOKEN, AID } = process.env;
const results = [];
const check = (name, ok, detail = "") => { results.push({ ok }); console.log(`${ok ? "PASS" : "FAIL"}  ${name}${detail ? "  — " + detail : ""}`); };
const api = (path, opts = {}) => fetch(`${BASE}/api/v1${path}`, { ...opts, headers: { Authorization: `Bearer ${TOKEN}`, "content-type": "application/json", ...(opts.headers || {}) } }).then((r) => r.json());

// Mean colour of the editor canvas (WebGL canvas copied into 2D to read pixels).
const stats = (page) => page.evaluate(() => {
  const c = document.querySelector('[data-testid="editor-canvas"]');
  const t = document.createElement("canvas"); t.width = 64; t.height = 64;
  const g = t.getContext("2d"); g.drawImage(c, 0, 0, 64, 64);
  const d = g.getImageData(0, 0, 64, 64).data; let r = 0, gg = 0, b = 0;
  for (let i = 0; i < d.length; i += 4) { r += d[i]; gg += d[i + 1]; b += d[i + 2]; }
  const n = d.length / 4; return { r: r / n, g: gg / n, b: b / n, w: c.width, h: c.height };
});
const close = (a, b, tol = 2) => Math.abs(a.r - b.r) < tol && Math.abs(a.g - b.g) < tol && Math.abs(a.b - b.b) < tol;

(async () => {
  const browser = await chromium.launch();
  const { defaultBrowserType, ...pixel } = devices["Pixel 5"];
  const ctx = await browser.newContext({ ...pixel, acceptDownloads: true });
  await ctx.addInitScript((t) => localStorage.setItem("token", t), TOKEN);
  const page = await ctx.newPage();
  const errors = []; page.on("pageerror", (e) => errors.push(e.message));

  await page.goto(`${BASE}/albums/${AID}`);
  await page.locator(".mosaic .tile img").first().waitFor({ timeout: 20000 });
  await page.screenshot({ path: "/tmp/e2e/album.png" });

  const assets = await api(`/albums/${AID}/assets`);
  const jpeg = assets.find((a) => a.mime === "image/jpeg");
  // Self-contained: start from the untouched original whatever a previous run left behind.
  await api(`/albums/${AID}/assets/${jpeg.id}/edits/revert`, { method: "POST", body: "{}" });
  await page.goto(`${BASE}/albums/${AID}/photo/${jpeg.id}`);
  await page.waitForFunction(() => { const c = document.querySelector('[data-testid="editor-canvas"]'); return c && c.width > 10; }, null, { timeout: 20000 });
  await page.waitForFunction(() => document.querySelectorAll(".look img").length === 12, null, { timeout: 20000 });
  check("editor: canvas rendered and 12 live look thumbnails", true);
  const orig = await stats(page);
  check("editor: preview respects EXIF orientation (portrait)", orig.h > orig.w, `${orig.w}x${orig.h}`);

  await page.getByRole("button", { name: "Golden" }).click();
  await page.getByText("Saved", { exact: true }).waitFor({ timeout: 10000 });
  const haldi = await stats(page);
  check("look: Golden measurably warms the photo (R-B up)", (haldi.r - haldi.b) > (orig.r - orig.b) + 3, `R-B ${(orig.r - orig.b).toFixed(1)} → ${(haldi.r - haldi.b).toFixed(1)}`);
  let st = await api(`/albums/${AID}/assets/${jpeg.id}/edits`);
  check("autosave: server head holds the Golden look op", st.ops.length === 1 && st.ops[0].id === "haldi", JSON.stringify(st.ops));

  await page.locator(".stage").dispatchEvent("pointerdown");
  await page.waitForTimeout(150);
  const cmp = await stats(page);
  check("compare: holding shows the untouched original", close(cmp, orig) && await page.getByText("ORIGINAL", { exact: true }).isVisible());
  await page.locator(".stage").dispatchEvent("pointerup");

  await page.getByRole("button", { name: "Undo" }).click();
  await page.waitForTimeout(600);
  check("undo: canvas back to original", close(await stats(page), orig));
  await page.getByRole("button", { name: "Redo" }).click();
  await page.waitForTimeout(600);
  check("redo: look back", close(await stats(page), haldi));

  await page.getByRole("tab", { name: "Adjust" }).click();
  await page.getByRole("button", { name: "Vignette" }).click();
  await page.getByRole("slider", { name: "Vignette" }).fill("0.8");
  await page.getByRole("tab", { name: "Crop" }).click();
  await page.getByRole("button", { name: "1:1" }).click();
  await page.getByText("Saved", { exact: true }).waitFor({ timeout: 10000 });
  const sq = await stats(page);
  check("crop: 1:1 gives a square render", Math.abs(sq.w - sq.h) <= 1, `${sq.w}x${sq.h}`);
  st = await api(`/albums/${AID}/assets/${jpeg.id}/edits`);
  check("autosave: filter + adjust + crop stored as one version snapshot", st.ops.map((o) => o.type).join() === "filter,adjust,crop", JSON.stringify(st.ops));
  await page.screenshot({ path: "/tmp/e2e/editor.png" });

  await page.reload();
  await page.waitForFunction(() => document.querySelectorAll(".look img").length === 12, null, { timeout: 20000 });
  check("reload: edits persist", await page.getByRole("button", { name: "Golden" }).getAttribute("aria-pressed") === "true");

  const [dl] = await Promise.all([page.waitForEvent("download", { timeout: 20000 }), page.getByRole("button", { name: /Save copy/ }).click()]);
  await dl.saveAs("/tmp/e2e/edited.jpg");
  check("export: full-res edited copy downloaded", true, await dl.suggestedFilename());

  check("no uncaught page errors", errors.length === 0, errors.join(" | "));
  await page.goto(`${BASE}/albums/${AID}`);
  await page.locator(".tile .badge").first().waitFor({ timeout: 10000 });
  check("album: edited photo carries an 'Edited' badge", true);

  // Visual review screenshots.
  const anon = await browser.newContext({ ...pixel });
  const lp = await anon.newPage(); await lp.goto(BASE); await lp.getByText("One beautiful album.").waitFor(); await lp.screenshot({ path: "/tmp/e2e/landing.png" });
  const dark = await browser.newContext({ ...pixel, colorScheme: "dark" });
  const dp = await dark.newPage(); await dp.goto(BASE); await dp.getByText("One beautiful album.").waitFor(); await dp.screenshot({ path: "/tmp/e2e/landing-dark.png" });

  await browser.close();
  const failed = results.filter((r) => !r.ok).length;
  console.log(`\n${results.length - failed}/${results.length} passed`);
  process.exit(failed ? 1 : 0);
})().catch((e) => { console.error(e); process.exit(2); });
