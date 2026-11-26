# PLAN.md

Status: DRAFT for approval. No code is written until you approve. Open questions are at the end.

## 0. Position (where I disagree with the brief)
1. Demand is the riskiest assumption, not the tech. I propose a **Milestone -1 demand test**
   before M0 (section 2). It costs days, not weeks.
2. M0-M2 are mostly commodity work. I would build them thin and spend effort on M3 (curation),
   which is the actual differentiator.
3. The "no face edits" rule is not enforceable by prompt alone. It needs a face-region
   check (section 5).

## 1. Decisions
| # | Decision | Rejected alternative | Why |
|---|----------|---------------------|-----|
| D1 | Modular monolith (Spring Boot, Java 21) | Microservices | One developer; one deploy; module boundaries enforced by tests |
| D2 | Postgres + pgvector on RDS | Dedicated vector DB | Album-scale (hundreds to low thousands of vectors per album) needs no separate store |
| D3 | Python FastAPI workers behind SQS | Run models in JVM (DJL/ONNX) | Python ML ecosystem; independent scaling; failure isolation |
| D4 | ECS Fargate for API and workers | Lambda | Image-heavy, long-running, model-loading jobs suit containers. Lambda only for tiny glue |
| D5 | Terraform | CDK | Plain, readable, no extra runtime for a solo dev |
| D6 | Next.js PWA, axios for HTTP | Native apps (out of scope) | As specified |
| D7 | Editor: Konva for compositing and layout, custom WebGL shaders for filters | Pixi-only | Konva suits album layout; shader filters are isolated |
| D8 | Phone OTP via adapter (provider chosen in M0 after checking DLT/India rules) | Single hard-coded SMS vendor | India SMS requires DLT registration; adapter keeps it swappable |
| D9 | Originals in S3 keyed by SHA-256; proxies via libvips | Store derived files as truth | Immutability, free dedupe of exact duplicates |
| D10 | Events logged to a Postgres `events` table | Third-party analytics SDK | Forbidden without asking; queryable with SQL |

Stack change proposed: none. One note: SigLIP vs OpenCLIP is decided by the M3 eval harness,
not by opinion.

## 2. Milestone -1: demand and risk experiments (before M0)
Riskiest assumptions and cheapest experiment for each:

| Assumption | Cheapest experiment | Pass signal (set now) |
|-----------|--------------------|----------------------|
| A1: Hosts can get guests to upload without an account | 3-5 real events using a bare upload page (a static page plus an S3 presigned form) shared via WhatsApp/QR | >=40% of invited guests who open the link upload >=1 photo; >=10 unique uploaders per event |
| A2: Auto-curation beats the host doing it by hand | Run an off-the-shelf pipeline (scripts, no UI) on those events; compare with a photographer's selection of the same album | Host prefers draft or rates it "usable with <15 min edits" in >=60% of events |
| A3: Elders will record and share a voice story | 5 elders, one guided session each; record on a phone browser | >=3 of 5 complete a recording unaided |
| A4: Receive flow can save originals to the gallery on real phones | 5-device test of the M1 receive prototype (HEIC, share sheet, large files) | Reports what works per device; fail = cannot save originals on >1 target device class |

Caveat: the thresholds above are my proposals. You must confirm or change them before you
see any data.

## 3. Data collection plan (real, raw data)
| Data | Source | Consent | Storage |
|------|--------|---------|---------|
| Real event photos, WhatsApp-style (compressed, EXIF stripped) | Volunteer hosts from the demand test | Written, per-album, host plus each contributor via attestation; stated purpose = evaluation only | Encrypted bucket, access logged, deleted on a stated date |
| Photographer selections | 2-3 working event photographers pick best N from each album, blind to each other | Paid contract with IP and data-use terms | Same bucket, separate labels table |
| Elder voice (Hindi, Hinglish, English; cheap phones) | Elders in volunteers' families | Recorded consent by the speaker (and a family member for the elder) | Same bucket |
| Human transcripts | Native-speaker transcribers | Contract | Labels table |

Rules: no scraping, no public datasets passed off as target data; public sets only for
sanity baselines. Target: >=500 labelled photos from >=8 distinct events across >=3 event
types, with >=2 photographers per album (so inter-rater agreement is measurable).

