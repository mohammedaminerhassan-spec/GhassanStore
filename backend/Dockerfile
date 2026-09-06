# ═══════════════════════════════════════════════════════════════════
# Pinned Drogon v1.9.13, built from source (Docker Hub carries no versioned
# tags — only :latest/:qt5 — so version pins live here as git tags).
# Multi-arch clean: ubuntu:24.04 has amd64+arm64 manifests (local + Oracle A1).
# ═══════════════════════════════════════════════════════════════════
ARG DROGON_VERSION=v1.9.13

# ── Drogon builder (shared) ──
FROM ubuntu:24.04 AS drogon-builder
ARG DROGON_VERSION
ENV DEBIAN_FRONTEND=noninteractive
# Robust apt for flaky network (Retries 5, Timeout 30, fix-missing)
RUN apt-get update -o Acquire::Retries=5 -o Acquire::http::Timeout=30 || apt-get update --fix-missing; \
    apt-get install -y --no-install-recommends -o Acquire::Retries=5 -o Acquire::http::Timeout=30 \
    git g++ cmake make pkg-config libjsoncpp-dev libcurl4-openssl-dev libssl-dev \
    libpq-dev uuid-dev libhiredis-dev zlib1g-dev ca-certificates \
    || apt-get install -y --fix-missing -o Acquire::Retries=5 \
    git g++ cmake make pkg-config libjsoncpp-dev libcurl4-openssl-dev libssl-dev \
    libpq-dev uuid-dev libhiredis-dev zlib1g-dev ca-certificates; \
    rm -rf /var/lib/apt/lists/*
RUN git clone --depth 1 --branch ${DROGON_VERSION} https://github.com/drogonframework/drogon.git /tmp/drogon \
 && cd /tmp/drogon && git submodule update --init \
 && mkdir build && cd build && cmake .. -DCMAKE_BUILD_TYPE=Release \
 && make -j$(nproc) && make install && ldconfig

# ── App builder ──
# P0 FIX: config.json is gitignored -> never COPY it (clean clone/CI fails).
# Copy template twice: once as config.json (for CMake POST_BUILD copy), once as template.
FROM drogon-builder AS app-builder
WORKDIR /app
COPY CMakeLists.txt config.json.template ./
RUN cp config.json.template config.json
ARG CACHEBUST=1
COPY src ./src
RUN mkdir build && cd build && cmake .. -DCMAKE_BUILD_TYPE=Release && make -j$(nproc) && strip ghassanstore_backend

# ── Runtime ──
# Plain ubuntu + runtime libs only (no compiler toolchain in prod).
FROM ubuntu:24.04
ENV DEBIAN_FRONTEND=noninteractive
RUN apt-get update -o Acquire::Retries=5 -o Acquire::http::Timeout=30 || apt-get update --fix-missing; \
    (apt-get install -y --no-install-recommends -o Acquire::Retries=5 -o Acquire::http::Timeout=30 \
    libcurl4 libjsoncpp25 libpq5 libhiredis1.1.0 libssl3 libuuid1 \
    python3 curl ca-certificates || apt-get install -y --no-install-recommends \
    libcurl4 libjsoncpp26 libpq5 libhiredis1.1.0 libssl3 libuuid1 \
    python3 curl ca-certificates) || apt-get install -y --fix-missing -o Acquire::Retries=5 \
    libcurl4 libjsoncpp-dev libpq5 libhiredis-dev libssl3 libuuid1 \
    python3 curl ca-certificates; \
    rm -rf /var/lib/apt/lists/*
COPY --from=drogon-builder /usr/local/lib/libdrogon* /usr/local/lib/
COPY --from=drogon-builder /usr/local/lib/libtrantor* /usr/local/lib/
RUN ldconfig

WORKDIR /app
COPY --from=app-builder /app/build/ghassanstore_backend ./ghassanstore_backend
COPY --from=app-builder /app/config.json ./config.json
COPY config.json.template ./config.json.template
COPY docker-entrypoint.sh ./docker-entrypoint.sh
COPY database ./database
RUN chmod +x ./ghassanstore_backend ./docker-entrypoint.sh

# Non-root with nologin — أخف وأأمن
# P0 FIX: /app/logs must exist or Drogon aborts with "Log path does not exist!" (crash seen in great_carson Exit 1)
RUN useradd -m -s /usr/sbin/nologin app && chown -R app:app /app && mkdir -p /app/uploads /app/logs && chown app:app /app/uploads /app/logs

USER app

EXPOSE 8080
HEALTHCHECK --interval=15s --timeout=5s --retries=3 CMD curl -f http://localhost:8080/api/v1/health/live || exit 1
# FFmpeg NOT in server — only Android (as requested)
# Server does only DB + Agora signaling + FCM/Gemini/Groq via libcurl (pointer-safe, خفيف)
ENTRYPOINT ["./docker-entrypoint.sh"]
