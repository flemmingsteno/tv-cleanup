package local.tv.hjem;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.service.dreams.DreamService;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.animation.LinearInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONObject;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Hjem's screensaver (replaces Google's Backdrop). Same photos as the menu, as bright as the end of calm mode
 * (starts at SHADE like the menu, then lifts to full brightness), with only clock, current weather and the photo's name, partly see-through.
 * OLED care: nothing stands still. The info block (bottom right) wanders slowly within a small area, and the photo
 * slowly pans/zooms and changes every few minutes.
 * Enabled with: settings put secure screensaver_components local.tv.hjem/local.tv.hjem.HjemDream
 * (back to Google's: com.google.android.backdrop/.Backdrop)
 */
public class HjemDream extends DreamService {
    /** Darkening over the photo: the same value calm mode ends at, so the handover has no jump. */
    static final float SHADE = HomeActivity.CALM_SHADE;
    static final float INFO_ALPHA = .7f;              // 30% see-through (user; was 50%)
    static final long PHOTO_EVERY = 2 * 60_000L;      // new photo every 2 min (user)
    static final Locale DA = new Locale("da", "DK");

    final Handler ui = new Handler(Looper.getMainLooper());
    final ExecutorService bg = Executors.newSingleThreadExecutor();
    final Random rnd = new Random();
    float k;
    FrameLayout root;
    ImageView bgA, bgB;
    boolean aOnTop = true;
    LinearLayout info;
    View shade;
    TextView clock, temp, desc, title, who;
    ImageView wxIcon;
    List<Wallpapers.Photo> photos = new ArrayList<>();
    int photoIdx = -1;

    @Override public void onAttachedToWindow() {
        super.onAttachedToWindow();
        setInteractive(false);   // any key wakes up
        setFullscreen(true);
        setScreenBright(true);   // dimming is done by our shade, not the backlight
        k = getResources().getDisplayMetrics().widthPixels / 1920f;

        root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        bgA = photoView();
        bgB = photoView();
        root.addView(bgB, new FrameLayout.LayoutParams(-1, -1));
        root.addView(bgA, new FrameLayout.LayoutParams(-1, -1));
        shade = new View(this);
        shade.setBackgroundColor(Color.BLACK);
        shade.setAlpha(SHADE);
        root.addView(shade, new FrameLayout.LayoutParams(-1, -1));

        info = new LinearLayout(this);
        info.setOrientation(LinearLayout.VERTICAL);
        info.setGravity(Gravity.END); // bottom right corner (user), right-aligned lines
        info.setAlpha(0);
        clock = text(110, Color.WHITE, false);
        clock.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
        info.addView(clock);
        LinearLayout wx = new LinearLayout(this);
        wx.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
        wx.setPadding(0, px(6), 0, 0);
        wxIcon = new ImageView(this);
        wx.addView(wxIcon, new LinearLayout.LayoutParams(px(58), px(58)));
        temp = text(50, Color.WHITE, false);
        temp.setPadding(px(12), 0, px(16), 0);
        wx.addView(temp);
        desc = text(28, 0xE6FFFFFF, true);
        wx.addView(desc);
        info.addView(wx);
        title = text(28, Color.WHITE, false);
        title.setPadding(0, px(26), 0, 0);
        info.addView(title);
        who = text(22, 0xCCFFFFFF, false);
        info.addView(who);
        // every line hugs the right edge and grows to the left (user)
        for (TextView t : new TextView[]{clock, title, who}) t.setGravity(Gravity.END);
        FrameLayout.LayoutParams ilp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.END);
        ilp.rightMargin = px(24); // very close to the corner (user); drift only goes inward from here
        ilp.bottomMargin = px(20);
        root.addView(info, ilp);
        setContentView(root);
    }

    @Override public void onDreamingStarted() {
        super.onDreamingStarted();
        // Start with the photo the menu is showing right now: no visible change at the handover
        try {
            File last = new File(getFilesDir(), "bg.jpg");
            if (last.exists()) {
                BitmapFactory.Options o = new BitmapFactory.Options();
                o.inPreferredConfig = Bitmap.Config.ARGB_8888;
                show(BitmapFactory.decodeFile(last.getPath(), o), Prefs.sp(this).getString("bgCredit", ""), false);
            }
        } catch (Exception ignored) { }
        photos = Wallpapers.cached(this);
        photos = Wallpapers.mix(photos, Prefs.sp(this).getString("bgUrl", ""));
        renderWeather();
        tick.run();
        // place the info block somewhere, then fade it in and keep it drifting
        info.post(() -> {
            info.setTranslationX(Math.round(randX()));
            info.setTranslationY(Math.round(randY()));
            fadeTo(info, INFO_ALPHA, 0, 3000);
            // starts as dark as the menu (no jump), then the photo goes to full brightness: no dimming (user)
            fadeTo(shade, 0, 500, 1500);
            drift();
        });
        ui.postDelayed(photoTimer, PHOTO_EVERY);
        if (Weather.due(this)) bg.execute(() -> { Weather.refresh(this); ui.post(this::renderWeather); });
    }

    @Override public void onDreamingStopped() {
        super.onDreamingStopped();
        ui.removeCallbacksAndMessages(null);
    }

    @Override public void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        ui.removeCallbacksAndMessages(null);
        bg.shutdownNow();
    }

    // ---- anti burn-in: the info block never stands still
    // Creeps 1 whole pixel per minute (on the clock's tick) toward a random spot: far too slow to see,
    // and whole pixels avoid the shimmer of text at fractional positions.
    float driftX, driftY;
    final Runnable driftStep = new Runnable() {
        @Override public void run() {
            float x = info.getTranslationX(), y = info.getTranslationY();
            if (Math.abs(driftX - x) < 1 && Math.abs(driftY - y) < 1) { driftX = Math.round(randX()); driftY = Math.round(randY()); }
            float dx = driftX - x, dy = driftY - y, d = Math.max(Math.abs(dx), Math.abs(dy));
            if (d >= 1) { // one pixel along the longer axis, the other axis in proportion (whole pixels only)
                info.setTranslationX(Math.round(x + dx / d));
                info.setTranslationY(Math.round(y + dy / d));
            }
        }
    };

    void drift() {
        driftX = info.getTranslationX();
        driftY = info.getTranslationY();
    }
    // wanders slowly around the bottom right corner (up to 50 px left, 36 px up, never off screen) so no pixel
    // shows the same thing for long
    float randX() { return -rnd.nextFloat() * px(50); }
    float randY() { return -rnd.nextFloat() * px(36); }

    final Runnable tick = new Runnable() {
        @Override public void run() {
            clock.setText(new SimpleDateFormat("HH.mm", DA).format(new Date()));
            driftStep.run(); // anti burn-in step in the same frame as the clock: the screen redraws once a minute, no more
            ui.postDelayed(this, 60_000 - System.currentTimeMillis() % 60_000 + 50);
        }
    };

    final Runnable photoTimer = new Runnable() {
        @Override public void run() { nextPhoto(); ui.postDelayed(this, PHOTO_EVERY); }
    };

    void nextPhoto() {
        if (photos.isEmpty()) return;
        photoIdx = (photoIdx + 1) % photos.size();
        Wallpapers.Photo p = photos.get(photoIdx);
        bg.execute(() -> {
            Bitmap bmp = null;
            try {
                byte[] data = Net.get(p.url);
                BitmapFactory.Options o = new BitmapFactory.Options();
                o.inPreferredConfig = Bitmap.Config.ARGB_8888;
                bmp = BitmapFactory.decodeByteArray(data, 0, data.length, o);
            } catch (Exception ignored) { }
            Bitmap shown = bmp;
            ui.post(() -> { if (shown != null) show(shown, p.credit, true); });
        });
    }

    /** Cross-fade to a photo. The photo then stands still (like Google's Backdrop): no frames drawn until the next one. */
    void show(Bitmap b, String credit, boolean fade) {
        if (b == null) return;
        ImageView in = aOnTop ? bgB : bgA, out = aOnTop ? bgA : bgB;
        in.setImageBitmap(b);
        in.bringToFront();
        in.setScaleX(1f);
        in.setScaleY(1f);
        in.setTranslationX(0);
        in.setTranslationY(0);
        shade.bringToFront(); // keep shade + info above the photos
        info.bringToFront();
        if (fade) {
            in.setAlpha(0f);
            crossFade(in, out);
        } else {
            in.setAlpha(1f);
            out.setAlpha(0f);
            out.setImageDrawable(null);
        }
        aOnTop = !aOnTop;
        setCredit(credit);
    }

    /** "Title\nFoto af Name" -> title line + name line (no "Foto af"). */
    void setCredit(String c) {
        c = c == null ? "" : c.replaceAll("(?m)^(Foto af|Photo by)\\s+", "");
        int nl = c.indexOf('\n');
        title.setText(nl < 0 ? "" : c.substring(0, nl));
        title.setVisibility(nl < 0 ? View.GONE : View.VISIBLE);
        who.setText(nl < 0 ? c : c.substring(nl + 1));
        who.setPadding(0, nl < 0 ? px(26) : px(2), 0, 0);
    }

    void renderWeather() {
        JSONObject w = Weather.cached(this);
        try {
            JSONObject c = w.getJSONObject("data").getJSONObject("current");
            int code = c.getInt("weather_code");
            WxIcon icon = new WxIcon(Weather.kind(code, c.optInt("is_day", 1) == 0));
            icon.halo = true;
            wxIcon.setImageDrawable(icon);
            temp.setText(Math.round(c.getDouble("temperature_2m")) + "°");
            desc.setText(Weather.describe(code));
            ((View) temp.getParent()).setVisibility(View.VISIBLE);
        } catch (Exception e) {
            ((View) temp.getParent()).setVisibility(View.GONE);
        }
    }

    // ---- small helpers
    ImageView photoView() {
        ImageView iv = new ImageView(this);
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        iv.setAlpha(0f);
        return iv;
    }

    TextView text(float size, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setTextSize(TypedValue.COMPLEX_UNIT_PX, size * k);
        t.setTextColor(color);
        t.setIncludeFontPadding(false);
        if (bold) t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        t.setShadowLayer(6 * k, 0, 1 * k, 0xB3000000);
        return t;
    }

    int px(float v) { return Math.round(v * k); }

    /** 2 s cross-fade between the two photo layers. */
    /** Alpha fade stepped at FADE_FPS (see crossFade), linear, after `delay` ms. */
    void fadeTo(View v, float to, long delay, long dur) {
        ui.postDelayed(new Runnable() {
            final float from = v.getAlpha();
            long t0 = -1;
            @Override public void run() {
                if (t0 < 0) t0 = android.os.SystemClock.uptimeMillis();
                float f = Math.min(1f, (android.os.SystemClock.uptimeMillis() - t0) / (float) dur);
                v.setAlpha(from + (to - from) * f);
                if (f < 1) ui.postDelayed(this, 1000 / FADE_FPS);
            }
        }, delay);
    }

    /** Photo cross-fade, stepped at FADE_FPS instead of the TV's full rate: 2 s at 30 fps looks just as smooth
     *  for a slow fade between two still photos, at half the frames (user). */
    static final int FADE_FPS = 30;
    static final long FADE_MS = 2000;
    Runnable fade;
    void crossFade(ImageView in, ImageView out) {
        Runnable old = fade;
        fade = null;
        if (old != null) { ui.removeCallbacks(old); old.run(); } // a fade still running: it sees it's superseded and ends at once
        long t0 = android.os.SystemClock.uptimeMillis();
        fade = new Runnable() {
            boolean done;
            @Override public void run() {
                if (done) return;
                float f = Math.min(1f, (android.os.SystemClock.uptimeMillis() - t0) / (float) FADE_MS);
                if (fade != this) f = 1; // superseded by a newer fade: jump to the end
                in.setAlpha(f);
                if (f < 1) { ui.postDelayed(this, 1000 / FADE_FPS); return; }
                done = true;
                out.setImageDrawable(null);
                out.setAlpha(0f);
            }
        };
        ui.post(fade);
    }
}
