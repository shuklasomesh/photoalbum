"use client";
import axios from "axios";
import Link from "next/link";
import { useEffect, useState } from "react";
import { BRAND } from "@/lib/brand";
import { api, safeGet, safeSet } from "@/lib/api";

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

export default function LoginPage() {
  const [phone, setPhone] = useState("");
  const [adult, setAdult] = useState(false);
  const [step, setStep] = useState<"phone" | "code">("phone");
  const [code, setCode] = useState("");
  const [err, setErr] = useState("");
  const [busy, setBusy] = useState(false);
  const onAuthed = () => { window.location.href = "/albums"; };
  useEffect(() => { if (safeGet("token")) window.location.href = "/albums"; }, []);

  const run = async (fn: () => Promise<void>) => { setErr(""); setBusy(true); try { await fn(); } catch (e) { setErr(errText(e)); } finally { setBusy(false); } };
  const requestOtp = () => run(async () => { await api.post("/auth/otp/request", { phone, attestAdult: adult }); setStep("code"); });
  const verify = () => run(async () => { const r = await api.post("/auth/otp/verify", { phone, code }); safeSet("token", r.data.token); onAuthed(); });

  return (
    <div className="page fade-in">
      <div className="row between"><Link href="/" className="eyebrow" style={{ textDecoration: "none" }}>← {BRAND.name}</Link><span className="pill accent">Beta</span></div>
      <div className="collage" aria-hidden><i /><i /><i /><b>✦ Your album is one QR away</b></div>
      <h1 className="display">Sign in to <span className="accent-text">create an album.</span></h1>
      <p className="lead">Only the host signs in. Guests never need an account.</p>

      <div className="card stack" style={{ marginTop: 24 }}>
        {step === "phone" ? (
          <>
            <label className="field"><span>Your mobile number</span>
              <input className="input" type="tel" inputMode="numeric" autoComplete="tel" placeholder="98765 43210" value={phone} onChange={(e) => setPhone(e.target.value)} />
            </label>
            <label className={`check ${adult ? "on" : ""}`}>
              <input type="checkbox" checked={adult} onChange={(e) => setAdult(e.target.checked)} />
              <span>I confirm I am 18 years or older.</span>
            </label>
            <button className="btn btn-primary btn-block" disabled={!adult || phone.replace(/\D/g, "").length < 10 || busy} onClick={requestOtp}>Send code</button>
          </>
        ) : (
          <>
            <label className="field"><span>6-digit code sent to {phone}</span>
              <input className="input otp" type="text" inputMode="numeric" autoComplete="one-time-code" maxLength={6} value={code} onChange={(e) => setCode(e.target.value.replace(/\D/g, ""))} autoFocus />
            </label>
            <button className="btn btn-primary btn-block" disabled={code.length !== 6 || busy} onClick={verify}>Continue</button>
            <button className="btn btn-ghost btn-block" onClick={() => { setStep("phone"); setCode(""); }}>Change number</button>
          </>
        )}
        {err && <div className="alert err" role="alert">{err}</div>}
      </div>
      <p className="muted small" style={{ textAlign: "center", marginTop: 16 }}>Your photos are never used to train AI.</p>
    </div>
  );
}

