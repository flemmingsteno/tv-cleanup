package local.tv.hjem;

import android.graphics.Bitmap;
import android.graphics.BlurMaskFilter;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;

/** Weather icons drawn in code (64x64 design grid, same shapes as the mock-up). */
final class WxIcon extends Drawable {
    private final String kind;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

    WxIcon(String kind) { this.kind = kind; }

    /** Dark rim around the icon's outline, so it stays readable on bright photos. */
    boolean halo;
    private Bitmap haloBmp;
    private final int[] haloOff = new int[2];
    private final Paint haloPaint = new Paint(Paint.FILTER_BITMAP_FLAG);

    @Override public void draw(Canvas c) {
        int w = getBounds().width(), h = getBounds().height();
        if (halo && w > 0 && h > 0) {
            int pad = Math.max(4, w / 8);
            if (haloBmp == null || haloBmp.getWidth() != w + 2 * pad || haloBmp.getHeight() != h + 2 * pad) {
                Bitmap b = Bitmap.createBitmap(w + 2 * pad, h + 2 * pad, Bitmap.Config.ARGB_8888);
                Canvas bc = new Canvas(b);
                bc.translate(pad, pad);
                paint(bc, 0, 0, w, h);
                Paint bp = new Paint();
                bp.setMaskFilter(new BlurMaskFilter(Math.max(2.5f, w * 0.07f), BlurMaskFilter.Blur.OUTER));
                haloBmp = b.extractAlpha(bp, haloOff);
                b.recycle();
                haloPaint.setColor(0xFF000000);
            }
            float hx = getBounds().left - pad + haloOff[0], hy = getBounds().top - pad + haloOff[1];
            c.drawBitmap(haloBmp, hx, hy, haloPaint); // twice: a blur alone is too faint on white
            c.drawBitmap(haloBmp, hx, hy, haloPaint);
        }
        paint(c, getBounds().left, getBounds().top, w, h);
    }

    private void paint(Canvas c, int left, int top, int w, int h) {
        p.setStyle(Paint.Style.FILL);
        c.save();
        float s = Math.min(w, h) / 64f;
        c.translate(left, top);
        c.scale(s, s);
        switch (kind) {
            case "sun": sun(c, 32, 32, 12, true); break;
            case "moon": moon(c, 0, 0, 1f); break;
            case "part": sun(c, 24, 22, 10, false); cloud(c, 6, 10); break;
            case "partnight": moon(c, -8, -4, 0.62f); cloud(c, 6, 10); break;
            case "cloud": cloud(c, 0, 6); break;
            case "fog":
                cloud(c, 0, 0);
                p.setColor(0xFFB0BEC5);
                c.drawRoundRect(new RectF(10, 46, 54, 50), 2, 2, p);
                c.drawRoundRect(new RectF(16, 54, 50, 58), 2, 2, p);
                break;
            case "rain":
                cloud(c, 0, 0);
                p.setColor(0xFF6EC6FF); p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(4); p.setStrokeCap(Paint.Cap.ROUND);
                for (int x : new int[]{22, 34, 46}) c.drawLine(x, 46, x - 4, 56, p);
                p.setStyle(Paint.Style.FILL);
                break;
            case "snow":
                cloud(c, 0, 0);
                p.setColor(0xFFFFFFFF);
                c.drawCircle(20, 50, 3, p); c.drawCircle(32, 56, 3, p); c.drawCircle(44, 50, 3, p);
                break;
            case "storm":
                cloud(c, 0, 0);
                p.setColor(0xFFFFD54F);
                Path z = new Path();
                z.moveTo(34, 40); z.lineTo(26, 52); z.lineTo(33, 52); z.lineTo(29, 62); z.lineTo(40, 48); z.lineTo(33, 48); z.lineTo(37, 40); z.close();
                c.drawPath(z, p);
                break;
        }
        c.restore();
    }

    private void sun(Canvas c, float cx, float cy, float r, boolean rays) {
        p.setColor(0xFFFFC83D);
        c.drawCircle(cx, cy, r, p);
        if (!rays) return;
        for (int a = 0; a < 360; a += 45) {
            c.save();
            c.rotate(a, cx, cy);
            c.drawRoundRect(new RectF(cx - 2, cy - 26, cx + 2, cy - 16), 2, 2, p);
            c.restore();
        }
    }

    private void moon(Canvas c, float dx, float dy, float k) {
        c.save();
        c.translate(dx, dy);
        c.scale(k, k);
        Path m = new Path();
        m.addCircle(32, 32, 22, Path.Direction.CW);
        Path cut = new Path();
        cut.addCircle(44, 22, 18, Path.Direction.CW);
        m.op(cut, Path.Op.DIFFERENCE);
        p.setColor(0xFFE8E3C8);
        c.drawPath(m, p);
        c.restore();
    }

    private void cloud(Canvas c, float dx, float dy) {
        c.save();
        c.translate(dx, dy);
        p.setColor(0xFFECEFF1);
        Path cl = new Path();
        cl.addCircle(48, 30, 10, Path.Direction.CW);
        cl.addCircle(34, 24, 14, Path.Direction.CW);
        cl.addCircle(22, 29, 11, Path.Direction.CW);
        cl.addRect(14, 30, 48, 40, Path.Direction.CW);
        cl.addCircle(14, 34, 6, Path.Direction.CW);
        c.drawPath(cl, p);
        c.restore();
    }

    @Override public int getIntrinsicWidth() { return 64; }
    @Override public int getIntrinsicHeight() { return 64; }
    @Override public void setAlpha(int a) { p.setAlpha(a); }
    @Override public void setColorFilter(ColorFilter f) { p.setColorFilter(f); }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
