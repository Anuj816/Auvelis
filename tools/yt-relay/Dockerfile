FROM python:3.12-slim

# Pinned for reproducibility; bump deliberately (YouTube breaks old extractors often).
ARG YTDLP_VERSION=2026.12.6
RUN pip install --no-cache-dir "yt-dlp==${YTDLP_VERSION}" \
    && yt-dlp --version

WORKDIR /app
COPY server.py .

ENV RELAY_PORT=8765 \
    RELAY_HOST=0.0.0.0

EXPOSE 8765
HEALTHCHECK --interval=30s --timeout=5s --retries=3 \
    CMD python3 -c "import urllib.request; urllib.request.urlopen('http://127.0.0.1:8765/health', timeout=3)"

CMD ["python3", "server.py"]
