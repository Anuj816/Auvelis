"""
Auvelis in-process yt-dlp engine.

Operates strictly credential-free on publicly accessible content:
- No cookies, no personal accounts, no OAuth tokens, no credentials.
- Supports dynamic pure-Python override loading for in-app yt-dlp updates.
- Supports in-process Android WebView JS evaluation for yt-dlp-ejs challenges.
"""

from __future__ import annotations

import glob
import importlib
import json
import os
import re
import sys
import threading
import time

_RUNTIME_LOCK = threading.RLock()
_ACTIVE_OVERRIDE_DIR: str | None = None
_JS_BRIDGE_OBJ = None
_JSC_PROVIDER_REGISTERED = False
_CANCEL_TLS = threading.local()
_CERTIFI_CHECKED = False
_CERTIFI_BUNDLE_PATH: str | None = None
_EXTRACT_CACHE_LOCK = threading.Lock()
_EXTRACT_CACHE: dict[tuple[str, str], tuple[float, str]] = {}
_EXTRACT_CACHE_TTL_SEC = 180.0
_EXTRACT_CACHE_MAX_ENTRIES = 32


def _get_cached_extract_json(clean_url: str, audio_quality_id: str) -> str | None:
    key = (clean_url, audio_quality_id or "hi_res_96")
    now = time.monotonic()
    with _EXTRACT_CACHE_LOCK:
        entry = _EXTRACT_CACHE.get(key)
        if entry is None:
            return None
        ts, payload = entry
        if (now - ts) <= _EXTRACT_CACHE_TTL_SEC:
            return payload
        _EXTRACT_CACHE.pop(key, None)
        return None


def _put_cached_extract_json(clean_url: str, audio_quality_id: str, payload: str) -> None:
    key = (clean_url, audio_quality_id or "hi_res_96")
    now = time.monotonic()
    with _EXTRACT_CACHE_LOCK:
        # Evict expired entries first, then oldest if still full.
        expired_keys = [k for k, (ts, _) in _EXTRACT_CACHE.items() if (now - ts) > _EXTRACT_CACHE_TTL_SEC]
        for ek in expired_keys:
            _EXTRACT_CACHE.pop(ek, None)
        while len(_EXTRACT_CACHE) >= _EXTRACT_CACHE_MAX_ENTRIES:
            oldest_key = next(iter(_EXTRACT_CACHE))
            _EXTRACT_CACHE.pop(oldest_key, None)
        _EXTRACT_CACHE[key] = (now, payload)


def _invalidate_extract_cache(clean_url: str | None = None) -> None:
    with _EXTRACT_CACHE_LOCK:
        if clean_url is None:
            _EXTRACT_CACHE.clear()
            return
        targets = [k for k in _EXTRACT_CACHE.keys() if k[0] == clean_url]
        for tk in targets:
            _EXTRACT_CACHE.pop(tk, None)


class _CancelledDownloadError(Exception):
    """Internal sentinel raised on cooperative cancellation during search, extraction, or download."""


class _SilentLogger:
    """Routes yt-dlp diagnostics cleanly without polluting stdout/stderr."""

    def __init__(self) -> None:
        self.warnings: list[str] = []
        self.errors: list[str] = []

    def debug(self, msg: str) -> None:
        pass

    def info(self, msg: str) -> None:
        pass

    def warning(self, msg: str) -> None:
        if msg and len(self.warnings) < 24:
            self.warnings.append(str(msg))

    def error(self, msg: str) -> None:
        if msg and len(self.errors) < 24:
            self.errors.append(str(msg))


def _ensure_certifi_bundle() -> str | None:
    global _CERTIFI_CHECKED, _CERTIFI_BUNDLE_PATH
    if _CERTIFI_CHECKED:
        return _CERTIFI_BUNDLE_PATH
    try:
        import certifi
        ca_path = certifi.where()
        if ca_path and os.path.isfile(ca_path):
            os.environ.setdefault("SSL_CERT_FILE", ca_path)
            os.environ.setdefault("REQUESTS_CA_BUNDLE", ca_path)
            _CERTIFI_BUNDLE_PATH = ca_path
    except Exception:
        _CERTIFI_BUNDLE_PATH = None
    _CERTIFI_CHECKED = True
    return _CERTIFI_BUNDLE_PATH


def _unload_ytdlp_modules() -> None:
    targets = [
        name for name in list(sys.modules.keys())
        if name == "yt_dlp"
        or name.startswith("yt_dlp.")
        or name == "yt_dlp_ejs"
        or name.startswith("yt_dlp_ejs.")
    ]
    for name in targets:
        sys.modules.pop(name, None)
    _invalidate_extract_cache(None)
    importlib.invalidate_caches()


def _register_android_jsc_provider() -> None:
    global _JSC_PROVIDER_REGISTERED
    try:
        from yt_dlp.extractor.youtube.jsc._builtin.ejs import EJSBaseJCP
        from yt_dlp.extractor.youtube.jsc.provider import (
            JsChallengeProviderError,
            JsChallengeProviderRejectedRequest,
            register_preference,
            register_provider,
        )
        from yt_dlp.extractor.youtube.pot._provider import BuiltinIEContentProvider
    except Exception:
        return

    class AuvelisAndroidJsEjsJCP(EJSBaseJCP, BuiltinIEContentProvider):
        PROVIDER_NAME = "auvelis_android_js"
        PROVIDER_KEY = "auvelis_android_js"
        JS_RUNTIME_NAME = "auvelis_android_js"

        def is_available(self, /) -> bool:
            bridge = _JS_BRIDGE_OBJ
            if bridge is None:
                return False
            try:
                return bool(bridge.isAvailable()) and self._available
            except Exception:
                return False

        def _run_js_runtime(self, stdin: str, /) -> str:
            active_cancel = getattr(_CANCEL_TLS, "cancel_check", None)
            if _is_cancelled(active_cancel):
                raise _CancelledDownloadError("Cancelled before JS challenge evaluation")
            bridge = _JS_BRIDGE_OBJ
            if bridge is None or not bridge.isAvailable():
                raise JsChallengeProviderRejectedRequest(
                    "Android JavaScriptSandbox runtime is unavailable", expected=True
                )
            try:
                if active_cancel is not None:
                    result = bridge.evalEjsScript(stdin, active_cancel)
                else:
                    result = bridge.evalEjsScript(stdin)
            except TypeError:
                # Backward compatibility with 1-arg test bridges
                result = bridge.evalEjsScript(stdin)
            except Exception as exc:
                raise JsChallengeProviderError(f"Android JS runtime error: {exc}") from exc

            if _is_cancelled(active_cancel):
                raise _CancelledDownloadError("Cancelled during JS challenge evaluation")
            if not result:
                last_err = ""
                try:
                    last_err = str(bridge.getLastError() or "")
                except Exception:
                    pass
                raise JsChallengeProviderError(
                    last_err or "Android JS runtime returned empty output"
                )
            return str(result)

    @register_provider
    class _RegisteredAuvelisAndroidJsEjsJCP(AuvelisAndroidJsEjsJCP):
        pass

    @register_preference(_RegisteredAuvelisAndroidJsEjsJCP)
    def _preference(provider, requests):
        return 920

    _JSC_PROVIDER_REGISTERED = True


