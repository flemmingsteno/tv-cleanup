package local.tv.hjem;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.View;

import org.json.JSONArray;
import org.json.JSONObject;

/** Next 24 hours: smooth temperature curve, icons + labels every 3 h, rain-chance bars at the bottom. */
final class HourChart extends View {
    private final JSONObject hourly;
    private final String nowIso;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

    HourChart(Context c, JSONObject hourly, String nowIso) {
        super(c);
        this.hourly = hourly;
        this.nowIso = nowIso;
    }

    @Override protected void onDraw(Canvas c) {
        try { draw24(c); } catch (Exception ignored) { }
    }

    private void draw24(Canvas c) throws Exception {
        JSONArray time = hourly.getJSONArray("time"), temp = hourly.getJSONArray("temperature_2m"),
                code = hourly.getJSONArray("weather_code"), pp = hourly.getJSONArray("precipitation_probability"),
                day = hourly.getJSONArray("is_day");
        int start = 0;
        String hourNow = nowIso.substring(0, 13);
        for (int i = 0; i < time.length(); i++) if (time.getString(i).compareTo(hourNow) >= 0) { start = i; break; }
        int n = Math.min(25, time.length() - start);
        if (n < 2) return;
        float W = getWidth(), top = 80, bottom = 270, barTop = 300, barH = 60;
        double lo = Double.MAX_VALUE, hi = -Double.MAX_VALUE;
        for (int k = 0; k < n; k++) { double t = temp.getDouble(start + k); lo = Math.min(lo, t); hi = Math.max(hi, t); }
        lo -= 1; hi += 1;
        float[] xs = new float[n], ys = new float[n];
        for (int k = 0; k < n; k++) {
            xs[k] = 30 + k * (W - 60) / (n - 1);
            ys[k] = (float) (bottom - (temp.getDouble(start + k) - lo) / (hi - lo) * (bottom - top));
        }
        Path curve = new Path();
        curve.moveTo(xs[0], ys[0]);
        for (int k = 0; k < n - 1; k++) { // Catmull-Rom as cubic Bezier
            int a = Math.max(0, k - 1), d = Math.min(n - 1, k + 2);
            curve.cubicTo(xs[k] + (xs[k + 1] - xs[a]) / 6, ys[k] + (ys[k + 1] - ys[a]) / 6,
                    xs[k + 1] - (xs[d] - xs[k]) / 6, ys[k + 1] - (ys[d] - ys[k]) / 6, xs[k + 1], ys[k + 1]);
        }
        Path area = new Path(curve);
        area.lineTo(xs[n - 1], bottom + 10);
        area.lineTo(xs[0], bottom + 10);
        area.close();
        // colour along the curve: warm orange at +1° and above, cold blue at -1° and below, blended in between
        int[] cols = new int[n];
        float[] pos = new float[n];
        for (int k = 0; k < n; k++) { cols[k] = tempColor(temp.getDouble(start + k)); pos[k] = xs[k] / W; }
        Shader along = new LinearGradient(0, 0, W, 0, cols, pos, Shader.TileMode.CLAMP);
        // blue shows much less on the dark background than orange: the cold part of the glow gets more strength
        int[] glow = new int[n];
        for (int k = 0; k < n; k++) {
            float f = (float) Math.max(0, Math.min(1, (1 - temp.getDouble(start + k)) / 2));
            glow[k] = (Math.round(0x73 + (0xD0 - 0x73) * f) << 24) | (cols[k] & 0xFFFFFF);
        }
        // the glow: same colours, fading out downwards
        int layer = c.saveLayer(0, 0, W, getHeight(), null);
        p.setStyle(Paint.Style.FILL);
        p.setShader(new LinearGradient(0, 0, W, 0, glow, pos, Shader.TileMode.CLAMP));
        c.drawPath(area, p);
        p.setShader(new LinearGradient(0, top, 0, bottom + 10, 0xFF000000, 0x00000000, Shader.TileMode.CLAMP));
        p.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_IN));
        c.drawRect(0, 0, W, getHeight(), p);
        p.setXfermode(null);
        c.restoreToCount(layer);
        p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(5); p.setStrokeCap(Paint.Cap.ROUND);
        p.setShader(along);
        c.drawPath(curve, p);
        p.setShader(null);
        p.setStyle(Paint.Style.FILL);
        p.setTextAlign(Paint.Align.CENTER);
        for (int k = 0; k < n; k++) {
            int i = start + k;
            int chance = pp.optInt(i, 0);
            float bh = chance / 100f * barH;
            p.setColor(0xFF6EC6FF);
            p.setAlpha((int) (255 * Math.min(1, 0.25 + chance / 150.0)));
            c.drawRoundRect(new RectF(xs[k] - 14, barTop + barH - bh, xs[k] + 14, barTop + barH), 5, 5, p);
            p.setAlpha(255);
            if (k % 3 != 0) continue;
            WxIcon icon = new WxIcon(Weather.kind(code.getInt(i), day.optInt(i, 1) == 0));
            icon.setBounds((int) xs[k] - 22, 4, (int) xs[k] + 22, 48);
            icon.draw(c);
            p.setColor(0xFFFFFFFF);
            c.drawCircle(xs[k], ys[k], 7, p);
            p.setTextSize(30); p.setFakeBoldText(true);
            c.drawText(Math.round(temp.getDouble(i)) + "°", xs[k], ys[k] - 20, p);
            p.setFakeBoldText(false); p.setTextSize(24); p.setColor(0xB3FFFFFF);
            c.drawText(k == 0 ? "Nu" : time.getString(i).substring(11, 13), xs[k], getHeight() - 6, p);
            if (chance >= 20) {
                p.setColor(0xFF6EC6FF); p.setTextSize(20);
                c.drawText(chance + "%", xs[k], barTop + barH - bh - 8, p);
            }
        }
        p.setTextAlign(Paint.Align.LEFT); p.setTextSize(20); p.setColor(0x80FFFFFF);
        // back at the left edge, one line higher, so a full-height bar's "100%" (baseline barTop - 8) fits below it
        c.drawText("Regnrisiko", 0, barTop - 32, p);
    }

    static final int WARM = 0xFFFFB74D, COLD = 0xFF5AB8FF; // orange / icy blue

    /** Orange above +1°, blue below -1°, a smooth blend across the zero line. */
    static int tempColor(double t) {
        float f = (float) Math.max(0, Math.min(1, (1 - t) / 2)); // +1° -> 0, -1° -> 1
        int r = Math.round(((WARM >> 16) & 255) * (1 - f) + ((COLD >> 16) & 255) * f);
        int g = Math.round(((WARM >> 8) & 255) * (1 - f) + ((COLD >> 8) & 255) * f);
        int b = Math.round((WARM & 255) * (1 - f) + (COLD & 255) * f);
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }
}
