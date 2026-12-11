# syntax=docker/dockerfile:1
# The placeholder detector service (src/bin/detector_service.rs) with its detector inside the image: the trimmed
# nl/fr/de/en static model (detector/trim_vocab.py) and its detector.json, loaded as int8 (about 250 MB in memory).
#
# The build context is detector/ (its .dockerignore lets in only the Rust sources and those detector files, which are
# gitignored training output: make them first with the scripts in detector/, see detector/README.md).
#   docker build -f detector/rust-detector/Dockerfile -t cleanroom-detector detector
#   docker run --rm -p 8095:8095 cleanroom-detector
# or: docker compose -f infra/compose.yaml --profile detector up -d detector   (the app's bootRun starts it when the
#     image or the model files exist)

FROM rust:1.100-slim-trixie AS build
# the tokenizers crate (through model2vec-rs) compiles some C++ (esaxx-rs, onig_sys)
RUN apt-get update && apt-get install -y --no-install-recommends g++ && rm -rf /var/lib/apt/lists/*
WORKDIR /src
COPY rust-detector/Cargo.toml rust-detector/Cargo.lock ./
COPY rust-detector/src ./src
RUN --mount=type=cache,target=/usr/local/cargo/registry \
    --mount=type=cache,target=/src/target \
    cargo build --release --locked --bin detector_service \
    && cp target/release/detector_service /usr/local/bin/

# the detector files, readable for the service's user (set here, so the final image holds them in one layer)
FROM debian:trixie-slim AS detector
# detector.json refers to its model as ../potion-qwen4b-tables-nlfrdeen, so both keep that layout
COPY models/detector-qwen4b-final-nlfrdeen/detector.json /detector/detector-qwen4b-final-nlfrdeen/
COPY models/potion-qwen4b-tables-nlfrdeen/config.json \
    models/potion-qwen4b-tables-nlfrdeen/tokenizer.json \
    models/potion-qwen4b-tables-nlfrdeen/model.safetensors \
    /detector/potion-qwen4b-tables-nlfrdeen/
RUN chmod -R a+rX /detector

FROM debian:trixie-slim
# curl only for the health check
RUN apt-get update && apt-get install -y --no-install-recommends curl && rm -rf /var/lib/apt/lists/*
COPY --from=detector /detector /detector
COPY --from=build /usr/local/bin/detector_service /usr/local/bin/
ENV DETECTOR_JSON=/detector/detector-qwen4b-final-nlfrdeen/detector.json \
    DETECTOR_INT8=1 \
    DETECTOR_ADDR=0.0.0.0:8095
USER nobody
EXPOSE 8095
HEALTHCHECK --interval=5s --timeout=3s --start-period=10s --retries=10 \
    CMD curl -fs http://localhost:8095/health || exit 1
ENTRYPOINT ["detector_service"]
