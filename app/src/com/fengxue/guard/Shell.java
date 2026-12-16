package com.fengxue.guard;

import android.content.Context;
import android.content.pm.PackageManager;

import java.io.BufferedReader;
import java.io.InputStreamReader;

/**
 * 特权执行后端。
 *
 * 两条路：
 *   1. root（Magisk / KernelSU 的 su）
 *   2. Shizuku（uid 2000 shell，能力足够 am force-stop / pm / appops）
 *
 * Shizuku 13 删掉了便利类上的 Shizuku.newProcess，但服务端 IShizukuService.newProcess 还在，
 * 所以这里直接走 libs/aidl.jar 里的 AIDL 接口调它（d8 已把 aidl.jar 打进 dex），
 * 拿回 IRemoteProcess 自己读流。这样 13 / 12 都能用，不依赖被删的静态方法。
 */
public final class Shell {

    public static final int REQ_SHIZUKU = 4210;

    public static final class Status {
        public boolean root;
        public boolean shizukuInstalled;
        public boolean shizukuAlive;
        public boolean shizukuGranted;
        /** 服务端明确回 Permission Denial：还差用户在 Shizuku 里点一下允许 */
        public boolean needPermission;
        public String backend = "无";
        public String detail = "";
        public int uid = -1;

        public boolean canKill() {
            return root || (shizukuAlive && shizukuGranted);
        }

        public String text() {
            String base;
            if (canKill()) base = "可用 · " + backend + (uid >= 0 ? "（uid " + uid + "）" : "");
            else if (shizukuInstalled && shizukuAlive && !shizukuGranted) base = "Shizuku 已连接，但拿不到 shell 身份";
            else if (shizukuInstalled && !shizukuAlive) base = "Shizuku 已安装，未启动";
            else if (shizukuInstalled) base = "Shizuku 已安装，使用中";
            else base = "不可用：无 root，也未装 Shizuku";
            return detail.length() == 0 ? base : base + "\n" + detail;
        }
    }

    private static Status cached;
    private static long cachedAt = 0;
    /** 后台刷新中，避免主线程每帧都去起线程 */
    private static volatile boolean refreshing = false;

    private Shell() {
    }

    // ---------------- 状态探测 ----------------

    public static Status status(Context c) {
        return status(c, false);
    }

    public static Status status(Context c, boolean force) {
        long now = System.currentTimeMillis();
        if (!force && cached != null && now - cachedAt < 8000) return cached;
        Status s = new Status();
        s.root = hasRoot();
        s.shizukuInstalled = installed(c, "moe.shizuku.privileged.api");
        if (s.shizukuInstalled) {
            try {
                if (rikka.shizuku.Shizuku.pingBinder()) {
                    s.shizukuAlive = true;
                    try {
                        s.shizukuGranted = rikka.shizuku.Shizuku.checkSelfPermission()
                                == PackageManager.PERMISSION_GRANTED;
                    } catch (Throwable t) {
                        s.detail = "权限查询异常：" + t.getClass().getSimpleName();
                    }
                    try {
                        s.uid = rikka.shizuku.Shizuku.getUid();
                    } catch (Throwable ignored) {
                    }
                    // 权限 API 只说不算数：真跑一句 id，跑通才叫"能用"
                    String probe = execShizuku("id", 2500);
                    boolean works = probe != null && probe.contains("uid=");
                    boolean denied = lastExecError.contains("Permission");
                    boolean before = s.shizukuGranted;
                    if (works) {
                        s.shizukuGranted = true;
                        if (!before) {
                            s.detail = "权限接口报未授权，但实测可执行";
                        }
                    } else if (denied) {
                        s.shizukuGranted = false;
                        s.needPermission = true;
                        s.detail = "还差一步：去 Shizuku 里允许风雪防护（现在被服务端拒绝）";
                    } else {
                        s.shizukuGranted = false;
                        s.detail = "Shizuku 在跑，但执行失败"
                                + (lastExecError.length() == 0 ? "" : "：" + lastExecError);
                    }
                }
            } catch (Throwable t) {
                s.detail = "Shizuku 接口异常：" + t.getClass().getSimpleName();
            }
        }
        if (s.root) {
            s.backend = "root";
            s.uid = 0;
        } else if (s.shizukuGranted) {
            s.backend = "Shizuku shell";
        }
        cached = s;
        cachedAt = now;
        return s;
    }

