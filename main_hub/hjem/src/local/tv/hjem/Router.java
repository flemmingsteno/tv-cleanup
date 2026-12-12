package local.tv.hjem;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.os.Bundle;

/**
 * The TV's Home button lands here (we are the default home app). No window of its own:
 * it opens our menu, or the TV's original home screen when "Gammel menu" is chosen.
 */
public class Router extends Activity {
    static final ComponentName OLD_HOME = new ComponentName("com.google.android.tvlauncher",
            "com.google.android.tvlauncher.MainActivity");

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        go(this);
        finish();
    }

    static void go(android.content.Context a) {
        Intent i;
        if (Prefs.newMode(a)) {
            i = new Intent(a, HomeActivity.class);
        } else {
            i = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).setComponent(OLD_HOME);
        }
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        try {
            a.startActivity(i);
        } catch (Exception e) { // old home missing or disabled: always fall back to ours
            Prefs.setNewMode(a, true);
            a.startActivity(new Intent(a, HomeActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        }
        if (a instanceof Activity) ((Activity) a).overridePendingTransition(0, 0);
    }
}
