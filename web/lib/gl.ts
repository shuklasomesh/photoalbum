// Single-pass WebGL1 renderer (WebGL1 for old/cheap Android GPUs). No dependencies.
import type { Crop, Params } from "./looks";

const VERT = `attribute vec2 a; varying vec2 v_uv;
void main(){ v_uv = vec2(a.x * 0.5 + 0.5, 0.5 - a.y * 0.5); gl_Position = vec4(a, 0.0, 1.0); }`;

const FRAG = (precision: string) => `precision ${precision} float;
varying vec2 v_uv;
uniform sampler2D u_img;
uniform vec2 u_A, u_B, u_C, u_px, u_out;
uniform float u_bypass, u_aspect, u_srcAspect;
uniform float u_exposure, u_contrast, u_saturation, u_warmth, u_tint, u_highlights, u_shadows;
uniform float u_fade, u_vignette, u_grain, u_glow, u_leak, u_sharpen, u_mono;
uniform vec3 u_shadowTint, u_highTint;
float luma(vec3 c){ return dot(c, vec3(0.2126, 0.7152, 0.0722)); }
float hash(vec2 p){ p = fract(p * vec2(123.34, 456.21)); p += dot(p, p + 45.32); return fract(p.x * p.y); }
void main(){
  vec2 t = u_A + v_uv.x * u_B + v_uv.y * u_C;
  if (t.x < 0.0 || t.y < 0.0 || t.x > 1.0 || t.y > 1.0) { gl_FragColor = vec4(0.0, 0.0, 0.0, 1.0); return; }
  vec4 src = texture2D(u_img, t);
  vec3 c = src.rgb;
  if (u_bypass > 0.5) { gl_FragColor = src; return; }
  if (u_sharpen > 0.0) {
    vec3 b = (texture2D(u_img, t + vec2(u_px.x, 0.0)).rgb + texture2D(u_img, t - vec2(u_px.x, 0.0)).rgb
            + texture2D(u_img, t + vec2(0.0, u_px.y)).rgb + texture2D(u_img, t - vec2(0.0, u_px.y)).rgb) * 0.25;
    c += (c - b) * u_sharpen * 1.5;
  }
  vec3 g = vec3(0.0);
  if (u_glow > 0.0) {
    for (int i = 0; i < 8; i++) { float a = float(i) * 0.785398; g += texture2D(u_img, t + vec2(cos(a), sin(a) * u_srcAspect) * 0.006).rgb; }
    g /= 8.0;
  }
  float ex = exp2(u_exposure);
  c *= ex;
  c *= vec3(1.0 + u_warmth * 0.12 + u_tint * 0.04, 1.0 - u_tint * 0.08, 1.0 - u_warmth * 0.12 + u_tint * 0.04);
  float l = luma(c);
  c += u_shadows * 0.25 * (1.0 - smoothstep(0.0, 0.55, l));
  c += u_highlights * 0.25 * smoothstep(0.45, 1.0, l);
  c = (c - 0.5) * (1.0 + u_contrast * 0.8) + 0.5;
  l = luma(c);
  c = mix(vec3(l), c, 1.0 + u_saturation);
  c += u_shadowTint * (1.0 - l) + u_highTint * l;
  c = mix(c, vec3(luma(c)), u_mono);
  c = c * (1.0 - u_fade * 0.22) + u_fade * 0.1;
  if (u_glow > 0.0) c += max(g * ex - 0.55, 0.0) * u_glow * 1.6;
  float lk = smoothstep(1.1, 0.0, distance(v_uv * vec2(u_aspect, 1.0), vec2(-0.05, 0.05))) * u_leak;
  c = 1.0 - (1.0 - c) * (1.0 - lk * vec3(1.0, 0.5, 0.2));
  vec2 q = v_uv - 0.5; q.x *= u_aspect;
  float vd = length(q) / length(vec2(u_aspect * 0.5, 0.5));
  c *= 1.0 - u_vignette * 0.75 * smoothstep(0.45, 1.0, vd);
  if (u_grain > 0.0) { vec2 cell = floor(v_uv * u_out / max(1.0, u_out.x / 1200.0)); c += (hash(cell) - 0.5) * u_grain * 0.16; }
  gl_FragColor = vec4(clamp(c, 0.0, 1.0), src.a); // alpha survives (AI cutouts)
}`;

export type Geometry = { outW: number; outH: number; map: (u: number, v: number) => [number, number] };

