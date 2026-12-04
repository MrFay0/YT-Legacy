package com.tabtube.app;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.ImageView;
import android.widget.TextView;

import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class VideoAdapter extends BaseAdapter {

    private final LayoutInflater inflater;
    private final ThumbnailLoader thumbnailLoader;
    private final List<VideoItem> items = new ArrayList<VideoItem>();
    private final Set<String> seenIds = new HashSet<String>();
    private String backendBaseUrl = "";

    public VideoAdapter(Context context, ThumbnailLoader thumbnailLoader) {
        this.inflater = LayoutInflater.from(context);
        this.thumbnailLoader = thumbnailLoader;
    }

    public void setItems(List<VideoItem> newItems, String backendBaseUrl) {
        this.items.clear();
        this.seenIds.clear();
        if (newItems != null) {
            for (int i = 0; i < newItems.size(); i++) {
                VideoItem item = newItems.get(i);
                if (item != null && seenIds.add(item.id)) {
                    this.items.add(item);
                }
            }
        }
        this.backendBaseUrl = backendBaseUrl != null ? backendBaseUrl : "";
        notifyDataSetChanged();
    }

    public int appendItems(List<VideoItem> moreItems, String backendBaseUrl) {
        int added = 0;
        if (backendBaseUrl != null && backendBaseUrl.length() > 0) {
            this.backendBaseUrl = backendBaseUrl;
        }
        if (moreItems != null) {
            for (int i = 0; i < moreItems.size(); i++) {
                VideoItem item = moreItems.get(i);
                if (item != null && seenIds.add(item.id)) {
                    this.items.add(item);
                    added++;
                }
            }
        }
        if (added > 0) {
            notifyDataSetChanged();
        }
        return added;
    }

    @Override
    public int getCount() {
        return items.size();
    }

    @Override
    public VideoItem getItem(int position) {
        return items.get(position);
    }

    @Override
    public long getItemId(int position) {
        return position;
    }

    @Override
    public View getView(int position, View convertView, ViewGroup parent) {
        ViewHolder holder;
        if (convertView == null) {
            convertView = inflater.inflate(R.layout.item_video, parent, false);
            holder = new ViewHolder();
            holder.thumbnail = (ImageView) convertView.findViewById(R.id.img_thumbnail);
            holder.duration = (TextView) convertView.findViewById(R.id.tv_duration);
            holder.title = (TextView) convertView.findViewById(R.id.tv_title);
            holder.channel = (TextView) convertView.findViewById(R.id.tv_channel);
            convertView.setTag(holder);
        } else {
            holder = (ViewHolder) convertView.getTag();
        }

        VideoItem item = items.get(position);
        holder.title.setText(item.title);
        holder.channel.setText(item.channel);

        if (item.duration != null && item.duration.length() > 0) {
            holder.duration.setVisibility(View.VISIBLE);
            holder.duration.setText(item.duration);
        } else {
            holder.duration.setVisibility(View.GONE);
        }

        String proxiedThumbUrl = buildProxiedThumbUrl(item.thumbnailUrl);
        thumbnailLoader.load(proxiedThumbUrl, holder.thumbnail);

        return convertView;
    }

    private String buildProxiedThumbUrl(String rawThumbUrl) {
        if (rawThumbUrl == null || rawThumbUrl.length() == 0 || backendBaseUrl.length() == 0) {
            return "";
        }
        try {
            return backendBaseUrl + "/thumb?url=" + URLEncoder.encode(rawThumbUrl, "UTF-8");
        } catch (UnsupportedEncodingException e) {
            return "";
        }
    }

    private static final class ViewHolder {
        ImageView thumbnail;
        TextView duration;
        TextView title;
        TextView channel;
    }
}
