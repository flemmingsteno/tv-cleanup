package local.tv.hjem;

import android.content.Context;
import android.util.Log;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Tiny client for the Bluesound POWERNODE's local BluOS API (http://<ip>:11000, no login, ~10 ms per call).
 * The address is remembered and found again by scanning the home network if it changes.
 */
final class BluOS {
    static final String TAG = "HjemAudio";
    static final int PORT = 11000;

    /** One input of the player, e.g. typeIndex "arc-1", "optical-2", "analog-2", "bluetooth-1". */
    static final class Input {
        final String name, typeIndex, url;
        Input(String name, String typeIndex, String url) { this.name = name; this.typeIndex = typeIndex; this.url = url; }
        boolean is(String kind) { return typeIndex.startsWith(kind); }
        @Override public String toString() { return name + "(" + typeIndex + ")"; }
    }

    static volatile long lastFailedScan = -60_000;
    final String host;
    BluOS(String host) { this.host = host; }

    // ---------------------------------------------------------------- calls
    String status() throws Exception { return get("/Status"); }

    /** Long poll: returns as soon as the status differs from etag (or after ~timeoutSecs with the same status). */
    String statusChange(String etag, int timeoutSecs) throws Exception {
        return http("http://" + host + ":" + PORT + "/Status?timeout=" + timeoutSecs + (etag == null ? "" : "&etag=" + etag),
                (timeoutSecs + 15) * 1000);
    }

    /** "bluetooth", "spotify", "tv" (an HDMI/optical/analog input) or "other" (radio, idle…). */
    static String source(String status) {
        String svc = tag(status, "service");
        if (status.contains("bluez") || svc.equalsIgnoreCase("Bluetooth")) return "bluetooth";
        if (svc.equalsIgnoreCase("Spotify")) return "spotify";
        if (svc.equalsIgnoreCase("Capture")) return "tv";
        return "other";
    }

    static String etag(String status) {
        Matcher m = Pattern.compile("<status[^>]*\\setag=\"([^\"]+)\"").matcher(status);
        return m.find() ? m.group(1) : null;
    }

    /** Name of what is playing now ("HDMI ARC", "Analog Input 2", a song title on Bluetooth…). */
    String nowPlaying() throws Exception { return tag(status(), "title1"); }

    int volume() throws Exception { return Integer.parseInt(tag(get("/Volume"), "volume").trim()); }
    void setVolume(int v) throws Exception { get("/Volume?level=" + Math.max(0, Math.min(100, v))); }
    void setMute(boolean m) throws Exception { get("/Volume?mute=" + (m ? 1 : 0)); }
    void play(Input in) throws Exception { get("/Play?url=" + in.url); }

    /** The player's inputs. The combined optical/analog socket shows up as whichever plug is in it. */
    List<Input> inputs() throws Exception {
        List<Input> out = new ArrayList<>();
        Matcher m = Pattern.compile("<item ([^>]*)>").matcher(get("/RadioBrowse?service=Capture"));
        while (m.find()) {
            String a = m.group(1), ti = attr(a, "typeIndex"), url = attr(a, "URL");
            if (ti != null && url != null) out.add(new Input(attr(a, "text"), ti, url));
        }
        return out;
    }

    // ---------------------------------------------------------------- finding the player
    /** Remembered address if it still answers as a BluOS player, else scan the /24 network. Null = not found. */
    static BluOS find(Context c) {
        String last = Prefs.sp(c).getString("bluosHost", null);
        if (last != null && isPlayer(last, 1500)) return new BluOS(last);
        if (android.os.SystemClock.uptimeMillis() - lastFailedScan < 60_000) return null; // POWERNODE off: don't rescan per press
        String found = scan();
        if (found == null) lastFailedScan = android.os.SystemClock.uptimeMillis();
        if (found != null) Prefs.sp(c).edit().putString("bluosHost", found).apply();
        Log.i(TAG, "scan -> " + found);
        return found == null ? null : new BluOS(found);
    }

    static boolean isPlayer(String host, int timeout) {
        try { return http("http://" + host + ":" + PORT + "/SyncStatus", timeout).contains("<SyncStatus"); }
        catch (Exception e) { return false; }
    }

    static String scan() {
        String base = localPrefix();
        if (base == null) return null;
        AtomicReference<String> hit = new AtomicReference<>();
        ExecutorService pool = Executors.newFixedThreadPool(48);
        for (int i = 1; i < 255; i++) {
            String h = base + i;
            pool.execute(() -> { if (hit.get() == null && isPlayer(h, 700)) hit.compareAndSet(null, h); });
        }
        pool.shutdown();
        try { pool.awaitTermination(15, TimeUnit.SECONDS); } catch (InterruptedException ignored) { }
        return hit.get();
    }

    /** "192.168.50." from the TV's own IPv4 address. */
    static String localPrefix() {
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                    if (a instanceof Inet4Address && a.isSiteLocalAddress()) {
                        String ip = a.getHostAddress();
                        return ip.substring(0, ip.lastIndexOf('.') + 1);
                    }
                }
            }
        } catch (Exception ignored) { }
        return null;
    }

    // ---------------------------------------------------------------- http + xml bits
    String get(String path) throws Exception { return http("http://" + host + ":" + PORT + path, 2500); }

    static String http(String url, int timeout) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(timeout);
        c.setReadTimeout(timeout);
        try (InputStream in = c.getInputStream()) { return Net.str(Net.readAll(in)); }
        finally { c.disconnect(); }
    }

    static String tag(String xml, String name) {
        Matcher m = Pattern.compile("<" + name + "(?:\\s[^>]*)?>([^<]*)<").matcher(xml);
        return m.find() ? m.group(1) : "";
    }

    static String attr(String attrs, String name) {
        Matcher m = Pattern.compile("(?:^|\\s)" + name + "=\"([^\"]*)\"").matcher(attrs);
        return m.find() ? m.group(1).replace("&amp;", "&") : null;
    }
}
