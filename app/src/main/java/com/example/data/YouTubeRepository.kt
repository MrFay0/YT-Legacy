package com.example.data

import android.webkit.CookieManager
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
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

class YouTubeRepository {

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val relayClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val backendClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(65, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val defaultRenderBackend = "https://yt-legacy.onrender.com"

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
    private val streamCache = mutableMapOf<String, Pair<Long, ResolvedStream>>()

    @Volatile
    private var cachedVisitorData: String? = null

    @Volatile
    private var cachedInvidiousInstances: List<String> = emptyList()

    @Volatile
    private var invidiousFetchedAtMs: Long = 0L

    fun clearStreamCache() {
        streamCache.clear()
    }

    suspend fun resolveDirectStream(videoId: String): ResolvedStream? =
        withContext(Dispatchers.IO) {
            val now = System.currentTimeMillis()
            streamCache[videoId]?.let { (expiresAt, cached) ->
                if (now < expiresAt) return@withContext cached
            }

            // Tier 1: Direct InnerTube with visitorData + optional WebView cookies/SAPISIDHASH
            val visitorData = fetchVisitorData()
            val cookieHeader = getYouTubeCookies()
            val sapisidAuth = buildSapisidAuthHeader(cookieHeader)

            val clients = listOf(
                InnerTubeClientConfig(
                    name = "ANDROID_VR",
                    version = "1.65.10",
                    userAgent = "com.google.android.apps.youtube.vr.oculus/1.65.10 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip",
                    clientIdHeader = "28",
                    payloadClient = JSONObject().apply {
                        put("clientName", "ANDROID_VR")
                        put("clientVersion", "1.65.10")
                        put("deviceMake", "Oculus")
                        put("deviceModel", "Quest 3")
                        put("osName", "Android")
                        put("osVersion", "12L")
                        put("androidSdkVersion", 32)
                        put("hl", "en")
                        put("gl", "US")
                        if (!visitorData.isNullOrBlank()) put("visitorData", visitorData)
                    },
                ),
                InnerTubeClientConfig(
                    name = "TVHTML5_SIMPLY_EMBEDDED_PLAYER",
                    version = "2.0",
                    userAgent = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36",
                    clientIdHeader = "85",
                    payloadClient = JSONObject().apply {
                        put("clientName", "TVHTML5_SIMPLY_EMBEDDED_PLAYER")
                        put("clientVersion", "2.0")
                        put("hl", "en")
                        put("gl", "US")
                        if (!visitorData.isNullOrBlank()) put("visitorData", visitorData)
                    },
                    includeThirdPartyEmbed = true,
                ),
                InnerTubeClientConfig(
                    name = "IOS",
                    version = "20.10.4",
                    userAgent = "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)",
                    clientIdHeader = "5",
                    payloadClient = JSONObject().apply {
                        put("clientName", "IOS")
                        put("clientVersion", "20.10.4")
                        put("deviceMake", "Apple")
                        put("deviceModel", "iPhone16,2")
                        put("osName", "iPhone")
                        put("osVersion", "18.3.2.22D82")
                        put("hl", "en")
                        put("gl", "US")
                        if (!visitorData.isNullOrBlank()) put("visitorData", visitorData)
                    },
                ),
                InnerTubeClientConfig(
                    name = "WEB_EMBEDDED_PLAYER",
                    version = "1.20250101.01.00",
                    userAgent = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36",
                    clientIdHeader = "56",
                    payloadClient = JSONObject().apply {
                        put("clientName", "WEB_EMBEDDED_PLAYER")
                        put("clientVersion", "1.20250101.01.00")
                        put("hl", "en")
                        put("gl", "US")
                        if (!visitorData.isNullOrBlank()) put("visitorData", visitorData)
                    },
                    includeThirdPartyEmbed = true,
                ),
            )

            for (cfg in clients) {
                val resolved = tryResolveWithInnerTube(
                    videoId = videoId,
                    cfg = cfg,
                    visitorData = visitorData,
                    cookieHeader = cookieHeader,
                    sapisidAuth = sapisidAuth,
                )
                if (resolved != null && probeStreamPlayable(resolved.url, resolved.headers)) {
                    streamCache[videoId] = (now + 10 * 60 * 1000L) to resolved
                    return@withContext resolved
                }
            }

            // Tier 2: User's live Render proxy backend (/resolve pre-verifies stream playability)
            val renderResolved = tryResolveViaRenderBackend(videoId)
            if (renderResolved != null) {
                streamCache[videoId] = (now + 10 * 60 * 1000L) to renderResolved
                return@withContext renderResolved
            }

            // Tier 3: Off-GCP Public Invidious Relay (bypasses Google Cloud datacenter bot blocks)
            val relayResolved = tryResolveViaInvidiousRelays(videoId)
            if (relayResolved != null && probeStreamPlayable(relayResolved.url, relayResolved.headers)) {
                streamCache[videoId] = (now + 10 * 60 * 1000L) to relayResolved
                return@withContext relayResolved
            }

            null
        }

    private fun probeStreamPlayable(url: String, headers: Map<String, String>): Boolean {
        return try {
            val reqBuilder = Request.Builder()
                .url(url)
                .get()
                .header("Range", "bytes=0-1023")
            for ((k, v) in headers) {
                reqBuilder.header(k, v)
            }
            relayClient.newCall(reqBuilder.build()).execute().use { resp ->
                if (resp.code != 200 && resp.code != 206) return false
                val ctype = resp.header("Content-Type").orEmpty().lowercase()
                !ctype.contains("text/html") && !ctype.contains("application/json")
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun tryResolveViaRenderBackend(videoId: String): ResolvedStream? {
        return try {
            val encodedId = URLEncoder.encode(videoId, "UTF-8")
            val resolveUrl = "$defaultRenderBackend/resolve?id=$encodedId"
            val req = Request.Builder()
                .url(resolveUrl)
                .get()
                .header("User-Agent", "TabTube-Android/1.0")
                .header("Accept", "application/json")
                .build()
            backendClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val json = JSONObject(resp.body?.string().orEmpty())
                if (!json.optBoolean("ok", false)) return null
                ResolvedStream(
                    url = "$defaultRenderBackend/stream?id=$encodedId",
                    headers = mapOf("User-Agent" to "TabTube-Android/1.0"),
                    label = "Render Proxy",
                )
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun fetchVisitorData(): String? {
        cachedVisitorData?.let { return it }
        return try {
            val request = Request.Builder()
                .url("https://www.youtube.com/sw.js_data")
                .header(
                    "User-Agent",
                    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                        "(KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
                )
                .build()
            client.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val raw = resp.body?.string().orEmpty()
                val cleaned = raw.removePrefix(")]}'").trim()
                val match = Regex("\"([A-Za-z0-9_%-]{16,80})\"").findAll(cleaned)
                    .map { it.groupValues[1] }
                    .firstOrNull { it.startsWith("Cgt") || it.startsWith("Cg") }
                if (!match.isNullOrBlank()) {
                    cachedVisitorData = match
                }
                match
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun getYouTubeCookies(): String {
        return try {
            CookieManager.getInstance().getCookie("https://www.youtube.com").orEmpty().trim()
        } catch (_: Exception) {
            ""
        }
    }

    private fun buildSapisidAuthHeader(cookieHeader: String): String? {
        if (cookieHeader.isBlank()) return null
        val cookies = cookieHeader.split(";").associate { part ->
            val idx = part.indexOf('=')
            if (idx > 0) {
                part.substring(0, idx).trim() to part.substring(idx + 1).trim()
            } else {
                "" to ""
            }
        }
        val sapisid = cookies["SAPISID"] ?: cookies["__Secure-3PAPISID"] ?: return null
        val timestamp = System.currentTimeMillis() / 1000L
        val origin = "https://www.youtube.com"
        val input = "$timestamp $sapisid $origin"
        val digest = MessageDigest.getInstance("SHA-1").digest(input.toByteArray(Charsets.UTF_8))
        val hex = digest.joinToString("") { "%02x".format(it) }
        return "SAPISIDHASH ${timestamp}_$hex"
    }

    private fun tryResolveWithInnerTube(
        videoId: String,
        cfg: InnerTubeClientConfig,
        visitorData: String?,
        cookieHeader: String,
        sapisidAuth: String?,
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

            val reqBuilder = Request.Builder()
                .url("https://www.youtube.com/youtubei/v1/player?prettyPrint=false")
                .post(bodyJson.toString().toRequestBody(jsonMediaType))
                .header("User-Agent", cfg.userAgent)
                .header("X-YouTube-Client-Name", cfg.clientIdHeader)
                .header("X-YouTube-Client-Version", cfg.version)
                .header("Origin", "https://www.youtube.com")
                .header("Referer", "https://www.youtube.com/watch?v=$videoId")
                .header("Accept-Language", "en-US,en;q=0.9")

            if (!visitorData.isNullOrBlank()) {
                reqBuilder.header("X-Goog-Visitor-Id", visitorData)
            }
            if (cookieHeader.isNotBlank()) {
                reqBuilder.header("Cookie", cookieHeader)
                if (sapisidAuth != null) {
                    reqBuilder.header("Authorization", sapisidAuth)
                    reqBuilder.header("X-Origin", "https://www.youtube.com")
                }
            }

            client.newCall(reqBuilder.build()).execute().use { response ->
                if (!response.isSuccessful) return null
                val raw = response.body?.string().orEmpty()
                if (raw.isEmpty()) return null

                val json = JSONObject(raw)
                val status = json.optJSONObject("playabilityStatus")?.optString("status").orEmpty()
                if (status != "OK") return null

                val streamingData = json.optJSONObject("streamingData") ?: return null
                val streamHeaders = mutableMapOf("User-Agent" to cfg.userAgent)
                if (cookieHeader.isNotBlank()) {
                    streamHeaders["Cookie"] = cookieHeader
                }

                val hlsUrl = streamingData.optString("hlsManifestUrl").trim()
                if (hlsUrl.startsWith("http")) {
                    return ResolvedStream(
                        url = hlsUrl,
                        headers = streamHeaders,
                        label = "Native HLS (${cfg.name})",
                    )
                }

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

    private fun tryResolveViaInvidiousRelays(videoId: String): ResolvedStream? {
        val instances = getHealthyInvidiousInstances()
        for (baseUrl in instances.take(5)) {
            val resolved = queryInvidiousInstance(baseUrl, videoId)
            if (resolved != null) return resolved
        }
        return null
    }

    private fun getHealthyInvidiousInstances(): List<String> {
        val now = System.currentTimeMillis()
        if (cachedInvidiousInstances.isNotEmpty() && now - invidiousFetchedAtMs < 15 * 60 * 1000L) {
            return cachedInvidiousInstances
        }

        val discovered = mutableListOf<String>()
        try {
            val req = Request.Builder()
                .url("https://api.invidious.io/instances.json?sort_by=health")
                .header("User-Agent", "TabTube-Android/1.0")
                .build()
            relayClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    val arr = JSONArray(resp.body?.string().orEmpty())
                    for (i in 0 until arr.length()) {
                        val entry = arr.optJSONArray(i) ?: continue
                        val meta = entry.optJSONObject(1) ?: continue
                        val type = meta.optString("type")
                        val apiEnabled = meta.optBoolean("api", false)
                        val uri = meta.optString("uri").trim().trimEnd('/')
                        if (type == "https" && apiEnabled && uri.startsWith("https://")) {
                            discovered.add(uri)
                        }
                    }
                }
            }
        } catch (_: Exception) {
            // Fall through to curated fallback list below.
        }

        val fallbacks = listOf(
            "https://inv.nadeko.net",
            "https://yewtu.be",
            "https://invidious.nerdvpn.de",
            "https://invidious.jing.rocks",
            "https://iv.datura.network",
        )
        val combined = (discovered + fallbacks).distinct()
        cachedInvidiousInstances = combined
        invidiousFetchedAtMs = now
        return combined
    }

    private fun queryInvidiousInstance(baseUrl: String, videoId: String): ResolvedStream? {
        return try {
            val req = Request.Builder()
                .url("$baseUrl/api/v1/videos/$videoId?local=true")
                .header("User-Agent", "TabTube-Android/1.0")
                .header("Accept", "application/json")
                .build()
            relayClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val body = resp.body?.string().orEmpty()
                if (!body.trimStart().startsWith("{")) return null

                val json = JSONObject(body)
                val streams = json.optJSONArray("formatStreams") ?: return null
                var bestUrl: String? = null
                var bestRes = -1
                var bestQuality = "Relay MP4"

                for (i in 0 until streams.length()) {
                    val item = streams.optJSONObject(i) ?: continue
                    val container = item.optString("container").lowercase()
                    val rawUrl = item.optString("url").trim()
                    if (container != "mp4" || rawUrl.isEmpty()) continue

                    val fullUrl = when {
                        rawUrl.startsWith("http://") || rawUrl.startsWith("https://") -> rawUrl
                        rawUrl.startsWith("/") -> "$baseUrl$rawUrl"
                        else -> "$baseUrl/$rawUrl"
                    }
                    // Force proxied local=true playback via the relay server so GCP IP isn't blocked by googlevideo
                    val proxiedUrl = if (fullUrl.contains("local=true")) {
                        fullUrl
                    } else if (fullUrl.startsWith(baseUrl)) {
                        if (fullUrl.contains("?")) "$fullUrl&local=true" else "$fullUrl?local=true"
                    } else {
                        fullUrl
                    }

                    val quality = item.optString("qualityLabel", "360p")
                    val res = quality.filter { it.isDigit() }.toIntOrNull() ?: 360
                    if (res > bestRes) {
                        bestRes = res
                        bestUrl = proxiedUrl
                        bestQuality = "Relay $quality"
                    }
                }

                if (bestUrl != null) {
                    ResolvedStream(
                        url = bestUrl,
                        headers = mapOf("User-Agent" to "TabTube-Android/1.0"),
                        label = bestQuality,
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

    suspend fun searchVideos(
        query: String,
        backendUrl: String,
        continuationToken: String? = null,
        pageIndex: Int = 0,
    ): PagedVideoResult =
        withContext(Dispatchers.IO) {
            val normalizedBackend = backendUrl.trim().trimEnd('/')
            if (normalizedBackend.startsWith("http://") || normalizedBackend.startsWith("https://")) {
                val expandedQuery = expandQueryForPage(query, pageIndex)
                PagedVideoResult(
                    items = searchViaCustomBackend(expandedQuery, normalizedBackend),
                    continuationToken = null,
                )
            } else if (!continuationToken.isNullOrBlank()) {
                val continued = fetchYouTubeContinuation(continuationToken, isShorts = false)
                if (continued.items.isNotEmpty()) {
                    continued
                } else {
                    searchDirectlyOnYouTube(expandQueryForPage(query, pageIndex))
                }
            } else {
                searchDirectlyOnYouTube(expandQueryForPage(query, pageIndex))
            }
        }

    private fun expandQueryForPage(baseQuery: String, pageIndex: Int): String {
        if (pageIndex <= 0) return baseQuery
        val modifiers = listOf("latest", "popular", "best", "viral", "new", "highlights", "top", "2026", "full", "clips")
        val suffix = modifiers[(pageIndex - 1) % modifiers.size]
        return "$baseQuery $suffix"
    }

    private fun searchViaCustomBackend(query: String, backendUrl: String): List<VideoItem> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val request = Request.Builder()
            .url("$backendUrl/search?q=$encoded")
            .header("User-Agent", "TabTube-Android/1.0")
            .header("Accept", "application/json")
            .build()

        backendClient.newCall(request).execute().use { response ->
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

    private fun searchDirectlyOnYouTube(query: String): PagedVideoResult {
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
            collectVideoRenderers(root, collected, seenIds, maxItems = 30)
            val nextToken = extractContinuationToken(root)
            return PagedVideoResult(items = collected, continuationToken = nextToken)
        }
    }

    private fun fetchYouTubeContinuation(
        token: String,
        isShorts: Boolean,
    ): PagedVideoResult {
        return try {
            val bodyJson = JSONObject().apply {
                put(
                    "context",
                    JSONObject().put(
                        "client",
                        JSONObject().apply {
                            put("clientName", "WEB")
                            put("clientVersion", "2.20250101.00.00")
                            put("hl", "en")
                            put("gl", "US")
                        }
                    )
                )
                put("continuation", token)
            }

            val req = Request.Builder()
                .url("https://www.youtube.com/youtubei/v1/search?prettyPrint=false")
                .post(bodyJson.toString().toRequestBody(jsonMediaType))
                .header(
                    "User-Agent",
                    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                        "(KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
                )
                .header("Accept-Language", "en-US,en;q=0.9")
                .build()

            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return PagedVideoResult(emptyList(), null)
                val root = JSONObject(resp.body?.string().orEmpty())
                val collected = mutableListOf<VideoItem>()
                val seenIds = mutableSetOf<String>()
                if (isShorts) {
                    collectShortsRenderers(root, collected, seenIds, maxItems = 30)
                    if (collected.size < 12) {
                        val allVideos = mutableListOf<VideoItem>()
                        collectVideoRenderers(root, allVideos, mutableSetOf(), maxItems = 35)
                        for (item in allVideos) {
                            if (collected.size >= 30) break
                            if (isShortDuration(item.duration) && seenIds.add(item.id)) {
                                collected.add(
                                    item.copy(
                                        thumbnailUrl = "https://i.ytimg.com/vi/${item.id}/hqdefault.jpg"
                                    )
                                )
                            }
                        }
                    }
                } else {
                    collectVideoRenderers(root, collected, seenIds, maxItems = 30)
                }
                val nextToken = extractContinuationToken(root)
                PagedVideoResult(items = collected, continuationToken = nextToken)
            }
        } catch (_: Exception) {
            PagedVideoResult(emptyList(), null)
        }
    }

    private fun extractContinuationToken(node: Any?): String? {
        if (node == null) return null
        when (node) {
            is JSONObject -> {
                val cmd = node.optJSONObject("continuationCommand")
                if (cmd != null) {
                    val token = cmd.optString("token").trim()
                    if (token.length > 12) return token
                }
                val keys = node.keys()
                while (keys.hasNext()) {
                    val found = extractContinuationToken(node.opt(keys.next()))
                    if (found != null) return found
                }
            }

            is JSONArray -> {
                for (i in 0 until node.length()) {
                    val found = extractContinuationToken(node.opt(i))
                    if (found != null) return found
                }
            }
        }
        return null
    }

    suspend fun fetchShorts(
        topic: String,
        backendUrl: String,
        continuationToken: String? = null,
        pageIndex: Int = 0,
    ): PagedVideoResult =
        withContext(Dispatchers.IO) {
            val normalizedBackend = backendUrl.trim().trimEnd('/')
            if (normalizedBackend.startsWith("http://") || normalizedBackend.startsWith("https://")) {
                val expandedTopic = expandQueryForPage(topic, pageIndex)
                PagedVideoResult(
                    items = fetchShortsViaCustomBackend(expandedTopic, normalizedBackend),
                    continuationToken = null,
                )
            } else if (!continuationToken.isNullOrBlank()) {
                val continued = fetchYouTubeContinuation(continuationToken, isShorts = true)
                if (continued.items.isNotEmpty()) {
                    continued
                } else {
                    fetchShortsDirectlyFromYouTube(expandQueryForPage(topic, pageIndex))
                }
            } else {
                fetchShortsDirectlyFromYouTube(expandQueryForPage(topic, pageIndex))
            }
        }

    private fun fetchShortsViaCustomBackend(topic: String, backendUrl: String): List<VideoItem> {
        val encoded = URLEncoder.encode(topic, "UTF-8")
        val request = Request.Builder()
            .url("$backendUrl/shorts?topic=$encoded")
            .header("User-Agent", "TabTube-Android/1.0")
            .header("Accept", "application/json")
            .build()

        backendClient.newCall(request).execute().use { response ->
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

    private fun fetchShortsDirectlyFromYouTube(topic: String): PagedVideoResult {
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

            collectShortsRenderers(root, collected, seenIds, maxItems = 30)

            if (collected.size < 12) {
                val allVideos = mutableListOf<VideoItem>()
                collectVideoRenderers(root, allVideos, mutableSetOf(), maxItems = 35)
                for (item in allVideos) {
                    if (collected.size >= 30) break
                    if (isShortDuration(item.duration) && seenIds.add(item.id)) {
                        collected.add(
                            item.copy(
                                thumbnailUrl = "https://i.ytimg.com/vi/${item.id}/hqdefault.jpg"
                            )
                        )
                    }
                }
            }

            val nextToken = extractContinuationToken(root)
            return PagedVideoResult(items = collected, continuationToken = nextToken)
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
