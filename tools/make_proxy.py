#!/usr/bin/env python3
"""Make proxies with libvips (pyvips). Usage: make_proxy.py <input> <out_dir>
Writes thumb.jpg (<=400px) and view.jpg (<=1600px), EXIF/GPS stripped, orientation applied.
Prints one JSON line: {"width":..,"height":..,"taken_at":ISO8601|null}. Exit != 0 on failure."""
import json, os, re, sys
import pyvips


def taken_at(img):
    for field in ("exif-ifd2-DateTimeOriginal", "exif-ifd0-DateTime"):
        try:
            raw = img.get(field)
        except pyvips.Error:
            continue
        m = re.match(r"^(\d{4}):(\d{2}):(\d{2}) (\d{2}):(\d{2}):(\d{2})", str(raw))
        if m:
            y, mo, d, h, mi, s = m.groups()
            return f"{y}-{mo}-{d}T{h}:{mi}:{s}Z"  # camera local time, zone unknown; treated as UTC
    return None


def main():
    src, out = sys.argv[1], sys.argv[2]
    os.makedirs(out, exist_ok=True)
    meta_img = pyvips.Image.new_from_file(src)
    # Dimensions after EXIF orientation is applied.
    oriented = meta_img.autorot()
    meta = {"width": oriented.width, "height": oriented.height, "taken_at": taken_at(meta_img)}
    alpha = oriented.hasalpha()  # AI cutouts keep transparency in their proxies (PNG)
    meta["alpha"] = alpha
    for name, size, q in (("thumb", 400, 78), ("view", 1600, 82)):
        t = pyvips.Image.thumbnail(src, size, size="down")  # autorotates, never upscales
        if alpha:
            t.write_to_file(os.path.join(out, f"{name}.png"), strip=True, compression=6)
        else:
            t.write_to_file(os.path.join(out, f"{name}.jpg"), Q=q, strip=True, optimize_coding=True)
    print(json.dumps(meta))


if __name__ == "__main__":
    try:
        main()
    except Exception as e:  # noqa
        print(f"proxy failed: {e}", file=sys.stderr)
        sys.exit(1)
