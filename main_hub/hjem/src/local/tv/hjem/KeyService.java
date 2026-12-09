package local.tv.hjem;

import android.accessibilityservice.AccessibilityService;
import android.content.Intent;
import android.util.Log;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityEvent;

/**
 * Catches the remote's settings button before Sony's quick settings get it, and opens our panel instead.
 * Enabled from the laptop: settings put secure enabled_accessibility_services local.tv.hjem/local.tv.hjem.KeyService
 */
public class KeyService extends AccessibilityService {
    /** Last app in front other than us / system UI (com.sony.dtv.tvx = watching an HDMI input). */
    static volatile String lastOther = "";

    @Override public void onAccessibilityEvent(AccessibilityEvent e) {
        if (e.getEventType() != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED || e.getPackageName() == null) return;
        String p = e.getPackageName().toString();
        if (!p.equals(getPackageName()) && !p.equals("com.android.systemui")) lastOther = p;
    }
    @Override public void onInterrupt() { }

    @Override protected void onServiceConnected() {
        super.onServiceConnected();
        try { AudioRoute.start(this); } catch (Exception e) { Log.w("HjemAudio", "start: " + e); } // Wi-Fi volume
    }

    @Override protected boolean onKeyEvent(KeyEvent e) {
        if (e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0) Log.d("HjemKeys", "key " + e.getKeyCode());
        int c = e.getKeyCode();
        // Sony's remote sends BUTTON_2 (189) for its settings button (seen 2026-12-08); F12 = emulator testing
        if (c != KeyEvent.KEYCODE_BUTTON_2 && c != KeyEvent.KEYCODE_SETTINGS && c != KeyEvent.KEYCODE_F12) return false;
        if (e.getAction() == KeyEvent.ACTION_UP) {
            try {
                startActivity(new Intent(this, PanelActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            } catch (Exception ex) { Log.w("HjemKeys", "panel: " + ex); }
        }
        return true; // swallow both down and up: Sony's panel must not open as well
    }
}
