package local.tv.quickpanel;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.app.Activity;
import android.app.Dialog;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.media.tv.TvContract;
import android.media.tv.TvInputInfo;
import android.media.tv.TvInputManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.TextUtils;
import android.text.format.DateFormat;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.animation.AccelerateInterpolator;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Quick settings side panel modelled on the Google TV dashboard panel.
 * All geometry is in 1920x1080 reference pixels (measured from a screenshot) and scaled by u.
 *
 * Hold OK on a tile to move or hide it. The Inputs tile opens an input list inside the panel.
 */
public class PanelActivity extends Activity {

    // Colours sampled from the original panel
    static final int SCRIM = 0x00000000; // no dimming
    static final int PANEL_BG = 0xCC000000; // same see-through black as the input bar
    static final boolean SHOW_DEV_CARD = true; // hideable via hold-OK; hidden by default
    static final int SOLID_BG = 0xFF0B0C0E; // used over the home screen, where see-through looks busy
    static final int TILE_BG = 0xFF272B34;
    static final int CARD_BG = 0xFF22272F;
    static final int MENU_BG = 0xFF2B303A;
    static final int FOCUS_BG = 0xFFCFDFED;
    static final int TEXT = 0xFFE3E5E8;
    static final int TEXT_DIM = 0xFFC2C6CC;
    static final int TEXT_SUB = 0xFF9AA0A8;
    static final int TEXT_FOCUSED = 0xFF1B1F26;
    static final int ICON = 0xFFD5D8DD;

    static final List<String> DEFAULT_ORDER = Arrays.asList(
            "screensaver", "inputs", "display", "sound", "wifi", "bluetooth", "accessibility");

    // Grid geometry (panel-relative reference px)
    static final int[] COL_X = {24, 278};
    static final int GRID_TOP = 170, ROW_PITCH = 120, TILE_W = 240, TILE_H = 108;

    float u;
    FrameLayout root, panel, main;
    View scrim;
    TextView dateView, timeView, footerText;
    View gearButton, devCard, helpButton;
    boolean inputsOnly; // opened with the remote's input button
    boolean overHome;   // opened on top of the home screen -> solid top that fades out
    GradientDrawable panelBg;
    boolean closing;
    SharedPreferences prefs;

    // Tile state
    final Map<String, View> tiles = new LinkedHashMap<>();
    final Map<String, GradientDrawable> tileBgs = new LinkedHashMap<>();
    final Map<String, String> tileLabels = new LinkedHashMap<>();
    final List<String> order = new ArrayList<>();
    final Set<String> hidden = new HashSet<>();
    String movingKey;

    // Inputs page
    FrameLayout inputsPage;

    /** The open panel, if any (same process as KeyService). */
    static volatile PanelActivity instance;
    final Handler handler = new Handler(Looper.getMainLooper());
    final Runnable tick = new Runnable() {
        @Override public void run() {
            updateClock();
            long now = System.currentTimeMillis();
            handler.postDelayed(this, 60_000 - (now % 60_000) + 50);
        }
    };

    int px(float v) { return Math.round(v * u); }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        instance = this;
        prefs = getSharedPreferences("panel", MODE_PRIVATE);
        DisplayMetrics dm = getResources().getDisplayMetrics();
        u = Math.max(dm.widthPixels, dm.heightPixels) / 1920f;

        root = new FrameLayout(this);
        scrim = new View(this);
        scrim.setBackgroundColor(SCRIM);
        root.addView(scrim, new FrameLayout.LayoutParams(-1, -1));

        panel = new FrameLayout(this);
        overHome = isOverHome();
        panelBg = rounded(PANEL_BG, 40);
        panel.setBackground(panelBg);
        panel.setClipChildren(false);
        FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(px(544), px(1016), Gravity.END | Gravity.TOP);
        plp.topMargin = px(32);
        plp.rightMargin = px(48);
        root.addView(panel, plp);
        root.setClipChildren(false);

        main = new FrameLayout(this);
        main.setClipChildren(false);
        panel.addView(main, new FrameLayout.LayoutParams(-1, -1));

        loadLayout();
        buildHeader();
        buildTiles();
        buildCard();
        buildFooter();
        layoutTiles();

