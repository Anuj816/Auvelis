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
import urllib.parse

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


class _DownloadTooLargeError(Exception):
    """Internal sentinel raised when a download exceeds the size cap (see _download_size_cap)."""


_MAX_DOWNLOAD_BYTES = 1536 * 1024 * 1024  # ~1.5 GiB hard ceiling for any single download
_ESTIMATED_BYTES_PER_SEC = 256 * 1024  # ~2.1 Mbps hi-res FLAC estimate, per second of duration
_MIN_DOWNLOAD_CAP_BYTES = 64 * 1024 * 1024


def _is_http_url(url: str) -> bool:
    try:
        parsed = urllib.parse.urlparse((url or "").strip())
    except Exception:
        return False
    return parsed.scheme.lower() in ("http", "https") and bool(parsed.netloc)


def _download_size_cap(duration_seconds) -> int:
    """Cap = duration estimate x3, clamped to [64 MiB, ~1.5 GiB]; unknown duration -> hard ceiling."""
    try:
        dur = float(duration_seconds or 0)
    except (TypeError, ValueError):
        dur = 0.0
    if dur <= 0:
        return _MAX_DOWNLOAD_BYTES
    cap = int(dur * _ESTIMATED_BYTES_PER_SEC) * 3
    return max(min(cap, _MAX_DOWNLOAD_BYTES), _MIN_DOWNLOAD_CAP_BYTES)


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


def _get_runtime_versions() -> tuple[str, str]:
    yt_ver = ""
    ejs_ver = ""
    try:
        import yt_dlp.version as ytv
        yt_ver = str(getattr(ytv, "__version__", "") or "")
    except Exception:
        pass
    try:
        import yt_dlp_ejs
        ejs_ver = str(getattr(yt_dlp_ejs, "__version__", getattr(yt_dlp_ejs, "version", "")) or "")
    except Exception:
        pass
    return yt_ver, ejs_ver


def _is_youtube_url(url: str) -> bool:
    lower = (url or "").strip().lower()
    return (
        "youtube.com" in lower
        or "youtu.be" in lower
        or "youtube-nocookie.com" in lower
        or "music.youtube.com" in lower
    )


def _build_youtube_client_profiles() -> list[tuple[str, list[str] | None]]:
    """
    Builds dynamic, credential-free YouTube Innertube client profiles against the installed
    yt-dlp's actual INNERTUBE_CLIENTS registry.

    Profile 0 (`None`) intentionally omits any hardcoded `player_client` override so yt-dlp
    automatically selects its own maintained default client set (e.g. tv_samsung/visionos with
    Auvelis's Android JavaScriptSandbox EJS runtime, or visionos when JS is unavailable),
    keeping extraction resilient across yt-dlp updates without hardcoding temporary client versions.
    """
    profiles: list[tuple[str, list[str] | None]] = [("default", None)]
    available_clients: set[str] = set()
    try:
        from yt_dlp.extractor.youtube._base import INNERTUBE_CLIENTS
        available_clients = set(INNERTUBE_CLIENTS.keys())
    except Exception:
        available_clients = set()

    if not available_clients:
        return profiles

    # Secondary profile: non-PO-token Innertube clients that exist in the active yt-dlp version.
    # Avoids removed clients (e.g. android_sdkless) and broken 403-blocked clients (e.g. android_vr).
    alt_non_pot = [
        c for c in ("tv_downgraded", "ios_producer", "tv_simply")
        if c in available_clients
    ]
    if alt_non_pot:
        profiles.append(("alt_non_pot", alt_non_pot))

    # Tertiary profile: web-based fallback clients when EJS JS runtime can decipher signatures.
    web_fallback = [
        c for c in ("web_safari", "web_embedded", "web")
        if c in available_clients
    ]
    if web_fallback:
        profiles.append(("web_fallback", web_fallback))

    return profiles


def _base_ydl_opts(logger: _SilentLogger) -> dict:
    # Strictly credential-free public access configuration.
    # Do NOT hardcode stale/deprecated YouTube player_client lists here; let yt-dlp use its
    # maintained default client strategy and registered Android EJS JS challenge provider.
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
    }
    return opts


