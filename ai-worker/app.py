"""HTTP surface of the AI worker. Internal only: the Spring backend is the only client."""
import os
from fastapi import FastAPI, File, Header, HTTPException, Response, UploadFile
from pydantic import BaseModel
from analyze import Analyzer
from worker import BadInput, Engine, FaceProtected

app = FastAPI(title="ai-worker", docs_url=None, redoc_url=None)
engine = Engine()
_analyzer = None


def analyzer() -> Analyzer:
    global _analyzer
    if _analyzer is None:
        _analyzer = Analyzer()
    return _analyzer


class TextIn(BaseModel):
    text: str
TOKEN = os.environ.get("WORKER_TOKEN", "dev-worker-token")


def _auth(token: str | None):
    if token != TOKEN:
        raise HTTPException(401, "unauthorized")


def _reply(r):
    return Response(r.data, media_type=r.mime, headers={"X-Model": r.model, "X-Ms": str(r.ms), "X-Faces": str(r.faces)})


@app.get("/health")
def health():
    return {"status": "ok"}


@app.post("/v1/remove-object")
async def remove(image: UploadFile = File(...), mask: UploadFile = File(...), x_worker_token: str | None = Header(None)):
    _auth(x_worker_token)
    try:
        return _reply(engine.remove(await image.read(), await mask.read()))
    except FaceProtected as e:
        raise HTTPException(422, {"code": "face_protected", "message": str(e)})
    except BadInput as e:
        raise HTTPException(400, {"code": "bad_input", "message": str(e)})


@app.post("/v1/cutout")
async def cutout(image: UploadFile = File(...), x_worker_token: str | None = Header(None)):
    _auth(x_worker_token)
    try:
        return _reply(engine.cutout(await image.read()))
    except BadInput as e:
        raise HTTPException(400, {"code": "bad_input", "message": str(e)})


@app.post("/v1/analyze")
async def analyze(image: UploadFile = File(...), x_worker_token: str | None = Header(None)):
    """Curation signals: embedding, phash, sharpness, exposure, face/eyes-closed COUNTS, palette, moments."""
    _auth(x_worker_token)
    try:
        return analyzer().analyze(await image.read())
    except Exception as e:  # noqa
        raise HTTPException(400, {"code": "bad_input", "message": str(e)})


@app.post("/v1/embed-text")
def embed_text(body: TextIn, x_worker_token: str | None = Header(None)):
    _auth(x_worker_token)
    if not body.text.strip():
        raise HTTPException(400, {"code": "bad_input", "message": "empty text"})
    return {"embedding": [round(float(v), 6) for v in analyzer().embed_text(body.text)], "model": "siglip2-base-patch16-224"}
