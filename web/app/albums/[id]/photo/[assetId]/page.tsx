"use client";
import axios from "axios";
import { useParams, useRouter } from "next/navigation";
import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { api, authHeaders, newId } from "@/lib/api";
import { Renderer, decode } from "@/lib/gl";
import { labelJpeg, labelPng } from "@/lib/label";
import { ADJUSTMENTS, ASPECTS, DEFAULT_CROP, EMPTY, LOOKS, fromOps, isEdited, resolve, toOps, type AdjustKey, type AiTask, type EditState } from "@/lib/looks";
import { AnimatePresence, Toast, motion } from "@/components/motion";
import { IconBack, IconCompare, IconCrop, IconDownload, IconFlip, IconRedo, IconRotate, IconSliders, IconSparkle, IconUndo, IconX } from "@/lib/icons";

type AssetView = { id: string; mime: string; thumbUrl: string | null; viewUrl: string | null; originalUrl: string };
type JobView = { id: string; task: AiTask; status: string; label: string; model: string | null; errorCode: string | null; errorMessage: string | null; viewUrl: string | null; fullUrl: string | null; creditsLeft: number };
type ServerState = { headId: string | null; ops: unknown; canUndo: boolean; canRedo: boolean; ai: JobView[]; baseViewUrl: string | null; baseFullUrl: string | null; baseMime: string | null };
type Tab = "looks" | "adjust" | "crop" | "ai";
type Img = { img: ImageBitmap | HTMLImageElement; w: number; h: number };

const BROWSER_DECODABLE = new Set(["image/jpeg", "image/png", "image/webp"]);