## 4. Budgets (proposals; confirm)
| Item | Budget |
|------|--------|
| Curation cost per photo | <= Rs 0.05 (self-hosted, CPU or small GPU) |
| Curation latency | 500-photo album draft in <= 10 min after last upload |
| Proxy generation | <= 3 s per photo at p95 |
| STT | measured cost per audio minute reported at M5; decision gate if > provider price you set |
| AI edits | cost is a config value from provider docs, read at M4; I will not invent numbers |
| Infra at 10 active albums | Rs/month figure computed in ARCHITECTURE.md after sizing, not guessed |

## 5. Honest-AI enforcement (rule d)
Every AI edit passes a **face-region guard**:
1. Detect face boxes on the input (self-hosted detector; boxes only, no identity, no embeddings kept).
2. Compute the edit's changed-pixel mask (input vs output) after alignment.
3. If changed pixels inside dilated face boxes exceed a threshold, reject the output and
   refund credits. Relight and upscale run on the non-face region or are blended so face
   pixels are copied from the original.
4. Log the outcome on the AI node. Test with a fixture set of adversarial images.
Limitation: a guard reduces risk; it does not prove a model never subtly changes a face.
Disclose that in the product terms.

## 6. Evaluation thresholds (rule f), to be fixed before looking at results
| Eval | Metric | Proposed pass |
|------|--------|---------------|
| Curation | Top-k overlap with photographers' consensus; photographers' own pairwise agreement is the ceiling | >= 70% of the inter-photographer overlap |
| Duplicate detection | Precision at fixed recall on labelled pairs | P >= 0.95 at R >= 0.85 |
| Blur/eyes-closed rejection | False-reject rate on good photos | <= 3% |
| STT | WER on human-transcribed clips, Hindi and English separately, per speaker | Set after baseline; I propose <= 25% Hindi, <= 15% English, with worst-speaker reported |
| Receive flow | Scripted matrix pass rate | 100% on target devices, failures documented on others |
Why proposed: I have no data yet. These are placeholders you should challenge.

## 7. Five biggest risks
1. **No demand / low guest conversion.** Mitigation: Milestone -1.
2. **DPDP and face handling.** Landmarks for eyes-closed are face processing. Mitigation:
   on-box only, nothing stored, lawyer sign-off before M3 ships.
3. **iOS and cheap-Android PWA limits** (saving originals, HEIC, share-sheet file caps).
   The "saves originals to gallery" promise may be partly impossible. Mitigation: M1 device test; fallback is a clear "download zip" path.
4. **Honest-AI guarantee is soft.** See section 5.
5. **Solo-developer scope.** Six milestones plus eval harnesses. Mitigation: ruthless
   cuts; M3 gate; I will flag slippage rather than hide it.

## 8. Questions for a DPDP lawyer (rule e)
1. Is eyes-closed detection via landmarks "biometric" or sensitive processing under DPDP if nothing is stored?
2. Who is the data fiduciary for guest-uploaded photos of third parties and children?
3. Is the uploader attestation enough consent for photos of other people, and is it valid for guests with no account?
4. Do you need verifiable parental consent when minors appear in photos (not as account holders)?
5. Cross-border transfer: provider models (fal.ai, Gemini) process outside India. What is permitted?
6. Voice recordings of elders: consent form wording, and for elders who cannot read it.
7. Retention, auto-expiry notice period, and deletion-cascade obligations.
8. Do evaluation datasets of real photos need separate consent and a deletion date?
9. Grievance officer and breach notification setup.
10. Use of third-party image providers: what "zero retention" contract language is required.

## 9. Order of work after approval
M-1 experiments (parallel to M0 prep) -> M0 -> M1 -> M2 -> M3 (+eval) -> **gate** -> M4 -> M5.
I stop after each milestone and report demo steps, test results, what is not done, and what could fail.

## 10. Questions for you
1. Do you accept the Milestone -1 demand test, and do you have 3-5 real events lined up in the next 2-4 weeks? If not, M0 starts but the demand risk stays open.
2. Confirm or change the thresholds in sections 2, 4 and 6.
3. Who are the 2-3 photographers, and who funds them?
4. Do you have access to the 5 phones (cheap Android, an iPhone) for M1? I cannot test on physical devices from here.
5. Is a lawyer engaged? I flag items but cannot give legal advice.
6. Hosting budget cap per month?
7. Which SMS/OTP vendor do you already have DLT registration with?
