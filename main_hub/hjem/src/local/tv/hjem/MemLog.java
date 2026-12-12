package local.tv.hjem;

import android.content.Context;
import android.os.Debug;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.PowerManager;
import android.util.Log;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Memory diary for the "TV gets slow after 15-20 min of SmartTube" report (user, 2026-12-12): every 2 minutes while
 * the screen is on, one line (time, front app, available/free/cached memory, swap in use, Hjem's own size) to the
 * log (tag HjemMem) and to /sdcard/Android/data/local.tv.hjem/files/memlog.txt (adb can read that; ~300 KB, 2 files).
 */
final class MemLog {
    static final long EVERY = 120_000;
    static Handler h;

    static synchronized void start(Context ctx) {
        if (h != null) return;
        Context c = ctx.getApplicationContext();
        HandlerThread t = new HandlerThread("memlog");
        t.start();
        h = new Handler(t.getLooper());
        h.post(new Runnable() {
            @Override public void run() {
                try {
                    PowerManager pm = (PowerManager) c.getSystemService(Context.POWER_SERVICE);
                    if (pm.isInteractive()) write(c);
                } catch (Exception e) { Log.w("HjemMem", "" + e); }
                h.postDelayed(this, EVERY);
            }
        });
    }

    /** The menu process (local.tv.hjem), if it is running: -1 = Android has cleared it (fine, that's the point). */
    static long menuMB(Context c) {
        try {
            android.app.ActivityManager am = (android.app.ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE);
            for (android.app.ActivityManager.RunningAppProcessInfo p : am.getRunningAppProcesses())
                if (p.processName.equals(c.getPackageName()))
                    return am.getProcessMemoryInfo(new int[]{p.pid})[0].getTotalPss() / 1024;
        } catch (Exception ignored) { }
        return -1;
    }

    static void write(Context c) throws Exception {
        long avail = -1, free = -1, cached = -1, swapFree = -1, swapTotal = -1;
        try (BufferedReader r = new BufferedReader(new FileReader("/proc/meminfo"))) {
            for (String l; (l = r.readLine()) != null; ) {
                String[] p = l.split("\\s+");
                if (p.length < 2) continue;
                long kb = Long.parseLong(p[1]);
                switch (p[0]) {
                    case "MemAvailable:": avail = kb; break;
                    case "MemFree:": free = kb; break;
                    case "Cached:": cached = kb; break;
                    case "SwapFree:": swapFree = kb; break;
                    case "SwapTotal:": swapTotal = kb; break;
                }
            }
        }
        String line = new SimpleDateFormat("MM-dd HH:mm", Locale.ROOT).format(new Date())
                + " front=" + KeyService.front
                + " availMB=" + avail / 1024 + " freeMB=" + free / 1024 + " cachedMB=" + cached / 1024
                + " swapUsedMB=" + (swapTotal - swapFree) / 1024 + " keysMB=" + Debug.getPss() / 1024
                + " menuMB=" + menuMB(c);
        Log.i("HjemMem", line);
        File f = new File(c.getExternalFilesDir(null), "memlog.txt"); // /sdcard/Android/data/local.tv.hjem/files: adb can read it
        if (f.length() > 300_000) { File old = new File(f.getPath() + ".1"); old.delete(); f.renameTo(old); }
        try (FileWriter w = new FileWriter(f, true)) { w.write(line + "\n"); }
    }
}
