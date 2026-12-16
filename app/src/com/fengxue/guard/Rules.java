package com.fengxue.guard;

import java.util.ArrayList;
import java.util.List;

/**
 * 规则库 v2：门控计分。
 *
 * v1 的问题是把「能力型 API」当恶意特征（DexClassLoader、Runtime.exec、可调试标记），
 * 结果 MT管理器、Termux、Magisk 全被打成木马。v2 把证据分两类：
 *
 *   - SOFT（能力）：工具类应用合法可用，单独永远不足以定罪，权重很低
 *   - HARD（控制链路）：必须"声明/调用 + 对应权限"同时成立才算，如
 *     "真的声明了继承 AccessibilityService 的类，并且申请了 BIND_ACCESSIBILITY_SERVICE"
 *
 * 没有 HARD 证据时分数封顶 35，且识别为工具类还会再降权。
 */
public final class Rules {

    /** 能力型特征：单独命中不构成恶意判定 */
    public static final class Token {
        public final String cls;
        public final String method;
        public final int weight;
        public final String label;

        Token(String cls, String method, int weight, String label) {
            this.cls = cls;
            this.method = method;
            this.weight = weight;
            this.label = label;
        }
    }

    public static final class Perm {
        public final String name;
        public final int weight;
        public final String label;

        Perm(String name, int weight, String label) {
            this.name = name;
            this.weight = weight;
            this.label = label;
        }
    }

    public static final class Combo {
        public final String[] need;
        public final int weight;
        public final String label;

        Combo(int weight, String label, String... need) {
            this.need = need;
            this.weight = weight;
            this.label = label;
        }
    }

    /** 结果 */
    public static final class Verdict {
        public int score;
        public String level;

        Verdict(int score, String level) {
            this.score = score;
            this.level = level;
        }
    }

    // ===== 能力型特征（低权重）=====
    public static final Token[] TOKENS = new Token[]{
            new Token("Ldalvik/system/DexClassLoader;", null, 6, "动态加载外部代码（DexClassLoader）"),
            new Token("Ldalvik/system/InMemoryDexClassLoader;", null, 8, "内存加载 DEX"),
            new Token("Ldalvik/system/PathClassLoader;", "<init>", 2, "自定义类加载器"),
            new Token("Ljava/lang/Runtime;", "exec", 5, "执行系统命令（Runtime.exec）"),
            new Token("Ljava/lang/ProcessBuilder;", "start", 4, "启动外部进程"),
            new Token("Ljava/lang/reflect/Method;", "invoke", 2, "反射调用"),
            new Token("Ljava/net/Socket;", null, 2, "原始 Socket 通信"),
            new Token("Ljavax/crypto/Cipher;", "doFinal", 2, "对称加解密"),
            new Token("Landroid/webkit/WebView;", "addJavascriptInterface", 3, "WebView 注入 JS 桥"),
            new Token("Landroid/webkit/WebView;", "loadUrl", 1, "加载远程网页"),
            new Token("Landroid/os/Environment;", "getExternalStorageDirectory", 2, "读写外部存储"),
            new Token("Landroid/content/pm/PackageManager;", "getInstalledPackages", 3, "枚举已安装应用"),
            new Token("Landroid/os/PowerManager$WakeLock;", null, 2, "持有唤醒锁"),
            new Token("Landroid/app/Service;", "startForeground", 1, "前台服务常驻"),
            new Token("Landroid/app/NotificationManager;", null, 2, "发送通知"),
            new Token("Landroid/content/pm/PackageInstaller;", null, 5, "会话式安装（PackageInstaller）"),
            new Token("Landroid/provider/Settings$Secure;", "putString", 4, "改写系统安全设置"),
            new Token("Landroid/telephony/TelephonyManager;", "getDeviceId", 3, "读取设备标识"),
            new Token("Landroid/telephony/TelephonyManager;", "getSubscriberId", 5, "读取 IMSI"),
            new Token("Landroid/telephony/TelephonyManager;", "getSimSerialNumber", 4, "读取 SIM 序列号"),
            new Token("Landroid/location/LocationManager;", "requestLocationUpdates", 3, "持续定位"),
            new Token("Landroid/hardware/Camera;", "takePicture", 3, "调用摄像头拍照"),
            new Token("Landroid/media/MediaRecorder;", "start", 4, "录音"),
            new Token("Landroid/telecom/TelecomManager;", "placeCall", 3, "直接拨号"),
            new Token("Landroid/net/ConnectivityManager;", "setNetworkPreference", 2, "篡改网络状态"),
            new Token("Lcom/koushikdutta/superuser/", null, 10, "Root 提权组件")
    };

