"use client";
// Story mode: the album as full-screen, auto-playing stories. Plain React + CSS (no animation library)
// so it can also be lazy-loaded on the lightweight family page.
import { useCallback, useEffect, useMemo, useRef, useState } from "react";

export type StoryChapter = { title: string; photos: { id: string; src: string }[] };
export type StoryProps = {
  title: string;
  cover: string | null;
  chapters: StoryChapter[];
  theme?: { accent: string; paper: string; ink: string } | null;
  endActions?: React.ReactNode;
  onClose: () => void;
  onComplete?: () => void;
};

type Slide =
  | { kind: "cover"; chapter: -1; src: string | null }
  | { kind: "chapter"; chapter: number; title: string; count: number; src: string | null }
  | { kind: "photo"; chapter: number; src: string; i: number }
  | { kind: "end"; chapter: number };

const DUR = { cover: 3200, chapter: 2200, photo: 3800, end: 0 } as const;

export default function StoryViewer({ title, cover, chapters, theme, endActions, onClose, onComplete }: StoryProps) {
  const slides = useMemo<Slide[]>(() => {
    const s: Slide[] = [{ kind: "cover", chapter: -1, src: cover }];
    chapters.forEach((c, ci) => {
      s.push({ kind: "chapter", chapter: ci, title: c.title, count: c.photos.length, src: c.photos[0]?.src ?? null });
      c.photos.forEach((p, i) => s.push({ kind: "photo", chapter: ci, src: p.src, i }));
    });
    s.push({ kind: "end", chapter: chapters.length - 1 });
    return s;
  }, [chapters, cover]);

  const [idx, setIdx] = useState(0);
  const [paused, setPaused] = useState(false);
  const [elapsed, setElapsed] = useState(0);
  const start = useRef(0);
  const holdTimer = useRef<ReturnType<typeof setTimeout> | null>(null);
  const touchY = useRef<number | null>(null);
  const done = useRef(false);
  const slide = slides[idx];
  const dur = DUR[slide.kind];

  const go = useCallback((n: number) => { setIdx((i) => Math.max(0, Math.min(slides.length - 1, i + n))); setElapsed(0); }, [slides.length]);

  // Timer: advance when the slide's duration elapses (paused while holding).
  useEffect(() => {
    if (slide.kind === "end") { if (!done.current) { done.current = true; onComplete?.(); } return; }
    if (paused) return;
    start.current = performance.now() - elapsed;
    let raf = 0;
    const tick = (t: number) => {
      const e = t - start.current;
      if (e >= dur) { go(1); return; }
      setElapsed(e);
      raf = requestAnimationFrame(tick);
    };
    raf = requestAnimationFrame(tick);
    return () => cancelAnimationFrame(raf);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [idx, paused, dur, go, slide.kind]);

  // Preload the next two images.
  useEffect(() => {
    for (const k of [1, 2]) { const n = slides[idx + k]; if (n && "src" in n && n.src) { const im = new Image(); im.src = n.src; } }
  }, [idx, slides]);

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.key === "ArrowRight" || e.key === " ") go(1);
      else if (e.key === "ArrowLeft") go(-1);
      else if (e.key === "Escape") onClose();
    };
    window.addEventListener("keydown", onKey);
    document.body.style.overflow = "hidden";
    return () => { window.removeEventListener("keydown", onKey); document.body.style.overflow = ""; };
  }, [go, onClose]);

  const down = (e: React.PointerEvent) => {
    touchY.current = e.clientY;
    holdTimer.current = setTimeout(() => setPaused(true), 220);
  };
  const up = (e: React.PointerEvent) => {
    if (holdTimer.current) clearTimeout(holdTimer.current);
    const dy = touchY.current === null ? 0 : e.clientY - touchY.current;
    touchY.current = null;
    if (paused) { setPaused(false); return; }
    if (dy > 90) { onClose(); return; }                     // swipe down to close
    const x = e.clientX / window.innerWidth;
    go(x < 0.3 ? -1 : 1);
  };

  // Progress: one segment per chapter (plus cover), filled by position inside the chapter.
  const segments = [-1, ...chapters.map((_, i) => i)];
  const fill = (seg: number) => {
    if (slide.kind === "end") return 1;
    const curSeg = slide.chapter;
    if (seg < curSeg) return 1;
    if (seg > curSeg) return 0;
    if (seg === -1) return Math.min(1, elapsed / dur);
    const ch = chapters[seg];
    const total = ch.photos.length + 1;
    const pos = slide.kind === "chapter" ? 0 : (slide as { i: number }).i + 1;
    return Math.min(1, (pos + elapsed / Math.max(1, dur)) / total);
  };

  const accent = theme?.accent ?? "#7c3aed";
  const kb = idx % 4;  // vary the slow zoom direction per photo

  return (
    <div className="story" role="dialog" aria-label={`${title} story`} onPointerDown={down} onPointerUp={up}
         style={{ ["--story-accent" as string]: accent } as React.CSSProperties}>
      <div className="story-bars" aria-hidden>
        {segments.map((sg) => <i key={sg}><b style={{ transform: `scaleX(${fill(sg)})` }} /></i>)}
      </div>
      <div className="story-top">
        <span className="story-title">{title}</span>
        <button className="story-x" aria-label="Close story" onPointerDown={(e) => e.stopPropagation()} onPointerUp={(e) => { e.stopPropagation(); onClose(); }}>✕</button>
      </div>

      {"src" in slide && slide.src && <div key={`bg-${idx}`} className="story-bg" style={{ backgroundImage: `url(${slide.src})` }} aria-hidden />}

      {slide.kind === "cover" && (
        <div className="story-slide story-cover" key={idx}>
          {slide.src && <img src={slide.src} alt="" className={`kb kb-${kb}`} style={{ animationDuration: `${dur}ms` }} />}
          <div className="story-cover-cap"><span>The album</span><h2>{title}</h2></div>
        </div>
      )}
      {slide.kind === "chapter" && (
        <div className="story-slide story-chapter" key={idx}>
          <span className="story-chapter-n">Chapter {slide.chapter + 1}</span>
          <h2>{slide.title}</h2>
          <span className="story-chapter-c">{slide.count} {slide.count === 1 ? "photo" : "photos"}</span>
        </div>
      )}
      {slide.kind === "photo" && (
        <div className="story-slide story-photo" key={idx}>
          <img src={slide.src} alt="" className={`kb kb-${kb}`} style={{ animationDuration: `${dur + 400}ms`, animationPlayState: paused ? "paused" : "running" }} />
        </div>
      )}
      {slide.kind === "end" && (
        <div className="story-slide story-end" key={idx} onPointerDown={(e) => e.stopPropagation()} onPointerUp={(e) => e.stopPropagation()}>
          <h2>That&apos;s the album ✨</h2>
          <p>{chapters.reduce((n, c) => n + c.photos.length, 0)} moments from {title}</p>
          <div className="story-actions">
            <button className="btn btn-ghost story-btn" onClick={() => { done.current = false; setIdx(0); setElapsed(0); }}>Watch again</button>
            {endActions}
          </div>
        </div>
      )}
      {paused && <span className="story-paused" aria-live="polite">Paused</span>}
    </div>
  );
}
