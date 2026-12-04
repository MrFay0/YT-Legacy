package com.tabtube.app;

import android.content.Context;
import android.util.AttributeSet;
import android.widget.FrameLayout;

/**
 * Pure API 16 FrameLayout that strictly enforces a true 9:16 vertical Shorts aspect ratio
 * based on measured width, cropping out horizontal sidebars cleanly with centerCrop.
 */
public final class AspectRatio9x16Layout extends FrameLayout {

    public AspectRatio9x16Layout(Context context) {
        super(context);
    }

    public AspectRatio9x16Layout(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    public AspectRatio9x16Layout(Context context, AttributeSet attrs, int defStyle) {
        super(context, attrs, defStyle);
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int width = MeasureSpec.getSize(widthMeasureSpec);
        if (width > 0) {
            int height = (width * 16) / 9;
            super.onMeasure(
                    MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY)
            );
        } else {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec);
        }
    }
}
