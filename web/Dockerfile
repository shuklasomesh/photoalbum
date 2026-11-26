# Build context = repo root (see docker-compose.yml)
FROM node:22-slim
# Optional extra CA certificates (company proxies): Node only needs them as a PEM file.
COPY certs/ /tmp/certs/
RUN cat /tmp/certs/*.crt > /etc/extra-ca.pem 2>/dev/null || true
ENV NEXT_TELEMETRY_DISABLED=1
WORKDIR /app
COPY web/package.json web/package-lock.json ./
RUN if [ -s /etc/extra-ca.pem ]; then export NODE_EXTRA_CA_CERTS=/etc/extra-ca.pem; fi; npm ci --no-audit --no-fund
COPY web/ ./
# The API address is baked into the build (Next.js rewrites are resolved at build time).
ARG API_ORIGIN=http://backend:8080
ENV API_ORIGIN=$API_ORIGIN
RUN if [ -s /etc/extra-ca.pem ]; then export NODE_EXTRA_CA_CERTS=/etc/extra-ca.pem; fi; npm run build
EXPOSE 3000
CMD ["npx", "next", "start", "-p", "3000", "-H", "0.0.0.0"]
