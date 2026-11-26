# RESEARCH.md: models, licences and creative direction

Date: 2026-11-22. Licences were read from Hugging Face model cards and GitHub. Re-check the exact
weights file before shipping. "Unverified" means it comes from memory, not from a source I read.

## 1. Model choices (self-hosted from Hugging Face unless noted)

| Task | Pick | Licence | Notes |
|---|---|---|---|
| Embeddings, search, clustering | `google/siglip2-base-patch16-*` | Apache-2.0 | Multilingual text tower, which helps Hindi search |
| Aesthetic score | LAION improved-aesthetic-predictor (CLIP ViT-L/14 + MLP) | Apache-2.0 (repo index, re-check) | Trained on Western web ratings, and an audit paper questions its "gaze". Weight it low; the photographer eval decides |
| Face boxes (face guard, quality) | `opencv/face_detection_yunet` | MIT | Boxes + 5 points only. Nothing is stored |
| Eyes closed | MediaPipe Face Landmarker blendshapes (eyeBlink) | Apache-2.0 (unverified) | YuNet's 5 points cannot tell open from closed |
| Upload / AI-output moderation | `Falconsai/nsfw_image_detection` | Apache-2.0 | NOT enough for CSAM. That needs hash matching and legal advice |
| Object removal | LaMa `big-lama` | Apache-2.0 (Places2 data CC-BY) | Non-diffusion, so it is fast on CPU or a small GPU |
| Cutout | BiRefNet | MIT (unverified) | **Do NOT use `briaai/RMBG-2.0`: its weights are non-commercial** |
| Upscale | Swin2SR (`caidas/*`) / Real-ESRGAN | Apache-2.0 / BSD-3 | **Never enable the GFPGAN face-enhance flag**: it invents facial detail |
| Hindi/English speech-to-text (M5) | AI4Bharat IndicConformer vs Whisper large-v3 | MIT / MIT | The Hindi checkpoint is gated. No trustworthy head-to-head exists, so our WER harness decides |

## 2. Conflicts with our own rules

1. **Relight vs "never alter faces".** IC-Light is a diffusion model that re-renders the whole
   image, faces included. Its weights are also tagged creativeml-openrail-m, which carries use
   restrictions. Proposal: ship relight as **non-generative** local tone and light adjustments
   (exposure, shadows, warmth masks). Use generative relight only if the face-region guard
   copies original face pixels back, and label it.
2. **Old-photo restoration** (GFPGAN/CodeFormer) generates faces, so it is out under our rule.
   CodeFormer is also non-commercial (unverified).
3. **Hosted APIs** (fal.ai, Gemini) stay for M4 behind the adapter. Self-host first when a model is
   permissive, cheap and good enough.

## 3. Creative direction: original ideas inside the scope

- **Celebration looks.** Filter presets tuned for Indian events and light (Haldi, Mehendi,
  Sangeet night, Diwali glow, Monsoon, Old Bombay film). Client-side WebGL, so they cost nothing to run.
- **Press-and-hold compare.** An honest before/after view, consistent with the "honest AI" promise.
- **Palette-matched album themes (M3).** The layout picks paper and accent colours from the
  event's own photos.
- **Story cards (M5).** Photo, voice and transcript become one WhatsApp-shareable card.
- **Chapters (M3).** Scene clusters get bilingual chapter titles ("Haldi", "Cake cutting").

## 4. Design system

Original work. I'm not copying any Dribbble shot. The theme is "warm keepsake": cream paper, deep ink,
marigold and vermilion accents. The display serif is Fraunces and the UI sans is Inter, with Noto
Sans Devanagari so Hindi renders properly. Big thumb-zone actions sit at the bottom, photos come
first, and dark mode is first-class.

Sources: huggingface.co/briaai/rmbg-2.0, huggingface.co/smartywu/big-lama,
github.com/AI4Bharat/IndicConformerASR, huggingface.co/lllyasviel/ic-light,
huggingface.co/google/siglip2-base-patch32-256, huggingface.co/Falconsai/nsfw_image_detection,
huggingface.co/opencv/face_detection_yunet, huggingface.co/caidas/swin2SR-classical-sr-x2-64,
github.com/xinntao/real-esrgan, arxiv.org/pdf/2601.09896 (aesthetic predictor audit).
