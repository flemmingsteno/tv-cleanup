package local.tv.hjem;

import android.app.Activity;
import android.os.Bundle;
import android.widget.Toast;

/** "Ny menu" app in the old home's app list: turns everything of ours on again (Switcher) and opens our menu. */
public class NewMenuActivity extends Activity {
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        // the old home has no message area of ours: repeat a toast every few seconds until it's done (about a minute)
        final android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
        final boolean[] done = {false};
        Runnable remind = new Runnable() {
            @Override public void run() {
                if (done[0]) return;
                Toast.makeText(getApplicationContext(), "Skifter til den nye menu… vent venligst, det tager omkring et minut", Toast.LENGTH_LONG).show();
                h.postDelayed(this, 3500);
            }
        };
        remind.run();
        android.content.Context app = getApplicationContext();
        Switcher.apply(app, (ok, msg) -> {
            done[0] = true;
            if (!ok) { Toast.makeText(app, "Kunne ikke skifte: " + msg, Toast.LENGTH_LONG).show(); return; }
            Prefs.setNewMode(app, true);
            Router.go(app);
        });
        finish();
    }
}
