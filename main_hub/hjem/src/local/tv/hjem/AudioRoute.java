package local.tv.hjem;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.widget.Toast;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * How the TV's sound reaches the POWERNODE, in priority order (user): optical > HDMI ARC > minijack.
 *
 *  OPTICAL  the POWERNODE lists an optical input (plug in its combined optical/analog socket)
 *  HDMI     the TV has an HDMI ARC output up. Volume then goes TV -> POWERNODE over HDMI-CEC; we don't touch it.
 *  JACK     something in the TV's headphone socket + the POWERNODE has an analog input
 *
 * Without HDMI ARC the TV changes only its own volume number (instantly, on screen) and we copy that number to the
 * POWERNODE over Wi-Fi ("Wi-Fi lydkontrol"): same 0-100 scale as with HDMI, every press counts, sound follows within
 * a few tenths of a second. While the POWERNODE plays something else (Bluetooth from a phone…) the TV remote moves
 * its volume by the number of presses instead, without interrupting it; turning the TV on switches it back to the TV.
 * If HDMI ARC is up as well, HDMI keeps the volume (TV + POWERNODE decide that between them): we warn.
 * Runs inside KeyService, which Android keeps alive (and restarts) as an accessibility service.
 */
final class AudioRoute {
    enum Mode { OPTICAL, HDMI, JACK, NONE }
    static final String TAG = BluOS.TAG;

    interface Listener { void step(String text, boolean done); }

    static boolean wifiVolume(Context c) { return Prefs.sp(c).getBoolean("wifiVolume", true); }
    static void setWifiVolume(Context c, boolean on) {
        Prefs.sp(c).edit().putBoolean("wifiVolume", on).commit();
        setCecVolume(c, !on); // with HDMI: on = the TV stops sending volume over HDMI-CEC, we send it over Wi-Fi
        Bridge.send(c, Bridge.WIFI_VOLUME); // the keys process does the volume (and syncs the TV's number)
    }

    // ---- HDMI-CEC volume (Settings.Global, hidden on Android 10): the TV keeps ARC sound but stops forwarding volume
    // keys over CEC when this is 0; its own volume number still moves instantly (tested 2026-12-09), and we copy that
    // number to the POWERNODE over Wi-Fi. Needs WRITE_SECURE_SETTINGS (build.sh grants it).
    static final String CEC_VOLUME = "hdmi_control_volume_control_enabled";
    static boolean cecVolume(Context c) {
        return android.provider.Settings.Global.getInt(c.getContentResolver(), CEC_VOLUME, 1) == 1;
    }
    static void setCecVolume(Context c, boolean on) {
        if (cecVolume(c) == on) return;
        if (halted && !on) return; // switched off: never turn the TV's own HDMI volume off
        try {
            android.provider.Settings.Global.putInt(c.getContentResolver(), CEC_VOLUME, on ? 1 : 0);
            Diary.i(TAG, "HDMI-CEC volume " + (on ? "on" : "off"));
        } catch (Exception e) { Log.w(TAG, "CEC volume: " + e); }
    }
    /** HDMI ARC carries the sound but we do the volume (Wi-Fi). */
    static boolean wifiArc(Context c) { return arcUp(c) && !cecVolume(c); }

    /** TV's number := the POWERNODE's, so the next press steps from what you hear (no jump). Only when it plays the TV. */
    static void syncTvToAmp(Context c) {
        try {
            BluOS b = BluOS.find(c);
            if (b == null) return;
            List<BluOS.Input> ins = b.inputs();
            Mode m = detect(c, ins);
            BluOS.Input in = tvInput(m, ins);
            if (!mirrors(c, m) || in == null || !in.name.equals(b.nowPlaying())) return;
            int v = b.volume();
            AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
            int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            int idx = Math.round(v * max / 100f);
            prevTv = wanted = lastSent = Math.round(idx * 100f / max); // as tvVolume() will read it back: no step
            am.setStreamVolume(AudioManager.STREAM_MUSIC, idx, 0);
            Diary.i(TAG, "TV volume synced to POWERNODE: " + v);
        } catch (Exception e) { Log.w(TAG, "sync: " + e); }
    }

