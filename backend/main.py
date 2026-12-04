import asyncio
import os
import re
import time
from typing import Any, Dict, List, Optional, Tuple
from urllib.parse import urlparse

import httpx
import yt_dlp
from fastapi import FastAPI, HTTPException, Query, Request
from fastapi.middleware.cors import CORSMiddleware
from fastapi.responses import Response, StreamingResponse

app = FastAPI(
    title="TabTube Proxy Backend",
    description="Lightweight YouTube search, H.264 stream proxy, and thumbnail proxy for Android 4.1.2 (Galaxy Tab 2).",
    version="1.0.0",
)

app.add_middleware(
    CORSMiddleware,
    allow_origins=["*"],
    allow_credentials=False,
    allow_methods=["GET", "HEAD", "OPTIONS"],
    allow_headers=["*"],
)

VIDEO_ID_PATTERN = re.compile(r"^[A-Za-z0-9_-]{6,20}$")
ALLOWED_THUMB_HOSTS = {
    "i.ytimg.com",
    "i1.ytimg.com",
    "i2.ytimg.com",
    "i3.ytimg.com",
    "i4.ytimg.com",
    "img.youtube.com",
    "yt3.ggpht.com",
    "yt3.googleusercontent.com",
}

# In-memory TTL cache for resolved stream URLs so VideoView Range seeking is fast.
STREAM_CACHE_TTL_SECONDS = 900  # 15 minutes
_stream_cache: Dict[str, Tuple[float, str, Dict[str, str]]] = {}

# Shared async HTTP client for connection pooling.
http_client: Optional[httpx.AsyncClient] = None


@app.on_event("startup")
async def startup_event() -> None:
    global http_client
    http_client = httpx.AsyncClient(
        follow_redirects=True,
        timeout=httpx.Timeout(connect=15.0, read=60.0, write=30.0, pool=15.0),
        limits=httpx.Limits(max_keepalive_connections=20, max_connections=50),
    )


@app.on_event("shutdown")
async def shutdown_event() -> None:
    global http_client
    if http_client is not None:
        await http_client.aclose()
        http_client = None


def _format_duration(seconds: Any) -> str:
    if seconds is None:
        return "LIVE"
    try:
        total = int(float(seconds))
    except (ValueError, TypeError):
        return ""
    if total <= 0:
        return "LIVE"
    hours, rem = divmod(total, 3600)
    minutes, secs = divmod(rem, 60)
    if hours > 0:
        return f"{hours}:{minutes:02d}:{secs:02d}"
    return f"{minutes}:{secs:02d}"


def _extract_search_sync(query: str) -> List[Dict[str, str]]:
    ydl_opts = {
        "quiet": True,
        "no_warnings": True,
        "extract_flat": "in_playlist",
        "skip_download": True,
        "noplaylist": True,
        "socket_timeout": 15,
    }
    results: List[Dict[str, str]] = []
    with yt_dlp.YoutubeDL(ydl_opts) as ydl:
        info = ydl.extract_info(f"ytsearch15:{query}", download=False)
        entries = info.get("entries") or [] if isinstance(info, dict) else []
        for entry in entries:
            if not isinstance(entry, dict):
                continue
            vid = entry.get("id")
            if not vid or not VIDEO_ID_PATTERN.match(str(vid)):
                continue
            title = str(entry.get("title") or "Untitled").strip()
            channel = str(
                entry.get("channel")
                or entry.get("uploader")
                or entry.get("uploader_id")
                or "YouTube"
            ).strip()
            duration = _format_duration(entry.get("duration"))
            thumbnail = f"https://i.ytimg.com/vi/{vid}/mqdefault.jpg"
            results.append(
                {
                    "id": str(vid),
                    "title": title,
                    "channel": channel,
                    "duration": duration,
                    "thumbnail": thumbnail,
                }
            )
            if len(results) >= 15:
                break
    return results


def _get_cookies_file() -> Optional[str]:
    cookies_raw = os.environ.get("YOUTUBE_COOKIES", "").strip()
    if not cookies_raw:
        return None
    cookie_path = "/tmp/youtube_cookies.txt"
    with open(cookie_path, "w", encoding="utf-8") as f:
        f.write(cookies_raw)
    return cookie_path


