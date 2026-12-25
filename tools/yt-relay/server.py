#!/usr/bin/env python3
"""Auvelis yt-relay — extraction + search only. Never proxies audio bytes.

Runs yt-dlp on this machine and returns the same JSON shape the app's
embedded Python bridge produces, so the Android client parses relay
responses with its existing parsers and falls back to on-device yt-dlp
on any relay failure.

Endpoints (all GET, optional `Authorization: Bearer <RELAY_TOKEN>`):
  /health                     -> {"ok": true, "service": ..., "yt_dlp": ...}
  /search?q=<query>&limit=N   -> {"ok": true, "tracks": [...]}   (flat, no formats)
  /extract?url=<watch-url>    -> {"ok": true, "tracks": [{..., "formats": [...]}]}

Env: RELAY_TOKEN, RELAY_PORT (8765), RELAY_HOST (0.0.0.0), YTDLP_BIN (yt-dlp),
     YT_COOKIES (optional path to a cookies.txt for age-gated/bot checks).
"""

import json
import os
import re
import subprocess
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlparse

HOST = os.environ.get("RELAY_HOST", "0.0.0.0")
PORT = int(os.environ.get("RELAY_PORT", "8765"))
TOKEN = os.environ.get("RELAY_TOKEN", "")
YTDLP = os.environ.get("YTDLP_BIN", "yt-dlp")
COOKIES = os.environ.get("YT_COOKIES", "")
EXTRACT_TTL_S = 3 * 3600  # googlevideo URLs carry their own expiry; client re-validates
SEARCH_TTL_S = 600

_cache = {}
_cache_lock = threading.Lock()
_CACHE_MAX = 512
_ytdlp_semaphore = threading.Semaphore(4)
_version_cache = {"value": "", "at": 0.0}


def _cached(key, ttl_s):
    now = time.time()
    with _cache_lock:
        hit = _cache.get(key)
        if hit and now - hit[0] < ttl_s:
            return hit[1]
    return None


def _store(key, value):
    with _cache_lock:
        _cache[key] = (time.time(), value)
        while len(_cache) > _CACHE_MAX:  # evict oldest (insertion order)
            _cache.pop(next(iter(_cache)))
    return value


def _run_ytdlp(args, timeout=90):
    """Run yt-dlp, return list of parsed JSON objects (one per -j line) or []."""
    cmd = [YTDLP, "--no-warnings"]
    if COOKIES and os.path.exists(COOKIES):
        cmd += ["--cookies", COOKIES]
    cmd += args
    with _ytdlp_semaphore:  # bound concurrent yt-dlp processes on small hosts
        proc = subprocess.run(cmd, capture_output=True, text=True, timeout=timeout)
    if proc.returncode != 0:
        raise RuntimeError((proc.stderr or "yt-dlp failed").strip().splitlines()[-1][:300])
    out = []
    for line in proc.stdout.splitlines():
        line = line.strip()
        if line:
            out.append(json.loads(line))
    return out


def _artist(entry):
    raw = entry.get("uploader") or entry.get("channel") or ""
    return re.sub(r"\s*-\s*Topic$", "", raw).strip()


def _track(entry, with_formats):
    vid = entry.get("id", "")
    track = {
        "video_id": vid,
        "webpage_url": entry.get("webpage_url") or (
            f"https://www.youtube.com/watch?v={vid}" if vid else ""
        ),
        "title": entry.get("title") or "",
        "artist": _artist(entry),
        "channel": entry.get("channel") or entry.get("uploader") or "",
        "album": entry.get("album") or "",
        "duration_seconds": int(entry.get("duration") or 0),
        "thumbnail_url": entry.get("thumbnail") or "",
        "release_year": (entry.get("upload_date") or "")[:4],
        "view_count": int(entry.get("view_count") or 0),
        "is_live": bool(entry.get("is_live")),
        "is_upcoming": bool(entry.get("upcoming")),
        "availability": entry.get("availability") or "",
        "playlist_index": 0,
    }
    if with_formats:
        audio = [
            f for f in (entry.get("formats") or [])
            if f.get("url") and f.get("acodec") not in (None, "none")
        ]
        audio.sort(key=lambda f: (
            f.get("vcodec") not in (None, "none"),
            -(f.get("abr") or f.get("tbr") or 0),
        ))
        track["formats"] = [{
            "format_id": str(f.get("format_id") or ""),
            "ext": f.get("ext") or "",
            "acodec": f.get("acodec") or "",
            "abr_kbps": int(f.get("abr") or 0),
            "tbr_kbps": int(f.get("tbr") or 0),
            "asr_hz": int(f.get("asr") or 0),
            "filesize_bytes": int(f.get("filesize") or f.get("filesize_approx") or 0),
            "url": f.get("url") or "",
            "http_headers": f.get("http_headers") or {},
            "format_note": f.get("format_note") or "",
            "protocol": f.get("protocol") or "https",
            "is_audio_only": f.get("vcodec") in (None, "none"),
            "quality_score": float(f.get("abr") or f.get("tbr") or 0),
        } for f in audio]
    return track


_VIDEO_ID_RE = re.compile(r"^[A-Za-z0-9_-]{11}$")


