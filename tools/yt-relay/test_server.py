#!/usr/bin/env python3
"""Smoke test: fake yt-dlp shim + real HTTP assertions. Run: python3 test_server.py"""

import json
import os
import stat
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.request

PORT = 18765
BASE = f"http://127.0.0.1:{PORT}"
TOKEN = "test-token-123"

SHIM = r'''#!/usr/bin/env python3
import json, sys
args = sys.argv[1:]
if "--version" in args:
    print("2026.12.6"); sys.exit(0)
joined = " ".join(args)
if "ytsearch" in joined:
    print(json.dumps({"id": "abc123XYZ09", "title": "lofi beats to relax",
                      "uploader": "Chillhop Music - Topic", "channel": "Chillhop Music - Topic",
                      "duration": 184, "thumbnail": "https://i.ytimg.com/vi/abc123XYZ09/maxresdefault.jpg",
                      "view_count": 42000}))
    print(json.dumps({"id": "def456UVW78", "title": "second track",
                      "uploader": "Someone Else", "duration": 200,
                      "thumbnail": "https://i.ytimg.com/vi/def456UVW78/hqdefault.jpg"}))
else:
    print(json.dumps({
        "id": "abc123XYZ09",
        "title": "lofi beats to relax",
        "uploader": "Chillhop Music - Topic",
        "channel": "Chillhop Music",
        "duration": 184,
        "thumbnail": "https://i.ytimg.com/vi/abc123XYZ09/maxresdefault.jpg",
        "view_count": 42000,
        "formats": [
            {"format_id": "18", "ext": "mp4", "acodec": "mp4a.40.2", "vcodec": "avc1",
             "abr": 96, "tbr": 300, "asr": 44100, "filesize": 9000000,
             "url": "https://rr.example.com/videoplayback?itag=18",
             "http_headers": {"User-Agent": "UA"}},
            {"format_id": "140", "ext": "m4a", "acodec": "mp4a.40.2", "vcodec": "none",
             "abr": 129, "tbr": 129, "asr": 44100, "filesize": 3000000,
             "url": "https://rr.example.com/videoplayback?itag=140",
             "http_headers": {"User-Agent": "UA"}},
            {"format_id": "251", "ext": "webm", "acodec": "opus", "vcodec": "none",
             "abr": 160, "tbr": 160, "asr": 48000, "filesize": 3500000,
             "url": "https://rr.example.com/videoplayback?itag=251",
             "http_headers": {"User-Agent": "UA"}},
            {"format_id": "139", "ext": "m4a", "acodec": "mp4a.40.5", "vcodec": "none",
             "abr": 48, "tbr": 48, "asr": 22050,
             "url": "https://rr.example.com/videoplayback?itag=139"},
        ],
    }))
'''


def get(path, auth=True):
    req = urllib.request.Request(BASE + path)
    if auth:
        req.add_header("Authorization", f"Bearer {TOKEN}")
    try:
        with urllib.request.urlopen(req, timeout=10) as r:
            return r.status, json.loads(r.read())
    except urllib.error.HTTPError as e:
        return e.code, json.loads(e.read())


def check(cond, label):
    print(("PASS " if cond else "FAIL ") + label)
    if not cond:
        raise SystemExit(1)


def main():
    tmp = tempfile.mkdtemp(prefix="yt-relay-test-")
    shim = os.path.join(tmp, "yt-dlp")
    with open(shim, "w") as f:
        f.write(SHIM)
    os.chmod(shim, os.stat(shim).st_mode | stat.S_IEXEC)

    env = dict(os.environ, RELAY_TOKEN=TOKEN, RELAY_PORT=str(PORT),
               RELAY_HOST="127.0.0.1", YTDLP_BIN=shim)
    server = subprocess.Popen(
        [sys.executable, os.path.join(os.path.dirname(__file__), "server.py")],
        env=env, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
    try:
        for _ in range(50):
            try:
                code, body = get("/health", auth=False)
                break
            except Exception:
                time.sleep(0.2)
        else:
            raise SystemExit("server did not start: " + (server.stdout.read() if server.stdout else ""))

        check(code == 200 and body["ok"] and body["yt_dlp"] == "2026.12.6", "health + version")

        code, _ = get("/search?q=lofi", auth=False)
        check(code == 401, "unauthorized search rejected")

        code, body = get("/search?q=lofi%20beats&limit=18")
        tracks = body.get("tracks", [])
        check(code == 200 and body["ok"] and len(tracks) == 2, "search returns 2 tracks")
        check(tracks[0]["video_id"] == "abc123XYZ09", "search video_id mapped")
        check(tracks[0]["artist"] == "Chillhop Music", "search artist strips ' - Topic'")
        check(tracks[0]["duration_seconds"] == 184, "search duration mapped")
        check("formats" not in tracks[0], "search tracks carry no formats (flat)")

        code, body = get("/extract?url=https%3A%2F%2Fwww.youtube.com%2Fwatch%3Fv%3Dabc123XYZ09")
        formats = body.get("tracks", [{}])[0].get("formats", [])
        check(code == 200 and body["ok"] and len(formats) == 4, "extract returns all formats")
        check(formats[0]["url"].endswith("itag=251") and formats[0]["is_audio_only"],
              "best audio-only (160k opus) first")
        check(formats[0]["abr_kbps"] == 160 and formats[0]["http_headers"].get("User-Agent") == "UA",
              "abr + http_headers mapped")
        check(formats[2]["abr_kbps"] == 48 and not formats[-1]["is_audio_only"],
              "audio-only group first (abr desc), muxed format last")

        code, body = get("/extract?url=https%3A%2F%2Fwww.youtube.com%2Fplaylist%3Flist%3DPL123")
        check(code == 400 and not body["ok"], "playlist-only URL rejected (client handles locally)")

        code, body = get("/extract?url=https%3A%2F%2Fexample.com%2Fwatch%3Fv%3Dabc123XYZ09")
        check(code == 400, "non-YouTube host rejected")
        print("ALL PASS")
    finally:
        server.terminate()
        try:
            server.wait(timeout=5)
        except Exception:
            server.kill()


if __name__ == "__main__":
    main()