def configure_runtime(
    override_dir: str | None = None,
    js_bridge=None,
    force_reload: bool = False,
) -> str:
    """
    Configures pure-Python yt-dlp override path and registers Android JS challenge provider.
    When `force_reload=True` (used after transactional updates or rollbacks that reuse the same
    active directory path), unloads cached `yt_dlp` / `yt_dlp_ejs` modules so Python imports
    the newly installed code cleanly. Returns runtime status & health-check JSON.
    """
    global _ACTIVE_OVERRIDE_DIR, _JS_BRIDGE_OBJ, _JSC_PROVIDER_REGISTERED

    with _RUNTIME_LOCK:
        _ensure_certifi_bundle()
        if js_bridge is not None:
            _JS_BRIDGE_OBJ = js_bridge

        normalized = (
            os.path.abspath(override_dir)
            if override_dir and os.path.isdir(override_dir)
            else None
        )
        should_reload = bool(force_reload) or (normalized != _ACTIVE_OVERRIDE_DIR)
        if should_reload:
            if _ACTIVE_OVERRIDE_DIR and _ACTIVE_OVERRIDE_DIR in sys.path:
                try:
                    sys.path.remove(_ACTIVE_OVERRIDE_DIR)
                except ValueError:
                    pass
            if normalized:
                while normalized in sys.path:
                    sys.path.remove(normalized)
                sys.path.insert(0, normalized)
            _ACTIVE_OVERRIDE_DIR = normalized
            _JSC_PROVIDER_REGISTERED = False
            _unload_ytdlp_modules()

        if not _JSC_PROVIDER_REGISTERED:
            _register_android_jsc_provider()

        return get_runtime_info(run_health_check=True)


def get_runtime_info(run_health_check: bool = True) -> str:
    with _RUNTIME_LOCK:
        _ensure_certifi_bundle()
        yt_ver = "unavailable"
        ejs_ver = "unavailable"
        yt_origin = ""
        health_ok = False
        health_err = ""
        try:
            import yt_dlp
            import yt_dlp.version as ytv
            yt_ver = str(getattr(ytv, "__version__", "unknown"))
            yt_origin = os.path.abspath(str(getattr(yt_dlp, "__file__", "") or ""))
            if run_health_check:
                # Verify YoutubeDL can actually be imported and instantiated cleanly
                logger = _SilentLogger()
                with yt_dlp.YoutubeDL({
                    "quiet": True,
                    "no_warnings": True,
                    "cachedir": False,
                    "logger": logger,
                }) as _probe_ydl:
                    if not callable(getattr(_probe_ydl, "extract_info", None)):
                        raise RuntimeError("YoutubeDL.extract_info missing")
                health_ok = bool(yt_ver and yt_ver != "unavailable")
            else:
                health_ok = bool(yt_ver and yt_ver != "unavailable")
        except Exception as exc:
            health_ok = False
            health_err = f"yt-dlp health check failed: {exc}"
        try:
            import yt_dlp_ejs
            ejs_ver = str(getattr(yt_dlp_ejs, "__version__", getattr(yt_dlp_ejs, "version", "unknown")))
        except Exception:
            pass

        js_available = False
        js_label = "Client fallback only (JavaScriptSandbox unavailable)"
        if _JS_BRIDGE_OBJ is not None:
            try:
                js_available = bool(_JS_BRIDGE_OBJ.isAvailable())
                js_label = str(_JS_BRIDGE_OBJ.describeRuntimeStatus())
            except Exception:
                pass

        override_active = bool(
            _ACTIVE_OVERRIDE_DIR
            and yt_origin
            and yt_origin.startswith(os.path.abspath(_ACTIVE_OVERRIDE_DIR))
        )

        return json.dumps({
            "ok": health_ok,
            "health_check_ok": health_ok,
            "health_check_error": health_err,
            "python_version": sys.version.split()[0],
            "yt_dlp_version": yt_ver,
            "yt_dlp_ejs_version": ejs_ver,
            "override_active": override_active,
            "override_path": _ACTIVE_OVERRIDE_DIR or "",
            "js_runtime_available": js_available,
            "js_runtime_label": js_label,
        })


def _is_cancelled(cancel_check) -> bool:
    if cancel_check is None:
        return False
    try:
        return bool(cancel_check.isCancelled())
    except Exception:
        return False


def _install_cancellation_guard(ydl, cancel_check) -> None:
    """
    Wraps `ydl.urlopen` so cooperative cancellation interrupts in-flight network requests,
    retries, playlist pages, and DASH/HLS fragment fetches immediately across search,
    metadata extraction, and audio downloads.
    """
    if cancel_check is None:
        return
    orig_urlopen = getattr(ydl, "urlopen", None)
    if not callable(orig_urlopen):
        return

    def _cancellable_urlopen(req, *args, **kwargs):
        if _is_cancelled(cancel_check):
            raise _CancelledDownloadError("Operation cancelled by user")
        resp = orig_urlopen(req, *args, **kwargs)
        if _is_cancelled(cancel_check):
            try:
                resp.close()
            except Exception:
                pass
            raise _CancelledDownloadError("Operation cancelled by user")
        return resp

    ydl.urlopen = _cancellable_urlopen


