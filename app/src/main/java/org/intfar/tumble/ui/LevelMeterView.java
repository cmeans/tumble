package org.intfar.tumble.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.util.AttributeSet;
import android.view.View;
import org.intfar.tumble.R;

/** A bar showing the shaking level, with a line at the trigger level. */
public final class LevelMeterView extends View {
    /** The trigger line sits this far along, leaving room to show stronger shaking. */
    private static final float TRIGGER_POSITION = 0.4f;

    private final Paint paint = new Paint();
    private final int track;
    private final int below;
    private final int above;
    private float ratio;

    @SuppressWarnings("deprecation") // The replacement needs Android 6.
    public LevelMeterView(Context context, AttributeSet attributes) {
        super(context, attributes);
        track = getResources().getColor(R.color.meter_track);
        below = getResources().getColor(R.color.accent);
        above = getResources().getColor(R.color.meter_above);
    }

    public void show(double level, int threshold) {
        ratio = (float) (level / threshold);
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float width = getWidth();
        float height = getHeight();
        paint.setColor(track);
        canvas.drawRect(0, 0, width, height, paint);
        paint.setColor(ratio >= 1 ? above : below);
        canvas.drawRect(0, 0, Math.min(1, ratio * TRIGGER_POSITION) * width, height, paint);
        paint.setColor(0xFFFFFFFF);
        float line = TRIGGER_POSITION * width;
        float half = getResources().getDisplayMetrics().density;
        canvas.drawRect(line - half, 0, line + half, height, paint);
    }
}
