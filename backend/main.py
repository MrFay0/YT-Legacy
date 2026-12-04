import asyncio
import json
import logging
import os
import random
import re
import time
from contextlib import asynccontextmanager
from typing import Any, Dict, List, Optional, Set, Tuple
from urllib.parse import quote_plus, urlparse

import httpx
import yt_dlp
from fastapi import FastAPI, HTTPException, Query, Request
from fastapi.middleware.cors import CORSMiddleware
from fastapi.responses import JSONResponse, Response, StreamingResponse

logging.basicConfig(level=logging.INFO)
logger = logging.getLogger("tabtube")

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

CHROME_UA = (
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
    "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
)

CURATED_INVIDIOUS_INSTANCES = [
    "https://inv.nadeko.net",
    "https://yewtu.be",
    "https://invidious.nerdvpn.de",
    "https://invidious.jing.rocks",
    "https://iv.datura.network",
    "https://invidious.f5.si",
]

CURATED_PIPED_INSTANCES = [
    "https://pipedapi.kavin.rocks",
    "https://pipedapi.adminforge.de",
    "https://pipedapi.leptons.xyz",
    "https://api.piped.private.coffee",
]

# In-memory TTL caches (small footprint for 512 MB free-tier hosts).
STREAM_CACHE_TTL_SECONDS = 900  # 15 minutes
_stream_cache: Dict[str, Tuple[float, str, Dict[str, str]]] = {}

_cached_visitor_data: Optional[str] = None
_visitor_data_fetched_at: float = 0.0

_cached_invidious: List[str] = []
_invidious_fetched_at: float = 0.0

http_client: Optional[httpx.AsyncClient] = None


def _build_http_client() -> httpx.AsyncClient:
    return httpx.AsyncClient(
        follow_redirects=True,
        timeout=httpx.Timeout(connect=12.0, read=45.0, write=30.0, pool=15.0),
        limits=httpx.Limits(max_keepalive_connections=20, max_connections=50),
    )


async def _get_client() -> httpx.AsyncClient:
    global http_client
    if http_client is None or http_client.is_closed:
        http_client = _build_http_client()
    return http_client


@asynccontextmanager
async def lifespan(_app: FastAPI):
    global http_client
    http_client = _build_http_client()
    try:
        yield
    finally:
        if http_client is not None and not http_client.is_closed:
            await http_client.aclose()
        http_client = None


app = FastAPI(
    title="TabTube Proxy Backend",
    description="Lightweight YouTube search, Shorts, H.264 stream proxy, and thumbnail proxy for Android 4.1.2 (Galaxy Tab 2).",
    version="2.0.0",
    lifespan=lifespan,
)

app.add_middleware(
    CORSMiddleware,
    allow_origins=["*"],
    allow_credentials=False,
    allow_methods=["GET", "HEAD", "OPTIONS"],
    allow_headers=["*"],
)


@app.exception_handler(Exception)
async def unhandled_exception_handler(_request: Request, exc: Exception) -> JSONResponse:
    logger.exception("Unhandled error in TabTube backend: %s", exc)
    return JSONResponse(
        status_code=500,
        content={"detail": f"Internal error: {type(exc).__name__}: {exc}"},
    )


# ---------------------------------------------------------------------------
# Formatting & JSON Parsing Helpers
# ---------------------------------------------------------------------------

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


def _is_short_duration(duration: str) -> bool:
    parts = duration.strip().split(":")
    if len(parts) != 2:
        return False
    try:
        mins = int(parts[0])
        secs = int(parts[1])
    except ValueError:
        return False
    total = mins * 60 + secs
    return 1 <= total <= 65


def _extract_text(obj: Any) -> str:
    if not isinstance(obj, dict):
        return ""
    simple = obj.get("simpleText")
    if isinstance(simple, str) and simple.strip():
        return simple.strip()
    runs = obj.get("runs")
    if isinstance(runs, list):
        parts = [str(r.get("text", "")) for r in runs if isinstance(r, dict)]
        return "".join(parts).strip()
    return ""


def _extract_yt_initial_data(html: str) -> Optional[Dict[str, Any]]:
    markers = (
        "var ytInitialData = ",
        'window["ytInitialData"] = ',
        "ytInitialData = ",
    )
    decoder = json.JSONDecoder()
    for marker in markers:
        idx = html.find(marker)
        if idx < 0:
            continue
        brace_idx = html.find("{", idx + len(marker))
        if brace_idx < 0:
            continue
        try:
            parsed, _ = decoder.raw_decode(html, brace_idx)
            if isinstance(parsed, dict):
                return parsed
        except Exception:
            continue
    return None


