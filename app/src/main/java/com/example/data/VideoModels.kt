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