def _base_ydl_opts(logger: _SilentLogger) -> dict:
    # Strictly credential-free public access configuration.
    opts = {
        "quiet": True,
        "no_warnings": True,
        "no_color": True,
        "logger": logger,
        "cookiefile": None,
        "cookiesfrombrowser": None,
        "username": None,
        "password": None,
        "twofactor": None,
        "videopassword": None,
        "netrc": False,
        "nocheckcertificate": False,
        "socket_timeout": 12,
        "retries": 1,
        "fragment_retries": 1,
        "geo_bypass": False,
        "cachedir": False,
        "extractor_args": {
            "youtube": {
                # Unauthenticated public clients that yield reliable audio streams with low handshake latency.
                "player_client": ["android_vr", "android_sdkless", "tv"],
            }
        },
    }
    return opts


def _pick_best_thumbnail(entry: dict) -> str:
    thumb = entry.get("thumbnail") or ""
    if isinstance(thumb, str) and thumb.startswith("http"):
        return thumb
    thumbs = entry.get("thumbnails")
    if isinstance(thumbs, list):
        best_url = ""
        best_score = -1
        for item in thumbs:
            if not isinstance(item, dict):
                continue
            u = item.get("url") or ""
            if not isinstance(u, str) or not u.startswith("http"):
                continue
            w = int(item.get("width") or 0)
            h = int(item.get("height") or 0)
            pref = int(item.get("preference") or 0)
            score = (w * h) + pref * 1000
            if score > best_score:
                best_score = score
                best_url = u
        if best_url:
            return best_url
    vid = entry.get("id") or ""
    if isinstance(vid, str) and len(vid) == 11:
        return f"https://i.ytimg.com/vi/{vid}/hqdefault.jpg"
    return ""


def _resolve_artist(entry: dict) -> str:
    artists = entry.get("artists")
    if isinstance(artists, list):
        clean_list = [str(a).strip() for a in artists if str(a).strip()]
        if clean_list:
            return ", ".join(clean_list)
    for key in ("artist", "creator", "uploader", "channel"):
        val = entry.get(key)
        if isinstance(val, str) and val.strip():
            cleaned = val.strip()
            if cleaned.endswith(" - Topic"):
                cleaned = cleaned[:-8].strip()
            return cleaned
    return "YouTube"


def _normalize_webpage_url(entry: dict) -> str:
    for key in ("webpage_url", "original_url", "url"):
        val = entry.get(key)
        if isinstance(val, str) and (val.startswith("https://") or val.startswith("http://")):
            return val
    vid = entry.get("id") or ""
    if isinstance(vid, str) and len(vid) == 11:
        return f"https://www.youtube.com/watch?v={vid}"
    return ""


_URL_QUERY_RE = re.compile(r"(https?://[^\s\"'<>?#]+)\?([^\s\"'<>#]+)", re.IGNORECASE)
_BEARER_RE = re.compile(r"\bBearer\s+[A-Za-z0-9._\-~+/]+=*", re.IGNORECASE)
_SENSITIVE_KV_RE = re.compile(
    r"\b(token|po_token|pot|sig|signature|lsig|key|auth|authorization|cookie|set-cookie|password|bearer)\s*([=:])\s*([^\s&;,\"']+)",
    re.IGNORECASE,
)


def _sanitize_error_text(msg: str) -> str:
    if not msg:
        return ""
    cleaned = _URL_QUERY_RE.sub(r"\1?[redacted]", str(msg).strip())
    cleaned = _BEARER_RE.sub("Bearer [redacted]", cleaned)
    cleaned = _SENSITIVE_KV_RE.sub(r"\1\2[redacted]", cleaned)
    return " ".join(cleaned.split())[:320]


_HTTP_STATUS_RE = re.compile(r"\b(?:http\s+error\s+|http\s+|status\s+)(\d{3})\b", re.IGNORECASE)


def _extract_http_status(msg: str) -> int:
    if not msg:
        return 0
    match = _HTTP_STATUS_RE.search(msg)
    if match:
        try:
            code = int(match.group(1))
            if 100 <= code <= 599:
                return code
        except Exception:
            pass
    lower = msg.lower()
    if "403 forbidden" in lower:
        return 403
    if "404 not found" in lower:
        return 404
    if "410 gone" in lower:
        return 410
    if "429 too many" in lower:
        return 429
    return 0


