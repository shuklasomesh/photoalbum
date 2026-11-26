// Edit model shared by the editor, look thumbnails and full-resolution export.
// The server stores only these ops (validated whitelist); rendering is 100% client-side and deterministic.

export type Vec3 = [number, number, number];
export type Params = {
  exposure: number; contrast: number; saturation: number; warmth: number; tint: number; highlights: number; shadows: number;
  fade: number; vignette: number; grain: number; glow: number; leak: number; sharpen: number; mono: number;
  shadowTint: Vec3; highTint: Vec3;
};
export const ZERO: Params = {
  exposure: 0, contrast: 0, saturation: 0, warmth: 0, tint: 0, highlights: 0, shadows: 0,
  fade: 0, vignette: 0, grain: 0, glow: 0, leak: 0, sharpen: 0, mono: 0, shadowTint: [0, 0, 0], highTint: [0, 0, 0],
};

export type Look = { id: string; name: string; p: Partial<Params> };
/** Film-inspired looks. Ids are stable (stored in edit history); names are display-only. */
export const LOOKS: Look[] = [
  { id: "none", name: "Original", p: {} },
  { id: "haldi", name: "Golden", p: { warmth: .45, saturation: .15, shadows: .15, glow: .2, highTint: [.07, .045, -.02] } },
  { id: "mehendi", name: "Moss", p: { tint: -.18, saturation: -.1, contrast: .2, vignette: .35, shadowTint: [-.02, .04, 0] } },
  { id: "sangeet", name: "Neon Night", p: { contrast: .3, saturation: .22, glow: .35, vignette: .3, shadowTint: [.03, -.01, .08], highTint: [.06, .02, -.02] } },
  { id: "diwali", name: "Glow", p: { warmth: .3, glow: .5, leak: .25, highlights: -.1, shadows: .1, vignette: .25 } },
  { id: "golden", name: "Sunset", p: { warmth: .35, leak: .4, highlights: -.15, glow: .25, saturation: .05 } },
  { id: "rangoli", name: "Vivid", p: { saturation: .45, contrast: .15, highlights: -.1 } },
  { id: "monsoon", name: "Rain", p: { warmth: -.3, saturation: -.25, fade: .2, contrast: -.05, shadowTint: [-.02, .01, .05] } },
  { id: "bombay", name: "Film '98", p: { fade: .45, grain: .45, warmth: .2, saturation: -.2, contrast: -.1, vignette: .3, highTint: [.05, .04, 0] } },
  { id: "chai", name: "Sepia", p: { mono: .6, warmth: .5, fade: .25 } },
  { id: "pastel", name: "Pastel", p: { fade: .35, saturation: -.1, exposure: .1, highlights: -.15, shadowTint: [.02, 0, .04] } },
  { id: "noir", name: "Noir", p: { mono: 1, contrast: .35, grain: .2, vignette: .4 } },
];

export type AdjustKey = "exposure" | "contrast" | "highlights" | "shadows" | "saturation" | "warmth" | "tint" | "fade" | "vignette" | "grain" | "glow" | "leak" | "sharpen";
export const ADJUSTMENTS: { key: AdjustKey; name: string; min: number; max: number }[] = [
  { key: "exposure", name: "Brightness", min: -1, max: 1 },
  { key: "contrast", name: "Contrast", min: -1, max: 1 },
  { key: "highlights", name: "Highlights", min: -1, max: 1 },
  { key: "shadows", name: "Shadows", min: -1, max: 1 },
  { key: "saturation", name: "Colour", min: -1, max: 1 },
  { key: "warmth", name: "Warmth", min: -1, max: 1 },
  { key: "tint", name: "Tint", min: -1, max: 1 },
  { key: "fade", name: "Fade", min: 0, max: 1 },
  { key: "glow", name: "Glow", min: 0, max: 1 },
  { key: "leak", name: "Light leak", min: 0, max: 1 },
  { key: "vignette", name: "Vignette", min: 0, max: 1 },
  { key: "grain", name: "Film grain", min: 0, max: 1 },
  { key: "sharpen", name: "Sharpen", min: 0, max: 1 },
];