    // ---------------------------------------------------------------- detection
    static boolean tvHas(Context c, int... types) {
        AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
        for (AudioDeviceInfo d : am.getDevices(AudioManager.GET_DEVICES_OUTPUTS))
            for (int t : types) if (d.getType() == t) return true;
        return false;
    }
    static boolean arcUp(Context c) { return tvHas(c, AudioDeviceInfo.TYPE_HDMI_ARC); }
    static boolean jackIn(Context c) {
        return tvHas(c, AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_LINE_ANALOG);
    }

    static BluOS.Input first(List<BluOS.Input> ins, String kind) {
        for (BluOS.Input i : ins) if (i.is(kind)) return i;
        return null;
    }

    static Mode detect(Context c, List<BluOS.Input> ins) {
        if (first(ins, "optical") != null) return Mode.OPTICAL;
        if (arcUp(c)) return Mode.HDMI;
        if (jackIn(c) && first(ins, "analog") != null) return Mode.JACK;
        return Mode.NONE;
    }

    /** The POWERNODE input that carries the TV's sound in this mode. */
    static BluOS.Input tvInput(Mode m, List<BluOS.Input> ins) {
        switch (m) {
            case OPTICAL: return first(ins, "optical");
            case HDMI: return first(ins, "arc");
            case JACK: return first(ins, "analog");
            default: return null;
        }
    }

    /** Volume over Wi-Fi only when HDMI isn't doing it (no ARC, or ARC with the TV's CEC volume switched off). */
    static boolean mirrors(Context c, Mode m) {
        if (m == Mode.HDMI) return !cecVolume(c);
        return (m == Mode.OPTICAL || m == Mode.JACK) && !arcUp(c);
    }

    static int tvVolume(Context c) {
        AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
        int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
        return max <= 0 ? 0 : Math.round(am.getStreamVolume(AudioManager.STREAM_MUSIC) * 100f / max);
    }

    // ---------------------------------------------------------------- "Genopret lyd"
    /** Put the POWERNODE back on the TV (any cable). Gentle first: the TV keeps its ARC link while the POWERNODE plays
     *  Bluetooth/Spotify, so switching the POWERNODE's input over Wi-Fi is normally enough. Sony's speaker toggle
     *  (TV-højttaler, 3 s, Lydsystem) runs only when the TV has really lost ARC, or the POWERNODE doesn't answer. */
    static void restore(Context ctx, Listener l) {
        Context c = ctx.getApplicationContext();
        Handler ui = new Handler(Looper.getMainLooper());
        l.step("Genopretter lyden…", false);
        new Thread(() -> {
            try {
                BluOS b = BluOS.find(c);
                if (b != null) {
                    List<BluOS.Input> ins = b.inputs();
                    Mode m = detect(c, ins);
                    BluOS.Input in = tvInput(m, ins);
                    if (in == null && m == Mode.NONE) in = first(ins, "arc"); // ARC down: still pick it, the toggle below brings ARC back
                    Diary.i(TAG, "restore: mode " + m + " input " + in + " inputs " + ins);
                    if (in != null) {
                        weAskedTvAt = android.os.SystemClock.uptimeMillis();
                        tvChosen = true;
                        Bridge.send(c, Bridge.WE_ASKED_TV); // restore runs in the menu process; the watcher is in keys
                        b.play(in);
                        for (int i = 0; i < 15 && !in.name.equals(b.nowPlaying()); i++) Thread.sleep(200);
                        if (mirrors(c, m)) syncTvToAmp(c); // speakers keep their level, the TV's number follows
                        if (m != Mode.NONE) { // OPTICAL / JACK, or HDMI with ARC up: nothing to fix on the TV side
                            String name = in.name;
                            Diary.i(TAG, "restore: " + name + " without the speaker toggle");
                            ui.post(() -> l.step("Lyden er genoprettet ✓ (" + name + ")", true));
                            return;
                        }
                    }
                }
            } catch (Exception e) { Log.w(TAG, "restore: " + e); }
            Diary.i(TAG, "restore: ARC down or no answer -> speaker toggle");
            ui.post(() -> SoundFix.run(c, l::step));
        }).start();
    }

