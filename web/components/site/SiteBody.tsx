"use client";
import Link from "next/link";
import { useEffect, useRef, useState } from "react";
import { motion, useInView, useMotionValue, useScroll, useSpring, useTransform } from "framer-motion";
import { NavCta } from "@/components/NavCta";
import { BRAND } from "@/lib/brand";
import { AnimatePresence, Counter, EASE, FadeUp, Magnetic, MotionRoot, Stagger, StaggerItem, Tilt, WordReveal } from "@/components/motion";

const LOOKS: [string, string][] = [
  ["Golden", "linear-gradient(135deg,#ffe066,#f59f00)"], ["Moss", "linear-gradient(135deg,#8ce99a,#2b8a3e)"],
  ["Neon Night", "linear-gradient(135deg,#9775fa,#e64980)"], ["Glow", "linear-gradient(135deg,#ffd43b,#e8590c)"],
  ["Sunset", "linear-gradient(135deg,#ffc078,#f76707)"], ["Vivid", "linear-gradient(135deg,#f783ac,#4dabf7)"],
  ["Rain", "linear-gradient(135deg,#a5d8ff,#495057)"], ["Film '98", "linear-gradient(135deg,#e9d8a6,#94733e)"],
  ["Sepia", "linear-gradient(135deg,#d6b48a,#6f4e37)"], ["Pastel", "linear-gradient(135deg,#ffdeeb,#d0bfff)"], ["Noir", "linear-gradient(135deg,#dee2e6,#212529)"],
];
const STEPS = [
  { n: "01", t: "Share one QR", d: "Print it on the welcome board or drop the link in the family WhatsApp group.", i: "▦" },
  { n: "02", t: "Guests tap and add", d: "No app, no sign-up, no compression. Original photos, straight from their phones.", i: "↑" },
  { n: "03", t: "The album builds itself", d: "Duplicates and blurry shots set aside, best moments up front, chapters named for you.", i: "✦" },
];
const PROMISES = [
  ["No face recognition", "We never identify, tag or group people. AI only detects where faces are, in memory, to keep its hands off them."],
  ["Never trains AI", "Your photos are never used to train any model."],
  ["Originals kept", "Every edit is reversible. The original is never overwritten."],
  ["Faces never altered", "AI may remove a chair, never change a face. Every AI edit is labelled."],
];
const FAQ = [
  ["Do my guests need to install anything?", "No. They scan a QR code or tap a link, tick one box and choose photos. That's it."],
  ["Will photos lose quality like on WhatsApp?", "No. We keep the original file, byte for byte. Family can save the originals back to their gallery."],
  ["Which languages does it support?", "English everywhere, with a one-tap Hindi option on the guest and family pages."],
  ["What does the AI do, exactly?", "It picks the best photos and builds the album, removes an object you paint over, and cuts out backgrounds. It refuses to touch faces, and every AI result is labelled and can be undone."],
  ["Who can see the photos?", "Only people you give a link to. Guest links can add photos; family links can view and save. You can switch a link off at any time."],
];

function ScrollBar() {
  const { scrollYProgress } = useScroll();
  const scaleX = useSpring(scrollYProgress, { stiffness: 140, damping: 30 });
  return <motion.div className="scroll-bar" style={{ scaleX }} aria-hidden />;
}

