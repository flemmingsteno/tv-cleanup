package local.tv.hjem;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Background photos from Google's own background collections (the ones Chrome's new-tab page uses),
 * fetched with the same small protobuf request Chromium sends. Google adds and swaps photos over time,
 * so the list is re-read once a day. Falls back to Bing's photo of the day if Google's feed stops working.
 */
final class Wallpapers {
    /** Google's collections that suit a TV background: {id, Danish name}. All are fetched; the user picks which to show. */
    static final String[][] CATEGORIES = {
            {"landscape", "Landskaber"}, {"underwater", "Marinebilleder"}, {"satellite_for_NTP", "Jorden"},
            {"earthview", "Google Earth View"}, {"abstract_for_NTP", "Liv"}, {"city_for_NTP", "Bybilleder"},
            {"art_for_NTP", "Kunst"}, {"material-texture_for_NTP", "Strukturer"},
            {"geometric_shapes_NTP", "Geometriske figurer"}, {"bing", "Dagens billede"}};
    static final String DEFAULT_CATS = "landscape,underwater,satellite_for_NTP,abstract_for_NTP";
    static final String BING = "bing", EARTH = "earthview";
    static final int BING_KEEP = 365;   // Bing only offers the last ~8 days: keep collecting, up to a year
    static final int MIX_CAP = 150;     // per category per round, so Earth View's ~2600 don't drown the rest
    static final long MAX_AGE = 24 * 3600_000L;

    static final class Photo {
        final String url, credit, cat;
        Photo(String url, String credit) { this(url, credit, ""); }
        Photo(String url, String credit, String cat) { this.url = url; this.credit = credit; this.cat = cat; }
    }

    /** What the categories dialog shows: photos per category, when each last got new photos, when we last checked. */
    static final class Info {
        final java.util.Map<String, Integer> count = new java.util.HashMap<>();
        final java.util.Map<String, Long> changed = new java.util.HashMap<>(); // 0 = no change seen since `since`
        long checked, since;
    }

    private static File cacheFile(Context c) { return new File(c.getFilesDir(), "wallpapers9.json"); }

    // ---- which categories to show (Prefs "photoCats") ----
    static java.util.Set<String> selected(Context c) {
        java.util.Set<String> out = new java.util.LinkedHashSet<>();
        for (String id : Prefs.sp(c).getString("photoCats", DEFAULT_CATS).split(",")) if (!id.isEmpty()) out.add(id);
        if (out.isEmpty()) for (String id : DEFAULT_CATS.split(",")) out.add(id);
        return out;
    }
    static void setSelected(Context c, java.util.Set<String> cats) {
        Prefs.sp(c).edit().putString("photoCats", android.text.TextUtils.join(",", cats)).apply();
    }

    private static JSONObject readCache(Context c) {
        try { return new JSONObject(Net.readFile(cacheFile(c))); } catch (Exception e) { return new JSONObject(); }
    }