    // ===== 权限权重（同样降低，避免堆出高分）=====
    public static final Perm[] PERMS = new Perm[]{
            new Perm("android.permission.SEND_SMS", 10, "发送短信"),
            new Perm("android.permission.READ_SMS", 9, "读取短信"),
            new Perm("android.permission.RECEIVE_SMS", 9, "接收短信"),
            new Perm("android.permission.READ_CALL_LOG", 6, "读取通话记录"),
            new Perm("android.permission.CALL_PHONE", 4, "直接拨打电话"),
            new Perm("android.permission.SYSTEM_ALERT_WINDOW", 6, "悬浮窗覆盖"),
            new Perm("android.permission.BIND_ACCESSIBILITY_SERVICE", 8, "无障碍服务"),
            new Perm("android.permission.BIND_DEVICE_ADMIN", 8, "设备管理器"),
            new Perm("android.permission.BIND_NOTIFICATION_LISTENER_SERVICE", 7, "通知监听"),
            new Perm("android.permission.REQUEST_INSTALL_PACKAGES", 4, "安装其他应用"),
            new Perm("android.permission.READ_CONTACTS", 3, "读取通讯录"),
            new Perm("android.permission.READ_PHONE_STATE", 2, "读取手机状态"),
            new Perm("android.permission.RECORD_AUDIO", 3, "录音"),
            new Perm("android.permission.CAMERA", 2, "摄像头"),
            new Perm("android.permission.ACCESS_FINE_LOCATION", 2, "精确定位"),
            new Perm("android.permission.PACKAGE_USAGE_STATS", 3, "使用情况统计"),
            new Perm("android.permission.READ_LOGS", 5, "读取系统日志"),
            new Perm("android.permission.WRITE_SETTINGS", 3, "修改系统设置"),
            new Perm("android.permission.RECEIVE_BOOT_COMPLETED", 2, "开机自启"),
            new Perm("android.permission.QUERY_ALL_PACKAGES", 1, "枚举全部应用"),
            new Perm("android.permission.GET_TASKS", 1, "读取任务栈")
    };

    /** 只有和 HARD 证据叠加才有意义的结构组合 */
    public static final Combo[] COMBOS = new Combo[]{
            new Combo(12, "无障碍 + 悬浮窗：锁屏勒索结构", "BIND_ACCESSIBILITY_SERVICE", "SYSTEM_ALERT_WINDOW"),
            new Combo(12, "短信权限 + 联网：验证码窃取结构", "READ_SMS", "INTERNET"),
            new Combo(10, "设备管理器 + 短信：防卸载扣费结构", "BIND_DEVICE_ADMIN", "SEND_SMS"),
            new Combo(8, "通知监听 + 联网：验证码截取结构", "BIND_NOTIFICATION_LISTENER_SERVICE", "INTERNET"),
            new Combo(8, "安装应用 + 设备管理器：静默装马结构", "REQUEST_INSTALL_PACKAGES", "BIND_DEVICE_ADMIN"),
            new Combo(6, "定位 + 录音 + 摄像头：监视结构", "ACCESS_FINE_LOCATION", "RECORD_AUDIO", "CAMERA")
    };

