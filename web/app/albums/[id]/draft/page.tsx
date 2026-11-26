"use client";
import axios from "axios";
import Link from "next/link";
import { useParams, useRouter } from "next/navigation";
import { useCallback, useEffect, useRef, useState } from "react";
import { api, authHeaders } from "@/lib/api";
import { IconBack, IconCheck, IconSparkle, IconX } from "@/lib/icons";
import { AnimatePresence, Counter, Sheet, Stagger, StaggerItem, Toast, motion } from "@/components/motion";
import dynamic from "next/dynamic";

const StoryViewer = dynamic(() => import("@/components/story/StoryViewer"), { ssr: false });

type Pick = { assetId: string; score: number; reasons: string[] };
type Chapter = { id: string; moment: string; title: string; titleHi: string; photos: string[]; picks: Pick[]; hero: string | null };
type Page = { type: "cover" | "chapter" | "photos"; template: string; chapterId: string | null; items: { assetId: string; slot: string }[] };
type SetAside = { assetId: string; reason: string; duplicateOf: string | null };
type Draft = {
  stats: { total: number; kept: number; picked: number; setAside: number; duplicates: number; blurry: number; eyesClosed: number; exposure: number; chapters: number };
  theme: { paper: string; ink: string; accent: string; swatches: string[] };
  cover: string | null; chapters: Chapter[]; pages: Page[]; setAside: SetAside[];
};
type State = { status: "none" | "draft" | "accepted"; version: number; progress: { total: number; analyzed: number; failed: number }; draft: Draft | null };
type Media = Record<string, { thumb: string; view: string }>;
type Hit = { assetId: string; score: number; thumbUrl: string };

const REASONS: Record<string, string> = {
  blurry: "Blurry", duplicate: "Similar shot", eyes_closed: "Eyes closed", too_dark: "Too dark", too_bright: "Too bright", removed_by_you: "Removed by you",
};