def _collect_video_renderers(
    node: Any,
    out: List[Dict[str, str]],
    seen: Set[str],
    max_items: int = 25,
) -> None:
    if len(out) >= max_items or node is None:
        return
    if isinstance(node, dict):
        renderer = node.get("videoRenderer")
        if isinstance(renderer, dict):
            vid = str(renderer.get("videoId") or "").strip()
            if VIDEO_ID_PATTERN.match(vid) and vid not in seen:
                seen.add(vid)
                title = _extract_text(renderer.get("title")) or "Untitled"
                channel = (
                    _extract_text(renderer.get("ownerText"))
                    or _extract_text(renderer.get("longBylineText"))
                    or "YouTube"
                )
                duration = _extract_text(renderer.get("lengthText")) or "LIVE"
                out.append(
                    {
                        "id": vid,
                        "title": title,
                        "channel": channel,
                        "duration": duration,
                        "thumbnail": f"https://i.ytimg.com/vi/{vid}/mqdefault.jpg",
                    }
                )
            return
        for val in node.values():
            if len(out) >= max_items:
                break
            _collect_video_renderers(val, out, seen, max_items)
    elif isinstance(node, list):
        for item in node:
            if len(out) >= max_items:
                break
            _collect_video_renderers(item, out, seen, max_items)


def _extract_vertical_thumb(obj: Any, vid: str) -> str:
    if isinstance(obj, dict):
        # shortsLockupViewModel -> thumbnailViewModel -> thumbnailViewModel -> image -> sources
        # reelItemRenderer -> thumbnail -> thumbnails
        candidates: List[str] = []
        thumb = obj.get("thumbnail")
        if isinstance(thumb, dict):
            for key in ("thumbnails", "sources"):
                arr = thumb.get(key)
                if isinstance(arr, list):
                    for entry in arr:
                        if isinstance(entry, dict) and isinstance(entry.get("url"), str):
                            candidates.append(entry["url"])
        tvm = obj.get("thumbnailViewModel")
        if isinstance(tvm, dict):
            inner = tvm.get("thumbnailViewModel") if isinstance(tvm.get("thumbnailViewModel"), dict) else tvm
            img = inner.get("image") if isinstance(inner, dict) else None
            sources = img.get("sources") if isinstance(img, dict) else None
            if isinstance(sources, list):
                for entry in sources:
                    if isinstance(entry, dict) and isinstance(entry.get("url"), str):
                        candidates.append(entry["url"])
        for u in reversed(candidates):
            clean = u.strip()
            if clean.startswith("//"):
                clean = "https:" + clean
            if clean.startswith("https://") and ("ytimg.com" in clean or "ggpht.com" in clean):
                return clean
    return f"https://i.ytimg.com/vi/{vid}/hqdefault.jpg"


def _collect_shorts_renderers(
    node: Any,
    out: List[Dict[str, str]],
    seen: Set[str],
    max_items: int = 25,
) -> None:
    if len(out) >= max_items or node is None:
        return
    if isinstance(node, dict):
        reel = node.get("reelItemRenderer")
        if isinstance(reel, dict):
            vid = str(reel.get("videoId") or "").strip()
            if VIDEO_ID_PATTERN.match(vid) and vid not in seen:
                seen.add(vid)
                title = _extract_text(reel.get("headline")) or "YouTube Short"
                out.append(
                    {
                        "id": vid,
                        "title": title,
                        "channel": "YouTube Shorts",
                        "duration": "SHORTS",
                        "thumbnail": _extract_vertical_thumb(reel, vid),
                    }
                )
            return

        lockup = node.get("shortsLockupViewModel")
        if isinstance(lockup, dict):
            on_tap = lockup.get("onTap") or {}
            cmd = (on_tap.get("innertubeCommand") or {}) if isinstance(on_tap, dict) else {}
            endpoint = (cmd.get("reelWatchEndpoint") or {}) if isinstance(cmd, dict) else {}
            vid = str(endpoint.get("videoId") or "").strip() if isinstance(endpoint, dict) else ""
            if VIDEO_ID_PATTERN.match(vid) and vid not in seen:
                seen.add(vid)
                overlay = lockup.get("overlayMetadata") or {}
                primary = (overlay.get("primaryText") or {}) if isinstance(overlay, dict) else {}
                title = str(
                    (primary.get("content") if isinstance(primary, dict) else None)
                    or lockup.get("accessibilityText")
                    or "YouTube Short"
                ).strip()
                out.append(
                    {
                        "id": vid,
                        "title": title,
                        "channel": "YouTube Shorts",
                        "duration": "SHORTS",
                        "thumbnail": _extract_vertical_thumb(lockup, vid),
                    }
                )
            return

        for val in node.values():
            if len(out) >= max_items:
                break
            _collect_shorts_renderers(val, out, seen, max_items)
    elif isinstance(node, list):
        for item in node:
            if len(out) >= max_items:
                break
            _collect_shorts_renderers(item, out, seen, max_items)


def _parse_search_root(root: Dict[str, Any], is_shorts: bool) -> List[Dict[str, str]]:
    collected: List[Dict[str, str]] = []
    seen: Set[str] = set()
    if is_shorts:
        _collect_shorts_renderers(root, collected, seen, max_items=25)
        if len(collected) < 12:
            all_videos: List[Dict[str, str]] = []
            _collect_video_renderers(root, all_videos, set(), max_items=30)
            for item in all_videos:
                if len(collected) >= 25:
                    break
                if _is_short_duration(item["duration"]) and item["id"] not in seen:
                    seen.add(item["id"])
                    collected.append(
                        {
                            "id": item["id"],
                            "title": item["title"],
                            "channel": item["channel"],
                            "duration": item["duration"],
                            "thumbnail": f"https://i.ytimg.com/vi/{item['id']}/hqdefault.jpg",
                        }
                    )
            if not collected:
                collected = all_videos[:20]
    else:
        _collect_video_renderers(root, collected, seen, max_items=25)
    return collected