/** Crop/rotate/straighten/flip/pan as one affine map from output uv to source pixel coordinates. */
export function geometry(srcW: number, srcH: number, crop: Crop): Geometry {
  const rot = crop.rotate;
  const [rw, rh] = rot % 180 === 0 ? [srcW, srcH] : [srcH, srcW];
  const A = crop.aspect === "free" ? rw / rh : (() => { const [a, b] = crop.aspect.split(":").map(Number); return a / b; })();
  let ow: number, oh: number;
  if (rw / rh > A) { oh = rh; ow = rh * A; } else { ow = rw; oh = rw / A; }
  const th = (crop.straighten * Math.PI) / 180, cs = Math.abs(Math.cos(th)), sn = Math.abs(Math.sin(th));
  const cover = Math.max(1, (ow * cs + oh * sn) / rw, (ow * sn + oh * cs) / rh);
  const vw = ow / (cover * crop.zoom), vh = oh / (cover * crop.zoom);
  const bw = vw * cs + vh * sn, bh = vw * sn + vh * cs;
  const cx = rw / 2 + crop.x * Math.max(0, (rw - bw) / 2), cy = rh / 2 + crop.y * Math.max(0, (rh - bh) / 2);
  const c = Math.cos(th), s = Math.sin(th);
  const map = (u0: number, v: number): [number, number] => {
    const u = crop.flip ? 1 - u0 : u0;
    const dx = (u - 0.5) * vw, dy = (v - 0.5) * vh;
    const X = cx + dx * c - dy * s, Y = cy + dx * s + dy * c;
    switch (rot) {
      case 90: return [Y, srcH - X];
      case 180: return [srcW - X, srcH - Y];
      case 270: return [srcW - Y, X];
      default: return [X, Y];
    }
  };
  return { outW: vw, outH: vh, map };
}

export class Renderer {
  readonly gl: WebGLRenderingContext;
  private prog: WebGLProgram;
  private tex: WebGLTexture;
  private loc: Record<string, WebGLUniformLocation | null> = {};
  srcW = 1; srcH = 1;
  readonly maxTexture: number;