_YT_IMG_UPGRADE_RE = re.compile(
    r"^https?://(?:i\d*|img)\.(?:ytimg|youtube)\.com/(?:vi|vi_webp)/([A-Za-z0-9_-]{11})/(?:maxresdefault|sddefault|hq720|hqdefault|mqdefault|default|0)(_live)?\.(?:jpg|webp)(?:\?.*)?$",
    re.IGNORECASE,
)
_GUC_SIZE_RE = re.compile(r"=(?:w\d+-h\d+|s\d+)[^?#/\s]*$", re.IGNORECASE)


def _upgrade_thumbnail_url(url: str, vid: str = "") -> str:
    u = (url or "").strip()
    if u.startswith("http://"):
        u = "https://" + u[7:]
    if u:
        m = _YT_IMG_UPGRADE_RE.match(u)
        if m:
            matched_vid = m.group(1)
            live_suffix = m.group(2) or ""
            return f"https://i.ytimg.com/vi/{matched_vid}/maxresdefault{live_suffix}.jpg"
        if ("googleusercontent.com" in u.lower() or "yt3.ggpht.com" in u.lower()) and _GUC_SIZE_RE.search(u):
            if "=s" in u.lower() or "-c-k-" in u.lower():
                return _GUC_SIZE_RE.sub("=s1200", u)
            return _GUC_SIZE_RE.sub("=w1200-h1200-l90-rj", u)
        return u
    if isinstance(vid, str) and len(vid) == 11:
        return f"https://i.ytimg.com/vi/{vid}/maxresdefault.jpg"
    return ""


def _playlist_modified_epoch_seconds(info: dict) -> int:
    for key in ("modified_timestamp", "release_timestamp"):
        val = info.get(key)
        if val:
            try:
                return int(val)
            except Exception:
                pass
    modified = info.get("modified_date")
    if modified:
        try:
            return int(time.mktime(time.strptime(str(modified), "%Y%m%d")))
        except Exception:
            pass
    return 0


def _pick_best_thumbnail(entry: dict) -> str:
    vid = entry.get("id") or ""
    thumbs = entry.get("thumbnails")
    best_url = ""
    best_score = -1
    if isinstance(thumbs, list):
        for item in thumbs:
            if not isinstance(item, dict):
                continue
            u = item.get("url") or ""
            if not isinstance(u, str) or not u.startswith("http"):
                continue
            w = int(item.get("width") or 0)
            h = int(item.get("height") or 0)
            pref = int(item.get("preference") or 0)
            lower_u = u.lower()
            quality_bonus = 0
            if "maxresdefault" in lower_u:
                quality_bonus += 2_000_000
            elif "sddefault" in lower_u or "hq720" in lower_u:
                quality_bonus += 900_000
            if "?sqp=" in lower_u:
                quality_bonus -= 200_000
            if w > 0 and h > 0 and abs(w - h) <= 4:
                quality_bonus += 400_000
            score = (w * h) + (pref * 1000) + quality_bonus
            if score > best_score:
                best_score = score
                best_url = u
    thumb = entry.get("thumbnail") or ""
    chosen = best_url if best_url else (thumb if isinstance(thumb, str) and thumb.startswith("http") else "")
    return _upgrade_thumbnail_url(chosen, vid if isinstance(vid, str) else "")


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
    if "401 unauthorized" in lower:
        return 401
    if "403 forbidden" in lower:
        return 403
    if "404 not found" in lower:
        return 404
    if "410 gone" in lower:
        return 410
    if "429 too many" in lower:
        return 429
    if "500 internal server error" in lower:
        return 500
    if "502 bad gateway" in lower:
        return 502
    if "503 service unavailable" in lower:
        return 503
    if "504 gateway timeout" in lower:
        return 504
    return 0


