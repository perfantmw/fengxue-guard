package com.naiwa.guard;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.ProgressDialog;
import android.app.admin.DevicePolicyManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.net.VpnService;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {

    private static final int REQ_PICK_APK = 1101;
    private static final String[] TAB_NAMES = new String[]{"抓蛙", "守门", "权限", "工具", "急救", "体检"};
    private static final int TAB_COUNT = 6;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService pool = Executors.newFixedThreadPool(3);

    private FrameLayout content;
    private final TextView[] tabViews = new TextView[TAB_COUNT];
    private int current = -1;

    private View pageScan, pageGuard, pagePerm, pageEmergency, pageCheck, pageLog;
    private ShakeDetector shake;

    // 查杀页
    private LinearLayout scanResults;
    private Button scanButton;
    private ProgressBar scanProgress;
    private TextView scanState;
    private TextView scanSummary;
    private volatile boolean scanning = false;
    private long lastScanTime = 0;
    /** 上一次查杀的完整结果，批量加白名单要用 */
    private volatile List<Engine.App> lastAll = null;

    // 防护页
    private TextView guardState;
    private TextView guardBlocked;
    private TextView guardRules;
    private Button guardToggle;
    private LinearLayout guardRecent;

    // 体检页
    private LinearLayout checkList;
    private Button checkButton;

    // 日志页
    private LinearLayout logList;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        registerShizukuCallback();
        // 先把执行后端探测预热起来：后面页面和面板都只读缓存，不再等这 5 秒
        Shell.warm(this);
        buildShell();
        select(0);
        if (Build.VERSION.SDK_INT >= 33) {
            if (checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 2);
            }
        }
        if (getIntent() != null && getIntent().getStringExtra("focus") != null) {
            select(0);
            toast("抓到一只奶蛙，已跳到抓蛙页");
        }
        if (getIntent() != null && getIntent().getStringExtra("focus_pkg") != null) {
            select(1);
            toast("已定位：" + getIntent().getStringExtra("focus_pkg"));
        }
        if (getIntent() != null && getIntent().getBooleanExtra("test_overlay", false)) {
            OverlayAlert.showPanel(this, "顶层处置面板自测",
                    "这条是从悬浮窗画出来的，层级高于任何应用的 Activity。",
                    new String[]{"知道了"}, new Runnable[]{null}, false, 10000);
        }
        if (getIntent() != null && getIntent().getBooleanExtra("test_a11y", false)) {
            String p = getIntent().getStringExtra("target");
            GuardAccessibilityService.showTestOverlay(p == null ? "com.fengxue.dummy4" : p);
        }
        // arm_pkg / uninstall_pkg / kill_pkg / auto 这些特权参数已经不在这里处理：
        // 本 Activity 必须 exported 供启动器使用，谁都能给它发 Intent。
        // 现在统一走不导出的 GuardCmdActivity。
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        android.util.Log.i("FengxueOverlay", "onNewIntent " + (intent == null ? "null"
                : ("overlay=" + intent.getBooleanExtra("test_overlay", false))));
        if (intent == null) return;
        if (intent.getStringExtra("focus_pkg") != null) {
            select(1);
            toast("已定位：" + intent.getStringExtra("focus_pkg"));
        }
        if (intent.getBooleanExtra("test_overlay", false)) {
            OverlayAlert.showPanel(this, "顶层处置面板自测",
                    "这条是从悬浮窗画出来的，层级高于任何应用的 Activity。",
                    new String[]{"知道了"}, new Runnable[]{null}, false, 10000);
        }
        if (intent.getBooleanExtra("test_a11y", false)) {
            String p = intent.getStringExtra("target");
            GuardAccessibilityService.showTestOverlay(p == null ? "com.fengxue.dummy4" : p);
        }
        // 特权参数见 GuardCmdActivity：这里不再接 arm_pkg / uninstall_pkg / kill_pkg / auto
    }

    private void buildShell() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Ui.BG);
        root.setFitsSystemWindows(true);

        // 顶部标题
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0xFFB87700, 0xFFE7A200, 0xFFFFC93A});
        header.setBackground(g);
        int hp = Ui.dp(this, 20);
        header.setPadding(hp, Ui.dp(this, 22), hp, Ui.dp(this, 18));
        LinearLayout hTop = new LinearLayout(this);
        hTop.setOrientation(LinearLayout.HORIZONTAL);
        hTop.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout hText = new LinearLayout(this);
        hText.setOrientation(LinearLayout.VERTICAL);
        TextView t = Ui.text(this, "奶蛙防护", 23, Color.WHITE, true);
        hText.addView(t);
        TextView st = Ui.text(this, "本机抓蛙 · DNS 守门 · 奶蛙体检", 12, 0xFFFFF0C4, false);
        LinearLayout.LayoutParams stlp = Ui.match();
        stlp.topMargin = Ui.dp(this, 4);
        st.setLayoutParams(stlp);
        hText.addView(st);
        hTop.addView(hText, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        android.widget.ImageView avatar = new android.widget.ImageView(this);
        avatar.setImageResource(R.mipmap.ic_launcher);
        avatar.setScaleType(android.widget.ImageView.ScaleType.CENTER_CROP);
        avatar.setBackground(Ui.round(0x33FFFFFF, Ui.dp(this, 10), 0));
        LinearLayout.LayoutParams avlp = new LinearLayout.LayoutParams(Ui.dp(this, 62), Ui.dp(this, 62));
        avlp.leftMargin = Ui.dp(this, 12);
        avatar.setLayoutParams(avlp);
        avatar.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                android.widget.Toast.makeText(MainActivity.this,
                        "奶蛙看着你，它什么都不想做，只想被你养着", android.widget.Toast.LENGTH_SHORT).show();
            }
        });
        hTop.addView(avatar);
        header.addView(hTop);
        root.addView(header, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        // Tab
        LinearLayout tabRow = new LinearLayout(this);
        tabRow.setOrientation(LinearLayout.HORIZONTAL);
        tabRow.setBackgroundColor(Color.WHITE);
        for (int i = 0; i < TAB_COUNT; i++) {
            final int idx = i;
            TextView tv = Ui.text(this, TAB_NAMES[i], 13.5f, Ui.SUB, true);
            tv.setGravity(Gravity.CENTER);
            tv.setPadding(0, Ui.dp(this, 13), 0, Ui.dp(this, 13));
            tv.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    select(idx);
                }
            });
            tabRow.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            tabViews[i] = tv;
        }
        root.addView(tabRow);

        content = new FrameLayout(this);
        root.addView(content, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);
        Ui.protectWindow(getWindow());
        Ui.protectTouch(root);
    }

    private void select(int i) {
        if (current == i) return;
        current = i;
        for (int k = 0; k < TAB_COUNT; k++) {
            tabViews[k].setTextColor(k == i ? Ui.ACCENT : Ui.SUB);
            tabViews[k].setBackgroundColor(k == i ? 0xFFFFF3CC : Color.WHITE);
        }
        content.removeAllViews();
        View v;
        if (i == 0) {
            if (pageScan == null) pageScan = buildScanPage();
            v = pageScan;
            refreshScanHeader();
        } else if (i == 1) {
            pageGuard = buildGuardPage();
            v = pageGuard;
            refreshGuardPage();
        } else if (i == 2) {
            pagePerm = buildPermPage();
            v = pagePerm;
        } else if (i == 3) {
            v = buildToolPage();
        } else if (i == 4) {
            pageEmergency = buildEmergencyPage();
            v = pageEmergency;
            refreshEmergencyPage();
        } else {
            if (pageCheck == null) pageCheck = buildCheckPage();
            v = pageCheck;
        }
        content.addView(v, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
    }

    // ================= 查杀 =================

    private View buildScanPage() {
        final ScrollView sv = new ScrollView(this);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int p = Ui.dp(this, 14);
        box.setPadding(p, p, p, Ui.dp(this, 28));
        sv.addView(box);

        LinearLayout card = Ui.card(this);
        card.addView(Ui.title(this, "本机抓蛙"));
        TextView d = Ui.sub(this, "引擎：权限画像 " + Rules.PERMS.length + " 项 + DEX 特征码 "
                + Rules.TOKENS.length + " 条 + 危险组合 " + Rules.COMBOS.length + " 组。\n"
                + "门控计分：DexClassLoader、exec 这类「能力」单独不定罪，必须有短信/无障碍/通知监听/注入等"
                + "「控制链路」证据才升级；无控制链路时最高 35 分。");
        LinearLayout.LayoutParams dlp = Ui.match();
        dlp.topMargin = Ui.dp(this, 6);
        d.setLayoutParams(dlp);
        card.addView(d);

        scanButton = Ui.button(this, "开始抓蛙", Ui.ACCENT);
        LinearLayout.LayoutParams blp = Ui.match();
        blp.topMargin = Ui.dp(this, 14);
        scanButton.setLayoutParams(blp);
        scanButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startScan();
            }
        });
        card.addView(scanButton);

        Button pick = Ui.button(this, "挑一只 APK 验验", 0xFF2A2E36);
        LinearLayout.LayoutParams pkp = Ui.match();
        pkp.topMargin = Ui.dp(this, 8);
        pick.setLayoutParams(pkp);
        pick.setTextSize(13.5f);
        pick.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("*/*");
                i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{
                        "application/vnd.android.package-archive", "application/octet-stream"});
                try {
                    startActivityForResult(i, REQ_PICK_APK);
                } catch (Throwable t) {
                    toast("系统没有文件选择器");
                }
            }
        });
        card.addView(pick);

        scanProgress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        scanProgress.setMax(100);
        scanProgress.setVisibility(View.GONE);
        LinearLayout.LayoutParams plp = Ui.match();
        plp.topMargin = Ui.dp(this, 12);
        scanProgress.setLayoutParams(plp);
        card.addView(scanProgress);

        scanState = Ui.sub(this, "");
        LinearLayout.LayoutParams slp = Ui.match();
        slp.topMargin = Ui.dp(this, 8);
        scanState.setLayoutParams(slp);
        card.addView(scanState);

        scanSummary = Ui.text(this, "", 13, Ui.TEXT, true);
        LinearLayout.LayoutParams sulp = Ui.match();
        sulp.topMargin = Ui.dp(this, 6);
        scanSummary.setLayoutParams(sulp);
        card.addView(scanSummary);

        Button batchBtn = Ui.button(this, "批量收养（一次勾多个）", 0xFF0F766E);
        LinearLayout.LayoutParams bwlp = Ui.match();
        bwlp.topMargin = Ui.dp(this, 10);
        batchBtn.setLayoutParams(bwlp);
        batchBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showBatchWhitelist();
            }
        });
        card.addView(batchBtn);

        box.addView(card);

        scanResults = new LinearLayout(this);
        scanResults.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams rlp = Ui.match();
        rlp.topMargin = Ui.dp(this, 12);
        box.addView(scanResults, rlp);
        return sv;
    }

    private void refreshScanHeader() {
        if (scanState == null) return;
        if (scanning) return;
        if (lastScanTime == 0) {
            scanState.setText("还没抓过。这机器上可能到处是奶蛙，先抓一遍。");
        } else {
            SimpleDateFormat f = new SimpleDateFormat("MM-dd HH:mm", Locale.CHINA);
            scanState.setText("上次查杀：" + f.format(new Date(lastScanTime)));
        }
    }

    private void startScan() {
        if (scanning) return;
        scanning = true;
        scanResults.removeAllViews();
        scanSummary.setText("");
        scanButton.setEnabled(false);
        scanButton.setText("正在抓…");
        scanProgress.setVisibility(View.VISIBLE);
        scanProgress.setProgress(0);
        scanState.setText("正在枚举已安装应用…");

        pool.execute(new Runnable() {
            @Override
            public void run() {
                final List<Engine.App> list = Engine.scanInstalled(MainActivity.this,
                        new Engine.Progress() {
                            @Override
                            public void onProgress(final int done, final int total, final String label) {
                                ui.post(new Runnable() {
                                    @Override
                                    public void run() {
                                        if (total > 0) scanProgress.setProgress(done * 100 / total);
                                        scanState.setText("正在检查 " + label + "（" + done + "/" + total + "）");
                                    }
                                });
                            }
                        }, true);
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        scanning = false;
                        lastScanTime = System.currentTimeMillis();
                        scanButton.setEnabled(true);
                        scanButton.setText("再抓一次");
                        scanProgress.setVisibility(View.GONE);
                        renderScanResults(list);
                    }
                });
            }
        });
    }

    private void renderScanResults(List<Engine.App> all) {
        lastAll = all;
        int danger = 0, warn = 0, safe = 0;
        List<Engine.App> risky = new ArrayList<Engine.App>();
        for (Engine.App a : all) {
            if ("木马".equals(a.level) || "高危".equals(a.level)) danger++;
            else if ("可疑".equals(a.level) || "注意".equals(a.level)) warn++;
            else safe++;
            if (a.score >= 25) risky.add(a);
        }
        LogStore.setScanned(this, all.size());
        LogStore.add(this, "查杀", "扫描 " + all.size() + " 个应用，发现 " + risky.size() + " 个需处理", risky.isEmpty() ? 0 : 1);
        scanState.setText("扫描完成，共 " + all.size() + " 个用户应用");
        scanSummary.setText("木马/高危 " + danger + " · 可疑/注意 " + warn + " · 安全/工具 " + safe);
        scanSummary.setTextColor(danger > 0 ? Ui.DANGER : (warn > 0 ? Ui.WARN : Ui.OK));

        if (risky.isEmpty()) {
            LinearLayout c = Ui.card(this);
            c.addView(Ui.text(this, "这机器挺干净，一只奶蛙都没抓到", 15, Ui.OK, true));
            c.addView(Ui.sub(this, "已按 " + (Rules.PERMS.length + Rules.TOKENS.length + Rules.COMBOS.length)
                    + " 条规则逐项比对；工具类应用（文件管理器、终端、浏览器、root 工具）"
                    + "因缺少控制链路证据，不计入风险项。"));
            LinearLayout.LayoutParams lp = Ui.match();
            lp.topMargin = Ui.dp(this, 12);
            scanResults.addView(c, lp);
            return;
        }
        for (final Engine.App a : risky) {
            scanResults.addView(buildAppRow(a));
        }
    }

    private View buildAppRow(final Engine.App a) {
        LinearLayout c = Ui.card(this);
        LinearLayout.LayoutParams clp = Ui.match();
        clp.topMargin = Ui.dp(this, 10);
        c.setLayoutParams(clp);

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        TextView name = Ui.text(this, a.label, 15.5f, Ui.TEXT, true);
        TextView pkg = Ui.sub(this, a.pkg);
        left.addView(name);
        left.addView(pkg);
        top.addView(left, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        top.addView(Ui.badge(this, a.level + " " + a.score, Rules.levelColor(a.score, a.level)));
        c.addView(top);

        String first = a.hits.isEmpty() ? "无命中" : a.hits.get(0).text;
        TextView f = Ui.sub(this, "首要风险：" + first);
        LinearLayout.LayoutParams flp = Ui.match();
        flp.topMargin = Ui.dp(this, 8);
        f.setLayoutParams(flp);
        c.addView(f);

        c.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showDetail(a);
            }
        });
        // 长按放行：判危险不等于要立刻处置，用户有权把它加进白名单不再管
        c.setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                new AlertDialog.Builder(MainActivity.this)
                        .setTitle(a.label)
                        .setMessage("把它加入白名单？加入后查杀和自动处置都不再管它。")
                        .setPositiveButton("加入白名单", new android.content.DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(android.content.DialogInterface d, int w) {
                                Engine.Whitelist.add(MainActivity.this, a.pkg);
                                toast("已加入白名单，不再提示");
                                if (!scanning) startScan();
                            }
                        })
                        .setNegativeButton("算了", null)
                        .show();
                return true;
            }
        });
        return c;
    }

    /** 白名单管理：列出条目，点一条就把它移出去 */
    /**
     * 被我禁用/挂起过的应用，在这里一键恢复。
     * 被 disable 的应用图标会从桌面直接消失，很多人第一反应就是"它是不是把我应用卸了"，
     * 所以必须给一个看得见、点得到的恢复入口。
     */
    /** 黑名单查杀：只读扫描，结果回界面，由用户点处置 */
    private void showVirusScan() {
        final VirusDb.Data db = VirusDb.load(this);
        if (db.isEmpty()) {
            toast("名单是空的，先长按这个按钮加一条包名");
            return;
        }
        toast("正在比对 " + db.total() + " 条规则…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                final java.util.List<VirusScanner.Hit> hits = VirusScanner.scan(MainActivity.this);
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        showVirusHits(hits);
                    }
                });
            }
        }, "virus-scan").start();
    }

    private void showVirusHits(final java.util.List<VirusScanner.Hit> hits) {
        if (hits.isEmpty()) {
            toast("没有命中：这台机器上没装着名单里的应用");
            return;
        }
        String[] items = new String[hits.size()];
        for (int i = 0; i < hits.size(); i++) {
            VirusScanner.Hit h = hits.get(i);
            items[i] = (h.certain ? "● " : "○ ") + h.label + "（" + h.pkg + "）\n    " + h.why;
        }
        new AlertDialog.Builder(this)
                .setTitle("命中 " + hits.size() + " 个，点一个处置\n● 确定病毒　○ 可疑")
                .setItems(items, new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int which) {
                        showVirusHitActions(hits.get(which));
                    }
                })
                .setNegativeButton("关闭", null)
                .show();
    }

    private void showVirusHitActions(final VirusScanner.Hit h) {
        new AlertDialog.Builder(this)
                .setTitle(h.label + "\n" + h.pkg + "\n" + h.why)
                .setItems(new String[]{"结束它的进程", "卸载它（有 shell 直接卸，没有就打开系统卸载）", "加进白名单（以后不报它）"},
                        new android.content.DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(android.content.DialogInterface d, int which) {
                                if (which == 0) virusKill(h.pkg);
                                else if (which == 1) virusUninstall(h.pkg);
                                else {
                                    Engine.Whitelist.add(MainActivity.this, h.pkg);
                                    toast("已加入白名单：" + h.pkg);
                                    refreshAegis();
                                }
                            }
                        })
                .show();
    }

    private void virusKill(final String pkg) {
        toast("正在结束 " + pkg + "…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                boolean ok = false;
                if (Shell.status(MainActivity.this).canKill()) {
                    Shell.dropA11y(MainActivity.this, pkg);
                    ok = Shell.forceStop(MainActivity.this, pkg, true);
                }
                final boolean f = ok;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        toast(f ? "已结束进程（它可能自己回来，再来一次）" : "结束失败：没连 shell，或者它被系统保护着");
                    }
                });
            }
        }, "virus-kill").start();
    }

    private void virusUninstall(final String pkg) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                if (Shell.status(MainActivity.this).canKill()) {
                    final boolean ok = Shell.uninstall(MainActivity.this, pkg, true);
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            toast(ok ? "已卸载 " + pkg : "卸载失败：可能它占了设备管理员，先去系统里取消");
                        }
                    });
                } else {
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            try {
                                Intent i = new Intent(Intent.ACTION_DELETE, android.net.Uri.parse("package:" + pkg));
                                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                                startActivity(i);
                            } catch (Throwable t) {
                                toast("打开卸载界面失败：" + t.getClass().getSimpleName());
                            }
                        }
                    });
                }
            }
        }, "virus-uninstall").start();
    }

    /** 长按查杀按钮：加一条包名，或管理已手动加的条目 */
    private void showAddVirusRule() {
        new AlertDialog.Builder(this)
                .setTitle("黑名单条目")
                .setItems(new String[]{"加一条包名", "查看 / 删除手动加的条目"}, new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int which) {
                        if (which == 0) showAddVirusPkg();
                        else showManualVirusRules();
                    }
                })
                .show();
    }

    private void showAddVirusPkg() {
        final EditText et = new EditText(this);
        et.setHint("com.example.app");
        et.setTextSize(14);
        new AlertDialog.Builder(this)
                .setTitle("加一条包名（只精确匹配包名）")
                .setView(et)
                .setPositiveButton("确定病毒", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        String p = et.getText().toString().trim();
                        if (p.isEmpty()) return;
                        boolean added = VirusDb.addPkg(MainActivity.this, p, true);
                        toast(added ? "已加进确定库：" + p : "这条已经在库里了");
                        refreshAegis();
                    }
                })
                .setNeutralButton("可疑", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        String p = et.getText().toString().trim();
                        if (p.isEmpty()) return;
                        boolean added = VirusDb.addPkg(MainActivity.this, p, false);
                        toast(added ? "已加进可疑库：" + p : "这条已经在库里了");
                        refreshAegis();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showManualVirusRules() {
        final java.util.List<String> items = VirusDb.manualPkgs(this);
        if (items.isEmpty()) {
            toast("还没手动加过条目（种子条目随包发布，删不掉）");
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("点一条删除（种子条目不在这个列表里）")
                .setItems(items.toArray(new String[0]), new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int which) {
                        String p = items.get(which);
                        boolean ok = VirusDb.removePkg(MainActivity.this, p);
                        toast(ok ? "已删除：" + p : "删除失败");
                        refreshAegis();
                    }
                })
                .setNegativeButton("关闭", null)
                .show();
    }

    private void showDisabled() {
        // 纯本地读：PackageManager 就能看出当前用户下哪些应用被禁用，不需要 shell
        final java.util.List<String> pkgs = new java.util.ArrayList<>();
        final java.util.List<String> labels = new java.util.ArrayList<>();
        try {
            android.content.pm.PackageManager pm = getPackageManager();
            for (android.content.pm.ApplicationInfo ai : pm.getInstalledApplications(0)) {
                if (ai.enabled) continue;
                if (ai.packageName.equals(getPackageName())) continue;
                String lb;
                try {
                    lb = pm.getApplicationLabel(ai).toString();
                } catch (Throwable t) {
                    lb = ai.packageName;
                }
                pkgs.add(ai.packageName);
                labels.add(lb + "\n" + ai.packageName);
            }
        } catch (Throwable t) {
            toast("读取失败：" + t);
            return;
        }
        if (pkgs.isEmpty()) {
            toast("没有被禁用或挂起的应用");
            return;
        }
        final boolean can = Shell.statusFast(this).canKill();
        new AlertDialog.Builder(this)
                // setMessage 和 setItems 会互相覆盖，说明就放进标题，列表留给应用
                .setTitle("已禁用 / 已挂起（" + pkgs.size() + " 个）\n"
                        + (can ? "被禁用 ≠ 被卸载，点一个就能恢复" : "被禁用 ≠ 被卸载；没有 shell 身份时点一条，我帮你跳到系统设置页自己打开"))
                .setItems(labels.toArray(new String[0]), new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int which) {
                        final String p = pkgs.get(which);
                        new Thread(new Runnable() {
                            @Override
                            public void run() {
                                if (!Shell.status(MainActivity.this).canKill()) {
                                    // 没有 shell 也别把门焊死：直接把用户送到那个应用自己的设置页
                                    runOnUiThread(new Runnable() {
                                        @Override
                                        public void run() {
                                            toast("没有 shell 身份，帮你打开「" + p + "」的设置页，点「启用」就行");
                                            try {
                                                Intent i = new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
                                                i.setData(android.net.Uri.parse("package:" + p));
                                                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                                                startActivity(i);
                                            } catch (Throwable t) {
                                                toast("跳转失败：" + t.getClass().getSimpleName());
                                            }
                                        }
                                    });
                                    return;
                                }
                                Shell.unsuspend(MainActivity.this, p);
                                boolean ok = Shell.enableUser(MainActivity.this, p);
                                final boolean f = ok;
                                runOnUiThread(new Runnable() {
                                    @Override
                                    public void run() {
                                        toast(f ? "已恢复：" + p : "恢复失败：" + p);
                                        refreshAegis();
                                    }
                                });
                            }
                        }).start();
                    }
                })
                .setNegativeButton("关闭", null)
                .show();
    }

    private void showWhitelist() {
        final java.util.Set<String> set = Engine.Whitelist.load(this);
        if (set.isEmpty()) {
            toast("白名单还是空的，先勾几个");
            showBatchWhitelist();
            return;
        }
        final String[] items = new java.util.ArrayList<String>(set).toArray(new String[0]);
        new AlertDialog.Builder(this)
                .setTitle("白名单（点一条移出）")
                .setItems(items, new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int which) {
                        Engine.Whitelist.remove(MainActivity.this, items[which]);
                        toast("已移出白名单：" + items[which]);
                        current = -1;
                        select(1);
                    }
                })
                .setPositiveButton("批量加入", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int which) {
                        showBatchWhitelist();
                    }
                })
                .setNegativeButton("关闭", null)
                .show();
    }

    /** 批量加入白名单：拿上次查杀结果做多选，支持全选 */
    private void showBatchWhitelist() {
        final List<Engine.App> all = lastAll;
        if (all == null || all.isEmpty()) {
            toast("先点「开始查杀」，跑完再回来就能批量勾选");
            return;
        }
        final java.util.Set<String> white = Engine.Whitelist.load(this);
        final List<Engine.App> cand = new ArrayList<Engine.App>();
        for (Engine.App a : all) if (!white.contains(a.pkg)) cand.add(a);
        if (cand.isEmpty()) {
            toast("这批应用都已经在白名单里了");
            return;
        }
        java.util.Collections.sort(cand, new java.util.Comparator<Engine.App>() {
            @Override
            public int compare(Engine.App x, Engine.App y) {
                return y.score - x.score;
            }
        });
        final String[] labels = new String[cand.size()];
        for (int i = 0; i < cand.size(); i++) {
            Engine.App a = cand.get(i);
            labels[i] = a.label + "（" + a.level + " " + a.score + "）";
        }
        final boolean[] checked = new boolean[cand.size()];
        AlertDialog.Builder b = new AlertDialog.Builder(this);
        b.setTitle("批量加入白名单（" + cand.size() + " 个可选）");
        b.setMultiChoiceItems(labels, checked, new android.content.DialogInterface.OnMultiChoiceClickListener() {
            @Override
            public void onClick(android.content.DialogInterface d, int which, boolean isChecked) {
                checked[which] = isChecked;
            }
        });
        b.setPositiveButton("加入", new android.content.DialogInterface.OnClickListener() {
            @Override
            public void onClick(android.content.DialogInterface d, int which) {
                int n = 0;
                for (int i = 0; i < checked.length; i++) {
                    if (!checked[i]) continue;
                    Engine.Whitelist.add(MainActivity.this, cand.get(i).pkg);
                    n++;
                }
                if (n == 0) {
                    toast("一个都没勾");
                    return;
                }
                toast("已加入 " + n + " 个，白名单现在 " + Engine.Whitelist.load(MainActivity.this).size() + " 个");
                current = -1;
                select(1);
            }
        });
        b.setNeutralButton("全选", null);
        b.setNegativeButton("取消", null);
        final AlertDialog dlg = b.create();
        dlg.setOnShowListener(new android.content.DialogInterface.OnShowListener() {
            @Override
            public void onShow(android.content.DialogInterface d) {
                dlg.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        for (int i = 0; i < checked.length; i++) {
                            checked[i] = true;
                            dlg.getListView().setItemChecked(i, true);
                        }
                    }
                });
            }
        });
        dlg.show();
    }

    private void showDetail(final Engine.App a) {
        StringBuilder sb = new StringBuilder();
        sb.append("包名：").append(a.pkg).append('\n');
        sb.append("版本：").append(a.version).append('\n');
        sb.append("评分：").append(a.score).append(" / 100（").append(a.level).append("）\n");
        if (a.sig.length() >= 16) sb.append("证书：").append(a.sig.substring(0, 16)).append("…\n");
        sb.append('\n');
        if (a.noHard) {
            sb.append("判定：未发现控制链路证据（短信回传 / 无障碍 / 通知监听 / Hook 注入），")
                    .append("按门控规则封顶 35 分。\n")
                    .append("下面的命中项都是「能力」，工具类应用合法使用，不构成恶意判定。\n\n");
        } else {
            int hard = 0;
            for (Rules.Hit h : a.hits) if (h.hard) hard++;
            sb.append("判定：命中 ").append(hard).append(" 项控制链路证据，按木马结构计分。\n\n");
        }
        if (a.hits.isEmpty()) sb.append("无命中项\n");
        int i = 0;
        for (Rules.Hit h : a.hits) {
            if (i++ >= 16) {
                sb.append("… 共 ").append(a.hits.size()).append(" 项\n");
                break;
            }
            sb.append(h.hard ? "· [硬证 +" : "· [能力 +").append(h.weight).append("] ")
                    .append(h.text).append('\n');
        }
        for (String n : a.extra) sb.append("· ").append(n).append('\n');

        // 调用链证据：从生命周期入口到敏感 API 的真实路径
        if (a.graph != null && !a.graph.chains.isEmpty()) {
            sb.append("\n可达调用链（入口 → 敏感 API）：\n");
            int shown = 0;
            for (DexGraph.Chain c : a.graph.chains) {
                if (shown++ >= 4) break;
                sb.append("[").append(c.tag).append("] ");
                for (int k = 0; k < c.steps.size(); k++) {
                    if (k > 0) sb.append(" → ");
                    sb.append(c.steps.get(k));
                }
                sb.append('\n');
            }
            if (a.graph.chains.size() > 4) {
                sb.append("… 另 ").append(a.graph.chains.size() - 4).append(" 条\n");
            }
        }

        new AlertDialog.Builder(this)
                .setTitle(a.label + " · " + a.level)
                .setMessage(sb.toString())
                .setPositiveButton("卸载", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        // 卸载不可逆，先问一次；别让人点错一下就没了
                        new AlertDialog.Builder(MainActivity.this)
                                .setTitle("确认卸载？")
                                .setMessage(a.pkg + "\n\n应用和它的数据会一起删掉，删了不能恢复。")
                                .setPositiveButton("确认卸载", new android.content.DialogInterface.OnClickListener() {
                                    @Override
                                    public void onClick(android.content.DialogInterface d2, int w2) {
                                        try {
                                            startActivity(new Intent(Intent.ACTION_DELETE, Uri.parse("package:" + a.pkg)));
                                        } catch (Throwable t) {
                                            toast("无法调起卸载：请到系统设置里手动处理");
                                        }
                                    }
                                })
                                .setNegativeButton("取消", null)
                                .show();
                    }
                })
                .setNeutralButton("打开看看", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        openAnyway(a);
                    }
                })
                .setNegativeButton("关闭", null)
                .show();
    }

    /**
     * 先让人进去看看。判定为危险的，我也不能替他把门焊死：
     * 如果它被我禁用/挂起过，先放开；再开 2 分钟观察窗口，这段时间不自动处置。
     */
    private void openAnyway(final Engine.App a) {
        // 恢复动作要真跑 pm 命令：放后台线程，别让"点进去看看"先卡 5 秒
        new Thread(new Runnable() {
            @Override
            public void run() {
                if (Shell.status(MainActivity.this).canKill()) {
                    Shell.enableUser(MainActivity.this, a.pkg);
                    Shell.unsuspend(MainActivity.this, a.pkg);
                }
            }
        }, "open-anyway").start();
        GuardAccessibilityService.observe(this, a.pkg, 120000L);
        Intent i = getPackageManager().getLaunchIntentForPackage(a.pkg);
        if (i == null) {
            toast("它没有可打开的界面（可能只是后台服务）");
            return;
        }
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            startActivity(i);
            toast("已临时放行 2 分钟：这期间它抢屏我也不拦，看完按返回退出");
        } catch (Throwable t) {
            toast("打不开：" + t);
        }
    }

    // ================= 防护 =================

    private View buildGuardPage() {
        ScrollView sv = new ScrollView(this);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int p = Ui.dp(this, 14);
        box.setPadding(p, p, p, Ui.dp(this, 28));
        sv.addView(box);

        LinearLayout card = Ui.card(this);
        card.addView(Ui.title(this, "DNS 守门"));
        guardState = Ui.sub(this, "");
        LinearLayout.LayoutParams glp = Ui.match();
        glp.topMargin = Ui.dp(this, 6);
        guardState.setLayoutParams(glp);
        card.addView(guardState);

        LinearLayout nums = new LinearLayout(this);
        nums.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams nlp = Ui.match();
        nlp.topMargin = Ui.dp(this, 14);
        nums.setLayoutParams(nlp);
        nums.addView(numBlock("累计拦截", guardBlocked = Ui.text(this, "0", 24, Ui.ACCENT, true)));
        nums.addView(numBlock("生效规则", guardRules = Ui.text(this, "0", 24, Ui.ACCENT, true)));
        card.addView(nums);

        guardToggle = Ui.button(this, "开启防护", Ui.ACCENT);
        LinearLayout.LayoutParams tlp = Ui.match();
        tlp.topMargin = Ui.dp(this, 16);
        guardToggle.setLayoutParams(tlp);
        guardToggle.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleGuard();
            }
        });
        card.addView(guardToggle);

        TextView note = Ui.sub(this, "原理：只把 10.111.0.2/32 这一个虚拟 DNS 地址的路由拉进 VPN，"
                + "其它流量完全不经过本程序，所以不影响网速、不劫持业务流量。\n"
                + "命中规则的域名直接返回 0.0.0.0，未命中的查询透传给上游 DNS 并做 60 秒缓存。");
        LinearLayout.LayoutParams nlp2 = Ui.match();
        nlp2.topMargin = Ui.dp(this, 12);
        note.setLayoutParams(nlp2);
        card.addView(note);
        box.addView(card);

        LinearLayout card2 = Ui.card(this);
        LinearLayout.LayoutParams c2lp = Ui.match();
        c2lp.topMargin = Ui.dp(this, 12);
        card2.setLayoutParams(c2lp);
        card2.addView(Ui.title(this, "实时守门"));
        card2.addView(Ui.sub(this, "新装 / 更新应用时自动查杀，命中风险规则直接推通知。\n"
                + "（真拦截安装需要设备管理器或 root，本程序不做防卸载、不拦截安装、不与其它安全软件对抗。）"));
        box.addView(card2);

        // ---------- 行为裁决（本地小模型 + 可选云端复核） ----------
        LinearLayout aegis = Ui.card(this);
        LinearLayout.LayoutParams aglp = Ui.match();
        aglp.topMargin = Ui.dp(this, 12);
        aegis.setLayoutParams(aglp);
        aegis.addView(Ui.title(this, "行为裁决 · 本地小模型"));
        aegisState = Ui.sub(this, "");
        LinearLayout.LayoutParams aslp = Ui.match();
        aslp.topMargin = Ui.dp(this, 6);
        aegisState.setLayoutParams(aslp);
        aegis.addView(aegisState);

        aegisToggle = Ui.button(this, "开启实时裁决", Ui.ACCENT_DARK);
        LinearLayout.LayoutParams atlp = Ui.match();
        atlp.topMargin = Ui.dp(this, 12);
        aegisToggle.setLayoutParams(atlp);
        aegisToggle.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleAegis();
            }
        });
        aegis.addView(aegisToggle);

        LinearLayout rowBtns = new LinearLayout(this);
        rowBtns.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rblp = Ui.match();
        rblp.topMargin = Ui.dp(this, 8);
        rowBtns.setLayoutParams(rblp);
        Button cloudBtn = Ui.button(this, "云端复核设置", 0xFF4B5563);
        LinearLayout.LayoutParams cblp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        cblp.rightMargin = Ui.dp(this, 6);
        cloudBtn.setLayoutParams(cblp);
        cloudBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showCloudDialog();
            }
        });
        rowBtns.addView(cloudBtn);
        Button permBtn = Ui.button(this, "授权存储", 0xFF4B5563);
        permBtn.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        permBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                askStorage();
            }
        });
        rowBtns.addView(permBtn);

        Button ovBtn = Ui.button(this, "悬浮窗", 0xFF4B5563);
        LinearLayout.LayoutParams ovlp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        ovlp.leftMargin = Ui.dp(this, 6);
        ovBtn.setLayoutParams(ovlp);
        ovBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (OverlayAlert.canDraw(MainActivity.this)) {
                    OverlayAlert.showPanel(MainActivity.this, "顶层处置面板已就绪",
                            "这条是从悬浮窗画出来的，层级高于任何应用的 Activity。\n拦截发生时即使风雪防护在后台也能立刻看到，并且按钮可以点。",
                            new String[]{"知道了"}, new Runnable[]{null}, false, 8000);
                } else {
                    OverlayAlert.requestPermission(MainActivity.this);
                    toast("请允许「显示在其他应用的上层」");
                }
            }
        });
        rowBtns.addView(ovBtn);
        aegis.addView(rowBtns);

        Button a11yBtn = Ui.button(this, "无障碍守护（无 root 也能顶掉锁机界面）", 0xFF4B5563);
        LinearLayout.LayoutParams al2 = Ui.match();
        al2.topMargin = Ui.dp(this, 8);
        a11yBtn.setLayoutParams(al2);
        a11yBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (GuardAccessibilityService.isEnabled(MainActivity.this)) {
                    toast("已开启。锁机样本抢前台时会被压回桌面");
                } else {
                    toast("在列表里找到「风雪防护」并打开");
                    GuardAccessibilityService.openSettings(MainActivity.this);
                }
            }
        });
        aegis.addView(a11yBtn);

        // 锁机急救：没有 root/Shizuku 时，唯一 100% 可靠的卸载方式是安全模式
        boolean safe = false;
        try {
            safe = getPackageManager().isSafeMode();
        } catch (Throwable ignored) {
        }
        TextView rescue = Ui.sub(this, safe
                ? "你现在就在安全模式：第三方应用不会自启。去 设置 → 应用 → 找到它 → 卸载，"
                + "卸完正常重启即可退出安全模式。"
                : "锁机样本靠不停启动界面占屏，系统卸载确认框存活不到 0.3 秒，点不到。\n"
                + "没有 root / Shizuku 时，干净卸载走安全模式：\n"
                + "1. 长按电源键 → 长按「关机」→ 提示「重新启动并进入安全模式」时确定\n"
                + "2. 重启后进 设置 → 应用，找到那个应用直接卸载（安全模式下它无法自启，"
                + "确认框能正常点）\n"
                + "3. 卸完正常重启，退出安全模式");
        LinearLayout.LayoutParams rlp2 = Ui.match();
        rlp2.topMargin = Ui.dp(this, 10);
        rescue.setLayoutParams(rlp2);
        rescue.setPadding(Ui.dp(this, 12), Ui.dp(this, 10), Ui.dp(this, 12), Ui.dp(this, 10));
        rescue.setBackground(Ui.round(0xFFF4F6FA, Ui.dp(this, 10), 0x22000000));
        aegis.addView(rescue);

        Button rescueBtn = Ui.button(this, "打开「设置 → 应用」", 0xFF4B5563);
        LinearLayout.LayoutParams rbl2 = Ui.match();
        rbl2.topMargin = Ui.dp(this, 8);
        rescueBtn.setLayoutParams(rbl2);
        rescueBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    Intent i = new Intent(android.provider.Settings.ACTION_APPLICATION_SETTINGS);
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(i);
                } catch (Throwable ignored) {
                }
            }
        });
        aegis.addView(rescueBtn);

        // Shizuku：不用 root，也不用点那个活不过 0.2 秒的系统卸载确认框
        Button shz = Ui.button(this, "授权 Shizuku（有就点这里，能一键击落）", 0xFF1F2937);
        LinearLayout.LayoutParams slp = Ui.match();
        slp.topMargin = Ui.dp(this, 8);
        shz.setLayoutParams(slp);
        shz.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Shell.invalidate();
                toast("正在检测 Shizuku…");
                // 探测会跑两条 shell 命令，主线程扛不住；探测完回主线程再决定说什么
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        final Shell.Status st = Shell.status(MainActivity.this, true);
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                afterShizukuProbe(st);
                            }
                        });
                    }
                }, "shizuku-probe").start();
            }
        });
        aegis.addView(shz);

        // 常驻守护：只认「同一个应用 6 秒内抢屏 3 次」这个锁机特征，不针对任何具体包
        final boolean autoOn = GuardAccessibilityService.isAuto(this);
        Button autoBtn = Ui.button(this,
                (autoOn ? "锁机自动处置：已开" : "锁机自动处置：关") + "（点一下切换）",
                autoOn ? 0xFF15803D : 0xFF374151);
        LinearLayout.LayoutParams alp = Ui.match();
        alp.topMargin = Ui.dp(this, 8);
        autoBtn.setLayoutParams(alp);
        autoBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                boolean now = !GuardAccessibilityService.isAuto(MainActivity.this);
                if (now && !GuardAccessibilityService.isEnabled(MainActivity.this)) {
                    toast("先开无障碍守护，不然没人盯着屏幕");
                    return;
                }
                GuardAccessibilityService.setAuto(MainActivity.this, now);
                toast(now ? "已开启：任何应用 6 秒内抢屏 3 次就当场处置" : "已关闭锁机自动处置");
                v.setBackground(Ui.round(now ? 0xFF15803D : 0xFF374151, Ui.dp(MainActivity.this, 10), 0));
                ((Button) v).setText((now ? "锁机自动处置：已开" : "锁机自动处置：关") + "（点一下切换）");
                refreshAegis();
            }
        });
        aegis.addView(autoBtn);

        // 白名单：进了这里的东西，查杀不再报、自动处置也不再碰
        java.util.Set<String> white = Engine.Whitelist.load(this);
        Button whiteBtn = Ui.button(this, "白名单管理（" + white.size() + " 个）", 0xFF0F766E);
        LinearLayout.LayoutParams wlp = Ui.match();
        wlp.topMargin = Ui.dp(this, 8);
        whiteBtn.setLayoutParams(wlp);
        whiteBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showWhitelist();
            }
        });
        aegis.addView(whiteBtn);

        // 被我禁用/挂起的应用在这里能一键恢复：禁用后图标会从桌面消失，很多人会以为是被卸载了
        Button disBtn = Ui.button(this, "已禁用 / 已挂起（点开可恢复）", 0xFF6B7280);
        LinearLayout.LayoutParams dlp = Ui.match();
        dlp.topMargin = Ui.dp(this, 8);
        disBtn.setLayoutParams(dlp);
        disBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showDisabled();
            }
        });
        aegis.addView(disBtn);

        // 黑名单查杀：按名单比对已安装应用，只报不杀；长按可以手动加一条包名
        final Button virusBtn = Ui.button(this, "病毒黑名单查杀（" + VirusDb.load(this).total() + " 条规则）", 0xFF7F1D1D);
        LinearLayout.LayoutParams vlp = Ui.match();
        vlp.topMargin = Ui.dp(this, 8);
        virusBtn.setLayoutParams(vlp);
        virusBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showVirusScan();
            }
        });
        virusBtn.setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                showAddVirusRule();
                return true;
            }
        });
        aegis.addView(virusBtn);

        TextView keepTip = Ui.sub(this, "Shizuku、Magisk / KernelSU / SukiSU、APatch、MM 管理器这些"
                + "权限工具，不管在不在白名单里都不会被自动处置——杀了它们等于自断后路。");
        LinearLayout.LayoutParams klp = Ui.match();
        klp.topMargin = Ui.dp(this, 8);
        keepTip.setLayoutParams(klp);
        aegis.addView(keepTip);

        aegis.addView(Ui.divider(this));
        aegis.addView(Ui.sub(this, "监视相册 / 下载 / 文档 / 视频 / Android 目录。检测到批量删除时先让本地模型判一次："
                + "用户自己动手（前台是相册、文件管理器）直接放行；判恶意且后端可用就强行停止应用再通知你。\n"
                + "模型：24 维特征 → 16 隐层 → 安全/可疑/恶意 三类，451 个参数，全部在你手机里跑。"));

        aegisRecent = new LinearLayout(this);
        aegisRecent.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams arlp = Ui.match();
        arlp.topMargin = Ui.dp(this, 10);
        aegis.addView(aegisRecent, arlp);
        box.addView(aegis);

        LinearLayout card3 = Ui.card(this);
        LinearLayout.LayoutParams c3lp = Ui.match();
        c3lp.topMargin = Ui.dp(this, 12);
        card3.setLayoutParams(c3lp);
        card3.addView(Ui.title(this, "最近抓到的"));
        guardRecent = new LinearLayout(this);
        guardRecent.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams rlp = Ui.match();
        rlp.topMargin = Ui.dp(this, 8);
        card3.addView(guardRecent, rlp);
        box.addView(card3);
        return sv;
    }

    private View numBlock(String label, TextView value) {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setGravity(Gravity.CENTER);
        l.addView(value, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView t = Ui.sub(this, label);
        l.addView(t);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        l.setLayoutParams(lp);
        return l;
    }

    private void toggleGuard() {
        if (DnsFilterService.running) {
            stopService(new Intent(this, DnsFilterService.class));
            DnsFilterService.running = false;
            toast("DNS 过滤已停止");
            refreshGuardPage();
            return;
        }
        Intent prep = VpnService.prepare(this);
        if (prep != null) {
            startActivityForResult(prep, 10);
        } else {
            startGuard();
        }
    }

    private void startGuard() {
        Intent i = new Intent(this, DnsFilterService.class);
        i.setAction(DnsFilterService.ACTION_START);
        try {
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(i);
            else startService(i);
        } catch (Throwable t) {
            startService(i);
        }
        toast("正在开启 DNS 过滤…");
        ui.postDelayed(new Runnable() {
            @Override
            public void run() {
                refreshGuardPage();
            }
        }, 900);
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == 10) {
            if (res == RESULT_OK) startGuard();
            else toast("未授权 VPN，DNS 过滤无法开启");
        } else if (req == REQ_PICK_APK) {
            handlePickedApk(res, data);
        }
    }

    private void refreshGuardPage() {
        if (guardState == null) return;
        boolean on = DnsFilterService.running;
        guardState.setText(on ? "运行中：所有 DNS 查询先经过本地规则匹配" : "未开启。开启后广告/追踪/恶意域名会在解析阶段被拦掉");
        guardState.setTextColor(on ? Ui.OK : Ui.SUB);
        guardToggle.setText(on ? "关闭防护" : "开启防护");
        guardToggle.setBackground(Ui.round(on ? Ui.DANGER : Ui.ACCENT, Ui.dp(this, 10), 0));
        guardBlocked.setText(String.valueOf(LogStore.blocked(this)));
        DomainRules r = DnsFilterService.rules;
        if (r == null) r = DomainRules.load(this);
        guardRules.setText(String.valueOf(r.blockCount()));

        if (guardRecent == null) return;
        guardRecent.removeAllViews();
        List<LogStore.Event> evs = LogStore.events(this);
        int n = 0;
        for (LogStore.Event e : evs) {
            if (!"拦截".equals(e.tag)) continue;
            guardRecent.addView(logRow(e));
            if (++n >= 8) break;
        }
        if (n == 0) guardRecent.addView(Ui.sub(this, "暂无拦截记录"));
        refreshAegis();
    }

    // ================= 行为裁决 =================

    private TextView aegisState;
    private Button aegisToggle;
    private LinearLayout aegisRecent;

    private void toggleAegis() {
        if (AegisService.running) {
            stopService(new Intent(this, AegisService.class));
            toast("已停止实时裁决");
        } else {
            if (!storageOk()) {
                askStorage();
                return;
            }
            Intent i = new Intent(this, AegisService.class);
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(i);
            else startService(i);
            toast("已开启，正在监视 " + BehaviorWatch.get(this).watchedDirs().length + " 个目录");
        }
        refreshAegis();
    }

    private void afterShizukuProbe(Shell.Status st) {
        if (!st.shizukuInstalled) {
            toast("没装 Shizuku。装它（或用 root）我才拿得到 shell 身份，才能绕开卸载确认框");
            return;
        }
        if (!st.shizukuAlive) {
            toast("Shizuku 装了但没在跑，先打开它授权一次");
            return;
        }
        if (st.canKill()) {
            toast("后端就绪：" + st.backend + "，可以直接击落");
            return;
        }
        // 服务端回 Permission Denial：就是还没在 Shizuku 里点允许，直接去弹授权框
        if (st.needPermission) {
            Shell.requestShizukuPermission();
            toast("还没授权，已在 Shizuku 里弹授权框，点「允许」");
            return;
        }
        // 授权过却还是不能用：把真正卡住的那一步说出来，别笼统甩一句"未授权"
        if (st.detail.length() > 0) {
            showShellDiag(st);
            return;
        }
        Shell.requestShizukuPermission();
        toast("已在 Shizuku 里弹授权，点允许；点完回到这里会自己刷新");
    }

    private void refreshAegis() {
        if (aegisState == null) return;
        boolean on = AegisService.running;
        TinyModel.load(this);
        // 状态只读缓存，缓存过期就在后台重探：这一页每次刷新都跑 su 探测会整页卡住
        Shell.Status st = Shell.statusFast(this);
        final boolean pending = st.detail.startsWith("正在检测");
        if (pending) {
            getWindow().getDecorView().postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (!isFinishing()) refreshAegis();
                }
            }, 1200);
        }
        StringBuilder sb = new StringBuilder();
        sb.append(on ? "运行中" : "未开启")
                .append(" · 监视 ").append(BehaviorWatch.get(this).watchedDirs().length).append(" 个目录\n");
        sb.append("模型：").append(TinyModel.note())
                .append("（").append(TinyModel.paramCount()).append(" 参数）\n");
        sb.append("执行后端：").append(st.text()).append('\n');
        sb.append("无障碍守护：").append(GuardAccessibilityService.isEnabled(this)
                ? "已开启，锁机时会用全屏遮罩盖住它，并按回桌面"
                : "未开启（没有 root/Shizuku 时，这是唯一能动手的通道）").append('\n');
        sb.append("云端复核：").append(CloudJudge.describe(this));
        sb.append("\n悬浮窗：").append(OverlayAlert.canDraw(this)
                ? "已授权，拦截时可直接弹到最上层" : "未授权，后台拦截只能发通知（Android 10+ 无法后台起界面）");
        aegisState.setText(sb.toString());
        aegisState.setTextColor(on ? (st.canKill() ? Ui.OK : Ui.WARN) : Ui.SUB);
        aegisToggle.setText(on ? "停止实时裁决" : "开启实时裁决");
        aegisToggle.setBackground(Ui.round(on ? Ui.DANGER : Ui.ACCENT_DARK, Ui.dp(this, 10), 0));

        if (aegisRecent == null) return;
        aegisRecent.removeAllViews();
        int n = 0;
        for (LogStore.Event e : LogStore.events(this)) {
            if (!"裁决".equals(e.tag) && !"拦截".equals(e.tag)) continue;
            aegisRecent.addView(logRow(e));
            if (++n >= 6) break;
        }
        if (n == 0) aegisRecent.addView(Ui.sub(this, "暂无裁决记录"));
    }

    private boolean storageOk() {
        if (Build.VERSION.SDK_INT >= 30) {
            return android.os.Environment.isExternalStorageManager();
        }
        return checkSelfPermission("android.permission.READ_EXTERNAL_STORAGE")
                == PackageManager.PERMISSION_GRANTED;
    }

    private void askStorage() {
        try {
            if (Build.VERSION.SDK_INT >= 30 && !android.os.Environment.isExternalStorageManager()) {
                Intent i = new Intent(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        Uri.parse("package:" + getPackageName()));
                startActivity(i);
                toast("请允许「所有文件访问」，否则看不到相册目录的删除事件");
                return;
            }
        } catch (Throwable ignored) {
        }
        if (Build.VERSION.SDK_INT >= 33) {
            requestPermissions(new String[]{
                    "android.permission.READ_MEDIA_IMAGES", "android.permission.READ_MEDIA_VIDEO"}, 31);
        } else {
            requestPermissions(new String[]{"android.permission.READ_EXTERNAL_STORAGE"}, 31);
        }
    }

    private void showCloudDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int p = Ui.dp(this, 16);
        box.setPadding(p, p, p, 0);

        final android.widget.CheckBox on = new android.widget.CheckBox(this);
        on.setText("启用云端复核（只在本地判可疑时调用）");
        on.setTextSize(13);
        on.setChecked(CloudJudge.enabled(this));
        box.addView(on);

        box.addView(Ui.sub(this, "接口地址（OpenAI 兼容，填到 /v1 即可，自动补 /chat/completions）"));
        final EditText base = new EditText(this);
        base.setHint("https://api.example.com/v1");
        base.setText(CloudJudge.base(this));
        base.setTextSize(13);
        box.addView(base);

        box.addView(Ui.sub(this, "API Key"));
        final EditText key = new EditText(this);
        key.setHint("sk-…");
        key.setText(CloudJudge.key(this));
        key.setTextSize(13);
        box.addView(key);

        box.addView(Ui.sub(this, "模型名"));
        final EditText model = new EditText(this);
        model.setHint("gpt-4o-mini");
        model.setText(CloudJudge.model(this));
        model.setTextSize(13);
        box.addView(model);

        TextView warn = Ui.sub(this, "· 密钥只存在本机 SharedPreferences，不上传别处\n"
                + "· 发出去的内容：包名、评分、24 维特征、事件摘要；不含文件内容与文件列表\n"
                + "· 不填就等于完全离线，本地模型照常工作");
        LinearLayout.LayoutParams wlp = Ui.match();
        wlp.topMargin = Ui.dp(this, 10);
        warn.setLayoutParams(wlp);
        box.addView(warn);

        new AlertDialog.Builder(this)
                .setTitle("云端复核")
                .setView(box)
                .setPositiveButton("保存", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        CloudJudge.save(MainActivity.this, on.isChecked(), base.getText().toString(),
                                key.getText().toString(), model.getText().toString());
                        toast("已保存");
                        refreshAegis();
                    }
                })
                .setNeutralButton("测试连接", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        CloudJudge.save(MainActivity.this, true, base.getText().toString(),
                                key.getText().toString(), model.getText().toString());
                        testCloud();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void testCloud() {
        final ProgressDialog pd = new ProgressDialog(this);
        pd.setMessage("正在请求模型…");
        pd.setCancelable(false);
        pd.show();
        new Thread(new Runnable() {
            @Override
            public void run() {
                float[] f = new float[TinyModel.N_IN];
                f[0] = 0.9f; f[1] = 0.9f; f[3] = 1f; f[9] = 1f; f[18] = 1f; f[19] = 1f;
                final CloudJudge.Result r = CloudJudge.ask(MainActivity.this,
                        CloudJudge.buildPrompt("com.test.sample", "测试样本", 78, f,
                                "10 秒内删除 18 个文件，峰值 6 个/秒，含照片/视频，熄屏期间"));
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        pd.dismiss();
                        if (r.ok()) {
                            new AlertDialog.Builder(MainActivity.this)
                                    .setTitle("连接正常 · " + r.ms + " ms")
                                    .setMessage("判定：" + TinyModel.label(r.cls) + "\n理由：" + r.reason)
                                    .setPositiveButton("知道了", null).show();
                        } else {
                            new AlertDialog.Builder(MainActivity.this)
                                    .setTitle("请求失败 · " + r.ms + " ms")
                                    .setMessage(r.error)
                                    .setPositiveButton("知道了", null).show();
                        }
                    }
                });
            }
        }).start();
    }

    // ================= 紧急 =================

    private Button shakeSwitch;
    private Button bgShakeSwitch;
    private final Button[] sensBtns = new Button[3];
    private android.widget.SeekBar shakeSens;
    private TextView shakeSensVal;

    private boolean prefOn(String key, boolean def) {
        return getSharedPreferences("fengxue", MODE_PRIVATE).getBoolean(key, def);
    }

    private void prefPut(String key, boolean v) {
        getSharedPreferences("fengxue", MODE_PRIVATE).edit().putBoolean(key, v).apply();
    }

    private View buildEmergencyPage() {
        ScrollView sv = new ScrollView(this);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int p = Ui.dp(this, 14);
        box.setPadding(p, p, p, Ui.dp(this, 28));
        sv.addView(box);

        // 立即执行
        LinearLayout c0 = Ui.card(this);
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0xFF7F1D1D, 0xFFB3261E});
        c0.setBackground(g);
        c0.addView(Ui.text(this, "紧急防护", 18, Color.WHITE, true));
        c0.addView(Ui.text(this, "手机被人引导装了一堆乱七八糟的 App、找不到该删哪个时：摇一摇，立刻认出"
                        + "当前正在前台的那个应用，弹窗问你要不要卸掉它。",
                12.5f, 0xFFFFD9D9, false));
        Button go = Ui.button(this, "立即试一次（识别前台应用）", 0xFF2B0A0A);
        LinearLayout.LayoutParams glp = Ui.match();
        glp.topMargin = Ui.dp(this, 14);
        go.setLayoutParams(glp);
        go.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(MainActivity.this, UninstallPromptActivity.class));
            }
        });
        c0.addView(go);

        Button deep = Ui.button(this, "深度处置：控制面查杀 + 一键断网", 0xFF4A1414);
        deep.setTextSize(13);
        LinearLayout.LayoutParams dlp = Ui.match();
        dlp.topMargin = Ui.dp(this, 8);
        deep.setLayoutParams(dlp);
        deep.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(MainActivity.this, EmergencyActivity.class));
            }
        });
        c0.addView(deep);

        // 锁屏保命：锁机界面再横，也只能待在锁屏后面，用户腾得出手来处置
        Button lock = Ui.button(this, "锁屏保命（把锁机界面压到锁屏后面）", 0xFF4A1414);
        lock.setTextSize(13);
        LinearLayout.LayoutParams llp = Ui.match();
        llp.topMargin = Ui.dp(this, 8);
        lock.setLayoutParams(llp);
        lock.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (GuardAccessibilityService.lockNowFromUi()) {
                    toast("已锁屏：锁机界面被压到锁屏后面，解锁回来就能点它");
                } else {
                    toast("无障碍没在跑，锁不了屏——先去防护页把「无障碍守护」打开");
                }
            }
        });
        c0.addView(lock);
        box.addView(c0);

        // 摇一摇
        LinearLayout c1 = Ui.card(this);
        LinearLayout.LayoutParams c1lp = Ui.match();
        c1lp.topMargin = Ui.dp(this, 12);
        c1.setLayoutParams(c1lp);
        c1.addView(Ui.title(this, "摇一摇触发"));
        c1.addView(Ui.sub(this, "轻摇一下手机，直接弹窗问你要不要卸载当前前台应用。"));

        // —— 实时读数：证明传感器到底有没有在跑 ——
        LinearLayout meterBox = new LinearLayout(this);
        meterBox.setOrientation(LinearLayout.VERTICAL);
        meterBox.setBackground(Ui.round(0xFF101318, Ui.dp(this, 12), 0));
        int mp = Ui.dp(this, 12);
        meterBox.setPadding(mp, mp, mp, mp);
        LinearLayout.LayoutParams mlp = Ui.match();
        mlp.topMargin = Ui.dp(this, 12);
        meterBox.setLayoutParams(mlp);

        LinearLayout meterHead = new LinearLayout(this);
        meterHead.setOrientation(LinearLayout.HORIZONTAL);
        meterHead.setGravity(Gravity.CENTER_VERTICAL);
        TextView meterTitle = Ui.text(this, "加速度实时读数", 13, 0xFFE6E9EF, true);
        meterHead.addView(meterTitle, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView meterState = Ui.text(this, "…", 11.5f, 0xFF8B93A1, false);
        meterHead.addView(meterState);
        meterBox.addView(meterHead);

        final TextView meterValue = Ui.text(this, "0.0 m/s²", 26, Ui.ACCENT, true);
        LinearLayout.LayoutParams mvlp = Ui.match();
        mvlp.topMargin = Ui.dp(this, 4);
        meterValue.setLayoutParams(mvlp);
        meterBox.addView(meterValue);

        final TextView meterHint = Ui.text(this, "摇一摇，这个数字会跳到十几甚至几十",
                11.5f, 0xFF6B7280, false);
        meterBox.addView(meterHint);

        final TextView meterBar = Ui.text(this, "0 / 3 次冲击", 12, 0xFF8B93A1, false);
        LinearLayout.LayoutParams mblp = Ui.match();
        mblp.topMargin = Ui.dp(this, 6);
        meterBar.setLayoutParams(mblp);
        meterBox.addView(meterBar);
        c1.addView(meterBox);

        if (!ShakeDetector.hasSensor(this)) {
            meterState.setText("无加速度计");
            meterState.setTextColor(0xFFD93025);
            meterHint.setText("这台设备没有报告加速度传感器，摇一摇不可用。");
        } else {
            meterState.setText("传感器已就绪");
            meterState.setTextColor(Ui.OK);
        }

        // 把传感器样本接到仪表上
        ShakeDetector.setMeter(new ShakeDetector.Meter() {
            @Override
            public void onSample(final float peakVal, final int hitCount, final float th) {
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        if (meterValue.getParent() == null) return;
                        meterValue.setText(String.format(Locale.US, "%.1f m/s²", peakVal));
                        int color = peakVal >= th ? 0xFFFF5A4E : (peakVal >= th * 0.6f ? 0xFFF5A623 : Ui.ACCENT);
                        meterValue.setTextColor(color);
                        meterHint.setText("阈值 " + String.format(Locale.US, "%.1f", th)
                                + " m/s²，超过就算一次冲击");
                        meterBar.setText(hitCount + " / 3 次冲击"
                                + (hitCount > 0 ? "  ← 快到了，再摇狠点" : ""));
                    }
                });
            }
        });

        if (!FrontApp.hasUsageAccess(this)) {
            LinearLayout warn = new LinearLayout(this);
            warn.setOrientation(LinearLayout.VERTICAL);
            warn.setBackground(Ui.round(0xFFFFF4E5, Ui.dp(this, 10), 0xFFF0C48A));
            int wp = Ui.dp(this, 12);
            warn.setPadding(wp, wp, wp, wp);
            LinearLayout.LayoutParams wlp = Ui.match();
            wlp.topMargin = Ui.dp(this, 12);
            warn.setLayoutParams(wlp);
            warn.addView(Ui.text(this, "还差一步：授权「使用情况访问」", 13.5f, 0xFF8A5A00, true));
            warn.addView(Ui.text(this, "没有这个权限就认不出当前前台应用，只能从最近使用列表里手动挑。",
                    12, 0xFF8A5A00, false));
            Button grant = Ui.button(this, "去授权", 0xFFE8890C);
            LinearLayout.LayoutParams gp = Ui.match();
            gp.topMargin = Ui.dp(this, 10);
            grant.setLayoutParams(gp);
            grant.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    try {
                        startActivity(FrontApp.usageAccessIntent());
                    } catch (Throwable t) {
                        toast("请在 设置 → 应用 → 特殊权限 里开启");
                    }
                }
            });
            warn.addView(grant);
            c1.addView(warn);
        } else {
            TextView ok = Ui.text(this, "✓ 已授权使用情况访问，可直接识别前台应用", 12, Ui.OK, false);
            LinearLayout.LayoutParams olp = Ui.match();
            olp.topMargin = Ui.dp(this, 10);
            ok.setLayoutParams(olp);
            c1.addView(ok);
        }

        shakeSwitch = Ui.button(this, "", Ui.ACCENT);
        LinearLayout.LayoutParams slp = Ui.match();
        slp.topMargin = Ui.dp(this, 12);
        shakeSwitch.setLayoutParams(slp);
        shakeSwitch.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                boolean on = !prefOn("shake_on", true);
                prefPut("shake_on", on);
                applyShakeState();
            }
        });
        c1.addView(shakeSwitch);

        c1.addView(Ui.divider(this));
        c1.addView(Ui.sub(this, "摇晃力度（阈值，单位 m/s²）：往左更灵敏、往右更难触发。"
                + "拖好后摇一下，上面「加速度实时读数」里超过这条线的次数够了才会弹窗。"));
        final TextView sensVal = Ui.text(this, "", 14, Ui.TEXT, true);
        LinearLayout.LayoutParams slp2 = Ui.match();
        slp2.topMargin = Ui.dp(this, 10);
        sensVal.setLayoutParams(slp2);
        c1.addView(sensVal);
        shakeSensVal = sensVal;

        final android.widget.SeekBar sk = new android.widget.SeekBar(this);
        // 1.0 ~ 8.0 m/s²，步进 0.1
        sk.setMax(70);
        LinearLayout.LayoutParams sklp = Ui.match();
        sklp.topMargin = Ui.dp(this, 4);
        sk.setLayoutParams(sklp);
        shakeSens = sk;
        sk.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(android.widget.SeekBar bar, int progress, boolean fromUser) {
                float th = (progress + 10) / 10f;
                sensVal.setText("阈值 " + String.format(Locale.US, "%.1f", th)
                        + " m/s²　·　" + ShakeDetector.levelName(th));
            }

            @Override
            public void onStartTrackingTouch(android.widget.SeekBar bar) {
            }

            @Override
            public void onStopTrackingTouch(android.widget.SeekBar bar) {
                float th = (bar.getProgress() + 10) / 10f;
                ShakeDetector.saveThreshold(MainActivity.this, th);
                restartShake();
                refreshEmergencyPage();
                toast("摇晃力度已设为 " + String.format(Locale.US, "%.1f", th) + " m/s²");
            }
        });
        c1.addView(sk);

        c1.addView(Ui.sub(this, "懒得拖就用快捷档："));
        LinearLayout sens = new LinearLayout(this);
        sens.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams sensLp = Ui.match();
        sensLp.topMargin = Ui.dp(this, 8);
        sens.setLayoutParams(sensLp);
        final float[] presets = new float[]{4.5f, 2.5f, 1.6f};
        String[] names = new String[]{"稳重（4.5）", "标准（2.5）", "灵敏（1.6）"};
        for (int i = 0; i < 3; i++) {
            final int idx = i;
            Button b = Ui.button(this, names[i], 0xFFE6E9EF);
            b.setTextColor(Ui.TEXT);
            b.setTextSize(12.5f);
            b.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    ShakeDetector.saveThreshold(MainActivity.this, presets[idx]);
                    restartShake();
                    refreshEmergencyPage();
                }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i < 2) lp.rightMargin = Ui.dp(this, 6);
            sens.addView(b, lp);
            sensBtns[i] = b;
        }
        c1.addView(sens);
        box.addView(c1);

        // 触发后的动作
        LinearLayout c2 = Ui.card(this);
        LinearLayout.LayoutParams c2lp = Ui.match();
        c2lp.topMargin = Ui.dp(this, 12);
        c2.setLayoutParams(c2lp);
        c2.addView(Ui.title(this, "触发后会做什么"));
        c2.addView(Ui.sub(this, "① 震动一下，立刻弹出确认窗\n"
                + "② 窗口里显示当前前台应用的图标、名字、包名\n"
                + "③ 顺手给它打分（权限 + DEX 特征码），删之前先知道它是什么货色\n"
                + "④ 你点「卸载」才进系统卸载页，点「取消」什么都不发生\n\n"
                + "如果认出的是桌面、系统界面或本应用，会自动退化成「最近使用」列表让你挑。"));
        box.addView(c2);

        // 后台监听
        LinearLayout c3 = Ui.card(this);
        LinearLayout.LayoutParams c3lp = Ui.match();
        c3lp.topMargin = Ui.dp(this, 12);
        c3.setLayoutParams(c3lp);
        c3.addView(Ui.title(this, "后台也监听"));
        c3.addView(Ui.sub(this, "开启后常驻一条低优先级通知，锁屏、别的应用在前台时摇一摇也能触发。"
                + "耗电约每小时 1%~2%，不用时可随时关掉。"));
        bgShakeSwitch = Ui.button(this, "", 0xFF3A3A42);
        LinearLayout.LayoutParams blp = Ui.match();
        blp.topMargin = Ui.dp(this, 12);
        bgShakeSwitch.setLayoutParams(blp);
        bgShakeSwitch.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                boolean on = !ShakeService.running;
                Intent i = new Intent(MainActivity.this, ShakeService.class);
                if (on) {
                    i.setAction(ShakeService.ACTION_START);
                    if (Build.VERSION.SDK_INT >= 26) startForegroundService(i);
                    else startService(i);
                } else {
                    i.setAction(ShakeService.ACTION_STOP);
                    startService(i);
                    stopService(new Intent(MainActivity.this, ShakeService.class));
                }
                ui.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        refreshEmergencyPage();
                    }
                }, 500);
            }
        });
        c3.addView(bgShakeSwitch);
        box.addView(c3);

        return sv;
    }

    private void refreshEmergencyPage() {
        if (shakeSwitch == null) return;
        boolean on = prefOn("shake_on", true);
        shakeSwitch.setText(on ? "摇一摇：已开启（点此关闭）" : "摇一摇：已关闭（点此开启）");
        shakeSwitch.setBackground(Ui.round(on ? Ui.ACCENT : 0xFF8A94A6, Ui.dp(this, 10), 0));

        float th = ShakeDetector.loadThreshold(this);
        if (shakeSens != null) {
            int prog = Math.round(th * 10f) - 10;
            if (prog < 0) prog = 0;
            if (prog > 70) prog = 70;
            shakeSens.setProgress(prog);
        }
        if (shakeSensVal != null) {
            shakeSensVal.setText("阈值 " + String.format(Locale.US, "%.1f", th)
                    + " m/s²　·　" + ShakeDetector.levelName(th));
        }
        float[] presets = new float[]{4.5f, 2.5f, 1.6f};
        for (int i = 0; i < 3; i++) {
            boolean sel = Math.abs(presets[i] - th) < 0.05f;
            sensBtns[i].setBackground(Ui.round(sel ? Ui.ACCENT : 0xFFE6E9EF, Ui.dp(this, 10), 0));
            sensBtns[i].setTextColor(sel ? Color.WHITE : Ui.TEXT);
        }

        bgShakeSwitch.setText(ShakeService.running
                ? "后台监听：运行中（点此关闭）" : "后台监听：未开启（点此开启）");
        bgShakeSwitch.setBackground(Ui.round(ShakeService.running ? 0xFF1E8E3E : 0xFF3A3A42,
                Ui.dp(this, 10), 0));
    }

    private void applyShakeState() {
        refreshEmergencyPage();
        restartShake();
    }

    private void restartShake() {
        ShakeDetector.reloadAll(this);
        if (shake != null) {
            shake.stop();
            shake = null;
        }
        if (prefOn("shake_on", true)) {
            shake = new ShakeDetector(this, new ShakeDetector.Listener() {
                @Override
                public void onShake() {
                    ShakeDetector.buzz(MainActivity.this);
                    startActivity(new Intent(MainActivity.this, UninstallPromptActivity.class));
                }
            });
            shake.start(this);
        }
    }

    private void handlePickedApk(final int res, final Intent data) {
        final Uri uri = data.getData();
        toast("正在读取 APK…");
        pool.execute(new Runnable() {
            @Override
            public void run() {
                final File tmp = new File(getCacheDir(), "picked_scan.apk");
                String err = null;
                try {
                    java.io.InputStream in = getContentResolver().openInputStream(uri);
                    if (in == null) throw new java.io.IOException("openInputStream 返回 null");
                    java.io.FileOutputStream out = new java.io.FileOutputStream(tmp);
                    byte[] buf = new byte[16384];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                    in.close();
                    out.close();
                } catch (Throwable t) {
                    err = t.getClass().getSimpleName();
                }
                if (err != null) {
                    final String e = err;
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            toast("读文件失败：" + e);
                        }
                    });
                    return;
                }
                final Engine.App a = Engine.scanApkFile(MainActivity.this, tmp);
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        showApkFileResult(a, tmp);
                    }
                });
            }
        });
    }

    private void showApkFileResult(Engine.App a, File f) {
        if (a == null) {
            toast("这个文件不是有效的 APK");
            return;
        }
        StringBuilder sb = new StringBuilder();
        sb.append("文件：").append(f.getName()).append("（").append(f.length() / 1024).append(" KB）\n");
        if (a.pkg != null && a.pkg.length() > 0) sb.append("包名：").append(a.pkg).append('\n');
        if (a.version != null && a.version.length() > 0) sb.append("版本：").append(a.version).append('\n');
        sb.append("评分：").append(a.score).append(" / 100（").append(a.level).append("）\n\n");
        if (a.noHard) {
            sb.append("判定：没有控制链路证据，按门控规则封顶 35 分。\n\n");
        }
        int i = 0;
        for (Rules.Hit h : a.hits) {
            if (i++ >= 14) {
                sb.append("… 共 ").append(a.hits.size()).append(" 项\n");
                break;
            }
            sb.append(h.hard ? "· [硬证 +" : "· [能力 +").append(h.weight).append("] ")
                    .append(h.text).append('\n');
        }
        if (a.hits.isEmpty()) sb.append("无命中项\n");
        LogStore.add(this, "查杀", "文件查杀 " + f.getName() + " → " + a.score + " 分", a.score >= 55 ? 2 : 0);

        new AlertDialog.Builder(this)
                .setTitle("文件查杀 · " + a.level + " " + a.score)
                .setMessage(sb.toString())
                .setPositiveButton("关闭", null)
                .show();
    }

    // ================= 权限审计 =================

    private View buildPermPage() {
        ScrollView sv = new ScrollView(this);
        final LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int p = Ui.dp(this, 14);
        box.setPadding(p, p, p, Ui.dp(this, 28));
        sv.addView(box);

        LinearLayout head = Ui.card(this);
        head.addView(Ui.title(this, "谁在按着你的手机"));
        head.addView(Ui.sub(this, "这一页不评分、不猜，只查当前真实生效的状态："
                + "系统里真的注册了无障碍/通知监听服务的应用、真的拿到了设备管理器的应用、"
                + "悬浮窗和安装未知应用被 AppOps 放行的应用。点任意一项进入系统应用详情。"));
        final TextView summary = Ui.text(this, "正在统计…", 12.5f, Ui.SUB, false);
        LinearLayout.LayoutParams smlp = Ui.match();
        smlp.topMargin = Ui.dp(this, 10);
        summary.setLayoutParams(smlp);
        head.addView(summary);
        box.addView(head);

        final LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams llp = Ui.match();
        llp.topMargin = Ui.dp(this, 4);
        box.addView(list, llp);

        pool.execute(new Runnable() {
            @Override
            public void run() {
                final List<PermAudit.Group> groups = PermAudit.audit(MainActivity.this);
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        if (isFinishing()) return;
                        renderPermGroups(list, summary, groups);
                    }
                });
            }
        });
        return sv;
    }

    private void renderPermGroups(LinearLayout list, TextView summary, List<PermAudit.Group> groups) {
        list.removeAllViews();
        if (groups.isEmpty()) {
            summary.setText("没有检测到任何高权限入口，状态很干净");
            summary.setTextColor(Ui.OK);
            return;
        }
        int total = 0, high = 0;
        StringBuilder sb = new StringBuilder();
        for (PermAudit.Group g : groups) {
            total += g.entries.size();
            if (g.level >= 3) high += g.entries.size();
            if (sb.length() > 0) sb.append(" · ");
            sb.append(g.title).append(' ').append(g.entries.size());
        }
        summary.setText(sb.toString());
        summary.setTextColor(high > 0 ? Ui.WARN : Ui.OK);

        for (PermAudit.Group g : groups) {
            LinearLayout c = Ui.card(this);
            LinearLayout.LayoutParams clp = Ui.match();
            clp.topMargin = Ui.dp(this, 10);
            c.setLayoutParams(clp);

            LinearLayout titleRow = new LinearLayout(this);
            titleRow.setOrientation(LinearLayout.HORIZONTAL);
            titleRow.setGravity(Gravity.CENTER_VERTICAL);
            titleRow.addView(Ui.text(this, g.title, 15, Ui.TEXT, true),
                    new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            int color = g.level >= 3 ? Ui.DANGER : (g.level == 2 ? Ui.WARN : Ui.SUB);
            titleRow.addView(Ui.badge(this, g.entries.size() + " 个", color));
            c.addView(titleRow);

            TextView tip = Ui.sub(this, g.tip);
            LinearLayout.LayoutParams tlp = Ui.match();
            tlp.topMargin = Ui.dp(this, 4);
            tip.setLayoutParams(tlp);
            c.addView(tip);
            c.addView(Ui.divider(this));

            int shown = 0;
            for (final PermAudit.Entry e : g.entries) {
                if (shown++ >= 30) {
                    c.addView(Ui.sub(this, "… 还有 " + (g.entries.size() - 30) + " 个"));
                    break;
                }
                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                int rp = Ui.dp(this, 8);
                row.setPadding(0, rp, 0, rp);

                android.widget.ImageView iv = new android.widget.ImageView(this);
                LinearLayout.LayoutParams ilp =
                        new LinearLayout.LayoutParams(Ui.dp(this, 28), Ui.dp(this, 28));
                ilp.rightMargin = Ui.dp(this, 10);
                iv.setLayoutParams(ilp);
                if (e.icon != null) iv.setImageDrawable(e.icon);
                row.addView(iv);

                LinearLayout tt = new LinearLayout(this);
                tt.setOrientation(LinearLayout.VERTICAL);
                tt.addView(Ui.text(this, e.label + (e.system ? "（系统）" : ""), 13.5f, Ui.TEXT, false));
                tt.addView(Ui.text(this, e.pkg, 10.5f, Ui.SUB, false));
                row.addView(tt, new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                row.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        openAppInfo(e.pkg);
                    }
                });
                c.addView(row);
            }
            list.addView(c);
        }
    }

    private void openAppInfo(String pkg) {
        try {
            Intent i = new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
            i.setData(Uri.parse("package:" + pkg));
            startActivity(i);
        } catch (Throwable t) {
            toast("打不开应用详情");
        }
    }

    // ================= 体检 =================

    private View buildCheckPage() {
        ScrollView sv = new ScrollView(this);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int p = Ui.dp(this, 14);
        box.setPadding(p, p, p, Ui.dp(this, 28));
        sv.addView(box);

        // 奶蛙探头图：只在这一页出现，别每页都塞一张
        android.widget.ImageView banner = new android.widget.ImageView(this);
        banner.setImageResource(R.drawable.naiwa_banner);
        banner.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
        LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                Ui.dp(this, 156));
        banner.setLayoutParams(bl);
        box.addView(banner);
        box.addView(Ui.space(this, 12));

        LinearLayout card = Ui.card(this);
        card.addView(Ui.title(this, "奶蛙体检"));
        card.addView(Ui.sub(this, "检查无障碍、设备管理器、未知来源安装、Root、Hook 框架、ADB 调试等真实可被利用的入口。"));
        checkButton = Ui.button(this, "立即体检", Ui.ACCENT);
        LinearLayout.LayoutParams blp = Ui.match();
        blp.topMargin = Ui.dp(this, 14);
        checkButton.setLayoutParams(blp);
        checkButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                runCheckup();
            }
        });
        card.addView(checkButton);
        box.addView(card);

        checkList = new LinearLayout(this);
        checkList.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams clp = Ui.match();
        clp.topMargin = Ui.dp(this, 12);
        box.addView(checkList, clp);
        runCheckup();
        return sv;
    }

    private void runCheckup() {
        if (checkList == null) return;   // 页面还没构建，onResume 先到一步
        checkList.removeAllViews();
        final List<Checkup.Item> items = Checkup.run(this);
        int bad = 0;
        for (final Checkup.Item it : items) {
            if (it.state == 2) bad++;
            LinearLayout c = Ui.card(this);
            LinearLayout.LayoutParams lp = Ui.match();
            lp.topMargin = Ui.dp(this, 10);
            c.setLayoutParams(lp);

            LinearLayout top = new LinearLayout(this);
            top.setOrientation(LinearLayout.HORIZONTAL);
            top.setGravity(Gravity.CENTER_VERTICAL);
            top.addView(Ui.text(this, it.title, 15, Ui.TEXT, true),
                    new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            String txt = it.state == 0 ? "正常" : (it.state == 1 ? "注意" : "危险");
            int col = it.state == 0 ? Ui.OK : (it.state == 1 ? Ui.WARN : Ui.DANGER);
            top.addView(Ui.badge(this, txt, col));
            c.addView(top);

            TextView d = Ui.sub(this, it.desc);
            LinearLayout.LayoutParams dlp = Ui.match();
            dlp.topMargin = Ui.dp(this, 8);
            d.setLayoutParams(dlp);
            c.addView(d);

            if (it.fix != null) {
                Button fix = Ui.button(this, "去设置", Ui.ACCENT_DARK);
                LinearLayout.LayoutParams flp = Ui.match();
                flp.topMargin = Ui.dp(this, 10);
                fix.setLayoutParams(flp);
                fix.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        try {
                            startActivity(it.fix);
                        } catch (Throwable t) {
                            toast("该系统版本没有对应设置页");
                        }
                    }
                });
                c.addView(fix);
            }
            checkList.addView(c);
        }
        if (bad == 0) {
            LinearLayout c = Ui.card(this);
            LinearLayout.LayoutParams lp = Ui.match();
            lp.topMargin = Ui.dp(this, 10);
            c.setLayoutParams(lp);
            c.addView(Ui.text(this, "体检通过，未发现危险项", 15, Ui.OK, true));
            checkList.addView(c);
        }
    }

    // ================= 工具 =================

    private View buildToolPage() {
        ScrollView sv = new ScrollView(this);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int p = Ui.dp(this, 14);
        box.setPadding(p, p, p, Ui.dp(this, 28));
        sv.addView(box);

        // —— 安全报告 ——
        LinearLayout rep = Ui.card(this);
        rep.addView(Ui.title(this, "抓蛙报告"));
        rep.addView(Ui.sub(this, "把查杀、权限、自启动、签名、体检、日志汇总成一份纯文本。"
                + "全程本地生成，不发一个字节出去。"));
        final TextView repState = Ui.text(this, "", 12, Ui.SUB, false);
        LinearLayout.LayoutParams rsp = Ui.match();
        rsp.topMargin = Ui.dp(this, 8);
        repState.setLayoutParams(rsp);
        rep.addView(repState);

        Button gen = Ui.button(this, "生成并分享报告", Ui.ACCENT);
        LinearLayout.LayoutParams glp = Ui.match();
        glp.topMargin = Ui.dp(this, 12);
        gen.setLayoutParams(glp);
        gen.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                repState.setText("正在汇总…");
                pool.execute(new Runnable() {
                    @Override
                    public void run() {
                        final String text = Report.build(MainActivity.this);
                        final String path = Report.saveToFile(MainActivity.this, text);
                        ui.post(new Runnable() {
                            @Override
                            public void run() {
                                repState.setText(path == null ? "已生成，但保存失败"
                                        : "已保存：" + path);
                                Report.share(MainActivity.this, text);
                            }
                        });
                    }
                });
            }
        });
        rep.addView(gen);
        box.addView(rep);

        // —— 应用基线监控 ——
        LinearLayout base = Ui.card(this);
        LinearLayout.LayoutParams baselp = Ui.match();
        baselp.topMargin = Ui.dp(this, 12);
        base.setLayoutParams(baselp);
        base.addView(Ui.title(this, "应用基线监控"));
        base.addView(Ui.sub(this, "给每个应用拍一张指纹：版本、签名摘要、体积、全部权限、组件数量、"
                + "有没有无障碍/设备管理器。之后每次升级都会重新拍一张对比 —— "
                + "凭空多出短信权限、多出无障碍服务、换掉签名，都会立刻记一条并推通知。\n"
                + "这是防「正常应用升级时夹带后门」的唯一有效手段。"));

        final TextView baseState = Ui.text(this, "", 12, Ui.SUB, false);
        LinearLayout.LayoutParams bslp = Ui.match();
        bslp.topMargin = Ui.dp(this, 8);
        baseState.setLayoutParams(bslp);
        base.addView(baseState);

        final Map<String, Baseline.Print> loaded = Baseline.load(this);
        baseState.setText(loaded.isEmpty()
                ? "尚未建立基线，点下面的按钮拍第一张"
                : "已有基线：" + loaded.size() + " 个应用");

        Button baseBtn = Ui.button(this, loaded.isEmpty() ? "建立基线" : "刷新基线", Ui.ACCENT);
        LinearLayout.LayoutParams bblp = Ui.match();
        bblp.topMargin = Ui.dp(this, 10);
        baseBtn.setLayoutParams(bblp);
        baseBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                baseState.setText("正在拍指纹…");
                pool.execute(new Runnable() {
                    @Override
                    public void run() {
                        final int n = Baseline.establish(MainActivity.this, true,
                                new Baseline.Progress() {
                                    @Override
                                    public void onProgress(final int done, final int total,
                                                           final String label) {
                                        ui.post(new Runnable() {
                                            @Override
                                            public void run() {
                                                baseState.setText("拍摄 " + done + "/" + total
                                                        + "：" + label);
                                            }
                                        });
                                    }
                                });
                        ui.post(new Runnable() {
                            @Override
                            public void run() {
                                baseState.setText("基线已建立：" + n + " 个应用（第三方）");
                                LogStore.add(MainActivity.this, Baseline.TAG,
                                        "建立基线 " + n + " 个应用", 0);
                                toast("基线完成：" + n + " 个");
                            }
                        });
                    }
                });
            }
        });
        base.addView(baseBtn);

        final LinearLayout baseList = new LinearLayout(this);
        baseList.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams blllp = Ui.match();
        blllp.topMargin = Ui.dp(this, 10);
        baseList.setLayoutParams(blllp);
        base.addView(baseList);
        renderBaselineChanges(baseList);
        box.addView(base);

        // —— 自启动与后台驻留 ——
        LinearLayout boot = Ui.card(this);
        LinearLayout.LayoutParams blp2 = Ui.match();
        blp2.topMargin = Ui.dp(this, 12);
        boot.setLayoutParams(blp2);
        boot.addView(Ui.title(this, "自启动与后台驻留"));
        boot.addView(Ui.sub(this, "谁能在你没打开它的时候自己跑起来：开机广播、网络变化、"
                + "每分钟唤醒、定时任务、前台服务常驻。只查不改，禁用组件需要 root。"));
        final LinearLayout bootList = new LinearLayout(this);
        bootList.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams bllp = Ui.match();
        bllp.topMargin = Ui.dp(this, 10);
        bootList.setLayoutParams(bllp);
        bootList.addView(Ui.sub(this, "正在统计…"));
        boot.addView(bootList);
        box.addView(boot);

        pool.execute(new Runnable() {
            @Override
            public void run() {
                final List<BootAudit.Entry> list = BootAudit.audit(MainActivity.this);
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        renderBootList(bootList, list);
                    }
                });
            }
        });

        // —— 签名核验 ——
        LinearLayout sig = Ui.card(this);
        LinearLayout.LayoutParams slp2 = Ui.match();
        slp2.topMargin = Ui.dp(this, 12);
        sig.setLayoutParams(slp2);
        sig.addView(Ui.title(this, "验明正身"));
        sig.addView(Ui.sub(this, "只看真正值得管的两件事：用户安装的应用用了调试证书、证书解析失败（包可能被改过）。\n"
                + "弱摘要（MD5/SHA1）和过期证书只作参考 —— 系统预装的 Chrome、Gboard、Play 服务本来就是 SHA1，属正常。"));
        final LinearLayout sigList = new LinearLayout(this);
        sigList.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams sllp = Ui.match();
        sllp.topMargin = Ui.dp(this, 10);
        sigList.setLayoutParams(sllp);
        sig.addView(sigList);
        Button sigBtn = Ui.button(this, "开始核验", 0xFF2A2E36);
        LinearLayout.LayoutParams sblp = Ui.match();
        sblp.topMargin = Ui.dp(this, 8);
        sigBtn.setLayoutParams(sblp);
        sigBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                sigList.removeAllViews();
                sigList.addView(Ui.sub(MainActivity.this, "核验中…"));
                pool.execute(new Runnable() {
                    @Override
                    public void run() {
                        final SignatureCheck.Report r = SignatureCheck.run(MainActivity.this);
                        ui.post(new Runnable() {
                            @Override
                            public void run() {
                                renderSigList(sigList, r);
                            }
                        });
                    }
                });
            }
        });
        sig.addView(sigBtn);
        box.addView(sig);

        // —— 网络诊断 ——
        LinearLayout net = Ui.card(this);
        LinearLayout.LayoutParams nlp2 = Ui.match();
        nlp2.topMargin = Ui.dp(this, 12);
        net.setLayoutParams(nlp2);
        net.addView(Ui.title(this, "断线体检"));
        net.addView(Ui.sub(this, "验证 DNS 过滤到底有没有生效：解析一个正常域名看通不通，"
                + "再解析一个黑名单域名看是不是被拦到 0.0.0.0。"));
        final LinearLayout netBox = new LinearLayout(this);
        netBox.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams nblp = Ui.match();
        nblp.topMargin = Ui.dp(this, 10);
        netBox.setLayoutParams(nblp);
        net.addView(netBox);
        Button netBtn = Ui.button(this, "跑一次诊断", 0xFF2A2E36);
        LinearLayout.LayoutParams nbl = Ui.match();
        nbl.topMargin = Ui.dp(this, 8);
        netBtn.setLayoutParams(nbl);
        netBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                netBox.removeAllViews();
                netBox.addView(Ui.sub(MainActivity.this, "诊断中…"));
                pool.execute(new Runnable() {
                    @Override
                    public void run() {
                        final NetDiag.Result r = NetDiag.run(MainActivity.this);
                        ui.post(new Runnable() {
                            @Override
                            public void run() {
                                netBox.removeAllViews();
                                TextView s = Ui.text(MainActivity.this, r.summary, 13, Ui.TEXT, true);
                                s.setTextColor(r.level == 0 ? Ui.OK : (r.level == 1 ? Ui.WARN : Ui.DANGER));
                                netBox.addView(s);
                                for (String line : r.lines) {
                                    netBox.addView(Ui.sub(MainActivity.this, line));
                                }
                            }
                        });
                    }
                });
            }
        });
        net.addView(netBtn);
        box.addView(net);

        // —— 事件日志 ——
        LinearLayout log = Ui.card(this);
        LinearLayout.LayoutParams lglp = Ui.match();
        lglp.topMargin = Ui.dp(this, 12);
        log.setLayoutParams(lglp);
        log.addView(Ui.title(this, "案发记录"));
        final LinearLayout logBox = new LinearLayout(this);
        logBox.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams lblp = Ui.match();
        lblp.topMargin = Ui.dp(this, 6);
        logBox.setLayoutParams(lblp);
        log.addView(logBox);

        LinearLayout logBar = new LinearLayout(this);
        logBar.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams lbarlp = Ui.match();
        lbarlp.topMargin = Ui.dp(this, 8);
        logBar.setLayoutParams(lbarlp);
        Button clearBtn = Ui.button(this, "清空日志", 0xFF8A94A6);
        clearBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                LogStore.clear(MainActivity.this);
                toast("已清空");
                renderToolLog(logBox);
            }
        });
        logBar.addView(clearBtn, Ui.match());
        log.addView(logBar);
        box.addView(log);

        renderToolLog(logBox);
        return sv;
    }

    private void renderToolLog(LinearLayout logBox) {
        logBox.removeAllViews();
        List<LogStore.Event> evs = LogStore.events(this);
        if (evs.isEmpty()) {
            logBox.addView(Ui.sub(this, "暂无记录"));
            return;
        }
        int i = 0;
        for (LogStore.Event e : evs) {
            if (i++ >= 12) {
                logBox.addView(Ui.sub(this, "… 共 " + evs.size() + " 条，导出报告可看全部"));
                break;
            }
            logBox.addView(logRow(e));
        }
    }

    private void renderBaselineChanges(LinearLayout box) {
        box.removeAllViews();
        List<LogStore.Event> evs = LogStore.events(this);
        int shown = 0;
        for (LogStore.Event e : evs) {
            if (!Baseline.TAG.equals(e.tag)) continue;
            if (shown == 0) {
                box.addView(Ui.text(this, "最近的变更", 12, Ui.SUB, true));
            }
            if (shown++ >= 8) break;
            TextView tv = Ui.text(this, e.text, 12,
                    e.level == 2 ? Ui.DANGER : (e.level == 1 ? Ui.WARN : Ui.SUB), false);
            LinearLayout.LayoutParams lp = Ui.match();
            lp.topMargin = Ui.dp(this, 4);
            tv.setLayoutParams(lp);
            box.addView(tv);
        }
        if (shown == 0) {
            box.addView(Ui.text(this, "还没有发生过变化", 12, Ui.SUB, false));
        }
    }

    private void renderBootList(LinearLayout list, List<BootAudit.Entry> data) {
        list.removeAllViews();
        if (data.isEmpty()) {
            list.addView(Ui.text(this, "没有发现自启动入口，状态干净", 13, Ui.OK, true));
            return;
        }
        list.addView(Ui.text(this, "共 " + data.size() + " 个应用会自己启动", 13, Ui.WARN, true));
        int i = 0;
        for (final BootAudit.Entry e : data) {
            if (i++ >= 12) {
                list.addView(Ui.sub(this, "… 还有 " + (data.size() - 12) + " 个"));
                break;
            }
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            int rp = Ui.dp(this, 8);
            row.setPadding(0, rp, 0, rp);

            android.widget.ImageView iv = new android.widget.ImageView(this);
            LinearLayout.LayoutParams ilp =
                    new LinearLayout.LayoutParams(Ui.dp(this, 28), Ui.dp(this, 28));
            ilp.rightMargin = Ui.dp(this, 10);
            iv.setLayoutParams(ilp);
            if (e.icon != null) iv.setImageDrawable(e.icon);
            row.addView(iv);

            LinearLayout tt = new LinearLayout(this);
            tt.setOrientation(LinearLayout.VERTICAL);
            tt.addView(Ui.text(this, e.label, 13.5f, Ui.TEXT, false));
            StringBuilder sb = new StringBuilder();
            for (int k = 0; k < e.ways.size(); k++) {
                if (k > 0) sb.append(" · ");
                sb.append(e.ways.get(k));
            }
            tt.addView(Ui.text(this, sb.toString(), 10.5f, Ui.SUB, false));
            row.addView(tt, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            row.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    openAppInfo(e.pkg);
                }
            });
            list.addView(row);
        }
    }

    private void renderSigList(LinearLayout list, SignatureCheck.Report rep) {
        list.removeAllViews();
        if (rep.total() == 0) {
            list.addView(Ui.text(this, "全部签名正常", 13, Ui.OK, true));
            return;
        }
        if (rep.user.isEmpty()) {
            list.addView(Ui.text(this, "没有需要处理的签名问题", 13, Ui.OK, true));
        } else {
            list.addView(Ui.text(this, rep.headline(), 13, Ui.WARN, true));
        }
        int i = 0;
        for (final SignatureCheck.Flag f : rep.user) {
            if (i++ >= 12) {
                list.addView(Ui.sub(this, "… 还有 " + (rep.user.size() - 12) + " 个"));
                break;
            }
            list.addView(sigRow(f));
        }
        if (rep.system.isEmpty()) return;

        // 系统预装的老式证书：折起来，不占版面
        final LinearLayout fold = new LinearLayout(this);
        fold.setOrientation(LinearLayout.VERTICAL);
        final TextView more = Ui.sub(this, "另有 " + rep.system.size()
                + " 个系统预装应用使用 MD5/SHA1 老式证书（Chrome、Gboard、Play 服务等），点开查看");
        LinearLayout.LayoutParams mlp = Ui.match();
        mlp.topMargin = Ui.dp(this, 10);
        more.setLayoutParams(mlp);
        more.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                fold.setVisibility(fold.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE);
            }
        });
        list.addView(more);
        list.addView(fold);
        int n = 0;
        for (final SignatureCheck.Flag f : rep.system) {
            if (n++ >= 30) {
                fold.addView(Ui.sub(this, "… 还有 " + (rep.system.size() - 30) + " 个"));
                break;
            }
            fold.addView(sigRow(f));
        }
        fold.setVisibility(View.GONE);
    }

    private LinearLayout sigRow(final SignatureCheck.Flag f) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        int rp = Ui.dp(this, 8);
        row.setPadding(0, rp, 0, rp);
        int color = f.level >= 2 ? Ui.DANGER : Ui.SUB;
        row.addView(Ui.text(this, f.label + (f.system ? "（系统）" : ""), 13.5f,
                f.level >= 2 ? Ui.DANGER : Ui.TEXT, false));
        row.addView(Ui.text(this, f.reason, 11, color, false));
        row.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openAppInfo(f.pkg);
            }
        });
        return row;
    }

    // ================= 日志 =================

    private View buildLogPage() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int p = Ui.dp(this, 14);
        box.setPadding(p, p, p, Ui.dp(this, 14));

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        Button share = Ui.button(this, "导出日志", Ui.ACCENT);
        share.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Intent i = new Intent(Intent.ACTION_SEND);
                i.setType("text/plain");
                i.putExtra(Intent.EXTRA_SUBJECT, "风雪防护 日志");
                i.putExtra(Intent.EXTRA_TEXT, LogStore.export(MainActivity.this));
                try {
                    startActivity(Intent.createChooser(i, "导出到"));
                } catch (Throwable t) {
                    toast("没有可用的分享目标");
                }
            }
        });
        Button clear = Ui.button(this, "清空", 0xFF8A94A6);
        clear.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                LogStore.clear(MainActivity.this);
                refreshLog();
            }
        });
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        blp.rightMargin = Ui.dp(this, 8);
        bar.addView(share, blp);
        bar.addView(clear, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        box.addView(bar);

        ScrollView sv = new ScrollView(this);
        logList = new LinearLayout(this);
        logList.setOrientation(LinearLayout.VERTICAL);
        sv.addView(logList);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        slp.topMargin = Ui.dp(this, 12);
        box.addView(sv, slp);
        return box;
    }

    private void refreshLog() {
        if (logList == null) return;
        logList.removeAllViews();
        List<LogStore.Event> evs = LogStore.events(this);
        if (evs.isEmpty()) {
            logList.addView(Ui.sub(this, "暂无记录"));
            return;
        }
        for (LogStore.Event e : evs) {
            logList.addView(logRow(e));
        }
    }

    private View logRow(LogStore.Event e) {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setBackground(Ui.round(0xFFFFFFFF, Ui.dp(this, 10), 0xFFE6E9EF));
        int p = Ui.dp(this, 12);
        l.setPadding(p, p, p, p);
        LinearLayout.LayoutParams lp = Ui.match();
        lp.topMargin = Ui.dp(this, 8);
        l.setLayoutParams(lp);

        SimpleDateFormat f = new SimpleDateFormat("MM-dd HH:mm:ss", Locale.CHINA);
        TextView head = Ui.sub(this, f.format(new Date(e.time)) + "  ·  " + e.tag);
        head.setTextColor(e.level == 2 ? Ui.DANGER : (e.level == 1 ? Ui.WARN : Ui.SUB));
        l.addView(head);
        TextView body = Ui.text(this, e.text, 13.5f, Ui.TEXT, false);
        LinearLayout.LayoutParams blp = Ui.match();
        blp.topMargin = Ui.dp(this, 4);
        body.setLayoutParams(blp);
        l.addView(body);
        return l;
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    /** Shizuku 授权结果回调：用户在 Shizuku 里点完允许，这里立刻重判，不再靠 8 秒缓存猜 */
    private void registerShizukuCallback() {
        // Shizuku 服务比本进程晚起时，binder 一到就把缓存作废，别让"未授权"这个结论被缓存锁死
        try {
            rikka.shizuku.Shizuku.addBinderReceivedListenerSticky(
                    new rikka.shizuku.Shizuku.OnBinderReceivedListener() {
                        @Override
                        public void onBinderReceived() {
                            Shell.invalidate();
                        }
                    });
        } catch (Throwable ignored) {
        }
        try {
            rikka.shizuku.Shizuku.addRequestPermissionResultListener(
                    new rikka.shizuku.Shizuku.OnRequestPermissionResultListener() {
                        @Override
                        public void onRequestPermissionResult(int requestCode, int grantResult) {
                            final boolean ok = grantResult == PackageManager.PERMISSION_GRANTED;
                            Shell.invalidate();
                            // 授权后要真跑一条命令才知道通不通：后台探测，别卡住回调
                            new Thread(new Runnable() {
                                @Override
                                public void run() {
                                    final Shell.Status st = Shell.status(MainActivity.this, true);
                                    runOnUiThread(new Runnable() {
                                        @Override
                                        public void run() {
                                            if (ok && !st.canKill()) {
                                                toast("Shizuku 授权成功，但执行通道还是不通：" + st.detail);
                                            } else {
                                                toast(ok ? "Shizuku 授权成功，后端：" + st.backend : "Shizuku 授权被拒绝");
                                            }
                                            try {
                                                if (current == 1) refreshGuardPage();
                                            } catch (Throwable ignored) {
                                            }
                                        }
                                    });
                                }
                            }, "shizuku-perm").start();
                        }
                    });
        } catch (Throwable ignored) {
        }
    }

    /** 授权了却用不了时，把根因和可行出路一次说清 */
    private void showShellDiag(Shell.Status st) {
        try {
            new AlertDialog.Builder(this)
                    .setTitle("Shizuku 在跑，但我这边还没拿到身份")
                    .setMessage(st.text()
                            + "\n\n这行 detail 就是卡住的那一步。常见两种情况：\n"
                            + "1) 授权刚给，进程还是旧的：把风雪防护从最近任务里划掉再打开；\n"
                            + "2) Shizuku 自己重启过（比如手机重启），需要在 Shizuku 里重新启动服务。"
                            + "\n\n不影响的部分：压屏、摇一摇面板、无障碍点卸载确认框、观察窗口，全都不依赖 shell。")
                    .setPositiveButton("知道了", null)
                    .show();
        } catch (Throwable t) {
            toast(st.text());
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        try {
            if (current == 1) refreshGuardPage();
            else if (current == 3) refreshEmergencyPage();
            else if (current == 4) runCheckup();
        } catch (Throwable t) {
            // 刷新失败不能连累整个界面（之前这里直接 FATAL，窗口闪一下就没了）
            LogStore.add(this, "界面", "刷新失败：" + t, 1);
        }
        if (prefOn("shake_on", true)) restartShake();
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (shake != null) {
            shake.stop();
            shake = null;
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (shake != null) shake.stop();
        pool.shutdownNow();
    }
}