export default function EditorPage() {
  const { id: albumId, assetId } = useParams<{ id: string; assetId: string }>();
  const router = useRouter();
  const base = `/albums/${albumId}/assets/${assetId}/edits`;

  const canvasRef = useRef<HTMLCanvasElement>(null);
  const maskRef = useRef<HTMLCanvasElement>(null);
  const stageRef = useRef<HTMLDivElement>(null);
  const renderer = useRef<Renderer | null>(null);
  const originalImg = useRef<Img | null>(null);
  const baseImg = useRef<Img | null>(null);
  const baseUrlLoaded = useRef<string | null>(null);

  const [asset, setAsset] = useState<AssetView | null>(null);
  const [ready, setReady] = useState(false);
  const [error, setError] = useState("");
  const [state, setState] = useState<EditState>(EMPTY);
  const [server, setServer] = useState<ServerState>({ headId: null, ops: [], canUndo: false, canRedo: false, ai: [], baseViewUrl: null, baseFullUrl: null, baseMime: null });
  const [tab, setTab] = useState<Tab>("looks");
  const [adjKey, setAdjKey] = useState<AdjustKey>("exposure");
  const [compare, setCompare] = useState(false);
  const [saving, setSaving] = useState<"idle" | "pending" | "saving" | "saved">("idle");
  const [toast, setToast] = useState("");
  const [thumbs, setThumbs] = useState<Record<string, string>>({});
  const [frame, setFrame] = useState(0);
  // AI
  const [credits, setCredits] = useState<number | null>(null);
  const [brushing, setBrushing] = useState(false);
  const [brush, setBrush] = useState(0.04);
  const [painted, setPainted] = useState(false);
  const [aiBusy, setAiBusy] = useState<AiTask | null>(null);

  const headRef = useRef<string | null>(null);
  const timer = useRef<ReturnType<typeof setTimeout> | null>(null);
  const pendingOps = useRef<unknown[] | null>(null);
  const savingChain = useRef<Promise<void>>(Promise.resolve());

  const flash = (t: string, ms = 2600) => { setToast(t); setTimeout(() => setToast(""), ms); };
  const blobOf = async (url: string) => (await axios.get(url, { responseType: "blob" })).data as Blob;

  /** Loads the image client ops render on: the last kept AI output, or the original's view proxy. */
  const syncBase = useCallback(async (s: ServerState, a: AssetView) => {
    const url = s.baseViewUrl ?? a.viewUrl!;
    const key = s.baseViewUrl ? s.ai[s.ai.length - 1]?.id ?? url : "original";
    if (baseUrlLoaded.current === key) return;
    baseImg.current = key === "original" && originalImg.current ? originalImg.current : await decode(await blobOf(url));
    baseUrlLoaded.current = key;
    const b = baseImg.current!;
    renderer.current?.setImage(b.img, b.w, b.h);
    setFrame((f) => f + 1);
  }, []);

  const applyServer = useCallback((s: ServerState, a: AssetView | null) => {
    headRef.current = s.headId;
    setServer(s);
    setState(fromOps(s.ops));
    if (a) void syncBase(s, a);
  }, [syncBase]);

  // ---------- load ----------
  useEffect(() => {
    let cancelled = false;
    (async () => {
      try {
        const h = { headers: authHeaders() };
        const [list, st, cr] = await Promise.all([
          api.get<AssetView[]>(`/albums/${albumId}/assets`, h), api.get<ServerState>(base, h), api.get<{ balance: number }>("/me/credits", h),
        ]);
        const a = list.data.find((x) => x.id === assetId);
        if (!a || !a.viewUrl) throw new Error("This photo is still being prepared. Try again in a moment.");
        if (cancelled) return;
        setAsset(a); setCredits(cr.data.balance);
        originalImg.current = await decode(await blobOf(a.viewUrl));
        const r = new Renderer(canvasRef.current!);
        renderer.current = r;
        r.setImage(originalImg.current.img, originalImg.current.w, originalImg.current.h);
        applyServer(st.data, a);
        setReady(true);
        const t = await decode(a.thumbUrl ? await blobOf(a.thumbUrl) : await blobOf(a.viewUrl));
        const tc = document.createElement("canvas");
        const tr = new Renderer(tc);
        tr.setImage(t.img, t.w, t.h);
        const out: Record<string, string> = {};
        for (const look of LOOKS) {
          tr.render(resolve({ id: look.id, strength: 1 }, {}), { ...DEFAULT_CROP, aspect: "1:1" }, { width: 152, height: 152 });
          out[look.id] = tc.toDataURL("image/jpeg", 0.8);
        }
        if (!cancelled) setThumbs(out);
      } catch (e) {
        if (axios.isAxiosError(e) && e.response?.status === 401) { router.push("/login"); return; }
        setError(e instanceof Error ? e.message : "Could not open this photo.");
      }
    })();
    return () => { cancelled = true; };
  }, [albumId, assetId, base, applyServer, router]);

  // ---------- render ----------
  const params = useMemo(() => resolve(state.look, state.adjust), [state.look, state.adjust]);
  useEffect(() => {
    const r = renderer.current, stage = stageRef.current, canvas = canvasRef.current;
    if (!r || !stage || !canvas || !ready) return;
    const showOriginal = compare && state.ai.length > 0 && originalImg.current;
    if (showOriginal) r.setImage(originalImg.current!.img, originalImg.current!.w, originalImg.current!.h);
    const dpr = Math.min(window.devicePixelRatio || 1, 2);
    const maxDim = Math.max(stage.clientWidth, stage.clientHeight) * dpr;
    // While painting a mask, show the raw, uncropped base so the brush maps 1:1 to the image the AI receives.
    const { width, height } = r.render(params, brushing ? DEFAULT_CROP : state.crop, { maxDim, bypass: compare || brushing });
    if (showOriginal && baseImg.current) r.setImage(baseImg.current.img, baseImg.current.w, baseImg.current.h);
    const k = Math.min((stage.clientWidth - 32) / width, (stage.clientHeight - 16) / height);
    const cssW = `${Math.floor(width * k)}px`, cssH = `${Math.floor(height * k)}px`;
    canvas.style.width = cssW; canvas.style.height = cssH;
    const m = maskRef.current;
    if (m) {
      m.style.width = cssW; m.style.height = cssH;
      if (m.width !== r.srcW || m.height !== r.srcH) { m.width = r.srcW; m.height = r.srcH; setPainted(false); }
    }
  }, [params, state.crop, state.ai.length, compare, ready, brushing, frame]);

  useEffect(() => {
    const onResize = () => setFrame((f) => f + 1);
    window.addEventListener("resize", onResize);
    return () => window.removeEventListener("resize", onResize);
  }, []);

  // ---------- persistence ----------
  const doSave = useCallback(async () => {
    const ops = pendingOps.current;
    if (!ops) return;
    pendingOps.current = null;
    setSaving("saving");
    try {
      const r = await api.post<ServerState>(base, { baseHeadId: headRef.current, ops }, { headers: authHeaders() });
      headRef.current = r.data.headId;
      setServer(r.data);
      if (asset) void syncBase(r.data, asset);
      setSaving(pendingOps.current ? "pending" : "saved");
    } catch (e) {
      if (axios.isAxiosError(e) && e.response?.status === 409) {
        const fresh = await api.get<ServerState>(base, { headers: authHeaders() });
        applyServer(fresh.data, asset);
        flash("This photo changed in another window. Loaded the latest.");
      } else flash("Could not save. Check your connection.");
      setSaving("idle");
    }
  }, [base, applyServer, asset, syncBase]);

  const flush = useCallback(() => {
    if (timer.current) { clearTimeout(timer.current); timer.current = null; }
    savingChain.current = savingChain.current.then(doSave);
    return savingChain.current;
  }, [doSave]);

  const update = useCallback((next: EditState, immediate = false) => {
    setState(next);
    pendingOps.current = toOps(next);
    setSaving("pending");
    if (timer.current) clearTimeout(timer.current);
    if (immediate) void flush();
    else timer.current = setTimeout(() => { void flush(); }, 700);
  }, [flush]);

  const history = useCallback(async (action: "undo" | "redo" | "revert") => {
    await flush();
    try {
      const r = await api.post<ServerState>(`${base}/${action}`, {}, { headers: authHeaders() });
      applyServer(r.data, asset);
      setSaving("saved");
      if (action === "revert") flash("Back to the original. Redo brings your edit back.");
    } catch { /* nothing to undo/redo */ }
  }, [base, flush, applyServer, asset]);

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (!(e.metaKey || e.ctrlKey) || e.key.toLowerCase() !== "z") return;
      e.preventDefault();
      void history(e.shiftKey ? "redo" : "undo");
    };
    window.addEventListener("keydown", onKey);
    const onLeave = () => { if (pendingOps.current) void flush(); };
    window.addEventListener("pagehide", onLeave);
    return () => { window.removeEventListener("keydown", onKey); window.removeEventListener("pagehide", onLeave); };
  }, [history, flush]);

  const back = async () => { await flush(); router.push(`/albums/${albumId}`); };

  // ---------- AI ----------
  const paint = (e: React.PointerEvent<HTMLCanvasElement>) => {
    const m = maskRef.current;
    if (!m || !brushing || aiBusy) return;
    if (e.type === "pointerdown") m.setPointerCapture(e.pointerId);
    if (e.buttons !== 1 && e.type !== "pointerdown") return;
    const rect = m.getBoundingClientRect();
    const x = ((e.clientX - rect.left) / rect.width) * m.width, y = ((e.clientY - rect.top) / rect.height) * m.height;
    const g = m.getContext("2d")!;
    g.fillStyle = "rgba(255, 106, 0, 0.55)";
    g.beginPath(); g.arc(x, y, brush * Math.max(m.width, m.height), 0, Math.PI * 2); g.fill();
    setPainted(true);
  };
  const clearMask = () => { const m = maskRef.current; m?.getContext("2d")!.clearRect(0, 0, m.width, m.height); setPainted(false); };

  const maskPng = async (): Promise<Blob> => {
    const m = maskRef.current!;
    const out = document.createElement("canvas"); out.width = m.width; out.height = m.height;
    const g = out.getContext("2d")!;
    g.fillStyle = "#000"; g.fillRect(0, 0, out.width, out.height);
    const src = m.getContext("2d")!.getImageData(0, 0, m.width, m.height);
    const dst = g.getImageData(0, 0, out.width, out.height);
    for (let i = 3; i < src.data.length; i += 4) if (src.data[i] > 0) { dst.data[i - 3] = dst.data[i - 2] = dst.data[i - 1] = 255; }
    g.putImageData(dst, 0, 0);
    return new Promise((res) => out.toBlob((b) => res(b!), "image/png"));
  };

  const runAi = async (task: AiTask) => {
    if (aiBusy) return;
    await flush();
    setAiBusy(task);
    try {
      const form = new FormData();
      form.append("task", task);
      if (task === "remove") form.append("mask", await maskPng(), "mask.png");
      const h = { headers: { ...authHeaders(), "Idempotency-Key": `ui${newId().replace(/-/g, "")}` } };
      let job = (await api.post<JobView>(`/albums/${albumId}/assets/${assetId}/ai`, form, h)).data;
      while (job.status === "queued" || job.status === "running") {
        await new Promise((r) => setTimeout(r, 700));
        job = (await api.get<JobView>(`/albums/${albumId}/assets/${assetId}/ai/${job.id}`, { headers: authHeaders() })).data;
      }
      setCredits(job.creditsLeft);
      if (job.status !== "succeeded") {
        flash(job.errorCode === "face_protected" ? "Faces are never edited by AI. Paint away from faces. Credit refunded." : `${job.errorMessage ?? "AI edit failed."} Credit refunded.`, 4200);
        return;
      }
      clearMask(); setBrushing(false);
      update({ ...state, ai: [...state.ai, { task, jobId: job.id }] }, true);
      flash(`${job.label}. Tap “Undo AI” any time.`);
    } catch (e) {
      const code = axios.isAxiosError(e) ? e.response?.data?.code : undefined;
      flash(code === "no_credits" ? "You have no AI credits left." : code === "ai_disabled" ? "AI editing is paused right now." : "AI edit failed. Check your connection.");
    } finally { setAiBusy(null); }
  };

  const undoAi = () => update({ ...state, ai: state.ai.slice(0, -1) }, true);

  // ---------- export ----------
  const exportCopy = async () => {
    if (!asset) return;
    await flush();
    flash("Preparing full-size copy…");
    try {
      const hasAi = state.ai.length > 0 && server.baseFullUrl;
      const src = hasAi ? server.baseFullUrl! : BROWSER_DECODABLE.has(asset.mime) ? asset.originalUrl : asset.viewUrl!;
      const { img, w, h } = await decode(await blobOf(src));
      const c = document.createElement("canvas");
      const r = new Renderer(c);
      r.setImage(img, w, h);
      r.render(params, state.crop, { maxDim: Math.min(r.maxTexture, 6000) });
      const transparent = state.ai.some((a) => a.task === "cutout");
      const type = transparent ? "image/png" : "image/jpeg";
      let out = await new Promise<Blob>((res, rej) => c.toBlob((b) => (b ? res(b) : rej(new Error("encode"))), type, 0.92));
      if (state.ai.length) {
        const label = `AI-edited: ${server.ai.map((a) => a.label).join("; ")}. Faces not altered. Original kept by the album owner.`;
        out = transparent ? await labelPng(out, label) : await labelJpeg(out, label);
      }
      const file = new File([out], `edited-${assetId.slice(0, 8)}.${transparent ? "png" : "jpg"}`, { type });
      const nav = navigator as Navigator & { canShare?: (d: ShareData) => boolean };
      if (nav.canShare?.({ files: [file] })) { await nav.share({ files: [file] }).catch(() => {}); }
      else {
        const a = document.createElement("a");
        a.href = URL.createObjectURL(file); a.download = file.name; a.click();
        setTimeout(() => URL.revokeObjectURL(a.href), 4000);
      }
      flash("Saved an edited copy. Your original is untouched.");
    } catch { flash("Export failed on this device."); }
  };

  const adj = ADJUSTMENTS.find((a) => a.key === adjKey)!;
  const adjVal = state.adjust[adjKey] ?? 0;
  const edited = isEdited(state);
  const statusText = aiBusy ? "AI working…" : saving === "saving" || saving === "pending" ? "Saving…" : saving === "saved" ? "Saved" : edited ? "Edited" : "Original";
  const lastAi = server.ai[server.ai.length - 1];
  const transparent = state.ai.some((a) => a.task === "cutout");

  return (
    <div className="editor">
      <div className="bar">
        <button className="icon-btn" aria-label="Back" onClick={back}><IconBack /></button>
        <span className="grow small" style={{ color: "#a39a90" }} aria-live="polite">{statusText}</span>
        <button className="icon-btn" aria-label="Undo" disabled={(!server.canUndo && !pendingOps.current) || !!aiBusy} onClick={() => history("undo")}><IconUndo /></button>
        <button className="icon-btn" aria-label="Redo" disabled={!server.canRedo || !!aiBusy} onClick={() => history("redo")}><IconRedo /></button>
        <button className="icon-btn" aria-label="Hold to compare with original"
                onPointerDown={() => setCompare(true)} onPointerUp={() => setCompare(false)} onPointerLeave={() => setCompare(false)}><IconCompare /></button>
        <button className="btn btn-primary btn-sm" onClick={exportCopy} disabled={!ready || !!aiBusy}><IconDownload size={18} /> Save copy</button>
      </div>

      <div className={`stage ${transparent && !compare ? "checker-host" : ""}`} ref={stageRef}
           onPointerDown={() => { if (!brushing) setCompare(true); }} onPointerUp={() => setCompare(false)} onPointerCancel={() => setCompare(false)} onPointerLeave={() => setCompare(false)}>
        <div className="canvas-wrap">
          <canvas ref={canvasRef} className={`view ${transparent && !compare ? "checker" : ""}`} data-testid="editor-canvas" />
          <canvas ref={maskRef} className="mask" data-testid="mask-canvas" style={{ display: brushing ? "block" : "none" }}
                  onPointerDown={paint} onPointerMove={paint} />
          {aiBusy && <div className="magic" aria-hidden />}
        </div>
        {!ready && !error && <div className="skeleton" style={{ position: "absolute", inset: 24, borderRadius: 12, opacity: .15 }} />}
        {error && <div className="alert err" style={{ position: "absolute", margin: 24 }}>{error}</div>}
        {ready && !brushing && (
          <span className="tag">{compare ? "ORIGINAL" : lastAi ? <>✦ {lastAi.label.toUpperCase()}</> : edited ? "HOLD TO COMPARE" : "ORIGINAL KEPT SAFE"}</span>
        )}
        {ready && brushing && <span className="tag">PAINT OVER WHAT TO REMOVE</span>}
      </div>

      <div className="panel">
        <AnimatePresence mode="wait" initial={false}>
        {tab === "looks" && (<motion.div key="looks" initial={{ opacity: 0, x: 24 }} animate={{ opacity: 1, x: 0 }} exit={{ opacity: 0, x: -24 }} transition={{ duration: 0.22 }}>
          <>
            <div className="rail" role="listbox" aria-label="Looks">
              {LOOKS.map((l, i) => (
                <button key={l.id} className="look" aria-pressed={state.look.id === l.id} style={{ animationDelay: `${i * 35}ms` }}
                        onClick={() => update({ ...state, look: { id: l.id, strength: state.look.id === l.id ? state.look.strength : 1 } })}>
                  {thumbs[l.id] ? <img src={thumbs[l.id]} alt="" width={76} height={76} /> : <div className="ph skeleton" />}
                  {l.name}
                </button>
              ))}
            </div>
            {state.look.id !== "none" && (
              <div className="slider-wrap">
                <div className="slider-head"><span>Strength</span><b>{Math.round(state.look.strength * 100)}</b></div>
                <input className="slider" type="range" min={0} max={1} step={0.01} value={state.look.strength} aria-label="Look strength"
                       onChange={(e) => update({ ...state, look: { ...state.look, strength: Number(e.target.value) } })} />
              </div>
            )}
          </>
        </motion.div>)}

        {tab === "adjust" && (<motion.div key="adjust" initial={{ opacity: 0, x: 24 }} animate={{ opacity: 1, x: 0 }} exit={{ opacity: 0, x: -24 }} transition={{ duration: 0.22 }}>
          <>
            <div className="slider-wrap">
              <div className="slider-head"><span>{adj.name}</span><b>{Math.round(adjVal * 100)}</b></div>
              <input className="slider" type="range" min={adj.min} max={adj.max} step={0.01} value={adjVal} aria-label={adj.name}
                     onChange={(e) => update({ ...state, adjust: { ...state.adjust, [adjKey]: Number(e.target.value) } })}
                     onDoubleClick={() => update({ ...state, adjust: { ...state.adjust, [adjKey]: 0 } })} />
            </div>
            <div className="rail segmented">
              {ADJUSTMENTS.map((a) => (
                <button key={a.key} className="chip" aria-pressed={adjKey === a.key} onClick={() => setAdjKey(a.key)}>
                  {a.name}{Math.abs(state.adjust[a.key] ?? 0) > 0.001 ? " •" : ""}
                </button>
              ))}
            </div>
          </>
        </motion.div>)}

        {tab === "crop" && (<motion.div key="crop" initial={{ opacity: 0, x: 24 }} animate={{ opacity: 1, x: 0 }} exit={{ opacity: 0, x: -24 }} transition={{ duration: 0.22 }}>
          <>
            <div className="slider-wrap">
              <div className="slider-head"><span>Straighten</span><b>{state.crop.straighten.toFixed(1)}°</b></div>
              <input className="slider" type="range" min={-15} max={15} step={0.1} value={state.crop.straighten} aria-label="Straighten"
                     onChange={(e) => update({ ...state, crop: { ...state.crop, straighten: Number(e.target.value) } })} />
              <div className="slider-head" style={{ marginTop: 6 }}><span>Zoom</span><b>{state.crop.zoom.toFixed(2)}×</b></div>
              <input className="slider" type="range" min={1} max={3} step={0.01} value={state.crop.zoom} aria-label="Zoom"
                     onChange={(e) => update({ ...state, crop: { ...state.crop, zoom: Number(e.target.value) } })} />
            </div>
            <div className="rail segmented">
              <button className="chip" onClick={() => update({ ...state, crop: { ...state.crop, rotate: (((state.crop.rotate + 90) % 360) as 0 | 90 | 180 | 270) } })}><IconRotate size={16} /> Rotate</button>
              <button className="chip" aria-pressed={state.crop.flip} onClick={() => update({ ...state, crop: { ...state.crop, flip: !state.crop.flip } })}><IconFlip size={16} /> Flip</button>
              {ASPECTS.map((a) => (
                <button key={a} className="chip" aria-pressed={state.crop.aspect === a} onClick={() => update({ ...state, crop: { ...state.crop, aspect: a, x: 0, y: 0 } })}>
                  {a === "free" ? "Original" : a}
                </button>
              ))}
            </div>
          </>
        </motion.div>)}

        {tab === "ai" && (<motion.div key="ai" initial={{ opacity: 0, x: 24 }} animate={{ opacity: 1, x: 0 }} exit={{ opacity: 0, x: -24 }} transition={{ duration: 0.22 }}>
          <div className="ai-panel">
            <div className="row between" style={{ padding: "0 22px 8px" }}>
              <span className="small" style={{ color: "#a39a90" }}>Honest AI: faces are never changed. Every AI edit is labelled.</span>
              <span className="pill ai-credits">{credits ?? "–"} credits</span>
            </div>
            {brushing ? (
              <>
                <div className="slider-wrap">
                  <div className="slider-head"><span>Brush size</span><b>{Math.round(brush * 100)}</b></div>
                  <input className="slider" type="range" min={0.01} max={0.12} step={0.005} value={brush} aria-label="Brush size" onChange={(e) => setBrush(Number(e.target.value))} />
                </div>
                <div className="rail segmented">
                  <button className="chip" onClick={() => { clearMask(); setBrushing(false); }}><IconX size={16} /> Cancel</button>
                  <button className="chip" onClick={clearMask} disabled={!painted}>Clear</button>
                  <button className="chip ai-go" disabled={!painted || !!aiBusy} onClick={() => runAi("remove")}>{aiBusy === "remove" ? "Removing…" : "✦ Remove"}</button>
                </div>
              </>
            ) : (
              <div className="rail">
                <button className="ai-tool" disabled={!!aiBusy || !ready} onClick={() => { setBrushing(true); setCompare(false); }}>
                  <span className="ai-ico">✦</span><b>Remove object</b><small>Paint it away</small>
                </button>
                <button className="ai-tool" disabled={!!aiBusy || !ready} onClick={() => runAi("cutout")}>
                  <span className="ai-ico">◐</span><b>{aiBusy === "cutout" ? "Cutting out…" : "Cut out"}</b><small>Remove background</small>
                </button>
                {state.ai.length > 0 && (
                  <button className="ai-tool undo" disabled={!!aiBusy} onClick={undoAi}>
                    <span className="ai-ico">↺</span><b>Undo AI</b><small>{lastAi?.label ?? "Last AI edit"}</small>
                  </button>
                )}
              </div>
            )}
          </div>
        </motion.div>)}
        </AnimatePresence>

        <div className="tabs" role="tablist">
          <button className="tab" role="tab" aria-selected={tab === "looks"} onClick={() => { setTab("looks"); setBrushing(false); }}><IconSparkle size={18} /> Looks</button>
          <button className="tab" role="tab" aria-selected={tab === "adjust"} onClick={() => { setTab("adjust"); setBrushing(false); }}><IconSliders size={18} /> Adjust</button>
          <button className="tab" role="tab" aria-selected={tab === "crop"} onClick={() => { setTab("crop"); setBrushing(false); }}><IconCrop size={18} /> Crop</button>
          <button className="tab tab-ai" role="tab" aria-selected={tab === "ai"} onClick={() => setTab("ai")}>✦ AI</button>
        </div>
      </div>
      <Toast text={toast} />
    </div>
  );
}
