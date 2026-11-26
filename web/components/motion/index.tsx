"use client";
// Motion primitives (Framer Motion). Used on the website and the host app ONLY:
// guest (/g) and elder (/r) pages stay library-free so they load fast on cheap phones.
import {
  AnimatePresence, MotionConfig, animate, motion, useInView, useMotionValue, useReducedMotion, useSpring, useTransform,
  type HTMLMotionProps, type PanInfo,
} from "framer-motion";
import { useEffect, useRef } from "react";

export { AnimatePresence, motion };
export const EASE = [0.22, 1, 0.36, 1] as const;
export const SPRING = { type: "spring", stiffness: 380, damping: 30 } as const;

/** Honour the OS "reduce motion" setting everywhere below. */
export function MotionRoot({ children }: { children: React.ReactNode }) {
  return <MotionConfig reducedMotion="user" transition={{ ease: EASE, duration: 0.5 }}>{children}</MotionConfig>;
}

/** Headline that rises in word by word. */
export function WordReveal({ text, className, delay = 0, highlight }: { text: string; className?: string; delay?: number; highlight?: string }) {
  const words = text.split(" ");
  const hi = new Set((highlight ?? "").split(" ").filter(Boolean));
  return (
    <span className={className} aria-label={text}>
      {words.map((w, i) => (
        <span key={i} aria-hidden style={{ display: "inline-block", overflow: "hidden", verticalAlign: "top", paddingBottom: "0.08em" }}>
          <motion.span
            style={{ display: "inline-block" }}
            className={hi.has(w.replace(/[.,]/g, "")) ? "shine" : undefined}
            initial={{ y: "110%", rotate: 6 }}
            animate={{ y: "0%", rotate: 0 }}
            transition={{ duration: 0.8, ease: EASE, delay: delay + i * 0.06 }}
          >{w}&nbsp;</motion.span>
        </span>
      ))}
    </span>
  );
}

/** Fades/rises into view once. */
export function FadeUp({ children, delay = 0, y = 28, className, ...rest }: { children: React.ReactNode; delay?: number; y?: number; className?: string } & HTMLMotionProps<"div">) {
  return (
    <motion.div className={className} initial={{ opacity: 0, y }} whileInView={{ opacity: 1, y: 0 }}
      viewport={{ once: true, margin: "-60px" }} transition={{ duration: 0.7, ease: EASE, delay }} {...rest}>
      {children}
    </motion.div>
  );
}

export const stagger = { hidden: {}, show: { transition: { staggerChildren: 0.08, delayChildren: 0.05 } } };
export const item = { hidden: { opacity: 0, y: 24, scale: 0.98 }, show: { opacity: 1, y: 0, scale: 1, transition: { duration: 0.55, ease: EASE } } };

export function Stagger({ children, className, inView = true }: { children: React.ReactNode; className?: string; inView?: boolean }) {
  return inView
    ? <motion.div className={className} variants={stagger} initial="hidden" whileInView="show" viewport={{ once: true, margin: "-40px" }}>{children}</motion.div>
    : <motion.div className={className} variants={stagger} initial="hidden" animate="show">{children}</motion.div>;
}

export function StaggerItem({ children, className, ...rest }: { children: React.ReactNode; className?: string } & HTMLMotionProps<"div">) {
  return <motion.div className={className} variants={item} {...rest}>{children}</motion.div>;
}

/** Number that springs up to its value when visible (and re-animates on change). */
export function Counter({ value, className }: { value: number; className?: string }) {
  const ref = useRef<HTMLSpanElement>(null);
  const seen = useInView(ref, { once: true });
  const reduce = useReducedMotion();
  const prev = useRef(0);
  useEffect(() => {
    if (!seen || !ref.current) return;
    if (reduce) { ref.current.textContent = String(value); prev.current = value; return; }
    const c = animate(prev.current, value, { duration: 1.1, ease: EASE, onUpdate: (v) => { if (ref.current) ref.current.textContent = String(Math.round(v)); } });
    prev.current = value;
    return () => c.stop();
  }, [seen, value, reduce]);
  return <span ref={ref} className={className}>0</span>;
}