def _classify_error_code(msg: str) -> str:
    lower = (msg or "").replace("\u2019", "'").lower()
    if not lower:
        return "unknown"
    if "cancelled" in lower or "canceled" in lower:
        return "cancelled"
    if "no space left" in lower or "enospc" in lower or "disk full" in lower or "edquot" in lower:
        return "insufficient_storage"
    if "file_too_large" in lower or "larger than max" in lower or "download exceeded" in lower or "maximum allowed file size" in lower:
        return "file_too_large"
    if "sign in to confirm you're not a bot" in lower or "sign in to confirm your age" in lower:
        return "auth_required" if "bot" in lower else "age_restricted"
    if "age-restricted" in lower or "age restricted" in lower:
        return "age_restricted"
    if "po token" in lower or "potoken" in lower or "gvs po" in lower:
        return "po_token_required"
    if (
        "the page needs to be reloaded" in lower
        or "page needs to be reloaded" in lower
        or "please reload" in lower
        or "reload the page" in lower
        or "this content isn't available" in lower
        or "content isn't available" in lower
        or "content not available" in lower
        or "try again later" in lower
    ):
        return "client_reload_required"
    if "http error 403" in lower or "403 forbidden" in lower or "http 403" in lower or "status 403" in lower:
        return "http_403"
    if "http error 404" in lower or "404 not found" in lower or "http 404" in lower or "status 404" in lower:
        return "http_404"
    if "http error 429" in lower or "429 too many" in lower or "too many requests" in lower or "status 429" in lower:
        return "http_429"
    if "http error 504" in lower or "504 gateway timeout" in lower or "gateway timeout" in lower or "status 504" in lower:
        return "connection_timeout"
    if (
        "http error 500" in lower
        or "http error 502" in lower
        or "http error 503" in lower
        or "http 500" in lower
        or "http 502" in lower
        or "http 503" in lower
        or "status 500" in lower
        or "status 502" in lower
        or "status 503" in lower
        or "500 internal server error" in lower
        or "502 bad gateway" in lower
        or "503 service unavailable" in lower
        or "bad gateway" in lower
        or "service unavailable" in lower
        or "internal server error" in lower
    ):
        return "http_5xx"
    if "private video" in lower or "is private" in lower:
        return "private_unavailable"
    if "members-only" in lower or "join this channel" in lower or "requires payment" in lower or "sign in" in lower or "login required" in lower:
        return "auth_required"
    if (
        "video unavailable" in lower
        or "this video is unavailable" in lower
        or "this video has been removed" in lower
        or "video is no longer available" in lower
        or "account associated with this video has been terminated" in lower
        or "not available" in lower
    ):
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
    if (
        "invalid url" in lower
        or "unsupported url" in lower
        or "http error 410" in lower
        or "410 gone" in lower
        or "expired" in lower
        or "text/html" in lower
        or "html error page" in lower
        or "invalid content type" in lower
    ):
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
        "playlist_index": int(entry.get("playlist_index") or 0),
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


def search_playlists(query: str, limit: int = 20, cancel_check=None) -> str:
    """Searches YouTube for public playlists matching a query (no link needed).

    Uses flat extraction of the playlist-filtered search page and returns only
    playlist-shaped entries with their canonical IDs so the app can open them in
    the playlist browser.
    """
    clean_query = (query or "").strip()
    if not clean_query:
        return json.dumps({"ok": True, "playlists": []})
    if _is_cancelled(cancel_check):
        return json.dumps({"ok": False, "error_code": "cancelled", "error_message": "Search cancelled", "playlists": []})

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
        # yt-dlp has no 'ytmsearch' pseudo-URL (only 'ytsearch', which is videos-only);
        # the YouTube search page filtered to playlists is the supported extractor.
        search_expr = (
            "https://www.youtube.com/results?"
            f"search_query={urllib.parse.quote_plus(clean_query)}&sp=EgIQAw%253D%253D"
        )
        with YoutubeDL(opts) as ydl:
            _install_cancellation_guard(ydl, cancel_check)
            if _is_cancelled(cancel_check):
                return json.dumps({"ok": False, "error_code": "cancelled", "error_message": "Search cancelled", "playlists": []})
            result = ydl.extract_info(search_expr, download=False)
            entries = (result or {}).get("entries") or []
            playlists: list[dict] = []
            seen: set[str] = set()
            for entry in entries:
                if _is_cancelled(cancel_check):
                    return json.dumps({"ok": False, "error_code": "cancelled", "error_message": "Search cancelled", "playlists": []})
                if not isinstance(entry, dict):
                    continue
                raw_id = str(entry.get("id") or "").strip()
                if not raw_id:
                    continue
                # Browse IDs come prefixed with VL; the shareable list ID drops it.
                playlist_id = raw_id[2:] if raw_id.startswith("VL") and len(raw_id) > 2 else raw_id
                is_playlist_entry = (
                    entry.get("_type") in ("playlist", "multi_video")
                    or playlist_id.startswith(("PL", "OLAK", "UU"))
                )
                if not is_playlist_entry or playlist_id in seen:
                    continue
                title = str(entry.get("title") or "").strip()
                if not title:
                    continue
                seen.add(playlist_id)
                try:
                    track_count = int(entry.get("playlist_count") or entry.get("entry_count") or 0)
                except (TypeError, ValueError):
                    track_count = 0
                playlists.append({
                    "playlist_id": playlist_id,
                    "title": title,
                    "channel": str(entry.get("channel") or entry.get("uploader") or "").strip(),
                    "track_count": track_count,
                    "thumbnail_url": _pick_best_thumbnail(entry),
                    "webpage_url": f"https://music.youtube.com/playlist?list={playlist_id}",
                })
            return json.dumps({"ok": True, "playlists": playlists[:bounded_limit]})
    except _CancelledDownloadError:
        return json.dumps({"ok": False, "error_code": "cancelled", "error_message": "Search cancelled", "playlists": []})
    except Exception as exc:
        if _is_cancelled(cancel_check):
            return json.dumps({"ok": False, "error_code": "cancelled", "error_message": "Search cancelled", "playlists": []})
        err_text = " | ".join(logger.errors) or str(exc)
        return json.dumps({
            "ok": False,
            "error_code": _classify_error_code(err_text),
            "error_message": _sanitize_error_text(err_text),
            "playlists": [],
        })
    finally:
        _CANCEL_TLS.cancel_check = None


