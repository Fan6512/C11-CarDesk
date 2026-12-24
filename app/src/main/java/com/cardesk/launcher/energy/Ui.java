package com.cardesk.launcher.energy;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.CompoundButton;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;

/**
 * 视觉基础层：颜色 / 圆角 / 卡片 / 按钮 / 开关的唯一来源。
 *
 * <p>尺寸单位说明（这一版重做的原因）：车机是 1920×1080 的屏幕，但 density 往往报 1.0，
 * 用 dp/sp 换算出来就是「1dp = 1px」—— 14sp 的字在 1080p 屏上只有 14 像素高，非常小；
 * 而按钮又被 layout_weight 拉满整栏，于是出现「按钮巨大、字极小」的错位观感。
 *
 * <p>现在所有尺寸都是「设计像素」：以 1920×1080 的屏为 1.0 基准，按实际屏幕等比缩放。
 * 这样不论车机是 1920×1080、1280×720 还是 2560×1440，视觉比例都一致。
 */
public final class Ui {

    /** 设计基准分辨率（宽 × 高）。 */
    private static final float DESIGN_W = 1920f;
    private static final float DESIGN_H = 1080f;

    /** 设计像素 → 实际像素的缩放系数，由 {@link #init(Context)} 计算。 */
    public static float S = 1f;
    /** 兼容旧字段（部分代码用它算 dp）。 */
    public static float DENSITY = 1f;
    /** 应用上下文（仅用于创建无内容的占位 View）。 */
    public static Context APP;

    /**
     * 是否绘制卡片头部（图标 + 标题 + 副标题 + 分割线整段）。左侧已有竖向菜单标出当前
     * 功能，单卡模式下连这一整行都不需要，由 MainActivity 置 false 直接跳过绘制。
     */
    public static boolean showCardHeader = true;

    // 浅色主题：页面灰白、卡片纯白、细描边分层，强调色统一压深一档保证白底可读
    public static final int BG     = 0xFFF2F4F8;
    public static final int BG2    = 0xFFFFFFFF;
    public static final int CARD   = 0xFFFFFFFF;
    public static final int CARD2  = 0xFFFCFDFF;
    public static final int LINE   = 0xFFE2E7EF;
    public static final int FILL   = 0xFFF4F6FA;   // 浅填充块（日志框、次级按钮）
    public static final int TXT    = 0xFF101822;
    public static final int TXT2   = 0xFF56626F;
    public static final int TXT3   = 0xFF8B95A3;
    public static final int BLUE   = 0xFF2563EB;
    public static final int TEAL   = 0xFF0E9F8A;
    public static final int ORANGE = 0xFFD97706;
    public static final int PURPLE = 0xFF7C3AED;
    public static final int GREEN  = 0xFF12A66F;
    /** 开关统一开启色（对齐辅助功能 Material 开关 #5BCC8A），switchRowEx / LogcatBlock 共用。 */
    public static final int SWITCH_GREEN = 0xFF5BCC8A;
    /** 软件安装专用强调色：选中底色/描边/左竖条用。 */
    public static final int YELLOW = 0xFFEAB308;
    public static final int PINK   = 0xFFEC4899;
    public static final int RED    = 0xFFDC2626;

    private Ui() {}

    /** 由 {@link App#onCreate()} 调用：按真实屏幕算出缩放系数。 */
    public static void init(Context c) {
        APP = c.getApplicationContext();
        android.util.DisplayMetrics dm = c.getResources().getDisplayMetrics();
        DENSITY = dm.density;
        float sw = dm.widthPixels > dm.heightPixels ? dm.widthPixels : dm.heightPixels;
        float sh = dm.widthPixels > dm.heightPixels ? dm.heightPixels : dm.widthPixels;
        float s = Math.min(sw / DESIGN_W, sh / DESIGN_H);
        // 下限 0.5，避免极小屏把字挤没；上限 2.2，避免超大屏字体失控
        S = Math.max(0.5f, Math.min(2.2f, s));
    }

    // ── 基础度量 ──

    /** 设计像素 → 实际像素。 */
    public static int u(float v) {
        return Math.max(1, Math.round(v * S));
    }

    /** 兼容旧命名：页面里所有 dp 调用其实都是设计像素。 */
    public static int dp(float v) {
        return u(v);
    }

    public static int alpha(int color, float f) {
        int a = Math.max(0, Math.min(255, Math.round(255 * f)));
        return Color.argb(a, Color.red(color), Color.green(color), Color.blue(color));
    }

    public static LinearLayout.LayoutParams lp(int w, int h) {
        return new LinearLayout.LayoutParams(w, h);
    }

    public static LinearLayout.LayoutParams lp(int w, int h, float weight) {
        return new LinearLayout.LayoutParams(w, h, weight);
    }

