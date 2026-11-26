import io, os, sys
import numpy as np
from fastapi.testclient import TestClient
from PIL import Image

sys.path.insert(0, os.path.dirname(os.path.dirname(__file__)))
from app import app  # noqa: E402

client = TestClient(app)
SCENE = open(os.path.join(os.path.dirname(__file__), "fixtures", "scene.jpg"), "rb").read()


def mask(box):
    m = np.zeros((800, 640), np.uint8); x0, y0, x1, y1 = box; m[y0:y1, x0:x1] = 255
    b = io.BytesIO(); Image.fromarray(m).save(b, "PNG"); return b.getvalue()


def test_requires_token():
    r = client.post("/v1/cutout", files={"image": ("a.jpg", SCENE)})
    assert r.status_code == 401


def test_face_protected_is_422():
    r = client.post("/v1/remove-object", headers={"X-Worker-Token": "dev-worker-token"},
                    files={"image": ("a.jpg", SCENE), "mask": ("m.png", mask((300, 330, 360, 390)))})
    assert r.status_code == 422 and r.json()["detail"]["code"] == "face_protected"


def test_remove_ok():
    r = client.post("/v1/remove-object", headers={"X-Worker-Token": "dev-worker-token"},
                    files={"image": ("a.jpg", SCENE), "mask": ("m.png", mask((0, 755, 80, 800)))})
    assert r.status_code == 200 and r.headers["content-type"] == "image/png" and r.headers["x-model"] == "lama-onnx"
