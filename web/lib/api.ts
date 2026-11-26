import axios from "axios";

// Same-origin: Next rewrites /api/* to the Spring Boot backend.
export const api = axios.create({ baseURL: "/api/v1", timeout: 120_000 });

export function authHeaders(): Record<string, string> {
  const t = safeGet("token");
  return t ? { Authorization: `Bearer ${t}` } : {};
}

export function safeGet(key: string): string | null {
  try { return window.localStorage.getItem(key); } catch { return null; }
}
export function safeSet(key: string, value: string | null) {
  try { if (value === null) window.localStorage.removeItem(key); else window.localStorage.setItem(key, value); } catch { /* private mode */ }
}

export function newId(): string {
  const c = typeof crypto !== "undefined" ? crypto : undefined;
  if (c && "randomUUID" in c) return c.randomUUID();
  // In-app browsers on old Android may lack randomUUID: lowercase v4 fallback accepted by the server.
  return "xxxxxxxx-xxxx-4xxx-yxxx-xxxxxxxxxxxx".replace(/[xy]/g, (ch) => {
    const r = (Math.random() * 16) | 0;
    return (ch === "x" ? r : (r & 0x3) | 0x8).toString(16);
  });
}