def _classify_error_code(msg: str) -> str:
    lower = (msg or "").replace("\u2019", "'").lower()
    if not lower:
        return "unknown"
    if "cancelled" in lower or "canceled" in lower:
        return "cancelled"
    if "no space left" in lower or "enospc" in lower or "disk full" in lower or "edquot" in lower:
        return "insufficient_storage"
    if "sign in to confirm you're not a bot" in lower or "sign in to confirm your age" in lower:
        return "auth_required" if "bot" in lower else "age_restricted"
    if "age-restricted" in lower or "age restricted" in lower:
        return "age_restricted"
    if "po token" in lower or "potoken" in lower or "gvs po" in lower:
        return "po_token_required"
    if "http error 403" in lower or "403 forbidden" in lower or "http 403" in lower or "status 403" in lower:
        return "http_403"
    if "http error 404" in lower or "404 not found" in lower or "http 404" in lower or "status 404" in lower:
        return "http_404"
    if "http error 429" in lower or "429 too many" in lower or "too many requests" in lower or "status 429" in lower:
        return "http_429"
    if "members-only" in lower or "join this channel" in lower or "requires payment" in lower or "sign in" in lower or "login required" in lower:
        return "auth_required"
    if "private video" in lower or "is private" in lower or "video unavailable" in lower or "this video has been removed" in lower or "not available" in lower:
        return "private_unavailable"
    if "not made this video available in your country" in lower or "geo-restricted" in lower or "blocked in your country" in lower:
        return "geo_restricted"
    if "drm" in lower:
        return "drm_protected"
    if "live event" in lower or "premieres in" in lower or "is live" in lower:
        return "live_unsupported"
    if "n challenge" in lower or "nsig" in lower or "signature" in lower or "js challenge" in lower or "jsinterp" in lower or "decipher" in lower:
        return "js_challenge_failed"
    if "requested format is not available" in lower or "unsupported format" in lower or "no video formats" in lower or "no accessible non-drm" in lower:
        return "unsupported_format"
    if "invalid url" in lower or "unsupported url" in lower or "http error 410" in lower or "410 gone" in lower or "expired" in lower:
        return "invalid_media_url"
    if "name resolution" in lower or "nameresolutionerror" in lower or "gaierror" in lower or "getaddrinfo" in lower or "nodename nor servname" in lower or "failed to resolve" in lower:
        return "dns_failure"
    if "timed out" in lower or "timeout" in lower or "read operation timed out" in lower:
        return "connection_timeout"
    if "connection" in lower or "network" in lower or "remotedisconnected" in lower or "incompleteread" in lower or "broken pipe" in lower or "reset by peer" in lower or "ssl" in lower:
        return "network_error"
    return "unknown"


def _format_quality_score(fmt: dict, quality_id: str) -> float:
    acodec = str(fmt.get("acodec") or "none").lower()
    vcodec = str(fmt.get("vcodec") or "none").lower()
    if acodec == "none":
        return -1e9
    ext = str(fmt.get("ext") or "").lower()
    protocol = str(fmt.get("protocol") or "").lower()
    url = str(fmt.get("url") or "")
    if not url.startswith("http"):
        return -1e9
    if fmt.get("has_drm"):
        return -1e9

    abr = float(fmt.get("abr") or 0.0)
    tbr = float(fmt.get("tbr") or 0.0)
    asr = float(fmt.get("asr") or 0.0)
    bitrate = abr if abr > 0 else tbr

    score = 0.0
    # Strongly prefer audio-only elementary streams over video+audio progressive streams.
    if vcodec == "none":
        score += 5000.0
    else:
        score += 500.0

    # Prefer direct HTTPS progressive byte streams natively seekable by ExoPlayer over segmented manifests.
    if protocol in ("https", "http"):
        score += 2000.0
    elif "dash" in protocol:
        score += 600.0
    elif "m3u8" in protocol:
        score += 300.0

    # Container preference for Android Media3 ExoPlayer & JAudioTagger compatibility.
    if ext in ("flac", "wav"):
        score += 1200.0
    elif ext == "m4a" or "mp4a" in acodec:
        score += 900.0
    elif ext == "opus" or "opus" in acodec or ext == "webm":
        score += 750.0
    elif ext == "mp3":
        score += 700.0

    if quality_id == "high_320":
        # Prefer balanced ~128-320kbps AAC/M4A without oversized redundant bitrates.
        score += min(bitrate, 320.0) * 2.0
    else:
        score += bitrate * 2.5

    if asr >= 48000:
        score += 120.0
    elif asr >= 44100:
        score += 80.0

    return score


def _serialize_audio_formats(info: dict, quality_id: str) -> list[dict]:
    formats = info.get("formats") or []
    out: list[dict] = []
    for fmt in formats:
        if not isinstance(fmt, dict):
            continue
        score = _format_quality_score(fmt, quality_id)
        if score <= -1e8:
            continue
        acodec = str(fmt.get("acodec") or "")
        vcodec = str(fmt.get("vcodec") or "none")
        abr = float(fmt.get("abr") or 0.0)
        tbr = float(fmt.get("tbr") or 0.0)
        out.append({
            "format_id": str(fmt.get("format_id") or ""),
            "ext": str(fmt.get("ext") or ""),
            "acodec": acodec,
            "abr_kbps": int(round(abr if abr > 0 else tbr)),
            "tbr_kbps": int(round(tbr)),
            "asr_hz": int(fmt.get("asr") or 0),
            "filesize_bytes": int(fmt.get("filesize") or fmt.get("filesize_approx") or 0),
            "url": str(fmt.get("url") or ""),
            "http_headers": fmt.get("http_headers") if isinstance(fmt.get("http_headers"), dict) else {},
            "format_note": str(fmt.get("format_note") or ""),
            "protocol": str(fmt.get("protocol") or ""),
            "is_audio_only": (vcodec.lower() == "none"),
            "quality_score": round(score, 2),
        })

    # Include top-level direct URL if info dict didn't enumerate formats separately.
    if not out and isinstance(info.get("url"), str) and info["url"].startswith("http"):
        out.append({
            "format_id": str(info.get("format_id") or "default"),
            "ext": str(info.get("ext") or "m4a"),
            "acodec": str(info.get("acodec") or "mp4a"),
            "abr_kbps": int(round(float(info.get("abr") or info.get("tbr") or 128))),
            "tbr_kbps": int(round(float(info.get("tbr") or 128))),
            "asr_hz": int(info.get("asr") or 44100),
            "filesize_bytes": int(info.get("filesize") or info.get("filesize_approx") or 0),
            "url": str(info.get("url")),
            "http_headers": info.get("http_headers") if isinstance(info.get("http_headers"), dict) else {},
            "format_note": str(info.get("format_note") or ""),
            "protocol": str(info.get("protocol") or "https"),
            "is_audio_only": (str(info.get("vcodec") or "none").lower() == "none"),
            "quality_score": 5000.0,
        })

    out.sort(key=lambda item: item["quality_score"], reverse=True)
    return out


