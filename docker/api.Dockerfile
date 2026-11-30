# Build context: shiru_api/ (set in compose.yaml)

# ---- build ----
FROM rust:1-slim-trixie AS build
WORKDIR /src
COPY . .
# Cache mounts keep downloaded crates and compiled dependencies between builds,
# so a code change only recompiles shiru_api itself.
RUN --mount=type=cache,target=/usr/local/cargo/registry \
    --mount=type=cache,target=/src/target \
    cargo build --release --locked \
    && cp target/release/shiru_api /usr/local/bin/shiru_api

# ---- run ----
FROM debian:trixie-slim
# CA certificates so HTTPS requests to the feeds can be verified
RUN apt-get update \
    && apt-get install -y --no-install-recommends ca-certificates \
    && rm -rf /var/lib/apt/lists/*
RUN useradd --system --no-create-home shiru \
    && mkdir /data && chown shiru /data
WORKDIR /app
COPY --from=build /usr/local/bin/shiru_api /usr/local/bin/shiru_api
# Default feed list; compose.yaml mounts the real feeds.toml over it
COPY feeds.toml ./feeds.toml
USER shiru
ENV BIND_ADDR=0.0.0.0:3000
# The database; /data is a volume (compose.yaml)
ENV DB_PATH=/data/shiru.db
EXPOSE 3000
CMD ["shiru_api"]
