import type { Metadata } from "next";
import SiteBody from "@/components/site/SiteBody";
import { BRAND } from "@/lib/brand";

export const metadata: Metadata = {
  title: `${BRAND.name}: every guest's photos, one album`,
  description: BRAND.description,
  openGraph: { title: `${BRAND.name}: every guest's photos, one album`, description: "No app for guests. Albums that build themselves. Faces never altered by AI.", type: "website" },
};

export default function Website() {
  return <SiteBody />;
}
