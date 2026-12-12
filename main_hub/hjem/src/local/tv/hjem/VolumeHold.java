package local.tv.hjem;

import android.content.Context;
import android.media.AudioManager;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.util.Log;

import java.io.FileInputStream;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Hold Vol +/- to keep going (user). The remote reports press AND release, but this TV turns a held volume key into a
 * single step and the key never reaches apps (accessibility included). What IS visible: Android's input status
 * ("dumpsys input") counts the keys held right now per remote ("KeyDowns: 1 keys currently down").
 * So: after a volume change, poll that count every 100 ms; while a key is still held after HOLD_DELAY, step the
 * volume ourselves in the same direction, accelerating (2/s + 0.5/s per s, user's pick).
 * Needs: adb shell pm grant local.tv.hjem android.permission.DUMP
 */
final class VolumeHold {
    static final String TAG = "HjemHold";
    static final long HOLD_DELAY = 500, POLL = 100;
    /** One hold: at most 4 s / 25 steps (was 15 s, enough to reach 100 from anywhere). */
    static final long MAX_HOLD_MS = 4000;
    static final int MAX_STEPS = 25;
    static final float RATE0 = 4f, ACCEL = 1f; // steps/s, steps/s per s (user: doubled from 2 / 0.5, Dec 9)

    final Context ctx;
    final AudioManager am;
    final Handler poller, stepper; // separate threads: reading the input status (40-100 ms) never delays a step
    volatile boolean active;
    volatile long heldAt;           // last time the status said "a key is held"
    volatile long lastOwnStep;
    int dir, n;
    long since;

    VolumeHold(Context c) {
        ctx = c.getApplicationContext();
        am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
        poller = thread("vol-hold-poll");
        stepper = thread("vol-hold-step");
        poller.post(VolumeHold::settle); // resting counts at start
    }

    static Handler thread(String name) {
        HandlerThread t = new HandlerThread(name);
        t.start();
        return new Handler(t.getLooper());
    }

    /** The TV's volume just changed by delta (from a press, or from our own steps). */
    void onVolumeChanged(int delta) {
        if (delta == 0 || active || SystemClock.uptimeMillis() - lastOwnStep < 400) return;
        if (!AudioRoute.wifiVolume(ctx)) return;
        dir = delta > 0 ? 1 : -1;
        since = SystemClock.uptimeMillis();
        heldAt = since; // the press itself
        n = 0;
        active = true;
        poller.post(poll);
        scheduleNext();
    }

    /** Keeps heldAt fresh while the key is down; ends the hold on release. */
    final Runnable poll = new Runnable() {
        @Override public void run() {
            if (!active) return;
            int held = keysDown();
            if (held > 0) heldAt = SystemClock.uptimeMillis();
            else { active = false; stepper.removeCallbacksAndMessages(null); return; } // released / unreadable
            if (SystemClock.uptimeMillis() - since > MAX_HOLD_MS || n >= MAX_STEPS) { // safety: never a runaway
                active = false;
                stepper.removeCallbacksAndMessages(null);
                Log.i(TAG, "hold stopped by the safety limit (" + n + " steps)");
                settle(); // a count stuck "down" is the resting state from now on
                return;
            }
            poller.postDelayed(this, POLL);
        }
    };

    /** Step k lands exactly where the curve RATE0*t + ACCEL*t^2/2 reaches k: evenly paced, smoothly faster. */
    void scheduleNext() {
        int k = n + 1;
        double t = (-RATE0 + Math.sqrt(RATE0 * RATE0 + 2 * ACCEL * k)) / ACCEL; // seconds after HOLD_DELAY
        stepper.postAtTime(stepRun, since + HOLD_DELAY + (long) (t * 1000));
    }

    final Runnable stepRun = new Runnable() {
        @Override public void run() {
            // only step if the latest reading (at most ~250 ms old) still says "held": never runs on after release
            if (!active || SystemClock.uptimeMillis() - heldAt > 250 || n >= MAX_STEPS) return;
            n++;
            step();
            scheduleNext();
        }
    };

    void step() {
        lastOwnStep = SystemClock.uptimeMillis();
        try {
            am.adjustStreamVolume(AudioManager.STREAM_MUSIC, dir > 0 ? AudioManager.ADJUST_RAISE : AudioManager.ADJUST_LOWER,
                    AudioManager.FLAG_SHOW_UI);
        } catch (Exception e) { Log.w(TAG, "step: " + e); }
    }

    static final Pattern DEV = Pattern.compile("^\\s*Device (-?\\d+):", Pattern.MULTILINE),
            DOWN = Pattern.compile("KeyDowns: (\\d+)");

    /** Each input device's "keys down" count when nothing is held. A count stuck above 0 (a Bluetooth remote that
     *  lost a key-up, e.g. going to sleep mid-press) used to look like a held key forever: one short press then ran
     *  the volume up for the whole safety time, to 100 (suspected cause of the parents' jumps). Now only counts
     *  ABOVE the device's resting count mean "held"; resting counts are refreshed whenever a hold ends. */
    static final java.util.Map<String, Integer> rest = new java.util.HashMap<>();

    /** Keys held beyond the resting counts (0 = none); -1 if the status can't be read. */
    static int keysDown() {
        java.util.Map<String, Integer> now = readDowns();
        if (now == null) return -1;
        int n = 0;
        synchronized (rest) {
            for (java.util.Map.Entry<String, Integer> e : now.entrySet()) {
                Integer r = rest.get(e.getKey());
                n += Math.max(0, e.getValue() - (r == null ? 0 : r));
            }
        }
        return n;
    }

    /** After a hold (or at start): whatever is "down" now while nobody holds a key is the resting state. */
    static void settle() {
        java.util.Map<String, Integer> now = readDowns();
        if (now == null) return;
        synchronized (rest) { rest.clear(); rest.putAll(now); }
        int stuck = 0;
        for (int v : now.values()) stuck += v;
        if (stuck > 0) Log.i(TAG, "input devices report " + stuck + " key(s) down at rest: ignored from now on");
    }

    /** Device id -> its "KeyDowns" count, from the input service's status; null if unreadable. */
    static java.util.Map<String, Integer> readDowns() {
        try {
            IBinder b = (IBinder) Class.forName("android.os.ServiceManager")
                    .getMethod("getService", String.class).invoke(null, "input");
            if (b == null) return null;
            ParcelFileDescriptor[] p = ParcelFileDescriptor.createPipe();
            b.dumpAsync(p[1].getFileDescriptor(), new String[0]);
            p[1].close();
            String out;
            try (FileInputStream in = new FileInputStream(p[0].getFileDescriptor())) { out = Net.str(Net.readAll(in)); }
            p[0].close();
            java.util.Map<String, Integer> res = new java.util.HashMap<>();
            // walk the dump once: each "KeyDowns" belongs to the last "Device N:" line above it
            Matcher d = DEV.matcher(out), k = DOWN.matcher(out);
            String dev = "?";
            boolean more = d.find();
            while (k.find()) {
                while (more && d.start() < k.start()) { dev = d.group(1); more = d.find(); }
                res.put(dev, Integer.parseInt(k.group(1)));
            }
            return res.isEmpty() ? null : res;
        } catch (Throwable e) {
            Log.w(TAG, "keysDown: " + e);
            return null;
        }
    }
}
