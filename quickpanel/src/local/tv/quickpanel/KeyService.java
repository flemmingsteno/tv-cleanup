package local.tv.quickpanel;

import android.accessibilityservice.AccessibilityService;
import android.content.Intent;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityEvent;

/**
 * Catches the remote's settings button (KEYCODE_NOTIFICATION) and toggles the Quick Panel,
 * the input button (opens the input bar), and switches to the PC on HDMI 1 when the TV
 * turns on while the PC is awake.
 */
public class KeyService extends AccessibilityService {
    long lastPress;

    // ---- Auto-switch to the PC when the TV turns on ----
    static final String PC_INPUT = "com.tcl.tvinput/.TvPassThroughService/HW15"; // HDMI 1 ("Desktop")
    final android.os.Handler handler = new android.os.Handler(android.os.Looper.getMainLooper());
    final android.content.BroadcastReceiver screenOn = new android.content.BroadcastReceiver() {
        @Override public void onReceive(android.content.Context c, Intent i) {
            if (Intent.ACTION_SCREEN_OFF.equals(i.getAction())) { notifyPc("TV_OFF", 0, 500, 1500); return; }
            scheduleAutoSwitch();
            notifyPc("TV_ON", 0, 2000, 5000, 10000); // Wi-Fi may still be reconnecting right after wake
        }
    };

    // ---- Tell the Windows PC when the TV screen really turns on/off (dark wakes never fire these) ----
    static final String PC_HOST = "192.168.1.150";
    static final int PC_PORT = 47800;
    final java.util.concurrent.ExecutorService net = java.util.concurrent.Executors.newSingleThreadExecutor();
    // Own handler: the auto-switch code clears all callbacks on `handler`.
    final android.os.Handler netHandler = new android.os.Handler(android.os.Looper.getMainLooper());

    /** Send msg as a UDP packet after each delay (ms); repeats are harmless, the PC side is idempotent. */
    void notifyPc(String msg, long... delays) {
        netHandler.removeCallbacksAndMessages(null); // newest state wins (ON then quick OFF)
        for (long d : delays) netHandler.postDelayed(() -> net.execute(() -> {
            try (java.net.DatagramSocket s = new java.net.DatagramSocket()) {
                byte[] b = msg.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
                s.send(new java.net.DatagramPacket(b, b.length, java.net.InetAddress.getByName(PC_HOST), PC_PORT));
                android.util.Log.d("QuickPanel", "sent " + msg + " to PC");
            } catch (Exception e) {
                android.util.Log.d("QuickPanel", "send " + msg + " failed: " + e);
            }
        }), d);
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        android.content.IntentFilter f = new android.content.IntentFilter(Intent.ACTION_SCREEN_ON);
        f.addAction(Intent.ACTION_SCREEN_OFF);
        registerReceiver(screenOn, f);
        if (screenIsOn()) notifyPc("TV_ON", 3000, 10000); // after boot / service restart
        tvInputs().registerCallback(inputCallback, handler);
        initBacklight(); // logs whether TCL's backlight API is reachable
        startVolumeWatcher();
        // Debug: `adb shell am broadcast -a local.tv.quickpanel.SHOW_BRIGHTNESS` shows the bar (adb keys can't reach us)
        registerReceiver(new android.content.BroadcastReceiver() {
            @Override public void onReceive(android.content.Context c, Intent i) { changeBacklight(0); }
        }, new android.content.IntentFilter("local.tv.quickpanel.SHOW_BRIGHTNESS"));
        // Also on boot, but not when the service is merely restarted (reinstall, settings rebind).
        if (android.os.SystemClock.elapsedRealtime() < 3 * 60 * 1000) scheduleAutoSwitch();
    }

    @Override
    public void onDestroy() {
        try { unregisterReceiver(screenOn); } catch (Exception ignored) { }
        try { tvInputs().unregisterCallback(inputCallback); } catch (Exception ignored) { }
        handler.removeCallbacksAndMessages(null);
        netHandler.removeCallbacksAndMessages(null);
        net.shutdown();
        stopHold();
        if (volumeLog != null) volumeLog.destroy(); // ends the watcher thread
        super.onDestroy();
    }