    /**
     * 主线程专用：立刻返回，绝不阻塞。
     * 有旧值就用旧值（同时后台刷新），一个都没有就先给个"未知"，后台刷出来再让界面下次重读。
     * 以前主线程直接调 status()，最长会卡 5 秒（su 2.5s + Shizuku 2.5s），锁机时界面直接定住。
     */
    public static Status statusFast(Context c) {
        long now = System.currentTimeMillis();
        if (cached != null && now - cachedAt < 8000) return cached;
        refreshAsync(c);
        if (cached != null) return cached;
        Status s = new Status();
        s.detail = "正在检测执行后端…";
        return s;
    }

    /** 预热点：应用/服务起来时叫一声，别等用户真要用才发现要探测 5 秒 */
    public static void warm(Context c) {
        refreshAsync(c);
    }

    private static void refreshAsync(final Context c) {
        if (refreshing) return;
        refreshing = true;
        final Context app = c.getApplicationContext();
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    status(app, true);
                } catch (Throwable ignored) {
                } finally {
                    refreshing = false;
                }
            }
        }, "shell-probe").start();
    }

    private static boolean installed(Context c, String pkg) {
        try {
            c.getPackageManager().getPackageInfo(pkg, 0);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static Boolean rootCache = null;

    public static boolean hasRoot() {
        if (rootCache != null) return rootCache;
        String out = runLocal(new String[]{"su", "-c", "id"}, 2500);
        rootCache = out != null && out.contains("uid=0");
        return rootCache;
    }

    // ---------------- 执行 ----------------

    /** 执行一条 shell 命令，返回标准输出（失败返回 null） */
    public static String exec(Context c, String cmd) {
        if (hasRoot()) {
            String out = runLocal(new String[]{"su", "-c", cmd}, 6000);
            if (out != null) return out;
        }
        return execShizuku(cmd, 6000);
    }

    /** 通过 Shizuku 的 shell 身份执行。
     *  Shizuku 13 删掉了便利类上的 newProcess，但服务端 IShizukuService.newProcess 还在，
     *  直接走 AIDL 调它，拿 IRemoteProcess，就不受那个版本断档影响。 */
    public static String execShizuku(String cmd, int timeoutMs) {
        try {
            if (!rikka.shizuku.Shizuku.pingBinder()) return null;
            android.os.IBinder b = rikka.shizuku.Shizuku.getBinder();
            if (b == null) return null;
            final moe.shizuku.server.IShizukuService svc =
                    moe.shizuku.server.IShizukuService.Stub.asInterface(b);
            if (svc == null) return null;
            final moe.shizuku.server.IRemoteProcess rp =
                    svc.newProcess(new String[]{"sh", "-c", cmd}, null, null);
            if (rp == null) return null;

            // 每次一条独立线程：以前共用一个单线程池，命令一旦不返回（比如 Shizuku 授权框没人点），
            // 那条读流的任务会永久占着池子，之后所有命令全部排队超时 —— 表现就是"突然杀不动了"。
            final StringBuilder sb = new StringBuilder();
            final Throwable[] err = new Throwable[1];
            Thread reader = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        android.os.ParcelFileDescriptor pfd = rp.getInputStream();
                        BufferedReader br = new BufferedReader(
                                new InputStreamReader(new java.io.FileInputStream(pfd.getFileDescriptor())));
                        String line;
                        while ((line = br.readLine()) != null) sb.append(line).append('\n');
                        br.close();
                        pfd.close();
                        rp.waitFor();
                    } catch (Throwable t) {
                        err[0] = t;
                    }
                }
            }, "shizuku-exec");
            reader.setDaemon(true);
            reader.start();
            reader.join(timeoutMs);
            if (reader.isAlive()) {
                // 超时：真正把它掐掉，别留一条僵尸线程在这里堵着
                try {
                    rp.destroy();
                } catch (Throwable ignored) {
                }
                reader.interrupt();
                lastExecError = "timeout " + timeoutMs + "ms";
                return null;
            }
            if (err[0] != null) throw err[0];
            lastExecError = "";
            return sb.toString();
        } catch (Throwable t) {
            lastExecError = t.getClass().getSimpleName()
                    + (t.getMessage() == null ? "" : ":" + t.getMessage());
            return null;
        }
    }

    /** 最近一次 Shizuku 执行失败的原因，用于界面诊断 */
    public static volatile String lastExecError = "";

    private static String runLocal(String[] argv, int timeoutMs) {
        Process p = null;
        try {
            p = new ProcessBuilder(argv).redirectErrorStream(true).start();
            final Process proc = p;
            final StringBuilder sb = new StringBuilder();
            final Throwable[] err = new Throwable[1];
            Thread reader = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        BufferedReader br = new BufferedReader(new InputStreamReader(proc.getInputStream()));
                        String line;
                        while ((line = br.readLine()) != null) sb.append(line).append('\n');
                        br.close();
                        proc.waitFor();
                    } catch (Throwable t) {
                        err[0] = t;
                    }
                }
            }, "su-exec");
            reader.setDaemon(true);
            reader.start();
            reader.join(timeoutMs);
            if (reader.isAlive()) {
                // 以前只是不等了，Process 一直挂着，进程和线程都漏在这里
                try {
                    p.destroy();
                } catch (Throwable ignored) {
                }
                lastExecError = "timeout " + timeoutMs + "ms";
                return null;
            }
            if (err[0] != null) throw err[0];
            return sb.toString();
        } catch (Throwable t) {
            if (p != null) {
                try {
                    p.destroy();
                } catch (Throwable ignored) {
                }
            }
            return null;
        }
    }

    // ---------------- 动作 ----------------

    /** 进程现在是不是还活着（pidof 有输出就是活着） */
    public static boolean isAlive(Context c, String pkg) {
        if (pkg == null || pkg.length() == 0) return false;
        String out = exec(c, "pidof " + pkg);
        return out != null && out.trim().length() > 0;
    }

    /** 临时禁用：禁用后谁拉它都起不来（比反复 force-stop 更硬）。可在系统设置里重新启用 */
    public static boolean disableUser(Context c, String pkg) {
        return disableUser(c, pkg, false);
    }

    /** manual=true 时才允许对白名单里的应用动手，语义与 forceStop 保持一致 */
    public static boolean disableUser(Context c, String pkg, boolean manual) {
        if (!isSafePackage(pkg)) return false;
        if (!manual && Engine.Whitelist.load(c).contains(pkg)) return false;
        String out = exec(c, "pm disable-user --user 0 " + pkg);
        if (out == null) return false;
        boolean ok = out.contains("new state") || out.contains("Disabled");
        cachedAt = 0;
        return ok;
    }

    /** 解除临时禁用 */
    public static boolean enableUser(Context c, String pkg) {
        if (pkg == null || pkg.length() == 0) return false;
        String out = exec(c, "pm enable " + pkg);
        cachedAt = 0;
        return out != null && (out.contains("new state") || out.contains("enabled"));
    }

    /**
     * 挂起：系统层面禁止它被启动，通知、界面、后台任务全都不出现。
     * 比 force-stop 硬——force-stop 只杀当前进程，别的程序再拉一次它就活了；
     * suspend 之后谁拉都起不来。Android 14 上 shell 身份可用。
     */
    public static boolean suspend(Context c, String pkg) {
        if (pkg == null || pkg.length() == 0) return false;
        if (!isSafePackage(pkg)) return false;
        if (Engine.Whitelist.load(c).contains(pkg)) return false;
        String out = exec(c, "pm suspend --user 0 " + pkg);
        cachedAt = 0;
        return out != null && out.contains("true");
    }

    /** 解除挂起（用户后悔了、或者误挂起自家应用） */
    public static boolean unsuspend(Context c, String pkg) {
        if (pkg == null || pkg.length() == 0) return false;
        String out = exec(c, "pm unsuspend --user 0 " + pkg);
        cachedAt = 0;
        return out != null && out.contains("false");
    }

    /**
     * 强行停止一个应用，返回 true 表示命令发出去且进程确实没了。
     * manual=true 表示用户亲手在处置面板上点的，此时不受"用户白名单"限制
     * —— 白名单只是自动处置的免打扰名单，不是禁止用户自己动手（系统关键包仍然永不动）。
     */
    public static boolean forceStop(Context c, String pkg) {
        return forceStop(c, pkg, false);
    }

    public static boolean forceStop(Context c, String pkg, boolean manual) {
        if (pkg == null || pkg.length() == 0) return false;
        if (!isSafePackage(pkg)) return false;
        if (!manual && Engine.Whitelist.load(c).contains(pkg)) return false;
        String out = exec(c, "am force-stop " + pkg);
        if (out == null) return false;
        // 校验：pidof 查不到才算成功
        String pid = exec(c, "pidof " + pkg);
        boolean gone = pid == null || pid.trim().length() == 0;
        cachedAt = 0;
        return gone;
    }

    /**
     * 直接卸掉（pm uninstall --user 0）。shell 身份有 DELETE_PACKAGES 权限，
     * 所以走 Shizuku 时不需要用户再点系统卸载确认框 —— 锁机样本最擅长的就是
     * 抢在确认框前面把自己顶回前台，那一步必须绕开。
     */
    public static boolean uninstall(Context c, String pkg) {
        return uninstall(c, pkg, false);
    }

    public static boolean uninstall(Context c, String pkg, boolean manual) {
        if (!isSafePackage(pkg)) return false;
        if (!manual && Engine.Whitelist.load(c).contains(pkg)) return false;
        String out = exec(c, "pm uninstall --user 0 " + pkg);
        cachedAt = 0;
        return out != null && out.contains("Success");
    }

    /**
     * 把某个包登记的无障碍服务从系统列表里摘掉，别的服务原样保留。
     *
     * 为什么需要：force-stop 只是把进程杀掉，如果那个应用注册了无障碍服务，
     * 系统会因为它仍被绑定而把它重新拉起来 —— 这正是"杀完一秒又回来"的续命线。
     * 摘掉它在 enabled_accessibility_services 里的登记，等于断掉这条路。
     *
     * 只摘目标包自己的项（"^pkg/"），不碰用户别的无障碍服务；幂等，可反复执行。
     */
    public static boolean dropA11y(Context c, String pkg) {
        if (pkg == null || pkg.length() == 0) return false;
        if (!isSafePackage(pkg)) return false;
        String cmd = "C=$(settings get secure enabled_accessibility_services); "
                + "N=$(echo \"$C\" | tr ':' '\\n' | grep -v \"^" + pkg + "/\" | tr '\\n' ':' | sed 's/:$//'); "
                + "settings put secure enabled_accessibility_services \"$N\"; "
                + "settings put secure accessibility_enabled 1; echo fxdone";
        String out = exec(c, cmd);
        return out != null && out.contains("fxdone");
    }

    /** 强停 + 卸载，返回一句可展示的结果 */
    public static String neutralize(Context c, String pkg) {
        if (!isSafePackage(pkg)) return "拒绝操作系统关键应用";
        boolean stopped = forceStop(c, pkg);
        boolean removed = uninstall(c, pkg);
        if (removed) return "已卸载";
        if (stopped) return "已强停（卸载未成功，可能被设备管理器占用）";
        return "强停失败：后端不可用";
    }

    /** 只允许操作普通应用，绝不对系统关键包下手 */
    public static boolean isSafePackage(String pkg) {
        if (pkg == null || pkg.length() == 0) return false;
        String[] never = {
                "android", "com.android.systemui", "com.android.phone",
                "com.android.settings", "com.android.providers.",
                "com.google.android.gms", "com.android.vending",
                "com.fengxue.guard", "moe.shizuku.privileged.api",
                "com.topjohnwu.magisk", "me.weishu.kernelsu",
                "com.sukisu.ultra", "com.sukisu.nova", "me.bmax.apatch",
                "com.dergoogler.mmrl", "com.android.packageinstaller",
                "com.google.android.packageinstaller", "com.android.permissioncontroller",
                "com.google.android.apps.nexuslauncher"
        };
        for (String n : never) {
            if (pkg.equals(n)) return false;
            // 前缀匹配只对"真的是一族"的包名生效；"android" 单独判等，
            // 否则 androidxxx / androidx.foo 这类普通应用会被误判成系统包而永远动不了
            if (n.endsWith(".") && pkg.startsWith(n)) return false;
            if (!n.equals("android") && pkg.startsWith(n + ".")) return false;
        }
        return true;
    }

    /** 让用户去 Shizuku 里授权 */
    public static void requestShizukuPermission() {
        try {
            rikka.shizuku.Shizuku.requestPermission(REQ_SHIZUKU);
        } catch (Throwable ignored) {
        }
    }

    public static void invalidate() {
        cachedAt = 0;
    }
}