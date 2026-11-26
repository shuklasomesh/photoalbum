"use client";
// A guest's Party Camera roll: a countdown while the film "develops", then the photos fade in like a print.
import { useParams } from "next/navigation";
import Link from "next/link";
import { useEffect, useState } from "react";
import { api, safeGet } from "@/lib/api";
import { useLang } from "@/lib/i18n";

type Shot = { id: string; thumbUrl: string; viewUrl: string };
type Roll = { shotsPerRoll: number; taken: number; left: number; developsAt: string; developed: Shot[]; waiting: number };

function useCountdown(to: string | undefined) {
  const [now, setNow] = useState(Date.now());
  useEffect(() => { const i = setInterval(() => setNow(Date.now()), 1000); return () => clearInterval(i); }, []);
  if (!to) return "";
  const ms = Math.max(0, new Date(to).getTime() - now);
  const h = Math.floor(ms / 3.6e6), m = Math.floor((ms % 3.6e6) / 6e4), s = Math.floor((ms % 6e4) / 1000);
  return `${String(h).padStart(2, "0")}:${String(m).padStart(2, "0")}:${String(s).padStart(2, "0")}`;
}

export default function RollPage() {
  const { token } = useParams<{ token: string }>();
  const { t, toggle } = useLang();
  const [roll, setRoll] = useState<Roll | null>(null);
  const left = useCountdown(roll?.waiting ? roll.developsAt : undefined);

  useEffect(() => {
    const g = safeGet("guestId");
    if (!g) return;
    const load = () => api.get<Roll>(`/contribute/${token}/camera/roll`, { headers: { "X-Guest-Id": g } }).then((r) => setRoll(r.data)).catch(() => {});
    void load();
    const i = setInterval(load, 30000);
    return () => clearInterval(i);
  }, [token]);

  if (!roll) return <div className="page"><div className="skeleton" style={{ height: 220, borderRadius: 24, marginTop: 40 }} /></div>;

  return (
    <div className="page fade-in">
      <div className="row between"><Link href={`/g/${token}`} className="eyebrow" style={{ textDecoration: "none" }}>← {t.cameraTitle}</Link><button className="btn btn-ghost btn-sm" onClick={toggle}>{t.switchLang}</button></div>
      <h1 className="display" style={{ fontSize: "clamp(30px, 8vw, 44px)" }}>{t.myRoll}</h1>
      <p className="muted">{t.rollStatus(roll.taken, roll.shotsPerRoll)}</p>

      {roll.waiting > 0 && (
        <div className="develop-card">
          <div className="canister" aria-hidden><i /><b /></div>
          <div>
            <strong>{t.developing}</strong>
            <div className="countdown" data-testid="countdown">{left}</div>
            <div className="muted small">{t.developsAt(new Date(roll.developsAt).toLocaleString([], { weekday: "long", hour: "numeric", minute: "2-digit" }))}</div>
          </div>
        </div>
      )}

      {roll.developed.length > 0 && (
        <>
          <h2 className="title" style={{ marginTop: 20 }}>{t.developed}</h2>
          <div className="prints">
            {roll.developed.map((s, i) => (
              <a key={s.id} href={s.viewUrl} className="print" style={{ animationDelay: `${i * 180}ms`, transform: `rotate(${((i * 37) % 7) - 3}deg)` }}>
                <img src={s.thumbUrl} alt="" style={{ animationDelay: `${i * 180 + 300}ms` }} />
              </a>
            ))}
          </div>
        </>
      )}
    </div>
  );
}
