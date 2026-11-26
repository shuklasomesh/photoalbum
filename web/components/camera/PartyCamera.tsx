"use client";
// Party Camera: a disposable film camera in the browser. Loaded only when a guest opens it,
// so the guest page stays light. No preview after a shot (like real film): it "develops" later.
import axios from "axios";
import { useCallback, useEffect, useRef, useState } from "react";
import { api } from "@/lib/api";
import { developFilm } from "@/lib/film";
import type { Dict } from "@/lib/i18n";

type Props = { token: string; guestId: string; left: number; t: Dict; onClose: (left: number) => void };

export default function PartyCamera({ token, guestId, left: initialLeft, t, onClose }: Props) {
  const video = useRef<HTMLVideoElement>(null);
  const stream = useRef<MediaStream | null>(null);
  const [facing, setFacing] = useState<"environment" | "user">("environment");
  const [left, setLeft] = useState(initialLeft);
  const [flash, setFlash] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  const [pending, setPending] = useState(0);
  const queue = useRef<Promise<void>>(Promise.resolve());

  const start = useCallback(async (mode: "environment" | "user") => {
    stream.current?.getTracks().forEach((tr) => tr.stop());
    if (!navigator.mediaDevices?.getUserMedia) { setError(t.cameraUnsupported); return; }
    try {
      const s = await navigator.mediaDevices.getUserMedia({ audio: false, video: { facingMode: mode, width: { ideal: 1920 }, height: { ideal: 1440 } } });
      stream.current = s;
      if (video.current) { video.current.srcObject = s; await video.current.play().catch(() => {}); }
    } catch (e) {
      setError(e instanceof DOMException && e.name === "NotAllowedError" ? t.cameraDenied : t.cameraUnsupported);
    }
  }, [t]);

  useEffect(() => { void start(facing); return () => stream.current?.getTracks().forEach((tr) => tr.stop()); }, [facing, start]);

  const shoot = async () => {
    const v = video.current;
    if (!v || busy || left <= 0 || !v.videoWidth) return;
    setBusy(true);
    setFlash(true); setTimeout(() => setFlash(false), 260);
    navigator.vibrate?.(25);
    const k = Math.min(1, 2048 / Math.max(v.videoWidth, v.videoHeight));
    const c = document.createElement("canvas");
    c.width = Math.round(v.videoWidth * k); c.height = Math.round(v.videoHeight * k);
    const ctx = c.getContext("2d", { willReadFrequently: true })!;
    if (facing === "user") { ctx.translate(c.width, 0); ctx.scale(-1, 1); }   // selfies are not mirrored on paper
    ctx.drawImage(v, 0, 0, c.width, c.height);
    ctx.setTransform(1, 0, 0, 1, 0, 0);
    developFilm(ctx, c.width, c.height);
    const blob = await new Promise<Blob>((res) => c.toBlob((b) => res(b!), "image/jpeg", 0.9));
    setLeft((n) => n - 1);
    setBusy(false);
    setPending((n) => n + 1);
    queue.current = queue.current.then(async () => {
      for (let attempt = 0; attempt < 3; attempt++) {
        try {
          const form = new FormData(); form.append("file", blob, "shot.jpg");
          const r = await api.post(`/contribute/${token}/camera/shots`, form, { headers: { "X-Guest-Id": guestId } });
          setLeft(r.data.left);
          break;
        } catch (e) {
          if (axios.isAxiosError(e) && e.response?.status === 409) { setLeft(0); break; }
          await new Promise((r) => setTimeout(r, 800 * (attempt + 1)));
        }
      }
      setPending((n) => n - 1);
    });
  };

  const close = async () => { await queue.current; onClose(left); };

  return (
    <div className="pcam" role="dialog" aria-label={t.cameraTitle}>
      <div className="pcam-top">
        <button className="pcam-btn" onClick={close} aria-label="Close">✕</button>
        <div className="pcam-counter" aria-live="polite"><b data-testid="shots-left">{left}</b><span>{t.shotsLeft}</span></div>
        <button className="pcam-btn" onClick={() => setFacing((f) => (f === "environment" ? "user" : "environment"))} aria-label="Flip camera">⟲</button>
      </div>
      <div className="pcam-finder">
        <video ref={video} playsInline muted className={facing === "user" ? "mirror" : ""} />
        <div className="pcam-frame" aria-hidden />
        {flash && <div className="pcam-flash" aria-hidden />}
        {error && <div className="pcam-error">{error}</div>}
        {left <= 0 && !error && (
          <div className="pcam-done">
            <b>{t.rollFinished}</b>
            <span>{t.rollDevelops}</span>
            <button className="btn btn-primary" onClick={close}>{t.done}</button>
          </div>
        )}
      </div>
      <div className="pcam-bottom">
        <span className="pcam-note">{pending > 0 ? t.saving : t.noPeeking}</span>
        <button className="pcam-shutter" onClick={shoot} disabled={busy || left <= 0 || !!error} aria-label={t.takePhoto} />
        <span className="pcam-note" />
      </div>
    </div>
  );
}