    /** 已知工具类应用包名（只用于打标签与降权，白名单仍由用户自己维护） */
    public static final String[] TOOL_PACKAGES = new String[]{
            "bin.mt.plus",                 // MT管理器
            "bin.mt.plus.canary",
            "mark.via", "mark.via.gp",     // Via 浏览器
            "com.termux",                  // Termux
            "com.topjohnwu.magisk",        // Magisk
            "moe.shizuku.privileged.api",  // Shizuku
            "eu.chainfire.supersu",
            "com.speedsoftware.rootexplorer",
            "com.estrongs.android.pop",
            "com.mixplorer",
            "com.ghisler.android.TotalCommander",
            "jackpal.androidterm",
            "org.mozilla.firefox",
            "com.android.chrome",
            "com.microsoft.emmx",
            "com.kiwibrowser.browser",
            "com.quark.browser",
            "com.UCMobile",
            "com.tencent.mtt",
            "com.ghisler.android.TotalCommander",
            "org.mozilla.fenix",
            "com.bytedance.bytecode.tools", // 开发工具兜底
            "com.google.android.apps.nbu.files"
    };

    /**
     * 是否是已知的权限工具 / 开发工具类应用。
     *
     * <p>只认包名，不看应用名。以前还看 label 里有没有「管理器 / 终端 / 浏览器 / root」等词，
     * 而工具类会 -8 分、Xposed 硬证降级为软证 —— 也就是说改个应用名就能拿 8 分减刑。
     * 一个能被自己改的东西不能当信任依据。
     */
    public static boolean isKnownTool(String pkg, String label) {
        if (pkg == null) return false;
        for (String p : TOOL_PACKAGES) {
            if (p.equalsIgnoreCase(pkg)) return true;
        }
        // 部分工具按包名族识别（同一开发者的不同组件），仍然只看包名
        String lower = pkg.toLowerCase();
        return lower.startsWith("com.topjohnwu.magisk")
                || lower.startsWith("eu.chainfire.supersu")
                || lower.startsWith("com.keramidas.titaniumbackup");
    }

    /**
     * 门控计分：
     * hardSum 为 0 → 分数封顶 35（工具类再降），最高只到"注意"
     * hardSum > 0 → 从 48 起算，按 hard/soft 叠加
     */
    public static Verdict verdict(int softSum, int hardSum, boolean tool) {
        return verdict(softSum, hardSum, tool, true);
    }

    /**
     * @param hasNet 是否具备联网权限。没有联网时无法回传数据，即使有控制组件也封顶 55（高危封顶，不判木马）
     */
    public static Verdict verdict(int softSum, int hardSum, boolean tool, boolean hasNet) {
        int score;
        if (hardSum <= 0) {
            score = (int) Math.round(softSum * 0.55);
            if (tool) score -= 8;
            if (score > 35) score = 35;
        } else {
            score = (int) Math.round(48 + hardSum * 0.55 + softSum * 0.25);
            if (!hasNet && score > 55) score = 55;
            if (score > 100) score = 100;
        }
        if (score < 0) score = 0;
        return new Verdict(score, level(score, hardSum <= 0, tool));
    }

    public static String level(int score, boolean noHard, boolean tool) {
        if (noHard) {
            if (score >= 25) return "注意";
            return tool ? "工具" : "安全";
        }
        if (score >= 80) return "木马";
        if (score >= 55) return "高危";
        if (score >= 30) return "可疑";
        return "注意";
    }

    public static String level(int score) {
        if (score >= 80) return "木马";
        if (score >= 55) return "高危";
        if (score >= 25) return "可疑";
        return "安全";
    }

    public static int levelColor(int score, String level) {
        if ("木马".equals(level)) return 0xFFB3261E;
        if ("高危".equals(level)) return 0xFFD93025;
        if ("可疑".equals(level)) return 0xFFE8890C;
        if ("注意".equals(level)) return 0xFF9AA5B4;
        if ("工具".equals(level)) return 0xFF3B82C4;
        return 0xFF1E8E3E;
    }

    public static int levelColor(int score) {
        return levelColor(score, level(score));
    }

    public static int score(List<Hit> hits) {
        int s = 0;
        for (Hit h : hits) s += h.weight;
        return Math.min(100, s);
    }

    public static final class Hit {
        public final int weight;
        public final String text;
        public final boolean hard;

        public Hit(int weight, String text) {
            this(weight, text, false);
        }

        public Hit(int weight, String text, boolean hard) {
            this.weight = weight;
            this.text = text;
            this.hard = hard;
        }
    }

    public static List<Hit> empty() {
        return new ArrayList<Hit>();
    }

    private Rules() {
    }
}