def _extract_stream_sync(video_id: str) -> Tuple[str, Dict[str, str]]:
    ydl_opts: Dict[str, Any] = {
        "quiet": True,
        "no_warnings": True,
        "format": "best[ext=mp4][vcodec^=avc1][height<=480]/18",
        "noplaylist": True,
        "skip_download": True,
        "socket_timeout": 15,
        "source_address": "0.0.0.0",
        "extractor_args": {
            "youtube": {
                "player_client": ["tv", "android_vr", "mweb", "ios", "web"],
            }
        },
    }
    cookie_path = _get_cookies_file()
    if cookie_path:
        ydl_opts["cookiefile"] = cookie_path
    url = f"https://www.youtube.com/watch?v={video_id}"
    with yt_dlp.YoutubeDL(ydl_opts) as ydl:
        info = ydl.extract_info(url, download=False)
        if not isinstance(info, dict):
            raise RuntimeError("Failed to extract video metadata")

        direct_url = info.get("url")
        raw_headers = info.get("http_headers") or {}

        if not direct_url:
            formats = info.get("formats") or []
            for fmt in reversed(formats):
                if (
                    fmt.get("ext") == "mp4"
                    and fmt.get("acodec") not in (None, "none")
                    and fmt.get("vcodec") not in (None, "none")
                    and fmt.get("url")
                ):
                    direct_url = fmt["url"]
                    raw_headers = fmt.get("http_headers") or raw_headers
                    break

        if not direct_url:
            raise RuntimeError("No compatible H.264 + AAC progressive MP4 stream found")

        headers: Dict[str, str] = {}
        for key, value in raw_headers.items():
            if isinstance(key, str) and isinstance(value, str):
                headers[key] = value
        if "User-Agent" not in headers:
            headers["User-Agent"] = (
                "Mozilla/5.0 (Linux; Android 4.1.2; GT-P3110) "
                "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/90.0.4430.210 Safari/537.36"
            )
        return str(direct_url), headers


async def _get_stream_info(video_id: str, force_refresh: bool = False) -> Tuple[str, Dict[str, str]]:
    now = time.time()
    if not force_refresh and video_id in _stream_cache:
        expires_at, cached_url, cached_headers = _stream_cache[video_id]
        if now < expires_at:
            return cached_url, dict(cached_headers)

    direct_url, headers = await asyncio.to_thread(_extract_stream_sync, video_id)
    _stream_cache[video_id] = (now + STREAM_CACHE_TTL_SECONDS, direct_url, headers)

    # Prune expired entries occasionally to keep memory tiny on free-tier hosts.
    if len(_stream_cache) > 100:
        expired_keys = [k for k, (exp, _, _) in _stream_cache.items() if exp <= now]
        for k in expired_keys:
            _stream_cache.pop(k, None)

    return direct_url, dict(headers)


@app.get("/")
@app.get("/health")
async def health() -> Dict[str, str]:
    return {"status": "ok", "service": "TabTube Backend"}


@app.get("/search")
async def search_videos(q: str = Query(..., min_length=1, max_length=200)) -> List[Dict[str, str]]:
    cleaned = q.strip()
    if not cleaned:
        raise HTTPException(status_code=400, detail="Search query cannot be empty")
    try:
        return await asyncio.to_thread(_extract_search_sync, cleaned)
    except Exception as exc:
        raise HTTPException(status_code=502, detail=f"Search failed: {exc}")


@app.get("/shorts")
async def get_shorts(topic: str = Query(default="trending", max_length=120)) -> List[Dict[str, str]]:
    cleaned = topic.strip()
    search_query = "#shorts viral trending" if not cleaned or cleaned.lower() == "for you" else f"#shorts {cleaned}"
    try:
        return await asyncio.to_thread(_extract_search_sync, search_query)
    except Exception as exc:
        raise HTTPException(status_code=502, detail=f"Shorts fetch failed: {exc}")


