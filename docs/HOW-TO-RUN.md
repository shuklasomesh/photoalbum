# How to run Allframes

Nothing is deployed to the internet yet. You run the whole product on your own laptop.

## Option A: Docker (recommended, one command)

**You need:** Docker Desktop (Mac/Windows) or Docker Engine (Linux). In Docker Desktop, go to
Settings → Resources and give it **at least 8 GB of memory**. The background cut-out model alone
peaks at about 7 GB. With less memory, everything works except cut-out, which crashes the AI worker.

```bash
git clone <your repo url> allframes
cd allframes
docker compose up --build
```

- Needs about **8 GB of free disk** (the three images are ~6 GB together). The first build takes **10–20 minutes**. It downloads Java and Node dependencies plus about
  1.5 GB of AI models. Later starts take seconds: `docker compose up`.
- Wait until `docker compose ps` shows everything as healthy, then open **http://localhost:3000**.

### Logging in

1. Click **Create an album** and enter any 10-digit Indian mobile number, e.g. `9876543210`
   (only +91 numbers are accepted for now).
2. No SMS is sent. The 6-digit code is printed in the server log:

   ```bash
   docker compose logs backend | grep "DEV OTP"
   ```

3. Enter the code, then create an album.

### Trying each feature

| Feature | How |
|---|---|
| Guest upload | Album page → guest QR / link → open it (or scan the QR with your phone, see below) |
| Party Camera | Open the guest link → **Party Camera**. Shots develop at 9:00 next morning; as host, use **Develop everyone's rolls now** on the album page |
| Auto-album | Upload 15+ photos → album page → **Album draft** card. Analysis takes a few seconds per photo |
| Story mode | Draft page → **Play as story**. Family see it on the family link after you press **Looks good, accept album** |
| Editor and AI | Tap any photo → **Edit photo** → **Looks** / **AI** tab (paint over an object to remove it) |

### Stopping and resetting

```bash
docker compose down
```

```bash
docker compose down -v
```

The first command stops the app and keeps your albums. The second (`-v`) also **deletes all
albums and photos**.

## Opening it on your phone

The camera (Party Camera) and saving to the gallery only work over **HTTPS**. So
`http://<laptop-ip>:3000` on the same Wi-Fi will open the pages, but the camera button will not
work. Use a free HTTPS tunnel:

```bash
cloudflared tunnel --url http://localhost:3000
```

It prints a `https://….trycloudflare.com` address. Open that on any phone, or create a new share
link and scan the QR code. To install it: `brew install cloudflared` on Mac; on Windows/Linux see
developers.cloudflare.com/cloudflare-one/connections/connect-networks/downloads.

**Warning:** anyone who has that URL can reach your laptop's app while the tunnel runs. Close it
(Ctrl+C) when you're done testing.

## Option B: Without Docker (for development)

You need Java 21, Maven, Node 22, Python 3.12, PostgreSQL 16 with pgvector, and libvips plus
libheif. See README.md for the full list. In four terminals:

```bash
cd ai-worker && pip install -r requirements.txt && python download_models.py && uvicorn app:app --port 8090
```

```bash
docker run -d --name allframes-dev-db -p 5432:5432 -e POSTGRES_USER=albums -e POSTGRES_PASSWORD=albums -e POSTGRES_DB=albums pgvector/pgvector:pg16
```

```bash
cd backend && mvn spring-boot:run
```

```bash
cd web && npm ci && npm run dev
```

## Known limits (read before you show it to anyone)

- **Login is +91 only, and there is no SMS.** Real hosts can't log in until an SMS provider is added.
- **Party Camera develops at 9:00 India time** for everyone, whatever the guest's time zone.
- **The default secret in docker-compose.yml is for local use only.** Set `APP_HMAC_SECRET` to a
  long random value before anyone else uses your instance; share links are signed with it.
- **Photos are stored in a Docker volume on your laptop.** No backup. `docker compose down -v` deletes them.
- **Behind a company proxy**, put your proxy's CA certificate in `certs/` (see certs/README.md).
