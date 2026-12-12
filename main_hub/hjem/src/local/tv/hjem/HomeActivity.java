package local.tv.hjem;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.media.tv.TvContract;
import android.media.tv.TvInputInfo;
import android.media.tv.TvInputManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.Toast;
import android.widget.FrameLayout;
import android.widget.GridLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The parents' main menu. Everything is laid out on a 1920x1080 design canvas (px) that is scaled to the screen.
 * Layout (chosen in the HTML mock-up): 3x3 apps in the centre, clock + weather top right,
 * connected inputs bottom left, four small round buttons bottom right.
 */
public class HomeActivity extends Activity {
    // Quick Panel colours
    static final int TILE_BG = 0xFF272B34, FOCUS_BG = 0xFFCFDFED, TEXT = 0xFFE3E5E8, TEXT_FOCUSED = 0xFF1B1F26;
    static final Locale DA = new Locale("da", "DK");
    static final long PHOTO_EVERY = 5 * 60 * 60_000L, // menu photo stays 5 hours (user), also across restarts
            IDLE_CALM = 30_000L, CALM_FADE = 5 * 60_000L; // OLED: start resting after 30 s, fade over 5 min (user)
    /** Shade over the photo (menu, and the screensaver uses the same so the handover has no jump). Calm mode no longer dims (user). */
    static final long ICON_FADE_OUT = 250, ICON_FADE_IN = 250, BLACK_IN_MS = 700;
    /** The menu (not the panel copy), for the panel's Pauseskærm; stopped = not visible behind the panel. */
    static java.lang.ref.WeakReference<HomeActivity> homeRef;
    boolean stopped = true;
    static final float CALM_SHADE = .10f; // user: 10% (tried 45, 35, 0)
    static final String SMARTTUBE = "org.smarttube.stable";

    final Handler ui = new Handler(Looper.getMainLooper());
    final ExecutorService bg = Executors.newSingleThreadExecutor();
    float k = 1f; // design px -> screen px

    FrameLayout root, home, overlay;
    ImageView bgA, bgB;
    View shade;
    FrameLayout grid;
    LinearLayout right, inputs, util;
    TextView clock, date, greeting, credit, toast, hint;
    LinearLayout photoBtns;
    LinearLayout wxNow, wxDays, wxHours;
    TextView wxTemp, wxDesc, wxSub;
    ImageView wxIcon;

    List<Wallpapers.Photo> photos = new ArrayList<>();
    int photoIdx = -1;
    boolean bgAOnTop = true;
    JSONObject weather;

    // edit modes
    enum Mode { HOME, EDIT, MOVE }
    Mode mode = Mode.HOME;
    int moveSlot = -1, pickSlot = -1;
    long lastKey = SystemClock.uptimeMillis();
    boolean calm;
    NowPlaying.View_ now;
    boolean nowShown;
    final NowPlaying.Listener nowL = s -> {
        if (now == null) return;
        if (s != null) now.bind(s);
        boolean show = s != null;
        if (show == nowShown) return;
        nowShown = show;
        now.animate().cancel();
        now.animate().alpha(show ? 1f : 0f).setDuration(show ? 700 : 350).start();
        noteNowSpot();
    };

    /** Just back from the screensaver by a key: the song glides from where it stood there up to here (1.7 s, the
     *  menu is usable meanwhile). */
    boolean nowGliding;

    void glideFromScreensaver() {
        if (now == null || !nowShown || NowPlaying.dreamRight < 0
                || SystemClock.uptimeMillis() - NowPlaying.dreamAt > 3000) return;
        int fromRight = NowPlaying.dreamRight, fromTop = NowPlaying.dreamTop;
        NowPlaying.dreamRight = -1;
        // takes over with the full title, as the screensaver showed it; crossfades to the menu's short one as it rises
        nowGliding = true;
        now.setTextMax(now.fullMax);
        // placed before the first frame is drawn: a post() ran after it, so the song blinked at the menu spot (user)
        now.animate().cancel();
        now.getViewTreeObserver().addOnPreDrawListener(new android.view.ViewTreeObserver.OnPreDrawListener() {
            @Override public boolean onPreDraw() {
                if (now.cover.getWidth() == 0) return true; // not laid out yet: wait for the next pass
                now.getViewTreeObserver().removeOnPreDrawListener(this);
                int[] xy = new int[2];
                now.cover.getLocationOnScreen(xy);
                xy[0] -= Math.round(now.getTranslationX());
                xy[1] -= Math.round(now.getTranslationY()); // where it rests
                now.setAlpha(1f);
                now.setTranslationX(fromRight - (xy[0] + now.cover.getWidth()));
                now.setTranslationY(fromTop - xy[1]);
                now.animate().translationX(0).translationY(0).setDuration(1700)
                        .setInterpolator(new android.view.animation.AccelerateDecelerateInterpolator())
                        .withEndAction(() -> nowGliding = false).start();
                if (NowPlaying.homeTextMax > 0) now.fadeToMax(NowPlaying.homeTextMax); // done about halfway up
                return true;
            }
        });
    }

