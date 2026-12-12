package local.tv.hjem;

import android.accessibilityservice.AccessibilityService;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.view.WindowManager;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * What music is playing: cover, title, artist. From the POWERNODE (phone over Bluetooth / Spotify Connect, radio) and
 * from music apps on the TV itself (their media session). Shown centred at the bottom of the home screen and the
 * screensaver, and briefly as a small card top right over other apps when the song changes (user).
 */
final class NowPlaying {
    static final String TAG = "HjemNow";
    /** Music apps on the TV whose media session counts (video apps would show film titles). */
    static final String[] TV_MUSIC = {"com.spotify.tv.android", "com.google.android.youtube.tvmusic"};
    static boolean isMusicApp(String pkg) { for (String p : TV_MUSIC) if (p.equals(pkg)) return true; return false; }

    static final class Song {
        final String title, artist, art;
        Bitmap cover;
        Song(String title, String artist, String art, Bitmap cover) {
            this.title = title; this.artist = artist; this.art = art; this.cover = cover;
        }
        String key() { return title + "\n" + artist; }
    }

    interface Listener { void changed(Song s); }

    static final Handler ui = new Handler(Looper.getMainLooper());
    static final ExecutorService net = Executors.newSingleThreadExecutor();
    static final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();
    static volatile Song amp, tv, cur;
    static String lastArtUrl;
    static Bitmap lastArt;

    /** The quick panel's Spotify toggle: show the song or not (user). */
    static volatile boolean shown = true;
    static void setShown(Context c, boolean on) {
        shown = on;
        Prefs.sp(c).edit().putBoolean("nowShown", on).commit();
        notifyAll(cur);
        Bridge.send(c, Bridge.SHOWN); // the card lives in the keys process
    }
    static boolean shown(Context c) { return shown = Prefs.sp(c).getBoolean("nowShown", true); }

    /** Home screen's cover on screen (right edge x, top y) while it shows a song; homeGone = when it stopped showing
     *  it (0 = still showing). The screensaver glides the song from there when it starts right after (user). */
    static volatile int homeRight = -1, homeTop = -1;
    /** Last place the menu showed it (kept when it hides): where leaving the screensaver glides the song back to. */
    static volatile int lastHomeRight = -1, lastHomeTop = -1;
    /** The menu's text width limit: the screensaver uses it too, so the song is the same size in both. */
    static volatile int homeTextMax = -1;
    /** Where the screensaver showed the song when a key ended it: the menu glides it up from there (user). */
    static volatile int dreamRight = -1, dreamTop = -1;
    static volatile long dreamAt;
    static volatile long homeGone = 1;
    static boolean homeSpot() {
        return homeRight >= 0 && (homeGone == 0 || android.os.SystemClock.uptimeMillis() - homeGone < 4000);
    }

    static void add(Context c, Listener l) {
        if (!keysProcess) shown(c); // the Spotify toggle: each process reads it itself
        listeners.add(l);
        l.changed(shown ? cur : null);
        if (!keysProcess) { ui.removeCallbacks(stopSources); startSources(c.getApplicationContext()); }
    }
    static void remove(Listener l) {
        listeners.remove(l);
        if (!keysProcess && listeners.isEmpty()) { ui.removeCallbacks(stopSources); ui.postDelayed(stopSources, SOURCES_LINGER); }
    }
    static void refresh() { notifyAll(cur); }

    // ---- where the song comes from. In the keys process: AudioRoute.watchSource (POWERNODE) and NowListener (TV apps),
    // always on, for the card. In the menu process (separate since 2026-12-12, see Bridge): its own light watchers,
    // only while the menu or screensaver shows the song; stopped a few seconds after (menu -> screensaver keeps them).
    static volatile boolean keysProcess;
    static final long SOURCES_LINGER = 5000;
    static volatile int sourcesGen;
    static boolean sourcesOn;
    static SessionWatch sessions;

