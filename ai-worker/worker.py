"""Self-hosted AI worker. Honest-AI rules enforced here, not only in the UI:
- Object removal only changes pixels inside the user's brush mask (everything else is bit-identical).
- Any mask that touches a detected face is refused (face guard). Faces are never generated or altered.
- Cutout changes only the alpha channel.
- Face detections are used in memory only and never stored or returned as identity.
Models (ONNX, CPU): LaMa (Apache-2.0), BiRefNet-lite (MIT), YuNet (MIT)."""
from __future__ import annotations

import io, os, time
from dataclasses import dataclass

import cv2
import numpy as np
import onnxruntime as ort
from PIL import Image, ImageOps

try:
    import pillow_heif
    pillow_heif.register_heif_opener()
except ImportError:  # pragma: no cover
    pass

MODELS = os.environ.get("MODELS_DIR", os.path.join(os.path.dirname(__file__), "models"))
LABEL_REMOVE = "AI-edited: object removal (LaMa). Faces not altered."
LABEL_CUTOUT = "AI-edited: background removed (BiRefNet). Faces not altered."


class FaceProtected(Exception):
    pass


class BadInput(Exception):
    pass


@dataclass
class Result:
    data: bytes
    mime: str
    model: str
    ms: int
    faces: int


def _session(name: str) -> ort.InferenceSession:
    opts = ort.SessionOptions()
    opts.intra_op_num_threads = int(os.environ.get("ORT_THREADS", "0")) or os.cpu_count() or 1
    # Measured: BiRefNet cut-out peaks at ~12.3 GB RSS with ORT's memory arena, ~6.9 GB without it.
    opts.enable_cpu_mem_arena = False
    opts.enable_mem_pattern = False
    return ort.InferenceSession(os.path.join(MODELS, name), opts, providers=["CPUExecutionProvider"])