def _serialize_track_info(entry: dict, quality_id: str, include_formats: bool) -> dict:
    raw_duration = entry.get("duration")
    duration_sec = int(round(float(raw_duration))) if raw_duration is not None else 0
    if duration_sec < 0:
        duration_sec = 0

    release_year = ""
    if entry.get("release_year"):
        release_year = str(entry["release_year"])
    elif entry.get("upload_date") and len(str(entry["upload_date"])) >= 4:
        release_year = str(entry["upload_date"])[:4]

    formats = _serialize_audio_formats(entry, quality_id) if include_formats else []
    return {
        "video_id": str(entry.get("id") or ""),
        "webpage_url": _normalize_webpage_url(entry),
        "title": str(entry.get("track") or entry.get("title") or "").strip(),
        "artist": _resolve_artist(entry),
        "channel": str(entry.get("channel") or entry.get("uploader") or "").strip(),
        "album": str(entry.get("album") or "").strip(),
        "duration_seconds": duration_sec,
        "thumbnail_url": _pick_best_thumbnail(entry),
        "release_year": release_year,
        "view_count": int(entry.get("view_count") or 0),
        "is_live": bool(entry.get("is_live") or entry.get("live_status") == "is_live"),
        "is_upcoming": bool(entry.get("live_status") == "is_upcoming"),
        "availability": str(entry.get("availability") or ""),
        "formats": formats,
    }


def search_youtube(query: str, limit: int = 18, cancel_check=None) -> str:
    clean_query = (query or "").strip()
    if not clean_query:
        return json.dumps({"ok": True, "tracks": []})
    if _is_cancelled(cancel_check):
        return json.dumps({"ok": False, "error_code": "cancelled", "error_message": "Search cancelled", "tracks": []})

    _ensure_certifi_bundle()
    logger = _SilentLogger()
    bounded_limit = max(1, min(int(limit), 30))

    _CANCEL_TLS.cancel_check = cancel_check
    try:
        from yt_dlp import YoutubeDL
        opts = _base_ydl_opts(logger)
        opts.update({
            "extract_flat": "in_playlist",
            "skip_download": True,
            "ignoreerrors": True,
            "noplaylist": False,
        })
        search_expr = f"ytsearch{bounded_limit}:{clean_query}"
        with YoutubeDL(opts) as ydl:
            _install_cancellation_guard(ydl, cancel_check)
            if _is_cancelled(cancel_check):
                return json.dumps({"ok": False, "error_code": "cancelled", "error_message": "Search cancelled", "tracks": []})
            result = ydl.extract_info(search_expr, download=False)
            entries = (result or {}).get("entries") or []
            tracks: list[dict] = []
            for entry in entries:
                if _is_cancelled(cancel_check):
                    return json.dumps({"ok": False, "error_code": "cancelled", "error_message": "Search cancelled", "tracks": []})
                if not isinstance(entry, dict):
                    continue
                if entry.get("_type") in ("playlist", "multi_video"):
                    continue
                if entry.get("live_status") == "is_upcoming" or entry.get("is_live"):
                    continue
                item = _serialize_track_info(entry, "hi_res_96", include_formats=False)
                if item["title"] and (item["video_id"] or item["webpage_url"]):
                    tracks.append(item)
            return json.dumps({"ok": True, "tracks": tracks})
    except _CancelledDownloadError:
        return json.dumps({"ok": False, "error_code": "cancelled", "error_message": "Search cancelled", "tracks": []})
    except Exception as exc:
        if _is_cancelled(cancel_check):
            return json.dumps({"ok": False, "error_code": "cancelled", "error_message": "Search cancelled", "tracks": []})
        err_text = " | ".join(logger.errors) or str(exc)
        return json.dumps({
            "ok": False,
            "error_code": _classify_error_code(err_text),
            "error_message": _sanitize_error_text(err_text),
            "tracks": [],
        })
    finally:
        _CANCEL_TLS.cancel_check = None


def fetch_playlist_tracks(url: str, limit: int = 30, cancel_check=None) -> str:
    """
    Fetches lightweight track metadata from a public YouTube or YouTube Music playlist
    (e.g., official YouTube Top Songs charts) using flat playlist extraction in a single
    request without probing individual media streams.
    """
    clean_url = (url or "").strip()
    if not clean_url:
        return json.dumps({"ok": True, "tracks": []})
    if _is_cancelled(cancel_check):
        return json.dumps({"ok": False, "error_code": "cancelled", "error_message": "Playlist fetch cancelled", "tracks": []})

    _ensure_certifi_bundle()
    logger = _SilentLogger()
    bounded_limit = max(1, min(int(limit), 50))

    _CANCEL_TLS.cancel_check = cancel_check
    try:
        from yt_dlp import YoutubeDL
        opts = _base_ydl_opts(logger)
        opts.update({
            "extract_flat": "in_playlist",
            "skip_download": True,
            "ignoreerrors": True,
            "noplaylist": False,
            "playlistend": bounded_limit,
        })
        with YoutubeDL(opts) as ydl:
            _install_cancellation_guard(ydl, cancel_check)
            if _is_cancelled(cancel_check):
                return json.dumps({"ok": False, "error_code": "cancelled", "error_message": "Playlist fetch cancelled", "tracks": []})
            result = ydl.extract_info(clean_url, download=False)
            entries = (result or {}).get("entries") or []
            tracks: list[dict] = []
            for entry in entries:
                if _is_cancelled(cancel_check):
                    return json.dumps({"ok": False, "error_code": "cancelled", "error_message": "Playlist fetch cancelled", "tracks": []})
                if not isinstance(entry, dict):
                    continue
                if entry.get("_type") in ("playlist", "multi_video"):
                    continue
                if entry.get("live_status") in ("is_live", "is_upcoming") or entry.get("is_live"):
                    continue
                vid = str(entry.get("id") or "").strip()
                title = str(entry.get("title") or "").strip()
                if not vid or not title or title.lower() in ("[deleted video]", "[private video]"):
                    continue
                tracks.append(_serialize_track_info(entry, "hi_res_96", include_formats=False))
                if len(tracks) >= bounded_limit:
                    break
            return json.dumps({"ok": True, "tracks": tracks})
    except _CancelledDownloadError:
        return json.dumps({"ok": False, "error_code": "cancelled", "error_message": "Playlist fetch cancelled", "tracks": []})
    except Exception as exc:
        if _is_cancelled(cancel_check):
            return json.dumps({"ok": False, "error_code": "cancelled", "error_message": "Playlist fetch cancelled", "tracks": []})
        msg = _sanitize_error_text(" | ".join(logger.errors) or str(exc) or "YouTube chart fetch failed")
        return json.dumps({
            "ok": False,
            "error_code": _classify_error_code(msg),
            "error_message": msg,
            "http_status": _extract_http_status(msg),
            "tracks": [],
        })
    finally:
        _CANCEL_TLS.cancel_check = None


