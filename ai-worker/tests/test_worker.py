import io, os, sys
import numpy as np
import pytest
from PIL import Image

sys.path.insert(0, os.path.dirname(os.path.dirname(__file__)))
from worker import BadInput, Engine, FaceProtected  # noqa: E402

FIX = os.path.join(os.path.dirname(__file__), "fixtures")

# faces.jpg (a large group photo) is not in the public repo; see fixtures/README.md.
needs_faces = pytest.mark.skipif(not os.path.exists(os.path.join(FIX, "faces.jpg")),
                                 reason="tests/fixtures/faces.jpg not present (see fixtures/README.md)")


@pytest.fixture(scope="module")
def engine():
    return Engine()


def scene():
    return open(os.path.join(FIX, "scene.jpg"), "rb").read()


def mask_png(w, h, boxes):
    m = np.zeros((h, w), np.uint8)
    for (x0, y0, x1, y1) in boxes:
        m[y0:y1, x0:x1] = 255
    b = io.BytesIO(); Image.fromarray(m).save(b, "PNG"); return b.getvalue()


def test_remove_changes_only_the_brushed_area(engine):
    src = np.asarray(Image.open(io.BytesIO(scene())).convert("RGB"))
    H, W = src.shape[:2]
    # The bag in the bottom-left corner, far from the face.
    r = engine.remove(scene(), mask_png(W, H, [(0, 755, 80, 800)]))
    assert r.mime == "image/png" and r.faces == 1
    out = np.asarray(Image.open(io.BytesIO(r.data)).convert("RGB"))
    assert out.shape == src.shape
    diff = np.any(out != src, axis=2)
    # Everything outside a small margin around the brush is bit-identical.
    outside = np.ones_like(diff); outside[730:, :110] = False
    assert not diff[outside].any()
    # Inside the brush, the bag (dark) is replaced by something close to the light wall.
    assert out[770:795, 5:60].mean() > src[770:795, 5:60].mean() + 25
    assert Image.open(io.BytesIO(r.data)).text["Comment"].startswith("AI-edited")


def test_face_guard_refuses_masks_on_faces(engine):
    src = Image.open(io.BytesIO(scene()))
    W, H = src.size
    with pytest.raises(FaceProtected):
        engine.remove(scene(), mask_png(W, H, [(300, 330, 360, 390)]))  # over the man's face


@needs_faces
def test_face_guard_on_a_group_photo(engine):
    data = open(os.path.join(FIX, "faces.jpg"), "rb").read()
    rgb = np.asarray(Image.open(io.BytesIO(data)).convert("RGB"))
    boxes = engine.faces(rgb)
    assert len(boxes) > 30
    x, y, w, h = boxes[0]
    with pytest.raises(FaceProtected):
        engine.remove(data, mask_png(rgb.shape[1], rgb.shape[0], [(x + w // 4, y + h // 4, x + w // 2, y + h // 2)]))


def test_bad_masks_are_rejected(engine):
    W, H = Image.open(io.BytesIO(scene())).size
    with pytest.raises(BadInput):
        engine.remove(scene(), mask_png(W, H, []))
    with pytest.raises(BadInput):
        engine.remove(scene(), mask_png(W, H, [(0, 0, W, H // 2)]))
    with pytest.raises(BadInput):
        engine.remove(scene(), b"not a png")


def test_cutout_changes_only_alpha(engine):
    r = engine.cutout(scene())
    out = Image.open(io.BytesIO(r.data))
    assert out.mode == "RGBA"
    a = np.asarray(out)
    src = np.asarray(Image.open(io.BytesIO(scene())).convert("RGB"))
    assert np.array_equal(a[..., :3], src)          # colours untouched
    assert a[450, 330, 3] > 200                      # the person is kept
    assert a[60, 60, 3] < 40                         # the wall is removed