def _normalize_video_url(raw):
    raw = (raw or "").strip()
    if _VIDEO_ID_RE.match(raw):
        return f"https://www.youtube.com/watch?v={raw}"
    parsed = urlparse(raw)
    host = (parsed.hostname or "").lower()
    if host in ("youtube.com", "www.youtube.com", "music.youtube.com", "m.youtube.com"):
        qs = parse_qs(parsed.query)
        vid = (qs.get("v") or [""])[0]
        if vid and _VIDEO_ID_RE.match(vid):
            return f"https://www.youtube.com/watch?v={vid}"
        return None  # playlist-only or channel URL: client handles those locally
    if host in ("youtu.be", "www.youtu.be"):
        vid = parsed.path.strip("/").split("/")[0]
        if _VIDEO_ID_RE.match(vid):
            return f"https://www.youtube.com/watch?v={vid}"
    return None


def _ytdlp_version():
    now = time.time()
    if _version_cache["value"] and now - _version_cache["at"] < 3600:
        return _version_cache["value"]
    try:
        out = subprocess.run([YTDLP, "--version"], capture_output=True, text=True, timeout=10)
        _version_cache.update(value=out.stdout.strip(), at=now)
    except Exception:
        _version_cache.update(value="", at=now)
    return _version_cache["value"]


class Handler(BaseHTTPRequestHandler):
    server_version = "AuvelisYtRelay/1.0"

    def log_message(self, fmt, *args):  # keep stdout quiet-ish
        pass

    def _send(self, code, payload):
        body = json.dumps(payload).encode()
        self.send_response(code)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def _authorized(self):
        if not TOKEN:
            return True
        return self.headers.get("Authorization", "") == f"Bearer {TOKEN}"

    def do_GET(self):
        parsed = urlparse(self.path)
        path = parsed.path.rstrip("/") or "/"
        qs = parse_qs(parsed.query)
        try:
            if path == "/health":
                return self._send(200, {
                    "ok": True,
                    "service": "auvelis-yt-relay",
                    "version": "1.0.0",
                    "yt_dlp": _ytdlp_version(),
                    "auth_required": bool(TOKEN),
                })
            if not self._authorized():
                return self._send(401, {"ok": False, "error_code": "UNAUTHORIZED",
                                         "error_message": "Missing or wrong relay token"})
            if path == "/search":
                return self._search(qs)
            if path == "/extract":
                return self._extract(qs)
            return self._send(404, {"ok": False, "error_code": "NOT_FOUND",
                                     "error_message": "Unknown endpoint"})
        except subprocess.TimeoutExpired:
            return self._send(504, {"ok": False, "error_code": "TIMEOUT",
                                     "error_message": "yt-dlp timed out on relay"})
        except Exception as e:  # client falls back to local extraction on any failure
            return self._send(502, {"ok": False, "error_code": "EXTRACTION_FAILURE",
                                     "error_message": str(e)[:300]})

    def _search(self, qs):
        query = (qs.get("q") or [""])[0].strip()
        if not query:
            return self._send(400, {"ok": False, "error_code": "EMPTY_QUERY",
                                     "error_message": "Missing q"})
        try:
            limit = max(1, min(30, int((qs.get("limit") or ["18"])[0])))
        except ValueError:
            limit = 18
        key = f"search:{query.lower()}:{limit}"
        hit = _cached(key, SEARCH_TTL_S)
        if hit is not None:
            return self._send(200, hit)
        entries = _run_ytdlp(
            ["--flat-playlist", "-j", f"ytsearch{limit}:{query}"], timeout=60)
        tracks = []
        seen = set()
        for e in entries:
            if e.get("id") and e["id"] not in seen and e.get("title"):
                seen.add(e["id"])
                tracks.append(_track(e, with_formats=False))
        return self._send(200, _store(key, {"ok": True, "tracks": tracks}))

    def _extract(self, qs):
        url = _normalize_video_url((qs.get("url") or [""])[0])
        if not url:
            return self._send(400, {"ok": False, "error_code": "UNSUPPORTED_URL",
                                     "error_message": "Only single YouTube videos are relayed"})
        quality = (qs.get("quality") or [""])[0]
        key = f"extract:{url}:{quality}"
        hit = _cached(key, EXTRACT_TTL_S)
        if hit is not None:
            return self._send(200, hit)
        entries = _run_ytdlp(
            ["-j", "--no-playlist", "--no-warnings", url], timeout=90)
        if not entries:
            return self._send(502, {"ok": False, "error_code": "EXTRACTION_FAILURE",
                                     "error_message": "yt-dlp returned no info"})
        track = _track(entries[0], with_formats=True)
        if not track["formats"]:
            return self._send(502, {"ok": False, "error_code": "EXTRACTION_FAILURE",
                                     "error_message": "No audio formats found"})
        return self._send(200, _store(key, {"ok": True, "tracks": [track]}))


if __name__ == "__main__":
    if not TOKEN:
        print("WARNING: RELAY_TOKEN unset — relay is OPEN to anyone who can reach it. "
              "Set a token (and prefer Tailscale/HTTPS) before exposing it.", flush=True)
    print(f"auvelis-yt-relay listening on {HOST}:{PORT} (yt-dlp: {YTDLP})", flush=True)
    ThreadingHTTPServer((HOST, PORT), Handler).serve_forever()
