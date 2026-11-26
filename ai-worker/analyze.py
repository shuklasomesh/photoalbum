"""Photo analysis for curation. Returns numbers and an embedding, never identity:
faces and closed eyes are COUNTS; no face crops, landmarks or face embeddings leave this module.
Models: SigLIP 2 (Apache-2.0), YuNet (MIT), MediaPipe Face Landmarker (Apache-2.0)."""
from __future__ import annotations

import io, os, threading
import cv2
import numpy as np
from PIL import Image, ImageOps
from tokenizers import Tokenizer

import onnxruntime as ort

MODELS = os.environ.get("MODELS_DIR", os.path.join(os.path.dirname(__file__), "models"))

# Zero-shot "moment" labels for chapter titles. Kept short; the backend maps ids to English/Hindi titles.
MOMENTS = {
    "cake": "a photo of people cutting a birthday cake",
    "ceremony": "a photo of a wedding or religious ceremony",
    "details": "a close-up photo of details like hands, rings, jewellery or flowers",
    "dance": "a photo of people dancing at a party",
    "group": "a group photo of many people posing together",
    "portrait": "a portrait photo of one or two people",
    "couple": "a photo of a couple, a bride and groom",
    "food": "a photo of food and dishes on a table",
    "decor": "a photo of decorations, flowers and lights",
    "kids": "a photo of children playing",
    "speech": "a photo of someone giving a speech or people raising glasses for a toast",
    "stage": "a photo of a performance on a stage",
    "gifts": "a photo of gifts and presents",
    "venue": "a photo of a venue or a building",
}
# Aesthetic PROXY (not a trained aesthetic model): similarity to good-photo vs bad-photo descriptions.
GOOD = ["a beautiful, well composed photograph", "a sharp, professional photo of a happy moment", "a candid photo full of emotion"]
BAD = ["a blurry, out of focus photo", "an accidental photo of the floor or a pocket", "a dark, badly exposed photo", "a screenshot"]


def _sess(name: str) -> ort.InferenceSession:
    o = ort.SessionOptions()
    o.intra_op_num_threads = int(os.environ.get("ORT_THREADS", "0")) or os.cpu_count() or 1
    o.enable_cpu_mem_arena = False
    return ort.InferenceSession(os.path.join(MODELS, name), o, providers=["CPUExecutionProvider"])


