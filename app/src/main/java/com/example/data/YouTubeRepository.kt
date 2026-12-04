package com.example.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

class YouTubeRepository {

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
    private val streamCache = mutableMapOf<String, Pair<Long, ResolvedStream>>()

    suspend fun resolveDirectStream(videoId: String): ResolvedStream? =
        withContext(Dispatchers.IO) {
            val now = System.currentTimeMillis()
            streamCache[videoId]?.let { (expiresAt, cached) ->
                if (now < expiresAt) return@withContext cached
            }

            val clients = listOf(
                InnerTubeClientConfig(
                    name = "ANDROID_VR",
                    version = "1.60.19",
                    userAgent = "com.google.android.apps.youtube.vr.oculus/1.60.19 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip",
                    clientIdHeader = "28",
                    payloadClient = JSONObject().apply {
                        put("clientName", "ANDROID_VR")
                        put("clientVersion", "1.60.19")
                        put("deviceMake", "Oculus")
                        put("deviceModel", "Quest 3")
                        put("osName", "Android")
                        put("osVersion", "12L")
                        put("androidSdkVersion", 32)
                        put("hl", "en")
                        put("gl", "US")
                    },
                ),
                InnerTubeClientConfig(
                    name = "IOS",
                    version = "19.45.4",
                    userAgent = "com.google.ios.youtube/19.45.4 (iPhone16,2; U; CPU iOS 18_1_0 like Mac OS X;)",
                    clientIdHeader = "5",
                    payloadClient = JSONObject().apply {
                        put("clientName", "IOS")
                        put("clientVersion", "19.45.4")
                        put("deviceMake", "Apple")
                        put("deviceModel", "iPhone16,2")
                        put("osName", "iPhone")
                        put("osVersion", "18.1.0.22B83")
                        put("hl", "en")
                        put("gl", "US")
                    },
                ),
                InnerTubeClientConfig(
                    name = "TVHTML5_SIMPLY_EMBEDDED_PLAYER",
                    version = "2.0",
                    userAgent = "Mozilla/5.0 (ChromiumStylePlatform) Cobalt/Version",
                    clientIdHeader = "85",
                    payloadClient = JSONObject().apply {
                        put("clientName", "TVHTML5_SIMPLY_EMBEDDED_PLAYER")
                        put("clientVersion", "2.0")
                        put("hl", "en")
                        put("gl", "US")
                    },
                    includeThirdPartyEmbed = true,
                ),
                InnerTubeClientConfig(
                    name = "ANDROID_TESTSUITE",
                    version = "1.9",
                    userAgent = "com.google.android.youtube/1.9 (Linux; U; Android 11) gzip",
                    clientIdHeader = "30",
                    payloadClient = JSONObject().apply {
                        put("clientName", "ANDROID_TESTSUITE")
                        put("clientVersion", "1.9")
                        put("androidSdkVersion", 30)
                        put("hl", "en")
                        put("gl", "US")
                    },
                ),
            )

            for (cfg in clients) {
                val resolved = tryResolveWithClient(videoId, cfg)
                if (resolved != null) {
                    streamCache[videoId] = (now + 10 * 60 * 1000L) to resolved
                    return@withContext resolved
                }
            }
            null
        }