    android.media.tv.TvInputManager tvInputs() {
        return (android.media.tv.TvInputManager) getSystemService(TV_INPUT_SERVICE);
    }

    boolean screenIsOn() {
        return ((android.os.PowerManager) getSystemService(POWER_SERVICE)).isInteractive();
    }

    /** PC turned on -> show it. PC turned off while we were watching it -> go home. */
    final android.media.tv.TvInputManager.TvInputCallback inputCallback =
            new android.media.tv.TvInputManager.TvInputCallback() {
        @Override public void onInputStateChanged(String inputId, int state) {
            if (!PC_INPUT.equals(inputId) || !screenIsOn()) return;
            android.util.Log.d("QuickPanel", "HDMI1 state changed -> " + state);
            handler.removeCallbacks(pcOnCheck);
            handler.removeCallbacks(pcOffCheck);
            if (state == android.media.tv.TvInputManager.INPUT_STATE_CONNECTED) handler.postDelayed(pcOnCheck, 1500);
            else handler.postDelayed(pcOffCheck, 2500);
        }
    };

    final Runnable pcOnCheck = () -> {
        if (screenIsOn() && tvInputs().getInputState(PC_INPUT) == android.media.tv.TvInputManager.INPUT_STATE_CONNECTED
                && homePackage().equals(foregroundPackage)) {
            android.util.Log.d("QuickPanel", "PC turned on while on home screen -> switching to HDMI 1");
            switchToPc();
        } else {
            android.util.Log.d("QuickPanel", "PC turned on but foreground=" + foregroundPackage + " -> staying");
        }
    };

    /** Package of the current home app (Projectivy). */
    String homePackage() {
        try {
            android.content.pm.ResolveInfo ri = getPackageManager().resolveActivity(
                    new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0);
            if (ri != null && ri.activityInfo != null) return ri.activityInfo.packageName;
        } catch (Exception ignored) { }
        return "com.spocky.projengmenu";
    }

    final Runnable pcOffCheck = () -> {
        if (screenIsOn() && tvInputs().getInputState(PC_INPUT) != android.media.tv.TvInputManager.INPUT_STATE_CONNECTED
                && "com.tcl.tv".equals(foregroundPackage)) {
            android.util.Log.d("QuickPanel", "PC turned off while on HDMI 1 -> home");
            startActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        }
    };

