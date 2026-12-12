package local.tv.hjem;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.SystemClock;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * Hjem runs in two processes (user, 2026-12-12: the TV slowed down badly after 15-20 min of SmartTube):
 *  - ":keys"  KeyService (remote keys, Wi-Fi volume, volume bar, song card, HDMI signal watch) + NowListener.
 *             Small, and kept alive by Android because the accessibility service is bound.
 *  - main     the menu, panel and screensaver: an ordinary home app again, which Android trims and may clear
 *             while another app is in front (before, the bound service pinned the photos and menu in memory).
 * The few things one side tells the other go through here: a private broadcast (only our own app holds PERM)
 * main -> keys, and a tiny file keys -> main.
 */
final class Bridge {
    static final String ACTION = "local.tv.hjem.CMD", PERM = "local.tv.hjem.INTERNAL";
    static final String INPUT_CHOSEN = "inputChosen", WE_ASKED_TV = "weAskedTv", WIFI_VOLUME = "wifiVolume",
            SHOWN = "nowShown";

    /** main -> keys */
    static void send(Context c, String what) {
        try {
            c.sendBroadcast(new Intent(ACTION).setPackage(c.getPackageName()).putExtra("what", what), PERM);
        } catch (Exception e) { Log.w("HjemBridge", "send " + what + ": " + e); }
    }

    /** In the keys process (KeyService.onServiceConnected), once. */
    static boolean listening;
    static synchronized void listen(Context keys) {
        if (listening) return;
        listening = true;
        keys.getApplicationContext().registerReceiver(new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent i) {
                String what = i.getStringExtra("what");
                if (what == null) return;
                long now = SystemClock.uptimeMillis();
                switch (what) {
                    case INPUT_CHOSEN: KeyService.inputChosenAt = now; break;
                    case WE_ASKED_TV: AudioRoute.weAskedTvAt = now; AudioRoute.tvChosen = true; break;
                    case WIFI_VOLUME: if (AudioRoute.wifiVolume(c)) AudioRoute.one.execute(() -> AudioRoute.syncTvToAmp(c)); break;
                    case SHOWN: NowPlaying.shown(c); NowPlaying.refresh(); break;
                }
            }
        }, new IntentFilter(ACTION), PERM, null);
    }

    /** keys -> main: the last other app in front (the menu fades in later after an HDMI input, see HDMI_SETTLE). */
    static void setLastOther(Context c, String pkg) {
        try (FileOutputStream o = new FileOutputStream(new File(c.getFilesDir(), "lastOther"))) {
            o.write(pkg.getBytes(StandardCharsets.UTF_8));
        } catch (Exception ignored) { }
    }

    static String takeLastOther(Context c) {
        File f = new File(c.getFilesDir(), "lastOther");
        try {
            String s = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
            setLastOther(c, "");
            return s;
        } catch (Exception e) { return ""; }
    }
}
