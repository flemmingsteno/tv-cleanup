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

    /** The screensaver is showing (the song card over other apps stays away then). */
    static volatile boolean running;
    NowPlaying.View_ now;
    /** Slot under the photo credit in the bottom-right group: opening it pushes clock, weather and credit up. */
    FrameLayout slot;
    int slotOpen;          // its height when a song shows
    boolean songShown;
    android.animation.ValueAnimator slotAnim;
    static final long SLOT_MS = 700, SONG_FADE_MS = 700;

    /** Song starts: the group glides up, then the song fades in. Stops: it fades out, then the group glides down. */
    /** The screensaver opens with the song gliding down from the menu: the listener then only fills it in. */
    boolean intro;
    static final long GLIDE_MS = 2600;     // down into place (user: 1.7 s was a bit fast)
    static final long REST_FADE_MS = 2500, REST_DELAY_MS = 250; // user: between 2 s and 3 s


    final NowPlaying.Listener nowL = s -> {
        if (now == null) return;
        if (s != null) {
            now.bind(s);
            if (songShown || intro) return;
            songShown = true;
            slide(slotOpen, () -> now.animate().alpha(1f).setDuration(SONG_FADE_MS).start());
        } else if (songShown) {
            songShown = false;
            now.animate().cancel();
            now.animate().alpha(0f).setDuration(SONG_FADE_MS / 2).withEndAction(() -> { if (!songShown) slide(0, null); }).start();
        }
    };

    boolean leaving;

    /** Pauseskærm took the menu's photo to black / we left through black (both within a few seconds). */
    static volatile long blackStartAt, blackLeaveAt;
    static final long BLACK_OUT_MS = 300, BLACK_IN_MS = 2000;


    /** Clock, weather and photo credit as single texts/icons: each fades itself, so text shadows fade along
     *  (a faded row left its texts' shadows at full strength: they "popped", user). */
    List<View> rest() {
        List<View> out = new ArrayList<>();
        for (int i = 0; i < info.getChildCount(); i++) {
            View c = info.getChildAt(i);
            if (c == slot) continue;
            if (c instanceof android.view.ViewGroup) {
                android.view.ViewGroup g = (android.view.ViewGroup) c;
                for (int j = 0; j < g.getChildCount(); j++) out.add(g.getChildAt(j));
            } else out.add(c);
        }
        return out;
    }

    @Override public boolean dispatchKeyEvent(android.view.KeyEvent e) {
        int c = e.getKeyCode();
        if (c == android.view.KeyEvent.KEYCODE_VOLUME_UP || c == android.view.KeyEvent.KEYCODE_VOLUME_DOWN
                || c == android.view.KeyEvent.KEYCODE_VOLUME_MUTE) return super.dispatchKeyEvent(e); // volume: stay
        if (e.getAction() == android.view.KeyEvent.ACTION_DOWN && !leaving) leave();
        return true; // the key that wakes us does nothing else
    }

    /** Leaving: hand over at once (the menu is yours straight away); the menu then glides the song from where it
     *  stood here up to its own spot, on the side (user). */
    void leave() {
        leaving = true;
        // photo and the rest fade to black (the song stays), then the menu fades in from black (user)
        for (View c : rest()) { c.animate().cancel(); fadeTo(c, 0f, 0, BLACK_OUT_MS); }
        shade.animate().cancel();
        fadeTo(shade, 1f, 0, BLACK_OUT_MS);
        ui.postDelayed(() -> {
            if (songShown && now != null && now.getAlpha() > .5f && !intro) {
                int[] xy = new int[2];
                now.cover.getLocationOnScreen(xy);
                NowPlaying.dreamRight = xy[0] + now.cover.getWidth();
                NowPlaying.dreamTop = xy[1]; // on-screen position already includes any offset
                NowPlaying.dreamAt = android.os.SystemClock.uptimeMillis();
            }
            blackLeaveAt = android.os.SystemClock.uptimeMillis();
            finish();
        }, BLACK_OUT_MS);
    }

    boolean placed;

    /** Song where the menu shows it: the whole group shifts to the menu's distance from the edge (so the glide is
     *  straight down, user), the song itself up to the menu's height. */
    void placeAtMenu() {
        if (placed) return;
        placed = true;
        int[] xy = new int[2];
        now.cover.getLocationOnScreen(xy); // translations already included
        float dx = NowPlaying.homeRight - (xy[0] + now.cover.getWidth()), dy = NowPlaying.homeTop - xy[1];
        info.setTranslationX(Math.round(info.getTranslationX() + dx));
        driftX = info.getTranslationX();
        now.setTranslationY(now.getTranslationY() + dy);
        now.setAlpha(1f);
    }

    void glideIn() {
        placeAtMenu();
        now.animate().translationY(0).setDuration(GLIDE_MS)
                .setInterpolator(new android.view.animation.AccelerateDecelerateInterpolator()) // speeds up, slows into place
                .withEndAction(() -> {
                    intro = false;
                    now.widen(); // landed: the full title (only the menu shortens it, user)
                    for (View c : rest()) fadeTo(c, 1f, REST_DELAY_MS, REST_FADE_MS);
                }).start();
        fadeTo(info, INFO_ALPHA, 0, GLIDE_MS);
    }

    void slide(int to, Runnable then) {
        if (slotAnim != null) slotAnim.cancel();
        int from = slot.getLayoutParams().height;
        slotAnim = android.animation.ValueAnimator.ofInt(from, to);
        slotAnim.setDuration(SLOT_MS);
        slotAnim.setInterpolator(new android.view.animation.DecelerateInterpolator(1.5f));
        slotAnim.addUpdateListener(a -> { slot.getLayoutParams().height = (int) a.getAnimatedValue(); slot.requestLayout(); });
        if (then != null) slotAnim.addListener(new android.animation.AnimatorListenerAdapter() {
            boolean cancelled;
            @Override public void onAnimationCancel(android.animation.Animator a) { cancelled = true; }
            @Override public void onAnimationEnd(android.animation.Animator a) { if (!cancelled) then.run(); }
        });
        slotAnim.start();
    }

    @Override public void onAttachedToWindow() {
        super.onAttachedToWindow();
        setInteractive(true);    // we see the keys: a press glides the song back up to the menu, then leaves (user)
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
        // started from Pauseskærm: same photo, same brightness as the menu, no black on the way in (user).
        // blackStartAt is left to expire: the menu comes forward for a moment AFTER we start and must still see it.
        // (Tried a see-through window to hold the menu a second longer: the TV blanks the menu = black, user.)
        root.addView(shade, new FrameLayout.LayoutParams(-1, -1));

        // no offscreen layer for its 70% opacity: that would clip the song's shade to the group's box
        info = new LinearLayout(this) { @Override public boolean hasOverlappingRendering() { return false; } };
        info.setOrientation(LinearLayout.VERTICAL);
        info.setGravity(Gravity.END); // bottom right corner (user), right-aligned lines
        info.setAlpha(0);
        clock = text(110, Color.WHITE, false);
        clock.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
        info.addView(clock);
        LinearLayout wx = new LinearLayout(this) { @Override public boolean hasOverlappingRendering() { return false; } };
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
        title = outlined(text(28, Color.WHITE, false), 28); // photo name + who took it: thin outline like the song (user)
        title.setPadding(0, px(26), 0, 0);
        info.addView(title);
        who = outlined(text(22, 0xCCFFFFFF, false), 22);
        info.addView(who);
        // every line hugs the right edge and grows to the left (user)
        for (TextView t : new TextView[]{clock, title, who}) t.setGravity(Gravity.END);
        FrameLayout.LayoutParams ilp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.END);
        ilp.rightMargin = px(24); // very close to the corner (user); drift only goes inward from here
        ilp.bottomMargin = px(20);
        root.addView(info, ilp);
        // what music plays: at the bottom of the clock group (user), in a slot that opens when a song starts
        now = new NowPlaying.View_(this, k, 84, false, true); // mirrored: cover right, under the clock (user)

        now.setAlpha(0);
        int gap = px(22);
        slotOpen = gap + px(84);
        slot = new FrameLayout(this);
        slot.setClipChildren(false);
        slot.setClipToPadding(false);
        FrameLayout.LayoutParams nlp = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.END);
        nlp.topMargin = gap - now.mistPad; // the shade reaches outside the slot
        nlp.leftMargin = nlp.rightMargin = nlp.bottomMargin = -now.mistPad;
        slot.addView(now, nlp);
        info.addView(slot, new LinearLayout.LayoutParams(-1, 0)); // match like the rest: a wrap child here set the whole group to its width
        info.setClipChildren(false);
        info.setClipToPadding(false);
        root.setClipChildren(false);
        setContentView(root);
        // Start with the photo the menu is showing right now, already in the very first frame (loading it later left
        // one black frame, user saw it): no visible change at the handover
        try {
            File last = new File(getFilesDir(), "bg.jpg");
            if (last.exists()) {
                show(PhotoBuffer.decode(null, last.getPath()), Prefs.sp(this).getString("bgCredit", ""), false);
            }
        } catch (Exception ignored) { }
    }

    @Override public void onDreamingStarted() {
        super.onDreamingStarted();
        photos = Wallpapers.cached(this);
        photos = Wallpapers.mix(photos, Prefs.sp(this).getString("bgUrl", ""));
        startPhotos();
        renderWeather();
        tick.run();
        // A song showed on the menu a moment ago: it glides from there into its place here, then the rest fades in (user)
        intro = NowPlaying.shown && NowPlaying.cur != null && NowPlaying.homeSpot();
        if (intro) {
            songShown = true;
            slot.getLayoutParams().height = slotOpen;
            now.setAlpha(0f); // shown once it stands where it was on the menu (no frame in its final place first)
            for (View c : rest()) c.setAlpha(0f);
            info.setAlpha(1f); // as bright as on the menu; dims to the screensaver's level as it lands
            now.setTextMax(NowPlaying.homeTextMax); // glides down looking exactly as on the menu, widens once landed
            // stand exactly where the menu shows it from the very first frame (no blank or misplaced frame: a flash)
            now.getViewTreeObserver().addOnPreDrawListener(new android.view.ViewTreeObserver.OnPreDrawListener() {
                @Override public boolean onPreDraw() {
                    now.getViewTreeObserver().removeOnPreDrawListener(this);
                    placeAtMenu();
                    return true;
                }
            });
        }
        // place the info block somewhere, then fade it in and keep it drifting
        info.post(() -> {
            if (!intro) { // (the intro already placed the group at the menu's edge distance)
                info.setTranslationX(Math.round(randX()));
                info.setTranslationY(Math.round(randY()));
            }
            if (intro) glideIn(); else
            fadeTo(info, INFO_ALPHA, 0, 3000);
            // starts as dark as the menu (no jump), then the photo goes to full brightness: no dimming (user)
            // with the song gliding in: only once it has landed, and slowly, or it read as a flash (user)
            if (intro) fadeTo(shade, 0, 0, 4000); else fadeTo(shade, 0, 500, 1500); // intro: slowly, from the glide's start (user)
            drift();
        });
        running = true;
        NowPlaying.add(this, nowL);
        ui.postDelayed(photoTimer, PHOTO_EVERY);
        if (Weather.due(this)) bg.execute(() -> { Weather.refresh(this); ui.post(this::renderWeather); });
    }

    @Override public void onDreamingStopped() {
        super.onDreamingStopped();
        running = false;
        NowPlaying.remove(nowL);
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

    /** Which buffer slot is on screen (offline rotation goes on from it). */
    String shownSlot = "bg";

    /** Next photo: the one fetched ahead (PhotoBuffer dreamNext) if it is ready, else fetch it now. No connection:
     *  rotate through the up to 5 photos on the TV (user). Then fetch the following one in the background. */
    void nextPhoto() {
        int n = photos.size();
        Wallpapers.Photo p = n == 0 ? null : photos.get((photoIdx + 1) % n);
        Wallpapers.Photo after = n == 0 ? null : photos.get((photoIdx + 2) % n);
        bg.execute(() -> {
            boolean ok = p != null && (PhotoBuffer.has(this, PhotoBuffer.DREAM_NEXT, p.url) || PhotoBuffer.fetch(this, p, PhotoBuffer.DREAM_NEXT));
            String slot = null;
            if (ok && PhotoBuffer.move(this, PhotoBuffer.DREAM_NEXT, PhotoBuffer.DREAM_CUR)) slot = PhotoBuffer.DREAM_CUR;
            else if (!Net.online(this) || p == null) { // offline: the next of the photos already here
                int at = java.util.Arrays.asList(PhotoBuffer.ALL).indexOf(shownSlot);
                for (int k = 1; k <= PhotoBuffer.ALL.length && slot == null; k++) {
                    String c = PhotoBuffer.ALL[(at + k) % PhotoBuffer.ALL.length];
                    if (!c.equals(shownSlot) && PhotoBuffer.file(this, c).exists()) slot = c;
                }
            }
            Bitmap b = slot == null ? null : PhotoBuffer.load(this, slot);
            PhotoBuffer.Meta m = slot == null ? null : PhotoBuffer.meta(this, slot);
            String fSlot = slot;
            ui.post(() -> {
                if (ok || (p != null && Net.online(this))) photoIdx = (photoIdx + 1) % Math.max(1, photos.size()); // dead link: skip it
                if (b == null) return;
                shownSlot = fSlot;
                android.util.Log.i(PhotoBuffer.TAG, "screensaver shows " + fSlot + (ok ? "" : " (offline rotation)"));
                show(b, m != null ? m.credit : "", true);
                if (ok && after != null) bg.execute(() -> {
                    if (!PhotoBuffer.has(this, PhotoBuffer.DREAM_NEXT, after.url)) PhotoBuffer.fetch(this, after, PhotoBuffer.DREAM_NEXT);
                });
            });
        });
    }

    /** Start where the photo fetched ahead last time is (no wasted download), and fetch it if there is none. */
    void startPhotos() {
        int n = photos.size();
        if (n == 0) return;
        PhotoBuffer.Meta next = PhotoBuffer.meta(this, PhotoBuffer.DREAM_NEXT);
        int k = -1;
        if (next != null) for (int i = 0; i < n; i++) if (photos.get(i).url.equals(next.url)) { k = i; break; }
        if (k < 0) {
            String cur = Prefs.sp(this).getString("bgUrl", "");
            for (int i = 0; i < n; i++) if (photos.get(i).url.equals(cur)) { k = (i + 2) % n; break; } // past the menu's next
            if (k < 0) k = 0;
        }
        photoIdx = (k - 1 + n) % n;
        Wallpapers.Photo want = photos.get(k);
        bg.execute(() -> { if (!PhotoBuffer.has(this, PhotoBuffer.DREAM_NEXT, want.url)) PhotoBuffer.fetch(this, want, PhotoBuffer.DREAM_NEXT); });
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

    /** The same text, drawn with a thin dark outline around the letters. */
    TextView outlined(TextView t, float size) {
        TextView o = new NowPlaying.Outlined(this, Math.max(2f, size * k * .09f));
        o.setTextSize(TypedValue.COMPLEX_UNIT_PX, t.getTextSize());
        o.setTextColor(t.getCurrentTextColor());
        o.setIncludeFontPadding(false);
        o.setTypeface(t.getTypeface());
        o.setShadowLayer(size * k * .15f, 0, 0, 0x99000000);
        return o;
    }

    TextView text(float size, int color, boolean bold) {
        // no offscreen layer while fading: one ignores the group's 70% and flashes brighter (user saw it)
        TextView t = new NowPlaying.FadeText(this); // its shadow fades with it (no "pop"), no offscreen layer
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
