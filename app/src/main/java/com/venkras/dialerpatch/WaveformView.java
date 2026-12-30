package com.venkras.dialerpatch;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;

import com.google.android.material.color.MaterialColors;

/** A zoomable time window. The lower rail always represents the entire recording. */
public final class WaveformView extends View {
    interface Listener { void change(int part, long ms, boolean finished); }
    private final Paint ink = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float dp = getResources().getDisplayMetrics().density;
    private final int primary, surface, muted, text, tint;
    private int[] peaks;
    private int maximum;
    private long duration, start, end, position;
    private double left, span;
    private int part;
    private double initialLeft;
    private long initialStart, initialEnd, initialCursor;
    interface CancelListener { void restore(long start, long end, long cursor); }
    private CancelListener cancelListener;
    private Listener listener;

    public WaveformView(Context context, AttributeSet attrs) {
        super(context, attrs);
        primary = MaterialColors.getColor(this, com.google.android.material.R.attr.colorPrimary);
        surface = MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnPrimary);
        muted = MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurfaceVariant);
        text = MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurface);
        tint = MaterialColors.getColor(this, com.google.android.material.R.attr.colorPrimaryContainer);
        ink.setStrokeCap(Paint.Cap.ROUND);
    }

    void bind(int[] data, long ms, Listener callback, CancelListener cancel) {
        cancelListener = cancel;
        peaks = data;
        maximum = 1;
        for (int peak : data) maximum = Math.max(peak, maximum);
        duration = ms;
        span = duration;
        listener = callback;
    }

    void display(long a, long b, long cursor, boolean follow) {
        start = a;
        end = b;
        position = cursor;
        if (follow && part == 0 && (cursor < left || cursor > left + span)) pan(cursor - span * .12);
        invalidate();
    }

    void zoom(double factor) {
        double center = position >= left && position <= left + span ? position : left + span / 2;
        span = Math.min(duration, Math.max(Math.max(100, duration / 128d), span * factor));
        pan(center - span / 2);
    }

    void centerOn(long ms) { pan(ms - span / 2); }

    private void pan(double value) {
        left = Math.max(0, Math.min(duration - span, value));
        invalidate();
    }

    private float width() { return Math.max(1, getWidth() - 32 * dp); }
    private float x(double ms) { return 16 * dp + (float) ((ms - left) / span) * width(); }
    private float bottom() { return getHeight() - 44 * dp; }

    @Override protected void onDraw(Canvas c) {
        if (peaks == null || span <= 0) return;
        float a = x(start), b = x(end), play = x(position), h = bottom();
        float l = 16 * dp, r = l + width();
        ink.setColor(tint);
        if (a < r && b > l) c.drawRoundRect(Math.max(a, l), 6 * dp, Math.min(b, r), h - 6 * dp, 8 * dp, 8 * dp, ink);
        int bars = Math.max(1, (int) (width() / (4 * dp)));
        ink.setStrokeWidth(2.4f * dp);
        for (int i = 0; i < bars; i++) {
            double ms = left + span * i / bars;
            int lo = Math.min(peaks.length - 1, (int) (ms / duration * peaks.length));
            int hi = Math.min(peaks.length, (int) ((left + span * (i + 1) / bars) / duration * peaks.length));
            int peak = peaks[lo];
            for (int k = lo + 1; k < hi; k++) peak = Math.max(peak, peaks[k]);
            float px = l + width() * (i + .5f) / bars;
            boolean selected = px >= a && px <= b;
            ink.setColor(selected && px < play ? primary : muted);
            ink.setAlpha(selected ? 255 : 85);
            float amplitude = (h / 2 - 20 * dp) * peak / maximum;
            c.drawLine(px, h / 2 - amplitude, px, h / 2 + amplitude, ink);
        }
        if (play >= l && play <= r) {
            ink.setColor(text);
            ink.setStrokeWidth(2 * dp);
            c.drawLine(play, 9 * dp, play, h - 9 * dp, ink);
            c.drawCircle(play, h / 2, 4 * dp, ink);
        }
        handle(c, a, 17 * dp);
        handle(c, b, h - 17 * dp);
        float y = h + 22 * dp;
        ink.setStrokeWidth(5 * dp);
        ink.setColor(muted);
        ink.setAlpha(70);
        c.drawLine(l, y, r, y, ink);
        ink.setColor(primary);
        c.drawLine(l + width() * (float) (left / duration), y,
            l + width() * (float) ((left + span) / duration), y, ink);
    }

    private void handle(Canvas c, float px, float y) {
        if (px < 16 * dp || px > 16 * dp + width()) return;
        ink.setColor(primary);
        ink.setStrokeWidth(2 * dp);
        c.drawLine(px, 8 * dp, px, bottom() - 8 * dp, ink);
        c.drawRoundRect(px - 10 * dp, y - 14 * dp, px + 10 * dp, y + 14 * dp, 7 * dp, 7 * dp, ink);
        ink.setColor(surface);
        c.drawLine(px, y - 5 * dp, px, y + 5 * dp, ink);
    }

    @Override public boolean onTouchEvent(MotionEvent ev) {
        if (listener == null || !isEnabled()) return false;
        int action = ev.getActionMasked();
        float px = ev.getX(), y = ev.getY();
        if (action == MotionEvent.ACTION_DOWN) {
            initialLeft = left;
            initialStart = start;
            initialEnd = end;
            initialCursor = position;
            getParent().requestDisallowInterceptTouchEvent(true);
            if (y >= bottom()) part = 4;
            else if (start >= left && start <= left + span && y < bottom() / 2 && Math.abs(px - x(start)) <= 24 * dp) part = 1;
            else if (end >= left && end <= left + span && y >= bottom() / 2 && Math.abs(px - x(end)) <= 24 * dp) part = 2;
            else part = 3;
        }
        if (part == 0) return false;
        if (action == MotionEvent.ACTION_CANCEL) {
            // Cancellation coordinates may be unrelated to the last touch.
            boolean panning = part == 4;
            part = 0;
            getParent().requestDisallowInterceptTouchEvent(false);
            if (panning) pan(initialLeft);
            else cancelListener.restore(initialStart, initialEnd, initialCursor);
            return true;
        }
        boolean done = action == MotionEvent.ACTION_UP;
        double fraction = Math.max(0, Math.min(1, (px - 16 * dp) / width()));
        if (part == 4) pan(fraction * duration - span / 2);
        else listener.change(part, Math.round(left + fraction * span), done);
        if (done) {
            part = 0;
            getParent().requestDisallowInterceptTouchEvent(false);
            performClick();
        }
        return true;
    }

    @Override public boolean performClick() { super.performClick(); return true; }
}