function Hero() {
  const ref = useRef<HTMLDivElement>(null);
  const { scrollYProgress } = useScroll({ target: ref, offset: ["start start", "end start"] });
  const y1 = useTransform(scrollYProgress, [0, 1], [0, -140]);
  const y2 = useTransform(scrollYProgress, [0, 1], [0, -60]);
  const y3 = useTransform(scrollYProgress, [0, 1], [0, -200]);
  const rot = useTransform(scrollYProgress, [0, 1], [0, -10]);
  return (
    <section className="hero site-wrap" ref={ref}>
      <div className="hero-copy">
        <motion.span className="pill accent hero-pill" initial={{ opacity: 0, y: -10 }} animate={{ opacity: 1, y: 0 }} transition={{ duration: 0.6, ease: EASE }}>
          ✦ For birthdays, weddings and every family get-together
        </motion.span>
        <h1 className="hero-title"><WordReveal text="Every guest's photos. One beautiful album." highlight="One beautiful album" delay={0.1} /></h1>
        <FadeUp delay={0.55} y={16}><p className="lead hero-lead">Share one QR code. Guests add photos without an app or an account. The album picks the best shots and builds itself, so you can enjoy the party.</p></FadeUp>
        <FadeUp delay={0.7} y={16} className="hero-ctas"><Magnetic><NavCta big /></Magnetic><a href="#how" className="btn btn-ghost">See how it works</a></FadeUp>
        <FadeUp delay={0.85} y={8}><p className="muted small">Free to start · Hindi &amp; English · Originals never compressed</p></FadeUp>
      </div>
      <div className="hero-art" aria-hidden>
        <motion.div className="float-card c1" style={{ y: y1, rotate: rot }} initial={{ opacity: 0, x: -40 }} animate={{ opacity: 1, x: 0 }} transition={{ delay: 0.4, duration: 0.9, ease: EASE }}><i /><span>Golden hour</span></motion.div>
        <motion.div className="float-card c2" style={{ y: y3 }} initial={{ opacity: 0, x: 40 }} animate={{ opacity: 1, x: 0 }} transition={{ delay: 0.55, duration: 0.9, ease: EASE }}><i /><span>Cake time</span></motion.div>
        <motion.div className="float-card c3" style={{ y: y2 }} initial={{ opacity: 0, y: 40 }} animate={{ opacity: 1, y: 0 }} transition={{ delay: 0.7, duration: 0.9, ease: EASE }}><i /><span>Dance floor</span></motion.div>
        <motion.div className="phone-wrap" initial={{ opacity: 0, y: 60, scale: 0.92 }} animate={{ opacity: 1, y: 0, scale: 1 }} transition={{ delay: 0.25, type: "spring", stiffness: 120, damping: 18 }}>
          <Tilt className="phone">
            <div className="phone-notch" />
            <div className="phone-body">
              <span className="eyebrow">You&apos;re invited</span>
              <b className="phone-title">Maya turns 30</b>
              <Stagger className="phone-grid" inView={false}>{Array.from({ length: 6 }).map((_, i) => <StaggerItem key={i}><i /></StaggerItem>)}</Stagger>
              <motion.div className="phone-btn" animate={{ scale: [1, 1.04, 1] }} transition={{ duration: 2.2, repeat: Infinity, ease: "easeInOut" }}>+ Add your photos</motion.div>
            </div>
          </Tilt>
        </motion.div>
        <motion.div className="toast-chip" initial={{ opacity: 0, y: 30 }} animate={{ opacity: 1, y: 0 }} transition={{ delay: 1.1, type: "spring", stiffness: 200, damping: 16 }}>
          ✓ <Counter value={23} /> guests added <Counter value={128} /> photos
        </motion.div>
      </div>
    </section>
  );
}

function Steps() {
  return (
    <section id="how" className="site-wrap section">
      <FadeUp><span className="eyebrow">How it works</span><h2 className="section-title">Three steps. Zero chasing.</h2></FadeUp>
      <Stagger className="steps-grid">
        {STEPS.map((s) => (
          <StaggerItem key={s.n} className="step-card" whileHover={{ y: -8, transition: { type: "spring", stiffness: 300, damping: 20 } }}>
            <div className="row between"><span className="step-n">{s.n}</span><motion.span className="step-ico" whileHover={{ rotate: 20, scale: 1.2 }}>{s.i}</motion.span></div>
            <h3>{s.t}</h3><p className="muted">{s.d}</p>
          </StaggerItem>
        ))}
      </Stagger>
    </section>
  );
}