    void placeNow() {
        if (now == null) return;
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) now.getLayoutParams();
        int top = right.getBottom() + px(18) - now.mistPad;
        if (lp.topMargin != top) { lp.topMargin = top; now.setLayoutParams(lp); }
    }

    /** Remember where the cover is on screen while a song shows (the screensaver's glide starts there). */
    /** Right edge on screen of the rightmost app tile (the grid's own frame spans the whole screen). */
    int rightmostTile(View v) {
        if (v.getVisibility() != View.VISIBLE || v.getWidth() <= 0) return 0;
        if (v.getWidth() < px(600) || !(v instanceof ViewGroup)) {
            int[] p = new int[2];
            v.getLocationOnScreen(p);
            return p[0] + v.getWidth();
        }
        int r = 0;
        ViewGroup g = (ViewGroup) v;
        for (int i = 0; i < g.getChildCount(); i++) r = Math.max(r, rightmostTile(g.getChildAt(i)));
        return r;
    }

    void noteNowSpot() {
        if (now == null || !nowShown) { NowPlaying.homeRight = -1; return; }
        int[] xy = new int[2];
        now.cover.getLocationOnScreen(xy);
        xy[0] -= Math.round(now.getTranslationX()); // its resting spot, also mid-glide
        xy[1] -= Math.round(now.getTranslationY());
        NowPlaying.homeRight = xy[0] + now.cover.getWidth();
        NowPlaying.homeTop = xy[1];
        NowPlaying.lastHomeRight = NowPlaying.homeRight;
        NowPlaying.lastHomeTop = NowPlaying.homeTop;
        NowPlaying.homeGone = 0;
        // text may reach left up to just short of the app tiles, then "…" (the cover's spot doesn't depend on it)
        int tilesRight = rightmostTile(grid);
        if (tilesRight <= 0 || xy[0] <= 0) return;
        int max = xy[0] - px(16) - (tilesRight + px(28));
        if (max > px(120)) { NowPlaying.homeTextMax = max; if (!nowGliding) now.setTextMax(max); }
    }

    // ------------------------------------------------------------------ lifecycle
    /** PanelActivity: only the settings panel, see-through, on top of whatever is playing. */
    boolean panelOnly() { return false; }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        k = getResources().getDisplayMetrics().widthPixels / 1920f;
        buildUi();
        if (!panelOnly()) homeRef = new java.lang.ref.WeakReference<>(this);
        if (panelOnly()) {
            for (int i = 0; i < root.getChildCount(); i++) {
                View x = root.getChildAt(i);
                if (x != overlay && x != toast) x.setVisibility(View.GONE);
            }
            root.setBackgroundColor(0);
            openSettings();
            return;
        }
        // Show the last photo straight away (no black screen while a new one downloads)
        try {
            java.io.File last = new java.io.File(getFilesDir(), "bg.jpg");
            if (last.exists()) {
                bgA.setImageBitmap(PhotoBuffer.decode(null, last.getPath()));
                bgA.setAlpha(1f);
                bgAOnTop = true;
                credit.setText(creditText(Prefs.sp(this).getString("bgCredit", "")));
            }
        } catch (Exception ignored) { }
        photos = Wallpapers.cached(this);
        photos = Wallpapers.mix(photos, Prefs.sp(this).getString("bgUrl", ""));
        syncPhotoIdx();
        weather = Weather.cached(this);
        renderWeather();
    }

    @Override protected void onResume() {
        super.onResume();
        if (panelOnly()) { launched = false; return; }
        NowPlaying.add(this, nowL);
        glideFromScreensaver();
        // Home pressed inside a settings screen opened from the panel over an app: that panel must not linger
        HomeActivity w = waitingPanel == null ? null : waitingPanel.get();
        if (w != null && w != this) w.finish();
        waitingPanel = null;
        try { ((TvInputManager) getSystemService(Context.TV_INPUT_SERVICE)).registerCallback(inputWatch, ui); }
        catch (Exception ignored) { }
        // Back from the screensaver/an app: full menu, and the 30 s calm countdown starts now (the key that woke
        // the screensaver never reaches us)
        endCalm(false);
        // Pauseskærm faded the tiles and the screensaver is on its way: the panel closing brings us to the front for
        // a moment first; leave the tiles faded, or they came back just before the screensaver (user)
        boolean dreamComing = SystemClock.uptimeMillis() - HjemDream.blackStartAt < 3000;
        // back from the screensaver (or anything that left them faded): a very short fade in, no pop (user)
        if (!dreamComing)
            for (View v : calmViews()) if (v.getAlpha() < 1) v.animate().alpha(1).setStartDelay(0).setDuration(ICON_FADE_IN).start();
        // left the screensaver through black: the photo fades back in from black, the tiles with it (user)
        if (!panelOnly() && SystemClock.uptimeMillis() - HjemDream.blackLeaveAt < 3000) {
            HjemDream.blackLeaveAt = 0;
            shade.animate().cancel();
            shade.setAlpha(1);
            shade.animate().alpha(CALM_SHADE).setStartDelay(0).setDuration(BLACK_IN_MS).start();
            for (View v : calmViews()) {
                v.animate().cancel();
                v.setAlpha(0);
                v.animate().alpha(1).setStartDelay(0).setDuration(BLACK_IN_MS).start();
            }
        } else if (!panelOnly() && !dreamComing && shade.getAlpha() > CALM_SHADE + .01f) { // e.g. black left by a start that failed
            shade.animate().alpha(CALM_SHADE).setStartDelay(0).setDuration(ICON_FADE_IN).start();
        }
        lastKey = SystemClock.uptimeMillis();
        // "Gammel menu" is always there: it switches the old home back on itself (Switcher via LocalAdb)
        util.getChildAt(2).setVisibility(View.VISIBLE);
        if (!Prefs.newMode(this)) { Router.go(this); finish(); return; }
        renderGrid();
        renderInputs();
        if (getCurrentFocus() == null && overlay.getVisibility() != View.VISIBLE) focusSlot(0);
        if (getIntent().getBooleanExtra("inputs", false) && inputs.getChildCount() > 0) {
            getIntent().removeExtra("inputs");
            inputs.getChildAt(0).requestFocus();
        }
        tick.run();
        // Refresh only while the TV is on; no alarms, so this never wakes the TV.
        if (Weather.due(this)) refreshWeather();
        if (Wallpapers.stale(this) || photos.isEmpty()) refreshPhotos();
        // Keep the current photo until it has been up for PHOTO_EVERY (remembered across app/TV restarts)
        long shownFor = System.currentTimeMillis() - Prefs.sp(this).getLong("bgTime", 0);
        boolean haveBg = new java.io.File(getFilesDir(), "bg.jpg").exists();
        if (!haveBg || shownFor >= PHOTO_EVERY || shownFor < 0) {
            nextPhoto();
            ui.postDelayed(photoTimer, PHOTO_EVERY);
        } else {
            ui.postDelayed(photoTimer, PHOTO_EVERY - shownFor);
        }
        ui.postDelayed(weatherTimer, Weather.REFRESH);
        ui.postDelayed(calmCheck, 500);
    }

    /** Leaving an HDMI input (PS5), the TV blanks the panel while it switches picture settings, a moment AFTER we appear:
     *  that looked like home -> black -> home. So then we stay black until it's done and fade in once. */
    static final long HDMI_SETTLE = 900;

    // ---- memory: Hjem is never cleared from memory (its remote/volume service keeps the process important), so while
    // another app is in front it lets go of its photos (the full-size picture + the GPU copy). Back home: the last photo
    // is read again from bg.jpg before the first frame (user: TV slowed down badly after 15-20 min of SmartTube; the TV
    // has 2.3 GB and was tight before Hjem)
    static final long DROP_PHOTOS_AFTER = 10_000;
    final Handler trim = new Handler(android.os.Looper.getMainLooper());
    boolean photosDropped;
    final Runnable dropPhotos = () -> {
        if (!stopped || panelOnly()) return;
        bgA.animate().cancel(); bgB.animate().cancel();
        bgA.setImageDrawable(null); bgB.setImageDrawable(null);
        photosDropped = true;
        this.photoGen++; // a download still on its way must not put a photo back while we're away
        android.util.Log.i("HjemMem", "another app in front: photos released");
    };

    void reloadPhoto() {
        try {
            java.io.File last = new java.io.File(getFilesDir(), "bg.jpg");
            if (!last.exists()) return;
            bgA.setImageBitmap(PhotoBuffer.decode(null, last.getPath()));
            bgA.setAlpha(1f);
            bgB.setAlpha(0f);
            bgAOnTop = true;
        } catch (Exception e) { android.util.Log.w("HjemMem", "reload: " + e); }
    }

    @Override protected void onStart() {
        super.onStart();
        stopped = false;
        trim.removeCallbacks(dropPhotos);
        if (photosDropped && !panelOnly()) { photosDropped = false; reloadPhoto(); }
        if (panelOnly()) return;
        if ("com.sony.dtv.tvx".equals(Bridge.takeLastOther(this))) {
            root.animate().cancel();
            root.setAlpha(0);
            root.animate().alpha(1).setStartDelay(HDMI_SETTLE).setDuration(250).start();
        } else if (root.getAlpha() < 1) { // came back some other way while still faded out
            root.animate().cancel();
            root.setAlpha(1);
        }
    }

    @Override protected void onStop() {
        super.onStop();
        stopped = true;
        if (!panelOnly()) trim.postDelayed(dropPhotos, DROP_PHOTOS_AFTER);
        if (!panelOnly() || fixing) return;
        if (launched) waitingPanel = new java.lang.ref.WeakReference<>(this); // Back from that screen returns here
        else finish(); // anything else took over (an app, the TV): don't come back to the panel
    }

    @Override protected void onPause() {
        super.onPause();
        NowPlaying.remove(nowL);
        if (NowPlaying.homeGone == 0) NowPlaying.homeGone = SystemClock.uptimeMillis(); // a screensaver may glide it on
        try { ((TvInputManager) getSystemService(Context.TV_INPUT_SERVICE)).unregisterCallback(inputWatch); }
        catch (Exception ignored) { }
        ui.removeCallbacksAndMessages(null);
        // NOT endCalm here: the screensaver fades in over the paused menu, which must stay faded (user saw a flash)
    }

    @Override protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        if (panelOnly()) { finish(); return; } // settings button again closes the panel
        if (i.getBooleanExtra("inputs", false)) { // "Indgange" from the panel over another app
            closeOverlay();
            if (inputs.getChildCount() > 0) inputs.getChildAt(0).requestFocus();
            return;
        }
        // Home pressed while we're showing: close whatever is open and go back to the start.
        closeOverlay();
        mode = Mode.HOME;
        moveSlot = -1;
        hint.setVisibility(View.GONE);
        renderGrid();
        focusSlot(0);
    }

    final Runnable tick = new Runnable() {
        @Override public void run() {
            Date now = new Date();
            clock.setText(new SimpleDateFormat("HH.mm", DA).format(now));
            date.setText(cap(new SimpleDateFormat("EEEE d. MMMM", DA).format(now)));
            int h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
            greeting.setText(h < 5 ? "God nat" : h < 10 ? "God morgen" : h < 12 ? "God formiddag"
                    : h < 18 ? "God eftermiddag" : "God aften");
            ui.postDelayed(this, 60_000 - System.currentTimeMillis() % 60_000 + 50);
        }
    };
    final Runnable photoTimer = new Runnable() {
        @Override public void run() {
            if (Wallpapers.stale(HomeActivity.this)) refreshPhotos(); // Google's collection: re-read daily
            nextPhoto();
            ui.postDelayed(this, PHOTO_EVERY);
        }
    };
    final Runnable weatherTimer = new Runnable() {
        @Override public void run() { refreshWeather(); ui.postDelayed(this, Weather.REFRESH); }
    };

    // ------------------------------------------------------------------ helpers
    int px(float design) { return Math.round(design * k); }

    /** TextView that can draw a thin dark outline under its text (readable on any photo). */
    static final class OText extends TextView {
        int outline; // 0 = off
        float outlineWidth;
        private boolean inDraw;
        OText(Context c) { super(c); }
        @Override protected void onDraw(android.graphics.Canvas c) {
            if (outline == 0) { super.onDraw(c); return; }
            inDraw = true; // setTextColor below must not trigger another draw
            android.content.res.ColorStateList keep = getTextColors();
            android.text.TextPaint p = getPaint();
            p.setStyle(android.graphics.Paint.Style.STROKE);
            p.setStrokeWidth(outlineWidth);
            p.setStrokeJoin(android.graphics.Paint.Join.ROUND);
            setTextColor(outline);
            super.onDraw(c);
            p.setStyle(android.graphics.Paint.Style.FILL);
            setTextColor(keep);
            super.onDraw(c);
            inDraw = false;
        }
        @Override public void invalidate() { if (!inDraw) super.invalidate(); }
    }

    /** Give all text and weather icons inside v the dark outline (clock + weather corner). */
    void outlineTree(View v) {
        if (v instanceof OText) {
            OText t = (OText) v;
            if (t.outline == 0) { // room for the outline, or TextView clips it at its edges
                int e = Math.round(2.5f * k);
                t.setPadding(t.getPaddingLeft() + e, t.getPaddingTop() + e, t.getPaddingRight() + e, t.getPaddingBottom() + e);
            }
            t.outline = 0x8C000000;
            t.outlineWidth = 3.5f * k;
            t.invalidate();
        }
        else if (v instanceof ImageView && ((ImageView) v).getDrawable() instanceof WxIcon) {
            ((WxIcon) ((ImageView) v).getDrawable()).halo = true; v.invalidate();
        } else if (v instanceof ViewGroup)
            for (int i = 0; i < ((ViewGroup) v).getChildCount(); i++) outlineTree(((ViewGroup) v).getChildAt(i));
    }

    TextView text(String s, float size, int color, boolean bold) {
        TextView t = new OText(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_PX, size * k);
        t.setTextColor(color);
        t.setIncludeFontPadding(false);
        if (bold) t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        t.setShadowLayer(6 * k, 0, 1 * k, 0x99000000);
        return t;
    }

    static GradientDrawable round(int color, float radius) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(radius);
        return g;
    }

    FrameLayout.LayoutParams at(float x, float y, float w, float h) {
        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(
                w < 0 ? ViewGroup.LayoutParams.WRAP_CONTENT : px(w), h < 0 ? ViewGroup.LayoutParams.WRAP_CONTENT : px(h));
        p.leftMargin = px(x);
        p.topMargin = px(y);
        return p;
    }

    FrameLayout.LayoutParams corner(int gravity, float mx, float my) {
        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, gravity);
        p.leftMargin = p.rightMargin = px(mx);
        p.topMargin = p.bottomMargin = px(my);
        return p;
    }

    void clip(View v, float radius) {
        v.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View view, Outline o) {
                o.setRoundRect(0, 0, view.getWidth(), view.getHeight(), radius * k);
            }
        });
        v.setClipToOutline(true);
    }

    static String cap(String s) { return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1); }

    void showToast(String s, long ms) {
        toast.setText(s);
        toast.setVisibility(View.VISIBLE);
        toast.animate().alpha(1).setDuration(150).start();
        ui.removeCallbacks(hideToast);
        if (ms > 0) ui.postDelayed(hideToast, ms);
    }
    final Runnable hideToast = () -> toast.animate().alpha(0).setDuration(300)
            .withEndAction(() -> toast.setVisibility(View.GONE)).start();

    /** A settings screen opened from the panel: the panel waits behind it, so Back returns to it. */
    boolean launched;
    static java.lang.ref.WeakReference<HomeActivity> waitingPanel;

    void launch(Intent... intents) {
        for (Intent i : intents) {
            if (i == null) continue;
            try {
                startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                launched = true;
                return;
            } catch (Exception ignored) { }
        }
        showToast("Kunne ikke åbne", 2500);
    }

    static Intent cmp(String pkg, String cls) { return new Intent().setComponent(new ComponentName(pkg, cls)); }

    // ------------------------------------------------------------------ apps
    static final class App { String pkg, label; ComponentName cn; }

    List<App> allApps() {
        PackageManager pm = getPackageManager();
        Map<String, App> by = new HashMap<>();
        for (ResolveInfo r : pm.queryIntentActivities(
                new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER), 0)) {
            String pkg = r.activityInfo.packageName;
            if (pkg.equals(getPackageName()) || by.containsKey(pkg)) continue;
            App a = new App();
            a.pkg = pkg;
            a.label = String.valueOf(r.loadLabel(pm));
            a.cn = new ComponentName(pkg, r.activityInfo.name);
            by.put(pkg, a);
        }
        List<App> l = new ArrayList<>(by.values());
        Collections.sort(l, (x, y) -> x.label.compareToIgnoreCase(y.label));
        return l;
    }

    App app(String pkg) {
        if (pkg == null) return null;
        for (App a : allApps()) if (a.pkg.equals(pkg)) return a;
        return null;
    }

    Drawable banner(App a) {
        if (SMARTTUBE.equals(a.pkg)) return getDrawable(R.drawable.banner_smarttube); // YouTube logo + SmartTube badge
        PackageManager pm = getPackageManager();
        try { Drawable d = pm.getActivityBanner(a.cn); if (d != null) return d; } catch (Exception ignored) { }
        try { Drawable d = pm.getApplicationBanner(a.pkg); if (d != null) return d; } catch (Exception ignored) { }
        return null;
    }

    void openApp(App a) {
        PackageManager pm = getPackageManager();
        launch(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER).setComponent(a.cn),
                pm.getLeanbackLaunchIntentForPackage(a.pkg), pm.getLaunchIntentForPackage(a.pkg));
    }

    /** A banner tile (or icon + name when the app has no banner). */
    FrameLayout appTile(App a, float w, float h) {
        FrameLayout t = new FrameLayout(this);
        t.setFocusable(true);
        t.setBackground(round(TILE_BG, 14 * k));
        clip(t, 14);
        Drawable bn = a == null ? null : banner(a);
        if (bn != null) {
            ImageView iv = new ImageView(this);
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            iv.setImageDrawable(bn);
            t.addView(iv, new FrameLayout.LayoutParams(-1, -1));
        } else if (a != null) {
            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setGravity(Gravity.CENTER);
            ImageView ic = new ImageView(this);
            try { ic.setImageDrawable(getPackageManager().getApplicationIcon(a.pkg)); } catch (Exception ignored) { }
            col.addView(ic, new LinearLayout.LayoutParams(px(h * .42f), px(h * .42f)));
            TextView l = text(a.label, h * .15f, TEXT, true);
            l.setShadowLayer(0, 0, 0, 0);
            l.setPadding(0, px(8), 0, 0);
            l.setSingleLine(true);
            l.setEllipsize(TextUtils.TruncateAt.END);
            col.addView(l);
            t.addView(col, new FrameLayout.LayoutParams(-1, -1));
        } else { // empty slot
            t.setBackground(dashed());
            TextView plus = text("+", h * .4f, 0x88FFFFFF, false);
            plus.setGravity(Gravity.CENTER);
            t.addView(plus, new FrameLayout.LayoutParams(-1, -1));
        }
        focusLook(t, 1.08f);
        return t;
    }

    GradientDrawable dashed() {
        GradientDrawable g = round(0x33000000, 14 * k);
        g.setStroke(px(3), 0x66FFFFFF, px(12), px(8));
        return g;
    }

    /** Focused: grow a little and get a white frame. */
    void focusLook(View v, float scale) {
        GradientDrawable white = new GradientDrawable();
        white.setCornerRadius(14 * k);
        white.setStroke(px(5), Color.WHITE);
        GradientDrawable dark = new GradientDrawable();
        dark.setCornerRadius(10 * k);
        dark.setStroke(px(2), 0x80000000);
        android.graphics.drawable.LayerDrawable frame = new android.graphics.drawable.LayerDrawable(new Drawable[]{white, dark});
        frame.setLayerInset(1, px(5), px(5), px(5), px(5));
        v.setOnFocusChangeListener((view, has) -> {
            if (has && gridInner != null && view.getParent() == gridInner) layoutGridHeight(slots.size());
            if (mode == Mode.MOVE) return;
            view.animate().scaleX(has ? scale : 1).scaleY(has ? scale : 1).setDuration(120).start();
            view.setForeground(has ? frame : null);
            view.setElevation(has ? 12 * k : 0);
        });
    }

    // ------------------------------------------------------------------ UI
    void buildUi() {
        root = new FrameLayout(this);
        root.setBackgroundColor(0xFF10141A);
        bgA = new ImageView(this);
        bgB = new ImageView(this);
        for (ImageView iv : new ImageView[]{bgB, bgA}) {
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            iv.setAlpha(0f);
            root.addView(iv, new FrameLayout.LayoutParams(-1, -1));
        }
        shade = new View(this);
        shade.setBackgroundColor(Color.BLACK);
        shade.setAlpha(CALM_SHADE);
        root.addView(shade, new FrameLayout.LayoutParams(-1, -1));

        home = new FrameLayout(this);
        root.addView(home, new FrameLayout.LayoutParams(-1, -1));

        // apps, centred 3x3
        grid = new FrameLayout(this);
        grid.setClipChildren(false);
        home.setClipChildren(false);
        home.addView(grid, new FrameLayout.LayoutParams(-1, -1));

        // clock + weather, top right (focusable: OK opens the detailed weather)
        right = new LinearLayout(this);
        right.setOrientation(LinearLayout.VERTICAL);
        right.setGravity(Gravity.END);
        right.setFocusable(true);
        right.setId(View.generateViewId());
        right.setPadding(px(20), px(14), px(20), px(14));
        clock = text("", 92, Color.WHITE, false);
        clock.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
        date = text("", 30, 0xDDFFFFFF, false);
        greeting = text("", 28, 0xDDFFFFFF, false);
        greeting.setPadding(0, px(12), 0, 0);
        for (TextView x : new TextView[]{clock, date, greeting}) { x.setGravity(Gravity.END); right.addView(x); }
        wxNow = new LinearLayout(this);
        wxNow.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
        wxNow.setPadding(0, px(18), 0, 0);
        wxIcon = new ImageView(this);
        wxTemp = text("", 54, Color.WHITE, false);
        wxTemp.setPadding(px(10), 0, px(16), 0);
        LinearLayout descCol = new LinearLayout(this);
        descCol.setOrientation(LinearLayout.VERTICAL);
        descCol.setGravity(Gravity.END);
        wxDesc = text("", 24, Color.WHITE, true);
        wxSub = text("", 19, 0xCCFFFFFF, false);
        wxDesc.setGravity(Gravity.END);
        wxSub.setGravity(Gravity.END);
        descCol.addView(wxDesc);
        descCol.addView(wxSub);
        wxNow.addView(wxIcon, new LinearLayout.LayoutParams(px(60), px(60)));
        wxNow.addView(wxTemp);
        wxNow.addView(descCol);
        right.addView(wxNow);
        wxDays = new LinearLayout(this);
        wxDays.setGravity(Gravity.END);
        wxDays.setPadding(0, px(10), 0, 0);
        right.addView(wxDays);
        TextView more = text("Tryk OK for mere vejr", 18, TEXT_FOCUSED, false);
        more.setShadowLayer(0, 0, 0, 0);
        more.setVisibility(View.GONE);
        more.setPadding(0, px(10), 0, 0);
        more.setGravity(Gravity.END);
        wxHours = new LinearLayout(this);
        wxHours.setGravity(Gravity.END);
        wxHours.setPadding(0, px(16), 0, 0);
        wxHours.setVisibility(View.GONE);
        // The extra part (next 12 hours + hint) slides open under the forecast when the corner is selected.
        // Its width always counts, so the box never changes width (no sideways jump); only the height animates.
        LinearLayout extraIn = new LinearLayout(this);
        extraIn.setOrientation(LinearLayout.VERTICAL);
        extraIn.setGravity(Gravity.END);
        extraIn.addView(wxHours);
        // (no "Tryk OK for mere vejr" hint: user removed it 2026-12-08)
        more.setVisibility(View.VISIBLE);
        extra = new FrameLayout(this) {
            @Override protected void onMeasure(int w, int h) {
                View c = getChildAt(0);
                int un = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
                c.measure(un, un);
                setMeasuredDimension(resolveSize(c.getMeasuredWidth(), w), resolveSize(c.getMeasuredHeight(), h));
            }
            @Override protected void onLayout(boolean ch, int l, int t, int r, int b) {
                View c = getChildAt(0);
                c.layout(r - l - c.getMeasuredWidth(), 0, r - l, c.getMeasuredHeight()); // right-aligned like the rest
            }
        };
        extra.addView(extraIn);
        extra.setAlpha(0);
        right.addView(extra, new LinearLayout.LayoutParams(-1, 0));
        right.setOnFocusChangeListener((v, has) -> {
            v.setBackground(has ? round(0x59000000, 20 * k) : null);
            more.setTextColor(0xCCFFFFFF);
            // Selected: grow ~50% (a bit bigger + the next 12 hours underneath)
            showExtra(has && weather != null);
            v.setPivotX(v.getWidth());
            v.setPivotY(0);
            v.animate().scaleX(has ? 1.05f : 1).scaleY(has ? 1.05f : 1).setDuration(280)
                    .setInterpolator(new android.view.animation.DecelerateInterpolator(1.5f)).start();
        });
        right.setOnClickListener(v -> openWeather());
        home.addView(right, corner(Gravity.TOP | Gravity.END, 52, 40));

        // inputs, bottom left, going right
        LinearLayout inBox = new LinearLayout(this);
        inBox.setOrientation(LinearLayout.VERTICAL);
        inBox.addView(text("Tilslutninger", 24, Color.WHITE, true));
        inputs = new LinearLayout(this);
        inputs.setPadding(0, px(12), 0, 0);
        inputs.setClipChildren(false);
        inBox.setClipChildren(false);
        inBox.addView(inputs);
        home.addView(inBox, corner(Gravity.BOTTOM | Gravity.START, 96, 130)); // room for the photo buttons below

        // credit for the photo, above the buttons
        credit = text("", 21, 0xCCFFFFFF, false);
        credit.setMaxWidth(px(700));
        credit.setGravity(Gravity.END);
        home.addView(credit, corner(Gravity.BOTTOM | Gravity.END, 52, 104));

        // what music plays (POWERNODE or Spotify on the TV), centred at the bottom (user)
        // what music plays: top right, under the weather (user), mirrored like the screensaver (cover right).
        // Same size as on the screensaver, which glides it down from here when it starts.
        now = new NowPlaying.View_(this, k, 84, false, true);
        now.setAlpha(0);
        FrameLayout.LayoutParams nlp = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.END);
        nlp.rightMargin = px(52 + 20) - now.mistPad; // the column's right edge (box margin + its padding)
        home.addView(now, nlp);
        // follows the weather box's bottom (it grows when selected)
        right.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> placeNow());
        now.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> noteNowSpot());

        // previous / next background photo, bottom left (same style as the round buttons on the right)
        photoBtns = new LinearLayout(this);
        photoBtns.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        photoBtns.setClipChildren(false);
        addRound(photoBtns, R.drawable.ic_photos, "Billedkategorier", v -> openPhotoCats());
        addRound(photoBtns, R.drawable.ic_prev, "Forrige billede", v -> prevPhoto());
        addRound(photoBtns, R.drawable.ic_next, "Næste billede", v -> { nextPhoto(); restartPhotoTimer(); });
        home.addView(photoBtns, corner(Gravity.BOTTOM | Gravity.START, 40, 40));
        photoBtns.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            v.setPivotX(0);
            v.setPivotY(v.getHeight());
        });
        photoBtns.setScaleX(.5f);
        photoBtns.setScaleY(.5f);

        // the four round buttons, bottom right: small until you go down to them
        util = new LinearLayout(this);
        util.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
        util.setPivotX(0);
        util.setClipChildren(false);
        addUtil(R.drawable.ic_speaker, "Genopret lyd", v -> fixSound());
        addUtil(R.drawable.ic_apps, "Alle apps", v -> openAllApps(false));
        addUtil(R.drawable.ic_old, "Gammel menu", v -> confirmOldMenu());
        addUtil(R.drawable.ic_settings, "Indstillinger", v -> openSettings());
        home.addView(util, corner(Gravity.BOTTOM | Gravity.END, 40, 40));
        util.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            v.setPivotX(v.getWidth());
            v.setPivotY(v.getHeight());
        });
        util.setScaleX(.5f);
        util.setScaleY(.5f);

        hint = text("", 26, Color.WHITE, true);
        hint.setBackground(round(0xCC000000, 40 * k));
        hint.setPadding(px(30), px(16), px(30), px(16));
        hint.setVisibility(View.GONE);
        FrameLayout.LayoutParams hp = new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER_HORIZONTAL | Gravity.BOTTOM);
        hp.bottomMargin = px(150);
        home.addView(hint, hp);

        overlay = new FrameLayout(this);
        overlay.setVisibility(View.GONE);
        root.addView(overlay, new FrameLayout.LayoutParams(-1, -1));

        toast = text("", 30, Color.WHITE, true);
        toast.setBackground(round(0xE6202630, 40 * k));
        toast.setPadding(px(40), px(22), px(40), px(22));
        toast.setVisibility(View.GONE);
        toast.setAlpha(0);
        FrameLayout.LayoutParams tp = new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER_HORIZONTAL | Gravity.TOP);
        tp.topMargin = px(60);
        root.addView(toast, tp);

        setContentView(root);
    }

    void addUtil(int icon, String label, View.OnClickListener click) { addRound(util, icon, label, click); }

    /** Round button in a row that is small until you go down to it (util bottom right, photo buttons bottom left). */
    void addRound(LinearLayout row, int icon, String label, View.OnClickListener click) {
        LinearLayout b = new LinearLayout(this);
        b.setFocusable(true);
        b.setGravity(Gravity.CENTER_VERTICAL);
        b.setBackground(round(0xB3272B34, 40 * k));
        b.setMinimumWidth(px(80));
        b.setMinimumHeight(px(80));
        b.setPadding(px(20), 0, px(20), 0);
        ImageView iv = new ImageView(this);
        iv.setImageResource(icon);
        iv.setColorFilter(TEXT);
        b.addView(iv, new LinearLayout.LayoutParams(px(40), px(40)));
        TextView t = text(label, 26, TEXT_FOCUSED, true);
        t.setShadowLayer(0, 0, 0, 0);
        t.setPadding(px(14), 0, px(6), 0);
        t.setVisibility(View.GONE);
        b.addView(t);
        b.setOnClickListener(click);
        b.setOnFocusChangeListener((v, has) -> {
            v.setBackground(round(has ? FOCUS_BG : 0xB3272B34, 40 * k));
            iv.setColorFilter(has ? TEXT_FOCUSED : TEXT);
            t.setVisibility(has ? View.VISIBLE : View.GONE);
            boolean any = row.findFocus() != null;
            row.animate().scaleX(any ? 1 : .5f).scaleY(any ? 1 : .5f).setDuration(160).start();
            if (row == util) credit.animate().translationY(any ? -px(44) : 0).setDuration(160).start(); // make room for the big buttons
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, px(80));
        if (row == util) lp.leftMargin = px(16); else lp.rightMargin = px(16);
        row.addView(b, lp);
    }

    // ------------------------------------------------------------------ app grid
    // 3 columns, as many rows as needed. Removing an app slides the following ones back one place;
    // while editing (hold OK on an app) a "+" tile at the end adds an app. More than 4 rows scroll.
    static final float TW = 280, TH = 158, GAP = 26, GRID_TOP = 150, GRID_BOTTOM = 930;
    static final String ADD = "+add";
    final List<View> slots = new ArrayList<>();
    final Map<String, View> tileByKey = new HashMap<>();
    FrameLayout gridInner;
    List<String> favs = new ArrayList<>();

    float slotX(int i) { return 960 - (3 * TW + 2 * GAP) / 2 + (i % 3) * (TW + GAP); }
    float slotY(int i) { return (i / 3) * (TH + GAP); }

    void renderGrid() {
        View f = grid.findFocus();
        int focused = f != null ? slots.indexOf(f) : -1;
        if (gridInner == null) {
            gridInner = new FrameLayout(this);
            gridInner.setClipChildren(false);
            grid.addView(gridInner, new FrameLayout.LayoutParams(-1, px(4000)));
        }
        favs = Prefs.favs(this);
        List<App> all = allApps();
        Map<String, App> byPkg = new HashMap<>();
        for (App x : all) byPkg.put(x.pkg, x);
        favs.removeIf(pkg -> !byPkg.containsKey(pkg)); // uninstalled apps drop out
        List<String> keys = new ArrayList<>(favs);
        if (mode == Mode.EDIT || mode == Mode.MOVE) keys.add(ADD); // stays put while moving, so nothing jumps

        // tiles that are gone: shrink away
        for (String key : new ArrayList<>(tileByKey.keySet())) {
            if (keys.contains(key)) continue;
            View old = tileByKey.remove(key);
            old.setFocusable(false);
            old.animate().alpha(0).scaleX(.7f).scaleY(.7f).setDuration(220)
                    .withEndAction(() -> gridInner.removeView(old)).start();
        }
        slots.clear();
        for (int i = 0; i < keys.size(); i++) {
            String key = keys.get(i);
            View t = tileByKey.get(key);
            float x = px(slotX(i)), y = px(slotY(i));
            if (t == null) { // new tile: grow in at its place
                t = key.equals(ADD) ? addTile() : appTile(byPkg.get(key), TW, TH);
                FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(px(TW), px(TH));
                lp.leftMargin = (int) x;
                lp.topMargin = (int) y;
                gridInner.addView(t, lp);
                tileByKey.put(key, t);
                t.setAlpha(0);
                t.setScaleX(.7f);
                t.setScaleY(.7f);
                t.animate().alpha(1).scaleX(1).scaleY(1).setStartDelay(120).setDuration(260).start();
            } else {
                FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) t.getLayoutParams();
                if (lp.leftMargin != (int) x || lp.topMargin != (int) y) { // moved: slide from where it was
                    float fromX = lp.leftMargin + t.getTranslationX(), fromY = lp.topMargin + t.getTranslationY();
                    lp.leftMargin = (int) x;
                    lp.topMargin = (int) y;
                    t.setLayoutParams(lp);
                    t.setTranslationX(fromX - x);
                    t.setTranslationY(fromY - y);
                    t.animate().translationX(0).translationY(0).setStartDelay(0).setDuration(320)
                            .setInterpolator(new android.view.animation.DecelerateInterpolator(1.6f)).start();
                }
            }
            final int slot = i;
            final App app = byPkg.get(key);
            if (key.equals(ADD)) {
                t.setOnClickListener(v -> { pickSlot = -1; openAllApps(true); });
                t.setOnLongClickListener(v -> true);
            } else {
                t.setOnClickListener(v -> onSlotClick(slot, app));
                t.setOnLongClickListener(v -> {
                    if (mode == Mode.HOME) enterEdit();
                    if (mode == Mode.EDIT) slotMenu(slot, app);
                    return true;
                });
            }
            // Weather box sits up and to the right: reach it with Up from the top row or Right from its end
            t.setNextFocusUpId(i < 3 ? right.getId() : View.NO_ID);
            t.setNextFocusRightId(i == Math.min(2, keys.size() - 1) ? right.getId() : View.NO_ID);
            boolean moving = mode == Mode.MOVE && i == moveSlot;
            if (moving) {
                GradientDrawable g = new GradientDrawable();
                g.setCornerRadius(14 * k);
                g.setStroke(px(6), 0xFF4FC3F7);
                t.setForeground(g);
                t.setScaleX(1.12f);
                t.setScaleY(1.12f);
                t.setElevation(16 * k);
            } else if (!t.hasFocus()) {
                t.setForeground(null);
                t.setElevation(0);
                if (t.getAlpha() == 1) { t.setScaleX(1); t.setScaleY(1); }
            }
            slots.add(t);
        }
        layoutGridHeight(keys.size());
        if (focusAfterRender >= 0) { focused = focusAfterRender; focusAfterRender = -1; }
        if (focused >= 0) focusSlot(Math.min(focused, slots.size() - 1));
    }

    /** Centre the grid vertically; with more than 4 rows keep the focused row in view. */
    void layoutGridHeight(int count) {
        int rows = Math.max(1, (count + 2) / 3);
        float h = rows * (TH + GAP) - GAP, room = GRID_BOTTOM - GRID_TOP;
        float top = h <= room ? 540 - h / 2 : GRID_TOP;
        View f = gridInner.findFocus();
        int idx = f != null ? slots.indexOf(f) : 0;
        float scroll = 0;
        if (h > room && idx >= 0) {
            float rowY = slotY(idx);
            scroll = Math.min(Math.max(0, rowY - (room - TH) / 2), h - room);
        }
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) gridInner.getLayoutParams();
        int to = px(top - scroll);
        if (lp.topMargin == to) return;
        float from = lp.topMargin + gridInner.getTranslationY();
        lp.topMargin = to;
        gridInner.setLayoutParams(lp);
        gridInner.setTranslationY(from - to);
        gridInner.animate().translationY(0).setDuration(200).start();
    }

    FrameLayout addTile() {
        FrameLayout t = new FrameLayout(this);
        t.setFocusable(true);
        t.setBackground(dashed());
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER);
        for (TextView x : new TextView[]{text("+", 64, 0xCCFFFFFF, false), text("Tilføj app", 22, 0xCCFFFFFF, false)}) {
            x.setGravity(Gravity.CENTER_HORIZONTAL);
            col.addView(x);
        }
        t.addView(col, new FrameLayout.LayoutParams(-1, -1));
        focusLook(t, 1.08f);
        return t;
    }

    void focusSlot(int i) { if (i >= 0 && i < slots.size()) slots.get(i).requestFocus(); }

    void onSlotClick(int slot, App a) {
        if (mode == Mode.MOVE) { endMove(); return; }
        if (mode == Mode.EDIT) { slotMenu(slot, a); return; }
        if (a != null) openApp(a);
    }

    static final String EDIT_HINT = "Redigerer forsiden · OK på en app for at ændre den · Tilbage når du er færdig";

    /** Edit mode: the "+" tile appears at the end; Back leaves it again. */
    void enterEdit() {
        mode = Mode.EDIT;
        hint.setText(EDIT_HINT);
        hint.setVisibility(View.VISIBLE);
        renderGrid();
    }

    void leaveEdit() {
        mode = Mode.HOME;
        hint.setVisibility(View.GONE);
        renderGrid();
    }

    void slotMenu(int slot, App a) {
        List<String[]> items = new ArrayList<>();
        List<Runnable> runs = new ArrayList<>();
        items.add(new String[]{"Flyt"}); runs.add(() -> startMove(slot));
        items.add(new String[]{"Udskift med en anden app"}); runs.add(() -> { pickSlot = slot; openAllApps(true); });
        items.add(new String[]{"Fjern fra forsiden"}); runs.add(() -> {
            List<String> f = Prefs.favs(this);
            f.remove(a.pkg);
            Prefs.setFavs(this, f);
            focusAfterRender = slot;
            renderGrid();
        });
        items.add(new String[]{"Annuller"}); runs.add(() -> focusSlot(slot));
        menu(a.label, items, runs, () -> focusSlot(slot));
    }

    int focusAfterRender = -1;

    void startMove(int slot) {
        mode = Mode.MOVE;
        moveSlot = slot;
        hint.setText("Brug pilene til at flytte · OK når du er færdig");
        hint.setVisibility(View.VISIBLE);
        renderGrid();
        focusSlot(slot);
    }

    void moveBy(int dx, int dy) {
        int to = moveSlot + dx + dy * 3;
        if (dx != 0 && (moveSlot / 3 != to / 3)) return; // left/right stays on the row
        List<String> f = Prefs.favs(this);
        if (to < 0 || to >= f.size()) return;
        Collections.swap(f, moveSlot, to);
        Prefs.setFavs(this, f);
        moveSlot = to;
        renderGrid();
        focusSlot(to);
        layoutGridHeight(slots.size());
    }

    void endMove() {
        mode = Mode.EDIT;
        hint.setText(EDIT_HINT);
        int s = moveSlot;
        moveSlot = -1;
        renderGrid();
        focusSlot(s);
    }

    /** Put an app on the front page: it goes to the end. */
    void addFav(String pkg) {
        closeOverlay();
        List<String> f = Prefs.favs(this);
        if (!f.contains(pkg)) f.add(pkg);
        Prefs.setFavs(this, f);
        renderGrid();
        if (mode == Mode.EDIT) renderGrid(); // keep "+" last
        ui.postDelayed(() -> { focusSlot(f.indexOf(pkg)); layoutGridHeight(slots.size()); }, 150);
        showToast("Tilføjet til forsiden", 2000);
    }

    // ------------------------------------------------------------------ inputs (HDMI etc.)
    /** Keep "Tilslutninger" live: a PS5 going to rest mode is reported a few seconds after we may already be
     *  on screen (e.g. right after the no-signal return), so re-draw on every input change (debounced). */
    final Runnable inputsRedraw = () -> {
        boolean had = inputs.findFocus() != null;
        renderInputs();
        if (had && inputs.getChildCount() > 0) inputs.getChildAt(0).requestFocus();
        else if (had && grid != null) grid.requestFocus();
    };
    final TvInputManager.TvInputCallback inputWatch = new TvInputManager.TvInputCallback() {
        void changed() { ui.removeCallbacks(inputsRedraw); ui.postDelayed(inputsRedraw, 500); }
        @Override public void onInputStateChanged(String id, int state) { changed(); }
        @Override public void onInputAdded(String id) { changed(); }
        @Override public void onInputRemoved(String id) { changed(); }
        @Override public void onInputUpdated(String id) { changed(); }
    };

    void renderInputs() {
        inputs.removeAllViews();
        try {
            TvInputManager tim = (TvInputManager) getSystemService(Context.TV_INPUT_SERVICE);
            List<TvInputInfo> all = tim.getTvInputList();
            Map<String, String> cec = new HashMap<>(); // names devices announce over HDMI-CEC, by port
            for (TvInputInfo info : all)
                if (info.getParentId() != null && tim.getInputState(info.getId()) == TvInputManager.INPUT_STATE_CONNECTED) {
                    CharSequence n = info.loadLabel(this);
                    if (!TextUtils.isEmpty(n)) cec.put(info.getParentId(), n.toString());
                }
            for (TvInputInfo info : all) {
                if (info.getParentId() != null || info.isHidden(this)) continue;
                if ((info.getServiceInfo().applicationInfo.flags & android.content.pm.ApplicationInfo.FLAG_SYSTEM) == 0) continue;
                String id = info.getId();
                // No TV-kanaler tile: the parents don't use the antenna/tuner (user, 2026-12-08)
                if (!info.isPassthroughInput() || info.getType() != TvInputInfo.TYPE_HDMI) continue;
                if (tim.getInputState(id) != TvInputManager.INPUT_STATE_CONNECTED) continue;
                String port = String.valueOf(info.loadLabel(this));
                CharSequence custom = info.loadCustomLabel(this);
                String name = !TextUtils.isEmpty(custom) && !custom.toString().equals(port) ? custom.toString() : cec.get(id);
                // The Bluesound sound system sits on HDMI (ARC) too: it's not something to watch
                if (name != null && name.toLowerCase(Locale.ROOT).matches(".*(powernode|bluesound|soundbar|lydanl).*")) continue;
                addInput(name != null ? name : port, name != null ? port : "", R.drawable.ic_hdmi,
                        new Intent(Intent.ACTION_VIEW, TvContract.buildChannelUriForPassthroughInput(id)));
            }
        } catch (Exception ignored) { }
        ((View) inputs.getParent()).setVisibility(inputs.getChildCount() > 0 ? View.VISIBLE : View.GONE);
    }

    void addInput(String name, String sub, int icon, Intent... intents) {
        LinearLayout t = new LinearLayout(this);
        t.setOrientation(LinearLayout.VERTICAL);
        t.setGravity(Gravity.CENTER_VERTICAL);
        t.setFocusable(true);
        t.setPadding(px(22), 0, px(22), 0);
        boolean ps = name.toLowerCase(Locale.ROOT).contains("playstation");
        int bgc = ps ? 0xFF003791 : 0xE6272B34;
        t.setBackground(round(bgc, 12 * k));
        TextView n = text(name, 26, Color.WHITE, true);
        n.setShadowLayer(0, 0, 0, 0);
        TextView s = text(sub, 18, 0xCCFFFFFF, false);
        s.setShadowLayer(0, 0, 0, 0);
        s.setPadding(0, px(6), 0, 0);
        t.addView(n);
        if (!sub.isEmpty()) t.addView(s);
        t.setOnClickListener(v -> { Bridge.send(this, Bridge.INPUT_CHOSEN); launch(intents); });
        t.setOnFocusChangeListener((v, has) -> {
            v.setBackground(round(has ? FOCUS_BG : bgc, 12 * k));
            n.setTextColor(has ? TEXT_FOCUSED : Color.WHITE);
            s.setTextColor(has ? TEXT_FOCUSED : 0xCCFFFFFF);
            v.animate().scaleX(has ? 1.06f : 1).scaleY(has ? 1.06f : 1).setDuration(120).start();
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, px(88));
        lp.rightMargin = px(18);
        t.setMinimumWidth(px(210));
        inputs.addView(t, lp);
    }

    // ------------------------------------------------------------------ backgrounds
    void refreshPhotos() {
        bg.execute(() -> {
            List<Wallpapers.Photo> fresh = Wallpapers.refresh(this);
            List<Wallpapers.Photo> mixed = Wallpapers.mix(fresh, Prefs.sp(this).getString("bgUrl", ""));
            ui.post(() -> {
                boolean first = photos.isEmpty();
                photos = mixed;
                photoIdx = -1;
                syncPhotoIdx();
                if (first && !new java.io.File(getFilesDir(), "bg.jpg").exists()) nextPhoto();
            });
        });
    }

    /** Pick which of Google's photo categories to show. Ticks toggle in place; BACK or "Færdig" applies. */
    void openPhotoCats() {
        Wallpapers.Info info = Wallpapers.info(this);
        java.util.Set<String> sel = Wallpapers.selected(this);
        java.util.Set<String> before = new java.util.LinkedHashSet<>(sel);
        FrameLayout dim = new FrameLayout(this);
        dim.setBackgroundColor(0x99000000);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(round(0xF21C2028, 24 * k));
        box.setPadding(px(28), px(26), px(28), px(20));
        TextView t = text("Billedkategorier", 30, Color.WHITE, true);
        t.setPadding(px(8), 0, 0, px(4));
        box.addView(t);
        TextView sub = text("Sidst tjekket for nye billeder: " + (info.checked > 0 ? when(info.checked) : "aldrig"),
                20, 0x99FFFFFF, false);
        sub.setShadowLayer(0, 0, 0, 0);
        sub.setPadding(px(8), 0, 0, px(10));
        box.addView(sub);
        Runnable apply = () -> {
            photoBtns.getChildAt(0).requestFocus(); // categories button
            if (sel.equals(before)) return;
            Wallpapers.setSelected(this, sel);
            photos = Wallpapers.cached(this);
            photos = Wallpapers.mix(photos, Prefs.sp(this).getString("bgUrl", ""));
            photoIdx = -1;
            syncPhotoIdx();
            if (photoIdx < 0) { nextPhoto(); restartPhotoTimer(); } // the photo on screen is from a category now off
        };
        View first = null;
        for (String[] cat : Wallpapers.CATEGORIES) {
            String id = cat[0];
            LinearLayout row = new LinearLayout(this);
            row.setFocusable(true);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(px(24), 0, px(24), 0);
            row.setBackground(round(TILE_BG, 14 * k));
            TextView name = text("", 28, TEXT, false);
            name.setShadowLayer(0, 0, 0, 0);
            int n = info.count.getOrDefault(id, 0);
            long ch = info.changed.getOrDefault(id, 0L);
            TextView meta = text(n + " billeder · " + (ch > 0 ? "nye " + when(ch)
                    : "ingen nye siden " + when(info.since)), 19, 0x99FFFFFF, false);
            meta.setShadowLayer(0, 0, 0, 0);
            TextView tick = text("", 28, TEXT, true); // own fixed column, so names line up
            tick.setShadowLayer(0, 0, 0, 0);
            name.setText(cat[1]);
            Runnable label = () -> tick.setText(sel.contains(id) ? "✓" : "");
            label.run();
            row.addView(tick, new LinearLayout.LayoutParams(px(44), -2));
            row.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
            row.addView(meta);
            row.setOnFocusChangeListener((v, has) -> {
                v.setBackground(round(has ? FOCUS_BG : TILE_BG, 14 * k));
                name.setTextColor(has ? TEXT_FOCUSED : TEXT);
                tick.setTextColor(has ? TEXT_FOCUSED : TEXT);
                meta.setTextColor(has ? 0x99000000 | (TEXT_FOCUSED & 0xFFFFFF) : 0x99FFFFFF);
            });
            row.setOnClickListener(v -> {
                if (sel.contains(id)) {
                    if (sel.size() == 1) { showToast("Vælg mindst én kategori", 2500); return; }
                    sel.remove(id);
                } else sel.add(id);
                label.run();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(px(760), px(60));
            lp.topMargin = px(6);
            box.addView(row, lp);
            if (first == null) first = row;
        }
        TextView done = text("Færdig", 28, TEXT, true);
        done.setShadowLayer(0, 0, 0, 0);
        done.setFocusable(true);
        done.setGravity(Gravity.CENTER);
        done.setBackground(round(TILE_BG, 14 * k));
        done.setOnFocusChangeListener((v, has) -> {
            v.setBackground(round(has ? FOCUS_BG : TILE_BG, 14 * k));
            ((TextView) v).setTextColor(has ? TEXT_FOCUSED : TEXT);
        });
        done.setOnClickListener(v -> { closeOverlay(); apply.run(); });
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(px(760), px(60));
        dlp.topMargin = px(12);
        box.addView(done, dlp);
        dim.addView(box, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
        showOverlay(dim, first, apply);
    }

    /** "i dag 09.45", "i går 18.02" or "9. december". */
    static String when(long ms) {
        java.util.Calendar a = java.util.Calendar.getInstance(), b = java.util.Calendar.getInstance();
        b.setTimeInMillis(ms);
        java.util.Locale da = new java.util.Locale("da", "DK");
        String hm = new java.text.SimpleDateFormat("HH.mm", da).format(b.getTime());
        if (a.get(java.util.Calendar.YEAR) == b.get(java.util.Calendar.YEAR)) {
            int d = a.get(java.util.Calendar.DAY_OF_YEAR) - b.get(java.util.Calendar.DAY_OF_YEAR);
            if (d == 0) return "i dag " + hm;
            if (d == 1) return "i går " + hm;
            return new java.text.SimpleDateFormat("d. MMMM", da).format(b.getTime());
        }
        return new java.text.SimpleDateFormat("d. MMMM yyyy", da).format(b.getTime());
    }

    /** Back one photo in the (shuffled) list. */
    void prevPhoto() {
        if (photos.isEmpty()) return;
        stepPhoto(-1);
        restartPhotoTimer();
    }

    /** A photo picked by hand stays the full PHOTO_EVERY too. */
    void restartPhotoTimer() {
        ui.removeCallbacks(photoTimer);
        ui.postDelayed(photoTimer, PHOTO_EVERY);
    }

    /** Point photoIdx at the photo on screen (saved URL), so previous/next work from it after a restart. */
    void syncPhotoIdx() {
        String url = Prefs.sp(this).getString("bgUrl", "");
        for (int i = 0; i < photos.size(); i++) if (photos.get(i).url.equals(url)) { photoIdx = i; return; }
    }

    /** Latest photo asked for: with quick presses only that one is shown (older downloads finishing later are
     *  dropped), and an older crossfade can no longer clear the newest photo (rapid presses left it black, user). */
    int photoGen;

    void nextPhoto() { stepPhoto(1); }

    /** One photo forward or back. Uses the photo fetched ahead (PhotoBuffer: menuNext / menuPrev) when it is the
     *  right one, so the change is a quick read from the TV, then fetches the following one in the background. */
    void stepPhoto(int dir) {
        if (photos.isEmpty()) return;
        int n = photos.size();
        photoIdx = ((photoIdx + dir) % n + n) % n;
        Wallpapers.Photo p = photos.get(photoIdx);
        Wallpapers.Photo after = photos.get(((photoIdx + dir) % n + n) % n);
        int gen = ++photoGen;
        String ahead = dir > 0 ? PhotoBuffer.MENU_NEXT : PhotoBuffer.MENU_PREV,
               behind = dir > 0 ? PhotoBuffer.MENU_PREV : PhotoBuffer.MENU_NEXT;
        bg.execute(() -> {
            boolean ok = PhotoBuffer.has(this, ahead, p.url) || PhotoBuffer.fetch(this, p, ahead);
            if (ok && gen == photoGen) { // (a newer press handles its own)
                PhotoBuffer.move(this, "bg", behind); // the photo on screen becomes the one to go back to
                PhotoBuffer.move(this, ahead, "bg");
            }
            Bitmap shown = ok && gen == photoGen ? PhotoBuffer.load(this, "bg") : null;
            ui.post(() -> {
                if (gen != photoGen) return; // a newer photo was picked meanwhile
                if (shown == null) {
                    if (!Net.online(this)) return; // offline: keep the photo on screen
                    photos.remove(p); // dead link: drop it and try the next one shortly
                    photoIdx -= dir;
                    if (!photos.isEmpty()) ui.postDelayed(() -> stepPhoto(dir), 2000);
                    return;
                }
                ImageView in = bgAOnTop ? bgB : bgA, out = bgAOnTop ? bgA : bgB;
                in.animate().cancel();
                out.animate().cancel(); // an unfinished fade must not end later and clear this photo
                if (out.getDrawable() != null) out.setAlpha(1f); // the photo it faded towards stays as the base
                in.bringToFront();
                shade.bringToFront();
                home.bringToFront();
                overlay.bringToFront();
                toast.bringToFront();
                in.setAlpha(0f);
                in.setImageBitmap(shown);
                in.animate().alpha(1).setDuration(1500).withEndAction(() -> {
                    if (gen != photoGen) return; // a newer photo took over: leave the layers to it
                    out.setImageDrawable(null);
                    out.setAlpha(0f);
                }).start();
                bgAOnTop = !bgAOnTop;
                credit.setText(creditText(p.credit));
                // the next one in this direction, ready before it's asked for
                bg.execute(() -> { if (gen == photoGen && !PhotoBuffer.has(this, ahead, after.url)) PhotoBuffer.fetch(this, after, ahead); });
            });
        });
    }

    // ------------------------------------------------------------------ weather
    void refreshWeather() {
        bg.execute(() -> {
            JSONObject w = Weather.refresh(this);
            ui.post(() -> { weather = w; renderWeather(); });
        });
    }

    void renderWeather() {
        boolean has = weather != null;
        wxNow.setVisibility(has ? View.VISIBLE : View.GONE);
        wxDays.setVisibility(has ? View.VISIBLE : View.GONE);
        if (!has) return;
        try {
            JSONObject d = weather.getJSONObject("data"), c = d.getJSONObject("current"), dl = d.getJSONObject("daily");
            int code = c.getInt("weather_code");
            wxIcon.setImageDrawable(new WxIcon(Weather.kind(code, c.optInt("is_day", 1) == 0)));
            wxTemp.setText(Math.round(c.getDouble("temperature_2m")) + "°");
            wxDesc.setText(Weather.describe(code));
            String sub = Weather.TOWN + " · " + Math.round(dl.getJSONArray("temperature_2m_max").getDouble(0)) + "° / "
                    + Math.round(dl.getJSONArray("temperature_2m_min").getDouble(0)) + "°";
            long age = System.currentTimeMillis() - weather.getLong("fetchedAt");
            if (age > Weather.SHOW_AGE)
                sub += "\nopdateret kl. " + new SimpleDateFormat("HH.mm", DA).format(new Date(weather.getLong("fetchedAt")));
            wxSub.setText(sub);
            renderHours(d.getJSONObject("hourly"), c.getString("time"));
            wxDays.removeAllViews();
            JSONArray time = dl.getJSONArray("time");
            for (int i = 1; i <= 3 && i < time.length(); i++) {
                LinearLayout col = new LinearLayout(this);
                col.setOrientation(LinearLayout.VERTICAL);
                col.setGravity(Gravity.CENTER_HORIZONTAL);
                TextView dn = text(cap(dayName(time.getString(i)).substring(0, 3)), 20, Color.WHITE, true);
                dn.setGravity(Gravity.CENTER_HORIZONTAL);
                col.addView(dn);
                ImageView ic = new ImageView(this);
                ic.setImageDrawable(new WxIcon(Weather.kind(dl.getJSONArray("weather_code").getInt(i), false)));
                col.addView(ic, new LinearLayout.LayoutParams(px(36), px(36)));
                TextView tt = text(Math.round(dl.getJSONArray("temperature_2m_max").getDouble(i)) + "° / "
                        + Math.round(dl.getJSONArray("temperature_2m_min").getDouble(i)) + "°", 18, 0xCCFFFFFF, false);
                tt.setGravity(Gravity.CENTER_HORIZONTAL);
                col.addView(tt);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(px(96), -2);
                wxDays.addView(col, lp);
            }
        } catch (Exception e) {
            android.util.Log.w("Hjem", "renderWeather: " + e);
            wxNow.setVisibility(View.GONE);
            wxDays.setVisibility(View.GONE);
        }
        outlineTree(right); // thin dark outline on each letter/icon (not the box), readable on bright photos
    }

    /** Next 12 hours, every 2 hours: time, icon, temperature, rain chance. */
    void renderHours(JSONObject h, String nowIso) throws Exception {
        wxHours.removeAllViews();
        JSONArray time = h.getJSONArray("time"), temp = h.getJSONArray("temperature_2m"), code = h.getJSONArray("weather_code"),
                pp = h.getJSONArray("precipitation_probability"), day = h.getJSONArray("is_day");
        int start = 0;
        for (int i = 0; i < time.length(); i++) if (time.getString(i).compareTo(nowIso.substring(0, 13)) >= 0) { start = i; break; }
        for (int s = 2; s <= 10; s += 2) { // 5 columns: keeps the box clear of the apps
            int i = start + s;
            if (i >= time.length()) break;
            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setGravity(Gravity.CENTER_HORIZONTAL);
            TextView hh = text(time.getString(i).substring(11, 13), 18, 0xCCFFFFFF, false);
            hh.setGravity(Gravity.CENTER_HORIZONTAL);
            col.addView(hh);
            ImageView ic = new ImageView(this);
            ic.setImageDrawable(new WxIcon(Weather.kind(code.getInt(i), day.optInt(i, 1) == 0)));
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(px(34), px(34));
            ilp.topMargin = px(4);
            col.addView(ic, ilp);
            TextView tt = text(Math.round(temp.getDouble(i)) + "°", 20, Color.WHITE, true);
            tt.setGravity(Gravity.CENTER_HORIZONTAL);
            col.addView(tt);
            int chance = pp.optInt(i, 0);
            TextView rp = text(chance >= 20 ? chance + "%" : " ", 15, 0xFF6EC6FF, true);
            rp.setGravity(Gravity.CENTER_HORIZONTAL);
            col.addView(rp);
            wxHours.addView(col, new LinearLayout.LayoutParams(px(64), -2));
        }
        if (right.hasFocus()) wxHours.setVisibility(View.VISIBLE);
    }

    static String dayName(String isoDate) {
        try {
            Date d = new SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).parse(isoDate);
            return new SimpleDateFormat("EEEE", DA).format(d);
        } catch (Exception e) { return isoDate; }
    }

    /** A temperature's colour relative to this week: the coldest hour gets the scale's blue, the warmest its orange. */
    static int weekColor(double t, double wMin, double wMax) {
        double f = (t - wMin) / Math.max(1, wMax - wMin);
        return Weather.tempColor(-10 + Math.max(0, Math.min(1, f)) * 35);
    }

    void openWeather() {
        if (weather == null) { showToast("Vejret kunne ikke hentes lige nu", 2500); return; }
        if (Weather.due(this)) refreshWeather(); // show what we have now, refresh quietly
        FrameLayout v = new FrameLayout(this);
        v.setBackgroundColor(0xFF101418);
        v.setFocusable(true);
        try {
            JSONObject d = weather.getJSONObject("data"), c = d.getJSONObject("current"),
                    dl = d.getJSONObject("daily"), h = d.getJSONObject("hourly");
            int code = c.getInt("weather_code");
            // now
            v.addView(text(Weather.TOWN + " · nu", 30, 0xCCFFFFFF, false), at(96, 70, -1, -1));
            ImageView big = new ImageView(this);
            big.setImageDrawable(new WxIcon(Weather.kind(code, c.optInt("is_day", 1) == 0)));
            v.addView(big, at(90, 120, 150, 150));
            TextView temp = text(Math.round(c.getDouble("temperature_2m")) + "°", 140, Color.WHITE, false);
            temp.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
            v.addView(temp, at(260, 120, -1, -1));
            LinearLayout desc = new LinearLayout(this);
            desc.setOrientation(LinearLayout.VERTICAL);
            desc.addView(text(Weather.describe(code), 38, Color.WHITE, true));
            desc.addView(text("Føles som " + Math.round(c.getDouble("apparent_temperature")) + "°", 26, 0xCCFFFFFF, false));
            desc.addView(text("I dag " + Math.round(dl.getJSONArray("temperature_2m_max").getDouble(0)) + "° / "
                    + Math.round(dl.getJSONArray("temperature_2m_min").getDouble(0)) + "°", 26, 0xCCFFFFFF, false));
            for (int i = 1; i < desc.getChildCount(); i++) desc.getChildAt(i).setPadding(0, px(10), 0, 0);
            v.addView(desc, at(470, 150, -1, -1));

            // six cards
            int dir = (int) Math.round(c.getDouble("wind_direction_10m") / 45) % 8;
            String[][] cards = {
                    {"Vind", Math.round(c.getDouble("wind_speed_10m")) + " m/s fra " + Weather.DIRS[dir]},
                    {"Vindstød", Math.round(c.getDouble("wind_gusts_10m")) + " m/s"},
                    {"Luftfugtighed", c.getInt("relative_humidity_2m") + " %"},
                    {"Nedbør i dag", String.format(DA, "%.1f mm", dl.getJSONArray("precipitation_sum").getDouble(0))},
                    {"Solopgang", dl.getJSONArray("sunrise").getString(0).substring(11, 16).replace(':', '.')},
                    {"Solnedgang", dl.getJSONArray("sunset").getString(0).substring(11, 16).replace(':', '.')}};
            for (int i = 0; i < cards.length; i++) {
                LinearLayout card = new LinearLayout(this);
                card.setOrientation(LinearLayout.VERTICAL);
                card.setBackground(round(0x14FFFFFF, 18 * k));
                card.setPadding(px(24), px(18), px(24), px(18));
                card.addView(text(cards[i][0], 22, 0xAAFFFFFF, false));
                TextView val = text(cards[i][1], 34, Color.WHITE, true);
                val.setPadding(0, px(10), 0, 0);
                card.addView(val);
                v.addView(card, at(1010 + (i % 3) * 280, 136 + (i / 3) * 124, 260, 114));
            }

            // 7 days, as columns with a temperature timeline per day
            v.addView(text("7 dage", 26, 0xAAFFFFFF, true), at(96, 380, -1, -1));
            JSONArray time = dl.getJSONArray("time"), mx = dl.getJSONArray("temperature_2m_max"),
                    mn = dl.getJSONArray("temperature_2m_min"), pp = dl.getJSONArray("precipitation_probability_max"),
                    dc = dl.getJSONArray("weather_code");
            // the week's coldest and warmest hour: the colours stretch between them (blue .. orange)
            double wMin = 99, wMax = -99;
            {
                JSONArray hd = h.getJSONArray("time"), hv = h.getJSONArray("temperature_2m");
                String first = time.getString(0), last = time.getString(Math.min(7, time.length()) - 1);
                for (int j = 0; j < hd.length(); j++) {
                    String dd = hd.getString(j).substring(0, 10);
                    if (dd.compareTo(first) < 0 || dd.compareTo(last) > 0) continue;
                    wMin = Math.min(wMin, hv.getDouble(j)); wMax = Math.max(wMax, hv.getDouble(j));
                }
                if (wMin > wMax) for (int i = 0; i < time.length(); i++) { wMin = Math.min(wMin, mn.getDouble(i)); wMax = Math.max(wMax, mx.getDouble(i)); }
            }
            for (int i = 0; i < Math.min(7, time.length()); i++) {
                float x = 96 + i * 250;
                FrameLayout col = new FrameLayout(this);
                col.setBackground(round(i == 0 ? 0x22FFFFFF : 0x10FFFFFF, 18 * k));
                TextView name = text(i == 0 ? "I dag" : cap(dayName(time.getString(i))), 24, Color.WHITE, true);
                name.setGravity(Gravity.CENTER_HORIZONTAL);
                col.addView(name, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));
                ((FrameLayout.LayoutParams) name.getLayoutParams()).topMargin = px(16);
                ImageView ic = new ImageView(this);
                ic.setImageDrawable(new WxIcon(Weather.kind(dc.getInt(i), false)));
                FrameLayout.LayoutParams ilp = new FrameLayout.LayoutParams(px(64), px(64), Gravity.CENTER_HORIZONTAL);
                ilp.topMargin = px(52);
                col.addView(ic, ilp);
                int chance = pp.optInt(i, 0);
                if (chance >= 20) {
                    TextView pc = text(chance + "%", 20, 0xFF6EC6FF, true);
                    FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(-2, -2, Gravity.END | Gravity.TOP);
                    plp.topMargin = px(56); plp.rightMargin = px(18);
                    col.addView(pc, plp);
                }
                double lo = mn.getDouble(i), hi = mx.getDouble(i);
                TextView los = text(Math.round(lo) + "°", 24, 0xCCFFFFFF, false);
                TextView his = text(Math.round(hi) + "°", 24, Color.WHITE, true);
                FrameLayout.LayoutParams l1 = new FrameLayout.LayoutParams(-2, -2, Gravity.START | Gravity.BOTTOM);
                l1.leftMargin = px(18); l1.bottomMargin = px(16);
                FrameLayout.LayoutParams l2 = new FrameLayout.LayoutParams(-2, -2, Gravity.END | Gravity.BOTTOM);
                l2.rightMargin = px(18); l2.bottomMargin = px(16);
                col.addView(los, l1);
                col.addView(his, l2);
                // timeline of the day, midnight to midnight: each spot coloured by that hour's temperature
                String date = time.getString(i);
                JSONArray ht = h.getJSONArray("time"), htemp = h.getJSONArray("temperature_2m");
                java.util.ArrayList<Integer> hc = new java.util.ArrayList<>();
                for (int j = 0; j < ht.length(); j++) if (ht.getString(j).startsWith(date)) hc.add(weekColor(htemp.getDouble(j), wMin, wMax));
                int[] cols;
                if (hc.size() >= 2) { cols = new int[hc.size()]; for (int j = 0; j < cols.length; j++) cols[j] = hc.get(j); }
                else cols = new int[]{weekColor(lo, wMin, wMax), weekColor(hi, wMin, wMax)};
                View bar = new View(this);
                GradientDrawable gd = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, cols);
                gd.setCornerRadius(4 * k);
                bar.setBackground(gd);
                FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(px(190), px(8), Gravity.CENTER_HORIZONTAL | Gravity.BOTTOM);
                blp.bottomMargin = px(56);
                col.addView(bar, blp);
                v.addView(col, at(x, 420, 230, 196));
            }

            // next 24 hours
            v.addView(text("De næste 24 timer", 26, 0xAAFFFFFF, true), at(96, 640, -1, -1));
            v.addView(new HourChart(this, h, c.getString("time")), at(96, 672, 1728, 400));
        } catch (Exception e) {
            v.addView(text("Vejret kunne ikke vises", 30, Color.WHITE, false), at(96, 96, -1, -1));
        }
        v.addView(text(Weather.attribution(weather), 18, 0x73FFFFFF, false), at(96, 30, -1, -1));
        TextView close = text("OK eller Tilbage lukker · op: skift vejrdata", 20, 0x99FFFFFF, false);
        v.addView(close, corner(Gravity.TOP | Gravity.END, 60, 30));
        v.setOnClickListener(x -> closeWeather());
        // Simple switch between DWD (TV 2's source) and DMI
        TextView sw = text("", 24, TEXT, true);
        sw.setShadowLayer(0, 0, 0, 0);
        sw.setFocusable(true);
        sw.setGravity(Gravity.CENTER);
        sw.setPadding(px(26), 0, px(26), 0);
        Runnable label = () -> sw.setText("Vejrdata: " + (Weather.useDmi(this) ? "DMI" : "DWD") + "  ⇄");
        label.run();
        sw.setBackground(round(TILE_BG, 30 * k));
        sw.setOnFocusChangeListener((x, has) -> {
            x.setBackground(round(has ? FOCUS_BG : TILE_BG, 30 * k));
            sw.setTextColor(has ? TEXT_FOCUSED : TEXT);
        });
        sw.setOnClickListener(x -> {
            Weather.setDmi(this, !Weather.useDmi(this));
            label.run();
            showToast("Henter vejret fra " + (Weather.useDmi(this) ? "DMI" : "DWD") + "…", 0);
            bg.execute(() -> {
                JSONObject w = Weather.refresh(this);
                ui.post(() -> {
                    weather = w;
                    renderWeather();
                    hideToast.run();
                    if (overlay.getVisibility() == View.VISIBLE) { openWeather(); focusSwitch(); }
                });
            });
        });
        FrameLayout.LayoutParams slp = corner(Gravity.TOP | Gravity.END, 60, 64);
        slp.height = px(56);
        v.addView(sw, slp);
        // Up/Right from the view goes to the switch, Down/Left from the switch goes back
        v.setOnKeyListener((x, code, e) -> {
            if (e.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_RIGHT) { sw.requestFocus(); return true; }
            return code == KeyEvent.KEYCODE_DPAD_DOWN || code == KeyEvent.KEYCODE_DPAD_LEFT;
        });
        sw.setOnKeyListener((x, code, e) -> {
            if (e.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (code == KeyEvent.KEYCODE_DPAD_DOWN || code == KeyEvent.KEYCODE_DPAD_LEFT) { v.requestFocus(); return true; }
            return code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_RIGHT;
        });
        wxSwitch = sw;
        boolean reopen = weatherView != null && overlay.getVisibility() == View.VISIBLE;
        if (!reopen) { // remember the corner box (as drawn, incl. its focus scale) to grow out of / shrink into
            float w = right.getWidth() * right.getScaleX(), h = right.getHeight() * right.getScaleY();
            wxBox = new float[]{right.getRight() - w, right.getTop(), right.getRight(), right.getTop() + h};
        }
        showOverlay(v, v, null);
        weatherView = v;
        // The dark background is its own layer so it can stretch from the box to full screen without squashing the text
        v.setBackground(null);
        wxBg = new View(this);
        wxBg.setBackgroundColor(0xCC101418); // 80%: the wallpaper still shows through
        overlay.addView(wxBg, 0, new FrameLayout.LayoutParams(-1, -1));
        if (reopen) return; // just switched data source: no animation
        setBoxTransform(wxBg);
        wxBg.setAlpha(.35f);
        android.view.animation.DecelerateInterpolator dec = new android.view.animation.DecelerateInterpolator(2f);
        wxBg.animate().scaleX(1).scaleY(1).alpha(1).setDuration(380).setInterpolator(dec).withLayer().start();
        v.setAlpha(0);
        v.setScaleX(.94f);
        v.setScaleY(.94f);
        v.setPivotX(wxBox[2]);
        v.setPivotY(wxBox[1]);
        v.animate().alpha(1).scaleX(1).scaleY(1).setStartDelay(140).setDuration(300).setInterpolator(dec).withLayer().start();
        home.animate().alpha(0).setDuration(260).start();
        right.animate().alpha(0).setDuration(130).start(); // the small forecast goes first, the big one replaces it
    }

    View weatherView, wxBg;
    FrameLayout extra;
    ValueAnimator extraAnim;

    void showExtra(boolean show) {
        if (extraAnim != null) extraAnim.cancel();
        View c = extra.getChildAt(0);
        wxHours.setVisibility(wxHours.getChildCount() > 0 ? View.VISIBLE : View.GONE);
        int un = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED);
        c.measure(un, un);
        int from = extra.getHeight(), to = show ? c.getMeasuredHeight() : 0;
        extraAnim = ValueAnimator.ofInt(from, to);
        extraAnim.setDuration(show ? 300 : 240); // user: keep this speed (measured 60 fps on the TV, no dropped frames)
        extraAnim.setInterpolator(new android.view.animation.DecelerateInterpolator(1.5f));
        extraAnim.addUpdateListener(a -> {
            extra.getLayoutParams().height = (int) a.getAnimatedValue();
            extra.requestLayout();
        });
        extraAnim.addListener(new android.animation.AnimatorListenerAdapter() {
            boolean cancelled;
            @Override public void onAnimationCancel(android.animation.Animator a) { cancelled = true; }
            @Override public void onAnimationEnd(android.animation.Animator a) { // open: follow later content changes
                if (show && !cancelled) { extra.getLayoutParams().height = -2; extra.requestLayout(); }
            }
        });
        extraAnim.start();
        extra.animate().alpha(show ? 1 : 0).setStartDelay(show ? 80 : 0).setDuration(show ? 260 : 150).start();
    }

    float[] wxBox; // l, t, r, b of the corner box when the forecast was opened

    /** Scale a full-screen view so it exactly covers the corner box. */
    void setBoxTransform(View bgv) {
        float W = root.getWidth(), H = root.getHeight();
        float sx = (wxBox[2] - wxBox[0]) / W, sy = (wxBox[3] - wxBox[1]) / H;
        bgv.setPivotX(wxBox[0] / (1 - sx));
        bgv.setPivotY(wxBox[1] / (1 - sy));
        bgv.setScaleX(sx);
        bgv.setScaleY(sy);
    }

    /** Close the forecast: it shrinks back into the corner box while the menu fades back in. */
    void closeWeather() {
        View v = weatherView, b = wxBg;
        weatherView = null;
        wxBg = null;
        if (v == null || b == null || wxBox == null) { closeOverlay(); right.requestFocus(); return; }
        home.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        overlay.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        onOverlayBack = null;
        right.requestFocus();
        android.view.animation.DecelerateInterpolator dec = new android.view.animation.DecelerateInterpolator(1.5f);
        v.animate().alpha(0).scaleX(.94f).scaleY(.94f).setStartDelay(0).setDuration(160).withLayer().start();
        home.animate().alpha(1).setStartDelay(60).setDuration(300).start();
        right.setAlpha(0);
        right.animate().alpha(1).setStartDelay(100).setDuration(220).start(); // comes back as the panel lands
        float W = root.getWidth(), H = root.getHeight();
        float sx = (wxBox[2] - wxBox[0]) / W, sy = (wxBox[3] - wxBox[1]) / H;
        b.setPivotX(wxBox[0] / (1 - sx));
        b.setPivotY(wxBox[1] / (1 - sy));
        b.animate().scaleX(sx).scaleY(sy).alpha(0).setDuration(340).setInterpolator(dec).withLayer()
                .withEndAction(() -> { if (weatherView == null && b.getParent() == overlay) closeOverlay(); }).start();
    }

    View wxSwitch;

    void focusSwitch() { if (wxSwitch != null) wxSwitch.requestFocus(); }

    // ------------------------------------------------------------------ overlays
    Runnable onOverlayBack;

    void showOverlay(View content, View focus, Runnable onBack) {
        overlay.removeAllViews();
        overlay.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        if (content != weatherView) { home.animate().cancel(); home.setAlpha(1); weatherView = null; wxBg = null; }
        overlay.addView(content, new FrameLayout.LayoutParams(-1, -1));
        overlay.setVisibility(View.VISIBLE);
        overlay.bringToFront();
        toast.bringToFront();
        home.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        onOverlayBack = onBack;
        if (focus != null) focus.requestFocus();
    }

    void closeOverlay() {
        overlay.removeAllViews();
        overlay.setVisibility(View.GONE);
        overlay.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        weatherView = null;
        wxBg = null;
        home.animate().cancel();
        home.setAlpha(1);
        right.setAlpha(1);
        home.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        onOverlayBack = null;
        if (panelOnly()) ui.post(() -> { if (!fixing && overlay.getVisibility() != View.VISIBLE) finish(); });
    }

    /** A small centred menu (edit menu, confirmations). */
    void menu(String title, List<String[]> items, List<Runnable> runs, Runnable onBack) {
        FrameLayout dim = new FrameLayout(this);
        dim.setBackgroundColor(0x99000000);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(round(0xF21C2028, 24 * k));
        box.setPadding(px(28), px(26), px(28), px(20));
        TextView t = text(title, 30, Color.WHITE, true);
        t.setPadding(px(8), 0, 0, px(18));
        t.setMaxWidth(px(520));
        box.addView(t);
        View first = null;
        for (int i = 0; i < items.size(); i++) {
            TextView b = text(items.get(i)[0], 28, TEXT, false);
            b.setShadowLayer(0, 0, 0, 0);
            b.setFocusable(true);
            b.setGravity(Gravity.CENTER_VERTICAL);
            b.setPadding(px(24), 0, px(24), 0);
            b.setBackground(round(TILE_BG, 14 * k));
            b.setOnFocusChangeListener((v, has) -> {
                v.setBackground(round(has ? FOCUS_BG : TILE_BG, 14 * k));
                ((TextView) v).setTextColor(has ? TEXT_FOCUSED : TEXT);
            });
            Runnable run = runs.get(i);
            b.setOnClickListener(v -> { closeOverlay(); run.run(); });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(px(520), px(76));
            lp.topMargin = px(10);
            box.addView(b, lp);
            if (first == null) first = b;
        }
        dim.addView(box, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
        showOverlay(dim, first, onBack);
    }

    static boolean switching;

    void confirmOldMenu() {
        List<String[]> items = new ArrayList<>();
        List<Runnable> runs = new ArrayList<>();
        items.add(new String[]{"Ja, skift til den gamle menu"});
        runs.add(() -> {
            if (switching) return; // already on its way: a second press must not start it again
            switching = true;
            // stays on screen the whole time (about a minute of nothing visible otherwise: parents would press again)
            showToast("Skifter til den gamle menu… vent venligst, det tager omkring et minut", 0);
            Switcher.revert(this, (ok, msg) -> {
                switching = false;
                if (!ok) { showToast("Kunne ikke skifte: " + msg, 8000); return; }
                showToast("Den gamle menu åbner nu", 3000);
                Prefs.setNewMode(this, false);
                Router.go(this);
            });
        });
        items.add(new String[]{"Nej, bliv her"});
        runs.add(() -> util.getChildAt(2).requestFocus());
        menu("Skift til den gamle menu? Alt sættes tilbage som før. (Du kan komme tilbage med appen \"Ny menu\")", items, runs,
                () -> util.getChildAt(2).requestFocus());
    }

    // ------------------------------------------------------------------ all apps
    void openAllApps(boolean pick) {
        FrameLayout v = new FrameLayout(this);
        v.setBackgroundColor(0xFF101418);
        TextView title = text(pick ? (pickSlot < 0 ? "Vælg en app til forsiden" : "Vælg en app i stedet") : "Alle apps", 44, Color.WHITE, true);
        v.addView(title, at(120, 60, -1, -1));
        if (!pick) v.addView(text("Hold OK på en app for at sætte den på forsiden", 22, 0x99FFFFFF, false), at(120, 120, -1, -1));
        ScrollView sc = new ScrollView(this);
        sc.setClipToPadding(false);
        sc.setPadding(0, px(24), 0, px(60));
        sc.setVerticalScrollBarEnabled(false);
        GridLayout g = new GridLayout(this);
        g.setColumnCount(5);
        g.setClipChildren(false);
        sc.setClipChildren(false);
        List<String> favs = Prefs.favs(this);
        View first = null;
        for (App a : allApps()) {
            FrameLayout t = appTile(a, 296, 166);
            if (favs.contains(a.pkg)) {
                TextView badge = text("På forsiden", 18, TEXT_FOCUSED, true);
                badge.setShadowLayer(0, 0, 0, 0);
                badge.setBackground(round(0xEECFDFED, 10 * k));
                badge.setPadding(px(10), px(4), px(10), px(4));
                FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.END);
                lp.rightMargin = lp.bottomMargin = px(8);
                t.addView(badge, lp);
            }
            t.setOnClickListener(x -> {
                if (pick && pickSlot < 0) addFav(a.pkg);
                else if (pick) {
                    List<String> f = Prefs.favs(this);
                    int old = f.indexOf(a.pkg);
                    if (old >= 0) f.set(old, f.get(pickSlot)); // already on the front page: swap places
                    f.set(pickSlot, a.pkg);
                    Prefs.setFavs(this, f);
                    closeOverlay();
                    renderGrid();
                    focusSlot(pickSlot);
                } else { closeOverlay(); openApp(a); }
            });
            t.setOnLongClickListener(x -> {
                if (pick) return true;
                List<String[]> items = new ArrayList<>();
                List<Runnable> runs = new ArrayList<>();
                List<String> f = Prefs.favs(this);
                if (f.contains(a.pkg)) {
                    items.add(new String[]{"Fjern fra forsiden"});
                    runs.add(() -> {
                        List<String> ff = Prefs.favs(this);
                        ff.set(ff.indexOf(a.pkg), null);
                        Prefs.setFavs(this, ff);
                        renderGrid();
                        openAllApps(false);
                    });
                } else {
                    items.add(new String[]{"Tilføj til forsiden"});
                    runs.add(() -> addFav(a.pkg));
                }
                items.add(new String[]{"Annuller"});
                runs.add(() -> openAllApps(false));
                menu(a.label, items, runs, () -> openAllApps(false));
                return true;
            });
            GridLayout.LayoutParams lp = new GridLayout.LayoutParams();
            lp.width = px(296);
            lp.height = px(166);
            lp.setMargins(px(14), px(14), px(14), px(14));
            g.addView(t, lp);
            if (first == null) first = t;
        }
        // Up from the top row jumps to the bottom, and down from the bottom jumps to the top (same column).
        final int n = g.getChildCount(), cols = g.getColumnCount(), rows = (n + cols - 1) / cols;
        for (int i = 0; i < n; i++) {
            final int idx = i;
            g.getChildAt(i).setOnKeyListener((x, code, e) -> {
                if (e.getAction() != KeyEvent.ACTION_DOWN) return false;
                int col = idx % cols, to = -1;
                if (code == KeyEvent.KEYCODE_DPAD_UP && idx < cols) {
                    to = col + cols * (rows - 1);
                    if (to >= n) to -= cols; // last row is short: the row above it
                } else if (code == KeyEvent.KEYCODE_DPAD_DOWN && idx + cols >= n) to = col;
                if (to < 0 || to == idx || to >= n) return false;
                View target = g.getChildAt(to);
                target.requestFocus();
                sc.post(() -> sc.smoothScrollTo(0, Math.max(0, target.getTop() - px(24))));
                return true;
            });
        }
        sc.addView(g);
        v.addView(sc, at(120, 160, 1680, 920));
        int back = pick ? (pickSlot >= 0 ? pickSlot : slots.size() - 1) : -1;
        showOverlay(v, first, () -> { if (back >= 0) focusSlot(back); else util.getChildAt(1).requestFocus(); });
    }

    // ------------------------------------------------------------------ settings panel (Quick Panel look)
    void openSettings() {
        FrameLayout v = new FrameLayout(this);
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackground(round(0xCC000000, 24 * k));
        panel.setPadding(px(24), px(24), px(24), px(24));
        // header: title left, a small cogwheel right that opens all settings and shows its label when focused
        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView t = text("Indstillinger", 32, Color.WHITE, true);
        t.setPadding(px(4), 0, 0, 0);
        head.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        LinearLayout all = new LinearLayout(this);
        all.setFocusable(true);
        all.setGravity(Gravity.CENTER_VERTICAL);
        all.setBackground(round(TILE_BG, 32 * k));
        all.setMinimumWidth(px(64));
        all.setPadding(px(14), 0, px(14), 0);
        TextView allT = text("Alle indstillinger", 24, TEXT_FOCUSED, true);
        allT.setShadowLayer(0, 0, 0, 0);
        allT.setPadding(px(6), 0, px(12), 0);
        allT.setVisibility(View.GONE);
        all.addView(allT);
        ImageView allI = new ImageView(this);
        allI.setImageResource(R.drawable.ic_settings);
        allI.setColorFilter(TEXT);
        all.addView(allI, new LinearLayout.LayoutParams(px(36), px(36)));
        all.setOnClickListener(x -> launch(new Intent(Settings.ACTION_SETTINGS)));
        all.setOnFocusChangeListener((x, has) -> {
            x.setBackground(round(has ? FOCUS_BG : TILE_BG, 32 * k));
            allI.setColorFilter(has ? TEXT_FOCUSED : TEXT);
            allT.setVisibility(has ? View.VISIBLE : View.GONE);
        });
        head.addView(all, new LinearLayout.LayoutParams(-2, px(64)));
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(-1, -2);
        hlp.bottomMargin = px(14);
        hlp.rightMargin = px(7);
        panel.addView(head, hlp);
        GridLayout g = new GridLayout(this);
        g.setColumnCount(2);
        final LinearLayout[] wifiTile = new LinearLayout[1]; // so the toggle can relabel itself
        final LinearLayout[] spotTile = new LinearLayout[1];
        Object[][] tiles = {
                {R.drawable.ic_speaker, "Genopret lyd", (Runnable) () -> { closeOverlay(); fixSound(); }},
                {R.drawable.ic_speaker, "Wi-Fi lydkontrol: " + (AudioRoute.wifiVolume(this) ? "til" : "fra"), (Runnable) () -> {
                    boolean on = !AudioRoute.wifiVolume(this);
                    AudioRoute.setWifiVolume(this, on);
                    if (wifiTile[0] != null) ((TextView) wifiTile[0].getChildAt(1)).setText("Wi-Fi lydkontrol: " + (on ? "til" : "fra"));
                    showToast(on ? "Wi-Fi lydkontrol: til (hurtig, hvert tryk tæller)" : "Wi-Fi lydkontrol: fra (lydstyrken går over HDMI)", 3500); }},
                {R.drawable.ic_moon, "Pauseskærm", (Runnable) () -> { // closes itself after the fade (below)
                    // the menu's tiles and buttons (and the panel) fade out briefly first, instead of vanishing under
                    // the screensaver (user). Started from this window, as before, with no window animation: handing
                    // the start to the menu behind the panel made two window changes = two black flashes (user)
                    HomeActivity h = panelOnly() ? (homeRef == null ? null : homeRef.get()) : this;
                    if (h != null && !h.stopped) {
                        for (View c : h.calmViews()) c.animate().alpha(0).setStartDelay(0).setDuration(ICON_FADE_OUT).start();
                        // the photo stays: the screensaver opens on the very same photo at the same brightness, so
                        // the switch is invisible (user); black only on the way back to the menu
                        h.ui.postDelayed(() -> { // the screensaver never came: tiles back
                            if (h.stopped || HjemDream.running) return;
                            for (View c : h.calmViews()) c.animate().alpha(1).setStartDelay(0).setDuration(ICON_FADE_IN).start();
                        }, 4000);
                    }
                    overlay.animate().alpha(0).setDuration(ICON_FADE_OUT).start();
                    ui.postDelayed(() -> {
                        HjemDream.blackStartAt = SystemClock.uptimeMillis();
                        try {
                            startActivity(cmp("com.android.systemui", "com.android.systemui.Somnambulator")
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION),
                                    android.app.ActivityOptions.makeCustomAnimation(this, 0, 0).toBundle());
                        } catch (Exception e) { showToast("Kunne ikke åbne", 2500); }
                        if (panelOnly()) {
                            // the panel (already faded out) closes only once the screensaver is up: closing it at the
                            // same moment sometimes gave a black flash (user); no closing animation either
                            ui.postDelayed(() -> { closeOverlay(); overlay.setAlpha(1); finish(); overridePendingTransition(0, 0); }, 1500);
                        } else { closeOverlay(); overlay.setAlpha(1); }
                    }, ICON_FADE_OUT); }},
                {R.drawable.ic_input, "Indgange", (Runnable) () -> { closeOverlay();
                    if (panelOnly()) startActivity(new Intent(this, HomeActivity.class).putExtra("inputs", true)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                    else if (inputs.getChildCount() > 0) inputs.getChildAt(0).requestFocus();
                    else showToast("Intet tilsluttet", 2000); }},
                {R.drawable.ic_display, "Billede", (Runnable) () -> launch(
                        cmp("com.sony.dtv.configsettings", "com.sony.dtv.configsettings.PictureSettingActivity"),
                        new Intent(Settings.ACTION_DISPLAY_SETTINGS))},
                {R.drawable.ic_sound, "Lyd", (Runnable) () -> launch( // ACTION_SOUND_SETTINGS only lands on the settings main list here
                        cmp("com.sony.dtv.configsettings", "com.sony.dtv.configsettings.SoundSettingActivity"),
                        new Intent(Settings.ACTION_SOUND_SETTINGS))},
                {R.drawable.ic_wifi, "Wi-Fi", (Runnable) () -> launch(new Intent(Settings.ACTION_WIFI_SETTINGS))},
                {R.drawable.ic_music, "Spotify: " + (NowPlaying.shown(this) ? "vis" : "skjul"), (Runnable) () -> {
                    boolean on = !NowPlaying.shown(this);
                    NowPlaying.setShown(this, on);
                    if (spotTile[0] != null) ((TextView) spotTile[0].getChildAt(1)).setText("Spotify: " + (on ? "vis" : "skjul"));
                    showToast(on ? "Sangen der spiller vises nederst" : "Sangen der spiller vises ikke", 2500); }},
        };
        View first = null;
        for (Object[] tile : tiles) {
            View b = qpTile((int) tile[0], (String) tile[1], (Runnable) tile[2], 240);
            GridLayout.LayoutParams lp = new GridLayout.LayoutParams();
            lp.width = px(240);
            lp.height = px(108);
            lp.setMargins(px(7), px(7), px(7), px(7));
            g.addView(b, lp);
            if (((String) tile[1]).startsWith("Wi-Fi lydkontrol")) wifiTile[0] = (LinearLayout) b;
            if (((String) tile[1]).startsWith("Spotify:")) spotTile[0] = (LinearLayout) b;
            if (first == null) first = b;
        }
        panel.addView(g);
        FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(px(560), -2, Gravity.TOP | Gravity.END);
        plp.topMargin = px(32);
        plp.rightMargin = px(48);
        v.addView(panel, plp);
        showOverlay(v, first, () -> { if (panelOnly()) finish(); else util.getChildAt(3).requestFocus(); });
    }

    View qpTile(int icon, String label, Runnable run, float w) {
        LinearLayout b = new LinearLayout(this);
        b.setOrientation(LinearLayout.VERTICAL);
        b.setFocusable(true);
        b.setPadding(px(20), px(16), px(16), px(14));
        b.setBackground(round(TILE_BG, 16 * k));
        ImageView iv = new ImageView(this);
        iv.setImageResource(icon);
        iv.setColorFilter(TEXT);
        b.addView(iv, new LinearLayout.LayoutParams(px(36), px(36)));
        TextView t = text(label, label.length() > 14 ? 19 : 22, TEXT, true);
        t.setShadowLayer(0, 0, 0, 0);
        t.setPadding(0, px(12), 0, 0);
        b.addView(t);
        b.setOnFocusChangeListener((v, has) -> {
            v.setBackground(round(has ? FOCUS_BG : TILE_BG, 16 * k));
            iv.setColorFilter(has ? TEXT_FOCUSED : TEXT);
            t.setTextColor(has ? TEXT_FOCUSED : TEXT);
        });
        b.setOnClickListener(v -> run.run());
        return b;
    }

    // ------------------------------------------------------------------ sound
    boolean fixing;

    void fixSound() {
        if (fixing) return;
        fixing = true;
        AudioRoute.restore(this, (text, done) -> {
            showToast(text, done ? 3500 : 0);
            if (done) fixing = false;
            if (done && panelOnly()) ui.postDelayed(this::finish, 3500);
        });
    }

    // ------------------------------------------------------------------ calm mode
    // Resting on the weather with no input: everything else slowly fades, any key brings it back quickly.
    final Runnable calmCheck = new Runnable() {
        @Override public void run() {
            if (!calm && mode == Mode.HOME && overlay.getVisibility() != View.VISIBLE
                    && SystemClock.uptimeMillis() - lastKey > IDLE_CALM) startCalm();
            ui.postDelayed(this, 500);
        }
    };

    long calmSince;

    /** No key for 30 s (any selection): over 5 minutes apps/inputs/buttons fade out, clock/weather and the photo text
     *  fade to 50 % (same as the screensaver). No dimming of the photo (user). */
    void startCalm() {
        calm = true;
        calmSince = SystemClock.uptimeMillis();
        for (View v : calmViews()) v.animate().cancel();
        for (View v : new View[]{right, credit}) v.animate().cancel();
        right.setBackground(null);
        ui.removeCallbacks(calmStep);
        ui.post(calmStep);
    }

    /** The 5-minute fade moves less than one alpha level per second, so step it twice a second instead of
     *  animating at the TV's full frame rate (saves CPU/GPU while nobody is touching the remote). */
    static final long CALM_STEP_MS = 500;
    final Runnable calmStep = new Runnable() {
        @Override public void run() {
            if (!calm) return;
            float f = Math.min(1f, (SystemClock.uptimeMillis() - calmSince) / (float) CALM_FADE);
            for (View v : calmViews()) v.setAlpha(1 - f);
            for (View v : new View[]{right, credit}) v.setAlpha(1 - f * (1 - HjemDream.INFO_ALPHA));
            if (f < 1) ui.postDelayed(this, CALM_STEP_MS);
        }
    };

    void endCalm(boolean animate) {
        if (!calm) return;
        calm = false;
        ui.removeCallbacks(calmStep);
        for (View v : calmViews()) v.animate().alpha(1).setStartDelay(0).setDuration(animate ? 350 : 0).start();
        for (View v : new View[]{right, credit}) v.animate().alpha(1).setStartDelay(0).setDuration(animate ? 350 : 0).start();
        if (right.hasFocus()) right.setBackground(round(0x59000000, 20 * k));
    }

    /** "Title\nFoto af …": the photo's name on top, a bit bigger and brighter, the photographer's name under it. */
    CharSequence creditText(String c) {
        c = c.replaceAll("(?m)^(Foto af|Photo by)\\s+", ""); // just the photographer's name
        int nl = c.indexOf('\n');
        if (nl < 0) return c;
        android.text.SpannableString s = new android.text.SpannableString(c);
        s.setSpan(new android.text.style.AbsoluteSizeSpan(px(26)), 0, nl, 0);
        s.setSpan(new android.text.style.ForegroundColorSpan(Color.WHITE), 0, nl, 0);
        return s;
    }

    // photo title + photographer stay visible in calm mode (user)
    View[] calmViews() { return new View[]{grid, (View) inputs.getParent(), util, photoBtns}; }

    // ------------------------------------------------------------------ keys
    boolean longFired;

    @Override public boolean dispatchKeyEvent(KeyEvent e) {
        lastKey = SystemClock.uptimeMillis();
        if (e.getKeyCode() == KeyEvent.KEYCODE_DEL || e.getKeyCode() == KeyEvent.KEYCODE_FORWARD_DEL || e.getKeyCode() == KeyEvent.KEYCODE_ESCAPE)
            e = new KeyEvent(e.getDownTime(), e.getEventTime(), e.getAction(), KeyEvent.KEYCODE_BACK, e.getRepeatCount(),
                    e.getMetaState(), e.getDeviceId(), e.getScanCode(), e.getFlags(), e.getSource());
        // Holding OK: the remote repeats the key. Treat the first repeat as a long press (works for any remote).
        boolean ok = e.getKeyCode() == KeyEvent.KEYCODE_DPAD_CENTER || e.getKeyCode() == KeyEvent.KEYCODE_ENTER;
        if (ok && !calm) {
            if (e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() > 0) {
                if (!longFired) {
                    longFired = true;
                    View f = getCurrentFocus();
                    if (f != null) { f.setPressed(false); f.cancelLongPress(); if (f.isLongClickable()) f.performLongClick(); }
                }
                return true;
            }
            if (e.getAction() == KeyEvent.ACTION_UP && longFired) {
                longFired = false;
                View f = getCurrentFocus();
                if (f != null) f.setPressed(false);
                return true;
            }
        }
        if (calm) { // wake up; once the fade is clearly visible the first press only wakes the screen
            boolean visible = SystemClock.uptimeMillis() - calmSince > 15_000;
            endCalm(true);
            if (visible) return true;
        }
        if (e.getAction() == KeyEvent.ACTION_DOWN && mode == Mode.MOVE) {
            switch (e.getKeyCode()) {
                case KeyEvent.KEYCODE_DPAD_LEFT: moveBy(-1, 0); return true;
                case KeyEvent.KEYCODE_DPAD_RIGHT: moveBy(1, 0); return true;
                case KeyEvent.KEYCODE_DPAD_UP: moveBy(0, -1); return true;
                case KeyEvent.KEYCODE_DPAD_DOWN: moveBy(0, 1); return true;
            }
        }
        if (mode == Mode.MOVE && e.getAction() == KeyEvent.ACTION_UP
                && (e.getKeyCode() == KeyEvent.KEYCODE_DPAD_CENTER || e.getKeyCode() == KeyEvent.KEYCODE_ENTER)) {
            endMove();
            return true;
        }
        return super.dispatchKeyEvent(e);
    }

    @Override public void onBackPressed() {
        if (panelOnly() && overlay.getVisibility() != View.VISIBLE) { finish(); return; }
        if (weatherView != null && overlay.getVisibility() == View.VISIBLE) closeWeather();
        else if (overlay.getVisibility() == View.VISIBLE) {
            Runnable r = onOverlayBack;
            closeOverlay();
            if (r != null) r.run();
        } else if (mode == Mode.MOVE) endMove();
        else if (mode == Mode.EDIT) {
            View f = grid.findFocus();
            int i = f != null ? slots.indexOf(f) : 0;
            leaveEdit();
            focusSlot(Math.min(Math.max(i, 0), slots.size() - 1));
        }
else if (util.hasFocus() || right.hasFocus() || inputs.hasFocus()) focusSlot(0);
        // otherwise: we are home, nothing to go back to
    }
}
