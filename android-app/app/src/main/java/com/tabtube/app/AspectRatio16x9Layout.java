package com.tabtube.app;

import android.content.Context;
import android.util.AttributeSet;
import android.widget.FrameLayout;

/**
 * Pure API 16 FrameLayout that strictly enforces a true 16:9 landscape aspect ratio
 * based on measured width, matching official YouTube video thumbnails on phones and tablets.
 */
public final class AspectRatio16x9Layout extends FrameLayout {

    public AspectRatio16x9Layout(Context context) {
        super(context);
    }

    public AspectRatio16x9Layout(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    public AspectRatio16x9Layout(Context context, AttributeSet attrs, int defStyle) {
        super(context, attrs, defStyle);
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int width = MeasureSpec.getSize(widthMeasureSpec);
        if (width > 0) {
            int height = (width * 9) / 16;
            super.onMeasure(
                    MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY)
            );
        } else {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec);
        }
    }
}