/** Drag the handle to compare. Auto-hints once until the visitor touches it. */
function AiCompare() {
  const box = useRef<HTMLDivElement>(null);
  const pos = useMotionValue(70);
  const smooth = useSpring(pos, { stiffness: 300, damping: 30 });
  const clip = useTransform(smooth, (v) => `inset(0 0 0 ${v}%)`);
  const left = useTransform(smooth, (v) => `${v}%`);
  const inView = useInView(box, { once: true, margin: "-120px" });
  const [touched, setTouched] = useState(false);
  useEffect(() => {
    if (!inView || touched) return;
    const seq = [70, 25, 60, 40];
    let i = 0;
    const t = setInterval(() => { pos.set(seq[i++ % seq.length]); if (i > 6) clearInterval(t); }, 900);
    return () => clearInterval(t);
  }, [inView, touched, pos]);
  const move = (clientX: number) => {
    const r = box.current!.getBoundingClientRect();
    pos.set(Math.max(2, Math.min(98, ((clientX - r.left) / r.width) * 100)));
  };
  return (
    <div className="demo-frame compare" ref={box}
      onPointerDown={(e) => { setTouched(true); (e.target as HTMLElement).setPointerCapture?.(e.pointerId); move(e.clientX); }}
      onPointerMove={(e) => { if (e.buttons === 1) move(e.clientX); }}
      role="slider" aria-label="Before and after AI object removal" aria-valuemin={0} aria-valuemax={100} aria-valuenow={Math.round(pos.get())}
      tabIndex={0} onKeyDown={(e) => { setTouched(true); if (e.key === "ArrowLeft") pos.set(Math.max(2, pos.get() - 5)); if (e.key === "ArrowRight") pos.set(Math.min(98, pos.get() + 5)); }}>
      <div className="demo-before"><span className="demo-obj" /></div>
      <motion.div className="demo-after-static" style={{ clipPath: clip }} />
      <motion.div className="compare-handle" style={{ left }}><span>⟷</span></motion.div>
      <span className="demo-label l">Before</span><span className="demo-label r">After · AI</span>
      <span className="demo-tag">✦ OBJECT REMOVED WITH AI</span>
    </div>
  );
}

/** Elder flow: tap → photos fly into the Gallery. Loops while visible. */
function ElderDemo() {
  const ref = useRef<HTMLDivElement>(null);
  const inView = useInView(ref, { margin: "-80px" });
  const [cycle, setCycle] = useState(0);
  const [saved, setSaved] = useState(false);
  useEffect(() => {
    if (!inView) return;
    setSaved(false);
    const a = setTimeout(() => setSaved(true), 1400);
    const b = setTimeout(() => setCycle((c) => c + 1), 4600);
    return () => { clearTimeout(a); clearTimeout(b); };
  }, [inView, cycle]);
  return (
    <div className="elder-demo" ref={ref}>
      <div className="phone small-phone">
        <div className="phone-notch" />
        <div className="phone-body">
          <span className="eyebrow">Photos for you</span>
          <b className="phone-title">Maya turns 30</b>
          <div className="phone-grid">
            {Array.from({ length: 6 }).map((_, i) => (
              <motion.i key={`${cycle}-${i}`} initial={{ opacity: 0, scale: 0.6 }}
                animate={saved ? { x: 90, y: 230, scale: 0.15, opacity: 0 } : { opacity: 1, scale: 1, x: 0, y: 0 }}
                transition={saved ? { delay: i * 0.08, duration: 0.7, ease: EASE } : { delay: i * 0.05, type: "spring", stiffness: 260, damping: 18 }} />
            ))}
          </div>
          <motion.div className="phone-btn" animate={saved ? { scale: [1, 0.94, 1] } : { scale: [1, 1.04, 1] }} transition={saved ? { duration: 0.3 } : { duration: 2, repeat: Infinity }}>
            {saved ? "✓ Saved to Gallery" : "Save photos to my phone"}
          </motion.div>
        </div>
      </div>
      <motion.div className="gallery-chip" animate={saved ? { scale: [1, 1.25, 1], rotate: [0, -6, 0] } : { scale: 1 }} transition={{ delay: 0.9, duration: 0.5 }}>
        <span>🖼</span> Gallery {saved && <motion.b initial={{ scale: 0 }} animate={{ scale: 1 }} transition={{ delay: 1, type: "spring" }}>+6</motion.b>}
      </motion.div>
    </div>
  );
}

function Faq() {
  const [open, setOpen] = useState<number | null>(0);
  return (
    <section className="site-wrap section faq">
      <FadeUp><h2 className="section-title">Questions</h2></FadeUp>
      {FAQ.map(([q, a], i) => (
        <div key={q} className="faq-item">
          <button className="faq-q" aria-expanded={open === i} onClick={() => setOpen(open === i ? null : i)}>
            {q}<motion.span animate={{ rotate: open === i ? 45 : 0 }} transition={{ type: "spring", stiffness: 300, damping: 20 }}>+</motion.span>
          </button>
          <AnimatePresence initial={false}>
            {open === i && (
              <motion.div key="a" initial={{ height: 0, opacity: 0 }} animate={{ height: "auto", opacity: 1 }} exit={{ height: 0, opacity: 0 }} transition={{ duration: 0.35, ease: EASE }} style={{ overflow: "hidden" }}>
                <p className="muted" style={{ margin: "0 0 18px" }}>{a}</p>
              </motion.div>
            )}
          </AnimatePresence>
        </div>
      ))}
    </section>
  );
}

