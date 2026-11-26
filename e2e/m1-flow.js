// M1 browser E2E. Run: GUEST=<contribute token> RECV=<receive token> BASE=http://localhost:3000 node e2e/m1-flow.js
// NOTE: uses Chromium device EMULATION (viewport/UA/touch). This is NOT a substitute for real phones.
const { chromium, devices } = require("playwright");
const path = require("path");
const fs = require("fs");

const BASE = process.env.BASE || "http://localhost:3000";
const { GUEST, RECV } = process.env;
const FIX = path.join(__dirname, "../backend/src/test/resources/fixtures");
const files = ["sample.jpg", "sample.png", "sample.heic"].map((f) => path.join(FIX, f));
const results = [];
const check = (name, ok, detail = "") => { results.push({ name, ok, detail }); console.log(`${ok ? "PASS" : "FAIL"}  ${name}${detail ? "  — " + detail : ""}`); };

(async () => {
  const browser = await chromium.launch();
  const { defaultBrowserType, ...pixel } = devices["Pixel 5"];
  const { defaultBrowserType: _d, ...iphone } = devices["iPhone 13"];

  // ---- Guest upload (emulated Pixel 5) ----
  {
    const ctx = await browser.newContext({ ...pixel });
    const page = await ctx.newPage();
    await page.goto(`${BASE}/g/${GUEST}`);
    await page.getByRole("heading").first().waitFor();
    const input = page.locator('input[type=file]');
    check("guest: file input disabled before attestation", await input.isDisabled());
    await page.getByRole("checkbox").check();
    check("guest: file input enabled after attestation", await input.isEnabled());
    await input.setInputFiles(files);
    await page.getByText("Your photos were added", { exact: false }).waitFor({ timeout: 30000 });
    check("guest: 3 photos (jpeg, png, heic) uploaded", true);
    await page.screenshot({ path: "/tmp/e2e/guest-en.png" });
    await page.getByRole("button", { name: "हिन्दी" }).click();
    check("guest: Hindi toggle works", await page.getByText("आपको फ़ोटो जोड़ने के लिए बुलाया गया है").isVisible());
    await page.screenshot({ path: "/tmp/e2e/guest-hi.png" });
    // Re-uploading identical files must not create duplicates.
    await page.getByRole("button", { name: "English" }).click();
    await input.setInputFiles([files[0]]);
    await page.waitForTimeout(1500);
    await ctx.close();
  }

  // Wait for proxies (async) via public receive listing.
  for (let i = 0; i < 40; i++) {
    const r = await (await fetch(`${BASE}/api/v1/receive/${RECV}`)).json();
    if (r.count === 3 && r.assets.every((a) => a.thumbReady)) { check("backend: 3 assets, all proxies ready, duplicate collapsed", true); break; }
    if (i === 39) check("backend: 3 assets, all proxies ready, duplicate collapsed", false, JSON.stringify(r.assets));
    await new Promise((r) => setTimeout(r, 500));
  }

  // ---- Receive: device WITHOUT Web Share files support (falls back to zip) ----
  {
    const ctx = await browser.newContext({ ...iphone, acceptDownloads: true });
    const page = await ctx.newPage();
    await page.goto(`${BASE}/r/${RECV}`);
    const btn = page.locator("button.btn-hero");
    await btn.waitFor();
    await page.waitForFunction(() => { const b = document.querySelector("button.btn-hero"); return b && !b.disabled; }, null, { timeout: 30000 });
    await btn.click();
    check("receive(no share API): fallback message shown", await page.getByText("cannot save many photos").isVisible());
    const [dl] = await Promise.all([page.waitForEvent("download"), page.getByRole("link", { name: /Download all/ }).click()]);
    const zipPath = "/tmp/e2e/photos.zip";
    await dl.saveAs(zipPath);
    const names = require("child_process").execSync(`unzip -Z1 ${zipPath}`).toString().trim().split("\n");
    check("receive(zip fallback): zip has 3 originals", names.length === 3, names.join(","));
    await page.screenshot({ path: "/tmp/e2e/receive-fallback.png" });
    await ctx.close();
  }

  // ---- Receive: device WITH Web Share files support (stubbed: verifies OUR logic, not the OS share sheet) ----
  {
    const ctx = await browser.newContext({ ...pixel });
    await ctx.addInitScript(() => {
      window.__shared = [];
      Navigator.prototype.canShare = () => true;
      Navigator.prototype.share = function (d) { window.__shared.push((d.files || []).map((f) => ({ name: f.name, type: f.type, size: f.size }))); return Promise.resolve(); };
    });
    const page = await ctx.newPage();
    await page.goto(`${BASE}/r/${RECV}`);
    const btn = page.locator("button.btn-hero");
    await btn.waitFor();
    await page.waitForFunction(() => { const b = document.querySelector("button.btn-hero"); return b && !b.disabled; }, null, { timeout: 30000 });
    await btn.click();
    await page.getByText("Saved!", { exact: false }).waitFor();
    const shared = await page.evaluate(() => window.__shared);
    const sizes = shared[0].map((f) => f.size).sort((a, b) => a - b);
    const want = files.map((f) => fs.statSync(f).size).sort((a, b) => a - b);
    check("receive(share API): one tap shares all 3 ORIGINAL files", shared.length === 1 && JSON.stringify(sizes) === JSON.stringify(want), `shared sizes=${sizes} want=${want}`);
    const nm = shared[0].map((f) => f.name).sort();
    check("receive(share API): names are IMG_0001..3 with the real extension (jpg/png/heic)", /^IMG_0001\.(jpg|png|heic)$/.test(nm[0]) && /^IMG_0002\./.test(nm[1]) && /^IMG_0003\./.test(nm[2]) && new Set(nm.map((n) => n.split(".")[1])).size === 3, nm.join());
    check("receive(share API): completed state shown", await page.getByText("All photos saved").isVisible());
    await page.screenshot({ path: "/tmp/e2e/receive-share.png" });
    await ctx.close();
  }

  // ---- Bad link ----
  {
    const ctx = await browser.newContext({ ...pixel });
    const page = await ctx.newPage();
    await page.goto(`${BASE}/g/${GUEST.slice(0, -1)}0`);
    await page.getByText("not available any more").waitFor({ timeout: 10000 }).then(() => check("bad token: friendly message", true), () => check("bad token: friendly message", false));
    await ctx.close();
  }

  await browser.close();
  const failed = results.filter((r) => !r.ok).length;
  console.log(`\n${results.length - failed}/${results.length} passed`);
  process.exit(failed ? 1 : 0);
})().catch((e) => { console.error(e); process.exit(2); });
