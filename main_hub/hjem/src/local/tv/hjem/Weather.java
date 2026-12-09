package local.tv.hjem;

import android.content.Context;

import org.json.JSONObject;

import java.io.File;

/**
 * Open-Meteo forecast with DWD's ICON model (one of the sources TV 2 Vejr names; DMI's model as backup) (no key; free for non-commercial use,
 * attribution "Open-Meteo.com" shown in the detail view). Fixed coordinates for Langå,
 * so nothing but the location is ever sent. The last answer is cached in a file.
 */
final class Weather {
    static final String TOWN = "Langå";
    static final double LAT = 56.39026, LON = 9.89486;
    static final long REFRESH = 30 * 60_000L, SHOW_AGE = 3 * 3600_000L, MAX_AGE = 12 * 3600_000L;

    static final String[] DIRS = {"N", "NØ", "Ø", "SØ", "S", "SV", "V", "NV"};

    private static File file(Context c) { return new File(c.getFilesDir(), "weather.json"); }

    /** {fetchedAt, data} from the cache, or null if missing or too old to show. */
    static JSONObject cached(Context c) {
        try {
            JSONObject o = new JSONObject(Net.readFile(file(c)));
            if (System.currentTimeMillis() - o.getLong("fetchedAt") > MAX_AGE) return null;
            return o;
        } catch (Exception e) { return null; }
    }

    /** The parents' choice of source: DWD (default, like TV 2) or DMI. */
    static boolean useDmi(Context c) { return Prefs.sp(c).getBoolean("wxDmi", false); }
    static void setDmi(Context c, boolean on) { Prefs.sp(c).edit().putBoolean("wxDmi", on).apply(); }

    /** Credit line for the detail view, naming the model that was actually used. */
    static String attribution(JSONObject cached) {
        String m = cached == null ? "" : cached.optString("model");
        return "Vejrdata: Open-Meteo.com" + (m.startsWith("icon") ? " · DWD" : m.startsWith("dmi") ? " · DMI" : "");
    }

    static boolean due(Context c) {
        try {
            return System.currentTimeMillis() - new JSONObject(Net.readFile(file(c))).getLong("fetchedAt") > REFRESH;
        } catch (Exception e) { return true; }
    }

    /** Background thread. Chosen source first (DWD or DMI), the other as backup, then Open-Meteo's general choice. */
    static JSONObject refresh(Context c) {
        boolean dmi = useDmi(c);
        String first = dmi ? "&models=dmi_seamless" : "&models=icon_seamless", second = dmi ? "&models=icon_seamless" : "&models=dmi_seamless";
        for (String model : new String[]{first, second, ""}) {
            try {
                String url = "https://api.open-meteo.com/v1/forecast?latitude=" + LAT + "&longitude=" + LON
                        + "&current=is_day,temperature_2m,apparent_temperature,relative_humidity_2m,weather_code,"
                        + "wind_speed_10m,wind_direction_10m,wind_gusts_10m,precipitation"
                        + "&hourly=temperature_2m,weather_code,precipitation_probability,precipitation,is_day"
                        + "&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_sum,"
                        + "precipitation_probability_max,sunrise,sunset,uv_index_max"
                        + "&wind_speed_unit=ms&timezone=auto&forecast_days=7" + model;
                JSONObject data = new JSONObject(Net.str(Net.get(url)));
                if (!data.has("current")) continue;
                JSONObject o = new JSONObject().put("fetchedAt", System.currentTimeMillis()).put("data", data)
                        .put("model", model.isEmpty() ? "" : model.substring(8));
                Net.writeFile(file(c), o.toString());
                return o;
            } catch (Exception e) { android.util.Log.w("Hjem", "weather " + model + ": " + e); }
        }
        return cached(c);
    }

    static String describe(int code) {
        switch (code) {
            case 0: return "Klart";
            case 1: return "Overvejende klart";
            case 2: return "Delvist skyet";
            case 3: return "Overskyet";
            case 45: return "Tåge";
            case 48: return "Rimtåge";
            case 51: return "Let støvregn";
            case 53: return "Støvregn";
            case 55: return "Kraftig støvregn";
            case 56: case 57: return "Isslag";
            case 61: return "Let regn";
            case 63: return "Regn";
            case 65: return "Kraftig regn";
            case 66: case 67: return "Isregn";
            case 71: return "Let sne";
            case 73: return "Sne";
            case 75: return "Kraftig sne";
            case 77: return "Snefnug";
            case 80: case 81: return "Regnbyger";
            case 82: return "Kraftige byger";
            case 85: case 86: return "Snebyger";
            case 95: return "Torden";
            case 96: case 99: return "Torden og hagl";
            default: return "—";
        }
    }

    /** Icon kind for a weather code. */
    static String kind(int code, boolean night) {
        String k;
        if (code <= 1) k = "sun";
        else if (code == 2) k = "part";
        else if (code == 3) k = "cloud";
        else if (code == 45 || code == 48) k = "fog";
        else if ((code >= 71 && code <= 77) || code == 85 || code == 86) k = "snow";
        else if (code >= 95) k = "storm";
        else k = "rain";
        if (night && k.equals("sun")) return "moon";
        if (night && k.equals("part")) return "partnight";
        return k;
    }

    /** Colour for a temperature, cold blue -> green -> yellow -> warm orange (same as the mock-up). */
    static int tempColor(double t) {
        double[][] s = {{-10, 100, 160, 255}, {0, 110, 198, 255}, {8, 190, 225, 120}, {15, 255, 213, 74}, {25, 255, 138, 80}};
        if (t <= s[0][0]) return rgb(s[0]);
        for (int i = 1; i < s.length; i++) if (t <= s[i][0]) {
            double f = (t - s[i - 1][0]) / (s[i][0] - s[i - 1][0]);
            return 0xFF000000 | ((int) (s[i - 1][1] + (s[i][1] - s[i - 1][1]) * f) << 16)
                    | ((int) (s[i - 1][2] + (s[i][2] - s[i - 1][2]) * f) << 8) | (int) (s[i - 1][3] + (s[i][3] - s[i - 1][3]) * f);
        }
        return rgb(s[s.length - 1]);
    }

    private static int rgb(double[] s) { return 0xFF000000 | ((int) s[1] << 16) | ((int) s[2] << 8) | (int) s[3]; }
}
