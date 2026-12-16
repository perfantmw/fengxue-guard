package com.fengxue.guard;

import java.util.List;

/** 基线指纹对比的离线自测（纯逻辑，不碰 Android） */
public final class BaselineTest {

    private static int pass = 0;
    private static int fail = 0;

    public static void run() {
        Baseline.Print old = new Baseline.Print();
        old.pkg = "com.demo.app";
        old.label = "Demo";
        old.versionCode = 10;
        old.sig = "aaaa1111";
        old.apkSize = 1024L * 1024;
        old.acc = false;
        old.adm = false;
        old.perms.add("android.permission.INTERNET");

        Baseline.Print now = new Baseline.Print();
        now.pkg = "com.demo.app";
        now.label = "Demo";
        now.versionCode = 11;
        now.sig = "bbbb2222";
        now.apkSize = 1024L * 1024 * 20;
        now.acc = true;
        now.adm = true;
        now.perms.add("android.permission.INTERNET");
        now.perms.add("android.permission.SEND_SMS");
        now.perms.add("android.permission.READ_CONTACTS");

        List<Baseline.Change> ch = Baseline.diff(old, now);
        String all = Baseline.describe(ch, 99);
        System.out.println("[基线] 变更 " + ch.size() + " 项：" + all);

        check("检出签名变化", all.contains("签名证书变了"));
        check("检出新增短信权限", all.contains("SEND_SMS"));
        check("检出新增联系人权限", all.contains("READ_CONTACTS"));
        check("检出新增无障碍", all.contains("无障碍"));
        check("检出新增设备管理器", all.contains("设备管理器"));
        check("检出体积膨胀", all.contains("体积"));
        check("最高等级为危险", Baseline.maxLevel(ch) == 3);

        Baseline.Print same = new Baseline.Print();
        same.pkg = "com.demo.app";
        same.versionCode = 10;
        same.sig = "aaaa1111";
        same.apkSize = 1024L * 1024;
        same.perms.add("android.permission.INTERNET");
        check("无变化时零告警", Baseline.diff(old, same).isEmpty());

        Baseline.Print back = new Baseline.Print();
        back.pkg = "com.demo.app";
        back.versionCode = 5;
        back.sig = "aaaa1111";
        back.apkSize = 1024L * 1024;
        back.perms.add("android.permission.INTERNET");
        check("检出降版本", Baseline.describe(Baseline.diff(old, back), 9).contains("版本回退"));

        // 序列化往返
        String line = Baseline.toLine(now);
        Baseline.Print parsed = Baseline.parseLine(line);
        check("指纹序列化可还原", parsed != null && parsed.pkg.equals(now.pkg)
                && parsed.perms.size() == now.perms.size() && parsed.acc);

        System.out.println("  基线：通过 " + pass + " 项，失败 " + fail + " 项");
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

    private BaselineTest() {
    }
}