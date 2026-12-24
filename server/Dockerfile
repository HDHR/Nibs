ARG RUST_IMAGE=rust:1-bookworm
ARG RUNTIME_IMAGE=debian:bookworm-slim

FROM ${RUST_IMAGE} AS builder
WORKDIR /app

COPY Cargo.toml Cargo.lock ./
RUN mkdir src \
    && echo "pub fn _dummy() {}" > src/lib.rs \
    && echo "fn main() {}" > src/main.rs \
    && cargo build --release --locked \
    && rm -rf src target/release/deps/nibs_server* target/release/deps/libnibs_server* target/release/.fingerprint/nibs-server* target/release/nibs-server

COPY src ./src
RUN touch src/lib.rs src/main.rs && cargo build --release --locked && strip target/release/nibs-server

FROM ${RUNTIME_IMAGE} AS runtime
RUN apt-get update \
    && apt-get install -y --no-install-recommends ca-certificates \
    && rm -rf /var/lib/apt/lists/* \
    && groupadd --system --gid 10001 nibs \
    && useradd --system --uid 10001 --gid nibs --no-create-home nibs \
    && mkdir -p /data \
    && chown nibs:nibs /data

COPY --from=builder /app/target/release/nibs-server /usr/local/bin/nibs-server

USER nibs
WORKDIR /data
VOLUME ["/data"]
EXPOSE 8080

ENV BIND_ADDR=0.0.0.0:8080 \
    DATABASE_PATH=/data/nibs.db \
    DISPLAY_TIMEZONE=Asia/Jakarta

HEALTHCHECK --interval=30s --timeout=5s --start-period=10s --retries=3 \
    CMD ["/usr/local/bin/nibs-server", "--healthcheck"]

ENTRYPOINT ["/usr/local/bin/nibs-server"]
