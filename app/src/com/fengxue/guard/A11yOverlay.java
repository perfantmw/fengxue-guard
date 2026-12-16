package com.fengxue.guard;

import android.accessibilityservice.AccessibilityService;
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
 * 顶到最上面的处置面板。
 *
 * 关键点：普通应用能加的悬浮窗是 TYPE_APPLICATION_OVERLAY，同类型之间谁后加谁在上面，
 * 所以和锁机样本抢 z 序永远五五开。无障碍服务可以加 TYPE_ACCESSIBILITY_OVERLAY，
 * 这一层在系统里排在应用悬浮窗之上——样本再怎么 startActivity、再怎么加自己的悬浮窗，
 * 也只能待在这层下面。
 *
 * 面板给用户三个选择：
 *   1. 删掉这个软件并回桌面
 *   2. 只结束它的进程，软件留着
 *   3. 什么都不做，收起面板（误触发时唯一该能走的路 —— 没有出口的面板等于第二个锁机界面）
 */
public class A11yOverlay {

    private static final Handler UI = new Handler(Looper.getMainLooper());
    private static WindowManager wm;
    private static View rootView;
    private static String showingPkg;
    private static boolean usedA11yType;
    private static int showSeq;

    public static boolean isShowing() {
        return rootView != null;
    }

    /** 这一层是不是真正的无障碍层（true 表示压得住应用的悬浮窗） */
    public static boolean isTopLayer() {
        return rootView != null && usedA11yType;
    }

    public static String showingPackage() {
        return showingPkg;
    }

    public static boolean show(final AccessibilityService svc, final String pkg,
                               final Runnable onUninstall, final Runnable onKill) {
        if (rootView != null) return true;
        try {
            wm = (WindowManager) svc.getSystemService(Context.WINDOW_SERVICE);
            if (wm == null) return false;

            boolean a11y = Build.VERSION.SDK_INT >= 22;
            int type = a11y ? WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
                    : WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY;

            FrameLayout root = new FrameLayout(svc);
            root.setBackgroundColor(0xF2000000);

            LinearLayout card = new LinearLayout(svc);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setGravity(Gravity.CENTER_HORIZONTAL);
            card.setPadding(dp(svc, 22), dp(svc, 26), dp(svc, 22), dp(svc, 22));
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(0xFF141A26);
            bg.setCornerRadius(dp(svc, 20));
            bg.setStroke(dp(svc, 1), 0xFF2C3A52);
            card.setBackground(bg);

            TextView title = new TextView(svc);
            title.setText("风雪防护已压住锁机界面");
            title.setTextColor(Color.WHITE);
            title.setTextSize(21);
            title.setTypeface(Typeface.DEFAULT_BOLD);
            title.setGravity(Gravity.CENTER);
            card.addView(title);

            // 只读缓存：这层面板是压在抢屏界面上的，主线程里绝不能去跑 su 探测
            boolean canKill = Shell.statusFast(svc).canKill();
            boolean white = Engine.Whitelist.load(svc).contains(pkg);
            TextView body = new TextView(svc);
            body.setText("「" + pkg + "」正在反复抢占屏幕，\n"
                    + "这层窗口在系统里排在它自己的悬浮窗之上，它顶不掉。\n\n"
                    + (white ? "⚠ 它在你的白名单里，所以自动处置不会碰它（你现在手动点仍然照做）。\n\n" : "")
                    + "怎么处理，你选一个：\n"
                    + "· 删除：有 shell 直接卸载并回桌面，没 shell 就打开系统卸载界面\n"
                    + "· 结束进程：杀完继续盯着，它回来一次杀一次（要不要在系统里彻底禁用，我不替你做）\n"
                    + "· 收起面板：什么都不做，把面板退掉（误触了就点这个，或点面板外的空白）"
                    + (canKill ? "（已连上 shell 通道：删除和结束进程都能直接做到）"
                    : "（没连 Shizuku / root：删除要你在系统界面点一下，结束进程只能压回后台）"));
            body.setTextColor(0xFFB9C6DA);
            body.setTextSize(14);
            body.setLineSpacing(dp(svc, 5), 1f);
            body.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            blp.topMargin = dp(svc, 14);
            card.addView(body, blp);

            Button del = new Button(svc);
            del.setText("删除这个软件，回桌面");
            del.setAllCaps(false);
            del.setTextColor(Color.WHITE);
            del.setTextSize(16);
            GradientDrawable delBg = new GradientDrawable();
            delBg.setColor(0xFFB91C1C);
            delBg.setCornerRadius(dp(svc, 12));
            del.setBackground(delBg);
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(svc, 54));
            dlp.topMargin = dp(svc, 20);
            card.addView(del, dlp);

            Button kill = new Button(svc);
            kill.setText("只结束它的进程");
            kill.setAllCaps(false);
            kill.setTextColor(Color.WHITE);
            kill.setTextSize(16);
            GradientDrawable killBg = new GradientDrawable();
            killBg.setColor(0xFF374151);
            killBg.setCornerRadius(dp(svc, 12));
            kill.setBackground(killBg);
            LinearLayout.LayoutParams klp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(svc, 54));
            klp.topMargin = dp(svc, 10);
            card.addView(kill, klp);

