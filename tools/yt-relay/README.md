# Auvelis yt-relay

A tiny self-hosted relay that runs **YouTube search + stream extraction**
(`yt-dlp`) on your server instead of on the phone. The phone receives a
ready-to-play googlevideo URL and streams audio **directly from YouTube** —
the relay never proxies/relays the audio bytes, so there is no CDN hop,
no bandwidth cost, and no extra latency on playback.

Why: on-device extraction (embedded Chaquopy Python) is the slow part of
starting a YouTube track. A warm server-side `yt-dlp` answers in ~1–3 s,
and extraction results are cached server-side for 3 h.

## What it does / doesn't do

| | Relay | App default (no relay URL set) |
|---|---|---|
| YouTube search | server `yt-dlp` (flat) | embedded yt-dlp |
| Single-video extraction | server `yt-dlp -j` | embedded yt-dlp |
| Playlists / albums / pages | local | local |
| 403-recovery re-extraction | local (fresh path bypasses relay) | local |
| Audio bytes | **direct from YouTube** | direct / downloaded |

Any relay failure (offline, timeout, 401, 5xx) makes the app fall back to
on-device extraction automatically. Playlists, downloads and recovery
paths are untouched.

## Run it

### Docker (recommended)

```bash
cd tools/yt-relay
cp .env.example .env        # set RELAY_TOKEN to a long random string
docker compose up -d --build
curl http://127.0.0.1:8765/health
```

### Bare Python

```bash
pip install "yt-dlp==2026.12.6"
RELAY_TOKEN=your-secret python3 server.py
```

Requires only Python 3.10+ and a `yt-dlp` binary — no other dependencies.

## Reach it from the phone (pick one)

- **Tailscale Serve (recommended):** `tailscale serve --bg 8765` gives you
  an `https://…ts.net` URL with a valid cert — paste that in the app.
  Works from anywhere, no port forwarding, no cleartext config.
- **LAN:** bind `0.0.0.0` (`RELAY_BIND=0.0.0.0` in compose) and use
  `http://192.168.x.x:8765` on the same Wi-Fi.
- **Reverse proxy / VPS:** put Caddy/nginx in front for HTTPS.

> The app blocks cleartext HTTP to public hosts, so a public `http://`
> relay URL won't work — use HTTPS (Tailscale Serve, reverse proxy) or a
> private/LAN address.

## App setup

Settings → **Network & NAS Audio** → *YouTube Extraction Relay*:
enter the relay URL and token, tap **Save Relay**.

## Notes & caveats

- **IP-bound URLs:** googlevideo URLs are normally fetched from the IP
  that extracted them. Extraction-only relaying works best when phone
  and server share an egress (same home Wi-Fi / same VPN exit). If a
  relay URL 403s on playback, the app's existing geo-failure recovery
  re-extracts locally and plays — worst case you're back to today's
  behavior, never worse.
- **Token:** set `RELAY_TOKEN`. Without it the relay warns and serves
  anyone who can reach it (extraction only, no data exposure — but it
  burns your server's IP reputation/quota).
- **Cookies (optional):** uncomment the volume in `docker-compose.yml`
  and set `YT_COOKIES=/config/cookies.txt` to handle age-gated or
  bot-checked videos.
- **Keep yt-dlp fresh:** YouTube breaks extractors often. The image
  pins a version; rebuild after bumping `YTDLP_VERSION` in the
  Dockerfile. The app's own embedded yt-dlp updates independently.
- **Health:** `GET /health` returns yt-dlp version (cached 1 h).

## Smoke test

```bash
python3 test_server.py   # fake yt-dlp shim + real HTTP assertions
```

## API

```
GET /health
GET /search?q=<query>&limit=<1..30>          (Authorization: Bearer <token>)
GET /extract?url=<watch-url-or-id>&quality=<app-quality-id>
```

Responses use the exact JSON shape of the app's embedded bridge
(`ok`, `tracks[]` with `video_id`, `duration_seconds`, `formats[].url`,
`formats[].http_headers`, …), so the client reuses its existing parsers.
