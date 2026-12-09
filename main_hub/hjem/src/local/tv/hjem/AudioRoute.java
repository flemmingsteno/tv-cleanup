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
 * POWERNODE over Wi-Fi ("Wi-Fi-lydstyrke"): same 0-100 scale as with HDMI, every press counts, sound follows within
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
        Prefs.sp(c).edit().putBoolean("wifiVolume", on).apply();
        setCecVolume(c, !on); // with HDMI: on = the TV stops sending volume over HDMI-CEC, we send it over Wi-Fi
        if (on) one.execute(() -> syncTvToAmp(c));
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
        try {
            android.provider.Settings.Global.putInt(c.getContentResolver(), CEC_VOLUME, on ? 1 : 0);
            Log.i(TAG, "HDMI-CEC volume " + (on ? "on" : "off"));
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
            prevTv = v;
            wanted = lastSent = v;
            am.setStreamVolume(AudioManager.STREAM_MUSIC, Math.round(v * max / 100f), 0);
            Log.i(TAG, "TV volume synced to POWERNODE: " + v);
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
    /** Put the POWERNODE back on the TV (any cable). HDMI or no answer over Wi-Fi: also the old TV-side routine. */
    static void restore(Context ctx, Listener l) {
        Context c = ctx.getApplicationContext();
        Handler ui = new Handler(Looper.getMainLooper());
        l.step("Genopretter lyden…", false);
        new Thread(() -> {
            Mode m = Mode.NONE;
            try {
                BluOS b = BluOS.find(c);
                if (b != null) {
                    List<BluOS.Input> ins = b.inputs();
                    m = detect(c, ins);
                    BluOS.Input in = tvInput(m, ins);
                    Log.i(TAG, "restore: mode " + m + " input " + in + " inputs " + ins);
                    if (in != null) {
                        b.play(in);
                        if (mirrors(c, m)) b.setVolume(tvVolume(c));
                        if (m != Mode.HDMI) { // nothing else to fix on the TV side
                            String name = in.name;
                            ui.post(() -> l.step("Lyden er genoprettet ✓ (" + name + ")", true));
                            return;
                        }
                    }
                }
            } catch (Exception e) { Log.w(TAG, "restore: " + e); }
            // HDMI (or the POWERNODE didn't answer): also the TV-side dance that re-establishes HDMI ARC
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
    static volatile Boolean wantedMute;
    static long lastWarn;
    static Mode lastMode;

    static boolean started;

    /** Once per process: Android re-connects the accessibility service now and then (e.g. around sleep), and each
     *  extra start used to add another source watcher; a stale one reset Spotify to 2 after a volume press (bug). */
    static synchronized void start(Context service) {
        if (started) return;
        started = true;
        svc = service.getApplicationContext();
        hold = new VolumeHold(svc); // hold Vol +/- to keep going
        prevTv = tvVolume(svc); // starting point, so the very first press already has a direction
        IntentFilter f = new IntentFilter("android.media.VOLUME_CHANGED_ACTION");
        f.addAction("android.media.STREAM_MUTE_CHANGED_ACTION");
        svc.registerReceiver(new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent i) {
                if (i.getIntExtra("android.media.EXTRA_VOLUME_STREAM_TYPE", -1) != AudioManager.STREAM_MUSIC) return;
                if ("android.media.STREAM_MUTE_CHANGED_ACTION".equals(i.getAction())) {
                    wantedMute = i.getBooleanExtra("android.media.EXTRA_STREAM_VOLUME_MUTED", false);
                    if (wifiArc(c) && wifiVolume(c)) VolumeBar.show(tvVolume(c), wantedMute);
                } else {
                    int v = tvVolume(c);
                    if (prevTv >= 0) { steps.addAndGet(v - prevTv); if (hold != null) hold.onVolumeChanged(v - prevTv); }
                    prevTv = v;
                    wanted = v;
                    // Sony shows no bar for HDMI without CEC volume: ours, straight away (the sound follows over Wi-Fi)
                    if (wifiArc(c) && wifiVolume(c)) VolumeBar.show(v, false);
                }
                kick();
            }
        }, f);
        svc.registerReceiver(new BroadcastReceiver() { // TV turned on: POWERNODE back to the TV
            @Override public void onReceive(Context c, Intent i) { toTv(); }
        }, new IntentFilter(Intent.ACTION_SCREEN_ON));
        AudioManager am = (AudioManager) svc.getSystemService(Context.AUDIO_SERVICE);
        am.registerAudioDeviceCallback(new AudioDeviceCallback() { // a cable went in or out
            @Override public void onAudioDevicesAdded(AudioDeviceInfo[] d) { checkCables(); }
            @Override public void onAudioDevicesRemoved(AudioDeviceInfo[] d) { checkCables(); }
        }, ui);
        checkCables();
        watchSource();
    }

    /** Volume a phone starts at when it takes over the speakers (Bluetooth / Spotify Connect) (user). */
    static final int PHONE_START_VOLUME = 2;
    /** After starting a phone at 2: for PHONE_GUARD_MS, a single rise bigger than PHONE_MAX_JUMP is the phone's stale
     *  level coming back; it becomes one PHONE_STEP instead (Spotify on a phone steps by 4). */
    static final long PHONE_GUARD_MS = 60_000;
    static final int PHONE_MAX_JUMP = 5, PHONE_STEP = 4;

    /** Follows the POWERNODE's status (long poll): when Bluetooth or Spotify takes over, start it at volume 2. */
    static void watchSource() {
        Thread t = new Thread(() -> {
            String prev = null, etag = null;
            long phoneAt = 0; int lastVol = -1;
            while (true) {
                try {
                    BluOS b = BluOS.find(svc);
                    if (b == null) { Thread.sleep(60_000); continue; }
                    String st = b.statusChange(etag, 60);
                    etag = BluOS.etag(st);
                    String src = BluOS.source(st);
                    if (wifiVolume(svc) && arcUp(svc) && cecVolume(svc)) { // answering again after a fallback
                        setCecVolume(svc, false);
                        syncTvToAmp(svc);
                    }
                    if (prev != null && !prev.equals("tv") && src.equals("tv") && wifiArc(svc)) syncTvToAmp(svc);
                    boolean phone = src.equals("bluetooth") || src.equals("spotify");
                    int vol = -1;
                    try { vol = Integer.parseInt(BluOS.tag(st, "volume").trim()); } catch (Exception ignored) { }
                    if (prev != null && !src.equals(prev) && phone) {
                        b.setVolume(PHONE_START_VOLUME);
                        phoneAt = android.os.SystemClock.uptimeMillis();
                        lastVol = PHONE_START_VOLUME;
                        Log.i(TAG, prev + " -> " + src + ": volume " + PHONE_START_VOLUME);
                    } else if (phone && vol >= 0 && lastVol >= 0
                            && android.os.SystemClock.uptimeMillis() - phoneAt < PHONE_GUARD_MS
                            && vol - lastVol > PHONE_MAX_JUMP) {
                        // The phone (Spotify app / Bluetooth) still remembers its old level and sends "old + one step":
                        // 2 -> 10 at once. Pull it back to one step above where it was (user saw the jump, 2026-12-09).
                        int fixed = lastVol + PHONE_STEP;
                        b.setVolume(fixed);
                        Log.i(TAG, "phone jumped " + lastVol + " -> " + vol + ": back to " + fixed);
                        vol = fixed;
                    }
                    if (vol >= 0) lastVol = vol;
                    if (!phone) phoneAt = 0;
                    prev = src;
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
        if (busy || svc == null || !wifiVolume(svc)) return;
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
                if (mirrors(svc, m) && in != null && in.name.equals(b.nowPlaying())) {
                    // playing the TV: the POWERNODE follows the TV's number (old 0-100 scale)
                    steps.set(0);
                    while (wanted >= 0 && wanted != sent) { sent = wanted; b.setVolume(sent); lastSent = sent; }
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
            warn("Forstærkeren svarer ikke over Wi-Fi – lydstyrken går over HDMI indtil videre");
        } else warn("Forstærkeren svarer ikke over Wi-Fi");
    }

    /** Switch the POWERNODE to the TV input (if it isn't) and give it the TV's volume. Not when HDMI-CEC does it. */
    static void toTv() {
        if (svc == null || !wifiVolume(svc) || (arcUp(svc) && cecVolume(svc))) return;
        one.execute(() -> {
            try {
                BluOS b = BluOS.find(svc);
                if (b == null) return;
                List<BluOS.Input> ins = b.inputs();
                Mode m = detect(svc, ins);
                BluOS.Input in = tvInput(m, ins);
                if (!mirrors(svc, m) || in == null) return;
                if (!in.name.equals(b.nowPlaying())) b.play(in);
                b.setVolume(tvVolume(svc));
                prevTv = tvVolume(svc);
                steps.set(0);
                Log.i(TAG, "TV on -> " + in);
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
                if (m != lastMode) Log.i(TAG, "mode " + lastMode + " -> " + m);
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
