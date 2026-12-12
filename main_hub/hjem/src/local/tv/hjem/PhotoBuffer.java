package local.tv.hjem;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.Log;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;

/**
 * At most 5 photos on the TV (user, 2026-12-12), each stored at screen size (1920x1080, a 4K original took 33 MB in
 * memory, now ~8 MB) so showing one is a quick decode, never a download:
 *   menu:        menuPrev, bg.jpg (= the photo on screen, name kept), menuNext (fetched ahead)
 *   screensaver: dreamCur, dreamNext (fetched ahead)
 * Without a connection the screensaver rotates through whichever of the 5 it has.
 * Every slot has a small .json next to it with the photo's url and credit.
 */
final class PhotoBuffer {
    static final String TAG = "HjemPhoto";
    static final int W = 1920, H = 1080;
    static final String MENU_PREV = "menuPrev", MENU_NEXT = "menuNext", DREAM_CUR = "dreamCur", DREAM_NEXT = "dreamNext";
    /** Rotation order offline: all five, the menu's photo included. */
    static final String[] ALL = {MENU_PREV, "bg", MENU_NEXT, DREAM_CUR, DREAM_NEXT};

    static final class Meta {
        final String url, credit;
        Meta(String url, String credit) { this.url = url; this.credit = credit; }
    }

    static File file(Context c, String slot) {
        if (slot.equals("bg")) return new File(c.getFilesDir(), "bg.jpg");
        File d = new File(c.getFilesDir(), "photos");
        d.mkdirs();
        return new File(d, slot + ".jpg");
    }

    static Meta meta(Context c, String slot) {
        if (slot.equals("bg")) {
            String url = Prefs.sp(c).getString("bgUrl", "");
            return file(c, slot).exists() ? new Meta(url, Prefs.sp(c).getString("bgCredit", "")) : null;
        }
        File f = file(c, slot);
        if (!f.exists()) return null;
        try {
            JSONObject o = new JSONObject(Net.readFile(new File(f.getPath() + ".json")));
            return new Meta(o.optString("url"), o.optString("credit"));
        } catch (Exception e) { return new Meta("", ""); }
    }

    private static void writeMeta(Context c, String slot, Meta m) {
        if (slot.equals("bg")) {
            Prefs.sp(c).edit().putString("bgUrl", m.url).putString("bgCredit", m.credit)
                    .putLong("bgTime", System.currentTimeMillis()).apply();
            return;
        }
        try {
            Net.writeFile(new File(file(c, slot).getPath() + ".json"),
                    new JSONObject().put("url", m.url).put("credit", m.credit).toString());
        } catch (Exception ignored) { }
    }

    static boolean has(Context c, String slot, String url) {
        Meta m = meta(c, slot);
        return m != null && m.url.equals(url);
    }

    /** Download a photo into a slot, at screen size. False: no connection or a dead link. */
    static synchronized boolean fetch(Context c, Wallpapers.Photo p, String slot) {
        try {
            // Google resizes on its servers (sharper than scaling on the TV): ask for exactly the screen's size
            byte[] data = Net.get(p.url.replace("=w2560-h1440-", "=w" + W + "-h" + H + "-"));
            Bitmap b = decode(data, null);
            if (b == null) return false;
            File tmp = new File(file(c, slot).getPath() + ".tmp");
            try (FileOutputStream o = new FileOutputStream(tmp)) { b.compress(Bitmap.CompressFormat.JPEG, 95, o); }
            b.recycle();
            if (!tmp.renameTo(file(c, slot))) return false;
            writeMeta(c, slot, new Meta(p.url, p.credit));
            Log.i(TAG, "fetched " + slot + " (" + data.length / 1024 + " KB -> " + file(c, slot).length() / 1024 + " KB)");
            return true;
        } catch (Exception e) {
            Log.i(TAG, "fetch " + slot + ": " + e.getClass().getSimpleName());
            return false;
        }
    }

    /** Move a slot's photo to another slot (the old one there is dropped). */
    static synchronized boolean move(Context c, String from, String to) {
        Meta m = meta(c, from);
        if (m == null) return false;
        File src = file(c, from), dst = file(c, to);
        if (!src.renameTo(dst)) return false;
        if (!from.equals("bg")) new File(src.getPath() + ".json").delete();
        writeMeta(c, to, m);
        return true;
    }

    /** Swap two slots (menu back/forward: the photo on screen and the one it replaces trade places). */
    static synchronized void swap(Context c, String a, String b) {
        Meta ma = meta(c, a), mb = meta(c, b);
        if (ma == null || mb == null) return;
        File fa = file(c, a), fb = file(c, b), t = new File(fa.getPath() + ".swap");
        if (fa.renameTo(t) && fb.renameTo(fa) && t.renameTo(fb)) { writeMeta(c, a, mb); writeMeta(c, b, ma); }
    }

    /** A slot's photo as a bitmap of at most screen size. */
    static Bitmap load(Context c, String slot) {
        File f = file(c, slot);
        return f.exists() ? decode(null, f.getPath()) : null;
    }

    /** Decode at screen size: sample down while still covering 1920x1080, then scale the rest of the way. */
    static Bitmap decode(byte[] data, String path) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        if (data != null) BitmapFactory.decodeByteArray(data, 0, data.length, o); else BitmapFactory.decodeFile(path, o);
        if (o.outWidth <= 0 || o.outHeight <= 0) return null;
        int s = 1;
        while (o.outWidth / (s * 2) >= W && o.outHeight / (s * 2) >= H) s *= 2;
        BitmapFactory.Options d = new BitmapFactory.Options();
        d.inSampleSize = s;
        d.inPreferredConfig = Bitmap.Config.ARGB_8888; // full colour: 565 showed banding in skies (parents noticed)
        Bitmap b = data != null ? BitmapFactory.decodeByteArray(data, 0, data.length, d) : BitmapFactory.decodeFile(path, d);
        if (b == null) return null;
        float k = Math.max((float) W / b.getWidth(), (float) H / b.getHeight());
        if (k >= 1f) return b;
        Bitmap sc = Bitmap.createScaledBitmap(b, Math.round(b.getWidth() * k), Math.round(b.getHeight() * k), true);
        if (sc != b) b.recycle();
        return sc;
    }
}
