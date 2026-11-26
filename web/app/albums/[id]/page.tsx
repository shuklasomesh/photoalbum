"use client";
import Link from "next/link";
import QRCode from "qrcode";
import { useParams, useRouter } from "next/navigation";
import { useCallback, useEffect, useState } from "react";
import { api, authHeaders } from "@/lib/api";
import { IconBack, IconCheck, IconCopy, IconDownload, IconPlus, IconQr, IconWhatsapp } from "@/lib/icons";
import { AnimatePresence, Counter, Sheet, motion } from "@/components/motion";

type Summary = { id: string; title: string; photoCount: number; guestCount: number };
type LinkView = { id: string; kind: "contribute" | "receive"; token: string; revoked: boolean };
type AssetView = { id: string; proxyStatus: string; thumbUrl: string | null; width: number | null; height: number | null; edited: boolean; source: string };
type CameraStatus = { shots: number; guests: number; waiting: number; nextDevelop: string | null; revealAt: string | null };

function ShareSheet({ link, title, onClose }: { link: LinkView | null; title: string; onClose: () => void }) {
  const [qr, setQr] = useState("");
  const [copied, setCopied] = useState(false);
  const guest = link?.kind === "contribute";
  const url = link ? `${window.location.origin}/${guest ? "g" : "r"}/${link.token}` : "";
  useEffect(() => { setCopied(false); if (url) QRCode.toDataURL(url, { margin: 1, width: 480, color: { dark: "#1f1a17", light: "#ffffff" } }).then(setQr).catch(() => {}); }, [url]);
  const text = guest ? `Add your photos to "${title}" (no app needed): ${url}` : `Photos from "${title}" are ready. Tap to save them: ${url}`;
  return (
    <Sheet open={!!link} onClose={onClose} label={guest ? "Collect photos" : "Send photos"}>
      <div className="eyebrow">{guest ? "For guests" : "For family"}</div>
      <h2 className="title">{guest ? "Collect photos" : "Send photos"}</h2>
      <p className="muted" style={{ marginTop: 4 }}>{guest ? "Anyone with this code can add photos. No app, no sign-up." : "Anyone with this link can view and save every photo. Share it only with family."}</p>
      {qr && <motion.img src={qr} alt="QR code" width={220} height={220} style={{ margin: "16px auto", borderRadius: 16, border: "1px solid var(--line)", display: "block" }}
        initial={{ scale: 0.6, rotate: -8, opacity: 0 }} animate={{ scale: 1, rotate: 0, opacity: 1 }} transition={{ type: "spring", stiffness: 220, damping: 16, delay: 0.1 }} />}
      <div className="stack">
        <motion.a whileTap={{ scale: 0.97 }} className="btn btn-primary btn-block" href={`https://wa.me/?text=${encodeURIComponent(text)}`} target="_blank" rel="noopener noreferrer"><IconWhatsapp /> Share on WhatsApp</motion.a>
        <motion.button whileTap={{ scale: 0.97 }} className="btn btn-ghost btn-block" onClick={() => { void navigator.clipboard?.writeText(url); setCopied(true); }}>
          <AnimatePresence mode="wait" initial={false}>
            <motion.span key={copied ? "c" : "n"} initial={{ y: 10, opacity: 0 }} animate={{ y: 0, opacity: 1 }} exit={{ y: -10, opacity: 0 }} style={{ display: "inline-flex", gap: 10, alignItems: "center" }}>
              {copied ? <><IconCheck /> Copied</> : <><IconCopy /> Copy link</>}
            </motion.span>
          </AnimatePresence>
        </motion.button>
      </div>
    </Sheet>
  );
}