def search_albums(query: str, limit: int = 20, cancel_check=None) -> str:
    """Searches YouTube (Music) for albums matching a query - no link needed.

    On YouTube an album is simply a playlist (auto-generated OLAK5uy_ ids, usually
    owned by an artist's "- Topic" channel), so this reuses the playlist-filtered
    search page and keeps only album-shaped entries. If that page yields none it
    retries the album-filtered results page directly.
    """
    clean_query = (query or "").strip()
    if not clean_query:
        return json.dumps({"ok": True, "albums": []})
    if _is_cancelled(cancel_check):
        return json.dumps({"ok": False, "error_code": "cancelled", "error_message": "Search cancelled", "albums": []})

    _ensure_certifi_bundle()
    logger = _SilentLogger()
    bounded_limit = max(1, min(int(limit), 30))
    quoted = urllib.parse.quote_plus(clean_query)

    def _collect(entries, albums_only: bool) -> list[dict]:
        albums: list[dict] = []
        seen: set[str] = set()
        for entry in entries:
            if not isinstance(entry, dict):
                continue
            raw_id = str(entry.get("id") or "").strip()
            if not raw_id:
                continue
            album_id = raw_id[2:] if raw_id.startswith("VL") and len(raw_id) > 2 else raw_id
            channel = str(entry.get("channel") or entry.get("uploader") or "").strip()
            is_topic = channel.endswith("- Topic")
            is_playlist = entry.get("_type") in ("playlist", "multi_video") or album_id.startswith(("PL", "OLAK", "UU"))
            is_album = album_id.startswith("OLAK5uy_") or is_topic
            if not is_playlist or album_id in seen:
                continue
            if albums_only and not is_album:
                continue
            title = str(entry.get("title") or "").strip()
            if not title:
                continue
            seen.add(album_id)
            try:
                track_count = int(entry.get("playlist_count") or entry.get("entry_count") or 0)
            except (TypeError, ValueError):
                track_count = 0
            albums.append({
                "album_id": album_id,
                "title": title,
                "artist": channel[: -len("- Topic")].strip() if is_topic else channel,
                "track_count": track_count,
                "thumbnail_url": _pick_best_thumbnail(entry),
                "webpage_url": f"https://music.youtube.com/playlist?list={album_id}",
            })
        return albums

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
        albums: list[dict] = []
        last_page_error = ""
        # Playlist-filtered page first: it is the shape already proven for playlist search.
        # The album-filtered fallback page accepts any playlist-shaped entry, since there the
        # server already applied the album filter.
        for sp, albums_only in (("EgIQAw%253D%253D", True), ("EgIQBQ%253D%253D", False)):
            if _is_cancelled(cancel_check):
                return json.dumps({"ok": False, "error_code": "cancelled", "error_message": "Search cancelled", "albums": []})
            search_expr = f"https://www.youtube.com/results?search_query={quoted}&sp={sp}"
            try:
                with YoutubeDL(opts) as ydl:
                    _install_cancellation_guard(ydl, cancel_check)
                    result = ydl.extract_info(search_expr, download=False)
            except _CancelledDownloadError:
                raise
            except Exception as page_exc:
                # One filter page failing must not lose the fallback attempt.
                last_page_error = str(page_exc)
                continue
            albums = _collect((result or {}).get("entries") or [], albums_only)
            if albums:
                break
        if not albums and last_page_error:
            err_text = " | ".join(logger.errors) or last_page_error
            return json.dumps({
                "ok": False,
                "error_code": _classify_error_code(err_text),
                "error_message": _sanitize_error_text(err_text),
                "albums": [],
            })
        return json.dumps({"ok": True, "albums": albums[:bounded_limit]})
    except _CancelledDownloadError:
        return json.dumps({"ok": False, "error_code": "cancelled", "error_message": "Search cancelled", "albums": []})
    except Exception as exc:
        if _is_cancelled(cancel_check):
            return json.dumps({"ok": False, "error_code": "cancelled", "error_message": "Search cancelled", "albums": []})
        err_text = " | ".join(logger.errors) or str(exc)
        return json.dumps({
            "ok": False,
            "error_code": _classify_error_code(err_text),
            "error_message": _sanitize_error_text(err_text),
            "albums": [],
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
    if not _is_http_url(clean_url):
        return json.dumps({"ok": False, "error_code": "invalid_media_url", "error_message": "Only http/https URLs are supported", "tracks": []})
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


def extract_info(
    url: str,
    audio_quality_id: str = "hi_res_96",
    cancel_check=None,
    bypass_cache: bool = False,
    playlist_start: int = 0,
    playlist_limit: int = 0,
) -> str:
    clean_url = (url or "").strip()
    page_start = max(1, int(playlist_start or 1))
    page_limit = max(1, min(int(playlist_limit or 50), 100))
    yt_ver, ejs_ver = _get_runtime_versions()
    if not clean_url:
        return json.dumps({
            "ok": False,
            "error_code": "unknown",
            "error_message": "Empty URL",
            "extractor_version": yt_ver,
            "ejs_version": ejs_ver,
            "client_profile": "",
            "tracks": [],
        })
    if not _is_http_url(clean_url):
        return json.dumps({
            "ok": False,
            "error_code": "invalid_media_url",
            "error_message": "Only http/https URLs are supported",
            "failure_stage": "metadata",
            "http_status": 0,
            "extractor_version": yt_ver,
            "ejs_version": ejs_ver,
            "client_profile": "",
            "tracks": [],
        })
    if _is_cancelled(cancel_check):
        return json.dumps({
            "ok": False,
            "error_code": "cancelled",
            "error_message": "Extraction cancelled",
            "extractor_version": yt_ver,
            "ejs_version": ejs_ver,
            "client_profile": "",
            "tracks": [],
        })

    if bypass_cache:
        _invalidate_extract_cache(clean_url)
    else:
        cached_payload = _get_cached_extract_json(clean_url, audio_quality_id)
        if cached_payload is not None:
            return cached_payload

    _ensure_certifi_bundle()
    is_playlist_url = "/playlist" in clean_url.lower()
    use_multi_client = (not is_playlist_url) and _is_youtube_url(clean_url)
    profiles = _build_youtube_client_profiles() if use_multi_client else [("default", None)]

    _CANCEL_TLS.cancel_check = cancel_check
    last_err_code = "unknown"
    last_err_text = "Unable to extract public metadata from URL"
    last_http_status = 0
    last_profile_name = "default"
    try:
        from yt_dlp import YoutubeDL

        for profile_idx, (profile_name, clients) in enumerate(profiles):
            if _is_cancelled(cancel_check):
                return json.dumps({
                    "ok": False,
                    "error_code": "cancelled",
                    "error_message": "Extraction cancelled",
                    "failure_stage": "metadata",
                    "http_status": 0,
                    "extractor_version": yt_ver,
                    "ejs_version": ejs_ver,
                    "client_profile": profile_name,
                    "tracks": [],
                })

            last_profile_name = profile_name
            attempt_logger = _SilentLogger()
            opts = _base_ydl_opts(attempt_logger)
            if clients is not None:
                opts["extractor_args"] = {"youtube": {"player_client": list(clients)}}
            opts.update({
                "skip_download": True,
                "ignoreerrors": True,
                # For individual watch links that happen to carry ?list=RD..., only resolve single unless explicit playlist URL.
                "noplaylist": ("/playlist" not in clean_url.lower() and "youtube.com/playlist" not in clean_url.lower()),
            })
            if is_playlist_url:
                opts["extract_flat"] = "in_playlist"
                opts["playliststart"] = page_start
                opts["playlistend"] = page_start + page_limit - 1

            info = None
            attempt_exc = ""
            try:
                with YoutubeDL(opts) as ydl:
                    _install_cancellation_guard(ydl, cancel_check)
                    if _is_cancelled(cancel_check):
                        raise _CancelledDownloadError("Extraction cancelled")
                    info = ydl.extract_info(clean_url, download=False)
            except _CancelledDownloadError:
                raise
            except Exception as exc:
                if _is_cancelled(cancel_check):
                    raise _CancelledDownloadError("Extraction cancelled")
                attempt_exc = str(exc)

            if _is_cancelled(cancel_check):
                raise _CancelledDownloadError("Extraction cancelled")

            if isinstance(info, dict):
                if info.get("_type") in ("playlist", "multi_video") and isinstance(info.get("entries"), list):
                    tracks: list[dict] = []
                    for entry in info["entries"]:
                        if _is_cancelled(cancel_check):
                            raise _CancelledDownloadError("Extraction cancelled")
                        if not isinstance(entry, dict):
                            continue
                        item = _serialize_track_info(entry, audio_quality_id, include_formats=False)
                        if item["title"] and (item["video_id"] or item["webpage_url"]):
                            tracks.append(item)
                    total_count = int(info.get("playlist_count") or info.get("n_entries") or 0)
                    has_more = (
                        (page_start - 1 + len(tracks)) < total_count
                        if total_count > 0
                        else len(tracks) >= page_limit
                    )
                    playlist_meta = {
                        "is_playlist": True,
                        "playlist_id": str(info.get("id") or ""),
                        "playlist_title": str(info.get("title") or ""),
                        "playlist_channel": str(info.get("channel") or info.get("uploader") or ""),
                        "playlist_description": str(info.get("description") or ""),
                        "playlist_thumbnail": _pick_best_thumbnail(info),
                        "playlist_track_count": total_count,
                        "playlist_modified_epoch_seconds": _playlist_modified_epoch_seconds(info),
                        "playlist_page_start": page_start,
                        "playlist_page_size": len(tracks),
                        "playlist_has_more": has_more,
                    }
                    if tracks:
                        return json.dumps({
                            "ok": True,
                            **playlist_meta,
                            "playlist_empty": False,
                            "extractor_version": yt_ver,
                            "ejs_version": ejs_ver,
                            "client_profile": profile_name,
                            "tracks": tracks,
                        })
                    if not info["entries"] and not attempt_logger.errors and (info.get("title") or info.get("id")):
                        # Genuinely empty public playlist: succeed with an explicit empty flag so
                        # the UI can say "empty" instead of pretending a failed extraction was empty.
                        return json.dumps({
                            "ok": True,
                            **playlist_meta,
                            "playlist_empty": True,
                            "extractor_version": yt_ver,
                            "ejs_version": ejs_ver,
                            "client_profile": profile_name,
                            "tracks": [],
                        })
                    err_text = " | ".join(attempt_logger.errors) or "Playlist contains no accessible tracks"
                    return json.dumps({
                        "ok": False,
                        "error_code": _classify_error_code(err_text),
                        "error_message": _sanitize_error_text(err_text),
                        "failure_stage": "metadata",
                        "http_status": _extract_http_status(err_text),
                        "extractor_version": yt_ver,
                        "ejs_version": ejs_ver,
                        "client_profile": profile_name,
                        "tracks": [],
                    })

                if info.get("is_live") or info.get("live_status") == "is_live":
                    return json.dumps({
                        "ok": False,
                        "error_code": "live_unsupported",
                        "error_message": "Live streams are not supported for full-length extraction",
                        "failure_stage": "metadata",
                        "http_status": 0,
                        "extractor_version": yt_ver,
                        "ejs_version": ejs_ver,
                        "client_profile": profile_name,
                        "tracks": [],
                    })

                track = _serialize_track_info(info, audio_quality_id, include_formats=True)
                if track["formats"]:
                    payload = json.dumps({
                        "ok": True,
                        "is_playlist": False,
                        "extractor_version": yt_ver,
                        "ejs_version": ejs_ver,
                        "client_profile": profile_name,
                        "tracks": [track],
                    })
                    _put_cached_extract_json(clean_url, audio_quality_id, payload)
                    return payload

            raw_err = " | ".join(attempt_logger.errors) or attempt_exc or "No accessible non-DRM audio formats found"
            last_err_code = _classify_error_code(raw_err)
            last_err_text = _sanitize_error_text(raw_err)
            last_http_status = _extract_http_status(raw_err)

            # Stop immediately on permanent/non-client-recoverable errors or HTTP 429 rate limits.
            if last_err_code in (
                "cancelled",
                "insufficient_storage",
                "http_404",
                "http_429",
                "private_unavailable",
                "auth_required",
                "age_restricted",
                "geo_restricted",
                "drm_protected",
                "live_unsupported",
                "dns_failure",
            ):
                break

            # Only try alternate YouTube client profiles when the error is client/session/format recoverable.
            if last_err_code not in (
                "client_reload_required",
                "http_403",
                "http_5xx",
                "po_token_required",
                "unsupported_format",
                "invalid_media_url",
                "js_challenge_failed",
                "unknown",
            ):
                break

            if profile_idx + 1 >= len(profiles):
                break

        _invalidate_extract_cache(clean_url)
        return json.dumps({
            "ok": False,
            "error_code": last_err_code,
            "error_message": last_err_text,
            "failure_stage": "metadata",
            "http_status": last_http_status,
            "extractor_version": yt_ver,
            "ejs_version": ejs_ver,
            "client_profile": last_profile_name,
            "tracks": [],
        })
    except _CancelledDownloadError:
        return json.dumps({
            "ok": False,
            "error_code": "cancelled",
            "error_message": "Extraction cancelled",
            "failure_stage": "metadata",
            "http_status": 0,
            "extractor_version": yt_ver,
            "ejs_version": ejs_ver,
            "client_profile": last_profile_name,
            "tracks": [],
        })
    except Exception as exc:
        if _is_cancelled(cancel_check):
            return json.dumps({
                "ok": False,
                "error_code": "cancelled",
                "error_message": "Extraction cancelled",
                "failure_stage": "metadata",
                "http_status": 0,
                "extractor_version": yt_ver,
                "ejs_version": ejs_ver,
                "client_profile": last_profile_name,
                "tracks": [],
            })
        err_text = str(exc)
        return json.dumps({
            "ok": False,
            "error_code": _classify_error_code(err_text),
            "error_message": _sanitize_error_text(err_text),
            "failure_stage": "metadata",
            "http_status": _extract_http_status(err_text),
            "extractor_version": yt_ver,
            "ejs_version": ejs_ver,
            "client_profile": last_profile_name,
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
    if not _is_http_url(clean_url):
        return json.dumps({"ok": False, "error_code": "invalid_media_url", "error_message": "Only http/https source URLs are supported"})
    if _is_cancelled(cancel_check):
        return json.dumps({"ok": False, "error_code": "cancelled", "error_message": "Download cancelled"})

    os.makedirs(output_dir, exist_ok=True)
    _cleanup_stem_artifacts(output_dir, file_stem)
    _ensure_certifi_bundle()
    logger = _SilentLogger()

    last_reported = {"bytes": -1, "ts": 0.0}
    # Hard ceiling until extraction reveals the duration; then tightened to estimate x3.
    size_cap = {"limit": _MAX_DOWNLOAD_BYTES}

    def _progress_hook(status_dict: dict) -> None:
        if _is_cancelled(cancel_check):
            raise _CancelledDownloadError("Download cancelled by user")
        if int(status_dict.get("downloaded_bytes") or 0) > size_cap["limit"]:
            raise _DownloadTooLargeError("Download exceeded maximum allowed file size")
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

    # Bounded credential-free YouTube client + format fallback profiles.
    # Profile 0 uses yt-dlp's maintained default client strategy (no stale hardcoded clients);
    # alternate profiles only run on recoverable session/reload/403/5xx/format errors.
    primary_format = _build_format_selector(audio_quality_id, preferred_ext)
    alt_format = "bestaudio[acodec*=opus]/bestaudio[ext=webm]/bestaudio[ext=m4a]/bestaudio/best"
    yt_ver, ejs_ver = _get_runtime_versions()
    if _is_youtube_url(clean_url):
        client_profiles = _build_youtube_client_profiles()
        format_ladder = [primary_format, alt_format, "bestaudio/best"]
        recovery_profiles = [
            (profile_name, clients, format_ladder[min(idx, len(format_ladder) - 1)])
            for idx, (profile_name, clients) in enumerate(client_profiles)
        ]
    else:
        recovery_profiles = [
            ("default", None, primary_format),
            ("default_fallback", None, "bestaudio/best"),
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
    last_profile_name = "default"
    failed_media_urls: set[str] = set()
    http_404_download_retries = 0
    transient_net_retries = 0
    try:
        from yt_dlp import YoutubeDL

        for profile_idx, (profile_name, clients, format_selector) in enumerate(recovery_profiles):
            if _is_cancelled(cancel_check):
                raise _CancelledDownloadError("Download cancelled by user")
            if profile_idx > 0:
                _cleanup_stem_artifacts(output_dir, file_stem)
                # Bounded exponential backoff between fresh client-profile re-extractions (200ms, 400ms)
                _sleep_cancellable(0.20 * (2 ** (profile_idx - 1)))

            last_profile_name = profile_name
            attempt_logger = _SilentLogger()
            opts = _base_ydl_opts(attempt_logger)
            if clients is not None:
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
                "max_filesize": _MAX_DOWNLOAD_BYTES,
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
                    # Tighten the cap from the extracted duration (estimate x3, hard ceiling
                    # applies when duration is unknown) for both max_filesize and the hook.
                    size_cap["limit"] = _download_size_cap(
                        extracted.get("duration") if isinstance(extracted, dict) else None
                    )
                    try:
                        ydl.params["max_filesize"] = size_cap["limit"]
                    except Exception:
                        pass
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
            except _DownloadTooLargeError:
                raise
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
                    "extractor_version": yt_ver,
                    "ejs_version": ejs_ver,
                    "client_profile": profile_name,
                })

            _cleanup_stem_artifacts(output_dir, file_stem)
            raw_err = attempt_exc_text or " | ".join(attempt_logger.errors) or "Downloaded audio file missing or empty"
            last_err_code = _classify_error_code(raw_err)
            last_err_text = _sanitize_error_text(raw_err)
            last_failure_stage = attempt_stage
            last_http_status = _extract_http_status(raw_err)

            # Respect rate limits immediately without hammering the provider.
            if last_err_code == "http_429":
                break

            # Canonical video unavailable / 404 / permanent restrictions during metadata extraction -> stop retrying this video immediately.
            if attempt_stage == "metadata" and last_err_code in (
                "http_404",
                "private_unavailable",
                "auth_required",
                "age_restricted",
                "geo_restricted",
                "drm_protected",
                "live_unsupported",
                "cancelled",
                "insufficient_storage",
                "dns_failure",
            ):
                break

            # On download-stage CDN 404, allow at most ONE fresh profile extraction before failing over to alternate candidates/providers.
            if last_err_code == "http_404":
                if attempt_stage != "download" or http_404_download_retries >= 1:
                    break
                http_404_download_retries += 1
                continue

            # Allow at most ONE alternate client profile try on transient CDN network/timeout/5xx failures.
            if last_err_code in ("connection_timeout", "network_error", "http_5xx"):
                if transient_net_retries >= 1:
                    break
                transient_net_retries += 1
                continue

            # Continue to alternate YouTube client/format profiles on recoverable session/reload/PO-token/403/format errors.
            if last_err_code not in (
                "client_reload_required",
                "po_token_required",
                "http_403",
                "unsupported_format",
                "invalid_media_url",
                "js_challenge_failed",
            ):
                break

        _invalidate_extract_cache(clean_url)
        return json.dumps({
            "ok": False,
            "error_code": last_err_code,
            "error_message": last_err_text or "Unable to download audio stream",
            "failure_stage": last_failure_stage,
            "http_status": last_http_status,
            "extractor_version": yt_ver,
            "ejs_version": ejs_ver,
            "client_profile": last_profile_name,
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
            "extractor_version": yt_ver,
            "ejs_version": ejs_ver,
            "client_profile": last_profile_name,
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
                "extractor_version": yt_ver,
                "ejs_version": ejs_ver,
                "client_profile": last_profile_name,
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
            "extractor_version": yt_ver,
            "ejs_version": ejs_ver,
            "client_profile": last_profile_name,
            "failed_urls": sorted(failed_media_urls),
        })
    finally:
        _CANCEL_TLS.cancel_check = None