    private fun tryResolveWithClient(
        videoId: String,
        cfg: InnerTubeClientConfig,
    ): ResolvedStream? {
        return try {
            val contextObj = JSONObject().apply {
                put("client", cfg.payloadClient)
                if (cfg.includeThirdPartyEmbed) {
                    put("thirdParty", JSONObject().put("embedUrl", "https://www.youtube.com/"))
                }
            }
            val bodyJson = JSONObject().apply {
                put("videoId", videoId)
                put("context", contextObj)
                put("contentCheckOk", true)
                put("racyCheckOk", true)
            }

            val request = Request.Builder()
                .url("https://www.youtube.com/youtubei/v1/player?prettyPrint=false")
                .post(bodyJson.toString().toRequestBody(jsonMediaType))
                .header("User-Agent", cfg.userAgent)
                .header("X-YouTube-Client-Name", cfg.clientIdHeader)
                .header("X-YouTube-Client-Version", cfg.version)
                .header("Origin", "https://www.youtube.com")
                .header("Accept-Language", "en-US,en;q=0.9")
                .build()

            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return null
                val raw = response.body?.string().orEmpty()
                if (raw.isEmpty()) return null

                val json = JSONObject(raw)
                val status = json.optJSONObject("playabilityStatus")?.optString("status").orEmpty()
                if (status != "OK") return null

                val streamingData = json.optJSONObject("streamingData") ?: return null
                val streamHeaders = mapOf("User-Agent" to cfg.userAgent)

                // Prefer HLS manifest if available (smooth adaptive playback in Android VideoView / MediaPlayer)
                val hlsUrl = streamingData.optString("hlsManifestUrl").trim()
                if (hlsUrl.startsWith("http")) {
                    return ResolvedStream(
                        url = hlsUrl,
                        headers = streamHeaders,
                        label = "Native HLS (${cfg.name})",
                    )
                }

                // Otherwise select best progressive MP4 stream with both video + audio
                val formats = streamingData.optJSONArray("formats") ?: return null
                var bestUrl: String? = null
                var bestHeight = -1
                var bestLabel = "Native MP4"

                for (i in 0 until formats.length()) {
                    val fmt = formats.optJSONObject(i) ?: continue
                    val directUrl = fmt.optString("url").trim()
                    if (!directUrl.startsWith("http")) continue
                    val mimeType = fmt.optString("mimeType").lowercase()
                    if (!mimeType.contains("video/mp4")) continue

                    val height = fmt.optInt("height", 0)
                    val qualityLabel = fmt.optString("qualityLabel", "${height}p")
                    if (height > bestHeight) {
                        bestHeight = height
                        bestUrl = directUrl
                        bestLabel = "Native $qualityLabel"
                    }
                }

                if (bestUrl != null) {
                    ResolvedStream(
                        url = bestUrl,
                        headers = streamHeaders,
                        label = bestLabel,
                    )
                } else {
                    null
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    private data class InnerTubeClientConfig(
        val name: String,
        val version: String,
        val userAgent: String,
        val clientIdHeader: String,
        val payloadClient: JSONObject,
        val includeThirdPartyEmbed: Boolean = false,
    )

    suspend fun searchVideos(query: String, backendUrl: String): List<VideoItem> =
        withContext(Dispatchers.IO) {
            val normalizedBackend = backendUrl.trim().trimEnd('/')
            if (normalizedBackend.startsWith("http://") || normalizedBackend.startsWith("https://")) {
                searchViaCustomBackend(query, normalizedBackend)
            } else {
                searchDirectlyOnYouTube(query)
            }
        }

    private fun searchViaCustomBackend(query: String, backendUrl: String): List<VideoItem> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val request = Request.Builder()
            .url("$backendUrl/search?q=$encoded")
            .header("User-Agent", "TabTube-Android/1.0")
            .header("Accept", "application/json")
            .build()

        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("Backend returned HTTP ${response.code}")
            }
            val body = response.body?.string().orEmpty()
            val array = JSONArray(body)
            val results = mutableListOf<VideoItem>()
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val id = obj.optString("id").trim()
                if (id.isEmpty()) continue
                val rawThumb = obj.optString("thumbnail", "https://i.ytimg.com/vi/$id/mqdefault.jpg")
                val proxiedThumb = "$backendUrl/thumb?url=${URLEncoder.encode(rawThumb, "UTF-8")}"
                results.add(
                    VideoItem(
                        id = id,
                        title = obj.optString("title", "Untitled"),
                        channel = obj.optString("channel", "YouTube"),
                        duration = obj.optString("duration", ""),
                        views = "",
                        thumbnailUrl = proxiedThumb,
                    )
                )
            }
            return results
        }
    }

    private fun searchDirectlyOnYouTube(query: String): List<VideoItem> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val url = "https://www.youtube.com/results?search_query=$encoded&sp=EgIQAQ%253D%253D&hl=en&gl=US"
        val request = Request.Builder()
            .url(url)
            .header(
                "User-Agent",
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                    "(KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
            )
            .header("Accept-Language", "en-US,en;q=0.9")
            .header("Cookie", "CONSENT=YES+cb.20210328-17-p0.en+FX+667")
            .build()

        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("YouTube search returned HTTP ${response.code}")
            }
            val html = response.body?.string().orEmpty()
            val jsonText = extractYtInitialDataJson(html)
                ?: throw IOException("Could not parse live YouTube search response")

            val root = JSONObject(jsonText)
            val collected = mutableListOf<VideoItem>()
            val seenIds = mutableSetOf<String>()
            collectVideoRenderers(root, collected, seenIds, maxItems = 20)
            return collected
        }
    }

    suspend fun fetchShorts(topic: String, backendUrl: String): List<VideoItem> =
        withContext(Dispatchers.IO) {
            val normalizedBackend = backendUrl.trim().trimEnd('/')
            if (normalizedBackend.startsWith("http://") || normalizedBackend.startsWith("https://")) {
                fetchShortsViaCustomBackend(topic, normalizedBackend)
            } else {
                fetchShortsDirectlyFromYouTube(topic)
            }
        }

    private fun fetchShortsViaCustomBackend(topic: String, backendUrl: String): List<VideoItem> {
        val encoded = URLEncoder.encode(topic, "UTF-8")
        val request = Request.Builder()
            .url("$backendUrl/shorts?topic=$encoded")
            .header("User-Agent", "TabTube-Android/1.0")
            .header("Accept", "application/json")
            .build()

        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("Backend /shorts returned HTTP ${response.code}")
            }
            val body = response.body?.string().orEmpty()
            val array = JSONArray(body)
            val results = mutableListOf<VideoItem>()
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val id = obj.optString("id").trim()
                if (id.isEmpty()) continue
                val rawThumb = obj.optString("thumbnail", "https://i.ytimg.com/vi/$id/hqdefault.jpg")
                val proxiedThumb = "$backendUrl/thumb?url=${URLEncoder.encode(rawThumb, "UTF-8")}"
                results.add(
                    VideoItem(
                        id = id,
                        title = obj.optString("title", "Short"),
                        channel = obj.optString("channel", "YouTube Shorts"),
                        duration = obj.optString("duration", "Short"),
                        views = "",
                        thumbnailUrl = proxiedThumb,
                    )
                )
            }
            return results
        }
    }

    private fun fetchShortsDirectlyFromYouTube(topic: String): List<VideoItem> {
        val searchQuery = if (topic.isBlank() || topic.equals("For You", ignoreCase = true)) {
            "#shorts viral trending"
        } else {
            "#shorts $topic"
        }
        val encoded = URLEncoder.encode(searchQuery, "UTF-8")
        val url = "https://www.youtube.com/results?search_query=$encoded&hl=en&gl=US"
        val request = Request.Builder()
            .url(url)
            .header(
                "User-Agent",
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                    "(KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
            )
            .header("Accept-Language", "en-US,en;q=0.9")
            .header("Cookie", "CONSENT=YES+cb.20210328-17-p0.en+FX+667")
            .build()

        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("YouTube Shorts returned HTTP ${response.code}")
            }
            val html = response.body?.string().orEmpty()
            val jsonText = extractYtInitialDataJson(html)
                ?: throw IOException("Could not parse YouTube Shorts feed")

            val root = JSONObject(jsonText)
            val collected = mutableListOf<VideoItem>()
            val seenIds = mutableSetOf<String>()

            // Pass 1: Dedicated Shorts / Reel renderers
            collectShortsRenderers(root, collected, seenIds, maxItems = 20)

            // Pass 2: Supplement with short-duration videos (<= 65s) if needed
            if (collected.size < 10) {
                val allVideos = mutableListOf<VideoItem>()
                collectVideoRenderers(root, allVideos, mutableSetOf(), maxItems = 25)
                for (item in allVideos) {
                    if (collected.size >= 20) break
                    if (isShortDuration(item.duration) && seenIds.add(item.id)) {
                        collected.add(
                            item.copy(
                                thumbnailUrl = "https://i.ytimg.com/vi/${item.id}/hqdefault.jpg"
                            )
                        )
                    }
                }
            }

            return collected
        }
    }

    private fun collectShortsRenderers(
        node: Any?,
        out: MutableList<VideoItem>,
        seenIds: MutableSet<String>,
        maxItems: Int,
    ) {
        if (out.size >= maxItems || node == null) return
        when (node) {
            is JSONObject -> {
                val reel = node.optJSONObject("reelItemRenderer")
                if (reel != null) {
                    val videoId = reel.optString("videoId").trim()
                    if (videoId.length in 6..20 && seenIds.add(videoId)) {
                        val title = extractText(reel.optJSONObject("headline")).ifEmpty { "YouTube Short" }
                        val views = extractText(reel.optJSONObject("viewCountText"))
                        out.add(
                            VideoItem(
                                id = videoId,
                                title = title,
                                channel = "YouTube Shorts",
                                duration = "SHORTS",
                                views = views,
                                thumbnailUrl = "https://i.ytimg.com/vi/$videoId/hqdefault.jpg",
                            )
                        )
                    }
                    return
                }

                val lockup = node.optJSONObject("shortsLockupViewModel")
                if (lockup != null) {
                    val videoId = lockup.optJSONObject("onTap")
                        ?.optJSONObject("innertubeCommand")
                        ?.optJSONObject("reelWatchEndpoint")
                        ?.optString("videoId")
                        ?.trim()
                        .orEmpty()
                    if (videoId.length in 6..20 && seenIds.add(videoId)) {
                        val overlay = lockup.optJSONObject("overlayMetadata")
                        val title = overlay?.optJSONObject("primaryText")
                            ?.optString("content")
                            .orEmpty()
                            .ifEmpty { lockup.optString("accessibilityText", "YouTube Short") }
                        val views = overlay?.optJSONObject("secondaryText")
                            ?.optString("content")
                            .orEmpty()
                        out.add(
                            VideoItem(
                                id = videoId,
                                title = title,
                                channel = "YouTube Shorts",
                                duration = "SHORTS",
                                views = views,
                                thumbnailUrl = "https://i.ytimg.com/vi/$videoId/hqdefault.jpg",
                            )
                        )
                    }
                    return
                }

                val keys = node.keys()
                while (keys.hasNext() && out.size < maxItems) {
                    val key = keys.next()
                    collectShortsRenderers(node.opt(key), out, seenIds, maxItems)
                }
            }

            is JSONArray -> {
                for (i in 0 until node.length()) {
                    if (out.size >= maxItems) break
                    collectShortsRenderers(node.opt(i), out, seenIds, maxItems)
                }
            }
        }
    }

    private fun isShortDuration(duration: String): Boolean {
        val parts = duration.trim().split(":")
        if (parts.size != 2) return false
        val mins = parts[0].toIntOrNull() ?: return false
        val secs = parts[1].toIntOrNull() ?: return false
        val total = mins * 60 + secs
        return total in 1..65
    }

    suspend fun fetchLatestGitHubRelease(owner: String, repo: String): GitHubReleaseInfo =
        withContext(Dispatchers.IO) {
            val request = Request.Builder()
                .url("https://api.github.com/repos/$owner/$repo/releases/latest")
                .header("User-Agent", "TabTube-Android/1.0")
                .header("Accept", "application/vnd.github.v3+json")
                .build()

            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw IOException("GitHub API HTTP ${response.code} (no release published yet or repo private)")
                }
                val json = JSONObject(response.body?.string().orEmpty())
                val tag = json.optString("tag_name", "unknown")
                val name = json.optString("name", tag)
                val assets = json.optJSONArray("assets")
                var apkUrl: String? = null
                if (assets != null) {
                    for (i in 0 until assets.length()) {
                        val asset = assets.optJSONObject(i) ?: continue
                        val assetName = asset.optString("name")
                        if (assetName.endsWith(".apk", ignoreCase = true)) {
                            apkUrl = asset.optString("browser_download_url")
                            break
                        }
                    }
                }
                GitHubReleaseInfo(tagName = tag, name = name, apkUrl = apkUrl)
            }
        }

    private fun extractYtInitialDataJson(html: String): String? {
        val markers = listOf(
            "var ytInitialData = ",
            "window[\"ytInitialData\"] = ",
            "ytInitialData = ",
        )
        var startIdx = -1
        for (marker in markers) {
            val idx = html.indexOf(marker)
            if (idx >= 0) {
                startIdx = html.indexOf('{', idx + marker.length)
                if (startIdx >= 0) break
            }
        }
        if (startIdx < 0) return null

        var depth = 0
        var inString = false
        var escaped = false
        for (i in startIdx until html.length) {
            val ch = html[i]
            if (inString) {
                if (escaped) {
                    escaped = false
                } else if (ch == '\\') {
                    escaped = true
                } else if (ch == '"') {
                    inString = false
                }
            } else {
                when (ch) {
                    '"' -> inString = true
                    '{' -> depth++
                    '}' -> {
                        depth--
                        if (depth == 0) {
                            return html.substring(startIdx, i + 1)
                        }
                    }
                }
            }
        }
        return null
    }

    private fun collectVideoRenderers(
        node: Any?,
        out: MutableList<VideoItem>,
        seenIds: MutableSet<String>,
        maxItems: Int,
    ) {
        if (out.size >= maxItems || node == null) return
        when (node) {
            is JSONObject -> {
                val renderer = node.optJSONObject("videoRenderer")
                if (renderer != null) {
                    val videoId = renderer.optString("videoId").trim()
                    if (videoId.length in 6..20 && seenIds.add(videoId)) {
                        val title = extractText(renderer.optJSONObject("title")).ifEmpty { "Untitled" }
                        val channel = extractText(renderer.optJSONObject("ownerText"))
                            .ifEmpty { extractText(renderer.optJSONObject("longBylineText")) }
                            .ifEmpty { "YouTube" }
                        val duration = extractText(renderer.optJSONObject("lengthText"))
                            .ifEmpty { "LIVE" }
                        val views = extractText(renderer.optJSONObject("shortViewCountText"))
                            .ifEmpty { extractText(renderer.optJSONObject("viewCountText")) }
                        out.add(
                            VideoItem(
                                id = videoId,
                                title = title,
                                channel = channel,
                                duration = duration,
                                views = views,
                                thumbnailUrl = "https://i.ytimg.com/vi/$videoId/mqdefault.jpg",
                            )
                        )
                    }
                    return
                }
                val keys = node.keys()
                while (keys.hasNext() && out.size < maxItems) {
                    val key = keys.next()
                    collectVideoRenderers(node.opt(key), out, seenIds, maxItems)
                }
            }

            is JSONArray -> {
                for (i in 0 until node.length()) {
                    if (out.size >= maxItems) break
                    collectVideoRenderers(node.opt(i), out, seenIds, maxItems)
                }
            }
        }
    }

    private fun extractText(obj: JSONObject?): String {
        if (obj == null) return ""
        val simple = obj.optString("simpleText")
        if (simple.isNotEmpty()) return simple
        val runs = obj.optJSONArray("runs") ?: return ""
        val sb = StringBuilder()
        for (i in 0 until runs.length()) {
            sb.append(runs.optJSONObject(i)?.optString("text").orEmpty())
        }
        return sb.toString().trim()
    }
}
