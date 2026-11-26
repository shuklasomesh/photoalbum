"""Download pinned, permissively licensed ONNX models from Hugging Face into ./models.
LaMa (Apache-2.0), BiRefNet-lite (MIT), YuNet (MIT). Run once per container build."""
import hashlib, os, sys, urllib.request

MODELS = {
    "lama.onnx": "https://huggingface.co/Carve/LaMa-ONNX/resolve/main/lama_fp32.onnx",
    "birefnet_lite.onnx": "https://huggingface.co/onnx-community/BiRefNet_lite-ONNX/resolve/main/onnx/model.onnx",
    "yunet.onnx": "https://huggingface.co/opencv/face_detection_yunet/resolve/main/face_detection_yunet_2023mar.onnx",
    # SigLIP 2 (Apache-2.0 upstream google/siglip2-base-patch16-224), ONNX export by onnx-community.
    "siglip2_vision.onnx": "https://huggingface.co/onnx-community/siglip2-base-patch16-224-ONNX/resolve/main/onnx/vision_model.onnx",
    "siglip2_text_int8.onnx": "https://huggingface.co/onnx-community/siglip2-base-patch16-224-ONNX/resolve/main/onnx/text_model_quantized.onnx",
    "siglip2_tokenizer.json": "https://huggingface.co/onnx-community/siglip2-base-patch16-224-ONNX/resolve/main/tokenizer.json",
    # MediaPipe Face Landmarker: eye-blink blendshapes for the eyes-closed check (counts only, nothing stored).
    "face_landmarker.task": "https://storage.googleapis.com/mediapipe-models/face_landmarker/face_landmarker/float16/1/face_landmarker.task",
}

def main(dest="models"):
    os.makedirs(dest, exist_ok=True)
    for name, url in MODELS.items():
        path = os.path.join(dest, name)
        if not os.path.exists(path):
            print(f"downloading {name} …", flush=True)
            urllib.request.urlretrieve(url, path + ".part")
            os.replace(path + ".part", path)
        h = hashlib.sha256(open(path, "rb").read()).hexdigest()
        print(f"{name}  {os.path.getsize(path) // 1_000_000} MB  sha256={h[:16]}…")

if __name__ == "__main__":
    main(*sys.argv[1:])