    // ── 背景 ──

    public static GradientDrawable bg(int fill, float radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(u(radiusDp));
        return d;
    }

    public static GradientDrawable strokeBg(int fill, float radiusDp, int stroke, float strokeDp) {
        GradientDrawable d = bg(fill, radiusDp);
        d.setStroke(Math.max(1, u(strokeDp)), stroke);
        return d;
    }

    public static GradientDrawable gradient(int top, int bottom, float radiusDp, int stroke) {
        GradientDrawable d = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{top, bottom});
        d.setCornerRadius(u(radiusDp));
        d.setStroke(Math.max(1, u(1)), stroke);
        return d;
    }

    /**
     * 卡片底：极淡渐变 + 1px 描边。
     *
     * <p>刻意不用 elevation 投影：部分车机 GPU 驱动在 RenderNode 阴影上有兼容问题，
     * 表现是整块区域不绘制（白屏）。描边已经足够分层。
     */
    public static GradientDrawable cardBg() {
        return gradient(CARD, CARD2, 18, LINE);
    }

    /**
     * 只描边不填充的圆角框（透明底）。给 {@code View.setForeground} 用：
     * 描边画在内容之上，嵌套进来的子页背景（如辅助功能页的灰底）盖不住它，
     * 整周边线保持连续。注意不能直接拿 {@link #cardBg()} 当 foreground——
     * 那是不透明渐变，会把整页内容盖住。
     */
    public static GradientDrawable strokeBg(float radiusDp, int color) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(Color.TRANSPARENT);
        d.setCornerRadius(u(radiusDp));
        d.setStroke(Math.max(1, u(1)), color);
        return d;
    }

    // ── 文本 ──

    /** size 是设计像素（1080p 基准下的像素高度）。 */
    public static TextView text(Context c, String s, float size, int color, boolean bold) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_PX, size * S);
        t.setTextColor(color);
        t.setIncludeFontPadding(false);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    public static TextView title(Context c, String s) {
        return text(c, s, 34f, TXT, true);
    }

    public static TextView desc(Context c, String s) {
        return text(c, s, 24f, TXT2, false);
    }

    public static TextView label(Context c, String s) {
        TextView t = text(c, s, 22f, TXT3, true);
        t.setLetterSpacing(0.04f);
        return t;
    }

    // ── 布局容器 ──

    public static LinearLayout col(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    public static LinearLayout row(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    public static View vgap(float dp) {
        View v = new View(APP);
        v.setLayoutParams(new LinearLayout.LayoutParams(1, u(dp)));
        return v;
    }

    public static View hgap(float dp) {
        View v = new View(APP);
        v.setLayoutParams(new LinearLayout.LayoutParams(u(dp), 1));
        return v;
    }

    /** 弹性纵向占位：把下方内容推到卡片底部（多放几个可以把留白均匀分掉）。 */
    public static View flex() {
        View v = new View(APP);
        v.setLayoutParams(new LinearLayout.LayoutParams(1, 0, 1f));
        return v;
    }

    public static View divider(Context c) {
        View v = new View(c);
        v.setBackgroundColor(LINE);
        v.setLayoutParams(new LinearLayout.LayoutParams(-1, Math.max(1, u(1))));
        return v;
    }

    public static LinearLayout card(Context c) {
        LinearLayout l = col(c);
        l.setBackground(cardBg());
        int p = u(24);
        l.setPadding(p, p, p, p);
        return l;
    }

    // ── 图标块 ──

    public static FrameLayout iconTile(Context c, int iconRes, int accent, float sizeDesign) {
        FrameLayout box = new FrameLayout(c);
        box.setBackground(strokeBg(alpha(accent, 0.14f), 14, alpha(accent, 0.26f), 1));
        ImageView iv = new ImageView(c);
        iv.setImageResource(iconRes);
        iv.setColorFilter(accent);
        int s = u(sizeDesign * 0.54f);
        FrameLayout.LayoutParams ilp = new FrameLayout.LayoutParams(s, s, Gravity.CENTER);
        box.addView(iv, ilp);
        box.setLayoutParams(new LinearLayout.LayoutParams(u(sizeDesign), u(sizeDesign)));
        return box;
    }

    // ── 按钮 ──

    /** 主按钮（实心）：高度 120 设计像素，约 13mm，方便行车中盲按。 */
    public static TextView primaryButton(Context c, String label, int accent) {
        return button(c, label, accent, true, 100);
    }

    /** 次按钮（浅填充描边） */
    public static TextView ghostButton(Context c, String label, int accent) {
        return button(c, label, accent, false, 100);
    }

    /** 小按键（−/＋、选择、抓取等）。 */
    public static TextView smallButton(Context c, String label, int accent) {
        return button(c, label, accent, false, 72);
    }

    public static TextView button(Context c, String label, int accent, boolean solid, float heightDesign) {
        TextView b = text(c, label, 32f, solid ? Color.WHITE : accent, true);
        b.setGravity(Gravity.CENTER);
        b.setBackground(solid
                ? strokeBg(accent, 14, alpha(accent, 0.55f), 1)
                : strokeBg(alpha(accent, 0.07f), 14, alpha(accent, 0.30f), 1));
        b.setClickable(true);
        b.setFocusable(true);
        b.setMinHeight(u(heightDesign));
        b.setPadding(u(16), u(10), u(16), u(10));
        b.setSingleLine(true);
        pressable(b);
        return b;
    }

    /** 触摸反馈（车机无 ripple，用透明度代替，不引入动画库）。 */
    public static void pressable(final View v) {
        v.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View view, MotionEvent e) {
                if (e.getAction() == MotionEvent.ACTION_DOWN) view.setAlpha(0.66f);
                else if (e.getAction() == MotionEvent.ACTION_UP || e.getAction() == MotionEvent.ACTION_CANCEL)
                    view.setAlpha(1f);
                return false;
            }
        });
    }

    // ── 开关行 ──
    //
    // 原工程这里原本是 switchRowEx + SwitchRow + 自绘的 ToggleView。
    // ToggleView.java 没有随这套「电量油量」代码一起提供
    // （包内 02_依赖共享类 只有 Logger / MainActivity / Ui 三个文件），
    // 而 LoginDialog 一处也没用到开关行 —— 整段移除，
    // 只保留账号页真正需要的排版件，不为了「凑齐原版」去重写一个开关。

    // ── 区块头部（一级页里每个功能块的标题行）──

    /** 头部与分割线之间的间距。四栏必须一致，否则四条分割线高低不齐。 */
    private static final float HEAD_GAP = 12f;

    /**
     * 画「图标 + 标题 + 副标题 + 分割线」这一整段，统一入口。
     *
     * <p>四张卡并排时，标题下方那条分割线要落在同一条水平线上，所以间距只能由这里给。
     * 之前各 Block 各自写 {@code vgap(10/14/16/20)}，十个像素的差在 1080p 屏上肉眼就看得出参差。
     *
     * <p>副标题也强制单行省略：栏宽只有全屏的四分之一，标题一长就会折行，
     * 折行后头部高出一行，分割线又跟着错位。
     */
    public static void blockHeader(LinearLayout card, Context c, int iconRes, int accent,
                                   String title, String desc) {
        // 单卡模式：左侧菜单已经标明当前功能，整段头部（图标+标题+副标题+分割线）都不画
        if (!showCardHeader) return;
        card.addView(blockHead(c, iconRes, accent, title, desc), lp(-1, -2));
        card.addView(vgap(HEAD_GAP));
        card.addView(divider(c));
    }

    public static LinearLayout blockHead(Context c, int iconRes, int accent, String title, String desc) {
        LinearLayout line = row(c);
        line.addView(iconTile(c, iconRes, accent, 62));
        line.addView(hgap(18));

        LinearLayout txt = col(c);
        TextView t = text(c, title, 36f, TXT, true);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        txt.addView(t, lp(-1, -2));
        if (desc != null && !desc.isEmpty()) {
            TextView d = text(c, desc, 21f, TXT2, false);
            d.setPadding(0, u(6), 0, 0);
            // 单行 + 省略：折行会让头部变高，四栏分割线就对不齐了
            d.setSingleLine(true);
            d.setEllipsize(TextUtils.TruncateAt.END);
            txt.addView(d, lp(-1, -2));
        }
        line.addView(txt, lp(0, -2, 1f));
        return line;
    }

    /**
     * 子卡片标题：单卡模式下 {@link #blockHeader} 整段不画，一页里放多张独立卡片时，
     * 每张卡自己画「标题 + 副文案 + 分隔线」，视觉和原来一级块的头部一致。
     */
    public static void subCardTitle(LinearLayout card, Context c, String title, String desc) {
        card.addView(text(c, title, 32f, TXT, true), lp(-1, -2));
        if (desc != null && !desc.isEmpty()) {
            TextView d = text(c, desc, 19f, TXT3, false);
            d.setPadding(0, u(6), 0, 0);
            card.addView(d, lp(-1, -2));
        }
        card.addView(vgap(12));
        card.addView(divider(c));
        card.addView(vgap(14));
    }

    /** 浅底信息块：状态、日志都放这里，视觉上把「读数」和「按钮」分开。 */
    public static LinearLayout infoBox(Context c) {
        LinearLayout l = col(c);
        l.setBackground(strokeBg(FILL, 12, LINE, 1));
        int p = u(13);
        l.setPadding(p, p, p, p);
        return l;
    }
}