export default function AlbumPage() {
  const { id } = useParams<{ id: string }>();
  const router = useRouter();
  const [summary, setSummary] = useState<Summary | null>(null);
  const [links, setLinks] = useState<LinkView[]>([]);
  const [assets, setAssets] = useState<AssetView[]>([]);
  const [sheet, setSheet] = useState<LinkView | null>(null);
  const [upload, setUpload] = useState<{ done: number; total: number } | null>(null);
  const [cam, setCam] = useState<CameraStatus | null>(null);

  const load = useCallback(async () => {
    const h = { headers: authHeaders() };
    const [s, l, a] = await Promise.all([
      api.get<Summary>(`/albums/${id}`, h), api.get<LinkView[]>(`/albums/${id}/links`, h), api.get<AssetView[]>(`/albums/${id}/assets`, h),
    ]);
    setSummary(s.data); setLinks(l.data.filter((x) => !x.revoked)); setAssets(a.data);
    api.get<CameraStatus>(`/albums/${id}/camera`, h).then((r) => setCam(r.data)).catch(() => {});
  }, [id]);

  const developNow = async () => {
    await api.post(`/albums/${id}/camera/reveal`, { at: "now" }, { headers: authHeaders() });
    await load();
  };

  useEffect(() => { load().catch(() => router.push("/login")); }, [load, router]);
  useEffect(() => {
    if (!assets.some((a) => a.proxyStatus === "pending")) return;
    const t = setTimeout(() => { void load(); }, 2000);
    return () => clearTimeout(t);
  }, [assets, load]);

  const onPick = async (list: FileList | null) => {
    if (!list?.length) return;
    const files = Array.from(list);
    setUpload({ done: 0, total: files.length });
    for (let i = 0; i < files.length; i++) {
      const form = new FormData(); form.append("file", files[i], files[i].name);
      try { await api.post(`/albums/${id}/assets`, form, { headers: authHeaders() }); } catch { /* keep going */ }
      setUpload({ done: i + 1, total: files.length });
    }
    await load();
    setTimeout(() => setUpload(null), 1500);
  };

  const exportAll = async () => {
    const r = await api.get(`/albums/${id}/export`, { headers: authHeaders(), responseType: "blob" });
    const a = document.createElement("a");
    a.href = URL.createObjectURL(r.data as Blob); a.download = `${summary?.title ?? "album"}-originals.zip`; a.click();
    setTimeout(() => URL.revokeObjectURL(a.href), 5000);
  };

  if (!summary) return <div className="page"><div className="skeleton" style={{ height: 160, borderRadius: 24 }} /></div>;
  const contribute = links.find((l) => l.kind === "contribute");
  const receive = links.find((l) => l.kind === "receive");

  return (
    <div className="page wide fade-in">
      <div className="row"><Link href="/albums" className="icon-btn" aria-label="All albums"><IconBack /></Link><span className="eyebrow">Album</span></div>
      <h1 className="display" style={{ fontSize: "clamp(30px, 7vw, 44px)" }}>{summary.title}</h1>
      <div className="row" style={{ flexWrap: "wrap" }}>
        <span className="pill"><Counter value={summary.photoCount} /> {summary.photoCount === 1 ? "photo" : "photos"}</span>
        <span className="pill accent"><Counter value={summary.guestCount} /> {summary.guestCount === 1 ? "guest" : "guests"} contributed</span>
        {summary.photoCount > 0 && <button className="pill" style={{ cursor: "pointer" }} onClick={exportAll}><IconDownload size={14} /> Originals</button>}
      </div>

      {assets.length > 0 && (
        <motion.div initial={{ opacity: 0, y: 16 }} animate={{ opacity: 1, y: 0 }} transition={{ delay: 0.15 }} whileHover={{ scale: 1.01 }} whileTap={{ scale: 0.98 }}>
        <Link href={`/albums/${id}/draft`} className="card card-link draft-cta" style={{ marginTop: 18 }}>
          <div className="row"><span className="icon-btn" style={{ background: "linear-gradient(135deg, var(--accent), var(--accent-2))", color: "#fff" }}>✦</span>
            <div className="grow"><strong>Your album draft</strong><div className="muted small">We picked the best photos and laid them out. Take a look.</div></div>
            <motion.span aria-hidden animate={{ x: [0, 6, 0] }} transition={{ duration: 1.6, repeat: Infinity }}>→</motion.span></div>
        </Link>
        </motion.div>
      )}

      {cam && cam.shots > 0 && (
        <motion.div className="pcam-card" style={{ marginTop: 14 }} initial={{ opacity: 0, y: 14 }} animate={{ opacity: 1, y: 0 }}>
          <div className="pcam-card-ico" aria-hidden>📷</div>
          <div className="grow">
            <strong>Party Camera</strong>
            <div className="muted small"><Counter value={cam.shots} /> shots from {cam.guests} {cam.guests === 1 ? "guest" : "guests"}{cam.waiting > 0 ? ` · ${cam.waiting} still developing` : " · all developed"}</div>
            {cam.waiting > 0 && <button className="btn btn-soft btn-sm" style={{ marginTop: 10 }} onClick={developNow}>Develop everyone's rolls now</button>}
          </div>
        </motion.div>
      )}

      <div style={{ display: "grid", gridTemplateColumns: "repeat(auto-fit, minmax(240px, 1fr))", gap: 12, margin: "20px 0" }}>
        {contribute && (
          <button className="card card-link" style={{ textAlign: "left", cursor: "pointer", font: "inherit" }} onClick={() => setSheet(contribute)}>
            <div className="row"><span className="icon-btn" style={{ background: "var(--accent-soft)", color: "var(--accent)" }}><IconQr /></span>
              <div className="grow"><strong>Collect from guests</strong><div className="muted small">QR code · WhatsApp · link</div></div></div>
          </button>
        )}
        {receive && (
          <button className="card card-link" style={{ textAlign: "left", cursor: "pointer", font: "inherit" }} onClick={() => setSheet(receive)}>
            <div className="row"><span className="icon-btn" style={{ background: "var(--ok-soft)", color: "var(--ok)" }}><IconWhatsapp /></span>
              <div className="grow"><strong>Send to family</strong><div className="muted small">Big-button page for elders</div></div></div>
          </button>
        )}
      </div>

      {assets.length === 0 ? (
        <div className="card flat" style={{ textAlign: "center", padding: 32 }}>
          <h2 className="title">No photos yet</h2>
          <p className="muted">Share the guest QR at your event, or add your own photos below.</p>
        </div>
      ) : (
        <div className="mosaic">
          {assets.map((a, i) => (
            <motion.div key={a.id} initial={{ opacity: 0, y: 24, scale: 0.96 }} animate={{ opacity: 1, y: 0, scale: 1 }}
              transition={{ delay: Math.min(i, 24) * 0.035, type: "spring", stiffness: 260, damping: 24 }} whileHover={{ y: -3 }} whileTap={{ scale: 0.97 }}>
              <Link href={a.thumbUrl ? `/albums/${id}/photo/${a.id}` : "#"} className="tile"
                    style={{ aspectRatio: a.width && a.height ? `${a.width}/${a.height}` : "1" }} aria-label="Edit photo">
                {a.thumbUrl ? <img src={a.thumbUrl} alt="" loading="lazy" /> : <div className="skeleton" style={{ position: "absolute", inset: 0 }} />}
                {a.edited && <span className="pill accent badge">Edited</span>}
                {a.source === "camera" && <span className="pill badge" style={{ left: "auto", right: 8, background: "#1a1511", color: "#ffb26b", borderColor: "transparent" }}>📷</span>}
              </Link>
            </motion.div>
          ))}
        </div>
      )}

      <div className="dock"><div className="dock-inner">
        {upload ? (
          <motion.div className="card" style={{ padding: 14 }} initial={{ y: 40, opacity: 0 }} animate={{ y: 0, opacity: 1 }}>
            <div className="row between small"><strong>Adding photos</strong><span className="muted">{upload.done} / {upload.total}</span></div>
            <div className="progress" style={{ marginTop: 8 }}><i style={{ width: `${(upload.done / upload.total) * 100}%` }} /></div>
          </motion.div>
        ) : (
          <label className="btn btn-primary btn-hero">
            <IconPlus /> Add my photos
            <input type="file" multiple accept="image/jpeg,image/png,image/webp,image/heic,image/heif" style={{ display: "none" }}
                   onChange={(e) => { void onPick(e.target.files); e.target.value = ""; }} />
          </label>
        )}
      </div></div>

      <ShareSheet link={sheet} title={summary.title} onClose={() => setSheet(null)} />
    </div>
  );
}
