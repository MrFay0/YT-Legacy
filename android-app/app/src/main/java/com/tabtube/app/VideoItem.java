package com.tabtube.app;

public final class VideoItem {

    public final String id;
    public final String title;
    public final String channel;
    public final String duration;
    public final String thumbnailUrl;

    public VideoItem(String id, String title, String channel, String duration, String thumbnailUrl) {
        this.id = id;
        this.title = title;
        this.channel = channel;
        this.duration = duration;
        this.thumbnailUrl = thumbnailUrl;
    }
}