class Analyzer:
    _lock = threading.Lock()

    def __init__(self):
        self.vision = _sess("siglip2_vision.onnx")
        self.text = None
        self.tok = Tokenizer.from_file(os.path.join(MODELS, "siglip2_tokenizer.json"))
        self.yunet = os.path.join(MODELS, "yunet.onnx")
        self.landmarker = None
        self.moment_ids = list(MOMENTS.keys())
        self.moment_emb = None
        self.good = self.bad = None

    # ---------- embeddings ----------
    def embed_text(self, text: str) -> np.ndarray:
        if self.text is None:
            self.text = _sess("siglip2_text_int8.onnx")
        ids = np.array([self.tok.encode(text.lower().strip()[:300]).ids], np.int64)
        e = self.text.run(["pooler_output"], {"input_ids": ids})[0][0]
        return e / np.linalg.norm(e)

    def embed_image(self, rgb: np.ndarray) -> np.ndarray:
        im = Image.fromarray(rgb).resize((224, 224), Image.BICUBIC)
        x = (np.asarray(im, np.float32) / 255.0 - 0.5) / 0.5
        e = self.vision.run(["pooler_output"], {"pixel_values": x.transpose(2, 0, 1)[None]})[0][0]
        return e / np.linalg.norm(e)

    def _prompts(self):
        if self.moment_emb is None:
            self.moment_emb = np.stack([self.embed_text(MOMENTS[k]) for k in self.moment_ids])
            self.good = np.stack([self.embed_text(t) for t in GOOD]).mean(0)
            self.bad = np.stack([self.embed_text(t) for t in BAD]).mean(0)

    # ---------- classic quality signals ----------
    @staticmethod
    def sharpness(gray: np.ndarray) -> float:
        return float(np.log10(cv2.Laplacian(gray, cv2.CV_64F).var() + 1.0))

    @staticmethod
    def phash(gray: np.ndarray) -> str:
        small = cv2.resize(gray, (32, 32), interpolation=cv2.INTER_AREA).astype(np.float32)
        d = cv2.dct(small)[:8, :8].flatten()
        med = np.median(d[1:])
        bits = 0
        for i, v in enumerate(d):
            if v > med:
                bits |= 1 << (63 - i)
        return f"{bits:016x}"

    @staticmethod
    def palette(rgb: np.ndarray, k: int = 4):
        px = cv2.resize(rgb, (64, 64), interpolation=cv2.INTER_AREA).reshape(-1, 3).astype(np.float32)
        crit = (cv2.TERM_CRITERIA_EPS + cv2.TERM_CRITERIA_MAX_ITER, 20, 1.0)
        cv2.setRNGSeed(7)
        _, labels, centers = cv2.kmeans(px, k, None, crit, 3, cv2.KMEANS_PP_CENTERS)
        counts = np.bincount(labels.flatten(), minlength=k)
        order = np.argsort(-counts)
        return [{"hex": "#%02x%02x%02x" % tuple(int(c) for c in centers[i]), "weight": round(float(counts[i] / counts.sum()), 3)} for i in order]

    def faces_and_eyes(self, rgb: np.ndarray, gray: np.ndarray):
        """Returns (faces, eyes_checked, eyes_closed, face_sharpness). Eyes are checked per face crop (handles group photos).
        Faces smaller than 40 px are counted but NOT checked, so 'closed == 0' never silently means 'not looked at'."""
        h, w = rgb.shape[:2]
        det = cv2.FaceDetectorYN.create(self.yunet, "", (w, h), 0.75, 0.3, 5000)
        _, found = det.detect(cv2.cvtColor(rgb, cv2.COLOR_RGB2BGR))
        if found is None:
            return 0, 0, 0, None
        boxes = sorted([f[:4].astype(int) for f in found], key=lambda b: -b[2] * b[3])
        faces, checked, closed, sharp = len(boxes), 0, 0, []
        if self.landmarker is None:
            from mediapipe.tasks.python import BaseOptions, vision
            self.landmarker = vision.FaceLandmarker.create_from_options(vision.FaceLandmarkerOptions(
                base_options=BaseOptions(model_asset_path=os.path.join(MODELS, "face_landmarker.task")),
                output_face_blendshapes=True, num_faces=1))
            import atexit
            atexit.register(self.landmarker.close)  # avoid MediaPipe's noisy __del__ at interpreter exit
        import mediapipe as mp
        for (x, y, bw, bh) in boxes[:12]:
            if bw < 40 or bh < 40:  # too small to judge eyes reliably
                continue
            mx, my = int(bw * 0.4), int(bh * 0.4)
            x0, y0, x1, y1 = max(0, x - mx), max(0, y - my), min(w, x + bw + mx), min(h, y + bh + my)
            crop = np.ascontiguousarray(rgb[y0:y1, x0:x1])
            sharp.append(self.sharpness(gray[y:y + bh, x:x + bw]) if bh > 0 and bw > 0 else 0)
            res = self.landmarker.detect(mp.Image(image_format=mp.ImageFormat.SRGB, data=crop))
            if res.face_blendshapes:
                checked += 1
                bs = {c.category_name: c.score for c in res.face_blendshapes[0]}
                if bs.get("eyeBlinkLeft", 0) > 0.55 and bs.get("eyeBlinkRight", 0) > 0.55:
                    closed += 1
        return faces, checked, closed, (max(sharp) if sharp else None)

    # ---------- main ----------
    def analyze(self, data: bytes) -> dict:
        with Analyzer._lock:
            img = ImageOps.exif_transpose(Image.open(io.BytesIO(data))).convert("RGB")
            k = min(1.0, 1280 / max(img.size))
            if k < 1:
                img = img.resize((int(img.width * k), int(img.height * k)), Image.LANCZOS)
            rgb = np.asarray(img)
            gray = cv2.cvtColor(rgb, cv2.COLOR_RGB2GRAY)
            self._prompts()
            emb = self.embed_image(rgb)
            faces, checked, closed, face_sharp = self.faces_and_eyes(rgb, gray)
            sims = self.moment_emb @ emb
            top = np.argsort(-sims)[:3]
            luma = gray.astype(np.float32)
            return {
                "embedding": [round(float(v), 6) for v in emb],
                "phash": self.phash(gray),
                "sharpness": round(self.sharpness(gray), 4),
                "face_sharpness": None if face_sharp is None else round(face_sharp, 4),
                "brightness": round(float(luma.mean() / 255.0), 4),
                "clipped_dark": round(float((luma < 8).mean()), 4),
                "clipped_bright": round(float((luma > 247).mean()), 4),
                "faces": faces,
                "eyes_checked": checked,
                "eyes_closed": closed,
                "aesthetic": round(float(emb @ self.good - emb @ self.bad), 5),
                "moments": [{"id": self.moment_ids[i], "score": round(float(sims[i]), 4)} for i in top],
                "palette": self.palette(rgb),
                "width": img.width, "height": img.height,
                "model": "siglip2-base-patch16-224",
            }