        setContentView(root);
        if (getIntent().getBooleanExtra("inputs", false)) {
            inputsOnly = true;
            panel.setTranslationX(px(600));
            root.post(this::showInputs);
        } else {
            animateIn();
        }
    }

    // =====================================================================
    // Header: date, time, settings button, avatar
    // =====================================================================
    void buildHeader() {
        dateView = text(25, TEXT_DIM);
        place(dateView, 30, 54, -2, -2);
        timeView = text(42, TEXT);
        place(timeView, 29, 98, -2, -2);
        updateClock();

        final FrameLayout gear = new FrameLayout(this);
        final GradientDrawable gbg = oval(0);
        gear.setBackground(gbg);
        final ImageView gi = icon(R.drawable.ic_settings);
        gear.addView(gi, new FrameLayout.LayoutParams(px(36), px(36), Gravity.CENTER));
        place(gear, 416 - 31, 79 - 31, 62, 62);

        final TextView label = text(20, TEXT_DIM);
        label.setText("All settings");
        label.setGravity(Gravity.CENTER_HORIZONTAL);
        label.setVisibility(View.INVISIBLE);
        place(label, 416 - 90, 118, 180, -2);

        gear.setTag("gear");
        gear.setFocusable(true);
        gear.setOnFocusChangeListener((v, f) -> {
            gbg.setColor(f ? FOCUS_BG : 0);
            gi.setColorFilter(f ? TEXT_FOCUSED : ICON);
            label.setVisibility(f ? View.VISIBLE : View.INVISIBLE);
        });
        gear.setOnClickListener(v -> launch(new Intent(Settings.ACTION_SETTINGS)));
        gearButton = gear;

        // Profile picture (from the laptop's account icon), clipped to a circle – opens Accounts
        final FrameLayout av = new FrameLayout(this);
        final GradientDrawable abg = oval(0);
        av.setBackground(abg);
        final ImageView ai = new ImageView(this);
        ai.setImageResource(R.drawable.avatar);
        ai.setScaleType(ImageView.ScaleType.CENTER_CROP);
        ai.setBackground(oval(0xFF3A4150));
        ai.setClipToOutline(true);
        av.addView(ai, new FrameLayout.LayoutParams(px(48), px(48), Gravity.CENTER));
        place(av, 492 - 27, 79 - 27, 54, 54);
        av.setTag("avatar");
        av.setFocusable(true);
        av.setOnFocusChangeListener((v, f) -> {
            abg.setColor(f ? FOCUS_BG : 0);
            v.animate().scaleX(f ? 1.1f : 1f).scaleY(f ? 1.1f : 1f).setDuration(120).start();
        });
        av.setOnClickListener(v -> launch(
                cmp("com.android.tv.settings", "com.google.android.tv.settings.AccountActivity"),
                new Intent(Settings.ACTION_SETTINGS)));
    }

    // =====================================================================
    // Tiles: built once, positioned by layoutTiles() from the saved order
    // =====================================================================
    void buildTiles() {
        addTile("screensaver", "Screensaver", screensaverTile(),
                v -> launch(cmp("com.android.systemui", "com.android.systemui.Somnambulator")));
        addTile("inputs", "Inputs", R.drawable.ic_input, v -> showInputs());
        addTile("display", "Display", R.drawable.ic_display, v -> launch(
                cmp("com.android.tv.settings", "com.tcl.settings.PictureActivity").setAction(Settings.ACTION_DISPLAY_SETTINGS),
                new Intent(Settings.ACTION_DISPLAY_SETTINGS)));
        addTile("sound", "Sound", R.drawable.ic_sound, v -> launch(
                cmp("com.android.tv.settings", "com.tcl.settings.SoundActivity").setAction("com.android.tv.action.VIEW_SOUND_SETTINGS"),
                new Intent(Settings.ACTION_SOUND_SETTINGS)));
        addTile("wifi", "Wi-Fi", R.drawable.ic_wifi, v -> launch(new Intent(Settings.ACTION_WIFI_SETTINGS)));
        addTile("bluetooth", "Bluetooth", R.drawable.ic_bluetooth, v -> launch(
                cmp("com.android.tv.settings", "com.tcl.settings.accessories.AccessoriesActivity").setAction("com.android.tv.settings.ACCESSORIES_CONNECTED_DEVICES"),
                new Intent(Settings.ACTION_BLUETOOTH_SETTINGS)));
        addTile("accessibility", "Accessibility", R.drawable.ic_accessibility,
                v -> launch(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));
    }

    void addTile(String key, String label, int iconRes, View.OnClickListener click) {
        LinearLayout t = new LinearLayout(this);
        t.setOrientation(LinearLayout.HORIZONTAL);
        t.setGravity(Gravity.CENTER_VERTICAL);
        t.setPadding(px(26), 0, px(16), 0);
        GradientDrawable bg = rounded(TILE_BG, 26);
        t.setBackground(bg);
        ImageView i = icon(iconRes);
        t.addView(i, new LinearLayout.LayoutParams(px(30), px(30)));
        TextView tv = text(24, TEXT);
        tv.setText(label);
        tv.setSingleLine(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.leftMargin = px(14);
        t.addView(tv, lp);
        focusStyle(t, bg, i, tv, null);
        register(key, label, t, bg, click);
    }

    void addTile(String key, String label, Object[] built, View.OnClickListener click) {
        register(key, label, (View) built[0], (GradientDrawable) built[1], click);
    }

    void register(String key, String label, View t, GradientDrawable bg, View.OnClickListener click) {
        t.setTag(key);
        t.setOnClickListener(v -> { if (movingKey == null) click.onClick(v); });
        t.setOnLongClickListener(v -> { if (movingKey == null) showTileMenu(key); return true; });
        tiles.put(key, t);
        tileBgs.put(key, bg);
        tileLabels.put(key, label);
    }

    /** Returns {view, background}. */
    Object[] screensaverTile() {
        FrameLayout t = new FrameLayout(this);
        GradientDrawable bg = rounded(TILE_BG, 26);
        t.setBackground(bg);
        t.setClipToOutline(true);
        WaveView wave = new WaveView(this);
        t.addView(wave, new FrameLayout.LayoutParams(-1, px(40), Gravity.BOTTOM));
        View dot = new View(this);
        dot.setBackground(oval(0xFF4A505A));
        FrameLayout.LayoutParams dlp = new FrameLayout.LayoutParams(px(22), px(22));
        dlp.leftMargin = px(19);
        dlp.topMargin = px(15);
        t.addView(dot, dlp);
        TextView tv = text(24, TEXT);
        tv.setText("Screensaver");
        FrameLayout.LayoutParams tlp = new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER_HORIZONTAL);
        tlp.topMargin = px(37);
        t.addView(tv, tlp);
        focusStyle(t, bg, null, tv, wave);
        return new Object[]{t, bg};
    }

    void focusStyle(View t, GradientDrawable bg, ImageView i, TextView tv, WaveView wave) {
        t.setFocusable(true);
        t.setOnFocusChangeListener((v, f) -> {
            bg.setColor(f ? FOCUS_BG : TILE_BG);
            if (i != null) i.setColorFilter(f ? TEXT_FOCUSED : ICON);
            tv.setTextColor(f ? TEXT_FOCUSED : TEXT);
            if (wave != null) wave.setFocused(f);
            v.setElevation(f ? px(10) : 0);
            float s = f ? (v.getTag() != null && v.getTag().equals(movingKey) ? 1.08f : 1.03f) : 1f;
            v.animate().scaleX(s).scaleY(s).setDuration(120).start();
        });
    }

    List<String> visibleTiles() {
        List<String> out = new ArrayList<>();
        for (String k : order) if (!hidden.contains(k)) out.add(k);
        return out;
    }

    /** Place visible tiles in a 2-column grid and move the card up under them. */
    void layoutTiles() {
        for (View t : tiles.values()) if (t.getParent() != null) main.removeView(t);
        List<String> vis = visibleTiles();
        for (int i = 0; i < vis.size(); i++) {
            place(tiles.get(vis.get(i)), COL_X[i % 2], GRID_TOP + (i / 2) * ROW_PITCH, TILE_W, TILE_H);
        }
        int rows = (vis.size() + 1) / 2;
        int bottom = rows == 0 ? GRID_TOP - 20 : GRID_TOP + rows * ROW_PITCH - 12;
        if (devCard != null) devCard.setVisibility(hidden.contains("dev") ? View.GONE : View.VISIBLE);
        if (devCard != null && !hidden.contains("dev")) {
            int y = bottom + 54;
            ((FrameLayout.LayoutParams) devCard.getLayoutParams()).topMargin = px(y);
            devCard.requestLayout();
            bottom = y + 112;
        }
        // Panel height follows the content; footer sits at the bottom
        int h = bottom + 130;
        panel.getLayoutParams().height = px(h);
        panel.requestLayout();
        if (overHome) {
            // Solid behind the date/time (covers the home screen's clock), fading to see-through below
            panelBg.setOrientation(GradientDrawable.Orientation.TOP_BOTTOM);
            panelBg.setColors(new int[]{SOLID_BG, SOLID_BG, PANEL_BG, PANEL_BG},
                    new float[]{0f, Math.min(0.9f, 150f / h), Math.min(0.95f, 330f / h), 1f});
        }
        if (footerText != null) {
            ((FrameLayout.LayoutParams) footerText.getLayoutParams()).topMargin = px(h - 58);
            ((FrameLayout.LayoutParams) helpButton.getLayoutParams()).topMargin = px(h - 66);
            footerText.requestLayout();
            helpButton.requestLayout();
        }
    }

    // ---------- saved layout ----------
    void loadLayout() {
        order.clear();
        for (String k : prefs.getString("order", "").split(","))
            if (DEFAULT_ORDER.contains(k) && !order.contains(k)) order.add(k);
        for (String k : DEFAULT_ORDER) if (!order.contains(k)) order.add(k);
        hidden.clear();
        if (!prefs.contains("hidden")) hidden.add("dev"); // developer card starts hidden
        for (String k : prefs.getString("hidden", "").split(","))
            if (DEFAULT_ORDER.contains(k) || k.equals("dev")) hidden.add(k);
    }

    void saveLayout() {
        prefs.edit()
                .putString("order", TextUtils.join(",", order))
                .putString("hidden", TextUtils.join(",", hidden))
                .apply();
    }

    // =====================================================================
    // Hold-OK menu: Move / Hide / Show hidden / Reset
    // =====================================================================
    void showTileMenu(String key) {
        final Dialog d = new Dialog(this);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(px(14), px(20), px(14), px(14));
        box.setBackground(rounded(MENU_BG, 28));

        TextView title = text(22, TEXT_SUB);
        title.setText(tileLabels.get(key));
        title.setPadding(px(16), 0, 0, px(12));
        box.addView(title);

        if (!key.equals("dev")) box.addView(menuRow("Move", () -> { d.dismiss(); startMove(key); }));
        box.addView(menuRow("Hide", () -> { d.dismiss(); hideTile(key); }));
        if (!hidden.isEmpty()) {
            box.addView(menuRow("Show hidden tiles (" + hidden.size() + ")", () -> {
                d.dismiss();
                hidden.clear();
                saveLayout();
                layoutTiles();
                focusTile(key);
            }));
        }
        box.addView(menuRow("Reset layout", () -> {
            d.dismiss();
            order.clear();
            order.addAll(DEFAULT_ORDER);
            hidden.clear();
            hidden.add("dev");
            saveLayout();
            layoutTiles();
            focusTile(key);
        }));

        d.setContentView(box);
        Window w = d.getWindow();
        w.setBackgroundDrawable(new ColorDrawable(0));
        w.setDimAmount(0f);
        WindowManager.LayoutParams a = w.getAttributes();
        a.width = px(400);
        a.gravity = Gravity.END | Gravity.CENTER_VERTICAL;
        a.x = px(48 + (544 - 400) / 2);
        w.setAttributes(a);
        d.show();
    }

    View menuRow(String label, Runnable action) {
        final TextView r = text(24, TEXT);
        r.setText(label);
        r.setPadding(px(16), px(18), px(16), px(18));
        final GradientDrawable bg = rounded(0, 18);
        r.setBackground(bg);
        r.setFocusable(true);
        r.setOnFocusChangeListener((v, f) -> {
            bg.setColor(f ? FOCUS_BG : 0);
            r.setTextColor(f ? TEXT_FOCUSED : TEXT);
        });
        r.setOnClickListener(v -> action.run());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = px(4);
        r.setLayoutParams(lp);
        return r;
    }

    void hideTile(String key) {
        if (key.equals("dev")) {
            hidden.add(key);
            saveLayout();
            layoutTiles();
            List<String> vis = visibleTiles();
            if (vis.isEmpty()) gearButton.requestFocus(); else focusTile(vis.get(vis.size() - 1));
            return;
        }
        List<String> vis = visibleTiles();
        int idx = vis.indexOf(key);
        hidden.add(key);
        saveLayout();
        layoutTiles();
        List<String> now = visibleTiles();
        if (now.isEmpty()) gearButton.requestFocus();
        else focusTile(now.get(Math.min(idx, now.size() - 1)));
    }

    void focusTile(String key) {
        View t = tiles.get(key);
        if (t != null && t.getParent() != null) t.post(t::requestFocus);
    }

    // ---------- move mode ----------
    void startMove(String key) {
        movingKey = key;
        tileBgs.get(key).setStroke(px(4), 0xFFFFFFFF);
        footerText.setText("Arrows to move · OK to finish");
        View t = tiles.get(key);
        t.requestFocus();
        t.animate().scaleX(1.08f).scaleY(1.08f).setDuration(120).start();
    }

    void endMove() {
        if (movingKey == null) return;
        String key = movingKey;
        movingKey = null;
        tileBgs.get(key).setStroke(0, 0);
        footerText.setText("Google TV");
        saveLayout();
        View t = tiles.get(key);
        t.animate().scaleX(1.03f).scaleY(1.03f).setDuration(120).start();
    }

    void moveBy(int delta) {
        List<String> vis = visibleTiles();
        int from = vis.indexOf(movingKey);
        int to = from + delta;
        if (to < 0 || to >= vis.size()) return;
        String other = vis.get(to);
        int a = order.indexOf(movingKey), b = order.indexOf(other);
        order.set(a, other);
        order.set(b, movingKey);
        layoutTiles();
        View t = tiles.get(movingKey);
        t.post(() -> {
            t.requestFocus();
            t.setScaleX(1.08f);
            t.setScaleY(1.08f);
        });
    }

    // =====================================================================
    // Developer-options card
    // =====================================================================
    void buildCard() {
        if (!SHOW_DEV_CARD) return; // hidden on request; set to true to bring it back
        boolean dev = Settings.Global.getInt(getContentResolver(),
                Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 1;
        if (!dev) return;
        final LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.HORIZONTAL);
        c.setGravity(Gravity.CENTER_VERTICAL);
        c.setPadding(px(20), 0, px(20), 0);
        final GradientDrawable bg = rounded(CARD_BG, 26);
        c.setBackground(bg);

        FrameLayout circ = new FrameLayout(this);
        final GradientDrawable cb = oval(0xFF2B3039);
        circ.setBackground(cb);
        final ImageView i = icon(R.drawable.ic_dev);
        circ.addView(i, new FrameLayout.LayoutParams(px(30), px(30), Gravity.CENTER));
        c.addView(circ, new LinearLayout.LayoutParams(px(62), px(62)));

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        final TextView t1 = text(22, TEXT);
        t1.setText("Developer options enabled");
        final TextView t2 = text(18, TEXT_SUB);
        t2.setText("Advanced system settings available");
        col.addView(t1);
        LinearLayout.LayoutParams l2 = new LinearLayout.LayoutParams(-2, -2);
        l2.topMargin = px(8);
        col.addView(t2, l2);
        LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(-2, -2);
        cl.leftMargin = px(20);
        c.addView(col, cl);

        c.setTag("dev");
        c.setFocusable(true);
        c.setOnFocusChangeListener((v, f) -> {
            bg.setColor(f ? FOCUS_BG : CARD_BG);
            cb.setColor(f ? 0xFFB9CCE0 : 0xFF2B3039);
            i.setColorFilter(f ? TEXT_FOCUSED : ICON);
            t1.setTextColor(f ? TEXT_FOCUSED : TEXT);
            t2.setTextColor(f ? 0xFF3A4352 : TEXT_SUB);
            v.animate().scaleX(f ? 1.02f : 1f).scaleY(f ? 1.02f : 1f).setDuration(120).start();
        });
        c.setOnClickListener(v -> launch(
                cmp("com.android.tv.settings", "com.android.tv.settings.system.development.DevelopmentActivity"),
                new Intent(Settings.ACTION_SETTINGS)));
        c.setOnLongClickListener(v -> { if (movingKey == null) showTileMenu("dev"); return true; });
        tileLabels.put("dev", "Developer options");
        place(c, 24, 692, 494, 112);
        devCard = c;
    }

    // =====================================================================
    // Footer
    // =====================================================================
    void buildFooter() {
        footerText = text(24, TEXT_DIM);
        footerText.setText("Google TV");
        place(footerText, 35, 958, -2, -2);

        final FrameLayout help = new FrameLayout(this);
        final GradientDrawable hb = oval(0);
        help.setBackground(hb);
        final ImageView hi = icon(R.drawable.ic_help);
        help.addView(hi, new FrameLayout.LayoutParams(px(28), px(28), Gravity.CENTER));
        place(help, 500 - 24, 974 - 24, 48, 48);
        helpButton = help;
        help.setTag("help");
        help.setFocusable(true);
        help.setOnFocusChangeListener((v, f) -> {
            hb.setColor(f ? FOCUS_BG : 0);
            hi.setColorFilter(f ? TEXT_FOCUSED : ICON);
        });
        help.setOnClickListener(v -> launch(
                cmp("com.android.tv.settings", "com.android.tv.settings.about.AboutActivity"),
                new Intent(Settings.ACTION_SETTINGS)));
    }

    // =====================================================================
    // Inputs bar along the bottom of the screen (replaces TCL's input bar)
    // Geometry measured from TCL's bar: x 40-1880, y 792-1040, cards 214x120.
    // =====================================================================
    static final int BAR_BG = 0xCC000000; // slightly see-through
    static final int CARD = 0xE627282B;
    static final int CARD_BORDER = 0xFFEBDBF3;
    static final int LABEL = 0xFF89898A;

    void showInputs() {
        if (inputsPage != null) return;
        List<InputRow> inputs = new ArrayList<>(), apps = new ArrayList<>();
        collectInputs(inputs, apps);

        inputsPage = new FrameLayout(this);
        inputsPage.setBackground(rounded(BAR_BG, 24));
        inputsPage.setClipChildren(false);

        android.widget.HorizontalScrollView scroll = new android.widget.HorizontalScrollView(this);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.setClipChildren(false);
        scroll.setClipToPadding(false);
        LinearLayout sections = new LinearLayout(this);
        sections.setOrientation(LinearLayout.HORIZONTAL);
        sections.setClipChildren(false);
        sections.setClipToPadding(false);
        sections.setPadding(px(40), 0, px(40), 0);
        scroll.addView(sections);

        View firstCard = section(sections, "Inputs", inputs);
        if (!apps.isEmpty()) {
            View sep = new View(this);
            sep.setBackgroundColor(0xFF2D2B2C);
            LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(px(2), px(78));
            sl.topMargin = px(101);
            sl.leftMargin = px(30);
            sl.rightMargin = px(30);
            sections.addView(sep, sl);
            View a = section(sections, "Apps", apps);
            if (firstCard == null) firstCard = a;
        }
        inputsPage.addView(scroll, new FrameLayout.LayoutParams(-1, -1));

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(px(1840), px(248), Gravity.BOTTOM | Gravity.START);
        lp.leftMargin = px(40);
        lp.bottomMargin = px(40);
        root.addView(inputsPage, lp);

        // Panel slides away, bar slides up
        main.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        scrim.animate().alpha(0f).setDuration(200).start(); // TCL's bar doesn't dim the screen
        panel.animate().translationX(px(600)).setDuration(200).setInterpolator(new AccelerateInterpolator(1.5f)).start();
        inputsPage.setTranslationY(px(300));
        inputsPage.animate().translationY(0).setDuration(260).setInterpolator(new DecelerateInterpolator(2f)).start();
        final View f = firstCard;
        if (f != null) f.post(f::requestFocus);
    }

    /** Adds "Inputs"/"Apps" label and a row of cards; returns the first card. */
    View section(LinearLayout parent, String label, List<InputRow> rows) {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setClipChildren(false);
        col.setClipToPadding(false);
        TextView t = text(20, LABEL);
        t.setText(label);
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(-2, -2);
        tl.topMargin = px(26);
        tl.bottomMargin = px(34);
        col.addView(t, tl);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setClipChildren(false);
        row.setClipToPadding(false);
        View first = null;
        for (int i = 0; i < rows.size(); i++) {
            View c = card(rows.get(i));
            LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(px(214), px(120));
            if (i > 0) cl.leftMargin = px(32);
            row.addView(c, cl);
            if (first == null) first = c;
        }
        col.addView(row, new LinearLayout.LayoutParams(-2, -2));
        parent.addView(col, new LinearLayout.LayoutParams(-2, -1));
        return first;
    }

    View card(InputRow r) {
        final FrameLayout c = new FrameLayout(this);
        c.setBackground(rounded(r.banner != null ? 0xFF000000 : CARD, 12));
        c.setClipToOutline(true);
        if (r.banner != null) {
            // App's own banner image, like the TCL bar
            ImageView b = new ImageView(this);
            b.setImageDrawable(r.banner);
            b.setScaleType(ImageView.ScaleType.CENTER_CROP);
            c.addView(b, new FrameLayout.LayoutParams(-1, -1));
        } else {
            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setGravity(Gravity.CENTER_HORIZONTAL);
            ImageView i = icon(r.iconRes);
            i.setColorFilter(0xFFFFFFFF);
            LinearLayout.LayoutParams il = new LinearLayout.LayoutParams(px(44), px(44));
            il.topMargin = px(r.subtitle != null ? 16 : 20);
            col.addView(i, il);
            TextView t1 = text(20, 0xFFFFFFFF);
            t1.setText(r.title);
            t1.setSingleLine(true);
            t1.setEllipsize(TextUtils.TruncateAt.END);
            t1.setGravity(Gravity.CENTER_HORIZONTAL);
            LinearLayout.LayoutParams l1 = new LinearLayout.LayoutParams(-1, -2);
            l1.topMargin = px(r.subtitle != null ? 12 : 16);
            l1.leftMargin = l1.rightMargin = px(10);
            col.addView(t1, l1);
            if (r.subtitle != null) {
                TextView t2 = text(15, 0xFFA8A8AB);
                t2.setText(r.subtitle);
                t2.setSingleLine(true);
                t2.setGravity(Gravity.CENTER_HORIZONTAL);
                LinearLayout.LayoutParams l2 = new LinearLayout.LayoutParams(-1, -2);
                l2.topMargin = px(6);
                col.addView(t2, l2);
            }
            c.addView(col, new FrameLayout.LayoutParams(-1, -1));
        }
        // Highlight: light border + grow, like the TCL bar
        final GradientDrawable border = new GradientDrawable();
        border.setCornerRadius(px(12));
        border.setColor(0);
        c.setForeground(border);
        c.setFocusable(true);
        c.setOnFocusChangeListener((v, f) -> {
            border.setStroke(f ? px(3) : 0, CARD_BORDER);
            v.setElevation(f ? px(12) : 0);
            v.animate().scaleX(f ? 1.13f : 1f).scaleY(f ? 1.13f : 1f).setDuration(140).start();
        });
        c.setOnClickListener(v -> launch(r.intents));
        return c;
    }

    void hideInputs() {
        if (inputsPage == null) return;
        if (inputsOnly) { close(); return; }
        final View bar = inputsPage;
        inputsPage = null;
        bar.animate().translationY(px(300)).setDuration(180).withEndAction(() -> root.removeView(bar)).start();
        main.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        scrim.animate().alpha(1f).setDuration(200).start();
        panel.animate().translationX(0).setDuration(240).setInterpolator(new DecelerateInterpolator(2f)).start();
        focusTile("inputs");
    }

    static class InputRow {
        String title, subtitle;
        int iconRes;
        android.graphics.drawable.Drawable banner;
        Intent[] intents;
        InputRow(String t, String s, int i, Intent... in) { title = t; subtitle = s; iconRes = i; intents = in; }
    }

    /** Inputs: Home, TV, connected HDMI. Apps: Steam Link, then Google Cast last. */
    void collectInputs(List<InputRow> inputs, List<InputRow> apps) {
        inputs.add(new InputRow("Home", null, R.drawable.ic_home,
                new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)));
        List<InputRow> hdmi = new ArrayList<>();
        try {
            TvInputManager tim = (TvInputManager) getSystemService(Context.TV_INPUT_SERVICE);
            List<TvInputInfo> all = tim.getTvInputList();
            // Names announced by devices over HDMI-CEC (e.g. "PlayStation 5"), keyed by port input
            Map<String, String> cecNames = new java.util.HashMap<>();
            for (TvInputInfo info : all) {
                if (info.getParentId() != null && tim.getInputState(info.getId()) == TvInputManager.INPUT_STATE_CONNECTED) {
                    CharSequence n = info.loadLabel(this);
                    if (!TextUtils.isEmpty(n)) cecNames.put(info.getParentId(), n.toString());
                }
            }
            for (TvInputInfo info : all) {
                if (info.isHidden(this) || info.getParentId() != null) continue;
                // Only the TV's own inputs (skips apps like VLC that register a "TV input")
                if ((info.getServiceInfo().applicationInfo.flags & android.content.pm.ApplicationInfo.FLAG_SYSTEM) == 0) continue;
                String id = info.getId();
                CharSequence custom = info.loadCustomLabel(this);
                String port = String.valueOf(info.loadLabel(this));
                if (info.getType() == TvInputInfo.TYPE_TUNER) {
                    if (channelCount(id) == 0) continue; // no antenna/cable channels yet
                    inputs.add(new InputRow(!TextUtils.isEmpty(custom) ? custom.toString() : "TV", null, R.drawable.ic_antenna,
                            new Intent(Intent.ACTION_VIEW, TvContract.buildChannelsUriForInput(id)),
                            cmp("com.tcl.tv", "com.tcl.player.TVActivity")));
                    continue;
                }
                // HDMI only, and only when something is plugged in and on (AV can't report this)
                if (!info.isPassthroughInput() || info.getType() != TvInputInfo.TYPE_HDMI) continue;
                if (tim.getInputState(id) != TvInputManager.INPUT_STATE_CONNECTED) continue;
                String name = !TextUtils.isEmpty(custom) && !custom.toString().equals(port) ? custom.toString()
                        : cecNames.containsKey(id) ? cecNames.get(id) : null;
                hdmi.add(new InputRow(name != null ? name : port, name != null ? port : null, R.drawable.ic_hdmi,
                        new Intent(Intent.ACTION_VIEW, TvContract.buildChannelUriForPassthroughInput(id))));
            }
        } catch (Exception ignored) { }
        inputs.addAll(hdmi);

        android.content.pm.PackageManager pm = getPackageManager();
        if (installed("com.valvesoftware.steamlink")) {
            InputRow s = new InputRow("Steam Link", null, R.drawable.ic_game,
                    pm.getLeanbackLaunchIntentForPackage("com.valvesoftware.steamlink"),
                    pm.getLaunchIntentForPackage("com.valvesoftware.steamlink"));
            try { s.banner = pm.getApplicationBanner("com.valvesoftware.steamlink"); } catch (Exception ignored) { }
            apps.add(s);
        }
        if (installed("com.google.android.apps.mediashell")) {
            apps.add(new InputRow("Google Cast", "Ready to cast", R.drawable.ic_cast,
                    cmp("com.google.android.apps.mediashell", "com.google.android.apps.mediashell.settings.CastSettingsActivity")));
        }
    }

    int channelCount(String inputId) {
        try (android.database.Cursor c = getContentResolver().query(TvContract.buildChannelsUriForInput(inputId),
                new String[]{TvContract.Channels._ID}, null, null, null)) {
            return c == null ? 0 : c.getCount();
        } catch (Exception e) { return 0; }
    }

    /** True when the app behind the panel is the home screen (Projectivy). */
    boolean isOverHome() {
        String fg = KeyService.foregroundPackage;
        if (fg == null) return true; // unknown: assume home, the common case
        android.content.pm.ResolveInfo home = getPackageManager().resolveActivity(
                new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0);
        return home != null && home.activityInfo != null && fg.equals(home.activityInfo.packageName);
    }

    boolean installed(String pkg) {
        try { return getPackageManager().getApplicationInfo(pkg, 0).enabled; }
        catch (Exception e) { return false; }
    }

    // =====================================================================
    // Helpers
    // =====================================================================
    void place(View v, float x, float y, float w, float h) { addTo(main, v, x, y, w, h); }

    void addTo(ViewGroup parent, View v, float x, float y, float w, float h) {
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                w < 0 ? (int) w : px(w), h < 0 ? (int) h : px(h));
        lp.leftMargin = px(x);
        lp.topMargin = px(y);
        parent.addView(v, lp);
    }

    TextView text(float sizePx, int color) {
        TextView t = new TextView(this);
        t.setTextSize(TypedValue.COMPLEX_UNIT_PX, sizePx * u);
        t.setTextColor(color);
        t.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        t.setIncludeFontPadding(false);
        return t;
    }

    ImageView icon(int res) {
        ImageView i = new ImageView(this);
        i.setImageResource(res);
        i.setColorFilter(ICON);
        i.setScaleType(ImageView.ScaleType.FIT_CENTER);
        return i;
    }

    GradientDrawable rounded(int color, float r) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(px(r));
        return g;
    }

    GradientDrawable oval(int color) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(color);
        return g;
    }

    static Intent cmp(String pkg, String cls) {
        return new Intent().setComponent(new ComponentName(pkg, cls));
    }

    void updateClock() {
        Date d = new Date();
        dateView.setText(DateFormat.format("EEE, d MMM", d));
        timeView.setText(DateFormat.format(DateFormat.is24HourFormat(this) ? "HH:mm" : "h:mm", d));
    }

    /** Try each intent in order; close the panel after the first that starts. */
    void launch(Intent... intents) {
        for (Intent i : intents) {
            if (i == null) continue;
            try {
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(i);
                finish();
                overridePendingTransition(0, 0);
                return;
            } catch (Exception ignored) { }
        }
        Toast.makeText(this, "Not available on this TV", Toast.LENGTH_SHORT).show();
    }

    // =====================================================================
    // Animation & keys
    // =====================================================================
    void animateIn() {
        scrim.setAlpha(0f);
        scrim.animate().alpha(1f).setDuration(220).start();
        panel.setTranslationX(px(600));
        panel.animate().translationX(0).setDuration(260)
                .setInterpolator(new DecelerateInterpolator(2f)).start();
        panel.post(() -> {
            // Return to whatever was highlighted last time (falls back to All settings)
            View target = main.findViewWithTag(prefs.getString("lastFocusKey", "gear"));
            if (target == null || target.getParent() == null || target.getVisibility() != View.VISIBLE) target = gearButton;
            target.requestFocus();
            root.getViewTreeObserver().addOnGlobalFocusChangeListener((o, n) -> {
                if (n != null && n.getTag() instanceof String && inputsPage == null)
                    prefs.edit().putString("lastFocusKey", (String) n.getTag()).apply();
            });
        });
    }

    void close() {
        if (closing) return;
        endMove();
        closing = true;
        if (instance == this) instance = null;
        scrim.animate().alpha(0f).setDuration(180).start();
        if (inputsPage != null) inputsPage.animate().translationY(px(300)).setDuration(180).start();
        panel.animate().translationX(px(600)).setDuration(200)
                .setInterpolator(new AccelerateInterpolator(1.5f))
                .setListener(new AnimatorListenerAdapter() {
                    @Override public void onAnimationEnd(Animator a) {
                        finish();
                        overridePendingTransition(0, 0);
                    }
                }).start();
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent e) {
        if (movingKey != null) {
            switch (keyCode) {
                case KeyEvent.KEYCODE_DPAD_LEFT: moveBy(-1); return true;
                case KeyEvent.KEYCODE_DPAD_RIGHT: moveBy(1); return true;
                case KeyEvent.KEYCODE_DPAD_UP: moveBy(-2); return true;
                case KeyEvent.KEYCODE_DPAD_DOWN: moveBy(2); return true;
                case KeyEvent.KEYCODE_DPAD_CENTER:
                case KeyEvent.KEYCODE_ENTER:
                case KeyEvent.KEYCODE_BACK:
                    return true; // finish on key up so the release doesn't click the tile
            }
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            if (inputsPage != null) hideInputs(); else close();
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_NOTIFICATION || keyCode == KeyEvent.KEYCODE_SETTINGS) {
            close();
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT && getCurrentFocus() != null) {
            View f = getCurrentFocus();
            if (f.focusSearch(View.FOCUS_LEFT) == null) {
                if (inputsPage != null) hideInputs(); else close();
                return true;
            }
        }
        return super.onKeyDown(keyCode, e);
    }

    @Override
    public boolean onKeyUp(int keyCode, KeyEvent e) {
        if (movingKey != null) {
            if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER
                    || keyCode == KeyEvent.KEYCODE_BACK) endMove();
            return true;
        }
        return super.onKeyUp(keyCode, e);
    }

    @Override
    public void onBackPressed() { if (movingKey == null) close(); }

    @Override protected void onResume() { super.onResume(); handler.post(tick); }
    @Override protected void onPause() { super.onPause(); handler.removeCallbacks(tick); }
    @Override protected void onStop() { super.onStop(); if (!isFinishing()) finish(); }
    @Override protected void onDestroy() { if (instance == this) instance = null; super.onDestroy(); }

    /** Called by KeyService when the settings button is pressed. */
    /** Input button: show the bar if the panel is open (or close it if the bar is showing). */
    static boolean inputsIfOpen() {
        final PanelActivity p = instance;
        if (p == null || p.isFinishing()) return false;
        p.runOnUiThread(() -> { if (p.inputsPage != null) p.close(); else p.showInputs(); });
        return true;
    }

    static boolean closeIfOpen() {
        final PanelActivity p = instance;
        if (p == null || p.isFinishing()) return false;
        p.runOnUiThread(p::close);
        return true;
    }

    @Override
    protected void onUserLeaveHint() { finish(); }

    /** The wavy band at the bottom of the Screensaver tile. */
    static class WaveView extends View {
        final Paint p1 = new Paint(Paint.ANTI_ALIAS_FLAG), p2 = new Paint(Paint.ANTI_ALIAS_FLAG);
        boolean focused;
        WaveView(Context c) { super(c); }
        void setFocused(boolean f) { focused = f; invalidate(); }
        @Override protected void onDraw(Canvas c) {
            int w = getWidth(), h = getHeight();
            int a = focused ? 0xFF8FA7BF : 0xFF5A6170;
            int b = focused ? 0xFFB3C7DB : 0xFF3A404B;
            p1.setShader(new LinearGradient(0, 0, w, 0, a, b, Shader.TileMode.CLAMP));
            p2.setShader(new LinearGradient(0, 0, w, 0, b, a, Shader.TileMode.CLAMP));
            p2.setAlpha(150);
            c.drawPath(wave(w, h, 0.55f, 0.35f, 0f), p2);
            c.drawPath(wave(w, h, 0.65f, 0.25f, 1.7f), p1);
        }
        Path wave(int w, int h, float base, float amp, float phase) {
            Path p = new Path();
            p.moveTo(0, h);
            for (int x = 0; x <= w; x += 4) {
                double t = (double) x / w;
                float y = (float) (h * base - h * amp * (Math.sin(t * 9 + phase) * 0.6 + Math.sin(t * 3.3 + phase * 2) * 0.4));
                p.lineTo(x, y);
            }
            p.lineTo(w, h);
            p.close();
            return p;
        }
    }
}