    // ---------------------------------------------------------------- Wi-Fi volume (in KeyService)
    static Context svc;
    static final ExecutorService one = Executors.newSingleThreadExecutor();
    static final Handler ui = new Handler(Looper.getMainLooper());
    static VolumeHold hold;
    static volatile int wanted = -1, lastSent = -1, prevTv = -1;
    /** Presses not yet applied while the POWERNODE plays something else (Bluetooth…): +1 per up, -1 per down. */
    static final java.util.concurrent.atomic.AtomicInteger steps = new java.util.concurrent.atomic.AtomicInteger();
    static volatile boolean busy;
    /** Last seen: the POWERNODE is playing the TV. Only then is the TV's own number the right one for the bar. */
    static volatile boolean ampOnTv = true;
    static volatile Boolean wantedMute;
    static long lastWarn;
    static Mode lastMode;

    static boolean started;
    /** Our service was switched off ("Gammel menu"): leave sound and settings alone from now on. */
    static volatile boolean halted;
    static void halt() { halted = true; synchronized (wake) { wake.notifyAll(); } Diary.i(TAG, "halted: Hjem's volume handling is off"); }
    /** Largest change of the TV's number that still counts as presses (one broadcast can cover two quick presses). */
    static final int JUMP = 6;

    /** Once per process: Android re-connects the accessibility service now and then (e.g. around sleep), and each
     *  extra start used to add another source watcher; a stale one reset Spotify to 2 after a volume press (bug). */
    static synchronized void start(Context service) {
        if (started) { // same process, service switched on again ("Ny menu"): resume
            if (halted) { halted = false; Diary.i(TAG, "resumed"); watchSource(); }
            return;
        }
        started = true;
        svc = service.getApplicationContext();
        hold = new VolumeHold(svc); // hold Vol +/- to keep going
        prevTv = tvVolume(svc); // starting point, so the very first press already has a direction
        IntentFilter f = new IntentFilter("android.media.VOLUME_CHANGED_ACTION");
        f.addAction("android.media.STREAM_MUTE_CHANGED_ACTION");
        svc.registerReceiver(new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent i) {
                if (halted || i.getIntExtra("android.media.EXTRA_VOLUME_STREAM_TYPE", -1) != AudioManager.STREAM_MUSIC) return;
                if ("android.media.STREAM_MUTE_CHANGED_ACTION".equals(i.getAction())) {
                    wantedMute = i.getBooleanExtra("android.media.EXTRA_STREAM_VOLUME_MUTED", false);
                    if (wifiArc(c) && wifiVolume(c) && ampOnTv) VolumeBar.show(tvVolume(c), wantedMute);
                } else {
                    int v = tvVolume(c);
                    // Screen off (standby, night): nobody presses anything, but Sony/Android may change the TV's
                    // number as outputs go away. Never act on that: just remember it.
                    if (!((android.os.PowerManager) c.getSystemService(Context.POWER_SERVICE)).isInteractive()) {
                        Diary.i(TAG, "TV volume " + prevTv + " -> " + v + " with the screen off: ignored");
                        prevTv = v;
                        return;
                    }
                    // A key press (or a hold step) moves the TV's number by 1-2. A bigger jump at once is Android/Sony
                    // switching output (ARC coming up after standby, TV speakers…) or a reset: never send that to the
                    // speakers (user: volume jumped to 50/100, mostly overnight). The TV's number follows the speakers.
                    if (prevTv >= 0 && Math.abs(v - prevTv) > JUMP) {
                        Diary.i(TAG, "TV volume jumped " + prevTv + " -> " + v + ": not a press, speakers keep theirs");
                        prevTv = v;
                        if (wifiVolume(c)) one.execute(() -> syncTvToAmp(c));
                        return;
                    }
                    if (prevTv >= 0) { steps.addAndGet(v - prevTv); if (hold != null) hold.onVolumeChanged(v - prevTv); }
                    prevTv = v;
                    wanted = v;
                    // Speakers on music (not the TV): the TV's own number only counts steps. At its end (0 or 100) the
                    // next press changed nothing and the speakers stuck (user, TV at 0, speakers at 6): back to the
                    // middle, without a step. Back on the TV, the TV's number is synced to the speakers again.
                    if (!ampOnTv && wifiArc(c) && wifiVolume(c) && (v <= 2 || v >= 98)) { // (near the end: Sony may not go below 1)
                        AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
                        int mid = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC) / 2;
                        prevTv = Math.round(mid * 100f / am.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
                        am.setStreamVolume(AudioManager.STREAM_MUSIC, mid, 0);
                    }
                    // Sony shows no bar for HDMI without CEC volume: ours, straight away (the sound follows over Wi-Fi)
                    if (wifiArc(c) && wifiVolume(c) && ampOnTv) VolumeBar.show(v, false); // phone etc.: shown once its real level is known
                }
                kick();
            }
        }, f);
        svc.registerReceiver(new BroadcastReceiver() { // TV turned on: POWERNODE back to the TV
            @Override public void onReceive(Context c, Intent i) {
                wokeAt = android.os.SystemClock.uptimeMillis();
                synchronized (wake) { wake.notifyAll(); } // the POWERNODE watcher reads its state before anything else
                toTv();
            }
        }, new IntentFilter(Intent.ACTION_SCREEN_ON));
        AudioManager am = (AudioManager) svc.getSystemService(Context.AUDIO_SERVICE);
        am.registerAudioDeviceCallback(new AudioDeviceCallback() { // a cable went in or out
            @Override public void onAudioDevicesAdded(AudioDeviceInfo[] d) { checkCables(); }
            @Override public void onAudioDevicesRemoved(AudioDeviceInfo[] d) { checkCables(); }
        }, ui);
        checkCables();
        watchSource();
    }

    /** The TV takes the POWERNODE over HDMI-CEC within seconds of waking (7 s in a test): that window counts as a grab. */
    static final long WAKE_GRAB_MS = 120_000;
    static final String TVX = "com.sony.dtv.tvx";
    /** Someone chose the TV's sound (Hjem asked the POWERNODE for it): no hand-back until music plays again. */
    static volatile boolean tvChosen;
    /** At most 5 hand-backs per 5 minutes: never a tug of war with the POWERNODE. */
    static final long[] handBacks = new long[5];
    static int handBackAt;
    static synchronized boolean handBacksAllowed(long now) {
        long oldest = handBacks[handBackAt];
        if (oldest != 0 && now - oldest < 300_000) { Diary.i(TAG, "hand-back: 5 in 5 min, giving up for now"); return false; }
        handBacks[handBackAt] = now;
        handBackAt = (handBackAt + 1) % handBacks.length;
        return true;
    }
    static volatile long wokeAt = -WAKE_GRAB_MS;
    /** Hjem itself put the POWERNODE on the TV ("Genopret lyd" etc.): never hand that back. */
    static volatile long weAskedTvAt = -WAKE_GRAB_MS;

    static void inputShown() { wokeAt = android.os.SystemClock.uptimeMillis(); }
    /** What the POWERNODE plays, as last seen by watchSource: "tv", "bluetooth", "spotify", "other" (null = unknown). */
    static volatile String ampSource;

    /** Remote's media keys while the POWERNODE plays music (not the TV): play and pause both toggle, next/previous skip.
     *  Returns true when the key is ours (the TV app must not get it as well). */
    /** The same keys' up/repeat events: ours whenever their down would have been. */
    static boolean mediaKeyOwned(int code) {
        String src = ampSource;
        if (src == null || src.equals("tv")) return false;
        switch (code) {
            case android.view.KeyEvent.KEYCODE_MEDIA_PLAY: case android.view.KeyEvent.KEYCODE_MEDIA_PAUSE:
            case android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE: case android.view.KeyEvent.KEYCODE_MEDIA_NEXT:
            case android.view.KeyEvent.KEYCODE_MEDIA_FAST_FORWARD: case android.view.KeyEvent.KEYCODE_MEDIA_PREVIOUS:
            case android.view.KeyEvent.KEYCODE_MEDIA_REWIND: case android.view.KeyEvent.KEYCODE_MEDIA_STOP: return true;
            default: return false;
        }
    }

    static boolean mediaKey(int code) {
        String src = ampSource;
        if (svc == null || src == null || src.equals("tv")) return false;
        final String path;
        switch (code) {
            case android.view.KeyEvent.KEYCODE_MEDIA_PLAY:
            case android.view.KeyEvent.KEYCODE_MEDIA_PAUSE:
            case android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE: path = "/Pause?toggle=1"; break;
            case android.view.KeyEvent.KEYCODE_MEDIA_NEXT:
            case android.view.KeyEvent.KEYCODE_MEDIA_FAST_FORWARD: path = "/Skip"; break;
            case android.view.KeyEvent.KEYCODE_MEDIA_PREVIOUS:
            case android.view.KeyEvent.KEYCODE_MEDIA_REWIND: path = "/Back"; break;
            case android.view.KeyEvent.KEYCODE_MEDIA_STOP: path = "/Pause"; break;
            default: return false;
        }
        one.execute(() -> {
            try {
                BluOS b = BluOS.find(svc);
                if (b != null) { b.get(path); Diary.i(TAG, "media key " + code + " -> " + src + " " + path); }
            } catch (Exception e) { Log.w(TAG, "media key: " + e); }
        });
        return true;
    }

    /** Follows the POWERNODE's status (long poll). A phone taking over keeps its own volume: the old "start at 2"
     *  made the phone's remembered level jump back on the first press (user dropped it, 2026-12-09). */
    static final Object wake = new Object();
    static boolean screenOn() {
        return ((android.os.PowerManager) svc.getSystemService(Context.POWER_SERVICE)).isInteractive();
    }

    static void watchSource() {
        Thread t = new Thread(() -> {
            String prev = null, etag = null, prevSt = null;
            while (!halted) {
                try {
                    // Screen off (standby, night): nothing to show or react to, so no polling the POWERNODE until the
                    // screen is back (user: modules off when they aren't needed). On wake, read where it is right now
                    // FIRST, so the hand-back below only ever returns what was really playing just before.
                    if (!screenOn()) {
                        synchronized (wake) { while (!screenOn() && !halted) wake.wait(60_000); }
                        if (halted) return;
                        BluOS b0 = BluOS.find(svc);
                        if (b0 != null) { prevSt = b0.status(); prev = BluOS.source(prevSt); etag = null; }
                        Diary.i(TAG, "screen on: watching the POWERNODE again (" + prev + ")");
                        continue;
                    }
                    BluOS b = BluOS.find(svc);
                    if (b == null) { Thread.sleep(60_000); continue; }
                    String st = b.statusChange(etag, 60);
                    etag = BluOS.etag(st);
                    String src = BluOS.source(st);
                    ampSource = src;
                    NowPlaying.fromAmp(st, b.host);
                    // The TV grabs the POWERNODE over HDMI-CEC as it wakes (even when the PS5 wakes it): if music was
                    // actually playing, give the speakers straight back to it (user)
                    long now = android.os.SystemClock.uptimeMillis();
                    if (!src.equals("tv")) tvChosen = false; // music again: a later grab may be handed back again
                    // Not only in the first moments after a wake: a PS5 announces itself again over HDMI after booting
                    // and the POWERNODE switched once more, after the old 30 s window (user: Bluetooth music lost to
                    // the PS5). Now: within 2 min of a wake/input, or any time an HDMI input is on screen - unless
                    // someone chose the TV's sound ("Genopret lyd", TV on while the music was paused).
                    boolean inputDriven = now - wokeAt < WAKE_GRAB_MS || TVX.equals(KeyService.front);
                    if (prev != null && !prev.equals("tv") && src.equals("tv") && prevSt != null && inputDriven
                            && !tvChosen && now - weAskedTvAt > 15_000 && handBacksAllowed(now)) {
                        String was = BluOS.tag(prevSt, "state");
                        if (was.equals("stream") || was.equals("play")) {
                            String url = prev.equals("spotify") ? "Spotify:play"
                                    : prev.equals("bluetooth") ? "Capture:bluez:bluetooth" : BluOS.tag(prevSt, "streamUrl");
                            if (!url.isEmpty()) {
                                b.get("/Play?url=" + java.net.URLEncoder.encode(url, "UTF-8"));
                                Diary.i(TAG, "TV woke / an input came up and took the speakers from " + prev + ": back to it");
                                prevSt = st;
                                prev = src;
                                continue;
                            }
                        }
                    }
                    if (halted) return;
                    if (wifiVolume(svc) && arcUp(svc) && cecVolume(svc)) { // answering again after a fallback
                        setCecVolume(svc, false);
                        syncTvToAmp(svc);
                    }
                    if (prev != null && !prev.equals("tv") && src.equals("tv") && wifiArc(svc)) syncTvToAmp(svc);
                    prev = src;
                    prevSt = st;
                } catch (InterruptedException e) {
                    return;
                } catch (Exception e) {
                    Log.w(TAG, "watch: " + e);
                    etag = null;
                    try { Thread.sleep(10_000); } catch (InterruptedException ie) { return; }
                }
            }
        }, "bluos-watch");
        t.setDaemon(true);
        t.start();
    }

    /** Send the newest volume; presses that arrive meanwhile collapse into one (the last value wins). */
    static void kick() {
        if (halted || busy || svc == null || !wifiVolume(svc)) return;
        if (arcUp(svc) && cecVolume(svc)) return; // HDMI-CEC does the volume: no Wi-Fi needed
        busy = true;
        one.execute(() -> {
            try {
                BluOS b = BluOS.find(svc);
                if (b == null) { wifiFailed(); return; }
                List<BluOS.Input> ins = b.inputs();
                Mode m = detect(svc, ins);
                BluOS.Input in = tvInput(m, ins);
                int sent = -1;
                boolean onTv = in != null && in.name.equals(b.nowPlaying());
                ampOnTv = onTv;
                if (mirrors(svc, m) && onTv) {
                    // playing the TV: the POWERNODE follows the TV's number (old 0-100 scale) - but only ever by the
                    // steps pressed. If the TV's number is far from the speakers' level (the speakers switched to
                    // the TV by themselves after standby, a re-centred number…), go from the speakers' level instead
                    // and put the TV's number there. Never a jump (user: 50/100 scared the parents several times).
                    int d = steps.getAndSet(0);
                    int amp = b.volume();
                    if (wanted >= 0 && amp >= 0 && Math.abs(wanted - amp) > Math.abs(d) + 2) {
                        int target = Math.max(0, Math.min(100, amp + Math.max(-JUMP, Math.min(JUMP, d))));
                        Diary.i(TAG, "TV number " + wanted + " far from speakers " + amp + ": steps only -> " + target);
                        b.setVolume(target);
                        sent = lastSent = target;
                        int t = target;
                        ui.post(() -> {
                            AudioManager am = (AudioManager) svc.getSystemService(Context.AUDIO_SERVICE);
                            int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
                            int idx = Math.round(t * max / 100f);
                            prevTv = wanted = lastSent = Math.round(idx * 100f / max); // as tvVolume() will read it back
                            am.setStreamVolume(AudioManager.STREAM_MUSIC, idx, 0);
                        });
                    } else {
                        while (wanted >= 0 && wanted != sent) { sent = wanted; b.setVolume(sent); lastSent = sent; }
                    }
                } else {
                    // Bluetooth/Spotify/radio (or no TV cable at all): move it as many steps as were pressed (user).
                    // The music keeps playing; it goes back to the TV when the TV is turned on or via "Genopret lyd".
                    int d = steps.getAndSet(0);
                    if (d != 0) {
                        sent = Math.max(0, Math.min(100, b.volume() + d));
                        b.setVolume(sent);
                        if (wifiArc(svc)) VolumeBar.show(sent, false); // the phone's real level, not the TV's number
                    }
                    lastSent = wanted;
                }
                Boolean mute = wantedMute;
                if (mute != null) { wantedMute = null; b.setMute(mute); }
                Log.d(TAG, "volume " + sent + " (" + m + ")");
            } catch (Exception e) {
                Log.w(TAG, "volume: " + e);
                wifiFailed();
            } finally {
                busy = false;
                if ((wanted >= 0 && wanted != lastSent) || steps.get() != 0) ui.post(AudioRoute::kick); // pressed meanwhile
            }
        });
    }

    /** POWERNODE unreachable over Wi-Fi. With HDMI: hand the volume back to HDMI-CEC so the remote keeps working;
     *  the source watcher switches Wi-Fi volume on again once the POWERNODE answers (fallback, user). */
    static void wifiFailed() {
        if (arcUp(svc) && !cecVolume(svc)) {
            setCecVolume(svc, true);
            VolumeBar.ui.post(VolumeBar.hide); // Sony's bar takes over now: ours must not linger behind it
            warn("Forstærkeren svarer ikke over Wi-Fi – lydstyrken går over HDMI indtil videre");
        } else warn("Forstærkeren svarer ikke over Wi-Fi");
    }

    /** Switch the POWERNODE to the TV input (if it isn't) and give it the TV's volume. Not when HDMI-CEC does it. */
    static void toTv() {
        if (halted || svc == null || !wifiVolume(svc) || (arcUp(svc) && cecVolume(svc))) return;
        one.execute(() -> {
            try {
                BluOS b = BluOS.find(svc);
                if (b == null) return;
                List<BluOS.Input> ins = b.inputs();
                Mode m = detect(svc, ins);
                BluOS.Input in = tvInput(m, ins);
                if (!mirrors(svc, m) || in == null) return;
                // music actually playing (phone over Bluetooth/Spotify, radio): it keeps the speakers, also when the
                // PS5 wakes the TV. Paused or stopped: the TV takes over as usual (user)
                String st = b.status();
                String state = BluOS.tag(st, "state");
                if (!BluOS.source(st).equals("tv") && (state.equals("stream") || state.equals("play"))) {
                    Diary.i(TAG, "TV on, but " + BluOS.source(st) + " is playing: keeps the speakers");
                    return;
                }
                if (!in.name.equals(b.nowPlaying())) { weAskedTvAt = android.os.SystemClock.uptimeMillis(); tvChosen = true; b.play(in); }
                // The speakers keep the level they had; the TV's number follows them. (Pushing the TV's number made the
                // speakers jump to 50/100 in the morning: that number had been re-centred or came from another output.)
                for (int k = 0; k < 15 && !in.name.equals(b.nowPlaying()); k++) Thread.sleep(200);
                steps.set(0);
                syncTvToAmp(svc);
                Diary.i(TAG, "TV on -> " + in);
            } catch (Exception e) { Log.w(TAG, "toTv: " + e); }
        });
    }

    /** Cable change: log the new mode, warn if optical is in but HDMI still holds the volume. */
    static void checkCables() {
        if (svc == null) return;
        one.execute(() -> {
            try {
                BluOS b = BluOS.find(svc);
                if (b == null) return;
                Mode m = detect(svc, b.inputs());
                if (m != lastMode) Diary.i(TAG, "mode " + lastMode + " -> " + m);
                if (m == Mode.OPTICAL && arcUp(svc) && lastMode != m)
                    warn("Optisk kabel fundet, men HDMI styrer stadig lydstyrken: tag HDMI ud af forstærkeren");
                lastMode = m;
            } catch (Exception e) { Log.w(TAG, "cables: " + e); }
        });
    }

    static void warn(String text) {
        long now = SystemClock.uptimeMillis();
        if (now - lastWarn < 60_000) return; // at most once a minute
        lastWarn = now;
        ui.post(() -> Toast.makeText(svc, text, Toast.LENGTH_LONG).show());
    }
}
