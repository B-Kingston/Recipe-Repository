# Node is pinned to a patch release: 22.23.4 is the first 22.x with the
# bundled Brotli decoder fixed (CVE-2026-111497), and a floating tag could
# build from an older cached image. Raise it, never lower it.
FROM node:22.23.4-bookworm-slim AS pi-deps
WORKDIR /app
COPY package.json package-lock.json ./
RUN --mount=type=cache,id=kindle-recipes-npm,target=/root/.npm,sharing=locked \
    npm ci --prefer-offline --cache=/root/.npm
COPY pi ./pi
# Every build moves Pi to its newest release, so new models show up without a
# commit. BuildKit fetches this URL each time and reruns what follows only when
# it changes. A release that fails the worker's type check or tests is dropped
# for the versions in package-lock.json.
ADD https://registry.npmjs.org/@earendil-works/pi-coding-agent/latest /tmp/pi-latest.json
RUN --mount=type=cache,id=kindle-recipes-npm,target=/root/.npm,sharing=locked \
    version="$(node -p 'require("/tmp/pi-latest.json").version')" && \
    cp package.json package-lock.json /tmp/ && \
    if npm install --save-exact --cache=/root/.npm \
            "@earendil-works/pi-ai@$version" "@earendil-works/pi-coding-agent@$version" \
        && npx tsc -p pi && npm test; then \
        echo "Using Pi $version"; \
    else \
        echo "WARNING: Pi $version failed its checks; using the locked version." >&2; \
        cp /tmp/package.json /tmp/package-lock.json . && \
        npm ci --prefer-offline --cache=/root/.npm; \
    fi && \
    npm prune --omit=dev --cache=/root/.npm && \
    rm pi/*.test.ts

# The browser scripts: web/*.ts compiled to one ES5 static/app.js, and htmx
# lowered to ES5 as static/htmx.js (older Kindle browsers parse nothing newer).
FROM node:22.23.4-bookworm-slim AS web
WORKDIR /app
COPY package.json package-lock.json ./
RUN --mount=type=cache,id=kindle-recipes-npm,target=/root/.npm,sharing=locked \
    npm ci --prefer-offline --cache=/root/.npm
COPY web ./web
RUN npm run build:web

FROM rust:1.88-slim AS builder
WORKDIR /app
RUN --mount=type=cache,id=kindle-recipes-builder-apt-archives,target=/var/cache/apt,sharing=locked \
    --mount=type=cache,id=kindle-recipes-builder-apt-lists,target=/var/lib/apt/lists,sharing=locked \
    apt-get update && apt-get install -y --no-install-recommends ffmpeg
COPY Cargo.toml Cargo.lock ./
RUN --mount=type=cache,id=kindle-recipes-cargo-registry,target=/usr/local/cargo/registry,sharing=locked \
    --mount=type=cache,id=kindle-recipes-cargo-git,target=/usr/local/cargo/git,sharing=locked \
    --mount=type=cache,id=kindle-recipes-cargo-target,target=/app/target,sharing=locked \
    mkdir src && printf 'fn main() {}' > src/main.rs && \
    cargo build --release --locked && rm -rf src
COPY src ./src
COPY templates ./templates
COPY migrations ./migrations
RUN --mount=type=cache,id=kindle-recipes-cargo-registry,target=/usr/local/cargo/registry,sharing=locked \
    --mount=type=cache,id=kindle-recipes-cargo-git,target=/usr/local/cargo/git,sharing=locked \
    --mount=type=cache,id=kindle-recipes-cargo-target,target=/app/target,sharing=locked \
    touch src/main.rs && cargo build --release --locked && \
    cp target/release/kindle-recipes /app/kindle-recipes

FROM node:22.23.4-bookworm-slim
# The bundled small/cls OCR models (31 MB) are unused by the tiny pair, and
# pip/setuptools are build-only; remove them in the install layer so the image
# does not carry them. The warmup step below bakes only the tiny ONNX pair.
RUN --mount=type=cache,id=kindle-recipes-apt-archives,target=/var/cache/apt,sharing=locked \
    --mount=type=cache,id=kindle-recipes-apt-lists,target=/var/lib/apt/lists,sharing=locked \
    --mount=type=cache,id=kindle-recipes-pip,target=/root/.cache/pip,sharing=locked \
    apt-get update && apt-get install -y --no-install-recommends \
    ca-certificates \
    ffmpeg \
    python3 \
    python3-venv \
    && python3 -m venv /opt/media-venv \
    && /opt/media-venv/bin/pip install --disable-pip-version-check \
        --cache-dir=/root/.cache/pip \
        rapidocr==3.10.1 onnxruntime==1.32.0 faster-whisper==1.2.1 yt-dlp==2026.8.19 \
    && rm -rf /opt/media-venv/lib/python3*/site-packages/pip \
        /opt/media-venv/lib/python3*/site-packages/pip-*.dist-info \
        /opt/media-venv/lib/python3*/site-packages/setuptools \
        /opt/media-venv/lib/python3*/site-packages/setuptools-*.dist-info \
        /opt/media-venv/lib/python3*/site-packages/pkg_resources \
        /opt/media-venv/lib/python3*/site-packages/_distutils_hack \
        /opt/media-venv/lib/python3*/site-packages/distutils-precedence.pth \
        /opt/media-venv/lib/python3*/site-packages/rapidocr/models/PP-OCRv6_det_small.onnx \
        /opt/media-venv/lib/python3*/site-packages/rapidocr/models/PP-OCRv6_rec_small.onnx \
        /opt/media-venv/lib/python3*/site-packages/rapidocr/models/ch_ppocr_mobile_v2.0_cls_mobile.onnx \
        /opt/media-venv/lib/python3*/site-packages/onnxruntime/datasets \
    && useradd --system --uid 10001 app \
    && mkdir -p /data/media-models \
    && chown -R app:app /data /opt/media-venv
WORKDIR /app
COPY --from=builder /app/kindle-recipes /usr/local/bin/kindle-recipes
COPY static /app/static
COPY --from=web /app/static/app.js /app/static/htmx.js /app/static/
COPY --from=pi-deps /app/pi /app/pi
# Bake RapidOCR's tiny ONNX detector and recognizer into the image by running
# the exact production OCR entrypoint on a text frame during the build; the
# recognizer is loaded lazily, so the frame must contain readable text.
# Runtime then needs no model download and pays only model loading on a cold
# worker.
RUN /opt/media-venv/bin/python -c 'from PIL import Image, ImageDraw; img = Image.new("RGB", (360, 120), "white"); ImageDraw.Draw(img).text((12, 24), "RECIPE 123", fill="black", font_size=48); img.save("/tmp/ocr-warmup.jpg", quality=95)' \
    && /opt/media-venv/bin/python /app/pi/local-media.py ocr --lang en /tmp/ocr-warmup.jpg > /dev/null \
    && rm /tmp/ocr-warmup.jpg
COPY --from=pi-deps /app/package.json /app/package.json
COPY --from=pi-deps /app/node_modules /app/node_modules
USER app
ENV PATH=/opt/media-venv/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin \
    DATABASE_URL=sqlite:/data/recipes.sqlite3 \
    APP_BIND=0.0.0.0:3000 \
    PI_CODING_AGENT_DIR=/data/pi-agent \
    MEDIA_MODEL_CACHE=/data/media-models \
    HF_HOME=/data/media-models \
    XDG_CACHE_HOME=/data/media-models
EXPOSE 3000
VOLUME ["/data"]
CMD ["kindle-recipes"]