def extract_info(url: str, audio_quality_id: str = "hi_res_96", cancel_check=None) -> str:
    clean_url = (url or "").strip()
    if not clean_url:
        return json.dumps({"ok": False, "error_code": "unknown", "error_message": "Empty URL", "tracks": []})
    if _is_cancelled(cancel_check):
        return json.dumps({"ok": False, "error_code": "cancelled", "error_message": "Extraction cancelled", "tracks": []})

    cached_payload = _get_cached_extract_json(clean_url, audio_quality_id)
    if cached_payload is not None:
        return cached_payload

    _ensure_certifi_bundle()
    logger = _SilentLogger()

    _CANCEL_TLS.cancel_check = cancel_check
    try:
        from yt_dlp import YoutubeDL
        opts = _base_ydl_opts(logger)
        opts.update({
            "skip_download": True,
            "ignoreerrors": True,
            # For individual watch links that happen to carry ?list=RD..., only resolve single unless explicit playlist URL.
            "noplaylist": ("/playlist" not in clean_url.lower() and "youtube.com/playlist" not in clean_url.lower()),
        })
        if "/playlist" in clean_url.lower():
            opts["extract_flat"] = "in_playlist"
            opts["playlistend"] = 50

        with YoutubeDL(opts) as ydl:
            _install_cancellation_guard(ydl, cancel_check)
            if _is_cancelled(cancel_check):
                return json.dumps({"ok": False, "error_code": "cancelled", "error_message": "Extraction cancelled", "tracks": []})
            info = ydl.extract_info(clean_url, download=False)

        if _is_cancelled(cancel_check):
            return json.dumps({"ok": False, "error_code": "cancelled", "error_message": "Extraction cancelled", "tracks": []})

        if not isinstance(info, dict):
            err_text = " | ".join(logger.errors) or "Unable to extract public metadata from URL"
            return json.dumps({
                "ok": False,
                "error_code": _classify_error_code(err_text),
                "error_message": _sanitize_error_text(err_text),
                "failure_stage": "metadata",
                "http_status": _extract_http_status(err_text),
                "tracks": [],
            })

        if info.get("_type") in ("playlist", "multi_video") and isinstance(info.get("entries"), list):
            tracks: list[dict] = []
            for entry in info["entries"]:
                if _is_cancelled(cancel_check):
                    return json.dumps({"ok": False, "error_code": "cancelled", "error_message": "Extraction cancelled", "tracks": []})
                if not isinstance(entry, dict):
                    continue
                item = _serialize_track_info(entry, audio_quality_id, include_formats=False)
                if item["title"] and (item["video_id"] or item["webpage_url"]):
                    tracks.append(item)
            if tracks:
                return json.dumps({
                    "ok": True,
                    "is_playlist": True,
                    "playlist_title": str(info.get("title") or ""),
                    "tracks": tracks,
                })
            err_text = " | ".join(logger.errors) or "Playlist contains no accessible tracks"
            return json.dumps({
                "ok": False,
                "error_code": _classify_error_code(err_text),
                "error_message": _sanitize_error_text(err_text),
                "failure_stage": "metadata",
                "http_status": _extract_http_status(err_text),
                "tracks": [],
            })

        if info.get("is_live") or info.get("live_status") == "is_live":
            return json.dumps({
                "ok": False,
                "error_code": "live_unsupported",
                "error_message": "Live streams are not supported for full-length extraction",
                "failure_stage": "metadata",
                "http_status": 0,
                "tracks": [],
            })

        track = _serialize_track_info(info, audio_quality_id, include_formats=True)
        if not track["formats"]:
            err_text = " | ".join(logger.errors) or "No accessible non-DRM audio formats found"
            return json.dumps({
                "ok": False,
                "error_code": _classify_error_code(err_text),
                "error_message": _sanitize_error_text(err_text),
                "failure_stage": "metadata",
                "http_status": _extract_http_status(err_text),
                "tracks": [],
            })

        payload = json.dumps({
            "ok": True,
            "is_playlist": False,
            "tracks": [track],
        })
        _put_cached_extract_json(clean_url, audio_quality_id, payload)
        return payload
    except _CancelledDownloadError:
        return json.dumps({"ok": False, "error_code": "cancelled", "error_message": "Extraction cancelled", "failure_stage": "metadata", "http_status": 0, "tracks": []})
    except Exception as exc:
        if _is_cancelled(cancel_check):
            return json.dumps({"ok": False, "error_code": "cancelled", "error_message": "Extraction cancelled", "failure_stage": "metadata", "http_status": 0, "tracks": []})
        err_text = " | ".join(logger.errors) or str(exc)
        return json.dumps({
            "ok": False,
            "error_code": _classify_error_code(err_text),
            "error_message": _sanitize_error_text(err_text),
            "failure_stage": "metadata",
            "http_status": _extract_http_status(err_text),
            "tracks": [],
        })
    finally:
        _CANCEL_TLS.cancel_check = None


def _build_format_selector(audio_quality_id: str, preferred_ext: str) -> str:
    ext_lower = (preferred_ext or "").strip().lower()
    if ext_lower in ("m4a", "aac", "mp3"):
        return "bestaudio[ext=m4a]/bestaudio[acodec^=mp4a]/bestaudio/best"
    if ext_lower in ("opus", "ogg", "webm"):
        return "bestaudio[ext=webm]/bestaudio[acodec*=opus]/bestaudio[ext=m4a]/bestaudio/best"
    if audio_quality_id == "high_320":
        return "bestaudio[ext=m4a][abr<=320]/bestaudio[ext=m4a]/bestaudio/best"
    # Default: prefer ExoPlayer-friendly M4A/Opus audio-only streams at highest available quality.
    return "bestaudio[ext=m4a]/bestaudio[acodec^=mp4a]/bestaudio/best"


