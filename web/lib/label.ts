// Writes an honest "AI-edited" label into exported files (JPEG COM segment / PNG tEXt chunk).
// Visible in any metadata viewer; survives normal copying. Not tamper-proof (that would be C2PA).

const enc = new TextEncoder();

export async function labelJpeg(blob: Blob, text: string): Promise<Blob> {
  const b = new Uint8Array(await blob.arrayBuffer());
  if (b[0] !== 0xff || b[1] !== 0xd8) return blob;
  const t = enc.encode(text).slice(0, 65000);
  const seg = new Uint8Array(4 + t.length);
  seg[0] = 0xff; seg[1] = 0xfe; seg[2] = ((t.length + 2) >> 8) & 0xff; seg[3] = (t.length + 2) & 0xff; seg.set(t, 4);
  return new Blob([b.slice(0, 2), seg, b.slice(2)], { type: "image/jpeg" });
}

let table: Uint32Array | null = null;
function crc32(data: Uint8Array): number {
  if (!table) {
    table = new Uint32Array(256);
    for (let n = 0; n < 256; n++) { let c = n; for (let k = 0; k < 8; k++) c = c & 1 ? 0xedb88320 ^ (c >>> 1) : c >>> 1; table[n] = c >>> 0; }
  }
  let c = 0xffffffff;
  for (let i = 0; i < data.length; i++) c = table[(c ^ data[i]) & 0xff] ^ (c >>> 8);
  return (c ^ 0xffffffff) >>> 0;
}

export async function labelPng(blob: Blob, text: string): Promise<Blob> {
  const b = new Uint8Array(await blob.arrayBuffer());
  const body = new Uint8Array([...enc.encode("Comment"), 0, ...enc.encode(text)]);
  const typeAndData = new Uint8Array([...enc.encode("tEXt"), ...body]);
  const chunk = new Uint8Array(12 + body.length);
  const dv = new DataView(chunk.buffer);
  dv.setUint32(0, body.length); chunk.set(typeAndData, 4); dv.setUint32(8 + body.length, crc32(typeAndData));
  const ihdrEnd = 8 + 8 + 13 + 4; // signature + IHDR chunk
  return new Blob([b.slice(0, ihdrEnd), chunk, b.slice(ihdrEnd)], { type: "image/png" });
}
