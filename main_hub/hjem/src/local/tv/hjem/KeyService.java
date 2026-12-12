package local.tv.hjem;

import android.accessibilityservice.AccessibilityService;
import android.content.Intent;
import android.util.Log;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityEvent;

/**
 * Catches the remote's settings button before Sony's quick settings get it, and opens our panel instead.
 * Enabled from the laptop: settings put secure enabled_accessibility_services local.tv.hjem/local.tv.hjem.KeyService
 */
public class KeyService extends AccessibilityService {
    /** Last app in front other than us / system UI (com.sony.dtv.tvx = watching an HDMI input). */
    static volatile String lastOther = "";

    @Override public void onAccessibilityEvent(AccessibilityEvent e) {
        if (e.getEventType() != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED || e.getPackageName() == null) return;
        String p = e.getPackageName().toString();
        // our own overlays (song card, volume bar) are not "Hjem in front": only our activities are (the card made
        // the next song changes think the menu was showing, user saw no card on HDMI 1)
        if (p.equals(getPackageName()) && (e.getClassName() == null || !e.getClassName().toString().endsWith("Activity"))) return;
        if (!p.equals(getPackageName()) && !p.equals("com.android.systemui")) {
            lastOther = p;
            if (!p.equals(front)) Bridge.setLastOther(this, p); // on each switch: the menu runs in another process now
        }
        // an input came to the front (e.g. the PS5 turned on and took HDMI 1): for the next 30 s, if the POWERNODE
        // drops playing music for the TV, Hjem hands it back, as when the TV itself wakes (user)
        if (p.equals(TVX) && !TVX.equals(front)) { AudioRoute.inputShown(); NowListener.stopTvApps(); }
        if (!p.equals("com.android.systemui") && !p.equals(front)) {
            Diary.i("HjemKeys", "front: " + p);
            Freshen.frontChanged(this, front, p);
        }
        if (!p.equals("com.android.systemui")) front = p;
        if (p.equals(TVX)) watchSignal(true);
        else if (!p.equals("com.android.systemui")) watchSignal(false); // volume bar etc. don't count as leaving
    }

    // ---- back to the menu when the picture on an input goes away (e.g. the PS5 is switched off) ----
    // Rest mode keeps the HDMI "connected", so the input state doesn't change; what does change is Sony's TV app
    // showing "Intet signal" (no_signal_wallpaper view + message). While that app is in front we look once a second.
    // Only after a picture was there (SIGNAL_OK_MS without the message) and then gone for LOST_MS do we go home,
    // so picking an empty input yourself, or a short drop-out (resolution change), never throws you out.
    static final String TVX = "com.sony.dtv.tvx";
    static final long CHECK_MS = 1000, SIGNAL_OK_MS = 5000, LOST_MS = 5000;
    // Safety net: on "Intet signal" without ever having had a picture, go home after DEAD_MS unless someone chose an
    // input on purpose in the last CHOSEN_MS (Hjem's input tiles or the remote's INPUT button). Catches a stray key
    // or HDMI message landing the TV on an empty input (user, 2026-12-09).
    static final long DEAD_MS = 10_000, CHOSEN_MS = 60_000;
    static volatile long inputChosenAt;
    final android.os.Handler ui = new android.os.Handler(android.os.Looper.getMainLooper());
    boolean watching;
    long okSince, lostSince;

    void watchSignal(boolean on) {
        if (on == watching) return;
        watching = on;
        okSince = lostSince = 0;
        ui.removeCallbacks(signalCheck);
        if (on) ui.postDelayed(signalCheck, CHECK_MS);
    }

    final Runnable signalCheck = new Runnable() {
        @Override public void run() {
            if (!watching) return;
            long now = android.os.SystemClock.uptimeMillis();
            Boolean none = noSignal();
            if (none == null) { /* not the TV app's window right now: wait */ }
            else if (!none) { if (okSince == 0) okSince = now; lostSince = 0; }
            else {
                boolean hadPicture = okSince > 0 && (lostSince > 0 ? lostSince : now) - okSince >= SIGNAL_OK_MS;
                if (lostSince == 0) lostSince = now;
                if (!hadPicture) okSince = 0;
                boolean deadUnasked = !hadPicture && now - lostSince >= DEAD_MS && now - inputChosenAt > CHOSEN_MS;
                if (deadUnasked || (hadPicture && now - lostSince >= LOST_MS)) {
                    Diary.i("HjemKeys", (hadPicture ? "no signal after a picture" : "empty input nobody chose") + ": back to the menu");
                    watchSignal(false);
                    try {
                        startActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                        android.widget.Toast.makeText(KeyService.this, "Intet signal – tilbage til menuen",
                                android.widget.Toast.LENGTH_LONG).show();
                    } catch (Exception ex) { Log.w("HjemKeys", "home: " + ex); }
                    return;
                }
            }
            ui.postDelayed(this, CHECK_MS);
        }
    };

