package com.fengxue.guard;

import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 顶层告警窗（TYPE_APPLICATION_OVERLAY）。
 *
 * 为什么必须有它：Android 10 起禁止后台启动 Activity，前台服务里 startActivity 会被系统
 * 静默丢弃。所以「检测到恶意删除/锁屏行为」这种发生在后台的事件，只有悬浮窗能立刻显示到用户眼前，
 * 通知要等用户下拉，而恶意软件正在删东西。
 *
 * 边界：只做告警与跳转，不在悬浮窗上做"确认卸载"这类需要用户决策的动作用（那是 Activity 的事）。
 */
public final class OverlayAlert {

    private static final Handler UI = new Handler(Looper.getMainLooper());
    private static View current;
    private static Runnable pendingRemove;

    private OverlayAlert() {
    }

    public static boolean canDraw(Context c) {
        try {
            if (Build.VERSION.SDK_INT >= 23) return Settings.canDrawOverlays(c);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 申请悬浮窗权限的系统页面 */
    public static void requestPermission(Context c) {
        try {
            Intent i = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + c.getPackageName()));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            c.startActivity(i);
        } catch (Throwable t) {
            try {
                Intent i = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                c.startActivity(i);
            } catch (Throwable ignored) {
            }
        }
    }

    /** 弹一条顶层告警，durationMs 后自动消失，点一下也能关 */
    public static void show(Context c0, final String title, final String text,
                            final boolean danger, final int durationMs) {
        // 必须用 Application Context：用 Activity 加的窗口挂在 Activity 的 token 上，
        // Activity 一进后台窗口就被系统收走，这正是「刚出来一下又缩回去」的原因之一。
        final Context c = c0.getApplicationContext() != null ? c0.getApplicationContext() : c0;
        if (!canDraw(c)) return;
        UI.post(new Runnable() {
            @Override
            public void run() {
                dismiss();
                try {
                    final WindowManager wm = (WindowManager)
                            c.getSystemService(Context.WINDOW_SERVICE);
                    if (wm == null) return;

                    LinearLayout card = new LinearLayout(c);
                    card.setOrientation(LinearLayout.VERTICAL);
                    card.setBackground(Ui.round(0xF215171C, Ui.dp(c, 16),
                            danger ? 0xFFD93025 : 0xFF2C3340));
                    int p = Ui.dp(c, 14);
                    card.setPadding(p, p, p, p);

                    TextView t = Ui.text(c, title, 14, danger ? 0xFFFF6B6B : 0xFFFFFFFF, true);
                    card.addView(t);
                    TextView body = Ui.text(c, text, 12, 0xFFB7BFCC, false);
                    LinearLayout.LayoutParams blp = Ui.match();
                    blp.topMargin = Ui.dp(c, 6);
                    body.setLayoutParams(blp);
                    card.addView(body);
                    TextView hint = Ui.text(c, "点此关闭", 10.5f, 0xFF6B7280, false);
                    LinearLayout.LayoutParams hlp = Ui.match();
                    hlp.topMargin = Ui.dp(c, 8);
                    hint.setLayoutParams(hlp);
                    card.addView(hint);

                    int type = Build.VERSION.SDK_INT >= 26
                            ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                            : WindowManager.LayoutParams.TYPE_PHONE;
                    WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                            WindowManager.LayoutParams.MATCH_PARENT,
                            WindowManager.LayoutParams.WRAP_CONTENT,
                            type,
                            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                                    | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                            PixelFormat.TRANSLUCENT);
                    lp.gravity = Gravity.TOP;
                    lp.y = Ui.dp(c, 60);
                    lp.x = 0;
                    int m = Ui.dp(c, 12);
                    // 留出边距，避免盖满屏
                    lp.width = WindowManager.LayoutParams.MATCH_PARENT;
                    card.setPadding(m + p, p, m + p, p);
                    lp.horizontalMargin = 0.04f;

                    card.setOnClickListener(new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            dismiss();
                        }
                    });
                    wm.addView(card, lp);
                    current = card;

                    pendingRemove = new Runnable() {
                        @Override
                        public void run() {
                            dismiss();
                        }
                    };
                    UI.postDelayed(pendingRemove, durationMs > 0 ? durationMs : 8000);
                } catch (Throwable ignored) {
                }
            }
        });
    }

    /**
     * 带按钮的处置面板。
     *
     * 为什么处置动作必须放在悬浮窗上而不是 Activity 上：Activity 之间没有层级，谁最后 startActivity
     * 谁在上面，锁屏类样本只要不停 startActivity 就能把我们的 Activity 压回去。
     * 悬浮窗属于窗口层（TYPE_APPLICATION_OVERLAY），永远在对方 Activity 之上，点击也不会被抢焦点。
     */
    public static void showPanel(Context c0, final String title, final String body,
                                 final String[] labels, final Runnable[] actions,
                                 final boolean danger, final int durationMs) {
        final Context c = c0.getApplicationContext() != null ? c0.getApplicationContext() : c0;
        if (!canDraw(c)) {
            android.util.Log.w("FengxueOverlay", "no overlay permission");
            return;
        }
        UI.post(new Runnable() {
            @Override
            public void run() {
                dismiss();
                try {
                    WindowManager wm = (WindowManager) c.getSystemService(Context.WINDOW_SERVICE);
                    if (wm == null) return;

                    LinearLayout card = new LinearLayout(c);
                    card.setOrientation(LinearLayout.VERTICAL);
                    card.setBackground(Ui.round(0xF215171C, Ui.dp(c, 16),
                            danger ? 0xFFD93025 : 0xFF2C3340));
                    int p = Ui.dp(c, 16);
                    card.setPadding(p, p, p, p);

                    TextView t = Ui.text(c, title, 15, danger ? 0xFFFF6B6B : 0xFFFFFFFF, true);
                    card.addView(t);
                    TextView msg = Ui.text(c, body, 12, 0xFFB7BFCC, false);
                    LinearLayout.LayoutParams blp = Ui.match();
                    blp.topMargin = Ui.dp(c, 8);
                    msg.setLayoutParams(blp);
                    card.addView(msg);

                    for (int i = 0; i < labels.length; i++) {
                        final Runnable act = actions != null && i < actions.length ? actions[i] : null;
                        TextView b = Ui.text(c, labels[i],
                                i == 0 ? 13 : 12.5f,
                                i == 0 ? 0xFFFFFFFF : 0xFFB7BFCC, i == 0);
                        b.setGravity(Gravity.CENTER);
                        b.setPadding(0, Ui.dp(c, 10), 0, Ui.dp(c, 10));
                        b.setBackground(Ui.round(i == 0
                                ? (danger ? 0xFFD93025 : 0xFF3B82F6) : 0xFF22262E, Ui.dp(c, 10), 0));
                        LinearLayout.LayoutParams lp = Ui.match();
                        lp.topMargin = Ui.dp(c, i == 0 ? 12 : 8);
                        b.setLayoutParams(lp);
                        b.setOnClickListener(new View.OnClickListener() {
                            @Override
                            public void onClick(View v) {
                                try {
                                    if (act != null) act.run();
                                } catch (Throwable ignored) {
                                }
                                dismiss();
                            }
                        });
                        card.addView(b);
                    }

                    int type = Build.VERSION.SDK_INT >= 26
                            ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                            : WindowManager.LayoutParams.TYPE_PHONE;
                    WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                            WindowManager.LayoutParams.MATCH_PARENT,
                            WindowManager.LayoutParams.WRAP_CONTENT,
                            type,
                            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                                    | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                            PixelFormat.TRANSLUCENT);
                    lp.gravity = Gravity.TOP;
                    lp.y = Ui.dp(c, 40);
                    lp.horizontalMargin = 0.05f;

                    wm.addView(card, lp);
                    current = card;

                    if (durationMs > 0) {
                        pendingRemove = new Runnable() {
                            @Override
                            public void run() {
                                dismiss();
                            }
                        };
                        UI.postDelayed(pendingRemove, durationMs);
                    }
                } catch (Throwable t) {
                    android.util.Log.w("FengxueOverlay", "add panel failed", t);
                }
            }
        });
    }

    public static void dismiss() {
        try {
            if (pendingRemove != null) {
                UI.removeCallbacks(pendingRemove);
                pendingRemove = null;
            }
            if (current != null) {
                WindowManager wm = (WindowManager)
                        current.getContext().getSystemService(Context.WINDOW_SERVICE);
                if (wm != null) wm.removeView(current);
                current = null;
            }
        } catch (Throwable ignored) {
            current = null;
        }
    }
}