export default function SiteBody() {
  return (
    <MotionRoot>
      <div className="site">
        <ScrollBar />
        <header className="site-nav">
          <div className="site-wrap row between">
            <Link href="/" className="logo"><span className="logo-mark" aria-hidden>✦</span> {BRAND.name}</Link>
            <nav className="row nav-links"><a href="#how">How it works</a><a href="#ai">Honest AI</a><a href="#privacy">Privacy</a></nav>
            <NavCta />
          </div>
        </header>
        <Hero />
        <Steps />
        <section className="looks-band" aria-label="Celebration looks">
          <div className="marquee">{[...LOOKS, ...LOOKS].map(([n, g], i) => <motion.span key={i} className="look-chip" whileHover={{ scale: 1.08, y: -3 }}><i style={{ background: g }} />{n}</motion.span>)}</div>
        </section>
        <section id="ai" className="site-wrap section split">
          <FadeUp>
            <span className="eyebrow">Honest AI</span>
            <h2 className="section-title">Magic, with manners.</h2>
            <p className="lead">Paint over the plastic chair, the stray bag, the exit sign. Gone. Our AI runs on our own servers, refuses to touch faces, labels every result and lets you undo with one tap.</p>
            <Stagger className="ticks">
              {["The album builds itself: best shots picked, chapters named", "Remove objects you paint over", "Cut out the background", "12 film-inspired looks"].map((t) => <StaggerItem key={t} className="tick">{t}</StaggerItem>)}
            </Stagger>
            <p className="muted small" style={{ marginTop: 14 }}>Drag the slider →</p>
          </FadeUp>
          <FadeUp delay={0.1}><AiCompare /></FadeUp>
        </section>
        <section className="site-wrap section split reverse">
          <FadeUp><ElderDemo /></FadeUp>
          <FadeUp delay={0.1}>
            <span className="eyebrow">For grandparents</span>
            <h2 className="section-title">One screen. One big button.</h2>
            <p className="lead">Send the family a link. They tap one button and the original photos land in their gallery. No Drive sign-in, no &ldquo;request access&rdquo;, no app. Works on any phone.</p>
            <p className="muted small">Coming next: voice stories. Grandparents tell the story behind a photo, and it becomes part of the album.</p>
          </FadeUp>
        </section>
        <section id="privacy" className="site-wrap section">
          <FadeUp><span className="eyebrow">Privacy</span><h2 className="section-title">Promises we built into the code.</h2></FadeUp>
          <Stagger className="promise-grid">
            {PROMISES.map(([t, d]) => (
              <StaggerItem key={t} className="promise" whileHover={{ y: -6 }}>
                <motion.span className="promise-ico" initial={{ scale: 0 }} whileInView={{ scale: 1 }} viewport={{ once: true }} transition={{ type: "spring", stiffness: 400, damping: 12, delay: 0.2 }}>✓</motion.span>
                <h3>{t}</h3><p className="muted">{d}</p>
              </StaggerItem>
            ))}
          </Stagger>
        </section>
        <Faq />
        <section className="site-wrap cta-band">
          <FadeUp className="cta-card">
            <motion.div className="cta-glow" animate={{ rotate: 360 }} transition={{ duration: 18, repeat: Infinity, ease: "linear" }} aria-hidden />
            <h2 className="section-title" style={{ color: "#fff", position: "relative" }}>Your next celebration deserves one album.</h2>
            <p style={{ color: "rgba(255,255,255,.85)", position: "relative" }}>Create it in a minute. Share the QR. Enjoy the party.</p>
            <Magnetic><NavCta big /></Magnetic>
          </FadeUp>
        </section>
        <footer className="site-wrap site-foot row between">
          <span className="muted small">© {new Date().getFullYear()} {BRAND.name}</span>
          <span className="muted small">Your photos stay yours.</span>
        </footer>
      </div>
    </MotionRoot>
  );
}
