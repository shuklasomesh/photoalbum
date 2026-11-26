"use client";
import { useParams } from "next/navigation";
import { useCallback, useEffect, useRef, useState } from "react";
import { api } from "@/lib/api";
import { useLang } from "@/lib/i18n";
import dynamic from "next/dynamic";

// Loaded only when someone taps "Watch the album": the family page stays light.
const StoryViewer = dynamic(() => import("@/components/story/StoryViewer"), { ssr: false });

type Asset = { id: string; name: string; mime: string; bytes: number; thumbReady: boolean };
type Story = { cover: string; theme: { accent: string; paper: string; ink: string } | null; chapters: { title: string; photos: string[] }[]; picked: number };
type Listing = { albumTitle: string; count: number; totalBytes: number; assets: Asset[]; story: Story | null };

const MAX_FILES = 10;
const MAX_BYTES = 40 * 1024 * 1024; // keep memory modest on cheap phones

function makeBatches(assets: Asset[]): Asset[][] {
  const out: Asset[][] = [];
  let cur: Asset[] = [], size = 0;
  for (const a of assets) {
    if (cur.length && (cur.length >= MAX_FILES || size + a.bytes > MAX_BYTES)) { out.push(cur); cur = []; size = 0; }
    cur.push(a); size += a.bytes;
  }
  if (cur.length) out.push(cur);
  return out;
}

