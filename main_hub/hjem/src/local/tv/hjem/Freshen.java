package local.tv.hjem;

import android.app.ActivityManager;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;

/**
 * Heavy apps start fresh again (user, 2026-12-12). SmartTube keeps a registry of all its screen rows that only grows
 * while its process lives; with the old, cramped setup Android killed it in the background often, now it could live
 * for hours (5 h seen), slowing down and holding ~340 MB. So: 30 min after it left the screen, its background process
 * is closed (killBackgroundProcesses: Android only does that for apps in the background, never one on screen or
 * playing in the background with a notification). Back within 30 min: nothing happens.
 */
final class Freshen {
    static final String[] APPS = {"org.smarttube.stable", "org.smarttube.beta", "com.liskovsoft.smarttubetv"};
    static final long AFTER_MS = 30 * 60_000L;
    static final Handler h = new Handler(Looper.getMainLooper());

    static boolean watched(String pkg) { for (String a : APPS) if (a.equals(pkg)) return true; return false; }

    static void frontChanged(Context c, String was, String now) {
        if (now != null && watched(now)) h.removeCallbacksAndMessages(now); // back in time: keep it
        if (was == null || !watched(was) || was.equals(now)) return;
        Context app = c.getApplicationContext();
        h.postAtTime(() -> {
            if (was.equals(KeyService.front)) return; // on screen again
            try {
                ((ActivityManager) app.getSystemService(Context.ACTIVITY_SERVICE)).killBackgroundProcesses(was);
                Diary.i("HjemMem", was + " out of sight for 30 min: background process closed (starts fresh next time)");
            } catch (Exception e) { Diary.i("HjemMem", "close " + was + ": " + e); }
        }, was, android.os.SystemClock.uptimeMillis() + AFTER_MS);
    }
}
