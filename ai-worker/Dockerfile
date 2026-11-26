# Build context = repo root (see docker-compose.yml)
FROM python:3.12-slim
COPY certs/ /usr/local/share/ca-certificates/extra/
RUN update-ca-certificates >/dev/null 2>&1 || true
ENV PIP_CERT=/etc/ssl/certs/ca-certificates.crt SSL_CERT_FILE=/etc/ssl/certs/ca-certificates.crt
# MediaPipe needs EGL even on CPU. Package sources over HTTPS (works behind HTTPS-only proxies too).
RUN sed -i 's#http://deb.debian.org#https://deb.debian.org#g' /etc/apt/sources.list.d/*.sources 2>/dev/null; apt-get update && apt-get install -y --no-install-recommends libegl1 libgles2 libgl1 libglib2.0-0 && rm -rf /var/lib/apt/lists/*
WORKDIR /app
COPY ai-worker/requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt
COPY ai-worker/download_models.py .
RUN python download_models.py models
COPY ai-worker/worker.py ai-worker/analyze.py ai-worker/app.py ./
RUN useradd -r -u 1001 app
USER app
EXPOSE 8090
CMD ["uvicorn", "app:app", "--host", "0.0.0.0", "--port", "8090"]
