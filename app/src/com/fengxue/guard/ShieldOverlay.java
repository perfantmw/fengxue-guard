package com.fengxue.guard;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 全屏遮罩：锁机样本靠反复 startActivity 抢前台，任何 Activity 都盖不住应用悬浮窗，
 * 所以只要这层窗口在，样本画什么都在它下面。
 *
 * 交互刻意保持简单：只有一个「回到桌面」按钮，点完冷却一段时间不再弹，
 * 期间由无障碍继续按 HOME，用户不至于被自己家的遮罩困住。
 */
public class ShieldOverlay {

    private static final Handler UI = new Handler(Looper.getMainLooper());
    private static WindowManager wm;
    private static View rootView;
    private static String showingPkg;
    /** 每次显示递增，用来识别「上一张遮罩」的过期定时器 */
    private static int showSeq;

    public static boolean isShowing() {
        return rootView != null;
    }

    public static String showingPackage() {
        return showingPkg;
    }

    public static void show(Context ctx, String pkg, final Runnable onDismiss) {
        if (rootView != null) return;
        try {
            wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
            if (wm == null) return;

            FrameLayout root = new FrameLayout(ctx);
            root.setBackgroundColor(0xF2000000);

            LinearLayout card = new LinearLayout(ctx);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setGravity(Gravity.CENTER_HORIZONTAL);
            card.setPadding(dp(ctx, 22), dp(ctx, 26), dp(ctx, 22), dp(ctx, 22));
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(0xFF141A26);
            bg.setCornerRadius(dp(ctx, 20));
            bg.setStroke(dp(ctx, 1), 0xFF2C3A52);
            card.setBackground(bg);

            TextView title = new TextView(ctx);
            title.setText("风雪防护已盖住锁屏界面");
            title.setTextColor(Color.WHITE);
            title.setTextSize(21);
            title.setTypeface(Typeface.DEFAULT_BOLD);
            title.setGravity(Gravity.CENTER);
            card.addView(title);

            TextView body = new TextView(ctx);
            body.setText("「" + pkg + "」正在反复抢占屏幕，\n它永远盖不过这层窗口，你现在是安全的。\n\n"
                    + "点下面的按钮回桌面；要彻底删掉它，\n请看防护页里的「安全模式」步骤。");
            body.setTextColor(0xFFB9C6DA);
            body.setTextSize(14);
            body.setLineSpacing(dp(ctx, 5), 1f);
            body.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            blp.topMargin = dp(ctx, 14);
            card.addView(body, blp);

            Button ok = new Button(ctx);
            ok.setText("回到桌面");
            ok.setAllCaps(false);
            ok.setTextColor(Color.WHITE);
            ok.setTextSize(16);
            GradientDrawable okBg = new GradientDrawable();
            okBg.setColor(0xFF2F6BFF);
            okBg.setCornerRadius(dp(ctx, 12));
            ok.setBackground(okBg);
            LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(ctx, 52));
            olp.topMargin = dp(ctx, 20);
            card.addView(ok, olp);

            FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT);
            clp.gravity = Gravity.CENTER;
            clp.leftMargin = dp(ctx, 18);
            clp.rightMargin = dp(ctx, 18);
            root.addView(card, clp);

            ok.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    hide();
                    if (onDismiss != null) onDismiss.run();
                }
            });

            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    Build.VERSION.SDK_INT >= 26
                            ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                            : WindowManager.LayoutParams.TYPE_PHONE,
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            | WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM
                            | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
                    android.graphics.PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.TOP | Gravity.START;

            wm.addView(root, lp);
            rootView = root;
            android.util.Log.i("FengxueA11y", "shield shown " + pkg);
            showingPkg = pkg;

            // 兜底：30 秒没人操作就自己收起并回桌面，避免把用户锁在自家遮罩里
            final int seq = ++showSeq;
            UI.postDelayed(new Runnable() {
                @Override
                public void run() {
                    // 只在「还是这一张遮罩」时才收起，避免上一张的定时器误杀新遮罩
                    if (rootView == null || seq != showSeq) return;
                    hide();
                    if (onDismiss != null) onDismiss.run();
                }
            }, 30000);
        } catch (Throwable t) {
            LogStore.add(ctx, "防护", "遮罩显示失败：" + t, 1);
            hide();
        }
    }

    public static void hide() {
        if (rootView != null) android.util.Log.i("FengxueA11y", "shield hide " + showingPkg);
        View v = rootView;
        rootView = null;
        showingPkg = null;
        if (v == null || wm == null) return;
        try {
            wm.removeViewImmediate(v);
        } catch (Throwable ignored) {
        }
    }

    private static int dp(Context c, int v) {
        return (int) (v * c.getResources().getDisplayMetrics().density + 0.5f);
    }
}