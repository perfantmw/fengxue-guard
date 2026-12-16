package com.fengxue.guard;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityManager;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.List;
import java.util.Set;

/**
 * 无障碍守护：没有 root、没有 Shizuku 时唯一能真正「动手」的通道。
 *
 * 它能做两件普通应用做不到的事：
 *  1. 看到「哪个窗口跑到了最前面」并主动执行 GLOBAL_ACTION_HOME，把锁机界面顶下去；
 *  2. 在系统卸载确认框里替用户点「卸载/确定」——锁机样本最擅长的就是抢在确认框前面
 *     把自己顶回前台，人工点根本点不到，这里能在窗口一出现就点掉。
 *
 * 约束：只有在「风雪防护自己发起了一次处置」的窗口期内才动作（armed），
 * 目标是具体包名，按钮只认卸载确认框里的白名单文字，绝不乱点。
 */
public class GuardAccessibilityService extends AccessibilityService {

    /** 系统卸载确认框所在包名 */
    private static final String[] INSTALLER_PKGS = {
            "com.android.packageinstaller",
            "com.google.android.packageinstaller",
            "com.android.permissioncontroller"
    };

    /** 只点这些词，绝不点「取消」 */
    private static final String[] UNINSTALL_TEXTS = {"卸载", "确定", "确认", "移除", "OK", "Uninstall"};

    private static final Handler UI = new Handler(Looper.getMainLooper());

    private static volatile String armedPkg;
    private static volatile long armedUntil;
    private static volatile int homePresses;

    private static volatile GuardAccessibilityService alive;
    /** 最近一个跑到前台的应用，摇一摇时用它当处置对象 */
    private static volatile String lastFgPkg;
    /** 摇一摇监听：无障碍服务常驻，比前台服务更不容易被系统收走 */
    private ShakeDetector shake;
    /** 「盯死」名单：结束进程后持续盯着，起来一次杀一次，还皮就挂起 */
    private static final java.util.concurrent.ConcurrentHashMap<String, Long> deathUntil =
            new java.util.concurrent.ConcurrentHashMap<String, Long>();
    private static final java.util.concurrent.ConcurrentHashMap<String, Integer> deathHits =
            new java.util.concurrent.ConcurrentHashMap<String, Integer>();
    private static volatile long lastDeathTry;

    /** 把某个包列入盯死名单：10 分钟内只要它回到前台就立刻再结束一次 */
    public static void markDeath(String pkg) {
        if (pkg == null || pkg.length() == 0) return;
        deathUntil.put(pkg, System.currentTimeMillis() + 600000L);
        deathHits.put(pkg, 0);
    }

    public static boolean isDying(String pkg) {
        Long u = pkg == null ? null : deathUntil.get(pkg);
        return u != null && System.currentTimeMillis() < u;
    }

    public static boolean isRunning() {
        return alive != null;
    }

    /** 自测入口：把处置面板显式打出来，验证它压不压得住顽固锁机靶子 */
    public static void showTestOverlay(final String pkg) {
        final GuardAccessibilityService s = alive;
        if (s == null) return;
        final String target = pkg == null ? "com.fengxue.dummy4" : pkg;
        boolean top = A11yOverlay.show(s, target, new Runnable() {
            @Override
            public void run() {
                s.handleDelete(target);
            }
        }, new Runnable() {
            @Override
            public void run() {
                s.handleKill(target);
            }
        });
        LogStore.add(s, "拦截", top ? "处置面板自测：已压住 " + target : "处置面板自测失败：" + target, top ? 2 : 1);
    }

    /**
     * 摇一摇叫面板：对象优先取「正在抢屏的那个包」，其次取最近跑到前台的应用。
     * 停在桌面或本应用上时没有可处置对象，只震动提示，不乱弹。
     */
    /** 界面上改了摇晃力度，让无障碍里那个常驻检测器立刻换阈值 */
    public static void reloadShakeThreshold(Context c) {
        GuardAccessibilityService s = alive;
        if (s != null && s.shake != null) s.shake.reloadThreshold(c);
    }

    public static boolean showPanelNow() {
        final GuardAccessibilityService s = alive;
        if (s == null) return false;
        String target = null;
        if (armedPkg != null && System.currentTimeMillis() < armedUntil) target = armedPkg;
        if (target == null) target = lastFgPkg;
        if (target == null || target.length() == 0 || target.equals(s.getPackageName()) || isShellPkg(target)) {
            target = (armedPkg != null && System.currentTimeMillis() < armedUntil) ? armedPkg : null;
        }
        if (target == null) {
            ShakeDetector.buzz(s);
            android.util.Log.i("FengxueA11y", "shake no target");
            LogStore.add(s, "紧急", "摇一摇：当前没有可处置的应用", 1);
            return false;   // 交给上层回落（打开卸载确认窗，让它自己识别/让用户挑）
        }
        ShakeDetector.buzzPattern(s);
        final String victim = target;
        boolean top = A11yOverlay.show(s, victim, new Runnable() {
            @Override
            public void run() {
                s.handleDelete(victim);
            }
        }, new Runnable() {
            @Override
            public void run() {
                s.handleKill(victim);
            }
        });
        android.util.Log.i("FengxueA11y", "shake panel " + victim + " top=" + top);
        LogStore.add(s, "紧急", "摇一摇叫出处置面板：" + victim, 2);
        return true;
    }

