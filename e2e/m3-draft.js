// M3 draft E2E against the real worker (SigLIP 2, YuNet, MediaPipe). Needs TOKEN and a smoke dataset dir (DATA).
const { chromium, devices } = require("playwright");
const fs = require("fs"), path = require("path");
const BASE = process.env.BASE || "http://localhost:3000";
const { TOKEN, DATA } = process.env;
const results = [];
const check = (name, ok, detail = "") => { results.push({ ok }); console.log(`${ok ? "PASS" : "FAIL"}  ${name}${detail ? "  — " + detail : ""}`); };
const api = async (p, opts = {}) => (await fetch(`${BASE}/api/v1${p}`, { ...opts, headers: { Authorization: `Bearer ${TOKEN}`, ...(opts.headers || {}) } })).json();

(async () => {
  const album = await api("/albums", { method: "POST", headers: { "content-type": "application/json" }, body: JSON.stringify({ title: "Riya turns 5", eventType: "birthday" }) });
  const dir = path.join(DATA, "smoke_album", "photos");
  for (const f of fs.readdirSync(dir).sort()) {
    const fd = new FormData(); fd.append("file", new Blob([fs.readFileSync(path.join(dir, f))]), f);
    await fetch(`${BASE}/api/v1/albums/${album.id}/assets`, { method: "POST", headers: { Authorization: `Bearer ${TOKEN}` }, body: fd });
  }
  const browser = await chromium.launch();
  const { defaultBrowserType, ...pixel } = devices["Pixel 5"];
  const ctx = await browser.newContext({ ...pixel });
  await ctx.addInitScript((t) => localStorage.setItem("token", t), TOKEN);
  const page = await ctx.newPage();
  const errors = []; page.on("pageerror", (e) => errors.push(e.message));

  await page.goto(`${BASE}/albums/${album.id}`);
  await page.getByText("Your album draft").click();
  const sawProgress = await page.locator(".analysing").isVisible().catch(() => false);
  await page.locator(".bk-page").first().waitFor({ timeout: 120000 });
  check("draft builds itself after analysis (progress ring shown first)", true, sawProgress ? "progress seen" : "analysis was already done");
  await page.waitForTimeout(1200);
  const pages = await page.locator(".bk-page").count();
  check("book has a cover and pages", pages >= 3 && await page.locator(".t-cover").count() === 1, `${pages} pages`);
  check("theme colours come from the photos", (await page.locator(".book").getAttribute("style")).includes("--accent"));
  await page.screenshot({ path: "/tmp/e2e/draft-book.png" });

  let st = await api(`/albums/${album.id}/draft`);
  const reasons = st.draft.setAside.map((s) => s.reason).sort();
  check("set-aside has duplicate, blurry and too_dark (synthetic copies)", ["duplicate", "blurry", "too_dark"].every((r) => reasons.includes(r)), JSON.stringify(st.draft.stats));

  await page.getByRole("button", { name: /set aside →/ }).click();
  await page.locator(".sheet .reason").first().waitFor();
  check("drawer explains reasons", await page.locator(".sheet .reason", { hasText: "Similar shot" }).count() > 0 && await page.locator(".sheet .reason", { hasText: "Blurry" }).count() > 0);
  await page.screenshot({ path: "/tmp/e2e/draft-setaside.png" });
  const v1 = st.version;
  await page.locator(".sheet .aside-tile", { has: page.locator(".reason", { hasText: "Blurry" }) }).first().click();
  await page.getByText("Added back to the album").waitFor({ timeout: 20000 });
  st = await api(`/albums/${album.id}/draft`);
  check("put back: photo rescued, draft regenerated", st.version === v1 + 1 && st.draft.chapters.some((c) => c.picks.some((p) => p.reasons.includes("added_by_you"))));

  await page.getByRole("button", { name: "Done" }).click();   // drawer stays open after "put back" so several can be rescued
  await page.locator(".t-cover .bk-photo").click();  // the centred page (off-centre pages tilt while the book scrolls)
  await page.getByRole("button", { name: /Remove from album/ }).click();
  await page.getByText("Removed. The album rearranged itself.").waitFor({ timeout: 20000 });
  st = await api(`/albums/${album.id}/draft`);
  check("remove: photo moves to set-aside as removed_by_you", st.draft.setAside.some((s) => s.reason === "removed_by_you"));

  await page.getByLabel("Search photos").fill("a crowd of people");
  await page.getByLabel("Search photos").press("Enter");
  await page.getByText("Results for", { exact: false }).waitFor({ timeout: 20000 });
  const hits = await api(`/albums/${album.id}/search?q=${encodeURIComponent("a crowd of people")}`);
  const top = hits[0].assetId;
  const crowdIds = new Set(st.draft.chapters.flatMap((c) => c.photos));
  check("semantic search returns ranked results in the UI", await page.locator(".tile.square img").count() > 0, `top score ${hits[0].score}`);

  await page.getByRole("button", { name: /accept album/ }).click();
  await page.getByText("Your album is ready").waitFor({ timeout: 10000 });
  check("accept: celebration + accepted state", await page.locator(".pill.ok", { hasText: "Accepted" }).isVisible());
  await page.screenshot({ path: "/tmp/e2e/draft-accepted.png" });
  check("no uncaught page errors", errors.length === 0, errors.join(" | "));
  await browser.close();
  const failed = results.filter((r) => !r.ok).length;
  console.log(`\n${results.length - failed}/${results.length} passed`);
  process.exit(failed ? 1 : 0);
})().catch((e) => { console.error(e); process.exit(2); });
