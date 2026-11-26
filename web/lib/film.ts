// Disposable-film look, baked into Party Camera shots at capture time (like a real film camera).
// Pure pixel math with lookup tables: no library, ~2M px in tens of ms on a laptop.

function xorshift(seed: number) {
  let s = seed >>> 0 || 1;
  return () => { s ^= s << 13; s ^= s >>> 17; s ^= s << 5; return ((s >>> 0) % 10000) / 10000; };
}

const clamp = (v: number) => (v < 0 ? 0 : v > 255 ? 255 : v);

/** Warm highlights, lifted blacks, gentle S-curve: per-channel lookup tables. */
function curves() {
  const r = new Uint8ClampedArray(256), g = new Uint8ClampedArray(256), b = new Uint8ClampedArray(256);
  for (let i = 0; i < 256; i++) {
    const x = i / 255;
    const s = x < 0.5 ? 2 * x * x : 1 - 2 * (1 - x) * (1 - x);       // S-curve
    const c = 0.72 * s + 0.28 * x;                                    // soften it
    const lifted = 0.07 + 0.9 * c;                                    // faded blacks, slightly dim whites
    r[i] = clamp(255 * Math.min(1, lifted * 1.06 + 0.015));
    g[i] = clamp(255 * Math.min(1, lifted * 1.0 + 0.005));
    b[i] = clamp(255 * Math.min(1, lifted * 0.86 + 0.03));
  }
  return { r, g, b };
}
const LUT = curves();

export function developFilm(ctx: CanvasRenderingContext2D, w: number, h: number, seed = Date.now()) {
  const rnd = xorshift(seed);
  const img = ctx.getImageData(0, 0, w, h);
  const d = img.data;
  const cx = w / 2, cy = h / 2, maxD = Math.hypot(cx, cy);
  const leakSide = rnd() < 0.5 ? 0 : 1;                 // light leak from the left or the right edge
  const leakY = 0.2 + rnd() * 0.6, leakStrength = 0.35 + rnd() * 0.35;
  const grain = 18;
  for (let y = 0; y < h; y++) {
    const dy = (y - cy) / maxD;
    for (let x = 0; x < w; x++) {
      const i = (y * w + x) * 4;
      let r = LUT.r[d[i]], g = LUT.g[d[i + 1]], b = LUT.b[d[i + 2]];
      const dx = (x - cx) / maxD;
      const vig = 1 - Math.min(1, Math.max(0, (dx * dx + dy * dy) * 1.25 - 0.18)) * 0.55;
      const n = (rnd() - 0.5) * grain;
      const ex = leakSide === 0 ? x / w : 1 - x / w;
      const ey = Math.abs(y / h - leakY);
      const leak = Math.max(0, 1 - ex * 3.2 - ey * 1.4) * leakStrength;
      r = r * vig + n + leak * 255;
      g = g * vig + n + leak * 120;
      b = b * vig + n + leak * 30;
      d[i] = clamp(r); d[i + 1] = clamp(g); d[i + 2] = clamp(b);
    }
  }
  ctx.putImageData(img, 0, 0);
  // The classic orange LCD date stamp, bottom-right.
  const now = new Date();
  const stamp = `'${String(now.getFullYear()).slice(2)}  ${String(now.getMonth() + 1).padStart(2, " ")}  ${String(now.getDate()).padStart(2, " ")}`;
  const size = Math.round(Math.min(w, h) * 0.045);
  ctx.font = `bold ${size}px "Courier New", ui-monospace, monospace`;
  ctx.textAlign = "right";
  ctx.textBaseline = "bottom";
  ctx.shadowColor = "rgba(255, 120, 20, 0.9)";
  ctx.shadowBlur = size * 0.4;
  ctx.fillStyle = "#ff9a3c";
  ctx.fillText(stamp, w - size * 1.2, h - size * 0.9);
  ctx.shadowBlur = 0;
}
