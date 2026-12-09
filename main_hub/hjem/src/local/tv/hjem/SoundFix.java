package local.tv.hjem;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;

/**
 * "Genopret lyd": what the parents do by hand: speakers -> TV-højttaler, wait 3 s, -> Lydsystem.
 * Uses Sony's own audio-output service (com.sony.dtv.audiooutput, exported, no permission needed).
 * AIDL: 1 = getSpeakers(): String, 2 = setSpeakers(String) with "tv_speakers" / "audio_system".
 */
final class SoundFix {
    interface Listener { void step(String text, boolean done); }

    private static final String PKG = "com.sony.dtv.audiooutput";
    private static final String DESC = "com.sony.dtv.audiooutput.IAudioOutputService";

    static void run(Context ctx, Listener l) {
        Context app = ctx.getApplicationContext();
        Handler ui = new Handler(Looper.getMainLooper());
        ServiceConnection conn = new ServiceConnection() {
            @Override public void onServiceConnected(ComponentName n, IBinder b) {
                ServiceConnection self = this;
                new Thread(() -> {
                    try {
                        ui.post(() -> l.step("Skifter til TV-højttaler…", false));
                        set(b, "tv_speakers");
                        for (int s = 3; s > 0; s--) {
                            int left = s;
                            ui.post(() -> l.step("Venter " + left + " sek…", false));
                            Thread.sleep(1000);
                        }
                        ui.post(() -> l.step("Skifter tilbage til lydanlæg…", false));
                        set(b, "audio_system");
                        Thread.sleep(800);
                        String now = get(b);
                        ui.post(() -> l.step("audio_system".equals(now) ? "Lyden er genoprettet ✓"
                                : "Lydanlæg ikke valgt (" + now + ")", true));
                    } catch (Exception e) {
                        ui.post(() -> l.step("Kunne ikke skifte lyd: " + e.getMessage(), true));
                    } finally {
                        ui.post(() -> { try { app.unbindService(self); } catch (Exception ignored) { } });
                    }
                }).start();
            }
            @Override public void onServiceDisconnected(ComponentName n) { }
        };
        boolean ok;
        try {
            ok = app.bindService(new Intent(DESC).setPackage(PKG), conn, Context.BIND_AUTO_CREATE);
        } catch (Exception e) { ok = false; }
        if (!ok) l.step("Sonys lydtjeneste blev ikke fundet", true);
        else l.step("Genopretter lyden…", false);
    }

    private static void set(IBinder b, String value) throws Exception {
        Parcel d = Parcel.obtain(), r = Parcel.obtain();
        try {
            d.writeInterfaceToken(DESC);
            d.writeString(value);
            b.transact(2, d, r, 0);
            r.readException();
        } finally { d.recycle(); r.recycle(); }
    }

    private static String get(IBinder b) throws Exception {
        Parcel d = Parcel.obtain(), r = Parcel.obtain();
        try {
            d.writeInterfaceToken(DESC);
            b.transact(1, d, r, 0);
            r.readException();
            return r.readString();
        } finally { d.recycle(); r.recycle(); }
    }
}
