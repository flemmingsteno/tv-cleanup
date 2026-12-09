package local.tv.hjem;

import android.accessibilityservice.AccessibilityService;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Our own volume bar. Sony only draws its bar for HDMI when the number comes back from the amplifier over CEC;
 * with the TV's CEC volume switched off (Wi-Fi volume) it shows nothing, so we draw one: an accessibility overlay
 * (no extra permission), on top of every app, gone 2.5 s after the last change.
 */
final class VolumeBar {
    static AccessibilityService svc;          // set by KeyService
    static final Handler ui = new Handler(Looper.getMainLooper());
    static final long SHOW_MS = 2500;
    static View root;
    static TextView num;
    static View fill;
    static ImageView icon;
    static int trackW;

    static void show(int vol, boolean muted) { ui.post(() -> draw(vol, muted)); }

    // Sony's own bar, measured from a screenshot (1920x1080): speaker icon + big number + "Lydsystem" bottom left,
    // over a black band along the bottom edge holding a thin grey track with a thicker white fill.
    static final int TOP = 940, BAND = 1042, TRACK_X0 = 60, TRACK_X1 = 885; // TOP: where the mist starts
    static View track;

    private static void draw(int vol, boolean muted) {
        if (svc == null) return;
        float k = svc.getResources().getDisplayMetrics().widthPixels / 1920f;
        if (root == null) {
            FrameLayout box = new FrameLayout(svc);
            // the "mist": black rising from the band and fading out upwards, so the number reads on any picture
            // darkest bottom left behind the number, fading out both upwards and to the right
            final float kk = k;
            View mist = new View(svc) {
                final android.graphics.Paint v = new android.graphics.Paint(), h = new android.graphics.Paint();
                @Override protected void onDraw(android.graphics.Canvas c) {
                    int w = getWidth(), ht = getHeight();
                    v.setShader(new android.graphics.LinearGradient(0, 0, 0, ht,
                            new int[]{0x00000000, 0x99000000, 0xE6000000, 0xF0000000}, new float[]{0f, .4f, .73f, 1f},
                            android.graphics.Shader.TileMode.CLAMP));
                    h.setShader(new android.graphics.LinearGradient(400 * kk, 0, 1300 * kk, 0,
                            0xFF000000, 0x00000000, android.graphics.Shader.TileMode.CLAMP));
                    h.setXfermode(new android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DST_IN));
                    int l = c.saveLayer(0, 0, w, ht, null);
                    c.drawRect(0, 0, w, ht, v);
                    c.drawRect(0, 0, w, ht, h);
                    c.restoreToCount(l);
                }
            };
            box.addView(mist, new FrameLayout.LayoutParams(-1, -1)); // no black strip: the mist runs to the bottom edge
            trackW = px(TRACK_X1 - TRACK_X0, k);
            track = new View(svc);
            track.setBackgroundColor(0x99FFFFFF);
            FrameLayout.LayoutParams tlp = new FrameLayout.LayoutParams(trackW, Math.max(1, px(2, k)));
            tlp.leftMargin = px(TRACK_X0, k);
            tlp.topMargin = px(1061 - TOP, k);
            box.addView(track, tlp);
            fill = new View(svc);
            fill.setBackgroundColor(Color.WHITE);
            FrameLayout.LayoutParams flp = new FrameLayout.LayoutParams(0, px(6, k));
            flp.leftMargin = px(TRACK_X0, k);
            flp.topMargin = px(1059 - TOP, k);
            box.addView(fill, flp);
            LinearLayout row = new LinearLayout(svc);
            row.setGravity(Gravity.BOTTOM);
            icon = new ImageView(svc);
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(px(40, k), px(40, k));
            ilp.bottomMargin = px(4, k);
            row.addView(icon, ilp);
            num = new TextView(svc);
            num.setTextColor(Color.WHITE);
            num.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, px(54, k));
            num.setIncludeFontPadding(false);
            LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(-2, -2);
            nlp.leftMargin = px(4, k);
            row.addView(num, nlp);
            TextView label = new TextView(svc);
            label.setText("Lydsystem");
            label.setTextColor(Color.WHITE);
            label.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, px(28, k));
            label.setIncludeFontPadding(false);
            LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(-2, -2);
            llp.leftMargin = px(16, k);
            llp.bottomMargin = px(6, k);
            row.addView(label, llp);
            // wraps the big number (no clipping); sits just above the band like Sony's
            FrameLayout.LayoutParams rlp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.START);
            rlp.leftMargin = px(64, k);
            rlp.bottomMargin = px(1080 - BAND + 8, k);
            box.addView(row, rlp);
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(-1, px(1080 - TOP, k),
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.BOTTOM | Gravity.START;
            try {
                ((WindowManager) svc.getSystemService(android.content.Context.WINDOW_SERVICE)).addView(box, lp);
            } catch (Exception e) { android.util.Log.w(BluOS.TAG, "bar: " + e); return; }
            root = box;
            root.setAlpha(0f); // Sony's: appears with a near-instant fade, leaves by gliding down
        }
        int v = Math.max(0, Math.min(100, vol));
        icon.setImageResource(muted ? R.drawable.ic_vol_off : R.drawable.ic_vol);
        num.setText(String.valueOf(v));
        FrameLayout.LayoutParams flp = (FrameLayout.LayoutParams) fill.getLayoutParams();
        flp.width = muted ? 0 : Math.round(trackW * v / 100f);
        fill.setLayoutParams(flp);
        root.animate().cancel();
        root.setTranslationY(0);
        root.animate().alpha(1f).setDuration(80).start();
        ui.removeCallbacks(hide);
        ui.postDelayed(hide, SHOW_MS);
    }

    static final Runnable hide = () -> {
        if (root == null) return;
        View r = root;
        r.animate().translationY(r.getHeight()).setDuration(200)
                .setInterpolator(new android.view.animation.AccelerateInterpolator()).withEndAction(() -> {
            try { ((WindowManager) svc.getSystemService(android.content.Context.WINDOW_SERVICE)).removeView(r); }
            catch (Exception ignored) { }
            if (root == r) root = null;
        }).start();
    };

    private static int px(float v, float k) { return Math.round(v * k); }
}
