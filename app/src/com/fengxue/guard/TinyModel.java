package com.fengxue.guard;

import android.content.Context;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * 超小行为裁决模型：24 → 16(tanh) → 3(softmax)，451 个参数，纯 Java 前向推理。
 * 权重在 assets/tiny_model.txt，由 tools/train_tiny.py 训练导出。
 * 单次推理约 700 次乘加，手机上耗时远小于 1ms。
 */
public final class TinyModel {

    public static final int N_IN = 24;
    public static final int N_HID = 16;
    public static final int N_OUT = 3;

    public static final int SAFE = 0;
    public static final int SUSPICIOUS = 1;
    public static final int MALICIOUS = 2;

    /** 24 个输入特征的名字，顺序必须与 train_tiny.py 的 FEATS 一致 */
    public static final String[] FEAT_NAMES = {
            "删除速率", "删除突发度", "删除占比", "删媒体文件", "删文档", "删隐藏/缓存",
            "创建速率", "重命名速率", "多目录并发", "目录敏感度",
            "前台是相册", "前台是文件管理器", "应用评分", "应用硬证", "工具类应用",
            "可达exec链", "新安装", "后台运行", "熄屏",
            "无触摸", "夜间", "有存储权限", "系统应用", "动Android/data"
    };

    private static float[] W1;   // N_IN * N_HID，行主序：W1[hid][in]
    private static float[] B1;   // N_HID
    private static float[] W2;   // N_HID * N_OUT：W2[out][hid]
    private static float[] B2;   // N_OUT
    private static boolean loaded = false;
    private static String loadNote = "未加载";

    private TinyModel() {
    }

    public static synchronized boolean load(Context c) {
        if (loaded) return true;
        try {
            InputStream is = c.getAssets().open("tiny_model.txt");
            BufferedReader br = new BufferedReader(new InputStreamReader(is, "UTF-8"));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null) sb.append(line).append(' ');
            br.close();
            return loadFromText(sb.toString());
        } catch (Throwable t) {
            loadNote = "加载失败：" + t;
            return false;
        }
    }

    /** 直接吃权重文本，供离线单测使用 */
    public static synchronized boolean loadFromText(String text) {
        try {
            String[] tok = text.trim().split("\\s+");
            int p = 0;
            int nIn = Integer.parseInt(tok[p++]);
            int nHid = Integer.parseInt(tok[p++]);
            if (nIn != N_IN || nHid != N_HID) {
                loadNote = "权重维度不匹配：" + nIn + "x" + nHid;
                return false;
            }
            W1 = new float[N_IN * N_HID];
            for (int i = 0; i < W1.length; i++) W1[i] = Float.parseFloat(tok[p++]);
            B1 = new float[N_HID];
            for (int i = 0; i < B1.length; i++) B1[i] = Float.parseFloat(tok[p++]);
            W2 = new float[N_HID * N_OUT];
            for (int i = 0; i < W2.length; i++) W2[i] = Float.parseFloat(tok[p++]);
            B2 = new float[N_OUT];
            for (int i = 0; i < B2.length; i++) B2[i] = Float.parseFloat(tok[p++]);
            loaded = true;
            loadNote = "已加载 " + (W1.length + B1.length + W2.length + B2.length) + " 个参数";
            return true;
        } catch (Throwable t) {
            loadNote = "加载失败：" + t;
            return false;
        }
    }

    public static boolean isLoaded() {
        return loaded;
    }

    public static String note() {
        return loadNote;
    }

    /** 参数总量，用于界面展示 */
    public static int paramCount() {
        return N_IN * N_HID + N_HID + N_HID * N_OUT + N_OUT;
    }

    /** 前向推理，返回三类概率 */
    public static float[] infer(float[] x) {
        if (!loaded || x == null || x.length != N_IN) return new float[]{0, 0, 0};
        float[] h = new float[N_HID];
        for (int j = 0; j < N_HID; j++) {
            float s = B1[j];
            int base = j * N_IN;
            for (int i = 0; i < N_IN; i++) {
                if (x[i] != 0f) s += W1[base + i] * x[i];
            }
            h[j] = (float) Math.tanh(s);
        }
        float[] o = new float[N_OUT];
        float max = -1e9f;
        for (int k = 0; k < N_OUT; k++) {
            float s = B2[k];
            int base = k * N_HID;
            for (int j = 0; j < N_HID; j++) s += W2[base + j] * h[j];
            o[k] = s;
            if (s > max) max = s;
        }
        float sum = 0f;
        for (int k = 0; k < N_OUT; k++) {
            o[k] = (float) Math.exp(o[k] - max);
            sum += o[k];
        }
        for (int k = 0; k < N_OUT; k++) o[k] /= sum;
        return o;
    }

    public static final class Contrib {
        public String name;
        public float value;
        public float weight;
    }

    /**
     * 解释：哪些输入对"恶意"这一路贡献最大。
     * 用 |W2[恶意][hid]| 加权的第一层权重近似，够用且完全可解释。
     */
    public static List<Contrib> explain(float[] x, int topK) {
        List<Contrib> list = new ArrayList<Contrib>();
        if (!loaded || x == null) return list;
        // 恶意输出对每个隐层单元的权重绝对值
        float[] g = new float[N_HID];
        for (int j = 0; j < N_HID; j++) {
            g[j] = Math.abs(W2[MALICIOUS * N_HID + j]);
        }
        for (int i = 0; i < N_IN; i++) {
            if (x[i] == 0f) continue;
            float w = 0f;
            for (int j = 0; j < N_HID; j++) {
                w += Math.abs(W1[j * N_IN + i]) * g[j];
            }
            Contrib c = new Contrib();
            c.name = FEAT_NAMES[i];
            c.value = x[i];
            c.weight = w * x[i];
            list.add(c);
        }
        Collections.sort(list, new Comparator<Contrib>() {
            @Override
            public int compare(Contrib a, Contrib b) {
                return Float.compare(b.weight, a.weight);
            }
        });
        if (list.size() > topK) return new ArrayList<Contrib>(list.subList(0, topK));
        return list;
    }

    public static String label(int cls) {
        if (cls == MALICIOUS) return "恶意";
        if (cls == SUSPICIOUS) return "可疑";
        return "正常";
    }
}