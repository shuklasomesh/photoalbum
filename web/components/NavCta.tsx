"use client";
import Link from "next/link";
import { useEffect, useState } from "react";
import { safeGet } from "@/lib/api";

/** "Open my albums" for signed-in hosts, "Create an album" for everyone else. */
export function NavCta({ big = false }: { big?: boolean }) {
  const [authed, setAuthed] = useState(false);
  useEffect(() => setAuthed(!!safeGet("token")), []);
  return (
    <Link href={authed ? "/albums" : "/login"} className={`btn btn-primary ${big ? "btn-hero" : "btn-sm"}`}>
      {authed ? "Open my albums" : "Create an album, free"}
    </Link>
  );
}
