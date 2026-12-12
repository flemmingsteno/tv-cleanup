package local.tv.hjem;

import android.content.ComponentName;
import android.content.Context;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.util.Log;

import java.util.ArrayList;
import java.util.List;

/**
 * Follows the music apps' media sessions on the TV (Spotify…) for NowPlaying. Used by NowListener in the keys
 * process (song card) and by NowPlaying itself in the menu process while the menu or screensaver is on screen.
 * Only music apps are followed: video apps update their session all the time.
 */
final class SessionWatch {
    final MediaSessionManager msm;
    final ComponentName me;
    final List<MediaController> watched = new ArrayList<>();
    final MediaController.Callback cb = new MediaController.Callback() {
        @Override public void onPlaybackStateChanged(PlaybackState s) { update(); }
        @Override public void onMetadataChanged(MediaMetadata m) { update(); }
        @Override public void onSessionDestroyed() { update(); }
    };
    final MediaSessionManager.OnActiveSessionsChangedListener changed = this::watch;

    SessionWatch(Context c) {
        msm = (MediaSessionManager) c.getSystemService(Context.MEDIA_SESSION_SERVICE);
        me = new ComponentName(c, NowListener.class);
    }

    void start() {
        try {
            msm.addOnActiveSessionsChangedListener(changed, me);
            watch(msm.getActiveSessions(me));
        } catch (Exception e) { Log.w(NowPlaying.TAG, "sessions: " + e); }
    }

    void stop() {
        try { msm.removeOnActiveSessionsChangedListener(changed); } catch (Exception ignored) { }
        for (MediaController mc : watched) mc.unregisterCallback(cb);
        watched.clear();
    }

    void watch(List<MediaController> sessions) {
        for (MediaController mc : watched) mc.unregisterCallback(cb);
        watched.clear();
        if (sessions != null) for (MediaController mc : sessions) {
            if (!NowPlaying.isMusicApp(mc.getPackageName())) continue;
            mc.registerCallback(cb);
            watched.add(mc);
        }
        update();
    }

    void update() { NowPlaying.fromTv(new ArrayList<>(watched)); }
}