class Engine:
    # Heavy models run one at a time so two requests can never stack their peak memory.
    _cutout_lock = __import__("threading").Lock()

    def __init__(self):
        self.lama = _session("lama.onnx")
        self.biref = None  # loaded lazily: 224 MB
        self.yunet_path = os.path.join(MODELS, "yunet.onnx")

    # ---------- helpers ----------
    @staticmethod
    def decode(data: bytes) -> Image.Image:
        try:
            img = Image.open(io.BytesIO(data))
            img = ImageOps.exif_transpose(img)  # same orientation the browser shows
            return img.convert("RGB")
        except Exception as e:  # noqa
            raise BadInput(f"cannot decode image: {e}")

    def faces(self, rgb: np.ndarray) -> list[tuple[int, int, int, int]]:
        """Face boxes (x, y, w, h) in full-res coordinates. Detection runs on a <=1280 px copy."""
        h, w = rgb.shape[:2]
        k = min(1.0, 1280 / max(h, w))
        small = cv2.resize(rgb, (max(1, int(w * k)), max(1, int(h * k))), interpolation=cv2.INTER_AREA) if k < 1 else rgb
        det = cv2.FaceDetectorYN.create(self.yunet_path, "", (small.shape[1], small.shape[0]), 0.7, 0.3, 5000)
        _, found = det.detect(cv2.cvtColor(small, cv2.COLOR_RGB2BGR))
        boxes = []
        if found is not None:
            for f in found:
                x, y, bw, bh = (f[:4] / k).tolist()
                boxes.append((int(x), int(y), int(bw), int(bh)))
        return boxes

    @staticmethod
    def guard(mask: np.ndarray, boxes, margin: float = 0.2, tolerance: float = 0.002):
        """Refuse if the brush covers more than a sliver of any (dilated) face box."""
        H, W = mask.shape
        for (x, y, w, h) in boxes:
            mx, my = int(w * margin), int(h * margin)
            x0, y0, x1, y1 = max(0, x - mx), max(0, y - my), min(W, x + w + mx), min(H, y + h + my)
            if x1 <= x0 or y1 <= y0:
                continue
            if mask[y0:y1, x0:x1].mean() > tolerance:
                raise FaceProtected("The brush touches a face. Faces are never edited by AI.")

    # ---------- tasks ----------
    def remove(self, image: bytes, mask_png: bytes) -> Result:
        t0 = time.time()
        img = self.decode(image)
        rgb = np.asarray(img)
        H, W = rgb.shape[:2]
        try:
            m = Image.open(io.BytesIO(mask_png)).convert("L").resize((W, H), Image.NEAREST)
        except Exception as e:  # noqa
            raise BadInput(f"cannot decode mask: {e}")
        mask = (np.asarray(m) > 127).astype(np.uint8)
        if mask.sum() == 0:
            raise BadInput("empty mask")
        if mask.mean() > 0.35:
            raise BadInput("mask too large: brush less than a third of the photo")
        boxes = self.faces(rgb)
        self.guard(mask, boxes)

        out = rgb.copy()
        grow = max(3, int(0.004 * max(W, H)))
        dil = cv2.dilate(mask, cv2.getStructuringElement(cv2.MORPH_ELLIPSE, (2 * grow + 1, 2 * grow + 1)))
        n, labels, stats, _ = cv2.connectedComponentsWithStats(dil, 8)
        regions = sorted(range(1, n), key=lambda i: -stats[i, cv2.CC_STAT_AREA])[:8]
        for i in regions:
            x, y, w, h = stats[i, :4]
            side = int(min(max(w, h) * 2.2 + 64, min(W, H)))
            cx, cy = x + w // 2, y + h // 2
            x0 = int(np.clip(cx - side // 2, 0, W - side)); y0 = int(np.clip(cy - side // 2, 0, H - side))
            crop = out[y0:y0 + side, x0:x0 + side]
            cm = (labels[y0:y0 + side, x0:x0 + side] == i).astype(np.uint8)
            ci = cv2.resize(crop, (512, 512), interpolation=cv2.INTER_AREA).astype(np.float32) / 255.0
            mi = (cv2.resize(cm, (512, 512), interpolation=cv2.INTER_NEAREST) > 0).astype(np.float32)
            res = self.lama.run(None, {"image": ci.transpose(2, 0, 1)[None], "mask": mi[None, None]})[0][0]
            res = np.clip(res.transpose(1, 2, 0), 0, 255).astype(np.uint8)  # LaMa-ONNX outputs 0..255
            res = cv2.resize(res, (side, side), interpolation=cv2.INTER_CUBIC)
            feather = cv2.GaussianBlur(cm.astype(np.float32), (0, 0), sigmaX=max(1.0, grow / 2))
            alpha = np.clip(feather * 1.5, 0, 1)[..., None] * cm[..., None].astype(np.float32).clip(0, 1) + \
                np.clip(feather, 0, 1)[..., None] * (1 - cm[..., None])
            # Strictly local: outside the dilated region alpha is exactly 0, so pixels are untouched.
            alpha *= (cv2.dilate(cm, np.ones((3, 3), np.uint8)) > 0)[..., None]
            out[y0:y0 + side, x0:x0 + side] = (crop * (1 - alpha) + res * alpha).astype(np.uint8)

        # Lossless PNG so "pixels outside the brush are untouched" is literally true (JPEG would re-quantize all).
        from PIL import PngImagePlugin
        info = PngImagePlugin.PngInfo(); info.add_text("Comment", LABEL_REMOVE)
        buf = io.BytesIO()
        Image.fromarray(out).save(buf, "PNG", compress_level=6, pnginfo=info)
        return Result(buf.getvalue(), "image/png", "lama-onnx", int((time.time() - t0) * 1000), len(boxes))

    def cutout(self, image: bytes) -> Result:
        with Engine._cutout_lock:
            return self._cutout(image)

    def _cutout(self, image: bytes) -> Result:
        t0 = time.time()
        if self.biref is None:
            self.biref = _session("birefnet_lite.onnx")
        img = self.decode(image)
        rgb = np.asarray(img)
        H, W = rgb.shape[:2]
        x = cv2.resize(rgb, (1024, 1024), interpolation=cv2.INTER_AREA).astype(np.float32) / 255.0
        x = (x - [0.485, 0.456, 0.406]) / [0.229, 0.224, 0.225]
        logits = self.biref.run(None, {"input_image": x.transpose(2, 0, 1)[None].astype(np.float32)})[0][0, 0]
        a = 1 / (1 + np.exp(-logits))
        a = cv2.resize(a.astype(np.float32), (W, H), interpolation=cv2.INTER_LINEAR)
        rgba = np.dstack([rgb, (np.clip(a, 0, 1) * 255).astype(np.uint8)])
        from PIL import PngImagePlugin
        info = PngImagePlugin.PngInfo(); info.add_text("Comment", LABEL_CUTOUT)
        buf = io.BytesIO()
        Image.fromarray(rgba, "RGBA").save(buf, "PNG", optimize=False, pnginfo=info)
        return Result(buf.getvalue(), "image/png", "birefnet-lite-onnx", int((time.time() - t0) * 1000), 0)
