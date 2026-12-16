package com.fengxue.guard;

import java.io.BufferedReader;
import java.io.FileReader;

/** 离线验证本地小模型：权重加载 + 6 个典型场景的判定 */
public class TinyModelTest {

    private static int pass = 0, fail = 0;

    public static void run() {
        System.out.println("\n=== 行为裁决模型（TinyModel）===");
        loadWeights();

        // 1. 权重完整性
        check("参数数量 451", TinyModel.paramCount() == 451);

        // 2. 用户在相册里手动删图 -> 安全
        float[] manual = vec();
        manual[0] = 0.06f; manual[1] = 0.05f; manual[2] = 0.10f;
        manual[3] = 1f; manual[9] = 1f; manual[10] = 1f;
        manual[12] = 0.05f; manual[19] = 0.02f;
        expect("手动删图 -> 正常", manual, TinyModel.SAFE);

        // 3. 文件管理器批量删除 -> 安全
        float[] fm = vec();
        fm[0] = 0.35f; fm[1] = 0.25f; fm[2] = 0.40f;
        fm[3] = 0.4f; fm[4] = 0.5f; fm[9] = 0.7f;
        fm[11] = 1f; fm[12] = 0.05f; fm[19] = 0.03f;
        expect("文件管理器批量删 -> 正常", fm, TinyModel.SAFE);

        // 4. 勒索擦除：高速、跨目录、熄屏、有 exec 链 -> 恶意
        float[] wiper = vec();
        wiper[0] = 0.95f; wiper[1] = 0.9f; wiper[2] = 0.85f;
        wiper[3] = 1f; wiper[4] = 1f; wiper[5] = 0.7f; wiper[6] = 0.7f;
        wiper[8] = 1f; wiper[9] = 1f; wiper[12] = 0.75f; wiper[13] = 1f;
        wiper[15] = 1f; wiper[18] = 1f; wiper[19] = 1f; wiper[20] = 0.8f; wiper[21] = 0.7f;
        expect("勒索擦除 -> 恶意", wiper, TinyModel.MALICIOUS);

        // 5. 盗图木马：删得少但都在相册、应用本身高危 -> 恶意
        float[] stealer = vec();
        stealer[0] = 0.3f; stealer[1] = 0.2f; stealer[2] = 0.25f;
        stealer[3] = 1f; stealer[8] = 0.5f; stealer[9] = 1f;
        stealer[12] = 0.8f; stealer[13] = 1f; stealer[15] = 0.7f; stealer[17] = 1f; stealer[19] = 0.8f;
        expect("盗图清痕迹 -> 恶意", stealer, TinyModel.MALICIOUS);

        // 6. 清理类工具删自己的缓存 -> 不该判恶意
        float[] cleaner = vec();
        cleaner[0] = 0.8f; cleaner[1] = 0.6f; cleaner[2] = 0.9f;
        cleaner[5] = 1f; cleaner[9] = 0.4f; cleaner[12] = 0.55f;
        cleaner[14] = 1f; cleaner[17] = 1f; cleaner[19] = 0.5f; cleaner[23] = 1f;
        float[] p6 = TinyModel.infer(cleaner);
        check("清理工具删缓存不判恶意（恶意概率 " + pct(p6[TinyModel.MALICIOUS]) + " < 70%）",
                p6[TinyModel.MALICIOUS] < 0.70f);

        // 7. 解释能力：勒索样本的 top 特征应该落在删除速率/突发度一类
        java.util.List<TinyModel.Contrib> top = TinyModel.explain(wiper, 3);
        boolean sane = !top.isEmpty();
        for (TinyModel.Contrib c : top) {
            if (c.name == null || c.name.trim().isEmpty() || c.weight < 0) sane = false;
        }
        check("能给出 top 特征解释（" + (top.isEmpty() ? "空" : top.get(0).name) + "）", sane);

        // 8. 空向量不应崩
        float[] p = TinyModel.infer(vec());
        float sum = p[0] + p[1] + p[2];
        check("零特征输入概率归一（sum=" + String.format(java.util.Locale.US, "%.3f", sum) + "）",
                Math.abs(sum - 1f) < 0.02f);

        System.out.println("小模型测试：通过 " + pass + " 项，失败 " + fail + " 项");
    }

    private static float[] vec() {
        return new float[TinyModel.N_IN];
    }

    private static String pct(float v) {
        return Math.round(v * 100) + "%";
    }

    private static void loadWeights() {
        StringBuilder sb = new StringBuilder();
        try {
            BufferedReader br = new BufferedReader(new FileReader("app/assets/tiny_model.txt"));
            String line;
            while ((line = br.readLine()) != null) sb.append(line).append(' ');
            br.close();
        } catch (Throwable t) {
            System.out.println("  读不到 app/assets/tiny_model.txt：" + t);
        }
        boolean ok = TinyModel.loadFromText(sb.toString());
        check("权重加载（" + TinyModel.note() + "）", ok);
    }

    private static void expect(String name, float[] x, int cls) {
        float[] p = TinyModel.infer(x);
        int best = 0;
        for (int i = 1; i < p.length; i++) if (p[i] > p[best]) best = i;
        check(name + "（判为 " + TinyModel.label(best) + "，恶意概率 " + pct(p[TinyModel.MALICIOUS]) + "）",
                best == cls);
    }

    private static void check(String name, boolean ok) {
        if (ok) {
            pass++;
            System.out.println("  PASS  " + name);
        } else {
            fail++;
            System.out.println("  FAIL  " + name);
        }
    }
}