  constructor(readonly canvas: HTMLCanvasElement) {
    const gl = canvas.getContext("webgl", { preserveDrawingBuffer: true, premultipliedAlpha: false, antialias: false });
    if (!gl) throw new Error("WebGL is not available on this device");
    this.gl = gl;
    this.maxTexture = Math.min(gl.getParameter(gl.MAX_TEXTURE_SIZE) as number, 8192);
    const hp = gl.getShaderPrecisionFormat(gl.FRAGMENT_SHADER, gl.HIGH_FLOAT);
    const precision = hp && hp.precision > 0 ? "highp" : "mediump";
    const sh = (type: number, src: string) => {
      const s = gl.createShader(type)!;
      gl.shaderSource(s, src); gl.compileShader(s);
      if (!gl.getShaderParameter(s, gl.COMPILE_STATUS)) throw new Error(gl.getShaderInfoLog(s) ?? "shader error");
      return s;
    };
    const p = gl.createProgram()!;
    gl.attachShader(p, sh(gl.VERTEX_SHADER, VERT)); gl.attachShader(p, sh(gl.FRAGMENT_SHADER, FRAG(precision)));
    gl.linkProgram(p);
    if (!gl.getProgramParameter(p, gl.LINK_STATUS)) throw new Error(gl.getProgramInfoLog(p) ?? "link error");
    this.prog = p;
    gl.useProgram(p);
    const buf = gl.createBuffer();
    gl.bindBuffer(gl.ARRAY_BUFFER, buf);
    gl.bufferData(gl.ARRAY_BUFFER, new Float32Array([-1, -1, 1, -1, -1, 1, 1, 1]), gl.STATIC_DRAW);
    const a = gl.getAttribLocation(p, "a");
    gl.enableVertexAttribArray(a); gl.vertexAttribPointer(a, 2, gl.FLOAT, false, 0, 0);
    this.tex = gl.createTexture()!;
    gl.bindTexture(gl.TEXTURE_2D, this.tex);
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_S, gl.CLAMP_TO_EDGE);
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_T, gl.CLAMP_TO_EDGE);
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, gl.LINEAR);
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MAG_FILTER, gl.LINEAR);
    for (const n of ["u_img", "u_A", "u_B", "u_C", "u_px", "u_out", "u_bypass", "u_aspect", "u_srcAspect", "u_exposure", "u_contrast", "u_saturation",
      "u_warmth", "u_tint", "u_highlights", "u_shadows", "u_fade", "u_vignette", "u_grain", "u_glow", "u_leak", "u_sharpen", "u_mono", "u_shadowTint", "u_highTint"]) {
      this.loc[n] = gl.getUniformLocation(p, n);
    }
  }

  /** Uploads an image, downscaling first if it exceeds the GPU's texture limit (cheap phones: often 4096). */
  setImage(src: ImageBitmap | HTMLImageElement | HTMLCanvasElement, w: number, h: number) {
    let source: TexImageSource = src;
    const scale = Math.min(1, this.maxTexture / Math.max(w, h));
    if (scale < 1) {
      const c = document.createElement("canvas");
      c.width = Math.round(w * scale); c.height = Math.round(h * scale);
      c.getContext("2d")!.drawImage(src, 0, 0, c.width, c.height);
      source = c; w = c.width; h = c.height;
    }
    const gl = this.gl;
    gl.bindTexture(gl.TEXTURE_2D, this.tex);
    gl.pixelStorei(gl.UNPACK_FLIP_Y_WEBGL, false);
    gl.pixelStorei(gl.UNPACK_PREMULTIPLY_ALPHA_WEBGL, false);
    gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA, gl.RGBA, gl.UNSIGNED_BYTE, source);
    this.srcW = w; this.srcH = h;
  }

  /** Renders at an explicit size, or at a size fitting maxDim while keeping the crop aspect. */
  render(p: Params, crop: Crop, opts: { maxDim?: number; width?: number; height?: number; bypass?: boolean } = {}) {
    const g = geometry(this.srcW, this.srcH, opts.bypass ? { ...crop, aspect: "free", zoom: 1, x: 0, y: 0, straighten: 0 } : crop);
    let W = opts.width, H = opts.height;
    if (!W || !H) {
      const k = Math.min(1, (opts.maxDim ?? 2048) / Math.max(g.outW, g.outH));
      W = Math.max(1, Math.round(g.outW * k)); H = Math.max(1, Math.round(g.outH * k));
    }
    const gl = this.gl, L = this.loc;
    if (this.canvas.width !== W) this.canvas.width = W;
    if (this.canvas.height !== H) this.canvas.height = H;
    gl.viewport(0, 0, W, H);
    gl.clearColor(0, 0, 0, 0); gl.clear(gl.COLOR_BUFFER_BIT);
    gl.useProgram(this.prog);
    const [ax, ay] = g.map(0, 0), [bx, by] = g.map(1, 0), [cx, cy] = g.map(0, 1);
    const sw = this.srcW, shh = this.srcH;
    gl.uniform2f(L.u_A, ax / sw, ay / shh);
    gl.uniform2f(L.u_B, (bx - ax) / sw, (by - ay) / shh);
    gl.uniform2f(L.u_C, (cx - ax) / sw, (cy - ay) / shh);
    gl.uniform2f(L.u_px, 1 / sw, 1 / shh);
    gl.uniform2f(L.u_out, W, H);
    gl.uniform1f(L.u_aspect, W / H);
    gl.uniform1f(L.u_srcAspect, sw / shh);
    gl.uniform1f(L.u_bypass, opts.bypass ? 1 : 0);
    for (const k of ["exposure", "contrast", "saturation", "warmth", "tint", "highlights", "shadows", "fade", "vignette", "grain", "glow", "leak", "sharpen", "mono"] as const) {
      gl.uniform1f(L[`u_${k}`], p[k]);
    }
    gl.uniform3fv(L.u_shadowTint, p.shadowTint);
    gl.uniform3fv(L.u_highTint, p.highTint);
    gl.uniform1i(L.u_img, 0);
    gl.drawArrays(gl.TRIANGLE_STRIP, 0, 4);
    return { width: W, height: H };
  }
}

/** Decodes with EXIF orientation applied where the browser supports it. */
export async function decode(blob: Blob): Promise<{ img: ImageBitmap | HTMLImageElement; w: number; h: number }> {
  if (typeof createImageBitmap === "function") {
    try {
      const b = await createImageBitmap(blob, { imageOrientation: "from-image", premultiplyAlpha: "none" });
      return { img: b, w: b.width, h: b.height };
    } catch { /* fall through (e.g. HEIC on Android) */ }
  }
  const url = URL.createObjectURL(blob);
  try {
    const img = new Image();
    img.src = url;
    await img.decode();
    return { img, w: img.naturalWidth, h: img.naturalHeight };
  } finally { setTimeout(() => URL.revokeObjectURL(url), 1000); }
}
