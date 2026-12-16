package com.naiwa.guard;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.net.VpnService;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 急救页：为「屏幕被抢占 / 应用打不开」这类场景准备的逃生门。
 *
 * <p>v2.6.2 重排：以前这一页的顺序是「开 DNS 过滤 → 全盘深查 → 断网」，
 * 那是按「外传型事件」设计的。锁机样本不需要网络，DNS 和断网对它零影响；
 * 全盘 scanSuspects 要十几到几十秒，人在被糊住的屏幕前等不了这么久，会直接长按电源键重启。
 *
 * <p>现在按「抢回操作权」排：
 * <ol>
 *   <li>立刻锁屏 / 压回桌面——先让用户重新看得见自己的手机；</li>
 *   <li>一秒内定位「正在占屏的包」，再补上持设备管理员、持无障碍的包，最多三个，逐个轻量评估；</li>
 *   <li>处置：结束进程、解除设备管理员、卸载，有 shell 直接做，没 shell 给可点的深链；</li>
 *   <li>断网放最后，而且是可选动作——对锁机无意义，只在"它在回传"时才用得上。</li>
 * </ol>
 */
public class EmergencyActivity extends Activity {

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService pool = Executors.newSingleThreadExecutor();

    private LinearLayout steps;
    private LinearLayout results;
    private TextView headline;
    private TextView subline;
    private TextView stepDns;
    private TextView stepNet;
    private TextView stepScan;
    private Button blockBtn;
    private Button restoreBtn;

