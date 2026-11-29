# QuasselPage as a home-server container (linux/amd64 and linux/arm64).
# Server mode: set QUASSELPAGE_PASSWORD, the app then listens on QUASSELPAGE_HOST (default here 0.0.0.0)
# and every request needs the login cookie.
FROM python:3.12-slim-bookworm

RUN apt-get update && apt-get install -y --no-install-recommends ffmpeg \
    && rm -rf /var/lib/apt/lists/*
ENV PIP_NO_CACHE_DIR=1 PIP_DISABLE_PIP_VERSION_CHECK=1 PYTHONUNBUFFERED=1
RUN pip install torch --index-url https://download.pytorch.org/whl/cpu

WORKDIR /app
# dependencies first (cached layer): install with a stub package, then remove the stub
COPY pyproject.toml ./
RUN mkdir quasselpage && touch quasselpage/__init__.py \
    && pip install . && pip uninstall -y quasselpage && (pip uninstall -y torchaudio || true) \
    && python -m spacy download en_core_web_sm \
    && rm -rf quasselpage build *.egg-info

COPY quasselpage quasselpage
COPY web web

ENV QUASSELPAGE_HOST=0.0.0.0 \
    QUASSELPAGE_PORT=8743 \
    QUASSELPAGE_DATA=/data/app \
    HF_HOME=/data/hf \
    HF_HUB_DISABLE_XET=1 \
    HOME=/tmp
EXPOSE 8743
CMD ["python", "-m", "quasselpage", "--no-browser"]
