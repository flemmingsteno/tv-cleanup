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
    static final float RATE0 = 2f, ACCEL = 0.5f; // steps/s, steps/s per s (user's pick)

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
            if (SystemClock.uptimeMillis() - since > 15_000) { active = false; return; } // safety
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
            if (!active || SystemClock.uptimeMillis() - heldAt > 250) return;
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

    static final Pattern DOWN = Pattern.compile("KeyDowns: (\\d+)");

    /** Sum of "KeyDowns" over all input devices; -1 if the status can't be read (permission missing). */
    static int keysDown() {
        try {
            IBinder b = (IBinder) Class.forName("android.os.ServiceManager")
                    .getMethod("getService", String.class).invoke(null, "input");
            if (b == null) return -1;
            ParcelFileDescriptor[] p = ParcelFileDescriptor.createPipe();
            b.dumpAsync(p[1].getFileDescriptor(), new String[0]);
            p[1].close();
            String out;
            try (FileInputStream in = new FileInputStream(p[0].getFileDescriptor())) { out = Net.str(Net.readAll(in)); }
            p[0].close();
            Matcher m = DOWN.matcher(out);
            int n = 0;
            boolean any = false;
            while (m.find()) { any = true; n += Integer.parseInt(m.group(1)); }
            return any ? n : -1;
        } catch (Throwable e) {
            Log.w(TAG, "keysDown: " + e);
            return -1;
        }
    }
}