    static void startSources(Context c) {
        if (sourcesOn) return;
        sourcesOn = true;
        final int gen = ++sourcesGen;
        Thread t = new Thread(() -> {
            String etag = null;
            while (gen == sourcesGen) {
                try {
                    BluOS b = BluOS.find(c);
                    if (b == null) { Thread.sleep(30_000); continue; }
                    String st = b.statusChange(etag, 60);
                    if (gen != sourcesGen) break;
                    etag = BluOS.etag(st);
                    fromAmp(st, b.host);
                } catch (InterruptedException e) { break; }
                catch (Exception e) {
                    etag = null;
                    try { Thread.sleep(10_000); } catch (InterruptedException ie) { break; }
                }
            }
        }, "now-amp");
        t.setDaemon(true);
        t.start();
        if (sessions == null) sessions = new SessionWatch(c);
        sessions.start();
    }

    static final Runnable stopSources = () -> {
        if (!sourcesOn || !listeners.isEmpty()) return;
        sourcesOn = false;
        sourcesGen++; // the POWERNODE thread ends after its current wait (at most 60 s) without reporting
        if (sessions != null) sessions.stop();
        amp = tv = cur = null; // nothing stale when the menu comes back: the first status arrives within a moment
    };

    /** From the POWERNODE's /Status (watchSource sees every change). */
    static void fromAmp(String status, String host) {
        String state = BluOS.tag(status, "state"), title = xml(BluOS.tag(status, "title1"));
        if (BluOS.source(status).equals("tv") || !(state.equals("stream") || state.equals("play")) || title.isEmpty()) {
            amp = null;
        } else {
            String artist = xml(BluOS.tag(status, "artist"));
            if (artist.isEmpty()) artist = xml(BluOS.tag(status, "title2"));
            String art = xml(BluOS.tag(status, "image"));
            if (art.startsWith("/")) art = "http://" + host + ":" + BluOS.PORT + art;
            Song old = amp;
            amp = old != null && old.key().equals(title + "\n" + artist) && old.art.equals(art) ? old : new Song(title, artist, art, null);
        }
        pick();
    }

    /** The POWERNODE's XML text: "Pola &amp; Bryson" -> "Pola & Bryson" (user saw the &amp;). */
    static String xml(String s) {
        return s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'")
                .replace("&#39;", "'").replace("&amp;", "&");
    }