# ---------------------------------------------------------------------------
# Invidious & VisitorData Discovery
# ---------------------------------------------------------------------------

async def _get_invidious_instances(client: httpx.AsyncClient) -> List[str]:
    global _cached_invidious, _invidious_fetched_at
    now = time.time()
    if _cached_invidious and (now - _invidious_fetched_at) < 900:
        return _cached_invidious

    discovered: List[str] = []
    try:
        resp = await client.get(
            "https://api.invidious.io/instances.json?sort_by=health",
            headers={"User-Agent": "TabTube-Backend/2.0"},
            timeout=6.0,
        )
        if resp.status_code == 200:
            data = resp.json()
            if isinstance(data, list):
                for entry in data:
                    if not isinstance(entry, list) or len(entry) < 2:
                        continue
                    meta = entry[1]
                    if not isinstance(meta, dict):
                        continue
                    if meta.get("type") == "https" and meta.get("api") is True:
                        uri = str(meta.get("uri") or "").strip().rstrip("/")
                        if uri.startswith("https://"):
                            discovered.append(uri)
    except Exception:
        pass

    combined: List[str] = []
    seen: Set[str] = set()
    for url in discovered + CURATED_INVIDIOUS_INSTANCES:
        if url not in seen:
            seen.add(url)
            combined.append(url)

    _cached_invidious = combined
    _invidious_fetched_at = now
    return combined


async def _fetch_visitor_data(client: httpx.AsyncClient) -> Optional[str]:
    global _cached_visitor_data, _visitor_data_fetched_at
    now = time.time()
    if _cached_visitor_data and (now - _visitor_data_fetched_at) < 1800:
        return _cached_visitor_data

    try:
        resp = await client.get(
            "https://www.youtube.com/sw.js_data",
            headers={"User-Agent": CHROME_UA, "Accept-Language": "en-US,en;q=0.9"},
            timeout=8.0,
        )
        if resp.status_code == 200:
            cleaned = resp.text.lstrip(")]}'").strip()
            for match in re.findall(r'"([A-Za-z0-9_%-]{16,80})"', cleaned):
                if match.startswith("Cgt") or match.startswith("Cg"):
                    _cached_visitor_data = match
                    _visitor_data_fetched_at = now
                    return match
    except Exception:
        pass
    return _cached_visitor_data


# ---------------------------------------------------------------------------
# Fast, Low-RAM Search & Shorts Cascade
# ---------------------------------------------------------------------------

async def _search_via_youtube_html(
    client: httpx.AsyncClient,
    query: str,
    is_shorts: bool,
) -> List[Dict[str, str]]:
    encoded = quote_plus(query)
    if is_shorts:
        url = f"https://www.youtube.com/results?search_query={encoded}&hl=en&gl=US"
    else:
        url = f"https://www.youtube.com/results?search_query={encoded}&sp=EgIQAQ%253D%253D&hl=en&gl=US"

    resp = await client.get(
        url,
        headers={
            "User-Agent": CHROME_UA,
            "Accept-Language": "en-US,en;q=0.9",
            "Cookie": "CONSENT=YES+cb.20210328-17-p0.en+FX+667",
        },
        timeout=12.0,
    )
    if resp.status_code != 200:
        return []
    root = _extract_yt_initial_data(resp.text)
    if not root:
        return []
    return _parse_search_root(root, is_shorts=is_shorts)


async def _search_via_innertube(
    client: httpx.AsyncClient,
    query: str,
    is_shorts: bool,
) -> List[Dict[str, str]]:
    payload: Dict[str, Any] = {
        "context": {
            "client": {
                "clientName": "WEB",
                "clientVersion": "2.20250101.00.00",
                "hl": "en",
                "gl": "US",
            }
        },
        "query": query,
    }
    if not is_shorts:
        payload["params"] = "EgIQAQ%3D%3D"

    resp = await client.post(
        "https://www.youtube.com/youtubei/v1/search?prettyPrint=false",
        json=payload,
        headers={
            "User-Agent": CHROME_UA,
            "Accept-Language": "en-US,en;q=0.9",
            "Origin": "https://www.youtube.com",
            "Referer": "https://www.youtube.com/",
        },
        timeout=12.0,
    )
    if resp.status_code != 200:
        return []
    root = resp.json()
    if not isinstance(root, dict):
        return []
    return _parse_search_root(root, is_shorts=is_shorts)


