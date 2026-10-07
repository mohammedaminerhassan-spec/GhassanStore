ARG DROGON_VERSION=v1.9.13
ARG USE_MIMALLOC=ON

FROM ubuntu:24.04 AS drogon-builder
ARG DROGON_VERSION
ARG USE_MIMALLOC
ENV DEBIAN_FRONTEND=noninteractive

RUN apt-get update -o Acquire::Retries=5 -o Acquire::http::Timeout=30 || apt-get update --fix-missing; \
    apt-get install -y --no-install-recommends -o Acquire::Retries=5 -o Acquire::http::Timeout=30 \
    git g++ cmake make pkg-config libjsoncpp-dev libcurl4-openssl-dev libssl-dev \
    libpq-dev uuid-dev libhiredis-dev zlib1g-dev ca-certificates \
    libmimalloc-dev libfmt-dev libxxhash-dev \
    || apt-get install -y --fix-missing -o Acquire::Retries=5 \
    git g++ cmake make pkg-config libjsoncpp-dev libcurl4-openssl-dev libssl-dev \
    libpq-dev uuid-dev libhiredis-dev zlib1g-dev ca-certificates; \
    rm -rf /var/lib/apt/lists/*
RUN git clone --depth 1 --branch ${DROGON_VERSION} https://github.com/drogonframework/drogon.git /tmp/drogon \
 && cd /tmp/drogon && git submodule update --init \
 && mkdir build && cd build && cmake .. -DCMAKE_BUILD_TYPE=Release \
 && make -j$(nproc) && make install && ldconfig

FROM drogon-builder AS app-builder
WORKDIR /app
COPY CMakeLists.txt config.json.template ./
RUN cp config.json.template config.json
ARG CACHEBUST=1
ARG USE_MIMALLOC=ON
COPY src ./src
RUN mkdir build && cd build && cmake .. -DCMAKE_BUILD_TYPE=Release -DUSE_MIMALLOC=${USE_MIMALLOC} && make -j$(nproc) && strip ghassanstore_backend

FROM ubuntu:24.04
ENV DEBIAN_FRONTEND=noninteractive
RUN apt-get update -o Acquire::Retries=5 -o Acquire::http::Timeout=30 || apt-get update --fix-missing; \
    (apt-get install -y --no-install-recommends -o Acquire::Retries=5 -o Acquire::http::Timeout=30 \
    libcurl4 libjsoncpp25 libpq5 libhiredis1.1.0 libssl3 libuuid1 libmimalloc2t64 libxxhash0 \
    python3 curl ca-certificates || apt-get install -y --no-install-recommends \
    libcurl4 libjsoncpp26 libpq5 libhiredis1.1.0 libssl3 libuuid1 libmimalloc2 libxxhash0 \
    python3 curl ca-certificates || apt-get install -y --no-install-recommends \
    libcurl4 libjsoncpp25 libpq5 libhiredis1.1.0 libssl3 libuuid1 \
    python3 curl ca-certificates) || apt-get install -y --fix-missing -o Acquire::Retries=5 \
    libcurl4 libjsoncpp25 libpq5 libhiredis1.1.0 libssl3 libuuid1 \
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

RUN useradd -m -s /usr/sbin/nologin app && chown -R app:app /app && mkdir -p /app/uploads /app/logs && chown app:app /app/uploads /app/logs

USER app

EXPOSE 8080
ENV MIMALLOC_LARGE_OS_PAGES=1
HEALTHCHECK --interval=15s --timeout=5s --retries=3 CMD curl -f http://localhost:8080/api/v1/health/live || exit 1

ENTRYPOINT ["./docker-entrypoint.sh"]
