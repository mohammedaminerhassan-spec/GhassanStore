# ── Builder ──
FROM drogonframework/drogon:latest AS builder
RUN apt-get update && apt-get install -y --no-install-recommends \
    libcurl4-openssl-dev libjsoncpp-dev libpq-dev uuid-dev libssl-dev libhiredis-dev ca-certificates \
    && rm -rf /var/lib/apt/lists/*

WORKDIR /app
COPY CMakeLists.txt config.json ./
COPY src ./src
RUN mkdir build && cd build && cmake .. -DCMAKE_BUILD_TYPE=Release && make -j$(nproc) && strip ghassanstore_backend

# ── Runtime ──
FROM ubuntu:22.04
RUN apt-get update && apt-get install -y --no-install-recommends \
    libcurl4 libjsoncpp25 libpq5 libssl3 uuid-runtime libhiredis0.14 ca-certificates curl libc-ares2 libbrotli1 zlib1g libmariadb3 libsqlite3-0 \
    && rm -rf /var/lib/apt/lists/* && ldconfig

WORKDIR /app
COPY --from=builder /app/build/ghassanstore_backend ./ghassanstore_backend
COPY --from=builder /app/config.json ./config.json
COPY config.json.template ./config.json.template
COPY docker-entrypoint.sh ./docker-entrypoint.sh
COPY database ./database
RUN chmod +x ./ghassanstore_backend ./docker-entrypoint.sh && apt-get update && apt-get install -y --no-install-recommends python3 && rm -rf /var/lib/apt/lists/*

# Non-root with nologin — أخف وأأمن
RUN useradd -m -s /usr/sbin/nologin app && chown -R app:app /app && mkdir -p /app/uploads && chown app:app /app/uploads

USER app

EXPOSE 8080
HEALTHCHECK --interval=15s --timeout=5s --retries=3 CMD curl -f http://localhost:8080/api/v1/health || exit 1
# FFmpeg NOT in server — only Android (as requested)
# Server does only DB + Agora signaling + FCM/Gemini/Groq via libcurl (pointer-safe, خفيف)
ENTRYPOINT ["./docker-entrypoint.sh"]