async def _search_via_invidious(
    client: httpx.AsyncClient,
    query: str,
    is_shorts: bool,
) -> List[Dict[str, str]]:
    instances = await _get_invidious_instances(client)
    encoded = quote_plus(query)
    for base in instances[:5]:
        try:
            resp = await client.get(
                f"{base}/api/v1/search?q={encoded}&type=video",
                headers={"User-Agent": "TabTube-Backend/2.0", "Accept": "application/json"},
                timeout=7.0,
            )
            if resp.status_code != 200:
                continue
            items = resp.json()
            if not isinstance(items, list):
                continue
            results: List[Dict[str, str]] = []
            for entry in items:
                if not isinstance(entry, dict):
                    continue
                vid = str(entry.get("videoId") or "").strip()
                if not VIDEO_ID_PATTERN.match(vid):
                    continue
                length_secs = entry.get("lengthSeconds")
                if is_shorts and isinstance(length_secs, (int, float)) and length_secs > 70:
                    continue
                results.append(
                    {
                        "id": vid,
                        "title": str(entry.get("title") or "Untitled").strip(),
                        "channel": str(entry.get("author") or "YouTube").strip(),
                        "duration": "SHORTS" if is_shorts else _format_duration(length_secs),
                        "thumbnail": f"https://i.ytimg.com/vi/{vid}/{'hqdefault' if is_shorts else 'mqdefault'}.jpg",
                    }
                )
                if len(results) >= 20:
                    break
            if results:
                return results
        except Exception:
            continue
    return []


def _extract_search_ytdlp_sync(query: str) -> List[Dict[str, str]]:
    ydl_opts = {
        "quiet": True,
        "no_warnings": True,
        "extract_flat": "in_playlist",
        "skip_download": True,
        "noplaylist": True,
        "socket_timeout": 12,
        "source_address": "0.0.0.0",
    }
    results: List[Dict[str, str]] = []
    with yt_dlp.YoutubeDL(ydl_opts) as ydl:
        info = ydl.extract_info(f"ytsearch15:{query}", download=False)
        entries = info.get("entries") or [] if isinstance(info, dict) else []
        for entry in entries:
            if not isinstance(entry, dict):
                continue
            vid = str(entry.get("id") or "").strip()
            if not VIDEO_ID_PATTERN.match(vid):
                continue
            title = str(entry.get("title") or "Untitled").strip()
            channel = str(
                entry.get("channel")
                or entry.get("uploader")
                or entry.get("uploader_id")
                or "YouTube"
            ).strip()
            duration = _format_duration(entry.get("duration"))
            results.append(
                {
                    "id": vid,
                    "title": title,
                    "channel": channel,
                    "duration": duration,
                    "thumbnail": f"https://i.ytimg.com/vi/{vid}/mqdefault.jpg",
                }
            )
            if len(results) >= 15:
                break
    return results


async def _search_cascade(query: str, is_shorts: bool) -> List[Dict[str, str]]:
    client = await _get_client()
    errors: List[str] = []

    for label, fn in (
        ("youtube_html", lambda: _search_via_youtube_html(client, query, is_shorts)),
        ("innertube", lambda: _search_via_innertube(client, query, is_shorts)),
        ("invidious", lambda: _search_via_invidious(client, query, is_shorts)),
    ):
        try:
            items = await fn()
            if items:
                return items
        except Exception as exc:
            errors.append(f"{label}: {exc}")

    try:
        items = await asyncio.to_thread(_extract_search_ytdlp_sync, query)
        if items:
            return items
    except Exception as exc:
        errors.append(f"yt_dlp: {exc}")

    if errors:
        logger.warning("All search providers failed for '%s': %s", query, "; ".join(errors))
    return []


# ---------------------------------------------------------------------------
# 3-Tier Anti-Bot Stream Resolution Cascade
# ---------------------------------------------------------------------------

def _get_cookies_file() -> Optional[str]:
    cookies_raw = os.environ.get("YOUTUBE_COOKIES", "").strip()
    if not cookies_raw:
        return None
    cookie_path = "/tmp/youtube_cookies.txt"
    with open(cookie_path, "w", encoding="utf-8") as f:
        f.write(cookies_raw)
    return cookie_path


