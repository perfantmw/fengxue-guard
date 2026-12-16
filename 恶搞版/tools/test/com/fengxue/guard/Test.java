package com.fengxue.guard;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.List;

/** 离线自测：不开 Android 也能验证规则引擎、门控计分与 DEX 结构解析 */
public class Test {

    private static int pass = 0;
    private static int fail = 0;

    public static void main(String[] a) throws Exception {
        testDomain();
        testVerdict();
        testTool();
        testDex();
        BaselineTest.run();
        TinyModelTest.run();
        System.out.println();
        System.out.println("结果：通过 " + pass + " 项，失败 " + fail + " 项");
        if (fail > 0) System.exit(1);
    }

    private static void testDomain() throws Exception {
        DomainRules r = DomainRules.empty();
        DomainRules.readFrom(new BufferedReader(new InputStreamReader(
                new FileInputStream("app/assets/domains_block.txt"), "UTF-8")), r.blockSet());
        DomainRules.readFrom(new BufferedReader(new InputStreamReader(
                new FileInputStream("app/assets/domains_allow.txt"), "UTF-8")), r.allowSet());
        System.out.println("[域名规则] 拦截 " + r.blockCount() + " 条 / 白名单 " + r.allowCount() + " 条");

        check("精确命中", r.isBlocked("doubleclick.net"));
        check("子域名命中", r.isBlocked("ad.doubleclick.net"));
        check("多级子域名命中", r.isBlocked("x.y.z.google-analytics.com"));
        check("大小写不敏感", r.isBlocked("ADS.DoubleClick.NET"));
        check("末尾点归一化", r.isBlocked("doubleclick.net."));
        check("未收录域名放行", !r.isBlocked("www.baidu.com"));
        check("白名单优先", !r.isBlocked("tenpay.com"));
        check("IP 直连不做域名匹配", !r.isBlocked("8.8.8.8"));
    }

    private static void testVerdict() {
        // 只有能力型特征 → 封顶 35
        Rules.Verdict v1 = Rules.verdict(16, 0, true);
        check("工具类无硬证 → 低分", v1.score <= 9);
        check("工具类无硬证 → 标签为工具/安全", "工具".equals(v1.level) || "安全".equals(v1.level));

        Rules.Verdict v2 = Rules.verdict(80, 0, false);
        check("能力堆满但无硬证 → 封顶 35", v2.score == 35);
        check("能力堆满但无硬证 → 最高只到注意", "注意".equals(v2.level));

        // 有硬证才升级
        Rules.Verdict v3 = Rules.verdict(20, 26, false);
        check("单项硬证 → 达到可疑", v3.score >= 50);
        Rules.Verdict v4 = Rules.verdict(30, 60, false);
        check("多项硬证 → 木马", "木马".equals(v4.level));
        check("分数不超 100", v4.score <= 100);

        // 无联网权限：无法回传，封顶 55
        Rules.Verdict v6 = Rules.verdict(40, 70, false, false);
        check("无联网 → 最高 55（不判木马）", v6.score <= 55 && !"木马".equals(v6.level));

        // 典型木马画像：读短信 + 联网 + 无障碍
        Rules.Verdict v5 = Rules.verdict(25, 26 + 18, false);
        check("短信木马画像 → 高危及以上", v5.score >= 55);
    }

    private static void testTool() {
        check("MT管理器识别为工具", Rules.isKnownTool("bin.mt.plus", "MT管理器"));
        check("Termux 识别为工具", Rules.isKnownTool("com.termux", "Termux"));
        check("Via 识别为工具", Rules.isKnownTool("mark.via", "Via"));
        check("Magisk 识别为工具", Rules.isKnownTool("com.topjohnwu.magisk", "Magisk"));
        check("普通应用不误判为工具", !Rules.isKnownTool("com.tencent.mm", "微信"));
    }

    private static void testDex() {
        String[] apks = new String[]{
                "E:\\_apk_inspect\\payload\\hd.apk",
                "E:\\_apk_inspect\\payload\\cj.apk",
                "dist\\风雪防护-v1.0.0.apk"
        };
        for (String p : apks) {
            File f = new File(p);
            if (!f.exists()) continue;
            DexScan.Result r = DexScan.scan(f);
            List<Rules.Hit> soft = new ArrayList<Rules.Hit>();
            for (Rules.Token t : Rules.TOKENS) {
                if (DexScan.hit(t, r)) soft.add(new Rules.Hit(t.weight, t.label));
            }
            // 假设权限齐备的最坏情况，看看硬证是否成立
            int hard = 0;
            if (r.implAccessibility) hard += 26;
            if (r.implDeviceAdmin) hard += 22;
            if (r.implNotifyListener) hard += 20;
            if (r.callSmsSend) hard += 24;
            if (r.callSmsRead) hard += 18;
            if (r.hasXposed || r.hasFrida) hard += 26;
            int softSum = Rules.score(soft);
            Rules.Verdict v = Rules.verdict(softSum, hard, false);
            System.out.println("[DEX] " + f.getName() + " dex=" + r.dexCount + " 方法=" + r.methodCount
                    + " 软分=" + softSum + " 硬证=" + hard + " → " + v.level + " " + v.score);
            System.out.println("       无障碍实现=" + r.implAccessibility + " 设备管理器=" + r.implDeviceAdmin
                    + " 通知监听=" + r.implNotifyListener + " 发短信=" + r.callSmsSend
                    + " 读短信=" + r.callSmsRead + " xposed=" + r.hasXposed + " frida=" + r.hasFrida
                    + " 内存dex=" + r.useInMemoryDex + " assets藏dex=" + r.dexInAssets);
            check("能解析出方法表 " + f.getName(), r.methodCount > 100);
        }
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