    /** 没有可处置对象时的兜底：直接开卸载确认窗，它会用使用情况访问自己认前台应用，
     *  认不出就列最近用过的让你挑。摇一摇不能因为"我数不到前台包"就什么都不做。 */
    public static void fallbackUninstallPrompt(Context c) {
        try {
            Intent i = new Intent(c, UninstallPromptActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            c.startActivity(i);
        } catch (Throwable t) {
            LogStore.add(c, "紧急", "打开卸载确认窗失败：" + t.getClass().getSimpleName(), 1);
        }
    }

    /** 桌面 / 系统界面 / 权限工具这类不能当处置对象 */
    private static boolean isShellPkg(String pkg) {
        for (String p : new String[]{"com.google.android.apps.nexuslauncher", "com.android.launcher",
                "com.android.systemui", "com.android.settings", "moe.shizuku.privileged.api"}) {
            if (p.equals(pkg)) return true;
        }
        return false;
    }

    /** 面板选项一：删掉这个软件并回桌面。有 shell 就直接卸载，没有就替他打开系统卸载界面 */
    public void handleDelete(final String pkg) {
        final GuardAccessibilityService svc = this;
        try {
            performGlobalAction(GLOBAL_ACTION_HOME);
        } catch (Throwable ignored) {
        }
        // status 会跑 su / Shizuku 探测，必须在后台线程问，否则按钮点下去界面先卡 5 秒
        new Thread(new Runnable() {
            @Override
            public void run() {
                if (Shell.status(svc).canKill()) {
                    boolean ok = Shell.uninstall(svc, pkg, true);
                    android.util.Log.i("FengxueA11y", "panel uninstall " + pkg + " ok=" + ok);
                    LogStore.add(svc, "拦截", ok ? "已卸载 " + pkg + "，回到桌面" : "卸载失败：" + pkg, ok ? 2 : 1);
                    // 卸不掉（比如被设备管理器挡住）就退一步：盯死它，别让它继续占屏
                    if (!ok) markDeath(pkg);
                } else {
                    UI.post(new Runnable() {
                        @Override
                        public void run() {
                            try {
                                Intent i = new Intent(Intent.ACTION_DELETE, android.net.Uri.parse("package:" + pkg));
                                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                                startActivity(i);
                                LogStore.add(GuardAccessibilityService.this, "拦截", "已打开系统卸载界面：" + pkg, 1);
                            } catch (Throwable t) {
                                LogStore.add(GuardAccessibilityService.this, "拦截", "打开卸载界面失败：" + t, 1);
                            }
                        }
                    });
                }
            }
        }, "panel-delete").start();
        disarm();
    }

    /** 面板选项二：结束它的进程，然后盯死它——回来一次杀一次（不再自动禁用/挂起） */
    public void handleKill(final String pkg) {
        final GuardAccessibilityService svc = this;
        markDeath(pkg);
        // 只按一次 HOME，不再连发：连发会和样本的抢屏叠在一起，屏幕一顿一顿闪
        try {
            performGlobalAction(GLOBAL_ACTION_HOME);
        } catch (Throwable ignored) {
        }
        new Thread(new Runnable() {
            @Override
            public void run() {
                if (!Shell.status(svc).canKill()) {
                    LogStore.add(svc, "拦截", "没连 shell，只能把 " + pkg + " 压回后台", 1);
                    tipUi("没连 Shizuku / root，我只按了回桌面——它当然会再回来。去防护页点「授权 Shizuku」才能真正结束它。");
                    return;
                }
                boolean dropped = Shell.dropA11y(svc, pkg);
                boolean ok = Shell.forceStop(svc, pkg, true);
                android.util.Log.i("FengxueA11y", "panel kill " + pkg + " ok=" + ok + " a11yDropped=" + dropped);
                LogStore.add(svc, "拦截", ok
                        ? "已摘掉它的无障碍登记并结束 " + pkg + " 的进程，继续盯着它"
                        : "结束进程失败：" + pkg, ok ? 2 : 1);
            }
        }, "panel-kill").start();
        disarm();
    }

    private void tipUi(final String msg) {
        UI.post(new Runnable() {
            @Override
            public void run() {
                tip(msg);
            }
        });
    }

    /** 窗口期内最多压几次 HOME，防止死循环把用户困在桌面 */
    private static final int MAX_HOME = 30;
    /** 两次 HOME 之间的最小间隔，给系统留出切窗口的时间 */
    private static final long HOME_GAP_MS = 700L;

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        alive = this;
        AccessibilityServiceInfo info = getServiceInfo();
        if (info != null) {
            info.eventTypes = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                    | AccessibilityEvent.TYPE_WINDOWS_CHANGED
                    | AccessibilityEvent.TYPE_VIEW_CLICKED
                    | AccessibilityEvent.TYPE_VIEW_LONG_CLICKED
                    | AccessibilityEvent.TYPE_VIEW_SCROLLED
                    | AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED;
            info.feedbackType = AccessibilityServiceInfo.FEEDBACK_GENERIC;
            info.flags |= AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
                    | AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
                    | AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS;
            info.notificationTimeout = 60;
            setServiceInfo(info);
        } else {
            android.util.Log.i("FengxueA11y", "service info null");
        }
        LogStore.add(this, "防护", "无障碍守护已连接", 0);
        autoMode = isAuto(this);
        Shell.warm(this);   // 预热执行后端：面板弹出来时才有缓存可读

        // 摇一摇：无障碍服务常驻，用户被锁机界面糊住时摇三下就能叫出处置面板
        try {
            if (ShakeDetector.hasSensor(this)) {
                if (shake == null) {
                    shake = new ShakeDetector(this, new ShakeDetector.Listener() {
                        @Override
                        public void onShake() {
                            if (!showPanelNow()) fallbackUninstallPrompt(GuardAccessibilityService.this);
                        }
                    });
                }
                shake.start(this);
                android.util.Log.i("FengxueA11y", "shake detector started");
            }
        } catch (Throwable t) {
            android.util.Log.w("FengxueA11y", "shake start fail: " + t);
        }
    }

