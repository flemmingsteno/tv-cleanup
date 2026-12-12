package local.tv.hjem;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

/**
 * The parents' fallback, on the TV itself (user, 2026-12-09):
 *  "Gammel menu" = everything back to how the TV was before Hjem: disabled apps on again, settings back,
 *                  the TV's own home screen, our remote/volume service and screensaver off.
 *  "Ny menu" (app in the old home's app list) = all of it again.
 * Runs through LocalAdb (the TV's own adbd), since a normal app can't re-enable packages.
 * Keep in step with ../../../../../changed.txt and restore.sh.
 */
final class Switcher {
    static final String TAG = "HjemSwitch";
    interface Done { void done(boolean ok, String msg); }

    /** pm disable-user --user 0 ; changed.txt */
    static final String[] PKGS = {
        "com.google.android.tvlauncher", "tv.samba.ssm", "com.sony.dtv.interactivetvutil.output",
        "com.sony.dtv.interactivetvutil", "com.sonyericsson.idd.agent", "com.sony.dtv.sonybugreportsys",
        "com.google.android.tv.bugreportsender", "com.google.android.feedback", "com.sony.dtv.promos",
        "com.sony.dtv.sonyselect", "com.google.android.tvrecommendations", "com.google.android.tv.assistant",
        "com.google.android.katniss", "com.sony.dtv.assistantadapter", "com.sony.dtv.seeds.iot.remotestart",
        "com.sony.dtv.airplayapp", "com.sony.dtv.homekit", "com.google.android.apps.tachyon",
        "com.sony.dtv.b2b.rs232csupport", "com.sony.dtv.demosupport", "com.sony.dtv.demosystemsupport",
        "com.sony.dtv.multiscreendemo", "com.sony.dtv.youview", "com.sony.dtv.hbbtvplayer",
        "com.sony.dtv.reminderservice", "com.sony.dtv.recapp", "com.sony.dtv.recservice", "com.sony.dtv.oadservice",
        "com.sony.dtv.broadcastservicesetup", "com.sony.dtv.broadcastclock.broadcastrequirementcontrol",
        "com.sony.dtv.broadcastclock.clocksyncservice", "com.sony.dtv.tvinput.tuner", "com.sony.dtv.livingfit",
    };
    /** Persistent system apps start even when disabled: these are also removed for user 0 (kept on the system). */
    static final String[] PERSISTENT = {"com.sony.dtv.interactivetvutil", "com.sony.dtv.airplayapp", "com.sony.dtv.homekit"};
    static final String KEYS = "local.tv.hjem/local.tv.hjem.KeyService";

    static String revertCmd() {
        StringBuilder s = new StringBuilder();
        // our remote/volume service off FIRST: it must not "repair" settings while they are being put back
        s.append("settings put secure enabled_accessibility_services \"\"; sleep 1; ");
        for (String p : PKGS) s.append("cmd package install-existing ").append(p).append(" >/dev/null 2>&1; pm enable ").append(p).append(" >/dev/null 2>&1; echo on ").append(p).append("; ");
        s.append("settings put global wifi_scan_always_enabled 1; settings put secure send_action_app_error 1; ")
         .append("settings put global window_animation_scale 1.0; settings put global transition_animation_scale 1.0; ")
         .append("settings put secure screensaver_components com.google.android.backdrop/.Backdrop; ")
         .append("settings put system dim_screen 1; settings put global hdmi_control_volume_control_enabled 1; ")
         .append("cmd package set-home-activity com.google.android.tvlauncher/.MainActivity; ")
         .append("settings put global hdmi_control_volume_control_enabled 1; echo DONE"); // again, at the very end
        return s.toString();
    }

    static String applyCmd(Context c) {
        StringBuilder s = new StringBuilder();
        s.append("cmd package set-home-activity local.tv.hjem/.Router; ");
        s.append("settings put secure enabled_accessibility_services ").append(KEYS).append("; settings put secure accessibility_enabled 1; ");
        s.append("settings put global wifi_scan_always_enabled 0; settings put secure send_action_app_error 0; ")
         .append("settings put global window_animation_scale 0.5; settings put global transition_animation_scale 0.5; ")
         .append("settings put secure screensaver_components local.tv.hjem/local.tv.hjem.HjemDream; ")
         .append("settings put system dim_screen 0; ")
         .append("settings put global hdmi_control_volume_control_enabled ").append(AudioRoute.wifiVolume(c) ? 0 : 1).append("; ");
        for (String p : PKGS) s.append("pm disable-user --user 0 ").append(p).append(" >/dev/null 2>&1; echo off ").append(p).append("; ");
        for (String p : PERSISTENT) s.append("pm uninstall -k --user 0 ").append(p).append(" >/dev/null 2>&1; echo removed ").append(p).append("; ");
        s.append("echo DONE");
        return s.toString();
    }

    static void revert(Context c, Done d) { run(c, revertCmd(), d); }
    static void apply(Context c, Done d) { run(c, applyCmd(c), d); }

    private static void run(Context ctx, String cmd, Done d) {
        Context c = ctx.getApplicationContext();
        Handler ui = new Handler(Looper.getMainLooper());
        new Thread(() -> {
            boolean ok; String msg;
            try {
                String out = LocalAdb.shell(c, cmd, 60_000);
                ok = out.contains("DONE");
                msg = ok ? "" : out.trim();
                Log.i(TAG, (ok ? "done: " : "failed: ") + cmd.length() + " chars " + msg);
            } catch (Exception e) {
                ok = false;
                msg = "Fejlfinding over netværk svarer ikke (" + e.getClass().getSimpleName() + ")";
                Log.w(TAG, "adb: " + e);
            }
            boolean fOk = ok; String fMsg = msg;
            ui.post(() -> d.done(fOk, fMsg));
        }).start();
    }
}