async def _extract_stream_via_innertube(
    client: httpx.AsyncClient,
    video_id: str,
) -> Optional[Tuple[str, Dict[str, str]]]:
    visitor_data = await _fetch_visitor_data(client)

    client_configs = [
        (
            "ANDROID_VR",
            "1.65.10",
            "28",
            "com.google.android.apps.youtube.vr.oculus/1.65.10 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip",
            {
                "clientName": "ANDROID_VR",
                "clientVersion": "1.65.10",
                "deviceMake": "Oculus",
                "deviceModel": "Quest 3",
                "osName": "Android",
                "osVersion": "12L",
                "androidSdkVersion": 32,
                "hl": "en",
                "gl": "US",
            },
            False,
        ),
        (
            "TVHTML5_SIMPLY_EMBEDDED_PLAYER",
            "2.0",
            "85",
            CHROME_UA,
            {
                "clientName": "TVHTML5_SIMPLY_EMBEDDED_PLAYER",
                "clientVersion": "2.0",
                "hl": "en",
                "gl": "US",
            },
            True,
        ),
        (
            "IOS",
            "20.10.4",
            "5",
            "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)",
            {
                "clientName": "IOS",
                "clientVersion": "20.10.4",
                "deviceMake": "Apple",
                "deviceModel": "iPhone16,2",
                "osName": "iPhone",
                "osVersion": "18.3.2.22D82",
                "hl": "en",
                "gl": "US",
            },
            False,
        ),
        (
            "WEB_EMBEDDED_PLAYER",
            "1.20250101.01.00",
            "56",
            CHROME_UA,
            {
                "clientName": "WEB_EMBEDDED_PLAYER",
                "clientVersion": "1.20250101.01.00",
                "hl": "en",
                "gl": "US",
            },
            True,
        ),
    ]

    for _name, version, client_id, ua, client_obj, is_embed in client_configs:
        try:
            ctx_client = dict(client_obj)
            if visitor_data:
                ctx_client["visitorData"] = visitor_data
            context: Dict[str, Any] = {"client": ctx_client}
            if is_embed:
                context["thirdParty"] = {"embedUrl": "https://www.youtube.com/"}

            headers = {
                "User-Agent": ua,
                "X-YouTube-Client-Name": client_id,
                "X-YouTube-Client-Version": version,
                "Origin": "https://www.youtube.com",
                "Referer": f"https://www.youtube.com/watch?v={video_id}",
                "Accept-Language": "en-US,en;q=0.9",
            }
            if visitor_data:
                headers["X-Goog-Visitor-Id"] = visitor_data

            resp = await client.post(
                "https://www.youtube.com/youtubei/v1/player?prettyPrint=false",
                json={
                    "videoId": video_id,
                    "context": context,
                    "contentCheckOk": True,
                    "racyCheckOk": True,
                },
                headers=headers,
                timeout=10.0,
            )
            if resp.status_code != 200:
                continue
            data = resp.json()
            if data.get("playabilityStatus", {}).get("status") != "OK":
                continue

            formats = data.get("streamingData", {}).get("formats") or []
            best_url: Optional[str] = None
            best_score = -1

            for fmt in formats:
                if not isinstance(fmt, dict):
                    continue
                direct = str(fmt.get("url") or "").strip()
                if not direct.startswith("http"):
                    continue
                mime = str(fmt.get("mimeType") or "").lower()
                if "video/mp4" not in mime:
                    continue
                height = int(fmt.get("height") or 360)
                is_avc = "avc1" in mime
                # Prefer H.264 <= 480p (itag 18 = 360p) for Samsung Galaxy Tab 2 hardware decoder
                score = (1000 if is_avc else 0) + (500 if height <= 480 else 0) + min(height, 480)
                if score > best_score:
                    best_score = score
                    best_url = direct

            if best_url:
                return best_url, {"User-Agent": ua}
        except Exception:
            continue

    return None


