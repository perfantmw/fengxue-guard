package com.fengxue.guard;

import android.content.Context;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.Build;
import android.os.VibrationEffect;
import android.os.Vibrator;

/**
 * 摇一摇检测（v1.3 重写）。
 *
 * 老版本用"原始三轴合量 / 9.8 是否超过 2.6g"，问题在于手机静止时合量就是 1g，
 * 轻轻摇的峰值常常只有 1.5~2.2g，直接被阈值吃掉 —— 表现就是"怎么摇都没反应"。
 *
 * 现在改成线性加速度法：
 *   1. 低通滤波估出重力分量 g（alpha=0.85），真实运动加速度 = 原始值 - g
 *   2. 取运动加速度的模，超过阈值的瞬间算一次"冲击"，100ms 内不重复计数
 *   3. 700ms 窗口内累计 3 次冲击 → 触发，触发后 2.5 秒冷却
 *
 * 阈值（m/s²，运动加速度）：低 4.5 / 中 2.5 / 高 1.6。
 * 参考：走路颠簸约 0.5~1，轻摇手机约 3~6，用力摇 8 以上。
 */
public class ShakeDetector implements SensorEventListener {

    public interface Listener {
        void onShake();
    }

    /** 实时读数回调，给界面画仪表用（在传感器线程回调，需自行 post 到主线程） */
    public interface Meter {
        void onSample(float peak, int hits, float threshold);
    }

    private static final int WINDOW_MS = 700;
    private static final int NEEDED_HITS = 3;
    private static final int REFRACTORY_MS = 100;
    private static final long COOLDOWN_MS = 2500L;
    private static final float ALPHA = 0.85f;

    private final Listener listener;
    private volatile float threshold;
    private final float[] gravity = new float[3];

    private long lastHit = 0;
    private int hits = 0;
    private long lastTrigger = 0;
    private float peak = 0;

    private SensorManager sm;
    private Sensor sensor;
    private boolean registered = false;

    private static volatile Meter meter;

    public static void setMeter(Meter m) {
        meter = m;
    }

    public ShakeDetector(Context c, Listener l) {
        this.listener = l;
        this.threshold = loadThreshold(c);
    }

    public static float loadThreshold(Context c) {
        android.content.SharedPreferences sp = c.getSharedPreferences("fengxue", Context.MODE_PRIVATE);
        // v2.5.7：优先用用户自己拖出来的阈值（1.0~8.0 m/s²，步进 0.1）
        float custom = sp.getFloat("shake_threshold", -1f);
        if (custom >= 0.8f) return custom;
        int level = sp.getInt("shake_level", 1);
        return thresholdFor(level);
    }

    /** 阈值改了以后让已经在跑的检测器立刻换新值，不用等进程重启 */
    public void reloadThreshold(Context c) {
        threshold = loadThreshold(c);
        hits = 0;
        lastHit = 0;
    }

    /** 一处改了阈值，所有在跑的检测器（本页 / 无障碍 / 后台服务）一起换 */
    public static void reloadAll(Context c) {
        try {
            GuardAccessibilityService.reloadShakeThreshold(c);
        } catch (Throwable ignored) {
        }
        try {
            ShakeService.reloadThreshold(c);
        } catch (Throwable ignored) {
        }
    }

    public static void saveThreshold(Context c, float th) {
        if (th < 1.0f) th = 1.0f;
        if (th > 8.0f) th = 8.0f;
        c.getSharedPreferences("fengxue", Context.MODE_PRIVATE).edit()
                .putFloat("shake_threshold", th).apply();
    }

    /** 阈值的中文档位描述，给界面用 */
    public static String levelName(float th) {
        if (th <= 1.4f) return "极灵敏（手指轻碰都会触发）";
        if (th <= 2.0f) return "很灵敏（轻轻晃一下）";
        if (th <= 3.0f) return "标准（正常摇两下）";
        if (th <= 4.5f) return "稳重（得认真摇，走路不误触）";
        if (th <= 6.0f) return "迟钝（要用力甩）";
        return "很迟钝（几乎得砸手机，防误触用）";
    }

    public static float thresholdFor(int level) {
        if (level <= 0) return 4.5f;
        if (level >= 2) return 1.6f;
        return 2.5f;
    }

    public static boolean hasSensor(Context c) {
        SensorManager m = (SensorManager) c.getSystemService(Context.SENSOR_SERVICE);
        return m != null && m.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) != null;
    }

    public void start(Context c) {
        if (registered) return;
        sm = (SensorManager) c.getSystemService(Context.SENSOR_SERVICE);
        if (sm == null) return;
        sensor = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
        if (sensor == null) return;
        registered = sm.registerListener(this, sensor, SensorManager.SENSOR_DELAY_GAME);
    }

    public void stop() {
        if (sm != null && registered) {
            sm.unregisterListener(this);
            registered = false;
        }
    }

    @Override
    public void onSensorChanged(SensorEvent e) {
        if (e == null || e.values == null || e.values.length < 3) return;
        float vx = e.values[0], vy = e.values[1], vz = e.values[2];

        if (!gravityInit) {
            gravity[0] = vx;
            gravity[1] = vy;
            gravity[2] = vz;
            gravityInit = true;
        } else {
            gravity[0] = ALPHA * gravity[0] + (1 - ALPHA) * vx;
            gravity[1] = ALPHA * gravity[1] + (1 - ALPHA) * vy;
            gravity[2] = ALPHA * gravity[2] + (1 - ALPHA) * vz;
        }

        float lx = vx - gravity[0], ly = vy - gravity[1], lz = vz - gravity[2];
        float lin = (float) Math.sqrt(lx * lx + ly * ly + lz * lz);
        if (lin > peak) peak = lin;

        long now = System.currentTimeMillis();
        boolean hit = false;
        if (lin >= threshold && now - lastHit >= REFRACTORY_MS) {
            if (now - lastHit > WINDOW_MS) hits = 0;
            lastHit = now;
            hits++;
            hit = true;
            if (hits >= NEEDED_HITS && now - lastTrigger > COOLDOWN_MS) {
                hits = 0;
                lastTrigger = now;
                if (listener != null) listener.onShake();
            }
        }

        Meter m = meter;
        if (m != null && (hit || lin > threshold * 0.35f)) {
            m.onSample(peak, hits, threshold);
        }
        if (now - lastReport > 400) {          // 静止时也给个心跳，证明传感器在跑
            lastReport = now;
            peak = lin;
            if (m != null) m.onSample(lin, hits, threshold);
        }
    }

    private boolean gravityInit = false;
    private long lastReport = 0;

    @Override
    public void onAccuracyChanged(Sensor s, int accuracy) {
    }

    public static void buzz(Context c) {
        try {
            Vibrator v = (Vibrator) c.getSystemService(Context.VIBRATOR_SERVICE);
            if (v == null || !v.hasVibrator()) return;
            if (Build.VERSION.SDK_INT >= 26) {
                v.vibrate(VibrationEffect.createOneShot(220, VibrationEffect.DEFAULT_AMPLITUDE));
            } else {
                v.vibrate(220);
            }
        } catch (Throwable ignored) {
        }
    }

    public static void buzzPattern(Context c) {
        try {
            Vibrator v = (Vibrator) c.getSystemService(Context.VIBRATOR_SERVICE);
            if (v == null || !v.hasVibrator()) return;
            long[] p = new long[]{0, 120, 80, 120, 80, 260};
            if (Build.VERSION.SDK_INT >= 26) {
                v.vibrate(VibrationEffect.createWaveform(p, -1));
            } else {
                v.vibrate(p, -1);
            }
        } catch (Throwable ignored) {
        }
    }
}
