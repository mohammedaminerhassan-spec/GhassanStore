ARG DROGON_VERSION=v1.9.13
ARG USE_MIMALLOC=ON
ARG REDIS_PLUS_PLUS_VERSION=1.3.15

FROM ubuntu:24.04 AS drogon-builder
ARG DROGON_VERSION
ARG USE_MIMALLOC
ENV DEBIAN_FRONTEND=noninteractive

RUN apt-get update -o Acquire::Retries=5 -o Acquire::http::Timeout=30 || apt-get update --fix-missing; \
    for i in 1 2 3; do \
      apt-get install -y --no-install-recommends -o Acquire::Retries=5 -o Acquire::http::Timeout=30 \
      git g++ cmake make pkg-config libjsoncpp-dev libcurl4-openssl-dev libssl-dev \
      libpq-dev uuid-dev libhiredis-dev zlib1g-dev ca-certificates \
      libmimalloc-dev libfmt-dev libxxhash-dev libsimdjson-dev && break; \
      apt-get update -o Acquire::Retries=5 -o Acquire::http::Timeout=30 || true; \
    done; \
    command -v git; \
    command -v cmake; \
    rm -rf /var/lib/apt/lists/*
RUN git clone --depth 1 --branch ${DROGON_VERSION} https://github.com/drogonframework/drogon.git /tmp/drogon \
 && cd /tmp/drogon && git submodule update --init \
 && mkdir build && cd build && cmake .. -DCMAKE_BUILD_TYPE=Release \
 && make -j$(nproc) && make install && ldconfig

FROM drogon-builder AS app-builder
WORKDIR /app
ARG REDIS_PLUS_PLUS_VERSION
RUN git clone --depth 1 --branch ${REDIS_PLUS_PLUS_VERSION} https://github.com/sewenew/redis-plus-plus.git /tmp/redis-plus-plus \
 || git clone --depth 1 https://github.com/sewenew/redis-plus-plus.git /tmp/redis-plus-plus \
 && cd /tmp/redis-plus-plus \
 && mkdir build && cd build && cmake -DCMAKE_BUILD_TYPE=Release -DREDIS_PLUS_PLUS_CXX_STANDARD=20 -DREDIS_PLUS_PLUS_BUILD_TEST=OFF -DREDIS_PLUS_PLUS_BUILD_SHARED=ON .. \
 && make -j$(nproc) && make install && ldconfig \
 && rm -rf /tmp/redis-plus-plus \
 && echo "redis-plus-plus installed"
COPY CMakeLists.txt config.json.template ./
RUN cp config.json.template config.json
ARG CACHEBUST=1
ARG USE_MIMALLOC=ON
COPY src ./src
RUN mkdir build && cd build && cmake .. -DCMAKE_BUILD_TYPE=Release -DUSE_MIMALLOC=${USE_MIMALLOC} && make -j$(nproc) && strip ghassanstore_backend

FROM ubuntu:24.04
ENV DEBIAN_FRONTEND=noninteractive
RUN apt-get update -o Acquire::Retries=5 -o Acquire::http::Timeout=30 || apt-get update --fix-missing; \
    for i in 1 2 3; do \
      apt-get install -y --no-install-recommends -o Acquire::Retries=5 -o Acquire::http::Timeout=30 \
      libcurl4 libjsoncpp25 libfmt9 libpq5 libhiredis1.1.0 libssl3 libuuid1 \
      libmimalloc-dev libxxhash0 libsimdjson19 python3 curl ca-certificates && break; \
      apt-get update -o Acquire::Retries=5 -o Acquire::http::Timeout=30 || true; \
    done; \
    ldconfig; \
    for so in libcurl.so.4 libjsoncpp.so.25 libfmt.so.9 libpq.so.5 libhiredis.so.1.1.0 \
              libssl.so.3 libuuid.so.1 libxxhash.so.0 libmimalloc.so.2; do \
      ldconfig -p | grep -q "$so" || { echo "MISSING RUNTIME LIB: $so"; exit 1; }; \
    done; \
    rm -rf /var/lib/apt/lists/*
# Ubuntu 24.04 ships libmimalloc as libmimalloc.so.2.0 while the binary links
# the stable soname libmimalloc.so.2. Create the alias if it is missing so the
# runtime does not depend on which -dev variant got installed.
RUN cand="$(find /usr/lib /lib -name 'libmimalloc.so.2.*' 2>/dev/null | head -1)"; \
    if [ -n "$cand" ]; then ln -sf "$cand" /usr/lib/libmimalloc.so.2; else echo "libmimalloc.so.2.* not found - relying on the packaged soname"; fi; \
    ldconfig
COPY --from=drogon-builder /usr/local/lib/libdrogon* /usr/local/lib/
COPY --from=drogon-builder /usr/local/lib/libtrantor* /usr/local/lib/
COPY --from=app-builder /usr/local/lib/libredis++* /usr/local/lib/
RUN ldconfig

WORKDIR /app
COPY --from=app-builder /app/build/ghassanstore_backend ./ghassanstore_backend
COPY --from=app-builder /app/config.json ./config.json
COPY config.json.template ./config.json.template
COPY docker-entrypoint.sh ./docker-entrypoint.sh
RUN chmod +x ./ghassanstore_backend ./docker-entrypoint.sh

RUN useradd -m -s /bin/bash app 2>/dev/null || useradd -m -s /usr/sbin/nologin app; chown -R app:app /app && mkdir -p /app/uploads /app/logs /app/static && chown app:app /app/uploads /app/logs /app/static

USER app

# Fail the build, not production, if any shared library is unresolved. A
# missing runtime .so only shows up as `error while loading shared libraries`
# and an exit-127 crash loop after the image is already deployed, which is
# exactly what happened when libfmt was absent from the runtime stage.
RUN if ldd ./ghassanstore_backend | grep -qi "not found"; then \
        echo "UNRESOLVED SHARED LIBRARIES:"; \
        ldd ./ghassanstore_backend | grep -i "not found"; \
        exit 1; \
    fi; \
    echo "all shared libraries resolve"

EXPOSE 8080
ENV MIMALLOC_LARGE_OS_PAGES=1
HEALTHCHECK --interval=15s --timeout=5s --retries=3 CMD curl -f http://localhost:8080/api/v1/health/live || exit 1

ENTRYPOINT ["./docker-entrypoint.sh"]
