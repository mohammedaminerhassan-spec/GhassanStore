# ── Stage 1: Builder ──
FROM drogonframework/drogon:latest AS builder

# NOTE: keep default HTTP sources — fresh images lack ca-certificates,
# so HTTPS mirrors break apt. archive.ubuntu.com works over HTTP.
RUN apt-get update && apt-get install -y --no-install-recommends \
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

# NOTE: default HTTP sources — ca-certificates not yet installed at this point
# Drogon links all ORM clients → mariadb/sqlite/hiredis .so needed at runtime
RUN apt-get update && apt-get install -y --no-install-recommends \
    ca-certificates curl libcurl4 libjsoncpp25 libpq5 libssl3 uuid-runtime \
    libc-ares2 libmariadb3 libsqlite3-0 libhiredis0.14 \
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
