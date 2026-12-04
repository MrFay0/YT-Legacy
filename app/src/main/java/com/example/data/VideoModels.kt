package com.example.data

data class VideoItem(
    val id: String,
    val title: String,
    val channel: String,
    val duration: String,
    val views: String = "",
    val thumbnailUrl: String,
)

data class GitHubReleaseInfo(
    val tagName: String,
    val name: String,
    val apkUrl: String?,
)

data class ResolvedStream(
    val url: String,
    val headers: Map<String, String>,
    val label: String,
)

data class PagedVideoResult(
    val items: List<VideoItem>,
    val continuationToken: String? = null,
)