    private boolean netBlocked = false;
    private volatile boolean scanning = false;
    private volatile boolean finished = false;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true);
            setTurnScreenOn(true);
        } else {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                    | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON);
        }
        buildUi();
        ShakeDetector.buzzPattern(this);
        LogStore.add(this, "急救", "急救模式已触发", 2);
        startSeizeScreen();
        startFastTriage();
    }

    // ---------- ① 抢回屏幕 ----------

    /**
     * 第一件事不是查杀，是让用户重新拿到操作权。
     * 无障碍在跑就用 GLOBAL_ACTION_LOCK_SCREEN 把抢屏界面压到锁屏后面；压不动就退回桌面。
     */
    private void startSeizeScreen() {
        boolean ok = GuardAccessibilityService.lockNowFromUi();
        if (ok) {
            setStep(stepDns, "① 抢回屏幕", "已锁屏：抢屏界面被压到锁屏后面，解锁后就是你的桌面", 0xFF7BE495);
            headline.setText("屏幕已抢回");
            subline.setText("先处理占屏应用，再决定要不要断网");
        } else {
            setStep(stepDns, "① 抢回屏幕", "无障碍守护没在跑，锁不了屏——请打开「无障碍守护」后重进本页", 0xFFFF8A80);
            headline.setText("没能抢回屏幕");
            subline.setText("没有无障碍权限就压不住抢屏界面，请先按返回键，去防护页打开无障碍守护");
        }
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xFF2B0A0A, 0xFF16060A, 0xFF0A0A0C});
        root.setBackground(bg);
        root.setFitsSystemWindows(true);
        int p = Ui.dp(this, 22);
        root.setPadding(p, Ui.dp(this, 34), p, p);

        TextView tag = Ui.text(this, "EMERGENCY", 11, 0xFFFF8A80, true);
        tag.setLetterSpacing(0.28f);
        root.addView(tag);

        headline = Ui.text(this, "急救模式：先把屏幕抢回来", 26, Color.WHITE, true);
        LinearLayout.LayoutParams hlp = Ui.match();
        hlp.topMargin = Ui.dp(this, 8);
        headline.setLayoutParams(hlp);
        root.addView(headline);

        subline = Ui.text(this, "先抢屏，再定位占屏的那个，最后才断网", 13, 0xFFB9A5A5, false);
        LinearLayout.LayoutParams slp = Ui.match();
        slp.topMargin = Ui.dp(this, 6);
        subline.setLayoutParams(slp);
        root.addView(subline);

        steps = new LinearLayout(this);
        steps.setOrientation(LinearLayout.VERTICAL);
        steps.setBackground(Ui.round(0x1AFFFFFF, Ui.dp(this, 14), 0x33FFFFFF));
        int sp = Ui.dp(this, 16);
        steps.setPadding(sp, sp, sp, sp);
        LinearLayout.LayoutParams stlp = Ui.match();
        stlp.topMargin = Ui.dp(this, 20);
        steps.setLayoutParams(stlp);

        stepDns = stepRow("① 抢回屏幕", "准备中…");
        stepScan = stepRow("② 锁定正在占屏的应用", "准备中…");
        steps.addView(stepDns);
        steps.addView(stepScan);
        stepNet = stepRow("③ 断网（可选）", "对锁机无意义，只在它回传数据时才用");
        steps.addView(stepNet);
        root.addView(steps);

        ScrollView sv = new ScrollView(this);
        results = new LinearLayout(this);
        results.setOrientation(LinearLayout.VERTICAL);
        sv.addView(results);
        LinearLayout.LayoutParams svlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        svlp.topMargin = Ui.dp(this, 14);
        root.addView(sv, svlp);

        blockBtn = Ui.button(this, "③ 断网：阻断全部外传流量（可选）", 0xFFB3261E);
        LinearLayout.LayoutParams blp = Ui.match();
        blockBtn.setLayoutParams(blp);
        blockBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (netBlocked) {
                    toastAndRestore();
                } else {
                    requestBlockAll();
                }
            }
        });
        root.addView(blockBtn);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rlp = Ui.match();
        rlp.topMargin = Ui.dp(this, 10);
        row.setLayoutParams(rlp);

        restoreBtn = Ui.button(this, "恢复网络", 0xFF3A3A42);
        restoreBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                restoreNetwork();
            }
        });
        Button close = Ui.button(this, "关闭", 0xFF3A3A42);
        close.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        LinearLayout.LayoutParams half = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        half.rightMargin = Ui.dp(this, 8);
        row.addView(restoreBtn, half);
        row.addView(close, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(row);

        setContentView(root);
        // 处置页最怕被恶意悬浮窗盖住后做点击劫持
        Ui.protectWindow(getWindow());
        Ui.protectTouch(root);
    }

    private TextView stepRow(String title, String initial) {
        TextView t = Ui.text(this, title + "\n" + initial, 13, 0xFFE8DDDD, false);
        LinearLayout.LayoutParams lp = Ui.match();
        lp.topMargin = Ui.dp(this, 8);
        t.setLayoutParams(lp);
        return t;
    }

    private void setStep(TextView v, String title, String state, int color) {
        v.setText(title + "\n" + state);
        v.setTextColor(color);
    }

    // ---------- ① DNS 过滤 ----------
    private void startDnsStep() {
        Intent prep = VpnService.prepare(this);
        if (prep != null) {
            startActivityForResult(prep, 21);
            setStep(stepNet, "③ 断网（可选）", "等待系统授权 VPN…", 0xFFFFC046);
            return;
        }
        Intent i = new Intent(this, DnsFilterService.class);
        i.setAction(DnsFilterService.ACTION_START);
        try {
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(i);
            else startService(i);
        } catch (Throwable t) {
            setStep(stepNet, "③ 断网（可选）", "启动失败：" + t.getClass().getSimpleName(), 0xFFFF8A80);
            return;
        }
        setStep(stepNet, "③ 断网（可选）",
                "已开启 · 规则 " + (DnsFilterService.rules == null ? "加载中" : DnsFilterService.rules.blockCount() + " 条")
                        + " · 广告/追踪/恶意域名解析即拦", 0xFF7BE495);
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == 21) {
            if (res == RESULT_OK) startDnsStep();
            else setStep(stepNet, "③ 断网（可选）", "未授权 VPN，DNS 过滤无法开启", 0xFFFF8A80);
        } else if (req == 22) {
            if (res == RESULT_OK) startBlockAll();
            else setStep(stepNet, "③ 断网（可选）", "未授权 VPN，无法断网", 0xFFFF8A80);
        }
    }

    // ---------- ② 一秒定位占屏应用，最多补两个特权包 ----------

    /** 一个候选：包名 + 为什么它在候选里 */
    private static final class Cand {
        final String pkg;
        final String why;
        Engine.App app;

        Cand(String pkg, String why) {
            this.pkg = pkg;
            this.why = why;
        }
    }

    /**
     * 不再全盘 scanSuspects。急救只要三个包就够：正在占屏的那个，加上持设备管理员、
     * 持无障碍的——锁机类样本一定落在这三类里，其余留给事后全盘扫描。
     */
    private void startFastTriage() {
        if (scanning) return;
        scanning = true;
        pool.execute(new Runnable() {
            @Override
            public void run() {
                final List<Cand> cands = collectCandidates();
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        setStep(stepScan, "② 锁定正在占屏的应用",
                                cands.isEmpty()
                                        ? "没找到正在占屏或持有特权组件的第三方应用"
                                        : "锁定 " + cands.size() + " 个候选，正在评估…",
                                0xFFFFC046);
                    }
                });
                for (Cand c : cands) {
                    try {
                        android.content.pm.PackageInfo pi = EmergencyActivity.this.getPackageManager()
                                .getPackageInfo(c.pkg, android.content.pm.PackageManager.GET_PERMISSIONS
                                        | android.content.pm.PackageManager.GET_SIGNATURES);
                        boolean sys = pi.applicationInfo != null
                                && (pi.applicationInfo.flags & android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0;
                        c.app = Engine.evaluate(EmergencyActivity.this, pi, sys);
                    } catch (Throwable ignored) {
                    }
                }
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        scanning = false;
                        finished = true;
                        renderCandidates(cands);
                    }
                });
            }
        });
    }

    private List<Cand> collectCandidates() {
        List<Cand> out = new ArrayList<Cand>();
        java.util.Set<String> seen = new java.util.HashSet<String>();
        String self = getPackageName();

        // 1) 正在占屏的那个：一秒内就能拿到，不用扫
        try {
            FrontApp.Info cur = FrontApp.current(this);
            if (cur != null && cur.pkg != null && !cur.pkg.equals(self)) {
                out.add(new Cand(cur.pkg, "刚才在占屏"));
                seen.add(cur.pkg);
            }
        } catch (Throwable ignored) {
        }

        // 2) 持设备管理员的：锁机样本常靠它挡住卸载
        try {
            android.app.admin.DevicePolicyManager dpm = (android.app.admin.DevicePolicyManager)
                    getSystemService(Context.DEVICE_POLICY_SERVICE);
            List<android.content.ComponentName> admins = dpm == null ? null : dpm.getActiveAdmins();
            if (admins != null) {
                for (android.content.ComponentName cn : admins) {
                    String p = cn.getPackageName();
                    if (p == null || p.equals(self) || !seen.add(p)) continue;
                    out.add(new Cand(p, "持设备管理员"));
                }
            }
        } catch (Throwable ignored) {
        }

        // 3) 持无障碍的：杀完又回来，多半靠它
        try {
            android.view.accessibility.AccessibilityManager am =
                    (android.view.accessibility.AccessibilityManager)
                            getSystemService(Context.ACCESSIBILITY_SERVICE);
            List<android.accessibilityservice.AccessibilityServiceInfo> es =
                    am == null ? null : am.getEnabledAccessibilityServiceList(
                            android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_ALL_MASK);
            if (es != null) {
                for (android.accessibilityservice.AccessibilityServiceInfo i : es) {
                    String id = i.getId();
                    if (id == null) continue;
                    int slash = id.indexOf('/');
                    String p = slash > 0 ? id.substring(0, slash) : id;
                    if (p.equals(self) || !seen.add(p)) continue;
                    out.add(new Cand(p, "持无障碍"));
                }
            }
        } catch (Throwable ignored) {
        }

        // 急救只处理前三个：多出来的留给事后全盘扫描，不在被锁的屏幕上排队
        return out.size() > 3 ? out.subList(0, 3) : out;
    }

    private void renderCandidates(List<Cand> cands) {
        if (cands.isEmpty()) {
            setStep(stepScan, "② 锁定正在占屏的应用",
                    "没锁到占屏/特权应用。如果屏幕仍被糊住，用下方的「锁屏」再抢一次", 0xFF7BE495);
            headline.setText("没有锁定到可疑应用");
            subline.setText("屏幕已经抢回来了，剩下的交给事后全盘扫描");
            return;
        }
        setStep(stepScan, "② 锁定正在占屏的应用",
                "锁定 " + cands.size() + " 个候选，点一个处理", 0xFFFF6B6B);
        headline.setText("锁定 " + cands.size() + " 个候选");
        subline.setText("有 shell 就直接结束进程 / 解除管理员；没有就打开系统页面让你点");
        results.removeAllViews();
        for (Cand c : cands) results.addView(candRow(c));
    }

    private View candRow(final Cand c) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(Ui.round(0x1AFFFFFF, Ui.dp(this, 12), 0x33FFFFFF));
        int p = Ui.dp(this, 14);
        box.setPadding(p, p, p, p);
        LinearLayout.LayoutParams lp = Ui.match();
        lp.topMargin = Ui.dp(this, 10);
        box.setLayoutParams(lp);

        String label = c.pkg;
        if (c.app != null) label = c.app.label;
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.addView(Ui.text(this, label, 15, Color.WHITE, true),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        top.addView(Ui.badge(this, c.app == null ? "?" : c.app.score + " " + c.app.level,
                c.app == null ? 0xFF6B7280 : Rules.levelColor(c.app.score, c.app.level)));
        box.addView(top);

        TextView sub = Ui.text(this, c.why + " · " + c.pkg, 12.5f, 0xFFD9C9C9, false);
        LinearLayout.LayoutParams slp = Ui.match();
        slp.topMargin = Ui.dp(this, 6);
        sub.setLayoutParams(slp);
        box.addView(sub);

        box.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showEmergencyActions(c);
            }
        });
        return box;
    }

    /** 急救处置：结束进程 / 解除设备管理员 / 卸载，有 shell 直接做，没 shell 走深链 */
    private void showEmergencyActions(final Cand c) {
        StringBuilder sb = new StringBuilder();
        sb.append("包名：").append(c.pkg).append('\n');
        sb.append("为什么在候选里：").append(c.why).append('\n');
        if (c.app != null) {
            sb.append("评分：").append(c.app.score).append("（").append(c.app.level).append("）\n");
            if (!c.app.hits.isEmpty()) sb.append("首要命中：").append(c.app.hits.get(0).text).append('\n');
        }
        sb.append("\n先结束进程（可逆），卸不掉再解除设备管理员，最后才卸载。");

        new AlertDialog.Builder(this)
                .setTitle(c.app == null ? c.pkg : c.app.label)
                .setMessage(sb.toString())
                .setItems(new String[]{"结束它的进程", "解除设备管理员", "卸载它", "只是锁屏保命"},
                        new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface d, int w) {
                                if (w == 0) killNow(c);
                                else if (w == 1) removeAdmin(c.pkg);
                                else if (w == 2) uninstall(c.pkg);
                                else GuardAccessibilityService.lockNowFromUi();
                            }
                        })
                .setNegativeButton("关闭", null)
                .show();
    }

    private void killNow(final Cand c) {
        toast("正在结束 " + c.pkg + "…");
        pool.execute(new Runnable() {
            @Override
            public void run() {
                final boolean can = Shell.status(EmergencyActivity.this).canKill();
                boolean ok = false;
                if (can) {
                    Shell.dropA11y(EmergencyActivity.this, c.pkg);
                    ok = Shell.forceStop(EmergencyActivity.this, c.pkg, true);
                }
                final boolean f = ok;
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        toast(f ? "已结束进程；它要是再回来，再点一次" : "没有 shell 身份，只能压回后台");
                        if (!can) {
                            // 没有 shell 时给一条真的能点的路，而不是只写"请到设置里手动"
                            openAppDetail(c.pkg);
                        }
                    }
                });
            }
        });
    }

    /** 解除设备管理员：有 shell 直接 dpm，没 shell 跳到系统的设备管理器页 */
    private void removeAdmin(final String pkg) {
        pool.execute(new Runnable() {
            @Override
            public void run() {
                boolean done = false;
                if (Shell.status(EmergencyActivity.this).canKill()) {
                    List<android.content.ComponentName> admins = null;
                    try {
                        android.app.admin.DevicePolicyManager dpm = (android.app.admin.DevicePolicyManager)
                                getSystemService(Context.DEVICE_POLICY_SERVICE);
                        admins = dpm == null ? null : dpm.getActiveAdmins();
                    } catch (Throwable ignored) {
                    }
                    if (admins != null) {
                        for (android.content.ComponentName cn : admins) {
                            if (!pkg.equals(cn.getPackageName())) continue;
                            String cmd = "dpm remove-active-admin " + cn.flattenToString();
                            String r = Shell.exec(EmergencyActivity.this, cmd);
                            android.util.Log.i("FengxueEmg", cmd + " -> " + r);
                            done = r != null && !r.toLowerCase().contains("error")
                                    && !r.toLowerCase().contains("fail");
                        }
                    }
                }
                final boolean f = done;
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        if (f) toast("已解除 " + pkg + " 的设备管理员，现在可以卸载了");
                        else openAdminSettings(pkg);
                    }
                });
            }
        });
    }

    private void openAdminSettings(String pkg) {
        toast("没有 shell 身份，帮你打开系统的设备管理器页，点「取消激活」");
        try {
            Intent i = new Intent("android.settings.DEVICE_ADMIN_SETTINGS");
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Throwable t) {
            openAppDetail(pkg);
        }
    }

    private void openAppDetail(String pkg) {
        try {
            Intent i = new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + pkg));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Throwable t) {
            toast("打不开应用详情页：" + t.getClass().getSimpleName());
        }
    }

    private void uninstall(final String pkg) {
        pool.execute(new Runnable() {
            @Override
            public void run() {
                if (Shell.status(EmergencyActivity.this).canKill()) {
                    final boolean ok = Shell.uninstall(EmergencyActivity.this, pkg, true);
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            toast(ok ? "已卸载 " + pkg : "卸载失败：它可能还占着设备管理员，先解除再卸");
                        }
                    });
                } else {
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            try {
                                Intent i = new Intent(Intent.ACTION_DELETE, Uri.parse("package:" + pkg));
                                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                                startActivity(i);
                            } catch (Throwable ignored) {
                            }
                        }
                    });
                }
            }
        });
    }

    private void toast(String s) {
        android.widget.Toast.makeText(this, s, android.widget.Toast.LENGTH_SHORT).show();
    }

    // ---------- ③ 断网 ----------
    private void requestBlockAll() {
        Intent prep = VpnService.prepare(this);
        if (prep != null) {
            startActivityForResult(prep, 22);
            return;
        }
        startBlockAll();
    }

    private void startBlockAll() {
        Intent i = new Intent(this, DnsFilterService.class);
        i.setAction(DnsFilterService.ACTION_EMERGENCY);
        try {
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(i);
            else startService(i);
        } catch (Throwable ignored) {
        }
        netBlocked = true;
        blockBtn.setText("解除断网（回到 DNS 过滤）");
        blockBtn.setBackground(Ui.round(0xFF1E8E3E, Ui.dp(this, 10), 0));
        LogStore.add(this, "紧急", "已开启全量断网（全部流量阻断）", 2);
        ui.postDelayed(new Runnable() {
            @Override
            public void run() {
                setStep(stepNet, "③ 断网（可选）",
                        "已全量断网：任何应用都无法联网，包括回传数据", 0xFFFF8A80);
            }
        }, 600);
    }

    private void toastAndRestore() {
        restoreNetwork();
    }

    private void restoreNetwork() {
        Intent i = new Intent(this, DnsFilterService.class);
        i.setAction(DnsFilterService.ACTION_START);   // 回到只做 DNS 过滤
        try {
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(i);
            else startService(i);
        } catch (Throwable ignored) {
        }
        netBlocked = false;
        blockBtn.setText("③ 断网：阻断全部外传流量（可选）");
        blockBtn.setBackground(Ui.round(0xFFB3261E, Ui.dp(this, 10), 0));
        LogStore.add(this, "紧急", "已解除断网，恢复 DNS 过滤", 0);
        setStep(stepNet, "③ 断网（可选）", "已恢复为 DNS 过滤模式，正常上网", 0xFF7BE495);
    }

    @Override
    public void onBackPressed() {
        if (scanning) {
            new AlertDialog.Builder(this)
                    .setTitle("排查还在进行")
                    .setMessage("现在关闭会中断排查，确定退出？")
                    .setPositiveButton("退出", new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface d, int w) {
                            finish();
                        }
                    })
                    .setNegativeButton("继续排查", null)
                    .show();
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        pool.shutdownNow();
    }
}