    void switchToPc() {
        startActivity(new Intent(Intent.ACTION_VIEW,
                android.media.tv.TvContract.buildChannelUriForPassthroughInput(PC_INPUT))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }

    /** The HDMI port needs a moment after wake-up to report a signal, so check a few times. */
    void scheduleAutoSwitch() {
        handler.removeCallbacksAndMessages(null);
        long[] delays = {1500, 3000, 5000, 8000};
        for (long d : delays) handler.postDelayed(this::tryAutoSwitch, d);
    }

    void tryAutoSwitch() {
        try {
            android.media.tv.TvInputManager tim =
                    (android.media.tv.TvInputManager) getSystemService(TV_INPUT_SERVICE);
            int state = tim.getInputState(PC_INPUT);
            android.util.Log.d("QuickPanel", "auto-switch check: HDMI1 state=" + state);
            if (state != android.media.tv.TvInputManager.INPUT_STATE_CONNECTED) return; // PC off/asleep
            handler.removeCallbacksAndMessages(null); // done, skip remaining checks
            if (!"com.tcl.tv".equals(foregroundPackage)) switchToPc();
            android.util.Log.d("QuickPanel", "auto-switched to PC (HDMI 1)");
        } catch (Exception e) {
            android.util.Log.w("QuickPanel", "auto-switch failed", e);
        }
    }

    @Override
    protected boolean onKeyEvent(KeyEvent e) {
        int k = e.getKeyCode();
        android.util.Log.d("QuickPanel", "key " + k + " action " + e.getAction());
        if (k == KeyEvent.KEYCODE_TV_INPUT) {
            // Remote's input button: our input bar instead of TCL's
            if (e.getAction() == KeyEvent.ACTION_UP && !PanelActivity.inputsIfOpen()) {
                startActivity(new Intent(this, PanelActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("inputs", true));
            }
            return true;
        }
        if (k == KeyEvent.KEYCODE_CHANNEL_UP || k == KeyEvent.KEYCODE_CHANNEL_DOWN) {
            // Channel +/- → TV backlight up/down. Press = to the next multiple of 5; hold = after 0.7 s keep going
            // 1 at a time, slowly speeding up (0→100 in about 5 s). System key repeats are ignored.
            int dir = k == KeyEvent.KEYCODE_CHANNEL_UP ? 1 : -1;
            if (e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0) {
                snapBacklight(dir);
                startHold(() -> changeBacklight(dir) != (dir > 0 ? 100 : 0), // stop at the end
                        BRIGHT_RATE_START, BRIGHT_RATE_GAIN);
            } else if (e.getAction() == KeyEvent.ACTION_UP) {
                stopHold();
            }
            return true;
        }
        String app = APP_BUTTONS.get(k);
        if (app != null) {
            // Remote's app button: open our chosen app instead
            if (e.getAction() == KeyEvent.ACTION_UP) launchApp(app);
            return true; // swallow so TclShortCutKeyManager never sees it
        }
        if (k != KeyEvent.KEYCODE_NOTIFICATION && k != KeyEvent.KEYCODE_SETTINGS) return false;
        if (e.getAction() == KeyEvent.ACTION_UP) {
            long now = android.os.SystemClock.uptimeMillis();
            if (now - lastPress < 350) return true; // ignore key bounce
            lastPress = now;
            boolean closed = PanelActivity.closeIfOpen();
            android.util.Log.d("QuickPanel", "toggle closed=" + closed);
            if (!closed) {
                startActivity(new Intent(this, PanelActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            }
        }
        return true; // swallow both down and up
    }

    /** Remote app buttons (TCL custom keycodes) → package to open instead. */
    static final java.util.Map<Integer, String> APP_BUTTONS = java.util.Map.of(
            4065, "org.smarttube.stable", // YouTube button (scan 245) → SmartTube
            4062, "com.fgl27.twitch",     // Netflix button (scan 242) → Smarter Purple TV
            4099, "com.stremio.one");     // Prime Video button (scan 752) → Stremio

    // ---- Backlight via TCL's tcl_tv_display binder service (what Settings → Picture → Backlight uses) ----
    static final int BACKLIGHT_STEP = 5; // TCL backlight range is 0..100
    static final String DISPLAY_IFACE = "com.tcl.tv.display.ITvDisplayManagerService";
    static final int TX_SET_BACKLIGHT = 100; // (applyMode, value, action) -> boolean
    static final int TX_GET_BACKLIGHT = 101; // () -> int
    static final int APPLY_CURRENT = 0;      // EN_APPLY_CURRENT: only the current picture mode
    static final int ACT_EXEC_SAVE = 2;      // EN_TCL_ACT_EXEC_SAVE: apply now and remember
    android.os.IBinder displayService;
    LevelOverlay backlightBar;
    /** TV's volume bar currently on screen (seen as a system window; volume keys never reach us). */
    boolean volumeBarVisible;

    boolean initBacklight() {
        if (displayService != null && displayService.isBinderAlive()) return true;
        try {
            displayService = (android.os.IBinder) Class.forName("android.os.ServiceManager")
                    .getMethod("getService", String.class).invoke(null, "tcl_tv_display");
            if (displayService == null) throw new IllegalStateException("tcl_tv_display not found");
            android.util.Log.d("QuickPanel", "backlight API ok, current=" + getBacklight());
            return true;
        } catch (Throwable t) {
            displayService = null;
            android.util.Log.w("QuickPanel", "backlight API unavailable", t);
            return false;
        }
    }

    int getBacklight() throws android.os.RemoteException {
        android.os.Parcel d = android.os.Parcel.obtain(), r = android.os.Parcel.obtain();
        try {
            d.writeInterfaceToken(DISPLAY_IFACE);
            displayService.transact(TX_GET_BACKLIGHT, d, r, 0);
            r.readException();
            return r.readInt();
        } finally { d.recycle(); r.recycle(); }
    }

    boolean setBacklight(int v) throws android.os.RemoteException {
        android.os.Parcel d = android.os.Parcel.obtain(), r = android.os.Parcel.obtain();
        try {
            d.writeInterfaceToken(DISPLAY_IFACE);
            d.writeInt(APPLY_CURRENT); d.writeInt(v); d.writeInt(ACT_EXEC_SAVE);
            displayService.transact(TX_SET_BACKLIGHT, d, r, 0);
            r.readException();
            return r.readInt() != 0;
        } finally { d.recycle(); r.recycle(); }
    }

    // ---- Hold-to-repeat: 0.7 s delay, then steps that speed up very slightly ----
    static final long HOLD_DELAY_MS = 700;
    // Brightness: 10 steps/s, +5.69 steps/s every second held → 0→100 in about 5 s (incl. the 0.7 s delay)
    static final float BRIGHT_RATE_START = 10f, BRIGHT_RATE_GAIN = 5.69f;
    // Volume: 2 steps/s, +4.43 steps/s every second held → 0→100 in about 7 s (incl. the 0.7 s delay)
    static final float VOL_RATE_START = 2f, VOL_RATE_GAIN = 4.43f;
    float holdRateStart, holdRateGain;
    final android.os.Handler holdHandler = new android.os.Handler(android.os.Looper.getMainLooper());
    long holdStart;
    java.util.function.BooleanSupplier holdStep; // returns false when there's nothing left to do
    final Runnable holdTick = new Runnable() {
        @Override public void run() {
            if (holdStep == null || !holdStep.getAsBoolean()) { holdStep = null; return; }
            float t = (android.os.SystemClock.uptimeMillis() - holdStart - HOLD_DELAY_MS) / 1000f;
            holdHandler.postDelayed(this, Math.round(1000 / (holdRateStart + holdRateGain * Math.max(0, t))));
        }
    };

    void startHold(java.util.function.BooleanSupplier step, float rateStart, float rateGain) {
        stopHold();
        holdStep = step;
        holdRateStart = rateStart; holdRateGain = rateGain;
        holdStart = android.os.SystemClock.uptimeMillis();
        holdHandler.postDelayed(holdTick, HOLD_DELAY_MS);
    }

    // ---- Volume hold: volume keys never reach accessibility on this TV, but WindowManager logs every
    // press/release ("handleKeyBeforeQueueing ... KEYCODE_VOLUME_UP"). Needs READ_LOGS (pm grant). ----
    Process volumeLog;

    void startVolumeWatcher() {
        new Thread(() -> {
            try {
                volumeLog = Runtime.getRuntime().exec(new String[]{
                        "logcat", "-v", "brief", "-T", "1", "-s", "WindowManager:D"});
                java.io.BufferedReader r = new java.io.BufferedReader(
                        new java.io.InputStreamReader(volumeLog.getInputStream()));
                String line;
                while ((line = r.readLine()) != null) {
                    if (!line.contains("handleKeyBeforeQueueing") || !line.contains("KEYCODE_VOLUME_")) continue;
                    int dir = line.contains("KEYCODE_VOLUME_UP") ? 1 : line.contains("KEYCODE_VOLUME_DOWN") ? -1 : 0;
                    if (dir == 0) continue; // mute
                    boolean down = line.contains("ACTION_DOWN") && line.contains("repeatCount=0");
                    boolean up = line.contains("ACTION_UP");
                    holdHandler.post(() -> {
                        if (down) startHold(() -> stepVolume(dir), VOL_RATE_START, VOL_RATE_GAIN);
                        else if (up) stopHold();
                    });
                }
            } catch (Exception e) {
                android.util.Log.w("QuickPanel", "volume watcher stopped", e);
            }
        }, "volume-watcher").start();
    }

    /** One volume step through the normal system path (TV shows its own volume bar). */
    boolean stepVolume(int dir) {
        android.media.AudioManager am = getSystemService(android.media.AudioManager.class);
        int s = android.media.AudioManager.STREAM_MUSIC;
        am.adjustStreamVolume(s, dir > 0 ? android.media.AudioManager.ADJUST_RAISE
                : android.media.AudioManager.ADJUST_LOWER, android.media.AudioManager.FLAG_SHOW_UI);
        int v = am.getStreamVolume(s);
        return dir > 0 ? v < am.getStreamMaxVolume(s) : v > 0;
    }

    void stopHold() { holdStep = null; holdHandler.removeCallbacks(holdTick); }

    /** Single press: go to the next multiple of 5 in that direction (52 → 55 up, 52 → 50 down). */
    void snapBacklight(int dir) {
        if (!initBacklight()) return;
        try {
            int cur = getBacklight();
            int target = dir > 0 ? (cur / BACKLIGHT_STEP + 1) * BACKLIGHT_STEP
                                 : ((cur + BACKLIGHT_STEP - 1) / BACKLIGHT_STEP - 1) * BACKLIGHT_STEP;
            changeBacklight(target - cur);
        } catch (Throwable t) {
            android.util.Log.w("QuickPanel", "snapBacklight failed", t);
        }
    }

    /** @return the new backlight value, or -1 if it couldn't be changed */
    int changeBacklight(int delta) {
        if (!initBacklight()) return -1;
        try {
            int cur = getBacklight();
            int v = Math.max(0, Math.min(100, cur + delta));
            boolean ok = setBacklight(v);
            android.util.Log.d("QuickPanel", "backlight " + cur + " -> " + v + " ok=" + ok);
            if (backlightBar == null) backlightBar = new LevelOverlay(this);
            backlightBar.show(v, volumeBarVisible);
            return v;
        } catch (Throwable t) {
            android.util.Log.w("QuickPanel", "setBacklight failed", t);
            return -1;
        }
    }

    /** Bring an app to the front via its TV (leanback) launcher entry, falling back to the normal one. */
    void launchApp(String pkg) {
        android.content.pm.PackageManager pm = getPackageManager();
        Intent i = pm.getLeanbackLaunchIntentForPackage(pkg);
        if (i == null) i = pm.getLaunchIntentForPackage(pkg);
        if (i == null) { android.util.Log.w("QuickPanel", "no launch intent for " + pkg); return; }
        PanelActivity.closeIfOpen();
        startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED));
    }

    /** Package of the app currently on screen (ignoring our own panel). */
    static volatile String foregroundPackage;

    @Override public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event.getEventType() == AccessibilityEvent.TYPE_WINDOWS_CHANGED) { checkVolumeBar(); return; }
        if (event.getEventType() != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED || event.getPackageName() == null) return;
        String p = event.getPackageName().toString();
        if (!p.equals(getPackageName())) foregroundPackage = p;
    }
    /** Watch for the TV's volume bar (systemui window, right edge, ~400px tall) appearing/closing. */
    void checkVolumeBar() {
        boolean vis = false;
        int screenW = getResources().getDisplayMetrics().widthPixels;
        for (android.view.accessibility.AccessibilityWindowInfo w : getWindows()) {
            if (w.getType() != android.view.accessibility.AccessibilityWindowInfo.TYPE_SYSTEM) continue;
            android.graphics.Rect r = new android.graphics.Rect(); w.getBoundsInScreen(r);
            if (r.left > screenW * 0.8 && r.height() > 250 && r.height() < 600) { vis = true; break; }
        }
        if (vis == volumeBarVisible) return;
        volumeBarVisible = vis;
        android.util.Log.d("QuickPanel", "volume bar " + (vis ? "shown" : "gone"));
        if (backlightBar == null) return;
        if (vis) backlightBar.hideFast();      // volume bar replaces the brightness bar (quick fade out)
        else backlightBar.setBeside(false);    // volume gone: brightness slides back to its spot
    }
    @Override public void onInterrupt() { }
}