export default function ReceivePage() {
  const { token } = useParams<{ token: string }>();
  const { t, toggle } = useLang();
  const [data, setData] = useState<Listing | null>(null);
  const [bad, setBad] = useState(false);
  const [batchIdx, setBatchIdx] = useState(0);
  const [prepared, setPrepared] = useState<File[] | null>(null);
  const [msg, setMsg] = useState<{ kind: "ok" | "err" | "muted"; text: string } | null>(null);
  const [needZip, setNeedZip] = useState(false);
  const opened = useRef(Date.now());
  const firstSaveLogged = useRef(false);
  const batches = useRef<Asset[][]>([]);
  const [mode, setMode] = useState<"best" | "all">("best");
  const [story, setStory] = useState(false);

  const log = useCallback((name: string, extra?: { ms?: number; method?: string }) => {
    void api.post(`/receive/${token}/events`, { name, ...extra }).catch(() => {});
  }, [token]);

  const prepare = useCallback(async (idx: number) => {
    const batch = batches.current[idx];
    if (!batch) { setPrepared(null); return; }
    setPrepared(null);
    try {
      // Fetch BEFORE the tap: iOS Safari rejects share() if a long async gap follows the user's tap.
      const files = await Promise.all(batch.map(async (a) => {
        const r = await api.get(`/receive/${token}/assets/${a.id}/original`, { responseType: "blob" });
        return new File([r.data], a.name, { type: a.mime });
      }));
      setPrepared(files);
    } catch {
      setNeedZip(true);
    }
  }, [token]);

  useEffect(() => {
    api.get<Listing>(`/receive/${token}`).then((r) => {
      setData(r.data);
      const picks = new Set((r.data.story?.chapters ?? []).flatMap((c) => c.photos));
      batches.current = makeBatches(r.data.story ? r.data.assets.filter((a) => picks.has(a.id)) : r.data.assets);
      log("receive_opened");
      void prepare(0);
    }).catch(() => setBad(true));
  }, [token, log, prepare]);

  const onSave = () => {
    if (!prepared) return;
    log("receive_save_clicked");
    const nav = navigator as Navigator & { canShare?: (d: ShareData) => boolean };
    if (!nav.share || !nav.canShare || !nav.canShare({ files: prepared })) {
      setNeedZip(true);
      setMsg({ kind: "err", text: t.shareUnsupported });
      log("receive_zip_fallback");
      return;
    }
    // share() must be called synchronously inside the tap handler.
    nav.share({ files: prepared }).then(() => {
      if (!firstSaveLogged.current) {
        firstSaveLogged.current = true;
        log("receive_first_save", { ms: Date.now() - opened.current, method: "share_sheet" });
      }
      setMsg({ kind: "ok", text: t.saved });
      const next = batchIdx + 1;
      setBatchIdx(next);
      void prepare(next);
    }).catch((err: unknown) => {
      if (err instanceof DOMException && err.name === "AbortError") { setMsg({ kind: "muted", text: t.cancelled }); return; }
      log("receive_save_failed", { method: "share_sheet" });
      setNeedZip(true);
      setMsg({ kind: "err", text: t.shareUnsupported });
    });
  };

  const switchMode = (m: "best" | "all") => {
    if (!data) return;
    setMode(m);
    const picks = new Set((data.story?.chapters ?? []).flatMap((c) => c.photos));
    batches.current = makeBatches(m === "best" && data.story ? data.assets.filter((a) => picks.has(a.id)) : data.assets);
    setBatchIdx(0); setMsg(null);
    void prepare(0);
  };
  const viewUrl = (id: string) => `/api/v1/receive/${token}/assets/${id}/view`;

  if (bad) return <div className="page"><div className="alert err" style={{ marginTop: 40 }}>{t.linkBad}</div></div>;
  if (!data) return <div className="page"><div className="skeleton" style={{ height: 180, borderRadius: 24, marginTop: 40 }} /></div>;

  const finished = batchIdx >= batches.current.length && batches.current.length > 0;
  const batch = batches.current[batchIdx];
  let first = 1;
  for (let i = 0; i < batchIdx; i++) first += batches.current[i].length;
  const label = finished ? t.allSaved
    : batches.current.length <= 1 ? t.saveBtn : t.saveNext(first, first + (batch?.length ?? 1) - 1);
  const total = batches.current.reduce((n, b) => n + b.length, 0);
  const saved = Math.min(first - 1, total);

  return (
    <div className="page fade-in">
      <div className="row between"><span className="eyebrow">{t.photos(data.count)}</span><button className="btn btn-ghost btn-sm" onClick={toggle}>{t.switchLang}</button></div>
      <p className="lead" style={{ marginTop: 18 }}>{t.receiveTitle}</p>
      <h1 className="display">{data.albumTitle}</h1>
      <p className="muted">{t.tapToSave}</p>

      {data.story && (
        <button className="story-launch" style={{ marginTop: 14 }} onClick={() => { setStory(true); log("story_opened"); }}>
          <span className="story-ring"><span style={{ backgroundImage: `url(${`/api/v1/receive/${token}/assets/${data.story.cover}/thumb`})` }} /></span>
          <span className="grow"><b>{t.watchAlbum}</b><small>{t.bestMoments(data.story.picked)}</small></span>
          <span aria-hidden style={{ fontSize: 22 }}>▶</span>
        </button>
      )}

      {batches.current.length > 1 && (
        <div style={{ margin: "14px 0" }}>
          <div className="progress"><i style={{ width: `${(saved / Math.max(1, total)) * 100}%` }} /></div>
        </div>
      )}
      {msg && <div className={`alert ${msg.kind === "ok" ? "ok" : msg.kind === "err" ? "err" : ""}`} style={{ margin: "12px 0" }} role="status">{msg.text}</div>}

      <div className="grid-3" style={{ marginTop: 16 }}>
        {(data.story && mode === "best" ? data.assets.filter((a) => (data.story?.chapters ?? []).some((c) => c.photos.includes(a.id))) : data.assets).map((a) => (
          <div key={a.id} className="tile square">
            {a.thumbReady ? <img alt="" loading="lazy" src={`/api/v1/receive/${token}/assets/${a.id}/thumb`} /> : <div className="skeleton" style={{ position: "absolute", inset: 0 }} />}
          </div>
        ))}
      </div>

      {data.count > 0 && (
        <div className="dock"><div className="dock-inner stack">
          <button className="btn btn-primary btn-hero" onClick={onSave} disabled={finished || !prepared}>
            {!prepared && !finished && !needZip ? t.saving : data.story && mode === "best" && batches.current.length <= 1 && !finished ? t.saveBest(total) : label}
          </button>
          {data.story && (
            <button className="btn btn-ghost btn-sm btn-block" onClick={() => switchMode(mode === "best" ? "all" : "best")}>
              {mode === "best" ? t.saveAllInstead(data.count) : t.saveBestInstead(data.story.picked)}
            </button>
          )}
          <a className={`btn btn-block ${needZip ? "btn-soft" : "btn-ghost btn-sm"}`} href={`/api/v1/receive/${token}/zip`} onClick={() => log("receive_zip_fallback")}>{t.zipBtn}</a>
        </div></div>
      )}
      {story && data.story && (
        <StoryViewer title={data.albumTitle} cover={viewUrl(data.story.cover)} theme={data.story.theme}
          chapters={data.story.chapters.map((c) => ({ title: c.title, photos: c.photos.map((id) => ({ id, src: viewUrl(id) })) }))}
          onClose={() => setStory(false)} onComplete={() => log("story_completed")}
          endActions={<button className="btn btn-primary" onClick={() => setStory(false)}>{t.saveBest(data.story.picked)}</button>} />
      )}
    </div>
  );
}