    private static List<Photo> all(JSONObject cache) {
        List<Photo> out = new ArrayList<>();
        JSONArray a = cache.optJSONArray("photos");
        if (a != null) for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o != null) out.add(new Photo(o.optString("url"), o.optString("credit"), o.optString("cat")));
        }
        return out;
    }

    private static List<Photo> pick(Context c, List<Photo> all) {
        java.util.Set<String> sel = selected(c);
        List<Photo> out = new ArrayList<>();
        for (Photo p : all) if (sel.contains(p.cat)) out.add(p);
        if (out.isEmpty()) out.addAll(all); // never leave the TV without photos
        return out;
    }

    /** Cached photos of the picked categories (any age), or empty. Fast, may run on the main thread. */
    static List<Photo> cached(Context c) { return pick(c, all(readCache(c))); }

    static Info info(Context c) {
        JSONObject cache = readCache(c);
        Info in = new Info();
        for (Photo p : all(cache)) in.count.put(p.cat, in.count.getOrDefault(p.cat, 0) + 1);
        JSONObject ch = cache.optJSONObject("changed");
        for (String[] cat : CATEGORIES) in.changed.put(cat[0], ch == null ? 0L : ch.optLong(cat[0], 0));
        in.checked = cache.optLong("checked", cacheFile(c).lastModified());
        in.since = cache.optLong("since", in.checked);
        return in;
    }

    static boolean stale(Context c) {
        File f = cacheFile(c);
        return !f.exists() || System.currentTimeMillis() - f.lastModified() > MAX_AGE;
    }

    /** Network refresh of every category (background thread). A category that fails keeps its old photos.
     *  Notes the time a category's photos actually changed. Returns the picked categories' photos. */
    static List<Photo> refresh(Context c) {
        JSONObject old = readCache(c);
        long now = System.currentTimeMillis();
        java.util.Map<String, List<Photo>> before = new java.util.HashMap<>();
        for (Photo p : all(old)) before.computeIfAbsent(p.cat, k -> new ArrayList<>()).add(p);
        JSONObject oldChanged = old.optJSONObject("changed");
        List<Photo> photos = new ArrayList<>();
        JSONObject changed = new JSONObject();
        boolean gotAny = false;
        for (String[] cat : CATEGORIES) {
            String id = cat[0];
            List<Photo> got = null;
            for (int attempt = 1; attempt <= 3 && got == null; attempt++) { // the TV is slow right after waking: retry
                try {
                    got = EARTH.equals(id) ? earthView(c) : BING.equals(id) ? bingCollect(before.get(id)) : google(id);
                    android.util.Log.i("HjemWall", id + ": " + got.size() + " photos");
                } catch (Exception e) {
                    android.util.Log.w("HjemWall", id + " attempt " + attempt + ": " + e);
                    try { Thread.sleep(3000L * attempt); } catch (InterruptedException ie) { break; }
                }
            }
            List<Photo> prev = before.get(id);
            long when = oldChanged == null ? 0 : oldChanged.optLong(id, 0);
            if (got != null && !got.isEmpty()) {
                gotAny = true;
                List<Photo> tagged = new ArrayList<>();
                java.util.Set<String> urls = new java.util.HashSet<>();
                for (Photo p : got) { tagged.add(new Photo(p.url, p.credit, id)); urls.add(p.url); }
                java.util.Set<String> prevUrls = new java.util.HashSet<>();
                if (prev != null) for (Photo p : prev) prevUrls.add(p.url);
                if (prev != null && !urls.equals(prevUrls)) when = now; // Google changed this collection
                photos.addAll(tagged);
            } else if (prev != null) photos.addAll(prev);
            try { changed.put(id, when); } catch (Exception ignored) { }
        }
        if (photos.isEmpty()) return cached(c);
        try {
            JSONArray a = new JSONArray();
            for (Photo p : photos) a.put(new JSONObject().put("url", p.url).put("credit", p.credit).put("cat", p.cat));
            JSONObject out = new JSONObject().put("photos", a).put("changed", changed)
                    .put("checked", now).put("since", old.optLong("since", now));
            Net.writeFile(cacheFile(c), out.toString());
        } catch (Exception ignored) { }
        return pick(c, photos);
    }

    // ---- Google collections (protobuf over HTTP, as in Chromium's ntp_background_service) ----
    static List<Photo> google(String collection) throws Exception {
        byte[] body = concat(pbStr(1, collection), pbStr(2, "da-DK"), pbStr(3, "chrome_desktop_ntp"));
        byte[] data = Net.request("https://clients3.google.com/cast/chromecast/home/wallpaper/collection-images?rt=b",
                body, "application/x-protobuf");
        List<Photo> out = new ArrayList<>();
        for (Object[] f : pbParse(data)) {
            if ((int) f[0] != 1 || !(f[1] instanceof byte[])) continue;
            String url = null, link = null;
            List<String> texts = new ArrayList<>();
            for (Object[] g : pbParse((byte[]) f[1])) {
                if (!(g[1] instanceof byte[])) continue;
                byte[] v = (byte[]) g[1];
                String s = new String(v, StandardCharsets.UTF_8);
                if (s.startsWith("https://lh")) { url = s; continue; }
                if (s.startsWith("http")) { link = s; continue; } // e.g. 500px page, its slug holds the photo's name
                try { // attribution lines are small nested messages
                    for (Object[] h : pbParse(v))
                        if (h[1] instanceof byte[]) {
                            String t = new String((byte[]) h[1], StandardCharsets.UTF_8);
                            if (!t.startsWith("http") && !t.isEmpty()) texts.add(t);
                        }
                } catch (Exception ignored) { }
            }
            // The TV draws at 1920x1080; fetch 2560x1440 so the screensaver's slow zoom (up to 8%) never enlarges.
            if (url != null) {
                String cr = credit(texts), name = title(texts, link, cr);
                out.add(new Photo(url + "=w2560-h1440-p-k-no-nd-mv", name.isEmpty() ? cr : name + "\n" + cr));
            }
        }
        return out;
    }

    static final String CREDIT_RE = "(?i).*(foto af|billede af|photo by|billeder fra).*";

    /** Real text, not one of the small binary fields that also decode as strings. */
    static boolean readable(String t) {
        return !t.isEmpty() && !t.matches(".*[\\uFFFD\\p{Cc}].*") && t.replaceAll("[^\\p{L}]", "").length() >= 2;
    }

    /** The photo's name: a short title/place line if Google sends one ("Sands", "Koralrev, Raja Ampat"),
     *  otherwise from the 500px link ("…/le-piscine-sunset-by-giulio-rosso-chioso" -> "Le Piscine Sunset"). Empty if unknown. */
    static String title(List<String> texts, String link, String credit) {
        for (String t : texts)
            if (readable(t) && t.length() <= 45 && !t.contains(".") && !t.matches(CREDIT_RE)) return t.trim();
        if (link == null || !link.contains("500px.com/photo/")) return "";
        String slug = link.replaceAll("[?#].*$", "").replaceAll("/+$", "");
        slug = slug.substring(slug.lastIndexOf('/') + 1);
        try { for (int i = 0; i < 2 && slug.contains("%"); i++) slug = java.net.URLDecoder.decode(slug, "UTF-8"); }
        catch (Exception e) { return ""; }
        slug = slug.replaceAll("-+$", "");
        String who = credit.replaceAll("(?i)^(foto af|photo by)\\s+", "").trim().toLowerCase(Locale.ROOT)
                .replaceAll("[^\\p{L}0-9]+", "-").replaceAll("^-|-$", "");
        if (!who.isEmpty() && slug.endsWith("-by-" + who)) slug = slug.substring(0, slug.length() - who.length() - 4);
        else if (slug.lastIndexOf("-by-") > 0) slug = slug.substring(0, slug.lastIndexOf("-by-"));
        slug = slug.replaceAll("(\\p{L})-s(-|$)", "$1's$2"); // devil-s-bridge -> devil's-bridge
        if (slug.matches("(?i)(untitled|img[-_]?\\d*|dsc[-_]?\\d*|\\d+|)")) return "";
        java.util.Set<String> small = new java.util.HashSet<>(java.util.Arrays.asList("of", "the", "at", "in", "on", "and", "to", "from", "with"));
        StringBuilder b = new StringBuilder();
        for (String w : slug.split("-")) {
            if (w.isEmpty()) continue;
            boolean first = b.length() == 0;
            if (!first) b.append(' ');
            b.append(!first && small.contains(w) ? w : Character.toUpperCase(w.charAt(0)) + w.substring(1));
        }
        return b.length() > 45 ? "" : b.toString();
    }

    /** The photographer line ("Foto af …"), not the photo's title or description. */
    static String credit(List<String> texts) {
        String all = String.join("\n", texts);
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(?:Billede af|billeder fra|Foto af|Photo by)\\s+([^\\n]+)").matcher(all);
        if (m.find()) {
            String who = m.group(1).trim().replaceAll("\\.$", "");
            if (!who.contains(" ")) who = who.replace('-', ' '); // "Fernando-Lazzarin-and-Luiza-Fagherazzi"
            return "Foto af " + who;
        }
        for (String t : texts) if (readable(t)) return t;
        return "";
    }

    /** Google Earth View: Google ended the site, so the list (id|place) ships in res/raw; photos are on gstatic, 1800x1200. */
    static List<Photo> earthView(Context c) throws Exception {
        List<Photo> out = new ArrayList<>();
        try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.InputStreamReader(
                c.getResources().openRawResource(R.raw.earthview), StandardCharsets.UTF_8))) {
            for (String line; (line = r.readLine()) != null; ) {
                int bar = line.indexOf('|');
                if (bar <= 0) continue;
                out.add(new Photo("https://www.gstatic.com/prettyearth/assets/full/" + line.substring(0, bar) + ".jpg",
                        line.substring(bar + 1) + "\nGoogle Earth"));
            }
        }
        return out;
    }

    /** Bing's photo of the day, collected: the newest ~8 plus what we kept before (newest first, up to BING_KEEP). */
    static List<Photo> bingCollect(List<Photo> prev) throws Exception {
        List<Photo> out = new ArrayList<>(bing());
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (Photo p : out) seen.add(p.url);
        if (prev != null) for (Photo p : prev) if (out.size() < BING_KEEP && seen.add(p.url)) out.add(p);
        return out;
    }

    /** Play order: each category shuffled and capped at MIX_CAP, then dealt out in turn, so every picked
     *  category shows up about equally often. The photo on screen (keepUrl) always stays in the list. */
    static List<Photo> mix(List<Photo> photos, String keepUrl) {
        java.util.Map<String, List<Photo>> by = new java.util.LinkedHashMap<>();
        for (Photo p : photos) by.computeIfAbsent(p.cat, k -> new ArrayList<>()).add(p);
        List<List<Photo>> groups = new ArrayList<>();
        for (List<Photo> g : by.values()) {
            Collections.shuffle(g);
            List<Photo> capped = new ArrayList<>(g.subList(0, Math.min(MIX_CAP, g.size())));
            for (Photo p : g) if (p.url.equals(keepUrl) && !capped.contains(p)) capped.set(0, p);
            groups.add(capped);
        }
        Collections.shuffle(groups);
        List<Photo> out = new ArrayList<>();
        for (int i = 0, added = 1; added > 0; i++) {
            added = 0;
            for (List<Photo> g : groups) if (i < g.size()) { out.add(g.get(i)); added++; }
        }
        return out;
    }

    static List<Photo> bing() throws Exception {
        JSONArray a = new JSONObject(Net.str(Net.get(
                "https://www.bing.com/HPImageArchive.aspx?format=js&idx=0&n=8&mkt=da-DK"))).getJSONArray("images");
        List<Photo> out = new ArrayList<>();
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.getJSONObject(i);
            String credit = o.optString("copyright").replaceAll("\\s*\\(©.*\\)$", "");
            out.add(new Photo("https://www.bing.com" + o.getString("urlbase") + "_1920x1080.jpg", credit));
        }
        return out;
    }

    private static byte[] pbStr(int field, String s) {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        byte[] o = new byte[b.length + 2];
        o[0] = (byte) ((field << 3) | 2);
        o[1] = (byte) b.length;
        System.arraycopy(b, 0, o, 2, b.length);
        return o;
    }

    private static byte[] concat(byte[]... parts) {
        int n = 0;
        for (byte[] p : parts) n += p.length;
        byte[] o = new byte[n];
        int i = 0;
        for (byte[] p : parts) { System.arraycopy(p, 0, o, i, p.length); i += p.length; }
        return o;
    }

    /** Minimal protobuf reader: list of {fieldNumber, Long|byte[]}. Throws on malformed input. */
    static List<Object[]> pbParse(byte[] b) {
        List<Object[]> out = new ArrayList<>();
        int[] i = {0};
        while (i[0] < b.length) {
            long key = varint(b, i);
            int field = (int) (key >>> 3), type = (int) (key & 7);
            Object v;
            if (type == 0) v = varint(b, i);
            else if (type == 2) {
                int n = (int) varint(b, i);
                if (n < 0 || i[0] + n > b.length) throw new IllegalArgumentException("length");
                byte[] s = new byte[n];
                System.arraycopy(b, i[0], s, 0, n);
                i[0] += n;
                v = s;
            } else if (type == 1) { i[0] += 8; v = 0L; }
            else if (type == 5) { i[0] += 4; v = 0L; }
            else throw new IllegalArgumentException("wire type");
            if (i[0] > b.length) throw new IllegalArgumentException("overrun");
            out.add(new Object[]{field, v});
        }
        return out;
    }

    private static long varint(byte[] b, int[] i) {
        long r = 0;
        for (int s = 0; s < 64; s += 7) {
            if (i[0] >= b.length) throw new IllegalArgumentException("varint");
            int c = b[i[0]++] & 0xFF;
            r |= (long) (c & 0x7F) << s;
            if (c < 0x80) return r;
        }
        throw new IllegalArgumentException("varint");
    }

    static void shuffle(List<Photo> l) { Collections.shuffle(l); }
}