/** Element drifts toward the pointer (CTA buttons). */
export function Magnetic({ children, strength = 0.25 }: { children: React.ReactNode; strength?: number }) {
  const x = useSpring(0, { stiffness: 220, damping: 18 }), y = useSpring(0, { stiffness: 220, damping: 18 });
  return (
    <motion.span style={{ x, y, display: "inline-block" }}
      onPointerMove={(e) => {
        if (e.pointerType !== "mouse") return;
        const r = e.currentTarget.getBoundingClientRect();
        x.set((e.clientX - r.left - r.width / 2) * strength); y.set((e.clientY - r.top - r.height / 2) * strength);
      }}
      onPointerLeave={() => { x.set(0); y.set(0); }}>
      {children}
    </motion.span>
  );
}

/** 3D tilt following the pointer, with a moving glare. */
export function Tilt({ children, className, max = 10 }: { children: React.ReactNode; className?: string; max?: number }) {
  const px = useMotionValue(0.5), py = useMotionValue(0.5);
  const rx = useSpring(useTransform(py, [0, 1], [max, -max]), { stiffness: 150, damping: 18 });
  const ry = useSpring(useTransform(px, [0, 1], [-max, max]), { stiffness: 150, damping: 18 });
  const glare = useTransform([px, py] as never, ([a, b]: number[]) => `radial-gradient(circle at ${a * 100}% ${b * 100}%, rgba(255,255,255,.35), transparent 55%)`);
  return (
    <motion.div className={className} style={{ rotateX: rx, rotateY: ry, transformPerspective: 900, transformStyle: "preserve-3d" }}
      onPointerMove={(e) => { const r = e.currentTarget.getBoundingClientRect(); px.set((e.clientX - r.left) / r.width); py.set((e.clientY - r.top) / r.height); }}
      onPointerLeave={() => { px.set(0.5); py.set(0.5); }}>
      {children}
      <motion.span aria-hidden style={{ position: "absolute", inset: 0, borderRadius: "inherit", background: glare, pointerEvents: "none", mixBlendMode: "soft-light" }} />
    </motion.div>
  );
}

/** Bottom sheet: springs up, drag down (or tap outside) to dismiss. */
export function Sheet({ open, onClose, children, label }: { open: boolean; onClose: () => void; children: React.ReactNode; label: string }) {
  return (
    <AnimatePresence>
      {open && (
        <motion.div key="scrim" className="scrim" onClick={onClose} initial={{ opacity: 0 }} animate={{ opacity: 1 }} exit={{ opacity: 0 }}>
          <motion.div role="dialog" aria-modal="true" aria-label={label} className="card sheet sheet-m" onClick={(e) => e.stopPropagation()}
            initial={{ y: "100%" }} animate={{ y: 0 }} exit={{ y: "100%" }} transition={SPRING}
            drag="y" dragConstraints={{ top: 0, bottom: 0 }} dragElastic={{ top: 0, bottom: 0.6 }}
            onDragEnd={(_e: unknown, info: PanInfo) => { if (info.offset.y > 120 || info.velocity.y > 600) onClose(); }}>
            <div className="grabber" />
            {children}
          </motion.div>
        </motion.div>
      )}
    </AnimatePresence>
  );
}

/** Toast that springs in from below and out again. */
export function Toast({ text }: { text: string }) {
  return (
    <AnimatePresence>
      {text && (
        <motion.div key={text} className="toast toast-m" role="status"
          initial={{ opacity: 0, y: 24, scale: 0.9, x: "-50%" }} animate={{ opacity: 1, y: 0, scale: 1, x: "-50%" }}
          exit={{ opacity: 0, y: 12, scale: 0.95, x: "-50%" }} transition={SPRING}>{text}</motion.div>
      )}
    </AnimatePresence>
  );
}
