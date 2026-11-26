# ARCHITECTURE.md

Status: DRAFT for approval. Nothing here is built.

## 1. Overview
```
Host app / Guest page / Elder receive page  (Next.js PWA, CloudFront)
            |  axios (HTTPS, JSON, presigned S3 uploads)
        Spring Boot modular monolith (ECS Fargate)  <---->  Postgres+pgvector (RDS)
            |                                   |
          SQS (jobs, DLQ)                    S3 (originals, proxies, audio, AI outputs)
            |
  Python FastAPI workers (ECS)  -> embeddings, quality scores, face-box guard
            |
  EditProvider adapter -> fal.ai / Gemini image API (via router, kill switch)
  OTP adapter, STT adapter (provider-pluggable)
```
Region: ap-south-1. Infra as Terraform.

## 2. Backend modules (package boundaries enforced by ArchUnit tests)
| Module | Responsibility |
|--------|---------------|
| identity | Phone OTP (adapter), sessions/JWT, adult attestation |
| albums | Albums, members, share links, QR, expiry, trash/recovery |
| media | Upload sessions, presigned URLs, SHA-256 dedupe, proxy jobs |
| contribute | Zero-account guest upload via capability token |
| receive | Elder receive page API (originals download, Hindi/English) |
| editing | Edit graph, versions, undo pointer, export |
| curation | Orchestrates scoring, dedupe, clustering, best-pick, layout draft |
| aijobs | EditProvider router, jobs, idempotency, DLQ handling |
| credits | Append-only ledger (reserve/commit/refund) |
| voice | Audio upload, STT adapter, transcript, search index |
| consent | Consents table, attestations, moderation records |
| events | Instrumentation table and queries |
Modules talk through interfaces and domain events, not each other's tables.

## 3. Data model (core tables, abbreviated)
- `users(id, phone_hash, dob_attested, created_at)`
- `albums(id, owner_id, title, event_type, expires_at, deleted_at)`
- `share_links(id, album_id, token_hash, scope, expires_at, revoked_at)`
- `assets(id, album_id, sha256, s3_key, mime, bytes, uploader_ref, created_at)` -- unique(album_id, sha256)
- `derivatives(id, asset_id, kind, s3_key, params_hash)` -- proxies, AI outputs, audio transcodes
- `edit_versions(id, asset_id, version, ops jsonb, parent_id, created_at)`; `edit_pointer(asset_id, current_version_id)`
- `ai_nodes(id, edit_version_id, provider, model, prompt, seed, input_sha256, output_asset_id, face_guard_result, label)`
- `embeddings(asset_id, model, vector)` (pgvector) -- no face embeddings
- `quality_scores(asset_id, blur, exposure, eyes_closed_flag, aesthetic)` -- flags only, no landmarks stored
- `clusters`, `curation_drafts(id, album_id, picks jsonb, layout jsonb, accepted_changes jsonb)`
- `jobs(id, idempotency_key unique, type, status, attempts, provider, cost_micros, user_id, ...)`
- `credit_ledger(id, user_id, kind[reserve|commit|refund|grant], amount, job_id, created_at)` -- insert-only, no updates/deletes
- `voice_stories(id, asset_id, audio_asset_id, transcript, lang, provenance='family-provided')`
- `consents(id, subject_ref, album_id, text_version, attested_at, ip_hash)`
- `events(id, name, album_id, actor_ref, props jsonb, at)`

## 4. Key flows
**Guest upload (no account):** share link token -> `POST /contribute/sessions` returns scoped
capability -> presigned S3 PUT per file -> `POST /contribute/complete` (verify SHA-256, rate-limit,
size/type checks, moderation job) -> asset appears; event `guest_upload` logged with a random
guest id (cookie), not a person.

**Receive (elder):** one page: big button -> fetch original URLs -> save via share sheet or download;
fallback zip. Time to first save measured client-side and sent as an event.

**Curation (M3):** asset created -> proxy -> SQS -> worker: embedding, phash, quality, eyes-closed
flag -> backend dedupes (phash+embedding), clusters (time window + embedding), best-pick
(quality, aesthetic, variety constraint), layout draft. Host edits are logged as acceptance data.

**AI edit (M4):** client requests -> credits reserve -> router picks provider by task/cost (kill
switch checked) -> submit -> poll -> face-region guard -> store frozen output -> label in
metadata and UI -> credits commit (or refund on failure). **Re-render never calls a provider.**

**Voice story (M5):** browser MediaRecorder (webm/opus; Safari mp4 fallback) -> upload -> STT
adapter -> transcript stored beside audio, `provenance=family-provided` -> searchable.

## 5. Immutability, edits, undo
Originals never overwritten. Edit versions are JSONB op lists; undo moves `edit_pointer`.
Client-side ops (filters/FX) are deterministic shader params. AI ops reference a frozen
asset; they are the only non-reproducible nodes and are never re-run.

## 6. Security and privacy controls
- Share tokens: random, hashed at rest, scoped (contribute vs receive vs view), revocable, expiring.
- S3 private; access only via short-lived presigned URLs / CloudFront signed URLs.
- Phone numbers hashed for lookup; plaintext only where OTP delivery requires it.
- EXIF GPS stripped from proxies; originals preserved but never public.
- Deletion: soft-delete (trash) then hard delete job cascading to derivatives, embeddings, audio, transcripts, AI outputs.
- Auto-expiry job for abandoned albums with advance notice.
- Provider calls: only the derived image sent; zero-retention terms verified per provider before enabling.
- Moderation on uploads and AI outputs (provider choice is an open decision; self-hosted classifier preferred).
- No face recognition or face embeddings persisted. Face detector outputs boxes in memory only.

