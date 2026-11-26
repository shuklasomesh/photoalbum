"use client";
import axios from "axios";
import Link from "next/link";
import { useCallback, useEffect, useState } from "react";
import { BRAND } from "@/lib/brand";
import { api, authHeaders, safeGet, safeSet } from "@/lib/api";
import { IconLogout, IconPlus } from "@/lib/icons";
import { AnimatePresence, Counter, Stagger, StaggerItem, motion } from "@/components/motion";

type Album = { id: string; title: string; eventType: string; photoCount: number; guestCount: number; coverUrl: string | null };

const EVENT_TYPES = [
  { id: "birthday", label: "Birthday" }, { id: "wedding", label: "Wedding" },
  { id: "family", label: "Family gathering" }, { id: "other", label: "Something else" },
];

function errText(e: unknown): string {
  if (axios.isAxiosError(e)) {
    const code = e.response?.data?.code as string | undefined;
    if (code === "otp_rate_limited") return "Too many tries. Please wait 10 minutes.";
    if (code === "invalid_code") return "That code is wrong or has expired.";
    if (code === "invalid_phone") return "Enter a valid 10-digit mobile number.";
    if (code === "otp_unavailable") return "SMS is not set up on this server yet.";
    return e.response?.data?.message ?? "Something went wrong.";
  }
  return "Something went wrong.";
}

export default function AlbumsPage() {
  const [authed, setAuthed] = useState<boolean | null>(null);
  const [albums, setAlbums] = useState<Album[]>([]);
  const [creating, setCreating] = useState(false);
  const [title, setTitle] = useState("");
  const [eventType, setEventType] = useState("birthday");
  const [err, setErr] = useState("");

  const load = useCallback(async () => {
    try { const r = await api.get<Album[]>("/albums", { headers: authHeaders() }); setAlbums(r.data); setAuthed(true); }
    catch { safeSet("token", null); window.location.href = "/login"; }
  }, []);
  useEffect(() => { if (safeGet("token")) void load(); else window.location.href = "/login"; }, [load]);

  const create = async () => {
    setErr("");
    try { const r = await api.post<Album>("/albums", { title, eventType }, { headers: authHeaders() }); window.location.href = `/albums/${r.data.id}`; }
    catch (e) { setErr(errText(e)); }
  };
  const logout = async () => {
    try { await api.post("/auth/logout", null, { headers: authHeaders() }); } catch { /* ignore */ }
    safeSet("token", null); window.location.href = "/";
  };

  if (authed === null) return <div className="page"><div className="skeleton" style={{ height: 220, borderRadius: 24 }} /></div>;
  if (!authed) return <div className="page"><div className="skeleton" style={{ height: 220, borderRadius: 24 }} /></div>;

  return (
    <div className="page fade-in">
      <div className="row between">
        <div><div className="eyebrow">{BRAND.name}</div><h1 className="title">Your albums</h1></div>
        <button className="icon-btn" aria-label="Sign out" onClick={logout}><IconLogout /></button>
      </div>

      {albums.length === 0 && !creating && (
        <div className="card flat" style={{ textAlign: "center", padding: 32, marginTop: 16 }}>
          <div className="collage" style={{ height: 150 }} aria-hidden><i /><i /><i /></div>
          <h2 className="title">Start your first album</h2>
          <p className="muted">One album per event works best: a birthday, a wedding function, a family get-together.</p>
        </div>
      )}

      <Stagger className="stack" inView={false}>
        {albums.map((a) => (
          <StaggerItem key={a.id} whileHover={{ y: -4 }} whileTap={{ scale: 0.98 }}>
            <Link href={`/albums/${a.id}`} className="card-link" style={{ display: "block" }}>
              <div className="cover">
                {a.coverUrl && <motion.img src={a.coverUrl} alt="" initial={{ scale: 1.12 }} animate={{ scale: 1 }} transition={{ duration: 1.2 }} />}
                <div className="cap">
                  <div className="title">{a.title}</div>
                  <div className="small" style={{ opacity: .9 }}><Counter value={a.photoCount} /> {a.photoCount === 1 ? "photo" : "photos"} · <Counter value={a.guestCount} /> {a.guestCount === 1 ? "guest" : "guests"}</div>
                </div>
              </div>
            </Link>
          </StaggerItem>
        ))}
      </Stagger>

      <AnimatePresence>
      {creating && (
        <motion.div key="new" className="card stack" style={{ marginTop: 16 }} initial={{ opacity: 0, y: 30, scale: 0.97 }} animate={{ opacity: 1, y: 0, scale: 1 }} exit={{ opacity: 0, y: 20 }} transition={{ type: "spring", stiffness: 300, damping: 26 }}>
          <h2 className="title">New album</h2>
          <label className="field"><span>Name</span>
            <input className="input" type="text" placeholder="Riya turns 5" maxLength={80} value={title} onChange={(e) => setTitle(e.target.value)} autoFocus />
          </label>
          <div className="field"><span>What&apos;s the occasion?</span>
            <div className="segmented">
              {EVENT_TYPES.map((t) => <button key={t.id} className="chip" aria-pressed={eventType === t.id} onClick={() => setEventType(t.id)}>{t.label}</button>)}
            </div>
          </div>
          <button className="btn btn-primary btn-block" disabled={!title.trim()} onClick={create}>Create album</button>
          <button className="btn btn-ghost btn-block" onClick={() => setCreating(false)}>Cancel</button>
          {err && <div className="alert err">{err}</div>}
        </motion.div>
      )}
      </AnimatePresence>

      {!creating && (
        <div className="dock"><div className="dock-inner">
          <motion.button className="btn btn-primary btn-hero" onClick={() => setCreating(true)} whileTap={{ scale: 0.96 }} initial={{ y: 80 }} animate={{ y: 0 }} transition={{ type: "spring", stiffness: 260, damping: 22, delay: 0.2 }}><IconPlus /> New album</motion.button>
        </div></div>
      )}
    </div>
  );
}