            Button cancel = new Button(svc);
            cancel.setText("先不动它，收起面板");
            cancel.setAllCaps(false);
            cancel.setTextColor(0xFFB9C6DA);
            cancel.setTextSize(15);
            GradientDrawable cbg = new GradientDrawable();
            cbg.setColor(0x00000000);
            cbg.setCornerRadius(dp(svc, 12));
            cbg.setStroke(dp(svc, 1), 0xFF44506A);
            cancel.setBackground(cbg);
            LinearLayout.LayoutParams clp2 = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(svc, 48));
            clp2.topMargin = dp(svc, 10);
            card.addView(cancel, clp2);

            FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT);
            clp.gravity = Gravity.CENTER;
            clp.leftMargin = dp(svc, 18);
            clp.rightMargin = dp(svc, 18);
            root.addView(card, clp);

            final long[] delTap = {0L};
            del.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    // 卸载不可逆，而且这条路径有 shell 时是 pm uninstall、不会有系统再问一次。
                    // 不弹 Dialog（会被抢屏顶掉），改成按钮自己二次确认：3 秒内再点一下才真删。
                    long now = System.currentTimeMillis();
                    if (now - delTap[0] > 3000L) {
                        delTap[0] = now;
                        del.setText("真的要删？3 秒内再点一下");
                        return;
                    }
                    hide();
                    if (onUninstall != null) onUninstall.run();
                }
            });
            kill.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    hide();
                    if (onKill != null) onKill.run();
                }
            });
            cancel.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    android.util.Log.i("FengxueA11y", "a11y overlay cancel " + showingPkg);
                    hide();
                }
            });
            // 点面板外的暗色空白也能退出：这层是全屏 FLAG_NOT_FOCUSABLE，没有返回键可用
            root.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    android.util.Log.i("FengxueA11y", "a11y overlay dismiss by tap-outside");
                    hide();
                }
            });

            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    type,
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
                    android.graphics.PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.TOP | Gravity.START;

            wm.addView(root, lp);
            rootView = root;
            showingPkg = pkg;
            usedA11yType = a11y;
            android.util.Log.i("FengxueA11y", "a11y overlay shown " + pkg + " type=" + type);

            final int seq = ++showSeq;
            UI.postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (rootView == null || seq != showSeq) return;
                    hide();
                }
            }, 60000);
            return true;
        } catch (Throwable t) {
            android.util.Log.w("FengxueA11y", "a11y overlay failed: " + t);
            hide();
            return false;
        }
    }

    public static void hide() {
        if (rootView != null) android.util.Log.i("FengxueA11y", "a11y overlay hide " + showingPkg);
        View v = rootView;
        rootView = null;
        showingPkg = null;
        usedA11yType = false;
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