export type Aspect = "free" | "1:1" | "4:5" | "3:2" | "16:9" | "9:16";
export const ASPECTS: Aspect[] = ["free", "1:1", "4:5", "3:2", "16:9", "9:16"];
export type Crop = { aspect: Aspect; zoom: number; x: number; y: number; rotate: 0 | 90 | 180 | 270; straighten: number; flip: boolean };
export const DEFAULT_CROP: Crop = { aspect: "free", zoom: 1, x: 0, y: 0, rotate: 0, straighten: 0, flip: false };

export type AiTask = "remove" | "cutout";
export type AiNode = { task: AiTask; jobId: string };
export type EditState = { ai: AiNode[]; look: { id: string; strength: number }; adjust: Partial<Record<AdjustKey, number>>; crop: Crop };
export const EMPTY: EditState = { ai: [], look: { id: "none", strength: 1 }, adjust: {}, crop: DEFAULT_CROP };

type Op =
  | { type: "ai"; task: AiTask; jobId: string }
  | { type: "filter"; id: string; strength: number }
  | { type: "adjust"; params: Partial<Record<AdjustKey, number>> }
  | ({ type: "crop" } & Crop);

const round = (n: number) => Math.round(n * 1000) / 1000;

export function toOps(s: EditState): Op[] {
  // AI nodes first: their frozen output is the base image the client-side ops render on.
  const ops: Op[] = s.ai.map((a) => ({ type: "ai" as const, task: a.task, jobId: a.jobId }));
  if (s.look.id !== "none") ops.push({ type: "filter", id: s.look.id, strength: round(s.look.strength) });
  const params = Object.fromEntries(Object.entries(s.adjust).filter(([, v]) => v !== undefined && Math.abs(v) > 0.001).map(([k, v]) => [k, round(v as number)]));
  if (Object.keys(params).length) ops.push({ type: "adjust", params });
  const c = s.crop;
  if (c.aspect !== "free" || c.zoom !== 1 || c.x !== 0 || c.y !== 0 || c.rotate !== 0 || Math.abs(c.straighten) > 0.01 || c.flip) {
    ops.push({ type: "crop", ...c, zoom: round(c.zoom), x: round(c.x), y: round(c.y), straighten: round(c.straighten) });
  }
  return ops;
}

export function fromOps(ops: unknown): EditState {
  const s: EditState = { ai: [], look: { ...EMPTY.look }, adjust: {}, crop: { ...DEFAULT_CROP } };
  if (!Array.isArray(ops)) return s;
  for (const op of ops as Op[]) {
    if (op.type === "ai") s.ai = [...s.ai, { task: op.task, jobId: op.jobId }];
    else if (op.type === "filter") s.look = { id: op.id, strength: op.strength };
    else if (op.type === "adjust") s.adjust = { ...s.adjust, ...op.params };
    else if (op.type === "crop") { const { type: _t, ...c } = op; s.crop = { ...DEFAULT_CROP, ...c }; }
  }
  return s;
}

export function resolve(look: { id: string; strength: number }, adjust: Partial<Record<AdjustKey, number>>): Params {
  const p: Params = { ...ZERO, shadowTint: [0, 0, 0], highTint: [0, 0, 0] };
  const preset = LOOKS.find((l) => l.id === look.id)?.p ?? {};
  const k = look.strength;
  for (const [key, v] of Object.entries(preset)) {
    const kk = key as keyof Params;
    if (Array.isArray(v)) (p[kk] as Vec3) = (v as Vec3).map((x) => x * k) as Vec3;
    else (p[kk] as number) += (v as number) * k;
  }
  for (const [key, v] of Object.entries(adjust)) (p[key as AdjustKey] as number) += v ?? 0;
  return p;
}

export const isEdited = (s: EditState) => toOps(s).length > 0;