export default function DraftPage() {
  const { id } = useParams<{ id: string }>();
  const router = useRouter();
  const [title, setTitle] = useState("");
  const [state, setState] = useState<State | null>(null);
  const [media, setMedia] = useState<Media>({});
  const [busy, setBusy] = useState(false);
  const [sheet, setSheet] = useState<{ assetId: string; inAlbum: boolean } | null>(null);
  const [drawer, setDrawer] = useState(false);
  const [q, setQ] = useState("");
  const [hits, setHits] = useState<Hit[] | null>(null);
  const [celebrate, setCelebrate] = useState(false);
  const [story, setStory] = useState(false);
  const [toast, setToast] = useState("");
  const pagesRef = useRef<HTMLDivElement>(null);
  const [active, setActive] = useState(0);
  const h = () => ({ headers: authHeaders() });
  const flash = (t: string) => { setToast(t); setTimeout(() => setToast(""), 2400); };

  const loadMedia = useCallback(async () => {
    const m = await api.get<Media>(`/albums/${id}/draft/media`, h());
    setMedia(m.data);
  }, [id]);

  const generate = useCallback(async () => {
    try {
      const r = await api.post<State>(`/albums/${id}/draft`, {}, h());
      setState(r.data);
      await loadMedia();
    } catch (e) {
      if (axios.isAxiosError(e) && e.response?.status === 202) return; // still analysing; polling continues
      throw e;
    }
  }, [id, loadMedia]);

  const load = useCallback(async () => {
    const [s, a] = await Promise.all([api.get<State>(`/albums/${id}/draft`, h()), api.get<{ title: string }>(`/albums/${id}`, h())]);
    setTitle(a.data.title);
    setState(s.data);
    if (s.data.draft) await loadMedia();
    return s.data;
  }, [id, loadMedia]);

  useEffect(() => { load().catch(() => router.push("/login")); }, [load, router]);

  // Poll while photos are being analysed, then build the first draft automatically.
  useEffect(() => {
    if (!state) return;
    const p = state.progress;
    const complete = p.analyzed + p.failed >= p.total && p.total > 0;
    if (complete && state.status === "none") { void generate(); return; }
    if (complete) return;
    const t = setTimeout(async () => {
      const s = await api.get<State>(`/albums/${id}/draft`, h());
      setState(s.data);
    }, 1500);
    return () => clearTimeout(t);
  }, [state, id, generate]);

  // Track which page is centred, for the 3D flip effect + indicator.
  useEffect(() => {
    const el = pagesRef.current;
    if (!el) return;
    const onScroll = () => setActive(Math.round(el.scrollLeft / Math.max(1, el.clientWidth * 0.82)));
    el.addEventListener("scroll", onScroll, { passive: true });
    return () => el.removeEventListener("scroll", onScroll);
  }, [state?.draft]);

  const override = async (assetId: string, action: "include" | "exclude" | "clear") => {
    setBusy(true); setSheet(null);
    try {
      const r = await api.post<State>(`/albums/${id}/draft/overrides`, { assetId, action }, h());
      setState(r.data); await loadMedia();
      flash(action === "exclude" ? "Removed. The album rearranged itself." : "Added back to the album.");
    } finally { setBusy(false); }
  };

  const accept = async () => {
    setBusy(true);
    try {
      const r = await api.post<State>(`/albums/${id}/draft/accept`, {}, h());
      setState(r.data); setCelebrate(true); setTimeout(() => setCelebrate(false), 3200);
    } finally { setBusy(false); }
  };

  const search = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!q.trim()) { setHits(null); return; }
    try { setHits((await api.get<Hit[]>(`/albums/${id}/search`, { ...h(), params: { q } })).data); }
    catch { flash("Search is unavailable right now."); }
  };

  if (!state) return <div className="page"><div className="skeleton" style={{ height: 300, borderRadius: 24 }} /></div>;
  const { progress, draft } = state;
  const analysing = progress.analyzed + progress.failed < progress.total;

  if (!draft) {
    const pct = progress.total ? Math.round(((progress.analyzed + progress.failed) / progress.total) * 100) : 0;
    return (
      <div className="page fade-in" style={{ textAlign: "center" }}>
        <div className="row"><Link href={`/albums/${id}`} className="icon-btn" aria-label="Back"><IconBack /></Link></div>
        <div className="analysing">
          <svg viewBox="0 0 120 120" width="160" height="160" aria-hidden>
            <circle cx="60" cy="60" r="52" className="ring-bg" />
            <circle cx="60" cy="60" r="52" className="ring" style={{ strokeDashoffset: 327 - (327 * pct) / 100 }} />
          </svg>
          <b className="ring-num">{pct}%</b>
        </div>
        <h1 className="title">{progress.total === 0 ? "Add photos first" : analysing ? "Looking at your photos…" : "Arranging your album…"}</h1>
        <p className="muted">{progress.total === 0 ? "Share the guest QR, then come back." : `${progress.analyzed} of ${progress.total} photos checked for sharpness, duplicates and the best moments.`}</p>
      </div>
    );
  }

  const theme = { "--paper": draft.theme.paper, "--ink": draft.theme.ink, "--accent": draft.theme.accent } as React.CSSProperties;
  const chapterOf = (cid: string | null) => draft.chapters.find((c) => c.id === cid);
  const img = (aid: string, big = true) => media[aid]?.[big ? "view" : "thumb"];
  const Photo = ({ aid, cls = "" }: { aid: string; cls?: string }) => (
    <button className={`bk-photo ${cls}`} onClick={() => setSheet({ assetId: aid, inAlbum: true })} aria-label="Photo options">
      {img(aid) ? <img src={img(aid)} alt="" loading="lazy" /> : <span className="skeleton" />}
    </button>
  );

  return (
    <div className="draft-page fade-in">
      <div className="page wide" style={{ paddingBottom: 0 }}>
        <div className="row between">
          <div className="row"><Link href={`/albums/${id}`} className="icon-btn" aria-label="Back"><IconBack /></Link><span className="eyebrow">Album draft</span></div>
          {state.status === "accepted" && <span className="pill ok"><IconCheck size={14} /> Accepted</span>}
        </div>
        <h1 className="display" style={{ fontSize: "clamp(28px, 6vw, 44px)" }}>{title}</h1>
        <div className="row stat-row">
          <span className="pill"><b className="count"><Counter value={draft.stats.total} /></b> photos</span>
          <motion.span className="pill accent" initial={{ scale: 0.8 }} animate={{ scale: 1 }} transition={{ type: "spring", stiffness: 400, damping: 12, delay: 0.3 }}><IconSparkle size={14} /> <b className="count"><Counter value={draft.stats.picked} /></b> picked</motion.span>
          <span className="pill">{draft.stats.chapters} {draft.stats.chapters === 1 ? "chapter" : "chapters"}</span>
          <button className="pill" style={{ cursor: "pointer" }} onClick={() => setDrawer(true)}>{draft.stats.setAside} set aside →</button>
        </div>
        <motion.button className="story-launch" style={{ marginTop: 14 }} onClick={() => setStory(true)} whileTap={{ scale: 0.98 }}
          initial={{ opacity: 0, y: 12 }} animate={{ opacity: 1, y: 0 }} transition={{ delay: 0.2 }}>
          <span className="story-ring"><span style={{ backgroundImage: draft.cover && img(draft.cover, false) ? `url(${img(draft.cover, false)})` : undefined }} /></span>
          <span className="grow"><b>Play as story</b><small>{draft.stats.picked} moments · {draft.stats.chapters} {draft.stats.chapters === 1 ? "chapter" : "chapters"}</small></span>
          <span aria-hidden style={{ fontSize: 22 }}>▶</span>
        </motion.button>
        <form onSubmit={search} className="search">
          <input className="input" placeholder="Search: cake, dancing, group photo…" value={q} onChange={(e) => setQ(e.target.value)} aria-label="Search photos" />
        </form>
        <AnimatePresence>
        {hits && (
          <motion.div key="hits" className="card" style={{ marginTop: 10, overflow: "hidden" }} initial={{ opacity: 0, height: 0 }} animate={{ opacity: 1, height: "auto" }} exit={{ opacity: 0, height: 0 }}>
            <div className="row between"><strong>Results for “{q}”</strong><button className="icon-btn" aria-label="Close" onClick={() => setHits(null)}><IconX size={18} /></button></div>
            <div className="grid-3" style={{ marginTop: 8 }}>{hits.slice(0, 12).map((x, i) => (
              <motion.div key={x.assetId} className="tile square" initial={{ opacity: 0, scale: 0.8 }} animate={{ opacity: 1, scale: 1 }} transition={{ delay: i * 0.04, type: "spring", stiffness: 300, damping: 22 }}><img src={x.thumbUrl} alt="" /></motion.div>))}</div>
          </motion.div>
        )}
        </AnimatePresence>
      </div>

      <div className="book" style={theme} ref={pagesRef} aria-label="Album pages">
        {draft.pages.map((p, i) => {
          const ch = chapterOf(p.chapterId);
          const offset = i - active;
          return (
            <section key={i} className={`bk-page t-${p.template}`} style={{ transform: `perspective(1200px) rotateY(${Math.max(-18, Math.min(18, offset * -10))}deg) scale(${offset === 0 ? 1 : 0.94})` }}>
              {p.type === "cover" && (<>
                <Photo aid={p.items[0].assetId} cls="cover-img" />
                <div className="bk-cover-cap"><span className="bk-eyebrow">An album by everyone who was there</span><h2>{title}</h2></div>
              </>)}
              {p.type === "chapter" && (<>
                <div className="bk-opener-text"><span className="bk-eyebrow">Chapter {ch?.id.slice(1)}</span><h2>{ch?.title}</h2></div>
                <Photo aid={p.items[0].assetId} cls="opener-img" />
              </>)}
              {p.type === "photos" && p.items.map((it) => <Photo key={it.assetId} aid={it.assetId} cls={`slot-${it.slot}`} />)}
              <span className="bk-folio">{i + 1}</span>
            </section>
          );
        })}
      </div>
      <div className="dots" aria-hidden>{draft.pages.map((_, i) => <i key={i} className={i === active ? "on" : ""} />)}</div>

      <div className="page wide" style={{ paddingTop: 8 }}>
        <h2 className="title" style={{ fontSize: 22 }}>Chapters</h2>
        <Stagger className="chapter-list">
          {draft.chapters.map((c) => (
            <StaggerItem key={c.id} className="chapter-card" whileHover={{ y: -3 }}>
              {c.hero && img(c.hero, false) && <img src={img(c.hero, false)} alt="" />}
              <div><strong>{c.title}</strong><div className="muted small">{c.picks.length} of {c.photos.length} picked</div></div>
            </StaggerItem>
          ))}
        </Stagger>
      </div>

      <div className="dock"><div className="dock-inner">
        {state.status === "accepted"
          ? <button className="btn btn-ghost btn-hero" onClick={() => setDrawer(true)}>Review set-aside photos</button>
          : <motion.button className="btn btn-primary btn-hero" disabled={busy} onClick={accept} whileTap={{ scale: 0.95 }} initial={{ y: 90 }} animate={{ y: 0 }} transition={{ type: "spring", stiffness: 240, damping: 22, delay: 0.4 }}><IconCheck /> Looks good, accept album</motion.button>}
      </div></div>

      <Sheet open={drawer} onClose={() => setDrawer(false)} label="Set aside photos">
        <div className="row between"><h2 className="title">Set aside</h2><button className="btn btn-ghost btn-sm" onClick={() => setDrawer(false)}>Done</button></div>
        <p className="muted small">Nothing is deleted. Tap a photo to put it back.</p>
        <motion.div className="grid-3" layout>
          <AnimatePresence>
          {draft.setAside.map((s, i) => (
            <motion.button layout key={s.assetId} className="tile square aside-tile" onClick={() => override(s.assetId, s.reason === "removed_by_you" ? "clear" : "include")}
              initial={{ opacity: 0, scale: 0.85 }} animate={{ opacity: 1, scale: 1, transition: { delay: Math.min(i, 18) * 0.03 } }} exit={{ opacity: 0, scale: 0.5, y: -30 }} whileTap={{ scale: 0.94 }}>
              {img(s.assetId, false) && <img src={img(s.assetId, false)} alt="" />}
              <span className={`reason r-${s.reason}`}>{REASONS[s.reason] ?? s.reason}</span>
            </motion.button>
          ))}
          </AnimatePresence>
          {draft.setAside.length === 0 && <p className="muted">Nothing set aside. Every photo made it.</p>}
        </motion.div>
      </Sheet>

      <Sheet open={!!sheet} onClose={() => setSheet(null)} label="Photo options">
        {sheet && img(sheet.assetId) && <motion.img layoutId={`ph-${sheet.assetId}`} src={img(sheet.assetId)} alt="" style={{ width: "100%", maxHeight: "46vh", objectFit: "contain", borderRadius: 16 }} />}
        {sheet && (
          <div className="stack" style={{ marginTop: 12 }}>
            <motion.button whileTap={{ scale: 0.97 }} className="btn btn-ghost btn-block" disabled={busy} onClick={() => override(sheet.assetId, "exclude")}><IconX /> Remove from album</motion.button>
            <Link className="btn btn-soft btn-block" href={`/albums/${id}/photo/${sheet.assetId}`}>Edit this photo</Link>
          </div>
        )}
      </Sheet>

      {celebrate && <div className="confetti" aria-hidden>{Array.from({ length: 36 }).map((_, i) => <i key={i} style={{ left: `${(i * 37) % 100}%`, animationDelay: `${(i % 9) * 60}ms`, background: ["#ff7a3d", "#ffd43b", "#e64980", "#40c057", "#4dabf7"][i % 5], ["--x" as string]: ((i * 53) % 200) - 100 } as React.CSSProperties} />)}</div>}
      <Toast text={celebrate ? "Your album is ready ✨" : toast} />
      {story && (
        <StoryViewer title={title} cover={draft.cover ? img(draft.cover) ?? null : null} theme={draft.theme}
          chapters={draft.chapters.map((c) => ({ title: c.title, photos: c.picks.map((p) => ({ id: p.assetId, src: img(p.assetId) ?? "" })).filter((p) => p.src) }))}
          onClose={() => setStory(false)} />
      )}
    </div>
  );
}
