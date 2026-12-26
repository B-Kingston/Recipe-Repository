# syntax=docker/dockerfile:1
# Final production image for the Blood Recipe Repository server.
# The browser assets are still built in a Node stage; the runtime has no Node,
# npm packages or pi/*.ts. Python stays for local media, check-db and backups.

FROM node:22.23.4-bookworm-slim@sha256:5ec23b7c622b00547753bc6ffd78085dd868a68aeb41c8e0a1418f033e13d96d AS web
WORKDIR /app
COPY package.json package-lock.json ./
RUN --mount=type=cache,id=kindle-recipes-npm,target=/root/.npm,sharing=locked \
    npm ci --prefer-offline --cache=/root/.npm
COPY web ./web
RUN npm run build:web

FROM debian:bookworm-slim@sha256:8fc23199a66929a35c183c2592c022cd5a99f07fd512fc0e1b9cee4b7329fe2c AS blood-builder
ARG TARGETARCH
RUN --mount=type=cache,id=kindle-recipes-builder-apt-archives,target=/var/cache/apt,sharing=locked \
    --mount=type=cache,id=kindle-recipes-builder-apt-lists,target=/var/lib/apt/lists,sharing=locked \
    apt-get update && apt-get install -y --no-install-recommends \
    ca-certificates curl git clang-16 lld-16 make binutils \
    sqlite3 libsqlite3-dev libcurl4-openssl-dev
RUN set -eu; case "${TARGETARCH:-amd64}" in \
      amd64) name=blood-0.0.22-linux-x86_64.tar.gz; sha=f2189452575967f00d754e8a9c67dc6a915f9d8e8110b65514dcf52547e20b7b ;; \
      arm64) name=blood-0.0.22-linux-arm64.tar.gz; sha=2a40114ff137097ea3910351f8859762712af567d5d4387ccf92ed15071da468 ;; \
      *) echo "unsupported architecture: ${TARGETARCH}" >&2; exit 1 ;; \
    esac; \
    mkdir -p /opt/blood; \
    curl -fsSL -o "/tmp/$name" "https://github.com/anomalyco/blood/releases/download/v0.0.22/$name"; \
    echo "$sha  /tmp/$name" | sha256sum -c -; \
    tar -xzf "/tmp/$name" -C /opt/blood; \
    rm -f "/tmp/$name"
ENV PATH=/opt/blood:$PATH \
    BLOOD_CC=clang-16
WORKDIR /src
COPY workspace.blood package.lock blood-lint.json ./
COPY pkg ./pkg
RUN blood pkg fetch && blood build app.main -o /src/kindle-recipes

FROM debian:bookworm-slim@sha256:8fc23199a66929a35c183c2592c022cd5a99f07fd512fc0e1b9cee4b7329fe2c
# The bundled small/cls OCR models are unused by the tiny pair, and pip/setuptools
# are build-only; remove them in the install layer so the image does not carry them.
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
COPY --from=blood-builder /src/kindle-recipes /usr/local/bin/kindle-recipes
COPY static /app/static
COPY --from=web /app/static/app.js /app/static/htmx.js /app/static/
COPY pi/local-media.py pi/check-db.py pi/backup-db.py /app/pi/
COPY THIRD_PARTY_NOTICES /app/THIRD_PARTY_NOTICES
# Bake RapidOCR's tiny ONNX detector and recognizer into the image by running
# the exact production OCR entrypoint on a text frame during the build.
RUN /opt/media-venv/bin/python -c 'from PIL import Image, ImageDraw; img = Image.new("RGB", (360, 120), "white"); ImageDraw.Draw(img).text((12, 24), "RECIPE 123", fill="black", font_size=48); img.save("/tmp/ocr-warmup.jpg", quality=95)' \
    && /opt/media-venv/bin/python /app/pi/local-media.py ocr --lang en /tmp/ocr-warmup.jpg > /dev/null \
    && rm /tmp/ocr-warmup.jpg
USER app
ENV PATH=/opt/media-venv/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin \
    DATABASE_URL=sqlite:/data/recipes.sqlite3 \
    APP_BIND=0.0.0.0:3000 \
    MEDIA_MODEL_CACHE=/data/media-models \
    HF_HOME=/data/media-models \
    XDG_CACHE_HOME=/data/media-models
EXPOSE 3000
VOLUME ["/data"]
CMD ["kindle-recipes"]
