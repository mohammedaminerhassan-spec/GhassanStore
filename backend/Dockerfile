# ── Stage 1: Builder ──
FROM drogonframework/drogon:latest AS builder

# Fast HTTPS mirror — archive.ubuntu.com times out on some networks
RUN set -eux; \
    for f in /etc/apt/sources.list /etc/apt/sources.list.d/*.sources /etc/apt/sources.list.d/*.list; do \
      [ -f "$f" ] && sed -i 's|http://archive.ubuntu.com/ubuntu|https://mirrors.edge.kernel.org/ubuntu|g; s|http://security.ubuntu.com/ubuntu|https://mirrors.edge.kernel.org/ubuntu|g; s|http://[a-z]*.archive.ubuntu.com/ubuntu|https://mirrors.edge.kernel.org/ubuntu|g' "$f" || true; \
    done

RUN apt-get update -qq && apt-get install -y --no-install-recommends \
    libcurl4-openssl-dev libjsoncpp-dev libpq-dev uuid-dev libssl-dev \
    && rm -rf /var/lib/apt/lists/*

WORKDIR /app
COPY CMakeLists.txt config.json ./
COPY src ./src

RUN mkdir -p build && cd build \
    && cmake .. -DCMAKE_BUILD_TYPE=Release \
    && make -j$(nproc) --quiet

# ── Stage 2: Runtime ──
FROM ubuntu:22.04

# Fast HTTPS mirror — same network fix as builder stage
RUN set -eux; \
    for f in /etc/apt/sources.list /etc/apt/sources.list.d/*.sources /etc/apt/sources.list.d/*.list; do \
      [ -f "$f" ] && sed -i 's|http://archive.ubuntu.com/ubuntu|https://mirrors.edge.kernel.org/ubuntu|g; s|http://security.ubuntu.com/ubuntu|https://mirrors.edge.kernel.org/ubuntu|g; s|http://[a-z]*.archive.ubuntu.com/ubuntu|https://mirrors.edge.kernel.org/ubuntu|g' "$f" || true; \
    done

RUN apt-get update -qq && apt-get install -y --no-install-recommends \
    libcurl4 libjsoncpp25 libpq5 libssl3 uuid-runtime ca-certificates curl libc-ares2 libmariadb3 libsqlite3-0 libhiredis0.14 \
    && rm -rf /var/lib/apt/lists/* && ldconfig

WORKDIR /app

COPY --from=builder /app/build/ghassanstore_backend ./
COPY --from=builder /app/config.json ./

RUN chmod +x ./ghassanstore_backend

# Non-root user — security
RUN useradd -m -s /sbin/nologin app && chown -R app:app /app
USER app

EXPOSE 8080

# Set working directory explicitly
WORKDIR /app

CMD ["./ghassanstore_backend"]
