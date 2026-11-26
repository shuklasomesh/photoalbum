"use client";
import axios from "axios";
import { useParams } from "next/navigation";
import { useCallback, useEffect, useRef, useState } from "react";
import { api, newId, safeGet, safeSet } from "@/lib/api";
import { useLang } from "@/lib/i18n";
import dynamic from "next/dynamic";
import Link from "next/link";

// Loaded only when a guest opens it: the guest page itself stays light.
const PartyCamera = dynamic(() => import("@/components/camera/PartyCamera"), { ssr: false });

type Roll = { shotsPerRoll: number; taken: number; left: number; developsAt: string; developed: unknown[]; waiting: number };
import { IconCheck, IconImage, IconPlus, IconX } from "@/lib/icons";

type Item = { key: string; name: string; status: "queued" | "uploading" | "done" | "failed" | "unsupported"; progress: number; preview: string | null };

const ACCEPT = "image/jpeg,image/png,image/webp,image/heic,image/heif";

export default function GuestPage() {
  const { token } = useParams<{ token: string }>();
  const { t, toggle } = useLang();
  const [title, setTitle] = useState<string | null>(null);
  const [bad, setBad] = useState(false);
  const [attested, setAttested] = useState(false);
  const [items, setItems] = useState<Item[]>([]);
  const [roll, setRoll] = useState<Roll | null>(null);
  const [camera, setCamera] = useState(false);
  const guestId = useRef<string>("");
  const files = useRef<Map<string, File>>(new Map());
  const running = useRef(false);

  useEffect(() => {
    let id = safeGet("guestId");
    if (!id) { id = newId(); safeSet("guestId", id); }
    guestId.current = id;
    api.get(`/contribute/${token}`).then((r) => setTitle(r.data.albumTitle)).catch(() => setBad(true));
    api.get<Roll>(`/contribute/${token}/camera/roll`, { headers: { "X-Guest-Id": id } }).then((r) => setRoll(r.data)).catch(() => {});
  }, [token]);

  const patch = (key: string, p: Partial<Item>) =>
    setItems((cur) => cur.map((i) => (i.key === key ? { ...i, ...p } : i)));

  const uploadOne = useCallback(async (key: string) => {
    const file = files.current.get(key);
    if (!file) return;
    for (let attempt = 0; attempt < 3; attempt++) {
      try {
        patch(key, { status: "uploading", progress: 0 });
        const form = new FormData();
        form.append("file", file, file.name);
        await api.post(`/contribute/${token}/files`, form, {
          headers: { "X-Guest-Id": guestId.current },
          onUploadProgress: (e) => patch(key, { progress: e.total ? Math.round((e.loaded / e.total) * 100) : 0 }),
        });
        patch(key, { status: "done", progress: 100 });
        files.current.delete(key);
        return;
      } catch (err) {
        const status = axios.isAxiosError(err) ? err.response?.status : undefined;
        if (status === 415) { patch(key, { status: "unsupported" }); return; }
        if (status && status < 500 && status !== 408 && status !== 429) { patch(key, { status: "failed" }); return; }
        await new Promise((r) => setTimeout(r, 800 * (attempt + 1)));
      }
    }
    patch(key, { status: "failed" });
  }, [token]);

  const pump = useCallback(async () => {
    if (running.current) return;
    running.current = true;
    try {
      await api.post(`/contribute/${token}/attest`, { guestId: guestId.current });
      const worker = async () => {
        for (;;) {
          const next = [...files.current.keys()].find((k) => queuedKeys.current.has(k));
          if (!next) return;
          queuedKeys.current.delete(next);
          await uploadOne(next);
        }
      };
      await Promise.all([worker(), worker()]);
    } finally {
      running.current = false;
      if (queuedKeys.current.size > 0) void pump();
    }
  }, [token, uploadOne]);

  const queuedKeys = useRef<Set<string>>(new Set());

  const onPick = (list: FileList | null) => {
    if (!list || !attested) return;
    const added: Item[] = [];
    for (const f of Array.from(list)) {
      const key = newId();
      files.current.set(key, f);
      queuedKeys.current.add(key);
      // HEIC cannot be previewed by most Android browsers; show a placeholder instead.
      const previewable = /^image\/(jpeg|png|webp)$/.test(f.type);
      added.push({ key, name: f.name, status: "queued", progress: 0, preview: previewable ? URL.createObjectURL(f) : null });
    }
    setItems((cur) => [...cur, ...added]);
    void pump();
  };

  const retryFailed = () => {
    // Failed files were kept in `files`; requeue them.
    for (const i of items) if (i.status === "failed" && files.current.has(i.key)) { queuedKeys.current.add(i.key); patch(i.key, { status: "queued" }); }
    void pump();
  };

  if (bad) return <div className="page"><div className="alert err" style={{ marginTop: 40 }}>{t.linkBad}</div></div>;
  if (!title) return <div className="page"><div className="skeleton" style={{ height: 180, borderRadius: 24, marginTop: 40 }} /></div>;

  const done = items.filter((i) => i.status === "done").length;
  const busy = items.some((i) => i.status === "queued" || i.status === "uploading");
  const failed = items.filter((i) => i.status === "failed").length;
  const unsupported = items.filter((i) => i.status === "unsupported").length;

  const refreshRoll = () => {
    api.get<Roll>(`/contribute/${token}/camera/roll`, { headers: { "X-Guest-Id": guestId.current } }).then((r) => setRoll(r.data)).catch(() => {});
  };
  const openCamera = async () => {
    if (!attested) return;
    await api.post(`/contribute/${token}/attest`, { guestId: guestId.current }).catch(() => {});
    setCamera(true);
  };
  const time = roll ? new Date(roll.developsAt).toLocaleString([], { weekday: "short", hour: "numeric", minute: "2-digit" }) : "";

  return (
    <div className="page fade-in">
      <div className="row between"><span className="eyebrow">{t.guestAlbum}</span><button className="btn btn-ghost btn-sm" onClick={toggle}>{t.switchLang}</button></div>
      <p className="lead" style={{ marginTop: 18 }}>{t.invited}</p>
      <h1 className="display">{title}</h1>
      <p className="muted">{t.noApp}</p>

      <div className="steps" style={{ margin: "20px 0 14px" }} aria-hidden><i className="on" /><i className={attested ? "on" : ""} /><i className={done > 0 ? "on" : ""} /></div>

      <label className={`check ${attested ? "on" : ""}`}>
        <input type="checkbox" checked={attested} onChange={(e) => setAttested(e.target.checked)} />
        <span>{t.attest}</span>
      </label>

      <div className={`pcam-card ${attested ? "" : "off"}`}>
        <div className="pcam-card-ico" aria-hidden>📷</div>
        <div className="grow">
          <strong>{t.cameraTitle}</strong>
          <div className="muted small">{t.cameraSub(roll?.shotsPerRoll ?? 27)}</div>
          {roll && roll.taken > 0 && (
            <div className="small" style={{ marginTop: 6 }}>
              {t.rollStatus(roll.taken, roll.shotsPerRoll)} · {roll.waiting > 0 ? t.developsAt(time) : t.developed}{" "}
              <Link href={`/g/${token}/roll`}>{t.myRoll} →</Link>
            </div>
          )}
          <button className="btn btn-soft btn-sm" style={{ marginTop: 10 }} disabled={!attested || (roll?.left ?? 1) <= 0} onClick={openCamera}>{t.openCamera}</button>
        </div>
      </div>

      {items.length > 0 && (
        <div className="card stack fade-in" style={{ marginTop: 16 }}>
          <div className="row between"><strong>{t.count(done, items.length)}</strong>{busy && <span className="muted small">{t.uploading}</span>}</div>
          <div className="progress"><i style={{ width: `${(done / items.length) * 100}%` }} /></div>
          <div className="queue">
            {items.map((i) => (
              <div key={i.key} className={`qitem ${i.status}`}>
                {i.preview ? <img src={i.preview} alt="" /> : <IconImage size={26} />}
                {(i.status === "uploading" || i.status === "queued") && <div className="veil">{i.status === "uploading" ? `${i.progress}%` : "…"}</div>}
                {i.status === "done" && <span className="state"><IconCheck size={14} /></span>}
                {(i.status === "failed" || i.status === "unsupported") && <span className="state"><IconX size={14} /></span>}
              </div>
            ))}
          </div>
          {!busy && failed === 0 && done > 0 && <div className="alert ok">{t.thanks}</div>}
          {unsupported > 0 && <div className="alert err">{t.unsupported}</div>}
          {failed > 0 && !busy && <button className="btn btn-soft btn-block" onClick={retryFailed}>{t.retry} ({failed})</button>}
        </div>
      )}

      {camera && <PartyCamera token={token} guestId={guestId.current} left={roll?.left ?? 27} t={t} onClose={() => { setCamera(false); refreshRoll(); }} />}

      <div className="dock"><div className="dock-inner">
        <label className="btn btn-primary btn-hero" aria-disabled={!attested} style={attested ? undefined : { opacity: .5 }}>
          <IconPlus /> {items.length === 0 ? t.choose : t.chooseMore}
          <input type="file" accept={ACCEPT} multiple disabled={!attested} style={{ display: "none" }}
                 onChange={(e) => { onPick(e.target.files); e.target.value = ""; }} />
        </label>
        {!attested && <p className="muted small" style={{ textAlign: "center", margin: "8px 0 0" }}>{t.confirmFirst}</p>}
      </div></div>
    </div>
  );
}
