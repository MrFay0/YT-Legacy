package com.tabtube.app;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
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

    private static final int[] AVATAR_COLORS = new int[] {
            Color.parseColor("#D32F2F"),
            Color.parseColor("#1976D2"),
            Color.parseColor("#00796B"),
            Color.parseColor("#7B1FA2"),
            Color.parseColor("#E65100"),
            Color.parseColor("#388E3C"),
            Color.parseColor("#C2185B"),
            Color.parseColor("#303F9F")
    };

    private final LayoutInflater inflater;
    private final ThumbnailLoader thumbnailLoader;
    private final boolean isShortsMode;
    private final List<VideoItem> items = new ArrayList<VideoItem>();
    private final Set<String> seenIds = new HashSet<String>();
    private String backendBaseUrl = "";

    public VideoAdapter(Context context, ThumbnailLoader thumbnailLoader, boolean isShortsMode) {
        this.inflater = LayoutInflater.from(context);
        this.thumbnailLoader = thumbnailLoader;
        this.isShortsMode = isShortsMode;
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

    @SuppressWarnings("deprecation")
    @Override
    public View getView(int position, View convertView, ViewGroup parent) {
        ViewHolder holder;
        if (convertView == null) {
            int layoutId = isShortsMode ? R.layout.item_short : R.layout.item_video;
            convertView = inflater.inflate(layoutId, parent, false);
            holder = new ViewHolder();
            holder.thumbnail = (ImageView) convertView.findViewById(R.id.img_thumbnail);
            holder.duration = (TextView) convertView.findViewById(R.id.tv_duration);
            holder.title = (TextView) convertView.findViewById(R.id.tv_title);
            holder.channel = (TextView) convertView.findViewById(R.id.tv_channel);
            holder.avatar = (TextView) convertView.findViewById(R.id.tv_avatar);
            convertView.setTag(holder);
        } else {
            holder = (ViewHolder) convertView.getTag();
        }

        VideoItem item = items.get(position);
        holder.title.setText(item.title);
        holder.channel.setText(item.channel);

        if (isShortsMode) {
            holder.duration.setVisibility(View.VISIBLE);
            holder.duration.setText("SHORTS");
        } else {
            if (item.duration != null && item.duration.length() > 0) {
                holder.duration.setVisibility(View.VISIBLE);
                holder.duration.setText(item.duration);
            } else {
                holder.duration.setVisibility(View.GONE);
            }

            if (holder.avatar != null) {
                String ch = item.channel != null ? item.channel.trim() : "Y";
                String initial = ch.length() > 0 ? ch.substring(0, 1).toUpperCase() : "Y";
                holder.avatar.setText(initial);
                int colorIndex = Math.abs(ch.hashCode()) % AVATAR_COLORS.length;
                GradientDrawable circle = new GradientDrawable();
                circle.setShape(GradientDrawable.OVAL);
                circle.setColor(AVATAR_COLORS[colorIndex]);
                holder.avatar.setBackgroundDrawable(circle);
            }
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
        TextView avatar;
    }
}
