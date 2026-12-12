package local.tv.hjem;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Small settings store: which menu is active and the 9 front-page apps. */
final class Prefs {
    static final String[] DEFAULT_FAVS = {
            "dk.dr.tvplayer", "dk.tv2.tv2playtv", "com.netflix.ninja",
            "com.google.android.youtube.tv", "com.viaplay.android", "com.skyshowtime.skyshowtime.google",
            "com.disney.disneyplus", "com.amazon.amazonvideo.livingroom", "com.spotify.tv.android"};

    /** Two processes read these (see Bridge): MULTI_PROCESS re-reads the file when the other one changed it. */
    @SuppressWarnings("deprecation")
    static SharedPreferences sp(Context c) { return c.getSharedPreferences("hjem", Context.MODE_MULTI_PROCESS); }

    /** "new" = our menu, "old" = the TV's original home screen. */
    static boolean newMode(Context c) { return !"old".equals(sp(c).getString("mode", "new")); }
    static void setNewMode(Context c, boolean on) { sp(c).edit().putString("mode", on ? "new" : "old").apply(); }

    /** Front-page apps in order (3 per row, as many rows as needed). */
    static List<String> favs(Context c) {
        String s = sp(c).getString("favs", null);
        List<String> out = new ArrayList<>();
        if (s == null) out.addAll(Arrays.asList(DEFAULT_FAVS));
        else for (String p : s.split(",")) if (!p.isEmpty() && !out.contains(p)) out.add(p);
        return out;
    }
    static void setFavs(Context c, List<String> favs) {
        StringBuilder b = new StringBuilder();
        for (String p : favs) if (p != null) { if (b.length() > 0) b.append(','); b.append(p); }
        sp(c).edit().putString("favs", b.toString()).apply();
    }
}
