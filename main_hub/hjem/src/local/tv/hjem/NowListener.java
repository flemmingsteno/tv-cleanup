package local.tv.hjem;

import android.content.ComponentName;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.service.notification.NotificationListenerService;
import android.util.Log;

/**
 * Only here so Android lets Hjem read the TV's media sessions (granted from the laptop: cmd notification
 * allow_listener local.tv.hjem/local.tv.hjem.NowListener). Runs in the keys process: feeds the song card and stops
 * video apps when an input comes to the front. The menu process reads the sessions itself (SessionWatch).
 */
public class NowListener extends NotificationListenerService {
    SessionWatch sw;
    static NowListener self;

    @Override public void onListenerConnected() {
        super.onListenerConnected();
        self = this;
        if (sw == null) sw = new SessionWatch(this);
        sw.start();
    }

    @Override public void onListenerDisconnected() {
        super.onListenerDisconnected();
        if (sw != null) sw.stop();
        if (self == this) self = null;
        NowPlaying.fromTv(null);
    }

    /** An HDMI input came to the front (TV button, PS5…): stop everything still playing in the TV's own apps, music
     *  included (user: the rule, not the exception; SmartTube kept its sound until the video ended). Not touched: a
     *  session that only remote-controls other speakers (e.g. the TV's Spotify steering Spotify Connect on the
     *  POWERNODE), so music on the POWERNODE itself (Bluetooth, Spotify Connect) keeps playing, as designed. */
    static void stopTvApps() {
        NowListener l = self;
        if (l == null) return;
        try {
            MediaSessionManager msm = (MediaSessionManager) l.getSystemService(MEDIA_SESSION_SERVICE);
            for (MediaController mc : msm.getActiveSessions(new ComponentName(l, NowListener.class))) {
                PlaybackState ps = mc.getPlaybackState();
                if (ps == null || ps.getState() != PlaybackState.STATE_PLAYING) continue;
                MediaController.PlaybackInfo pi = mc.getPlaybackInfo();
                if (pi != null && pi.getPlaybackType() == MediaController.PlaybackInfo.PLAYBACK_TYPE_REMOTE) {
                    Diary.i(NowPlaying.TAG, "input in front: " + mc.getPackageName() + " plays elsewhere, left alone");
                    continue;
                }
                // pause first (every app honours it), then stop: the player closes as it does when going via Home
                mc.getTransportControls().pause();
                mc.getTransportControls().stop();
                Diary.i(NowPlaying.TAG, "input in front: stopped " + mc.getPackageName());
            }
        } catch (Exception e) { Log.w(NowPlaying.TAG, "stop: " + e); }
    }
}
