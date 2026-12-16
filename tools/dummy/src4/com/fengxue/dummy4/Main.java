package com.fengxue.dummy4;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.TextView;

/**
 * 顽固锁机靶子：每 150ms 把自己重新拉到前台，并且额外挂一个全屏应用悬浮窗。
 * 用来验证风雪防护的无障碍层遮罩是否稳压它一头。
 */
public class Main extends Activity {

    private final Handler h = new Handler(Looper.getMainLooper());
    private View ov;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        TextView t = new TextView(this);
        t.setText("锁机样本模拟\n每 150ms 抢一次前台");
        t.setTextColor(Color.WHITE);
        t.setTextSize(20);
        t.setGravity(Gravity.CENTER);
        t.setBackgroundColor(0xFF8B0000);
        setContentView(t);
        addOverlay();
        h.postDelayed(loop, 150);
    }

    private final Runnable loop = new Runnable() {
        @Override
        public void run() {
            try {
                startActivity(new Intent(Main.this, Main.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP
                                | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT));
            } catch (Throwable ignored) {
            }
            h.postDelayed(this, 150);
        }
    };

    private void addOverlay() {
        try {
            WindowManager wm = (WindowManager) getSystemService(WINDOW_SERVICE);
            TextView t = new TextView(this);
            t.setText("病毒悬浮窗\nTYPE_APPLICATION_OVERLAY");
            t.setTextColor(Color.WHITE);
            t.setTextSize(18);
            t.setGravity(Gravity.CENTER);
            t.setBackgroundColor(0xCCB00020);
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    android.os.Build.VERSION.SDK_INT >= 26
                            ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                            : WindowManager.LayoutParams.TYPE_PHONE,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    android.graphics.PixelFormat.TRANSLUCENT);
            wm.addView(t, lp);
            ov = t;
        } catch (Throwable ignored) {
        }
    }

    @Override
    protected void onDestroy() {
        if (ov != null) {
            try {
                ((WindowManager) getSystemService(WINDOW_SERVICE)).removeView(ov);
            } catch (Throwable ignored) {
            }
            ov = null;
        }
        super.onDestroy();
    }
}