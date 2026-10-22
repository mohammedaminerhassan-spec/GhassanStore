ARG DROGON_VERSION=v1.9.13
ARG USE_MIMALLOC=ON
ARG BUILD_JOBS=2
ARG REDIS_PLUS_PLUS_VERSION=1.3.15
FROM ubuntu:24.04 AS drogon-builder
ARG DROGON_VERSION
ARG USE_MIMALLOC
ARG BUILD_JOBS
ENV DEBIAN_FRONTEND=noninteractive
# Ubuntu's g++ package ships a broken man-page alternative, so dpkg prints
# "update-alternatives: warning: skip creation of .../c++.1.gz" on every
# install. It is an Ubuntu packaging defect, not a problem with this image, but
# it pollutes the build log. Filter exactly that one line and nothing else:
# apt's own exit code still decides success, and the unfiltered log is printed
# if it fails.
RUN set -eu; \
    apt-get update -o Acquire::Retries=5 -o Acquire::http::Timeout=30 -o Acquire::Queue-Mode=host || apt-get update --fix-missing; \
    for i in 1 2 3; do \
      if apt-get install -y --no-install-recommends -o Acquire::Retries=5 -o Acquire::http::Timeout=30 -o Acquire::Queue-Mode=host \
         git g++ cmake make pkg-config libjsoncpp-dev libcurl4-openssl-dev libssl-dev \
         libpq-dev uuid-dev libhiredis-dev zlib1g-dev ca-certificates \
         libmimalloc-dev libfmt-dev libxxhash-dev libsimdjson-dev > /tmp/apt.log 2>&1; then \
        grep -v -F 'update-alternatives: warning: skip creation of' /tmp/apt.log || true; \
        rm -f /tmp/apt.log; \
        break; \
      else \
        cat /tmp/apt.log; \
        rm -f /tmp/apt.log; \
        apt-get update -o Acquire::Retries=5 -o Acquire::http::Timeout=30 -o Acquire::Queue-Mode=host || true; \
      fi; \
    done; \
    command -v git; \
    command -v cmake; \
    rm -rf /var/lib/apt/lists/*
# Drogon v1.9.13 still uses the deprecated CT_APPLICATION_X_JAVASCRIPT constant
# in its own sources. Silence the deprecation for the upstream build only -
# this project code is still compiled with -Wall -Wextra and every warning it
# produces stays visible.
RUN git clone --depth 1 --branch ${DROGON_VERSION} https://github.com/drogonframework/drogon.git /tmp/drogon \
 && cd /tmp/drogon && git submodule update --init \
 && mkdir build && cd build && cmake .. -DCMAKE_BUILD_TYPE=Release -DCMAKE_CXX_FLAGS="-Wno-deprecated-declarations" \
 && make -j"$(printf '%s' "${BUILD_JOBS:-2}" | tr -dc '0-9')" && make install && ldconfig
FROM drogon-builder AS app-builder
WORKDIR /app
ARG REDIS_PLUS_PLUS_VERSION
ARG BUILD_JOBS
RUN git clone --depth 1 --branch ${REDIS_PLUS_PLUS_VERSION} https://github.com/sewenew/redis-plus-plus.git /tmp/redis-plus-plus \
 || git clone --depth 1 https://github.com/sewenew/redis-plus-plus.git /tmp/redis-plus-plus \
 && cd /tmp/redis-plus-plus \
 && mkdir build && cd build && cmake -DCMAKE_BUILD_TYPE=Release -DREDIS_PLUS_PLUS_CXX_STANDARD=20 -DREDIS_PLUS_PLUS_BUILD_TEST=OFF -DREDIS_PLUS_PLUS_BUILD_SHARED=ON .. \
  && make -j"$(printf '%s' "${BUILD_JOBS:-2}" | tr -dc '0-9')" && make install && ldconfig \
  && rm -rf /tmp/redis-plus-plus \
  && echo "redis-plus-plus installed"
COPY CMakeLists.txt config.json.template ./
RUN cp config.json.template config.json
ARG CACHEBUST=1
ARG USE_MIMALLOC=ON
COPY src ./src
RUN mkdir build && cd build && cmake .. -DCMAKE_BUILD_TYPE=Release -DUSE_MIMALLOC=${USE_MIMALLOC} && make -j"$(printf '%s' "${BUILD_JOBS:-2}" | tr -dc '0-9')" && strip ghassanstore_backend
FROM ubuntu:24.04
# Carry the build-time allocator choice into the runtime entrypoint. Linking
# mimalloc alone does not interpose malloc/free when --as-needed drops the
# unused library; the entrypoint activates it with LD_PRELOAD when enabled.
ARG USE_MIMALLOC
ENV USE_MIMALLOC=${USE_MIMALLOC}
ENV DEBIAN_FRONTEND=noninteractive
RUN apt-get update -o Acquire::Retries=5 -o Acquire::http::Timeout=30 -o Acquire::Queue-Mode=host || apt-get update --fix-missing; \
    for i in 1 2 3; do \
      apt-get install -y --no-install-recommends -o Acquire::Retries=5 -o Acquire::http::Timeout=30 -o Acquire::Queue-Mode=host \
      libcurl4 libjsoncpp25 libfmt9 libpq5 libhiredis1.1.0 libssl3 libuuid1 \
      libxxhash0 libsimdjson19 curl ca-certificates \
      && { apt-get install -y --no-install-recommends libmimalloc2.0 || apt-get install -y --no-install-recommends libmimalloc-dev; } \
      && break; \
      apt-get update -o Acquire::Retries=5 -o Acquire::http::Timeout=30 || true; \
    done; \
    ldconfig; \
    for so in libcurl.so.4 libjsoncpp.so.25 libfmt.so.9 libpq.so.5 libhiredis.so.1.1.0 \
              libssl.so.3 libuuid.so.1 libxxhash.so.0 libmimalloc.so.2; do \
      ldconfig -p | grep -q "$so" || { echo "MISSING RUNTIME LIB: $so"; exit 1; }; \
    done; \
    rm -rf /var/lib/apt/lists/*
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
RUN useradd -m -s /bin/bash app 2>/dev/null || useradd -m -s /usr/sbin/nologin app; chown -R app:app /app && mkdir -p /app/uploads/products /app/uploads/private /app/uploads/tmp /app/logs /app/static && chown -R app:app /app/uploads /app/logs /app/static
# The container starts as root on purpose: /app/uploads and /app/logs are
# bind mounts from the host, so Docker creates them as root and the
# unprivileged "app" user cannot create the sub directories inside them.
# docker-entrypoint.sh creates them, fixes the ownership and then drops to
# "app" before the server starts. Starting as "app" made the directory
# creation fail silently and every media upload answered
# "storage_unavailable" because /app/uploads/products did not exist.
RUN if ldd ./ghassanstore_backend | grep -qi "not found"; then \
        echo "UNRESOLVED SHARED LIBRARIES:"; \
        ldd ./ghassanstore_backend | grep -i "not found"; \
        exit 1; \
    fi; \
    echo "all shared libraries resolve"
EXPOSE 8080
HEALTHCHECK --interval=15s --timeout=5s --retries=3 CMD curl -f http://localhost:8080/api/v1/health/live || exit 1
ENTRYPOINT ["./docker-entrypoint.sh"]