    @Override
    public void onDestroy() {
        if (shake != null) {
            shake.stop();
            shake = null;
        }
        // 服务一断，挂在它窗口令牌上的遮罩会被系统收走，静态引用必须跟着清，
        // 否则下次 show() 以为还在显示，直接返回，用户看不到任何面板（踩过一次）
        A11yOverlay.hide();
        ShieldOverlay.hide();
        if (alive == this) alive = null;
        super.onDestroy();
    }

    @Override
    public void onInterrupt() {
    }

    // ---------------- 对外控制 ----------------

    /**
     * 常驻模式：不指定任何包名。只认「同一个应用在 6 秒内把界面抢到前台 3 次」这种
     * 锁机特征——正常用户切应用不会这样。认出后就地处置：有 shell 身份直接强杀，
     * 没有就用遮罩盖住 + 回桌面。
     */
    public static void setAuto(Context c, boolean on) {
        autoMode = on;
        try {
            c.getSharedPreferences("guard", Context.MODE_PRIVATE).edit()
                    .putBoolean("auto_lock", on).apply();
        } catch (Throwable ignored) {
        }
    }

    /** 锁机自动处置：默认就开。以前缺省关着，用户被锁了才发现"自动处置"根本没在跑 */
    public static boolean isAuto(Context c) {
        try {
            return c.getSharedPreferences("guard", Context.MODE_PRIVATE)
                    .getBoolean("auto_lock", true);
        } catch (Throwable t) {
            return autoMode;
        }
    }

    private static volatile boolean autoMode;
    private static String autoLastPkg;
    private static int autoStreak;
    private static long autoStreakStart;
    private static long autoLastActAt;
    /** 最近一次"用户真的在操作屏幕"的时间：点、滑、输入、长按都算 */
    private static volatile long lastUserInputAt;
    /** 每个应用各自一份"6 秒内抢了几次"的记录，两个包互相顶屏时也不会互相打断 */
    private static final java.util.HashMap<String, long[]> autoStreakMap = new java.util.HashMap<>();
    /** 自动处置关着时的计数，只为提醒用 */
    private static final java.util.HashMap<String, long[]> hintMap = new java.util.HashMap<>();
    private static long hintAt;
    /** 用户要求"进去看看"的目标与截止时间 */
    private static String observePkg;
    private static long observeUntil;
    /** 白名单里的应用在抢屏时，只提示一次，别把日志刷满 */
    private static String warnWhitePkg;
    private static long warnWhiteAt;

    /** 每 5 秒刷一次白名单，避免每个事件都读一次磁盘 */
    private static Set<String> whiteCache;
    private static long whiteAt;

    private static boolean isWhitelisted(String pkg) {
        long now = System.currentTimeMillis();
        if (whiteCache == null || now - whiteAt > 5000) {
            GuardAccessibilityService s = alive;
            if (s != null) {
                whiteCache = Engine.Whitelist.load(s);
                whiteAt = now;
            }
        }
        return whiteCache != null && whiteCache.contains(pkg);
    }

    /** 权限工具类的应用，无论白名单里有没有，都不许自动处置——杀了它们等于自断后路 */
    private static boolean keepAlive(String pkg) {
        String[] keep = {
                "moe.shizuku.privileged.api",
                "com.topjohnwu.magisk",
                "me.weishu.kernelsu",
                "com.sukisu.ultra", "com.sukisu.nova",
                "me.bmax.apatch",
                "com.dergoogler.mmrl"
        };
        for (String s : keep) {
            if (pkg.equals(s) || pkg.startsWith(s)) return true;
        }
        return false;
    }

    private static boolean skipAuto(String pkg) {
        if (pkg == null || pkg.length() == 0) return true;
        if (keepAlive(pkg)) return true;
        String[] skip = {
                "com.fengxue.guard", "android", "com.android.systemui",
                "com.android.settings", "com.android.permissioncontroller",
                "com.android.packageinstaller", "com.google.android.packageinstaller",
                "com.google.android.apps.nexuslauncher", "com.android.launcher",
                "com.google.android.inputmethod", "com.android.inputmethod"
        };
        for (String s : skip) {
            if (pkg.equals(s) || pkg.startsWith(s)) return true;
        }
        return false;
    }

