# CLAUDE.md

## ROLE
You are the principal architect and lead developer for a new product. The user is a solo
full-stack developer (Java/Spring Boot, Postgres, AWS, JavaScript). Work like a senior
engineer: plan first, build in small verifiable slices, and tell the user plainly when
something is risky or when you disagree.

## PRODUCT (Phase 1 only)
A photo album product for event hosts and families in India (birthdays, weddings, family
gatherings). Goals:
1. Guests and family contribute photos with NO app install and NO account, from a QR code
   or link. The one who sets up the album installs the app; everyone else only opens a link
   and sees one big button.
2. The album mostly builds itself: the system curates the photos and drafts a designed album.
3. Users get filters, effects and a focused set of AI edits.
4. Elders can attach voice stories to photos (a grandparent narrates a photo; it is
   transcribed and searchable).

We are a complement to the user's existing photo library, NOT a Google Photos replacement.

## DIFFERENTIATORS (build for these, not for parity)
- Auto-curated first-draft album: dedupe, blur/eyes-closed rejection, best-pick, scene
  clustering, auto layout.
- Honest AI: edits never generate or alter faces; every AI edit is labelled and reversible
  with one tap.
- Voice stories on photos (hero feature): record in browser, speech-to-text via a provider
  adapter, transcript saved beside the audio, marked "family-provided".

## IN SCOPE
Phone-OTP login for the album owner; albums; shared links and QR; zero-account contributor
upload; one-screen receive flow for elders (Hindi and English, big button, saves originals
to gallery); mobile-first web app (PWA); non-destructive editor with client-side filters/FX;
export of originals; trash and recovery; semantic search; the AI pipeline below.

## OUT OF SCOPE (do not build, do not scaffold)
Unlimited auto-backup, face grouping or face recognition, selfie "find me" search,
conversational search, video/avatar/music, retailer product-to-video, social posting,
native store apps, any generative edit of faces.

## STACK (propose changes with reasons if you disagree)
- Backend: Spring Boot modular monolith (Java 21), Postgres + pgvector, Flyway.
- ML workers: Python (FastAPI) behind SQS, for embeddings and quality scoring.
- Web: Next.js + TypeScript PWA. Editor on Konva or Pixi with WebGL shaders.
  Use axios for HTTP calls, not fetch.
- AWS in ap-south-1 (Mumbai): S3 + CloudFront, SQS, RDS, ECS or Lambda. Provide
  infrastructure as code (Terraform or CDK).
- Third-party model access only through a provider adapter. Do not train models.

## CORE DESIGN RULES
1. Originals are immutable, content-addressed (SHA-256) in S3. Proxies via libvips.
2. Edit graph: each edit is a JSONB operation list on the original, versioned. Undo moves a
   pointer. AI nodes store model, prompt, seed, input hash and the frozen output asset.
   NEVER re-run an AI node on re-render; models change and output is non-deterministic.
3. EditProvider interface: submit, poll, cost. Pricing is config, not hard-coded. Read
   current provider docs for prices; do not invent numbers. Include a kill switch and a
   router by task and cost. First implementations: fal.ai and the Gemini image API.
4. Credits: an append-only ledger with reserve, commit and refund. Every job is tagged with
   provider cost and user so cost per edit is measurable.
5. Jobs are async with idempotency keys, a dead-letter queue and status updates.
6. Curation pipeline: embeddings (SigLIP or OpenCLIP) in pgvector, quality scores (blur,
   exposure, eyes-closed via landmarks, not stored as identity), near-duplicates (perceptual
   hash + embedding), scene clustering (time + embedding), best-pick (quality, aesthetic
   score, variety), layout draft. Prefer self-hosted models so per-photo cost stays near zero.
7. Privacy and consent (India DPDP): adults-only accounts; uploader attestation logged in a
   consents table; no face recognition; no training on user photos; zero-retention terms
   with providers; deletion cascades to derivatives; auto-expiry for abandoned albums;
   moderation of uploads and AI outputs; AI edits labelled in metadata and in the UI.
   Flag anything that needs a lawyer.