@app.api_route("/stream", methods=["GET", "HEAD"])
async def proxy_stream(
    request: Request,
    id: str = Query(..., description="YouTube video ID"),
) -> Response:
    if not VIDEO_ID_PATTERN.match(id):
        raise HTTPException(status_code=400, detail="Invalid YouTube video ID")
    if http_client is None:
        raise HTTPException(status_code=503, detail="HTTP client not initialized")

    try:
        direct_url, upstream_headers = await _get_stream_info(id, force_refresh=False)
    except Exception as exc:
        raise HTTPException(status_code=502, detail=f"Stream extraction failed: {exc}")

    range_header = request.headers.get("range")
    if range_header:
        upstream_headers["Range"] = range_header

    method = request.method.upper()

    if method == "HEAD":
        resp = await http_client.head(direct_url, headers=upstream_headers)
        if resp.status_code in (403, 410):
            direct_url, upstream_headers = await _get_stream_info(id, force_refresh=True)
            if range_header:
                upstream_headers["Range"] = range_header
            resp = await http_client.head(direct_url, headers=upstream_headers)

        if resp.status_code >= 400:
            raise HTTPException(status_code=502, detail=f"Upstream returned {resp.status_code}")

        out_headers: Dict[str, str] = {
            "Accept-Ranges": "bytes",
            "Content-Type": resp.headers.get("content-type", "video/mp4"),
        }
        if "content-length" in resp.headers:
            out_headers["Content-Length"] = resp.headers["content-length"]
        if "content-range" in resp.headers:
            out_headers["Content-Range"] = resp.headers["content-range"]
        return Response(status_code=resp.status_code, headers=out_headers)

    upstream_req = http_client.build_request("GET", direct_url, headers=upstream_headers)
    upstream_resp = await http_client.send(upstream_req, stream=True)

    # Retry once with fresh yt-dlp extraction if cached signed googlevideo URL expired.
    if upstream_resp.status_code in (403, 410):
        await upstream_resp.aclose()
        try:
            direct_url, upstream_headers = await _get_stream_info(id, force_refresh=True)
            if range_header:
                upstream_headers["Range"] = range_header
            upstream_req = http_client.build_request("GET", direct_url, headers=upstream_headers)
            upstream_resp = await http_client.send(upstream_req, stream=True)
        except Exception as exc:
            raise HTTPException(status_code=502, detail=f"Stream refresh failed: {exc}")

    if upstream_resp.status_code >= 400:
        status = upstream_resp.status_code
        await upstream_resp.aclose()
        raise HTTPException(status_code=502, detail=f"Upstream stream error: HTTP {status}")

    response_headers: Dict[str, str] = {
        "Accept-Ranges": "bytes",
        "Cache-Control": "no-store",
    }
    content_type = upstream_resp.headers.get("content-type", "video/mp4")
    if "content-length" in upstream_resp.headers:
        response_headers["Content-Length"] = upstream_resp.headers["content-length"]
    if "content-range" in upstream_resp.headers:
        response_headers["Content-Range"] = upstream_resp.headers["content-range"]

    async def byte_generator():
        try:
            async for chunk in upstream_resp.aiter_bytes(chunk_size=65536):
                if chunk:
                    yield chunk
        finally:
            await upstream_resp.aclose()

    return StreamingResponse(
        byte_generator(),
        status_code=upstream_resp.status_code,
        headers=response_headers,
        media_type=content_type,
    )


@app.get("/thumb")
async def proxy_thumbnail(url: str = Query(..., min_length=10, max_length=1024)) -> Response:
    parsed = urlparse(url)
    if parsed.scheme not in ("http", "https"):
        raise HTTPException(status_code=400, detail="Invalid thumbnail URL scheme")
    hostname = (parsed.hostname or "").lower()
    if hostname not in ALLOWED_THUMB_HOSTS:
        raise HTTPException(status_code=403, detail="Thumbnail host not allowed")
    if http_client is None:
        raise HTTPException(status_code=503, detail="HTTP client not initialized")

    try:
        resp = await http_client.get(
            url,
            headers={
                "User-Agent": (
                    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
                    "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
                )
            },
        )
    except Exception as exc:
        raise HTTPException(status_code=502, detail=f"Failed to fetch thumbnail: {exc}")

    if resp.status_code != 200:
        raise HTTPException(status_code=resp.status_code, detail="Thumbnail fetch failed")

    content_type = resp.headers.get("content-type", "image/jpeg")
    return Response(
        content=resp.content,
        media_type=content_type,
        headers={"Cache-Control": "public, max-age=86400"},
    )