    /**
     * 自动处置关着的时候，也得让人知道"我看见它在抢屏，是你把我的手按住了"。
     * 否则用户只会觉得这软件没用。
     */
    private void checkAutoOffHint(String pkg) {
        if (skipAuto(pkg)) return;
        long now = System.currentTimeMillis();
        long[] st = hintMap.get(pkg);
        if (st == null || now - st[1] >= 6000L) {
            st = new long[]{0L, now};
            hintMap.put(pkg, st);
        }
        st[0]++;
        if (st[0] < 3) return;
        hintMap.remove(pkg);
        if (now - hintAt < 60000L) return;
        hintAt = now;
        LogStore.add(this, "提示", pkg + " 在反复抢屏，但「锁机自动处置」是关着的——去防护页打开我才会动手", 1);
        tip("「" + pkg + "」在反复抢屏，但「锁机自动处置」是关着的。去防护页打开，我才会自动出手。");
    }

    /**
     * 观察窗口：用户明确说"我要进去看看它"时，这段时间内不对它自动出手。
     * 先把人放进去看，看完再处置——处置是后手，不是抢在用户前面关门。
     */
    public static void observe(Context c, String pkg, long ms) {
        observePkg = pkg;
        observeUntil = System.currentTimeMillis() + ms;
        try {
            LogStore.add(c, "提示", "观察窗口：" + (ms / 1000) + " 秒内不自动处置 " + pkg, 0);
        } catch (Throwable ignored) {
        }
    }

    private static boolean isObserving(String pkg) {
        return pkg != null && pkg.equals(observePkg) && System.currentTimeMillis() < observeUntil;
    }

    private void checkAutoLock(String pkg) {
        if (skipAuto(pkg)) return;   // 桌面/系统界面只是中间的过场，不能把计数清零
        if (Engine.isOwnSigner(this, pkg)) return;   // 同一张证书签的分支版本（奶蛙防护），不自动处置
        if (isObserving(pkg)) return;   // 用户主动放进去看的，先别动手
        if (isWhitelisted(pkg)) {
            // 白名单是自动处置的免打扰名单：它抢屏也不动手，但得让人知道"是我放它过去的"，不是我没看见
            long n = System.currentTimeMillis();
            if (!pkg.equals(warnWhitePkg) || n - warnWhiteAt > 60000L) {
                warnWhitePkg = pkg;
                warnWhiteAt = n;
                LogStore.add(this, "提示", pkg + " 在反复抢屏，但它在你的白名单里，所以我没动手（要处置就摇一摇，手动点仍然照做）", 1);
            }
            return;
        }
        long now = System.currentTimeMillis();
        // 按包各记各的：两个应用来回顶屏幕时，以前会被对方打断，谁也数不满 3 次
        long[] st = autoStreakMap.get(pkg);
        if (st == null || now - st[1] >= 8000L) {
            st = new long[]{0L, now};
            autoStreakMap.put(pkg, st);
        }
        st[0]++;
        // 顺便清掉过期条目，别让这张表越攒越大
        if (autoStreakMap.size() > 12) {
            java.util.Iterator<java.util.Map.Entry<String, long[]>> it = autoStreakMap.entrySet().iterator();
            while (it.hasNext()) {
                if (now - it.next().getValue()[1] >= 8000L) it.remove();
            }
        }
        // 3 次太容易蒙对：微信打开"收付款"→授权页→结果页就是 3 次窗口切换。
        // v2.5.8 起要 5 次，且这 8 秒里用户手上没动作，才认为是"自己往上跳"。
        if (st[0] < 5) return;
        autoStreakMap.remove(pkg);
        if (now - lastUserInputAt < 8000L) {
            LogStore.add(this, "提示", pkg + " 在切换窗口，但你刚操作过，我按你在用而不是它在抢", 0);
            return;
        }
        if (now - autoLastActAt < 8000L) return;
        autoLastActAt = now;
        LogStore.add(this, "拦截", "识别到抢屏特征：" + pkg + " 8 秒内自己跳了 5 次前台（期间你没操作）", 2);
        android.util.Log.i("FengxueA11y", "auto lock detected " + pkg);
        autoHandle(pkg);
    }

    /**
     * 自动处置：认出抢屏特征后先强杀并盯死（可逆动作），把"要不要禁用/卸载"留给用户。
     * 有 shell 就在后台线程杀；没 shell 就把无障碍层处置面板压上去让人自己点。
     *
     * v2.5.8：后端探测（status）搬进后台线程。以前它在主线程跑 su 和 Shizuku 的 id，
     * 最长 5 秒，锁机时界面直接定住。
     */
    private void autoHandle(final String pkg) {
        final GuardAccessibilityService svc = this;
        if (isObserving(pkg)) return;   // 用户正在里面看，别把他正在看的界面关掉
        new Thread(new Runnable() {
            @Override
            public void run() {
                if (Shell.status(svc).canKill()) {
                    markDeath(pkg);
                    // 先摘它的无障碍登记再杀：只杀进程的话，系统会因为无障碍还被绑定把它拉回来
                    boolean dropped = Shell.dropA11y(svc, pkg);
                    boolean ok = Shell.forceStop(svc, pkg);
                    android.util.Log.i("FengxueA11y", "auto kill " + pkg + " ok=" + ok + " a11yDropped=" + dropped);
                    LogStore.add(svc, "拦截", ok
                            ? "自动处置：已摘掉它的无障碍登记并结束 " + pkg + "，继续盯着"
                            : "自动处置：强杀 " + pkg + " 失败", ok ? 2 : 1);
                    try {
                        performGlobalAction(GLOBAL_ACTION_HOME);
                    } catch (Throwable ignored) {
                    }
                } else {
                    // 没 shell：把无障碍层二选一面板直接压到它上面，让用户点（窗口操作必须回主线程）
                    UI.post(new Runnable() {
                        @Override
                        public void run() {
                            armedPkg = pkg;
                            armedUntil = System.currentTimeMillis() + 180000L;
                            showPanelNow();
                        }
                    });
                }
            }
        }, "auto-handle").start();
    }

