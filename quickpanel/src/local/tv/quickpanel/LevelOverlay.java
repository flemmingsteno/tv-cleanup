package local.tv.quickpanel;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;

/**
 * Small see-through level bar (0..100) styled like the TV's own volume popup: number on top,
 * thin vertical track, sun icon at the bottom, right edge, vertically centred. Must be shown from
 * an AccessibilityService (uses TYPE_ACCESSIBILITY_OVERLAY, so no overlay permission is needed).
 */
class LevelOverlay extends View {
    static final long HIDE_AFTER_MS = 2500;
    static final int BG = 0x8C000000; // 55% black (user-tuned to match the volume bar on the real panel)

    final WindowManager wm;
    final Handler handler = new Handler(Looper.getMainLooper());
    final Runnable hide = this::hide;
    final Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG), track = new Paint(Paint.ANTI_ALIAS_FLAG),
            fill = new Paint(Paint.ANTI_ALIAS_FLAG), text = new Paint(Paint.ANTI_ALIAS_FLAG),
            icon = new Paint(Paint.ANTI_ALIAS_FLAG);
    final float dp;
    int level;
    float fade; // 0..1, applied to every paint in onDraw
    boolean shown;

    LevelOverlay(Context c) {
        super(c);
        wm = c.getSystemService(WindowManager.class);
        dp = c.getResources().getDisplayMetrics().density;
        bg.setColor(BG);
        track.setColor(0x66FFFFFF);
        fill.setColor(0xFFFFFFFF);
        text.setColor(0xFFFFFFFF);
        text.setTextAlign(Paint.Align.CENTER);
        text.setTextSize(17 * dp);
        icon.setColor(0xFFFFFFFF);
        icon.setStrokeWidth(1.6f * dp);
        icon.setStrokeCap(Paint.Cap.ROUND);
    }

    // Window is two slots wide (volume-bar slot on the right + one to its left). The panel is drawn in
    // the right slot; `slot` slides it left (beside the volume bar), `enter` is the show/hide motion.
    static final float PANEL_DP = 44, GAP_DP = 8, EDGE_DP = 41; // TV volume bar: 41dp from edge, 44dp wide
    static final long SLIDE_MS = 220;
    // Same as SystemUI's volume dialog on TV: config_dialogShow/HideAnimationDurationMs (television)
    static final long SHOW_MS = 600, HIDE_MS = 400, REPLACE_MS = 120;
    boolean beside;
    float slot, enter;            // px offsets, combined into translationX (enter unused: volume bar only fades)
    android.animation.ValueAnimator slotAnim, enterAnim;

    void applyOffsets() { setTranslationX(slot + enter); }

    /** @param besideVolume sit next to the TV's volume bar instead of on top of it */
    void show(int value, boolean besideVolume) {
        level = Math.max(0, Math.min(100, value));
        invalidate();
        if (!shown) {
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    Math.round((2 * PANEL_DP + GAP_DP) * dp), Math.round(200 * dp),
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.END | Gravity.CENTER_VERTICAL;
            lp.x = Math.round(EDGE_DP * dp);
            beside = besideVolume;
            slot = beside ? -(PANEL_DP + GAP_DP) * dp : 0;
            fade = 0; // invisible from the very first frame
            try { wm.addView(this, lp); shown = true; } catch (Exception e) {
                android.util.Log.w("QuickPanel", "overlay failed", e);
                return;
            }
            applyOffsets();
            animateEnter(true);
        } else {
            if (hiding) animateEnter(true); // pressed again while fading out: come back
            setBeside(besideVolume);
        }
        handler.removeCallbacks(hide);
        handler.postDelayed(hide, HIDE_AFTER_MS);
    }

    boolean hiding;

    /** Volume-dialog style fade in/out. A view animation, so it ignores the TV's 0.5x window-animation scale. */
    void animateEnter(boolean in) { animateEnter(in, in ? SHOW_MS : HIDE_MS); }

    void animateEnter(boolean in, long duration) {
        hiding = !in;
        if (enterAnim != null) enterAnim.cancel();
        float startA = fade, endA = in ? 1 : 0;
        enterAnim = android.animation.ValueAnimator.ofFloat(0, 1);
        enterAnim.setDuration(duration);
        enterAnim.setInterpolator(in ? new LogDecelerate() : new LogAccelerate());
        enterAnim.addUpdateListener(va -> {
            float f = (float) va.getAnimatedValue();
            fade = startA + (endA - startA) * f;
            invalidate();
        });
        if (!in) enterAnim.addListener(new android.animation.AnimatorListenerAdapter() {
            boolean cancelled;
            @Override public void onAnimationCancel(android.animation.Animator a) { cancelled = true; }
            @Override public void onAnimationEnd(android.animation.Animator a) { if (!cancelled) remove(); }
        });
        enterAnim.start();
    }

    /** Slide next to (or back onto) the volume bar's spot, if currently visible. */
    void setBeside(boolean b) {
        if (!shown || b == beside) return;
        beside = b;
        if (slotAnim != null) slotAnim.cancel();
        slotAnim = android.animation.ValueAnimator.ofFloat(slot, b ? -(PANEL_DP + GAP_DP) * dp : 0);
        slotAnim.setDuration(SLIDE_MS);
        slotAnim.setInterpolator(new android.view.animation.DecelerateInterpolator());
        slotAnim.addUpdateListener(va -> { slot = (float) va.getAnimatedValue(); applyOffsets(); });
        slotAnim.start();
    }

    /** Fade out (like the volume bar). */
    void hide() {
        handler.removeCallbacks(hide);
        if (shown && !hiding) animateEnter(false);
    }

    /** Get out of the way instantly: the TV's volume bar is taking this spot. */
    void hideFast() {
        handler.removeCallbacks(hide);
        if (enterAnim != null) enterAnim.cancel();
        remove(); // gone instantly, no fade
    }

    void remove() {
        if (slotAnim != null) slotAnim.cancel();
        hiding = false;
        if (shown) { try { wm.removeView(this); } catch (Exception ignored) { } shown = false; }
    }

    /** SystemUI's LogDecelerateInterpolator(400, 1.4, 0), used for the volume dialog's show. */
    static class LogDecelerate implements android.animation.TimeInterpolator {
        static float log(float t) { return 1 - (float) Math.pow(400, -t) + 1.4f * t; }
        public float getInterpolation(float t) { return log(t) / log(1); }
    }
    /** SystemUI's LogAccelerateInterpolator(100, 0), used for the volume dialog's dismiss. */
    static class LogAccelerate implements android.animation.TimeInterpolator {
        static float log(float t) { return 1 - (float) Math.pow(100, -t); }
        public float getInterpolation(float t) { return 1 - log(1 - t) / log(1); }
    }

    static void alpha(Paint p, int argb, float f) { p.setColor(argb); p.setAlpha(Math.round((argb >>> 24) * f)); }

    @Override protected void onDraw(Canvas c) {
        alpha(bg, BG, fade); alpha(track, 0x66FFFFFF, fade); alpha(fill, 0xFFFFFFFF, fade);
        alpha(text, 0xFFFFFFFF, fade); alpha(icon, 0xFFFFFFFF, fade);
        float h = getHeight(), left = getWidth() - PANEL_DP * dp;
        c.translate(left, 0);
        float w = PANEL_DP * dp, cx = w / 2;
        c.drawRect(0, 0, w, h, bg);

        // number
        c.drawText(String.valueOf(level), cx, 29 * dp, text);

        // vertical track, filled from the bottom
        float top = 46 * dp, bottom = 154 * dp, half = 2 * dp;
        c.drawRoundRect(new RectF(cx - half, top, cx + half, bottom), half, half, track);
        float y = bottom - (bottom - top) * level / 100f;
        c.drawRoundRect(new RectF(cx - half, y, cx + half, bottom), half, half, fill);

        // sun icon
        float iy = 180 * dp, r = 3.6f * dp, r1 = 6 * dp, r2 = 8.4f * dp;
        icon.setStyle(Paint.Style.FILL);
        c.drawCircle(cx, iy, r, icon);
        for (int i = 0; i < 8; i++) {
            double a = Math.PI / 4 * i;
            float dx = (float) Math.cos(a), dy = (float) Math.sin(a);
            c.drawLine(cx + dx * r1, iy + dy * r1, cx + dx * r2, iy + dy * r2, icon);
        }
    }
}
