package local.tv.hjem;

import android.app.Activity;
import android.os.Bundle;

/** "Ny menu" tile in the old home screen: switches back to our menu. */
public class NewMenuActivity extends Activity {
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        Prefs.setNewMode(this, true);
        Router.go(this);
        finish();
    }
}
