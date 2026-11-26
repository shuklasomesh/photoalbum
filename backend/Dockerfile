# Build context = repo root (see docker-compose.yml)
FROM maven:3.9-eclipse-temurin-21 AS build
# Optional, e.g. behind a company proxy: --build-arg MAVEN_OPTS="-Dhttps.proxyHost=... -Dhttps.proxyPort=..."
ARG MAVEN_OPTS=""
COPY certs/ /usr/local/share/ca-certificates/extra/
RUN update-ca-certificates >/dev/null 2>&1 || true; \
    mkdir -p /tmp/split && cd /tmp/split && \
    for f in /usr/local/share/ca-certificates/extra/*.crt; do [ -f "$f" ] && csplit -s -z -f "$(basename "$f")-" "$f" '/-----BEGIN CERTIFICATE-----/' '{*}'; done; \
    for c in /tmp/split/*; do [ -f "$c" ] && keytool -importcert -noprompt -cacerts -storepass changeit -alias "$(basename "$c")" -file "$c" >/dev/null 2>&1; done; true
WORKDIR /src
COPY backend/pom.xml .
RUN mvn -q -B dependency:go-offline
COPY backend/src src
RUN mvn -q -B -DskipTests package

FROM eclipse-temurin:21-jre
COPY certs/ /usr/local/share/ca-certificates/extra/
RUN update-ca-certificates >/dev/null 2>&1 || true
# Previews: libvips via pyvips. iPhone HEIC is HEVC: the libde265 plugin is REQUIRED.
# Check the HEVC patent/licence position before shipping commercially.
RUN sed -i 's#http://\(archive\|security\).ubuntu.com#https://\1.ubuntu.com#g' /etc/apt/sources.list.d/*.sources /etc/apt/sources.list 2>/dev/null; \
    apt-get update && apt-get install -y --no-install-recommends \
      python3 python3-pip libvips42t64 libheif-plugin-libde265 \
    && PIP_CERT=/etc/ssl/certs/ca-certificates.crt pip3 install --no-cache-dir --break-system-packages pyvips \
    && rm -rf /var/lib/apt/lists/*
RUN useradd -r -u 1001 app && mkdir -p /app/tools /data && chown app /data
COPY tools/make_proxy.py /app/tools/make_proxy.py
COPY --from=build /src/target/album-backend-*.jar /app/app.jar
USER app
ENV APP_PROXY_SCRIPT=/app/tools/make_proxy.py APP_STORAGE_DIR=/data
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
