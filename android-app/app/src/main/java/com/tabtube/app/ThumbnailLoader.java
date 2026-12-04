package com.tabtube.app;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.widget.ImageView;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Asynchronous thumbnail loader backed by an 8 MB LruCache<String, Bitmap>
 * and RGB_565 bitmap decoding to prevent OutOfMemoryError on 1 GB RAM tablets.
 */
public final class ThumbnailLoader {

    private static final int MAX_CACHE_BYTES = 8 * 1024 * 1024; // 8 MB cap

    private final LruCache<String, Bitmap> memoryCache;
    private final ExecutorService executor;
    private final Handler mainHandler;

    public ThumbnailLoader() {
        this.memoryCache = new LruCache<String, Bitmap>(MAX_CACHE_BYTES) {
            @Override
            protected int sizeOf(String key, Bitmap value) {
                return value.getByteCount();
            }
        };
        this.executor = Executors.newFixedThreadPool(3);
        this.mainHandler = new Handler(Looper.getMainLooper());
    }

    public void load(final String proxiedUrl, final ImageView imageView) {
        imageView.setTag(proxiedUrl);

        if (proxiedUrl == null || proxiedUrl.length() == 0) {
            imageView.setImageDrawable(null);
            return;
        }

        Bitmap cached = memoryCache.get(proxiedUrl);
        if (cached != null && !cached.isRecycled()) {
            imageView.setImageBitmap(cached);
            return;
        }

        imageView.setImageDrawable(null);

        executor.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    Map<String, String> headers = new HashMap<String, String>();
                    headers.put("User-Agent", "TabTube-Android/" + BuildConfig.VERSION_NAME);
                    byte[] imageBytes = NetworkUtils.getBytes(proxiedUrl, headers);

                    BitmapFactory.Options options = new BitmapFactory.Options();
                    options.inPreferredConfig = Bitmap.Config.RGB_565;
                    options.inDither = true;
                    final Bitmap bitmap = BitmapFactory.decodeByteArray(imageBytes, 0, imageBytes.length, options);

                    if (bitmap != null) {
                        memoryCache.put(proxiedUrl, bitmap);
                        mainHandler.post(new Runnable() {
                            @Override
                            public void run() {
                                Object currentTag = imageView.getTag();
                                if (proxiedUrl.equals(currentTag)) {
                                    imageView.setImageBitmap(bitmap);
                                }
                            }
                        });
                    }
                } catch (Exception ignored) {
                    // Keep placeholder drawable on network or decode failure.
                }
            }
        });
    }

    public void clearCache() {
        memoryCache.evictAll();
    }

    public void shutdown() {
        executor.shutdownNow();
        memoryCache.evictAll();
    }
}
