// M4 AI E2E against the REAL self-hosted worker (LaMa, BiRefNet, YuNet). Needs TOKEN, AID, SCENE (scene.jpg asset id).
const { chromium, devices } = require("playwright");
const fs = require("fs");
const BASE = process.env.BASE || "http://localhost:3000";
const { TOKEN, AID, SCENE } = process.env;
const results = [];
const check = (name, ok, detail = "") => { results.push({ ok }); console.log(`${ok ? "PASS" : "FAIL"}  ${name}${detail ? "  — " + detail : ""}`); };
const api = (path, opts = {}) => fetch(`${BASE}/api/v1${path}`, { ...opts, headers: { Authorization: `Bearer ${TOKEN}`, "content-type": "application/json", ...(opts.headers || {}) } }).then((r) => r.json());

// Paint at image coordinates (scene.jpg is 640x800) by dragging on the mask canvas.
async function paint(page, pts) {
  const box = await page.locator('[data-testid="mask-canvas"]').boundingBox();
  const at = ([x, y]) => [box.x + (x / 640) * box.width, box.y + (y / 800) * box.height];
  await page.mouse.move(...at(pts[0])); await page.mouse.down();
  for (const p of pts.slice(1)) await page.mouse.move(...at(p), { steps: 4 });
  await page.mouse.up();
}
const regionMean = (page, x0, y0, x1, y1) => page.evaluate(([x0, y0, x1, y1]) => {
  const c = document.querySelector('[data-testid="editor-canvas"]');
  const t = document.createElement("canvas"); t.width = 640; t.height = 800;
  const g = t.getContext("2d"); g.drawImage(c, 0, 0, 640, 800);
  const d = g.getImageData(x0, y0, x1 - x0, y1 - y0).data; let s = 0;
  for (let i = 0; i < d.length; i += 4) s += (d[i] + d[i + 1] + d[i + 2]) / 3;
  return s / (d.length / 4);
}, [x0, y0, x1, y1]);

(async () => {
  const browser = await chromium.launch();
  const { defaultBrowserType, ...pixel } = devices["Pixel 5"];
  const ctx = await browser.newContext({ ...pixel, acceptDownloads: true });
  await ctx.addInitScript((t) => localStorage.setItem("token", t), TOKEN);
  const page = await ctx.newPage();
  const errors = []; page.on("pageerror", (e) => errors.push(e.message));
  await api(`/albums/${AID}/assets/${SCENE}/edits/revert`, { method: "POST", body: "{}" });

  await page.goto(`${BASE}/albums/${AID}/photo/${SCENE}`);
  await page.waitForFunction(() => document.querySelectorAll(".look img").length === 12, null, { timeout: 30000 });
  const credits0 = (await api("/me/credits")).balance;
  await page.getByRole("tab", { name: "✦ AI" }).click();
  await page.getByText(`${credits0} credits`).waitFor({ timeout: 5000 });   // panel slides in after the previous one exits
  check("AI tab shows credits", true, `${credits0}`);

  // 1) Remove the dark bag in the bottom-left corner.
  await page.getByRole("button", { name: /Remove object/ }).click();
  await page.waitForTimeout(300);
  const bagBefore = await regionMean(page, 5, 770, 60, 795);
  await paint(page, [[8, 770], [40, 770], [70, 785], [20, 795], [60, 798]]);
  const t0 = Date.now();
  await page.getByRole("button", { name: "✦ Remove" }).click();
  await page.locator(".magic").waitFor({ timeout: 5000 });
  check("magic shimmer animates while AI works", true);
  await page.locator(".tag", { hasText: "OBJECT REMOVED WITH AI" }).waitFor({ timeout: 90000 });
  const aiMs = Date.now() - t0;
  await page.getByRole("tab", { name: "Looks" }).click();
  await page.waitForTimeout(800);
  const bagAfter = await regionMean(page, 5, 770, 60, 795);
  check("real LaMa removed the dark bag (region got lighter)", bagAfter > bagBefore + 25, `${bagBefore.toFixed(0)} → ${bagAfter.toFixed(0)}, ${aiMs} ms end-to-end`);
  let st = await api(`/albums/${AID}/assets/${SCENE}/edits`);
  check("AI node saved in edit graph with label", st.ai.length === 1 && st.ai[0].label === "Object removed with AI" && st.ai[0].model === "lama-onnx", JSON.stringify(st.ai.map((a) => a.label + "/" + a.model)));
  check("one credit spent", (await api("/me/credits")).balance === credits0 - 1);

  // Hold-to-compare shows the TRUE original (with the bag), not just the AI base.
  await page.locator(".stage").dispatchEvent("pointerdown");
  await page.waitForTimeout(250);
  const cmp = await regionMean(page, 5, 770, 60, 795);
  await page.locator(".stage").dispatchEvent("pointerup");
  check("compare shows the pre-AI original", Math.abs(cmp - bagBefore) < 8, `${cmp.toFixed(0)} vs ${bagBefore.toFixed(0)}`);
  await page.screenshot({ path: "/tmp/e2e/ai-removed.png" });

  // 2) Face guard: painting over the face is refused and refunded.
  await page.getByRole("tab", { name: "✦ AI" }).click();
  await page.getByRole("button", { name: /Remove object/ }).click();
  await page.waitForTimeout(300);
  await paint(page, [[320, 350], [340, 360], [330, 375]]);
  const before = (await api("/me/credits")).balance;
  await page.getByRole("button", { name: "✦ Remove" }).click();
  await page.getByText("Faces are never edited by AI", { exact: false }).waitFor({ timeout: 60000 });
  check("face guard refuses a brush on a real face", true);
  check("refused job is refunded", (await api("/me/credits")).balance === before);
  await page.getByRole("button", { name: /Cancel/ }).click();

  // 3) Undo AI is one tap.
  await page.getByRole("button", { name: /Undo AI/ }).click();
  await page.getByText("Saved", { exact: true }).waitFor({ timeout: 10000 });
  st = await api(`/albums/${AID}/assets/${SCENE}/edits`);
  check("Undo AI removes the AI node", st.ai.length === 0);

  // 4) Cut out → transparent PNG export carrying an AI label.
  await page.getByRole("button", { name: /Cut out/ }).click();
  await page.locator(".tag", { hasText: "BACKGROUND REMOVED WITH AI" }).waitFor({ timeout: 120000 });
  check("cut-out renders on a transparency checkerboard", await page.locator("canvas.view.checker").count() === 1);
  await page.screenshot({ path: "/tmp/e2e/ai-cutout.png" });
  const [dl] = await Promise.all([page.waitForEvent("download", { timeout: 60000 }), page.getByRole("button", { name: /Save copy/ }).click()]);
  await dl.saveAs("/tmp/e2e/cutout.png");
  const bytes = fs.readFileSync("/tmp/e2e/cutout.png");
  check("export is a PNG with an embedded 'AI-edited' label", bytes.slice(1, 4).toString() === "PNG" && bytes.includes(Buffer.from("AI-edited: Background removed with AI")));

  check("no uncaught page errors", errors.length === 0, errors.join(" | "));
  await browser.close();
  const failed = results.filter((r) => !r.ok).length;
  console.log(`\n${results.length - failed}/${results.length} passed`);
  process.exit(failed ? 1 : 0);
})().catch((e) => { console.error(e); process.exit(2); });
