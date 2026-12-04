package com.example.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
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
