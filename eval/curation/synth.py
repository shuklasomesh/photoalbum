#!/usr/bin/env python3
"""SMOKE dataset from a few seed images: distinct crops + labelled near-duplicates, blurred and darkened copies.
Tests that dedupe/blur/exposure detection WORK MECHANICALLY. It says nothing about taste: synthetic
'photographers' simply pick every clean original. Marks the dataset with a SYNTHETIC file."""
import json, os, sys
from PIL import Image, ImageEnhance, ImageFilter, ImageOps


def crops(img):
    w, h = img.size
    yield img
    if w > 900:
        yield img.crop((0, 0, w // 2, h)); yield img.crop((w // 2, 0, w, h))
    if h > 900:
        yield img.crop((0, 0, w, h // 2)); yield img.crop((0, h // 2, w, h))


def main(seed_dir, out):
    album = os.path.join(out, "smoke_album"); os.makedirs(os.path.join(album, "photos"), exist_ok=True)
    open(os.path.join(out, "SYNTHETIC"), "w").write("synthetic smoke set: not a quality measurement\n")
    labels = {"photographers": {"A": [], "B": []}, "duplicates": [], "rejects": {"blurry": [], "too_dark": []}}
    n = 0
    for f in sorted(os.listdir(seed_dir)):
        try:
            base = ImageOps.exif_transpose(Image.open(os.path.join(seed_dir, f))).convert("RGB")
        except Exception:
            continue
        for c in crops(base):
            if min(c.size) < 300:
                continue
            n += 1
            orig, dup, blur, dark = f"p{n:03d}_orig.jpg", f"p{n:03d}_dup.jpg", f"p{n:03d}_blur.jpg", f"p{n:03d}_dark.jpg"
            c.save(os.path.join(album, "photos", orig), quality=92)
            w, h = c.size
            c.crop((int(w * .04), int(h * .04), int(w * .96), int(h * .96))).resize((int(w * .8), int(h * .8))).save(os.path.join(album, "photos", dup), quality=70)
            c.filter(ImageFilter.GaussianBlur(max(4, w // 160))).save(os.path.join(album, "photos", blur), quality=90)
            ImageEnhance.Brightness(c).enhance(0.08).save(os.path.join(album, "photos", dark), quality=90)
            labels["photographers"]["A"].append(orig); labels["photographers"]["B"].append(orig)
            labels["duplicates"].append([orig, dup])
            labels["rejects"]["blurry"].append(blur); labels["rejects"]["too_dark"].append(dark)
    json.dump(labels, open(os.path.join(album, "labels.json"), "w"), indent=2)
    print(f"{n} seeds -> {n * 4} photos in {album}")


if __name__ == "__main__":
    main(*sys.argv[1:3])
