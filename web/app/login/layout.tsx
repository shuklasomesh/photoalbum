import type { Metadata } from "next";

// Capability links (guest/receive tokens) and private albums must never be indexed.
export const metadata: Metadata = { robots: { index: false, follow: false } };

export default function Layout({ children }: { children: React.ReactNode }) { return children; }
