import io, os, sys
import cv2
import numpy as np
import pytest
from PIL import Image, ImageFilter

sys.path.insert(0, os.path.dirname(os.path.dirname(__file__)))
from analyze import Analyzer  # noqa: E402

FIX = os.path.join(os.path.dirname(__file__), "fixtures")

# faces.jpg (a large group photo) is not in the public repo; see fixtures/README.md.
needs_faces = pytest.mark.skipif(not os.path.exists(os.path.join(FIX, "faces.jpg")),
                                 reason="tests/fixtures/faces.jpg not present (see fixtures/README.md)")


@pytest.fixture(scope="module")
def a():
    return Analyzer()


def load(name):
    return open(os.path.join(FIX, name), "rb").read()


def jpeg(img, q=85):
    b = io.BytesIO(); img.save(b, "JPEG", quality=q); return b.getvalue()


def hamming(x, y):
    return bin(int(x, 16) ^ int(y, 16)).count("1")


def test_embedding_is_unit_768(a):
    r = a.analyze(load("scene.jpg"))
    e = np.array(r["embedding"])
    assert e.shape == (768,) and abs(np.linalg.norm(e) - 1) < 1e-3
    assert r["model"] == "siglip2-base-patch16-224"


@needs_faces
def test_near_duplicate_signals(a):
    src = Image.open(io.BytesIO(load("scene.jpg"))).convert("RGB")
    near = src.resize((src.width * 3 // 4, src.height * 3 // 4)).crop((4, 4, src.width * 3 // 4 - 4, src.height * 3 // 4 - 4))
    r1, r2, r3 = a.analyze(load("scene.jpg")), a.analyze(jpeg(near, 70)), a.analyze(load("faces.jpg"))
    assert hamming(r1["phash"], r2["phash"]) <= 8           # resized, cropped, re-compressed copy
    assert hamming(r1["phash"], r3["phash"]) >= 20          # a different photo
    cos_near = float(np.dot(r1["embedding"], r2["embedding"]))
    cos_far = float(np.dot(r1["embedding"], r3["embedding"]))
    assert cos_near > 0.9 and cos_far < cos_near - 0.2


@needs_faces
def test_blur_and_exposure(a):
    src = Image.open(io.BytesIO(load("faces.jpg"))).convert("RGB")
    sharp = a.analyze(jpeg(src))["sharpness"]
    blurred = a.analyze(jpeg(src.filter(ImageFilter.GaussianBlur(6))))["sharpness"]
    assert blurred < sharp - 0.8
    dark = a.analyze(jpeg(Image.eval(src, lambda v: v // 8)))
    assert dark["brightness"] < 0.1 and dark["clipped_dark"] > 0.3


@needs_faces
def test_faces_counted_eyes_not_falsely_closed(a):
    r = a.analyze(load("faces.jpg"))
    assert r["faces"] > 30
    assert r["eyes_checked"] >= 5
    assert r["eyes_closed"] <= r["eyes_checked"] * 0.1     # an open-eyed crowd is not "eyes closed"
    assert set(r) >= {"faces", "eyes_checked", "eyes_closed"}
    assert not any(k in r for k in ("landmarks", "face_boxes", "face_embedding"))  # counts only, no identity


@needs_faces
def test_moments_and_text_search(a):
    assert a.analyze(load("faces.jpg"))["moments"][0]["id"] == "group"
    q = a.embed_text("a man sitting on a wall")
    s1 = float(np.dot(q, a.analyze(load("scene.jpg"))["embedding"]))
    s2 = float(np.dot(q, a.analyze(load("faces.jpg"))["embedding"]))
    assert s1 > s2


def test_palette_weights_sum_to_one(a):
    p = a.analyze(load("scene.jpg"))["palette"]
    assert len(p) == 4 and abs(sum(c["weight"] for c in p) - 1) < 0.01 and all(c["hex"].startswith("#") for c in p)