def _cleanup_stem_artifacts(output_dir: str, file_stem: str) -> None:
    pattern = os.path.join(output_dir, f"{file_stem}*")
    for candidate in glob.glob(pattern):
        try:
            if os.path.isfile(candidate):
                os.remove(candidate)
        except Exception:
            pass


def download_audio(
    url: str,
    output_dir: str,
    file_stem: str,
    audio_quality_id: str = "hi_res_96",
    preferred_ext: str = "M4A",
    progress_callback=None,
    cancel_check=None,
) -> str:
    clean_url = (url or "").strip()
    if not clean_url:
        return json.dumps({"ok": False, "error_code": "unknown", "error_message": "Empty source URL"})
    if _is_cancelled(cancel_check):
        return json.dumps({"ok": False, "error_code": "cancelled", "error_message": "Download cancelled"})

    os.makedirs(output_dir, exist_ok=True)
    _cleanup_stem_artifacts(output_dir, file_stem)
    _ensure_certifi_bundle()
    logger = _SilentLogger()

    last_reported = {"bytes": -1, "ts": 0.0}

    def _progress_hook(status_dict: dict) -> None:
        if _is_cancelled(cancel_check):
            raise _CancelledDownloadError("Download cancelled by user")
        if progress_callback is None:
            return
        st = str(status_dict.get("status") or "")
        downloaded = int(status_dict.get("downloaded_bytes") or 0)
        total = int(status_dict.get("total_bytes") or status_dict.get("total_bytes_estimate") or 0)
        now = time.monotonic()
        bytes_delta = downloaded - last_reported["bytes"]
        should_emit = (
            st == "finished"
            or last_reported["bytes"] < 0
            or bytes_delta >= 65536
            or (bytes_delta > 0 and (now - last_reported["ts"]) >= 0.12)
        )
        if should_emit:
            last_reported["bytes"] = downloaded
            last_reported["ts"] = now
            speed = float(status_dict.get("speed") or 0.0)
            eta = int(status_dict.get("eta") or -1)
            try:
                progress_callback.onProgress(downloaded, total, speed, eta, st)
            except Exception:
                pass

    def _postprocessor_hook(_status: dict) -> None:
        if _is_cancelled(cancel_check):
            raise _CancelledDownloadError("Download cancelled by user")

    def _sleep_cancellable(seconds: float) -> None:
        end_ts = time.monotonic() + seconds
        while time.monotonic() < end_ts:
            if _is_cancelled(cancel_check):
                raise _CancelledDownloadError("Download cancelled by user")
            time.sleep(min(0.05, max(0.0, end_ts - time.monotonic())))

    # Bounded credential-free YouTube client + format fallback profiles for transient/client-specific HTTP 403/404 recovery.
    # Profile 0 starts with the lowest-latency public mobile clients; alternate profiles only run on recoverable media errors.
    primary_format = _build_format_selector(audio_quality_id, preferred_ext)
    alt_format = "bestaudio[acodec*=opus]/bestaudio[ext=webm]/bestaudio[ext=m4a]/bestaudio/best"
    recovery_profiles = [
        (["android_vr", "android_sdkless"], primary_format),
        (["tv", "web"], alt_format),
        (["web_safari", "mweb"], "bestaudio/best"),
    ]

    def _collect_selected_urls(extracted_dict: dict | None) -> list[str]:
        if not isinstance(extracted_dict, dict):
            return []
        urls: list[str] = []
        direct = str(extracted_dict.get("url") or "").strip()
        if direct:
            urls.append(direct)
        req_fmts = extracted_dict.get("requested_formats")
        if isinstance(req_fmts, list):
            for f in req_fmts:
                if isinstance(f, dict):
                    fu = str(f.get("url") or "").strip()
                    if fu and fu not in urls:
                        urls.append(fu)
        return urls

    _CANCEL_TLS.cancel_check = cancel_check
    last_err_code = "unknown"
    last_err_text = ""
    last_failure_stage = "metadata"
    last_http_status = 0
    failed_media_urls: set[str] = set()
    http_404_download_retries = 0
    transient_net_retries = 0
    try:
        from yt_dlp import YoutubeDL

        for profile_idx, (clients, format_selector) in enumerate(recovery_profiles):
            if _is_cancelled(cancel_check):
                raise _CancelledDownloadError("Download cancelled by user")
            if profile_idx > 0:
                _cleanup_stem_artifacts(output_dir, file_stem)
                # Bounded exponential backoff between fresh client-profile re-extractions (200ms, 400ms)
                _sleep_cancellable(0.20 * (2 ** (profile_idx - 1)))

            attempt_logger = _SilentLogger()
            opts = _base_ydl_opts(attempt_logger)
            opts["extractor_args"] = {"youtube": {"player_client": list(clients)}}
            opts.update({
                "format": format_selector,
                "outtmpl": os.path.join(output_dir, f"{file_stem}.%(ext)s"),
                "noplaylist": True,
                "overwrites": True,
                "nopart": False,
                "continuedl": True,
                "buffersize": 65536,
                "http_chunk_size": 10 * 1024 * 1024,
                "concurrent_fragment_downloads": 3,
                "retries": 1,
                "fragment_retries": 1,
                "progress_hooks": [_progress_hook],
                "postprocessor_hooks": [_postprocessor_hook],
            })

            info = None
            attempt_exc_text = ""
            attempt_stage = "metadata"
            try:
                with YoutubeDL(opts) as ydl:
                    _install_cancellation_guard(ydl, cancel_check)
                    if _is_cancelled(cancel_check):
                        raise _CancelledDownloadError("Download cancelled by user")
                    # Single extraction reused directly by process_ie_result(download=True) — no duplicate metadata fetch.
                    extracted = ydl.extract_info(clean_url, download=False)
                    selected_urls = _collect_selected_urls(extracted if isinstance(extracted, dict) else None)
                    if selected_urls and all(u in failed_media_urls for u in selected_urls):
                        attempt_stage = "download"
                        last_failure_stage = "download"
                        last_err_text = "Fresh extraction returned an already-failed media URL; trying alternate profile."
                        continue
                    attempt_stage = "download"
                    try:
                        info = ydl.process_ie_result(extracted, download=True) if isinstance(extracted, dict) else ydl.extract_info(clean_url, download=True)
                    except Exception as dl_exc:
                        for su in selected_urls:
                            failed_media_urls.add(su)
                        raise dl_exc
            except _CancelledDownloadError:
                raise
            except Exception as exc:
                if _is_cancelled(cancel_check):
                    raise _CancelledDownloadError("Download cancelled by user")
                attempt_exc_text = " | ".join(attempt_logger.errors) or str(exc)

            if _is_cancelled(cancel_check):
                raise _CancelledDownloadError("Download cancelled by user")

            resolved_path = ""
            if not attempt_exc_text and isinstance(info, dict):
                requested = info.get("requested_downloads") or []
                if isinstance(requested, list) and requested:
                    candidate = requested[0].get("filepath") or requested[0].get("_filename") or ""
                    if isinstance(candidate, str) and os.path.isfile(candidate):
                        resolved_path = candidate
                if not resolved_path:
                    direct_fn = info.get("_filename") or ""
                    if isinstance(direct_fn, str) and os.path.isfile(direct_fn):
                        resolved_path = direct_fn

            if not attempt_exc_text and not resolved_path:
                matches = [
                    p for p in glob.glob(os.path.join(output_dir, f"{file_stem}.*"))
                    if os.path.isfile(p) and not p.endswith(".part") and not p.endswith(".ytdl")
                ]
                if matches:
                    resolved_path = matches[0]

            if resolved_path and os.path.isfile(resolved_path) and os.path.getsize(resolved_path) >= 4096:
                track_meta = _serialize_track_info(info if isinstance(info, dict) else {}, audio_quality_id, include_formats=False)
                ext = os.path.splitext(resolved_path)[1].lstrip(".").lower()
                return json.dumps({
                    "ok": True,
                    "file_path": resolved_path,
                    "ext": ext,
                    "file_size_bytes": os.path.getsize(resolved_path),
                    "video_id": track_meta.get("video_id", ""),
                    "webpage_url": track_meta.get("webpage_url", clean_url),
                    "title": track_meta.get("title", ""),
                    "artist": track_meta.get("artist", ""),
                    "duration_seconds": track_meta.get("duration_seconds", 0),
                    "thumbnail_url": track_meta.get("thumbnail_url", ""),
                    "abr_kbps": int(round(float((info or {}).get("abr") or (info or {}).get("tbr") or 0))),
                    "codec": str((info or {}).get("acodec") or ""),
                })

            _cleanup_stem_artifacts(output_dir, file_stem)
            raw_err = attempt_exc_text or " | ".join(attempt_logger.errors) or "Downloaded audio file missing or empty"
            last_err_code = _classify_error_code(raw_err)
            last_err_text = _sanitize_error_text(raw_err)
            last_failure_stage = attempt_stage
            last_http_status = _extract_http_status(raw_err)

            # Canonical video unavailable / 404 during metadata extraction -> stop retrying this video immediately.
            if attempt_stage == "metadata" and last_err_code in (
                "http_404",
                "private_unavailable",
                "po_token_required",
                "auth_required",
                "age_restricted",
                "geo_restricted",
                "drm_protected",
                "live_unsupported",
                "cancelled",
                "insufficient_storage",
            ):
                break

            # On download-stage CDN 404, allow at most ONE fresh profile extraction before failing over to alternate candidates/providers.
            if last_err_code == "http_404":
                if attempt_stage != "download" or http_404_download_retries >= 1:
                    break
                http_404_download_retries += 1
                continue

            # Allow at most ONE alternate client profile try on transient CDN network/timeout failures.
            if last_err_code in ("connection_timeout", "network_error"):
                if attempt_stage != "download" or transient_net_retries >= 1:
                    break
                transient_net_retries += 1
                continue

            # Only continue to alternate YouTube client/format profiles on recoverable client/format/CDN errors.
            if last_err_code not in ("http_403", "unsupported_format", "invalid_media_url", "js_challenge_failed"):
                break

        _invalidate_extract_cache(clean_url)
        return json.dumps({
            "ok": False,
            "error_code": last_err_code,
            "error_message": last_err_text or "Unable to download audio stream",
            "failure_stage": last_failure_stage,
            "http_status": last_http_status,
            "failed_urls": sorted(failed_media_urls),
        })
    except _CancelledDownloadError:
        _cleanup_stem_artifacts(output_dir, file_stem)
        return json.dumps({
            "ok": False,
            "error_code": "cancelled",
            "error_message": "Download cancelled by user",
            "failure_stage": last_failure_stage,
            "http_status": 0,
            "failed_urls": sorted(failed_media_urls),
        })
    except Exception as exc:
        _cleanup_stem_artifacts(output_dir, file_stem)
        _invalidate_extract_cache(clean_url)
        if _is_cancelled(cancel_check):
            return json.dumps({
                "ok": False,
                "error_code": "cancelled",
                "error_message": "Download cancelled by user",
                "failure_stage": last_failure_stage,
                "http_status": 0,
                "failed_urls": sorted(failed_media_urls),
            })
        raw_err = " | ".join(logger.errors) or str(exc)
        err_text = _sanitize_error_text(raw_err)
        return json.dumps({
            "ok": False,
            "error_code": _classify_error_code(raw_err),
            "error_message": err_text,
            "failure_stage": last_failure_stage,
            "http_status": _extract_http_status(raw_err),
            "failed_urls": sorted(failed_media_urls),
        })
    finally:
        _CANCEL_TLS.cancel_check = None