    /** From the TV's media sessions (NowListener). */
    static void fromTv(List<MediaController> sessions) {
        Song s = null;
        if (sessions != null) for (MediaController mc : sessions) {
            boolean music = false;
            for (String p : TV_MUSIC) if (p.equals(mc.getPackageName())) music = true;
            PlaybackState ps = mc.getPlaybackState();
            MediaMetadata md = mc.getMetadata();
            if (!music || ps == null || ps.getState() != PlaybackState.STATE_PLAYING || md == null) continue;
            String title = str(md, MediaMetadata.METADATA_KEY_TITLE), artist = str(md, MediaMetadata.METADATA_KEY_ARTIST);
            if (title.isEmpty()) continue;
            Bitmap b = md.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART);
            if (b == null) b = md.getBitmap(MediaMetadata.METADATA_KEY_ART);
            String art = str(md, MediaMetadata.METADATA_KEY_ALBUM_ART_URI);
            if (art.isEmpty()) art = str(md, MediaMetadata.METADATA_KEY_ART_URI);
            s = new Song(title, artist, art, b);
            break;
        }
        tv = s;
        pick();
    }

    private static String str(MediaMetadata md, String k) { String v = md.getString(k); return v == null ? "" : v; }

    /** The POWERNODE's music when it plays some (that is what you hear), else a music app on the TV. */
    private static void pick() {
        Song s = amp != null ? amp : tv;
        Song c = cur;
        if (s == c || (s != null && c != null && s.key().equals(c.key()) && s.art.equals(c.art) && (s.cover == null || s.cover == c.cover))) return;
        if (s != null && s.cover == null && c != null && s.art.equals(c.art)) s.cover = c.cover;
        cur = s;
        if (s != null && s.cover == null && s.art.startsWith("http")) {
            final Song want = s;
            net.execute(() -> {
                Bitmap b = load(want.art);
                if (b == null) return;
                want.cover = b;
                if (cur == want) notifyAll(want); // again, now with its cover
            });
        }
        if (s != null) Log.i(TAG, (s == amp ? "POWERNODE: " : "TV: ") + s.title + " - " + s.artist);
        notifyAll(s);
    }

    private static void notifyAll(Song s) { ui.post(() -> { for (Listener l : listeners) l.changed(shown ? s : null); }); }

    private static synchronized Bitmap load(String url) {
        if (url.equals(lastArtUrl) && lastArt != null) return lastArt;
        try {
            HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(4000);
            c.setReadTimeout(6000);
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inSampleSize = 2; // 640 px covers -> 320, plenty for a 100 px square
            try (InputStream in = c.getInputStream()) {
                Bitmap b = BitmapFactory.decodeStream(in, null, o);
                if (b != null) { lastArtUrl = url; lastArt = b; }
                return b;
            }
        } catch (Exception e) { Log.w(TAG, "cover: " + e); return null; }
    }

    // ------------------------------------------------------------------ the view: cover left, title + artist right

    static final class View_ extends LinearLayout {
        final ImageView cover;
        final TextView title, artist;
        LinearLayout texts;
        String boundKey;
        Song pending;
        /** Without a pill: room around it for the soft shade (the caller pulls its margins in by this much). */
        int mistPad;

        /** size: cover edge in 1080p px; pill: dark rounded background (home, card) or plain with shadow (screensaver). */
        View_(Context c, float k, int size, boolean pill) { this(c, k, size, pill, false); }

        /** mirror: cover on the right, text right-aligned to its left, shade fading out to the left (screensaver). */
        View_(Context c, float k, int size, boolean pill, boolean mirror) {
            super(c);
            setGravity(Gravity.CENTER_VERTICAL);
            if (pill) {
                GradientDrawable bg = new GradientDrawable();
                bg.setColor(0xCC1C2028);
                bg.setCornerRadius(size * .28f * k);
                setBackground(bg);
                int p = Math.round(size * .14f * k);
                setPadding(p, p, Math.round(size * .36f * k), p);
            }
            if (!pill) { // soft shade behind it instead (screensaver): darkest at the cover, stretched right over the text
                mistPad = Math.round(size * 1.8f * k); // reach: 1.1x was too short to see outside the cover
                setPadding(mistPad, mistPad, mistPad, mistPad);
                setBackground(new Mist(mistPad, size * k, mirror));
            }
            cover = new ImageView(c);
            cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
            final float r = size * .12f * k;
            cover.setOutlineProvider(new ViewOutlineProvider() {
                @Override public void getOutline(View v, Outline o) { o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), r); }
            });
            cover.setClipToOutline(true);
            cover.setBackgroundColor(0x33FFFFFF);
            LayoutParams clp = new LayoutParams(Math.round(size * k), Math.round(size * k));
            if (!mirror) addView(cover, clp);
            texts = new LinearLayout(c) { @Override public boolean hasOverlappingRendering() { return false; } };
            texts.setOrientation(VERTICAL);
            title = text(c, size * .30f * k, Color.WHITE, true, pill);
            artist = text(c, size * .25f * k, 0xCCFFFFFF, false, pill);
            texts.addView(title, new LayoutParams(-2, -2)); // wrap: grows with each new title (match_parent kept the first width)
            LayoutParams alp = new LayoutParams(-2, -2);
            alp.topMargin = Math.round(size * .06f * k);
            texts.addView(artist, alp);
            LayoutParams tlp = new LayoutParams(-2, -2);
            if (mirror) {
                texts.setGravity(Gravity.END);
                title.setGravity(Gravity.END);
                artist.setGravity(Gravity.END);
                tlp.rightMargin = Math.round(size * .22f * k);
                addView(texts, tlp);
                addView(cover, clp);
            } else {
                tlp.leftMargin = Math.round(size * .22f * k);
                addView(texts, tlp);
            }
            int maxW = Math.round(size * 12f * k); // long titles fit (user saw them cut off at 6.5x)
            fullMax = maxW;
            title.setMaxWidth(maxW);
            artist.setMaxWidth(maxW);
        }

        /** Text no wider than this (longer titles end in "…"): on the menu, the room left of the cover up to the app
         *  tiles (a long title ran onto Disney+, user). */
        int fullMax;

        /** Back to the full width (titles are only shortened on the menu, user): crossfades if the text changes. */
        void widen() { fadeToMax(fullMax); }

        /** New width limit; if that changes what the text shows ("…" appears or goes), a short crossfade (user). */
        void fadeToMax(int px) {
            int old = title.getMaxWidth();
            if (px <= 0 || old == px) return;
            int lo = Math.min(old, px);
            boolean changes = fullWidth(title) > lo || fullWidth(artist) > lo;
            if (!changes) { setTextMax(px); return; }
            texts.animate().cancel();
            texts.animate().alpha(0f).setDuration(250).withEndAction(() -> {
                setTextMax(px);
                texts.animate().alpha(1f).setDuration(400).start();
            }).start();
        }

        private static float fullWidth(TextView t) {
            return t.getPaint().measureText(String.valueOf(t.getText())) + t.getPaddingLeft() + t.getPaddingRight();
        }

        void setTextMax(int px) {
            if (px <= 0 || title.getMaxWidth() == px) return;
            title.setMaxWidth(px);
            artist.setMaxWidth(px);
            requestLayout();
        }

        private static TextView text(Context c, float px, int color, boolean bold, boolean pill) {
            TextView t = pill ? new TextView(c) : new Outlined(c, Math.max(2f, px * .09f));
            t.setTextSize(TypedValue.COMPLEX_UNIT_PX, px);
            t.setTextColor(color);
            t.setIncludeFontPadding(false);
            t.setSingleLine(true);
            t.setEllipsize(android.text.TextUtils.TruncateAt.END);
            if (bold) t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            if (!pill) t.setShadowLayer(px * .15f, 0, 0, 0x99000000); // plus a soft halo outside the outline
            return t;
        }

        /** New song: cover and text fade out, change, and fade back in (the shade stays); same song: just update. */
        void bind(Song s) {
            if (s == null) return;
            boolean showing = isShown() && getAlpha() > 0 && boundKey != null;
            if (!showing || s.key().equals(boundKey) && pending == null) { apply(s); return; }
            boolean running = pending != null;
            pending = s;
            if (running) return; // a change is under way: it picks up the newest song
            for (View v : new View[]{cover, texts}) v.animate().cancel();
            cover.animate().alpha(0f).setDuration(250).start();
            texts.animate().alpha(0f).setDuration(250).withEndAction(() -> {
                Song p = pending;
                pending = null;
                if (p != null) apply(p);
                cover.animate().alpha(1f).setDuration(400).start();
                texts.animate().alpha(1f).setDuration(400).start();
            }).start();
        }

        // Fades without an offscreen layer: a layer ignored the screensaver group's 70% and flashed brighter
        // until the fade ended (user saw it)
        @Override public boolean hasOverlappingRendering() { return false; }

        private void apply(Song s) {
            boundKey = s.key();
            title.setText(s.title);
            artist.setText(s.artist);
            artist.setVisibility(s.artist.isEmpty() ? GONE : VISIBLE);
            if (s.cover != null) cover.setImageBitmap(s.cover); else cover.setImageDrawable(null);
            requestLayout();
        }
    }

    /** Text whose shadow fades with it. Fading without an offscreen layer (so a dimmed parent's alpha still counts)
     *  dims the letters but not their shadow: the dark edges stood there at once and the text "popped" (user). */
    static class FadeText extends TextView {
        int shadowBase; boolean own;
        float drawnE = -1;
        FadeText(Context c) { super(c); }
        @Override public boolean hasOverlappingRendering() { return false; }
        @Override public void setShadowLayer(float r, float dx, float dy, int color) {
            if (!own) shadowBase = color;
            super.setShadowLayer(r, dx, dy, color);
        }
        @Override public void setAlpha(float a) { super.setAlpha(a); invalidate(); }

        /** How visible this text really is: its own alpha times every parent's (the song fades as a whole). */
        float effAlpha() {
            float e = getAlpha();
            for (android.view.ViewParent p = getParent(); p instanceof View; p = p.getParent()) e *= ((View) p).getAlpha();
            return Math.max(0f, Math.min(1f, e));
        }

        /** A semi-transparent shadow does not fade with the text (Android keeps its own alpha), so it stood there
         *  before the letters and stayed after them (user). Set it by hand, on a steep curve: last in, first out. */
        void applyShadow() {
            float e = effAlpha();
            drawnE = e;
            if (getShadowRadius() <= 0) return;
            getPaint().setShadowLayer(getShadowRadius(), getShadowDx(), getShadowDy(), scaled(shadowBase, e * e * e));
        }

        @Override protected void onDraw(android.graphics.Canvas c) { applyShadow(); super.onDraw(c); }

        // a fade of a parent doesn't redraw us: check each frame something is drawn, redraw when it changed
        final android.view.ViewTreeObserver.OnDrawListener follow = () -> {
            if (drawnE >= 0 && Math.abs(effAlpha() - drawnE) > .01f) post(this::invalidate);
        };
        @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); getViewTreeObserver().addOnDrawListener(follow); }
        @Override protected void onDetachedFromWindow() { getViewTreeObserver().removeOnDrawListener(follow); super.onDetachedFromWindow(); }

        static int scaled(int color, float a) {
            return (Math.round((color >>> 24) * Math.max(0, Math.min(1, a))) << 24) | (color & 0xFFFFFF);
        }
    }

    /** Text with a thin dark outline around every letter (user): drawn once as a stroke, then normally on top. */
    static final class Outlined extends FadeText {
        final float stroke;
        Outlined(Context c, float stroke) { super(c); this.stroke = stroke; }
        @Override protected void onDraw(android.graphics.Canvas c) {
            applyShadow();
            android.text.TextPaint p = getPaint();
            int color = getCurrentTextColor();
            p.setStyle(android.graphics.Paint.Style.STROKE);
            p.setStrokeJoin(android.graphics.Paint.Join.ROUND);
            p.setStrokeWidth(stroke);
            // while fading in, the outline follows a step behind the letters: it would look like dark text first
            float a = getAlpha();
            setTextColorQuiet(Math.round(0xB3 * a) << 24);
            super.onDraw(c);
            p.setStyle(android.graphics.Paint.Style.FILL);
            setTextColorQuiet(color);
            super.onDraw(c);
        }
        // setTextColor() would relayout and redraw forever: change the paint's colour only
        private void setTextColorQuiet(int col) {
            try {
                java.lang.reflect.Field f = TextView.class.getDeclaredField("mCurTextColor");
                f.setAccessible(true);
                f.setInt(this, col);
            } catch (Exception e) { getPaint().setColor(col); }
        }
    }

    /** Dark glow: full at the cover's centre, gone within r in every direction; to the right it runs along the text
     *  first (a line from the cover's centre to near the text's end), so the text sits in it too. */
    static final class Mist extends android.graphics.drawable.Drawable {
        static final int MAX_ALPHA = 0xA6; // at the cover, fading from there (user tuned: 0xD9 -> 0xB8 -> 0xA6)
        static final float EDGE = 1.1f;    // soft edge around the band, as part of half the cover's edge
        final int r; final float coverPx;
        Bitmap bmp;
        final boolean mirror;
        Mist(int r, float coverPx, boolean mirror) { this.r = r; this.coverPx = coverPx; this.mirror = mirror; }

        @Override public void draw(android.graphics.Canvas c) {
            android.graphics.Rect b = getBounds();
            int w = b.width(), h = b.height();
            if (w <= 0 || h <= 0) return;
            if (bmp == null || bmp.getWidth() != w / 2 || bmp.getHeight() != h / 2) bmp = build(w / 2, h / 2); // half size, scaled up: smooth anyway
            if (!mirror) { c.drawBitmap(bmp, null, b, null); return; }
            c.save();
            c.scale(-1, 1, b.exactCenterX(), b.exactCenterY()); // cover on the right: the same shade, flipped
            c.drawBitmap(bmp, null, b, null);
            c.restore();
        }

        private Bitmap build(int w, int h) {
            // half-size bitmap coordinates. A soft-edged band as tall as the cover, from the cover's left edge to just
            // past the text; short soft edges all round; full at the cover, lighter further right (user)
            float half = coverPx / 4f;                       // half the cover's edge
            float cx = (r + coverPx / 2f) / 2f, cy = h / 2f, left = cx - half;
            float fall = half * EDGE;                        // the soft edge's width
            float len = Math.max(1, w - cx - fall);
            int[] px = new int[w * h];
            for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
                float dx = x < left ? left - x : 0, dy = Math.max(0, Math.abs(y - cy) - half);
                float t = (float) Math.sqrt(dx * dx + dy * dy) / fall;
                if (t >= 1) continue;
                float f = x <= cx ? 0 : (x - cx) / len;
                if (f >= 1) continue;
                // S-curve: stays strong over the text, then flattens into nothing (no visible end line, user)
                float a = (1 - t) * (1 - t) * (1 - f * f * (3 - 2 * f));
                px[y * w + x] = Math.round(MAX_ALPHA * a) << 24;
            }
            return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888);
        }

        @Override public void setAlpha(int a) { }
        @Override public void setColorFilter(android.graphics.ColorFilter f) { }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    // ------------------------------------------------------------------ brief card top right over other apps

    static final class Card implements Listener {
        static final long SHOW_MS = 10_000; // user: 10 s
        AccessibilityService svc;
        View_ view;
        String shownKey;
        Card(AccessibilityService svc) {
            this.svc = svc;
            Song c = cur;
            shownKey = c == null ? null : c.key(); // what already plays when Hjem starts is no change: no card
        }
        /** The first report after Hjem (re)starts is what already played, not a song change. */
        final long born = android.os.SystemClock.uptimeMillis();

        @Override public void changed(Song s) {
            if (s == null) { shownKey = null; return; }
            boolean same = s.key().equals(shownKey);
            if (view != null && same) { view.bind(s); return; } // the cover arrived for the card on screen
            if (same) return;
            shownKey = s.key();
            String why = null;
            if (android.os.SystemClock.uptimeMillis() - born < 20_000) why = "just started";
            // our home screen and screensaver show it themselves
            else if (svc.getPackageName().equals(svc instanceof KeyService ? ((KeyService) svc).frontNow() : KeyService.front)) why = "menu in front";
            else if (HjemDream.running) why = "screensaver";
            else {
                android.os.PowerManager pm = (android.os.PowerManager) svc.getSystemService(Context.POWER_SERVICE);
                if (pm == null || !pm.isInteractive()) why = "screen off";
            }
            Log.i(TAG, "card for " + s.title + ": " + (why == null ? "show" : "skip, " + why) + " (front " + KeyService.front + ")");
            if (why == null) show(s);
        }

        void show(Song s) {
            float k = svc.getResources().getDisplayMetrics().widthPixels / 1920f;
            WindowManager wm = (WindowManager) svc.getSystemService(Context.WINDOW_SERVICE);
            if (view == null) {
                view = new View_(svc, k, 64, true);
                WindowManager.LayoutParams lp = new WindowManager.LayoutParams(-2, -2,
                        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                        PixelFormat.TRANSLUCENT);
                lp.gravity = Gravity.TOP | Gravity.END;
                lp.x = Math.round(40 * k);
                lp.y = Math.round(36 * k);
                try { wm.addView(view, lp); } catch (Exception e) { Log.w(TAG, "card: " + e); view = null; return; }
                view.setAlpha(0f);
            }
            view.bind(s);
            view.animate().cancel();
            view.animate().alpha(1f).setDuration(250).start();
            ui.removeCallbacks(hide);
            ui.postDelayed(hide, SHOW_MS);
        }

        final Runnable hide = () -> {
            View_ v = view;
            if (v == null) return;
            v.animate().alpha(0f).setDuration(400).withEndAction(() -> {
                try { ((WindowManager) svc.getSystemService(Context.WINDOW_SERVICE)).removeView(v); } catch (Exception ignored) { }
                if (view == v) view = null;
            }).start();
        };
    }
}
