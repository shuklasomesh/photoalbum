# Allframes

Every guest's photos. One album. See CLAUDE.md (rules), PLAN.md and ARCHITECTURE.md.

## Try it (one command)
```bash
docker compose up --build        # first build 10-20 min; then open http://localhost:3000
```
Login code: `docker compose logs backend | grep "DEV OTP"`. Phone testing, limits and resets:
**docs/HOW-TO-RUN.md**.

## Run locally for development
```bash
docker run -d --name allframes-dev-db -p 5432:5432 -e POSTGRES_USER=albums -e POSTGRES_PASSWORD=albums -e POSTGRES_DB=albums pgvector/pgvector:pg16
pip install pyvips            # needs libvips42 and, for iPhone HEIC, libheif-plugin-libde265
cd backend && mvn spring-boot:run
cd web && npm ci && npm run dev    # http://localhost:3000, /api/* is proxied to :8080
cd ai-worker && pip install -r requirements.txt && python download_models.py && uvicorn app:app --port 8090
```
The AI worker needs >= 8 GB RAM (cut-out peaks at ~6.8 GB on CPU).
Dev OTP codes are printed in the backend log (console sender, refused under the `prod` profile).

## Test
```bash
cd backend && TEST_DB_URL=jdbc:postgresql://localhost:5432/albums_test TEST_DB_USER=postgres TEST_DB_PASSWORD=postgres mvn verify
cd web && npm run typecheck && npm run build
# browser E2E against a running stack (Chromium emulation, NOT real phones):
GUEST=<contribute token> RECV=<receive token> node e2e/m1-flow.js
TOKEN=<owner session> AID=<album id> node e2e/m2-editor.js
TOKEN=<owner session> AID=<album id> SCENE=<asset id of ai-worker/tests/fixtures/scene.jpg> node e2e/m4-ai.js   # real models
cd ai-worker && python -m pytest -q tests
DATA=/tmp/smoke TOKEN=<owner session> node e2e/m3-draft.js        # build DATA with eval/curation/synth.py
BASE=http://localhost:3000 TOKEN=<owner session> python3 eval/curation/run.py <dataset>   # curation evaluation
```

## Pages
`/` public website, `/login` host sign-in, `/albums` dashboard, `/albums/[id]` links/QR/upload, `/albums/[id]/photo/[assetId]` editor, `/albums/[id]/draft` auto-built album, `/g/[token]` guest upload (no account), `/r/[token]` receive.

## API
OpenAPI UI `/swagger-ui.html`, spec `/v3/api-docs`. Health: `/actuator/health/liveness|readiness`.