    /** true = TV app shows "no signal", false = it shows a picture, null = can't tell (other window on top). */
    Boolean noSignal() {
        android.view.accessibility.AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return null;
        try {
            if (root.getPackageName() == null || !TVX.equals(root.getPackageName().toString())) return null;
            for (String id : new String[]{TVX + ":id/no_signal_wallpaper_view_animation_first", TVX + ":id/no_signal_wallpaper_view_animation_next"})
                for (android.view.accessibility.AccessibilityNodeInfo n : root.findAccessibilityNodeInfosByViewId(id))
                    if (n.isVisibleToUser()) return true;
            return !root.findAccessibilityNodeInfosByText("Intet signal").isEmpty();
        } finally { root.recycle(); }
    }
    @Override public void onInterrupt() { }

    /** Switched off ("Gammel menu" / settings): our volume handling stops touching the TV at once. */
    @Override public boolean onUnbind(android.content.Intent i) {
        AudioRoute.halt();
        watchSignal(false);
        return super.onUnbind(i);
    }

    @Override protected void onServiceConnected() {
        super.onServiceConnected();
        Diary.init(this);
        NowPlaying.keysProcess = true; // this process feeds NowPlaying itself (watchSource, NowListener)
        Bridge.listen(this);
        VolumeBar.svc = this; // our volume bar draws as this service's overlay
        NowPlaying.shown(this); // the Spotify toggle, remembered
        // song card over other apps: one for the app's life, always drawing with the newest copy of this service
        // (an update/rebind makes a new one; the old one's window token is dead -> BadTokenException)
        if (card == null) { card = new NowPlaying.Card(this); NowPlaying.add(this, card); } else card.svc = this;
        try { AudioRoute.start(this); } catch (Exception e) { Log.w("HjemAudio", "start: " + e); } // Wi-Fi volume
        MemLog.start(this); // memory diary (SmartTube slowdown report)
        ui.postDelayed(() -> { // the TV app may already be in front (after an update or reboot): no window event comes
            android.view.accessibility.AccessibilityNodeInfo r = getRootInActiveWindow();
            if (r != null) { if (r.getPackageName() != null && TVX.equals(r.getPackageName().toString())) watchSignal(true); r.recycle(); }
        }, 2000);
    }

    /** App whose window is in front (system UI overlays ignored). */
    static volatile String front = "";

    /** The app really on screen now (the window events can be missed, e.g. when an input takes over over CEC). */
    String frontNow() {
        try {
            android.view.accessibility.AccessibilityNodeInfo r = getRootInActiveWindow();
            if (r != null) {
                CharSequence p = r.getPackageName();
                r.recycle();
                if (p != null && !"com.android.systemui".contentEquals(p)) {
                    String s = p.toString();
                    if (!s.equals(front)) { Log.d("HjemKeys", "front (checked): " + s + ", was " + front); front = s; }
                }
            }
        } catch (Exception ignored) { }
        return front;
    }
    static NowPlaying.Card card;

    @Override protected boolean onKeyEvent(KeyEvent e) {
        if (e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0) Log.d("HjemKeys", "key " + e.getKeyCode());
        int c = e.getKeyCode();
        if (c == KeyEvent.KEYCODE_TV_INPUT || (c >= KeyEvent.KEYCODE_TV_INPUT_HDMI_1 && c <= KeyEvent.KEYCODE_TV_INPUT_HDMI_4))
            inputChosenAt = android.os.SystemClock.uptimeMillis(); // choosing an input yourself: may be an empty one
        // The parents' quick way to the PS5: the TV button (no antenna, so Sony's TV app opens the last input, HDMI 1).
        // Stop what plays in the TV's apps right at the press; the window change does it too, in case this is missed.
        if (e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0 && !TVX.equals(front)
                && (c == KeyEvent.KEYCODE_TV || c == KeyEvent.KEYCODE_TV_INPUT
                    || (c >= KeyEvent.KEYCODE_TV_INPUT_HDMI_1 && c <= KeyEvent.KEYCODE_TV_INPUT_HDMI_4))) {
            AudioRoute.inputShown();
            NowListener.stopTvApps();
        }
        // Number keys on our menu: Sony's TV app treats them as "change channel" and jumps to the last input
        // (HDMI 1 / PS5) even from our home screen. The parents don't use the antenna, so swallow them here (user).
        if (c >= KeyEvent.KEYCODE_0 && c <= KeyEvent.KEYCODE_9 && getPackageName().equals(front)) return true;
        // Media keys while the POWERNODE plays music from a phone: they control that music (user). Down sends, up is swallowed too.
        if (e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0 ? AudioRoute.mediaKey(c)
                : AudioRoute.mediaKeyOwned(c)) return true;
        // Sony's remote sends BUTTON_2 (189) for its settings button (seen 2026-12-08); F12 = emulator testing
        if (c != KeyEvent.KEYCODE_BUTTON_2 && c != KeyEvent.KEYCODE_SETTINGS && c != KeyEvent.KEYCODE_F12) return false;
        if (e.getAction() == KeyEvent.ACTION_UP) {
            try {
                startActivity(new Intent(this, PanelActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            } catch (Exception ex) { Log.w("HjemKeys", "panel: " + ex); }
        }
        return true; // swallow both down and up: Sony's panel must not open as well
    }
}