def _extract_stream_ytdlp_sync(video_id: str) -> Tuple[str, Dict[str, str]]:
    ydl_opts: Dict[str, Any] = {
        "quiet": True,
        "no_warnings": True,
        "format": "18/best[ext=mp4][vcodec^=avc1][height<=480]/best[ext=mp4][height<=480]/best[ext=mp4]",
        "noplaylist": True,
        "skip_download": True,
        "socket_timeout": 15,
        "source_address": "0.0.0.0",
        "extractor_args": {
            "youtube": {
                "player_client": ["tv", "android_vr", "ios", "mweb", "web"],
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
            headers["User-Agent"] = CHROME_UA
        return str(direct_url), headers


async def _probe_stream_playable(
    client: httpx.AsyncClient,
    url: str,
    headers: Dict[str, str],
) -> bool:
    """Fast 5-second byte-range check so we never hand VideoView a 403/HTML URL."""
    probe_headers = dict(headers)
    probe_headers["Range"] = "bytes=0-1023"
    req = client.build_request("GET", url, headers=probe_headers)
    resp = None
    try:
        resp = await asyncio.wait_for(client.send(req, stream=True), timeout=6.0)
        if resp.status_code not in (200, 206):
            return False
        ctype = (resp.headers.get("content-type") or "").lower()
        if "text/html" in ctype or "application/json" in ctype:
            return False
        return True
    except Exception:
        return False
    finally:
        if resp is not None:
            try:
                await resp.aclose()
            except Exception:
                pass


async def _extract_stream_via_piped(
    client: httpx.AsyncClient,
    video_id: str,
) -> Optional[Tuple[str, Dict[str, str]]]:
    instances = list(CURATED_PIPED_INSTANCES)
    try:
        inst_resp = await client.get(
            "https://piped-instances.kavin.rocks/",
            headers={"User-Agent": "TabTube-Backend/2.2"},
            timeout=4.0,
        )
        if inst_resp.status_code == 200:
            data = inst_resp.json()
            if isinstance(data, list):
                for entry in data:
                    if isinstance(entry, dict):
                        api_url = str(entry.get("api_url") or "").strip().rstrip("/")
                        if api_url.startswith("https://") and api_url not in instances:
                            instances.insert(0, api_url)
    except Exception:
        pass

    for base in instances[:6]:
        try:
            resp = await client.get(
                f"{base}/streams/{video_id}",
                headers={"User-Agent": "TabTube-Backend/2.2", "Accept": "application/json"},
                timeout=5.0,
            )
            if resp.status_code != 200:
                continue
            data = resp.json()
            streams = data.get("videoStreams") or []
            best_url: Optional[str] = None
            best_score = -1

            for item in streams:
                if not isinstance(item, dict):
                    continue
                if item.get("videoOnly", True):
                    continue
                mime = str(item.get("mimeType") or "").lower()
                fmt = str(item.get("format") or "").lower()
                if "mp4" not in mime and "mpeg_4" not in fmt:
                    continue
                raw_url = str(item.get("url") or "").strip()
                if not raw_url.startswith("http"):
                    continue
                height = int(item.get("height") or 360)
                score = (500 if height <= 480 else 0) + min(height, 480)
                if score > best_score:
                    best_score = score
                    best_url = raw_url

            if best_url:
                headers = {"User-Agent": CHROME_UA}
                if await _probe_stream_playable(client, best_url, headers):
                    return best_url, headers
        except Exception:
            continue
    return None


async def _extract_stream_via_invidious(
    client: httpx.AsyncClient,
    video_id: str,
) -> Optional[Tuple[str, Dict[str, str]]]:
    instances = await _get_invidious_instances(client)
    for base in instances[:5]:
        try:
            resp = await client.get(
                f"{base}/api/v1/videos/{video_id}?local=true",
                headers={"User-Agent": "TabTube-Backend/2.1", "Accept": "application/json"},
                timeout=6.0,
            )
            if resp.status_code != 200:
                continue
            data = resp.json()
            streams = data.get("formatStreams") or []
            best_url: Optional[str] = None
            best_score = -1

            for item in streams:
                if not isinstance(item, dict):
                    continue
                if str(item.get("container") or "").lower() != "mp4":
                    continue
                raw_url = str(item.get("url") or "").strip()
                if not raw_url:
                    continue
                if raw_url.startswith("http://") or raw_url.startswith("https://"):
                    full_url = raw_url
                elif raw_url.startswith("/"):
                    full_url = f"{base}{raw_url}"
                else:
                    full_url = f"{base}/{raw_url}"

                if full_url.startswith(base) and "local=true" not in full_url:
                    sep = "&" if "?" in full_url else "?"
                    full_url = f"{full_url}{sep}local=true"

                q_label = str(item.get("qualityLabel") or "360p")
                digits = "".join(ch for ch in q_label if ch.isdigit())
                height = int(digits) if digits else 360
                score = (500 if height <= 480 else 0) + min(height, 480)
                if score > best_score:
                    best_score = score
                    best_url = full_url

            if best_url:
                headers = {"User-Agent": "TabTube-Backend/2.1"}
                if await _probe_stream_playable(client, best_url, headers):
                    return best_url, headers
        except Exception:
            continue
    return None


async def _race_first_stream(
    coros: List[Any],
    deadline_seconds: float = 14.0,
) -> Tuple[Optional[Tuple[str, Dict[str, str]]], List[str]]:
    tasks = [asyncio.create_task(c) for c in coros]
    pending = set(tasks)
    errors: List[str] = []
    start = time.time()

    try:
        while pending:
            remaining = deadline_seconds - (time.time() - start)
            if remaining <= 0:
                errors.append("resolution timed out after 14s")
                break
            done, pending = await asyncio.wait(
                pending,
                timeout=remaining,
                return_when=asyncio.FIRST_COMPLETED,
            )
            if not done:
                errors.append("resolution timed out")
                break
            for task in done:
                try:
                    res = task.result()
                    if isinstance(res, tuple) and len(res) == 2 and res[0]:
                        return res, errors
                except Exception as exc:
                    errors.append(str(exc))
        return None, errors
    finally:
        for t in pending:
            t.cancel()


async def _try_innertube_verified(
    client: httpx.AsyncClient,
    video_id: str,
) -> Optional[Tuple[str, Dict[str, str]]]:
    res = await _extract_stream_via_innertube(client, video_id)
    if res is not None and await _probe_stream_playable(client, res[0], res[1]):
        return res
    return None


async def _try_ytdlp_verified(
    client: httpx.AsyncClient,
    video_id: str,
) -> Optional[Tuple[str, Dict[str, str]]]:
    direct_url, headers = await asyncio.to_thread(_extract_stream_ytdlp_sync, video_id)
    if await _probe_stream_playable(client, direct_url, headers):
        return direct_url, headers
    return None


async def _get_stream_info(video_id: str, force_refresh: bool = False) -> Tuple[str, Dict[str, str]]:
    now = time.time()
    if not force_refresh and video_id in _stream_cache:
        expires_at, cached_url, cached_headers = _stream_cache[video_id]
        if now < expires_at:
            return cached_url, dict(cached_headers)

    client = await _get_client()

    # Race InnerTube, Invidious, Piped, and yt-dlp concurrently; return the FIRST verified playable stream!
    winner, errors = await _race_first_stream(
        [
            _try_innertube_verified(client, video_id),
            _extract_stream_via_invidious(client, video_id),
            _extract_stream_via_piped(client, video_id),
            _try_ytdlp_verified(client, video_id),
        ],
        deadline_seconds=14.0,
    )

    if winner is not None:
        direct_url, headers = winner
        _cache_stream(video_id, now, direct_url, headers)
        return direct_url, dict(headers)

    detail = "; ".join(errors) if errors else "No playable MP4 stream returned by upstream relays"
    raise RuntimeError(f"Could not extract stream: {detail}")


def _cache_stream(video_id: str, now: float, direct_url: str, headers: Dict[str, str]) -> None:
    _stream_cache[video_id] = (now + STREAM_CACHE_TTL_SECONDS, direct_url, headers)
    if len(_stream_cache) > 100:
        expired_keys = [k for k, (exp, _, _) in _stream_cache.items() if exp <= now]
        for k in expired_keys:
            _stream_cache.pop(k, None)


# ---------------------------------------------------------------------------
# HTTP Routes
# ---------------------------------------------------------------------------

PAGE_MODIFIERS = ("latest", "popular", "best", "viral", "new", "highlights", "top", "today", "full", "clips")

HOME_FEED_BUCKETS = (
    "trending videos today",
    "new music videos official",
    "gaming highlights funny moments",
    "tech review smartphones gadgets",
    "comedy skits stand up",
    "science space documentary",
    "official movie trailers",
    "sports highlights top plays",
    "street food cooking recipe",
    "supercars car review",
    "travel vlog 4k cinema",
    "podcast clips interesting",
    "diy engineering build",
    "nature wildlife 4k",
    "viral moments compilation",
    "live concert performance",
    "coding ai tech news",
    "mystery history explained",
)

SHORTS_FOR_YOU_POOL = (
    "#shorts viral today",
    "#shorts funny moments",
    "#shorts satisfying amazing",
    "#shorts tech gadgets",
    "#shorts gaming clips",
    "#shorts animals cute",
    "#shorts food cooking",
    "#shorts sports insane",
    "#shorts movie facts",
    "#shorts science mindblowing",
)


def _expand_query(base: str, page: int) -> str:
    if page <= 0:
        return base
    return f"{base} {PAGE_MODIFIERS[(page - 1) % len(PAGE_MODIFIERS)]}"


async def _fetch_youtube_trending(client: httpx.AsyncClient) -> List[Dict[str, str]]:
    try:
        headers = {
            "User-Agent": CHROME_UA,
            "Accept-Language": "en-US,en;q=0.9",
            "Cookie": "CONSENT=YES+cb.20240101-01-p0.en+FX+999; SOCS=CAI",
        }
        resp = await client.get("https://www.youtube.com/feed/trending", headers=headers, timeout=10.0)
        if resp.status_code != 200:
            return []
        data = _extract_yt_initial_data(resp.text)
        if not data:
            return []
        out: List[Dict[str, str]] = []
        seen: Set[str] = set()
        _collect_video_renderers(data, out, seen, max_items=25)
        return out
    except Exception:
        return []


@app.get("/")
@app.get("/health")
async def health() -> JSONResponse:
    return JSONResponse(content={"status": "ok", "service": "TabTube Backend", "version": "2.2.0"})


@app.get("/diag")
async def diagnostics() -> JSONResponse:
    client = await _get_client()
    report: Dict[str, Any] = {"version": "2.2.0"}
    for name, fn in (
        ("youtube_html", lambda: _search_via_youtube_html(client, "music", False)),
        ("innertube", lambda: _search_via_innertube(client, "music", False)),
        ("invidious", lambda: _search_via_invidious(client, "music", False)),
    ):
        try:
            items = await fn()
            report[name] = {"ok": True, "count": len(items)}
        except Exception as exc:
            report[name] = {"ok": False, "error": f"{type(exc).__name__}: {exc}"}
    return JSONResponse(content=report)


@app.get("/resolve")
async def resolve_stream(id: str = Query(..., description="YouTube video ID")) -> JSONResponse:
    if not VIDEO_ID_PATTERN.match(id):
        return JSONResponse(status_code=400, content={"ok": False, "detail": "Invalid YouTube video ID"})
    try:
        direct_url, _headers = await _get_stream_info(id, force_refresh=False)
        return JSONResponse(
            content={
                "ok": True,
                "id": id,
                "stream_path": f"/stream?id={id}",
                "direct_host": urlparse(direct_url).hostname or "",
            }
        )
    except Exception as exc:
        return JSONResponse(
            status_code=502,
            content={"ok": False, "detail": str(exc)},
        )


@app.get("/feed")
async def get_home_feed(
    page: int = Query(default=0, ge=0, le=50),
    seed: int = Query(default=0),
    interests: str = Query(default="", max_length=400),
) -> JSONResponse:
    """
    Dynamic YouTube Home feed: combines live YouTube Trending with rotated discovery
    buckets and optional user interests so every app open/refresh feels fresh like YouTube.
    """
    effective_seed = seed if seed != 0 else int(time.time() * 1000)
    rng = random.Random(effective_seed + (page * 7919))

    client = await _get_client()
    interest_terms = [t.strip() for t in interests.split(",") if t.strip()][:6]

    chosen_queries: List[str] = []
    if interest_terms:
        picked_interest = rng.choice(interest_terms)
        modifier = rng.choice(PAGE_MODIFIERS)
        chosen_queries.append(f"{picked_interest} {modifier}")

    buckets = list(HOME_FEED_BUCKETS)
    rng.shuffle(buckets)
    needed = 2 if page == 0 else 3
    for q in buckets:
        if len(chosen_queries) >= needed:
            break
        if page > 0:
            chosen_queries.append(f"{q} {rng.choice(PAGE_MODIFIERS)}")
        else:
            chosen_queries.append(q)

    tasks = [_search_cascade(q, is_shorts=False) for q in chosen_queries]
    if page == 0:
        tasks.append(_fetch_youtube_trending(client))

    raw_batches = await asyncio.gather(*tasks, return_exceptions=True)

    merged: List[Dict[str, str]] = []
    seen: Set[str] = set()
    for batch in raw_batches:
        if isinstance(batch, list):
            for item in batch:
                vid = item.get("id")
                if vid and vid not in seen:
                    seen.add(vid)
                    merged.append(item)

    if not merged:
        try:
            merged = await _search_cascade(rng.choice(HOME_FEED_BUCKETS), is_shorts=False)
        except Exception as exc:
            return JSONResponse(
                status_code=502,
                content={"detail": f"Feed error ({type(exc).__name__}): {exc}"},
            )

    rng.shuffle(merged)
    return JSONResponse(content=merged[:24], headers={"Cache-Control": "no-store"})


@app.get("/search")
async def search_videos(
    q: str = Query(..., min_length=1, max_length=200),
    page: int = Query(default=0, ge=0, le=50),
) -> JSONResponse:
    cleaned = q.strip()
    if not cleaned:
        raise HTTPException(status_code=400, detail="Search query cannot be empty")
    try:
        results = await _search_cascade(_expand_query(cleaned, page), is_shorts=False)
        return JSONResponse(content=results)
    except Exception as exc:
        logger.exception("Search route error: %s", exc)
        return JSONResponse(
            status_code=502,
            content={"detail": f"Search error ({type(exc).__name__}): {exc}"},
        )


@app.get("/shorts")
async def get_shorts(
    topic: str = Query(default="For You", max_length=120),
    page: int = Query(default=0, ge=0, le=50),
    seed: int = Query(default=0),
) -> JSONResponse:
    cleaned = topic.strip()
    effective_seed = seed if seed != 0 else int(time.time() * 1000)
    rng = random.Random(effective_seed + (page * 6151))

    if not cleaned or cleaned.lower() == "for you":
        base_query = SHORTS_FOR_YOU_POOL[rng.randrange(len(SHORTS_FOR_YOU_POOL))]
    else:
        base_query = f"#shorts {cleaned}"
        if page > 0 or seed != 0:
            base_query = f"{base_query} {rng.choice(PAGE_MODIFIERS)}"

    try:
        results = await _search_cascade(_expand_query(base_query, page), is_shorts=True)
        rng.shuffle(results)
        return JSONResponse(content=results, headers={"Cache-Control": "no-store"})
    except Exception as exc:
        logger.exception("Shorts route error: %s", exc)
        return JSONResponse(
            status_code=502,
            content={"detail": f"Shorts error ({type(exc).__name__}): {exc}"},
        )


@app.api_route("/stream", methods=["GET", "HEAD"])
async def proxy_stream(
    request: Request,
    id: str = Query(..., description="YouTube video ID"),
) -> Response:
    if not VIDEO_ID_PATTERN.match(id):
        raise HTTPException(status_code=400, detail="Invalid YouTube video ID")

    client = await _get_client()

    try:
        direct_url, upstream_headers = await _get_stream_info(id, force_refresh=False)
    except Exception as exc:
        raise HTTPException(status_code=502, detail=f"Stream extraction failed: {exc}")

    range_header = request.headers.get("range")
    if range_header:
        upstream_headers["Range"] = range_header

    method = request.method.upper()

    if method == "HEAD":
        resp = await client.head(direct_url, headers=upstream_headers)
        if resp.status_code in (403, 410):
            direct_url, upstream_headers = await _get_stream_info(id, force_refresh=True)
            if range_header:
                upstream_headers["Range"] = range_header
            resp = await client.head(direct_url, headers=upstream_headers)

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

    upstream_req = client.build_request("GET", direct_url, headers=upstream_headers)
    upstream_resp = await client.send(upstream_req, stream=True)

    if upstream_resp.status_code in (403, 410):
        await upstream_resp.aclose()
        try:
            direct_url, upstream_headers = await _get_stream_info(id, force_refresh=True)
            if range_header:
                upstream_headers["Range"] = range_header
            upstream_req = client.build_request("GET", direct_url, headers=upstream_headers)
            upstream_resp = await client.send(upstream_req, stream=True)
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

    client = await _get_client()

    try:
        resp = await client.get(
            url,
            headers={"User-Agent": CHROME_UA},
            timeout=10.0,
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
