# ── Builder ──
FROM drogonframework/drogon:latest AS builder
RUN apt-get update && apt-get install -y \
    libcurl4-openssl-dev libjsoncpp-dev libpq-dev uuid-dev libssl-dev \
    && rm -rf /var/lib/apt/lists/*

WORKDIR /app
COPY CMakeLists.txt config.json ./
COPY src ./src
RUN mkdir build && cd build && cmake .. -DCMAKE_BUILD_TYPE=Release && make -j$(nproc)

# ── Runtime ──
FROM ubuntu:22.04
RUN apt-get update && apt-get install -y \
    libcurl4 libjsoncpp25 libpq5 libssl3 uuid-runtime ca-certificates \
    && rm -rf /var/lib/apt/lists/*

WORKDIR /app
COPY --from=builder /app/build/ghassanstore_backend ./ghassanstore_backend
COPY --from=builder /app/config.json ./config.json
COPY database ./database

# Non-root
RUN useradd -m app && chown -R app:app /app
USER app

EXPOSE 8080
# FFmpeg NOT in server — only Android (as requested)
# Server does only DB + Agora signaling + FCM/Gemini/Groq via libcurl
CMD ["./ghassanstore_backend"]