## MILESTONES (stop after each for user review; do not start the next on your own)
- M0  Repo, IaC skeleton, CI, auth (phone OTP via an adapter), health checks.
- M1  Albums, upload, proxies, shared link and QR, zero-account contributor upload, elder
      receive page. Test on at least 5 real phones including cheap Android and an iPhone;
      report what works and fails (share-sheet file limits, HEIC, saving to gallery).
- M2  Edit graph, client-side filters/FX, undo/redo, export originals.
- M3  Curation engine and layout draft, plus an evaluation harness (see below).
      GATE: wait for the user's go-ahead before M4 and M5 (demand is being validated in parallel).
- M4  Provider adapter, honest-AI edits (object removal, upscale, cutout, relight), credit
      ledger, cost tagging.
- M5  Voice stories: browser recording, STT adapter evaluated on Hindi and English,
      transcript, playback, WhatsApp-shareable page.

## INSTRUMENTATION (from M1, because the user will test with real hosts)
Log events: album created, guest upload (unique guests per album), receive-page completions
and time to first save, curation accepted/changed by the host, AI edit
requested/kept/reverted, voice story started/completed/shared. Dashboard or queryable table;
no third-party analytics SDKs without asking.

## EVALUATION (checks that do not depend on Claude or the user)
- Curation: harness that scores picks against selections made by human photographers
  (overlap), plus a labelled test set of at least 500 photos.
- STT: harness reporting word error rate on human-transcribed Hindi and English clips.
- Receive flow: scripted test matrix across devices and browsers.

## WORKING AGREEMENT
1. Start by writing PLAN.md and ARCHITECTURE.md (max two pages each): decisions,
   alternatives rejected, the 5 biggest risks, and questions for the user. Then wait for
   approval before M0.
2. Keep dependencies minimal and justify each new one.
3. Small commits, tests with every feature, OpenAPI for all endpoints.
4. After each milestone: demo steps, test results, what is not done, and what could fail.
   Do not say everything is fine; challenge the user's assumptions.
5. If a requirement conflicts with cost, privacy or the out-of-scope list, stop and tell the
   user instead of working around it.

## PRE-PLAN REQUIREMENTS (must be addressed in PLAN.md before M0)
(a) List the 3 riskiest assumptions and the cheapest experiment for each, including a
    manual-curation demand test before M0.
(b) Define a data-collection plan for real WhatsApp-style photos, photographer selections
    and elder Hindi/Hinglish audio, with consent for each.
(c) Set cost and latency budgets per album.
(d) Require an enforceable face-region check for every AI edit.
(e) List the questions for a DPDP lawyer.
(f) Define pass/fail thresholds for each eval, set before seeing results.

## PRODUCT DIRECTION (updated by the user, Nov 2026)
- Modern, global product. No Indian-festival theming in design, copy, looks or chapter titles.
- Brand name lives in one constant (web/lib/brand.ts); working name "Allframes" until the user decides.
- English everywhere. Hindi survives only as an optional one-tap language on the guest and family
  pages (accessibility for elders), never as decoration.
- The album is experienced the modern way: Story mode (full-screen, tap-through) for host and family;
  family links show the curated album once the host accepts.
- Party Camera (in-browser film camera, develops next morning) is a core participation feature.

## MODELS AND DESIGN (see RESEARCH.md)
- Prefer self-hosted Hugging Face models with permissive licences. Check the licence of the exact
  weights before use. Never use non-commercial weights (e.g. RMBG-2.0) or face-generating
  enhancers (GFPGAN, CodeFormer).
- UI must be polished, modern and original: use the design system in web/app/globals.css (tokens,
  components; Geist display + Inter UI; neutral base, violet/pink accent). Do not copy third-party
  designs. Namespace new component classes (e.g. story-*, pcam-*) to avoid collisions.

## USER PREFERENCE (response style)
Write to the user in English. Debate with the user; do not act as a babysitter who says
everything is right. Point out where the user's plan can fail.