    /** 武装后持续的时长：3 分钟够用户把处置走完 */
    public static void arm(String pkg) {
        arm(pkg, false);
    }

    /**
     * @param uninstallMode true = 只走「顶出卸载框并点确认」，不再按 HOME。
     *                      两者不能同时做：按 HOME 会把刚弹出来的确认框一起打断，
     *                      这是实测过的反面结果。
     */
    public static void arm(String pkg, boolean uninstallMode) {
        armedPkg = pkg;
        armedUntil = System.currentTimeMillis() + 180000L;
        homePresses = 0;
        lastHomeAt = 0L;
        uninstallOpened = false;
        uninstallModeOn = uninstallMode;
        if (uninstallMode) {
            // 直接顶一次确认框，之后靠轮询点
            UI.post(new Runnable() {
                @Override
                public void run() {
                    GuardAccessibilityService s = alive;
                    if (s != null) s.openUninstall(armedPkg);
                }
            });
        }
        startPoll();
    }

    private static volatile boolean uninstallModeOn;

    /**
     * 主动轮询：不依赖「谁获得了焦点」这种事件。
     * 锁机样本抢得比事件还快，卸载确认框往往刚一出现就被盖住、根本不会成为前台窗口，
     * 所以这里直接遍历所有窗口（含被遮挡的），在框里点确认。
     */
    private static void startPoll() {
        final GuardAccessibilityService svc = alive;
        if (svc == null) return;
        pollActive = true;
        UI.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (!pollActive) return;
                GuardAccessibilityService s = alive;
                if (s == null || armedPkg == null || System.currentTimeMillis() > armedUntil) {
                    pollActive = false;
                    return;
                }
                try {
                    s.pollOnce();
                } catch (Throwable ignored) {
                }
                UI.postDelayed(this, 60);
            }
        }, 0);
    }

    private static volatile boolean pollActive;

    private void pollOnce() {
        String target = armedPkg;
        if (target == null) return;

        // 1) 先看卸载框在不在（任何时候都点，点中即成功）
        try {
            List<android.view.accessibility.AccessibilityWindowInfo> ws = getWindows();
            if (ws != null) {
                for (android.view.accessibility.AccessibilityWindowInfo w : ws) {
                    AccessibilityNodeInfo r = w.getRoot();
                    if (r == null) continue;
                    CharSequence p = r.getPackageName();
                    String wp = p == null ? "" : p.toString();
                    if (!isInstaller(wp)) continue;
                    // 走同一道闸：必须确认框里写的就是 target，且确实是「卸载」框
                    if (tryClickUninstall(r, target)) {
                        android.util.Log.i("FengxueA11y", "poll clicked in " + wp);
                        LogStore.add(this, "拦截", "已在卸载确认框里点掉 " + target, 2);
                        armedUntil = 0;
                        pollActive = false;
                        return;
                    }
                }
            }
        } catch (Throwable ignored) {
        }

        // 2) 再看锁机窗口是不是又跑到前面，继续压
        try {
            boolean front = false;
            List<android.view.accessibility.AccessibilityWindowInfo> ws2 = getWindows();
            if (ws2 != null) {
                for (android.view.accessibility.AccessibilityWindowInfo w : ws2) {
                    if (!w.isFocused() && !w.isActive()) continue;
                    AccessibilityNodeInfo r = w.getRoot();
                    if (r == null) continue;
                    CharSequence p = r.getPackageName();
                    if (p != null && target.contentEquals(p)) {
                        front = true;
                        break;
                    }
                }
            }
            long now = System.currentTimeMillis();
            if (front && !uninstallModeOn && homePresses < MAX_HOME
                    && now - lastHomeAt > HOME_GAP_MS) {
                homePresses++;
                lastHomeAt = now;
                performGlobalAction(GLOBAL_ACTION_HOME);
            }
        } catch (Throwable ignored) {
        }
    }

    public static void disarm() {
        armedPkg = null;
        armedUntil = 0L;
    }

    /** 无障碍服务上直接弹一条提示，面板关掉后用户至少知道发生了什么 */
    private void tip(final String msg) {
        UI.post(new Runnable() {
            @Override
            public void run() {
                try {
                    android.widget.Toast.makeText(GuardAccessibilityService.this, msg,
                            android.widget.Toast.LENGTH_LONG).show();
                } catch (Throwable ignored) {
                }
            }
        });
    }

    /**
     * 抢屏拉锯时连按一串 HOME。
     * 之前每 700ms 只按一次，样本 200ms 就重新 startActivity，按一次等于没按。
     */
    public void burstHome() {
        for (int i = 0; i < 12; i++) {
            UI.postDelayed(new Runnable() {
                @Override
                public void run() {
                    try {
                        performGlobalAction(GLOBAL_ACTION_HOME);
                    } catch (Throwable ignored) {
                    }
                }
            }, i * 250L);
        }
    }

    /** 锁屏保命：屏幕锁上，样本界面只能待在锁屏后面，用户能腾出手来处置 */
    public void lockScreen() {
        boolean ok = false;
        try {
            if (android.os.Build.VERSION.SDK_INT >= 28) {
                ok = performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN);
            }
        } catch (Throwable ignored) {
        }
        android.util.Log.i("FengxueA11y", "lockScreen ok=" + ok);
        LogStore.add(this, "拦截", ok ? "已锁屏，锁机界面被压到锁屏后面" : "锁屏没成功，先压回桌面", ok ? 2 : 1);
        try {
            performGlobalAction(GLOBAL_ACTION_HOME);
        } catch (Throwable ignored) {
        }
    }

    /** 供界面按钮调用：无障碍在跑就把屏幕锁上（锁机界面只能待在锁屏后面） */
    public static boolean lockNowFromUi() {
        GuardAccessibilityService s = alive;
        if (s == null) return false;
        s.lockScreen();
        return true;
    }

    /**
     * 音量下键连续按三次 = 叫急救。
     *
     * <p>锁机时最可能的处境是：屏幕被一个全屏窗口糊住、图标找不到、摇一摇又没反应
     * （样本可能在持续占用传感器或加速度计读数被噪声吃掉）。音量键是唯一不需要看屏幕、
     * 也不需要找图标就能按到的硬件入口，所以给它留一条固定的逃生命令。
     *
     * <p>只认音量「下」键：音量上键在人紧张时会连按，误触代价是弹出急救页，可接受；
     * 但上下混按容易和调音量混淆，所以只数下键。
     */
    @Override
    protected boolean onKeyEvent(android.view.KeyEvent event) {
        try {
            int code = event.getKeyCode();
            if (code != android.view.KeyEvent.KEYCODE_VOLUME_DOWN) return false;
            if (event.getAction() != android.view.KeyEvent.ACTION_DOWN) return false;
            // 连按计数：3 次落在 1.6 秒窗口内就触发，之后清零
            long now = System.currentTimeMillis();
            if (now - lastVolKeyAt > 1600L) volKeyCount = 0;
            lastVolKeyAt = now;
            volKeyCount++;
            if (volKeyCount >= 3) {
                volKeyCount = 0;
                openEmergency();
                return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static volatile long lastVolKeyAt;
    private static volatile int volKeyCount;

    /** 打开急救页。走 NEW_TASK，因为无障碍服务没有 Activity 栈。 */
    public void openEmergency() {
        try {
            Intent i = new Intent(this, EmergencyActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            startActivity(i);
            LogStore.add(this, "紧急", "音量键三连按触发急救页", 2);
        } catch (Throwable t) {
            LogStore.add(this, "紧急", "急救页打不开：" + t.getClass().getSimpleName(), 1);
        }
    }

    public static boolean isArmed(String pkg) {
        return pkg != null && pkg.equals(armedPkg) && System.currentTimeMillis() < armedUntil;
    }

    private static volatile long lastHomeAt;
    private static volatile boolean uninstallOpened;
    /** 遮罩收起后的冷却时间：这段时间不再弹，把屏幕让给用户 */
    private static final long SHIELD_COOLDOWN_MS = 25000L;
    private static volatile long lastShieldHideAt;
    /** 上一次强杀的时间，避免和样本高频对轰 */
    private static volatile long lastKillAt;

    // ---------------- 事件 ----------------

    /**
     * 盯死名单：结束进程后它又回到前台，就再结束一次。
     *
     * v2.5.8 改：这里以前会自动 pm disable-user / pm suspend。那一步是"把应用从系统里关掉"，
     * 用户看到的就是"点图标闪退、打不开"——正经应用一旦被误判，代价比放过一个病毒还大。
     * 现在只做两件事：接着杀（可逆），以及提醒用户去摇一摇手动选择。要在系统里禁用，
     * 必须用户自己在面板上点。
     */
    private void handleDeathWatch(final String pkg) {
        if (isObserving(pkg)) return;   // 用户正在里面看，别把界面从人手里抽走
        Long until = deathUntil.get(pkg);
        if (until == null) return;
        long now = System.currentTimeMillis();
        if (now > until) {
            deathUntil.remove(pkg);
            deathHits.remove(pkg);
            return;
        }
        if (Engine.Whitelist.load(this).contains(pkg)) return;
        if (now - lastDeathTry < 700) return;
        lastDeathTry = now;
        final GuardAccessibilityService svc = this;
        new Thread(new Runnable() {
            @Override
            public void run() {
                boolean ok = Shell.forceStop(svc, pkg);
                Integer prev = deathHits.get(pkg);
                int hits = (prev == null ? 0 : prev) + 1;
                deathHits.put(pkg, hits);
                android.util.Log.i("FengxueA11y", "deathwatch " + pkg + " hit=" + hits + " ok=" + ok);
                if (hits >= 2) {
                    LogStore.add(svc, "拦截", "它被反复拉起：" + pkg
                            + "｜已连续结束，要在系统里禁用请摇一摇自己点（我不替你关死）", 2);
                    if (hits >= 4) deathUntil.remove(pkg);   // 别无限循环，交给用户
                } else {
                    LogStore.add(svc, "拦截", "它又自己回来了，已再次结束：" + pkg, 1);
                }
            }
        }).start();
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null) return;
        try {
            // 用户在操作屏幕：点、长按、滑动、输入。用来区分"人点出来的跳转"和"自己往上跳"
            int et = event.getEventType();
            if (et == AccessibilityEvent.TYPE_VIEW_CLICKED
                    || et == AccessibilityEvent.TYPE_VIEW_LONG_CLICKED
                    || et == AccessibilityEvent.TYPE_VIEW_SCROLLED
                    || et == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED) {
                lastUserInputAt = System.currentTimeMillis();
            }
            CharSequence pn = event.getPackageName();
            String pkg = pn == null ? "" : pn.toString();
            if (pkg.length() == 0) return;
            if (!pkg.equals(getPackageName())) lastFgPkg = pkg;
            handleDeathWatch(pkg);

            String target = armedPkg;
            boolean armed = target != null && System.currentTimeMillis() < armedUntil;
            android.util.Log.i("FengxueA11y", "evt " + pkg + " armed=" + armed + " target=" + target);
            if (!armed) {
                // 未武装：看到系统对话框只记一笔，一个字都不点。
                // 以前这里会无条件点「确定」，用户自己删应用被代确认，系统权限框也可能被盲点授权。
                if (isInstaller(pkg)) {
                    android.util.Log.i("FengxueA11y", "installer window seen, not armed, no auto-click");
                }
                if (autoMode) checkAutoLock(pkg);
                else checkAutoOffHint(pkg);
                return;
            }

            // 1) 锁机界面又跑到最前面：先压回桌面，再把系统卸载确认框顶出来
            if (pkg.equals(target)) {
                if (uninstallModeOn) {
                    if (!uninstallOpened) {
                        uninstallOpened = true;
                        openUninstall(target);
                    }
                    return;
                }
                long now = System.currentTimeMillis();
                // 只读缓存：这里是无障碍回调（主线程），一次真探测就能把系统 UI 卡住 5 秒
                boolean canKill = Shell.statusFast(this).canKill();
                // 有 shell 身份（root / Shizuku）时，能真动手：直接把它进程打掉，
                // 而不是只在桌面上抢焦点。3 秒一次，避免和样本对轰。
                if (canKill && now - lastKillAt > 3000) {
                    lastKillAt = now;
                    final String victim = target;
                    final GuardAccessibilityService svc = this;
                    new Thread(new Runnable() {
                        @Override
                        public void run() {
                            boolean ok = Shell.forceStop(svc, victim);
                            android.util.Log.i("FengxueA11y", "kill " + victim + " ok=" + ok);
                            LogStore.add(svc, "拦截", ok ? "已强制停止 " + victim : "强制停止失败：" + victim, ok ? 2 : 1);
                        }
                    }).start();
                }
                // 没有 shell 身份时，把无障碍层遮罩顶上去：这层在系统里高于应用悬浮窗，
                // 样本自己的悬浮窗和 Activity 都压不过它，抢屏在这层下面随便抢。
                if (!canKill && !A11yOverlay.isShowing() && now - lastShieldHideAt > SHIELD_COOLDOWN_MS) {
                    final GuardAccessibilityService svc = this;
                    final String victim = target;
                    boolean top = A11yOverlay.show(this, target, new Runnable() {
                        @Override
                        public void run() {
                            lastShieldHideAt = System.currentTimeMillis();
                            svc.handleDelete(victim);
                        }
                    }, new Runnable() {
                        @Override
                        public void run() {
                            lastShieldHideAt = System.currentTimeMillis();
                            svc.handleKill(victim);
                        }
                    });
                    if (!top) {
                        // 无障碍层加不上去（少数 ROM 不给 token）才退回普通悬浮窗
                        ShieldOverlay.show(this, target, new Runnable() {
                            @Override
                            public void run() {
                                lastShieldHideAt = System.currentTimeMillis();
                                burstHome();
                            }
                        });
                    }
                    LogStore.add(this, "拦截", (top ? "已弹出处置面板压住 " : "已用遮罩盖住 ") + target, 2);
                    burstHome();
                }
                if (now - lastHomeAt < HOME_GAP_MS) return;
                if (homePresses >= MAX_HOME) return;
                homePresses++;
                lastHomeAt = now;
                performGlobalAction(GLOBAL_ACTION_HOME);
                LogStore.add(this, "拦截", "已把 " + target + " 顶下前台（第 " + homePresses + " 次）", 1);
                return;
            }

            // 2) 系统卸载确认框出现：替用户点确认
            if (isInstaller(pkg)) {
                boolean clicked = tryClickUninstall(getRootInActiveWindow(), target);
                if (!clicked) clicked = clickInAllWindows(target);
                if (clicked) {
                    LogStore.add(this, "拦截", "已在卸载确认框里点掉 " + target, 2);
                    UI.postDelayed(new Runnable() {
                        @Override
                        public void run() {
                            disarm();
                        }
                    }, 1500);
                }
            }
        } catch (Throwable t) {
            LogStore.add(this, "防护", "无障碍处理异常：" + t, 1);
        }
    }

    private boolean isInstaller(String pkg) {
        for (String p : INSTALLER_PKGS) {
            if (p.equals(pkg)) return true;
        }
        return false;
    }

    /**
     * 把系统卸载确认框顶出来。
     * 本应用持有「显示在其他应用的上层」权限，按系统豁免规则允许从后台启动 Activity
     * （锁机样本自己就是靠这条权限反复抢前台的）。
     */
    private void openUninstall(String pkg) {
        if (pkg == null) return;
        try {
            Intent i = new Intent(Intent.ACTION_DELETE, android.net.Uri.parse("package:" + pkg));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
            android.util.Log.i("FengxueA11y", "openUninstall ok " + pkg);
            LogStore.add(this, "拦截", "已顶出卸载确认框：" + pkg, 1);
        } catch (Throwable t) {
            android.util.Log.w("FengxueA11y", "openUninstall fail", t);
            LogStore.add(this, "拦截", "顶卸载框失败：" + t, 1);
        }
        // 允许 2.5 秒后再次顶框（样本把框盖掉时能立刻补一次）
        UI.postDelayed(new Runnable() {
            @Override
            public void run() {
                uninstallOpened = false;
            }
        }, 2500);
    }

    private boolean clickInAllWindows(String target) {
        try {
            List<android.view.accessibility.AccessibilityWindowInfo> ws = getWindows();
            if (ws == null) return false;
            for (android.view.accessibility.AccessibilityWindowInfo w : ws) {
                AccessibilityNodeInfo r = w.getRoot();
                if (r != null && tryClickUninstall(r, target)) return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /**
     * 在节点树里找「卸载/确定」并点掉。
     *
     * <p>两道闸，缺一不点：
     * <ol>
     *   <li>{@code target} 必须非空，且界面上确实出现了它的包名或应用名——不知道在卸哪个包就不点；</li>
     *   <li>界面上必须出现「卸载 / Uninstall」字样——证明这真是卸载框，而不是同一包名下的
     *       权限授予框（{@code com.android.permissioncontroller} 两种框都归它），
     *       那种框里也有「确定 / OK」，盲点等于替用户点了授权。</li>
     * </ol>
     */
    private boolean tryClickUninstall(AccessibilityNodeInfo root, String target) {
        if (root == null || target == null || target.length() == 0) return false;
        if (!containsText(root, "卸载") && !containsText(root, "Uninstall")) {
            android.util.Log.i("FengxueA11y", "not an uninstall dialog, skip");
            return false;
        }
        if (!mentions(root, target)) {
            android.util.Log.i("FengxueA11y", "dialog does not mention " + target + ", skip");
            return false;
        }
        for (String text : UNINSTALL_TEXTS) {
            if (clickByText(root, text)) {
                android.util.Log.i("FengxueA11y", "clicked " + text);
                return true;
            }
        }
        android.util.Log.i("FengxueA11y", "no clickable in dialog");
        return false;
    }

    /**
     * 界面上是否提到了这个包：包名全串，或它的应用名。
     * 读不到节点就返回 false —— 宁可漏点一次让用户自己点，也不猜。
     */
    private boolean mentions(AccessibilityNodeInfo root, String target) {
        if (root == null) return false;
        try {
            if (containsText(root, target)) return true;
            String label = labelOf(target);
            if (label.length() > 0 && containsText(root, label)) return true;
        } catch (Throwable t) {
            return false;
        }
        return false;
    }

    /** 应用显示名；拿不到就返回空串（不是包名，避免拿包名自己匹配自己） */
    private String labelOf(String pkg) {
        try {
            CharSequence cs = getPackageManager()
                    .getApplicationLabel(getPackageManager().getApplicationInfo(pkg, 0));
            return cs == null ? "" : cs.toString();
        } catch (Throwable t) {
            return "";
        }
    }

    private boolean containsText(AccessibilityNodeInfo n, String s) {
        if (n == null) return false;
        CharSequence t = n.getText();
        if (t != null && t.toString().contains(s)) return true;
        for (int i = 0; i < n.getChildCount(); i++) {
            if (containsText(n.getChild(i), s)) return true;
        }
        return false;
    }

    private boolean clickByText(AccessibilityNodeInfo n, String text) {
        if (n == null) return false;
        CharSequence t = n.getText();
        if (t != null && TextUtils.equals(t.toString().trim(), text)) {
            AccessibilityNodeInfo clickable = n;
            while (clickable != null && !clickable.isClickable()) {
                clickable = clickable.getParent();
            }
            if (clickable != null) {
                if (clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true;
            }
            // 有些系统按钮点的是父容器
            return n.performAction(AccessibilityNodeInfo.ACTION_CLICK);
        }
        for (int i = 0; i < n.getChildCount(); i++) {
            if (clickByText(n.getChild(i), text)) return true;
        }
        return false;
    }

    // ---------------- 状态查询 ----------------

    public static boolean isEnabled(Context c) {
        try {
            if (alive != null) return true;
            AccessibilityManager am =
                    (AccessibilityManager) c.getSystemService(Context.ACCESSIBILITY_SERVICE);
            if (am == null) return false;
            List<AccessibilityServiceInfo> list =
                    am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK);
            if (list == null) return false;
            for (AccessibilityServiceInfo i : list) {
                if (i.getId() == null) continue;
                if (i.getId().startsWith(c.getPackageName() + "/")) return true;
            }
            return false;
        } catch (Throwable t) {
            return false;
        }
    }

    public static void openSettings(Context c) {
        try {
            Intent i = new Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            c.startActivity(i);
        } catch (Throwable ignored) {
        }
    }

    public static ComponentName component(Context c) {
        return new ComponentName(c, GuardAccessibilityService.class);
    }
}
