package local.tv.hjem;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.io.FileWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Hjem's own lasting log of the events that matter (volume, speaker switches, hand-backs, stopped apps). The TV's
 * logcat holds only ~3 minutes (1 MB, very chatty), too short to find out afterwards what happened overnight.
 * File: /sdcard/Android/data/local.tv.hjem/files/diary.txt (2 x 300 KB). Read: adb shell cat <that file>.
 */
final class Diary {
    static Context app;
    static final Object lock = new Object();

    static void init(Context c) { if (app == null) app = c.getApplicationContext(); }

    static void i(String tag, String msg) {
        Log.i(tag, msg);
        Context c = app;
        if (c == null) return;
        String line = new SimpleDateFormat("MM-dd HH:mm:ss", Locale.ROOT).format(new Date()) + " " + tag + ": " + msg + "\n";
        synchronized (lock) {
            try {
                File f = new File(c.getExternalFilesDir(null), "diary.txt");
                if (f.length() > 300_000) { File old = new File(f.getPath() + ".1"); old.delete(); f.renameTo(old); }
                try (FileWriter w = new FileWriter(f, true)) { w.write(line); }
            } catch (Exception ignored) { }
        }
    }
}