## 7. Reliability
Idempotency keys on every mutating job endpoint; SQS visibility timeouts plus DLQ with alarm;
workers are idempotent on `(asset_id, step, version)`. Health checks: liveness, readiness
(DB, SQS), worker heartbeat.

## 8. Observability
Structured logs, request ids, CloudWatch metrics and alarms. Product events in the `events`
table with a documented set of SQL views (conversion, time-to-first-save, curation acceptance,
AI keep/revert, cost per edit). No third-party analytics SDKs.

## 9. Dependencies (each justified when added)
Backend: Spring Boot, Flyway, Postgres driver, springdoc-openapi (OpenAPI required), Testcontainers (tests), ArchUnit (boundaries).
Web: Next.js, TypeScript, axios, Konva. Workers: FastAPI, an ONNX/Torch runtime for the chosen embedding model.
Everything else needs a stated reason in the commit that adds it.

## 9b. Deviations decided during M2
- **Editor renders with raw WebGL1 (one fragment shader), not Konva/Pixi.** A single image through one
  shader needs no scene graph; the editor route costs 9 kB of JS. Konva is still planned for the
  M3 album layout canvas. WebGL1 (not 2) for old/cheap Android GPUs.
- **Fonts:** self-hosted @fontsource variable fonts (Inter, Fraunces, Noto Sans Devanagari) for the
  design system; Devanagari coverage is needed for the Hindi screens.
- **Edit versions store full op snapshots**, not deltas: rendering never replays history, and a
  version can be restored without its ancestors.

## 9c. Decided during M4 (AI)
- **Self-hosted AI worker first** (`ai-worker/`, FastAPI + ONNX Runtime on CPU): LaMa (Apache-2.0)
  object removal, BiRefNet-lite (MIT) cut-out, YuNet (MIT) face guard. Hosted providers (fal.ai,
  Gemini) plug into the same `EditProvider` interface later; they are NOT built yet.
- **Face guard is enforced in the worker**, not only the UI: a brush touching a detected face is
  refused (422 `face_protected`) and refunded. Removal edits only brushed pixels (lossless PNG output).
- **AI job queue is Postgres (SKIP LOCKED + leases)**, not SQS yet: same contract (idempotency key,
  retries with backoff, `dead` state = DLQ, status polling). Swap transport when we deploy to AWS.
- **Measured worker memory:** object removal ~1.0 GB peak; cut-out ~6.8 GB peak (12.3 GB with ORT's
  memory arena, now disabled). Cut-outs are serialized. A worker needs >= 8 GB RAM, or cut-out
  should move to a GPU/hosted provider.
- Website at `/` is public and indexable; `/g`, `/r`, `/albums`, `/login` are `noindex`.

## 9d. Decided during M3 (curation)
- **Analysis** (worker `/v1/analyze`, ~0.35 s/photo on CPU after warm-up, ~1.2 GB RAM): SigLIP 2 base
  image embedding (pgvector, HNSW cosine), DCT perceptual hash, Laplacian sharpness (face region when
  a face is found), exposure, YuNet face count + MediaPipe eye-blink per face crop (COUNTS only),
  k-means palette, zero-shot "moment" tags. Search text uses the int8 SigLIP 2 text tower.
- **Aesthetic score is a proxy** (SigLIP similarity to good/bad photo descriptions), not a trained
  aesthetic model. LAION's predictor was rejected (CLIP-L dependency, documented Western bias).
- **Curation is a pure, deterministic Java function** (`CurationEngine`), unit-tested; thresholds in
  `Params` are tuned only through `eval/curation`.
- **Undated photos** (WhatsApp strips EXIF) never use the time-based burst rule and are chaptered by
  visual clustering. Found by the evaluation harness, not by review.
- Host corrections (`curation_overrides`) are inputs to every regeneration and the main evaluation signal.

## 10. Rejected alternatives
- Lambda for ML: cold starts and size limits for model loading.
- Separate vector DB: unnecessary at this scale.
- Client-held JWT for guests: capability tokens are simpler and revocable.
- Re-rendering AI nodes: non-deterministic; rule 2 forbids it.
- Storing landmarks for eyes-closed: privacy cost without need.

## 11. Known unknowns
- Which embedding model wins (decided by eval, M3).
- Moderation provider, OTP vendor, STT vendor.
- Real monthly cost: to be modelled after Milestone -1 gives usage numbers; I won't quote figures now.
- Whether iOS PWA can save originals to the gallery at all (M1 device test).

## 12. Biggest architectural risks
1. Photos of children and third parties uploaded by anonymous guests: consent model is thin.
2. Presigned-upload abuse (storage cost, illegal content): needs rate limits, size caps, moderation before visibility.
3. pgvector on RDS under many concurrent albums: acceptable now, revisit if it isn't.
4. HEIC handling: libvips build must include HEIF support, and browsers differ on decoding.
5. Face-region guard false negatives (see PLAN.md section 5).
