package com.fengxue.guard;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/** 纯代码布局的小工具集，避免引第三方 UI 库 */
public final class Ui {

    public static final int BG = 0xFFF3F5F9;
    public static final int CARD = 0xFFFFFFFF;
    public static final int TEXT = 0xFF16181D;
    public static final int SUB = 0xFF6B7280;
    public static final int ACCENT = 0xFF1668E3;
    public static final int ACCENT_DARK = 0xFF0B3E8F;
    public static final int OK = 0xFF1E8E3E;
    public static final int WARN = 0xFFE8890C;
    public static final int DANGER = 0xFFD93025;

    public static int dp(Context c, float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, c.getResources().getDisplayMetrics());
    }

    public static GradientDrawable round(int color, int radius, int strokeColor) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(radius);
        if (strokeColor != 0) d.setStroke(1, strokeColor);
        return d;
    }

    public static LinearLayout card(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setBackground(round(CARD, dp(c, 14), 0xFFE6E9EF));
        int p = dp(c, 16);
        l.setPadding(p, p, p, p);
        return l;
    }

    public static TextView text(Context c, String s, float size, int color, boolean bold) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(size);
        t.setTextColor(color);
        if (bold) t.setTypeface(t.getTypeface(), android.graphics.Typeface.BOLD);
        t.setLineSpacing(dp(c, 3), 1f);
        return t;
    }

    public static TextView title(Context c, String s) {
        return text(c, s, 16, TEXT, true);
    }

    public static TextView sub(Context c, String s) {
        return text(c, s, 12.5f, SUB, false);
    }

    public static Button button(Context c, String s, int bg) {
        Button b = new Button(c);
        b.setText(s);
        b.setAllCaps(false);
        b.setTextSize(15);
        b.setTextColor(Color.WHITE);
        b.setBackground(round(bg, dp(c, 10), 0));
        b.setPadding(dp(c, 12), dp(c, 12), dp(c, 12), dp(c, 12));
        return b;
    }

    public static View space(Context c, float h) {
        View v = new View(c);
        v.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(c, h)));
        return v;
    }

    public static View divider(Context c) {
        View v = new View(c);
        v.setBackgroundColor(0xFFEDF0F4);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(c, 1));
        lp.topMargin = dp(c, 12);
        lp.bottomMargin = dp(c, 12);
        v.setLayoutParams(lp);
        return v;
    }

    public static LinearLayout.LayoutParams lp(int w, int h) {
        return new LinearLayout.LayoutParams(w, h);
    }

    public static LinearLayout.LayoutParams lpW(int w) {
        return new LinearLayout.LayoutParams(w, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    public static LinearLayout.LayoutParams match() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    /**
     * 反遮挡加固。
     *
     * Android 12（API 31）起，声明 HIDE_OVERLAY_WINDOWS 权限的窗口可以让系统拒绝
     * 在其上方绘制其他应用的悬浮窗（TYPE_APPLICATION_OVERLAY）。没有这一步，
     * 任何拿到悬浮窗权限的应用都能盖住本程序的弹窗做点击劫持。
     */
    public static void protectWindow(android.view.Window w) {
        if (w == null) return;
        // 这里刻意不调用 setHideOverlayWindows(true)。
        // 实测：开了它之后，系统会给本应用的窗口打上 mForceHideNonSystemOverlayWindow=true，
        // 连自己用 TYPE_APPLICATION_OVERLAY 弹的处置面板都会被一起隐藏（surface shown=false, alpha=0）。
        // 而处置面板恰恰是本程序对抗「被顶到后台」的唯一手段，取舍之后保留面板，改用 protectTouch 防点击劫持。
    }

    /**
     * 触摸过滤：窗口被其他窗口遮挡时，系统不会把这次触摸派发给本 View。
     * API 9 起可用，是防 tapjacking 的兜底手段。
     */
    public static void protectTouch(View v) {
        if (v == null) return;
        try {
            v.setFilterTouchesWhenObscured(true);
        } catch (Throwable ignored) {
        }
    }

    /** 评分小圆角标签 */
    public static TextView badge(Context c, String s, int color) {
        TextView t = text(c, s, 12, Color.WHITE, true);
        t.setBackground(round(color, dp(c, 8), 0));
        t.setPadding(dp(c, 8), dp(c, 3), dp(c, 8), dp(c, 3));
        return t;
    }

    private Ui() {
    }
}