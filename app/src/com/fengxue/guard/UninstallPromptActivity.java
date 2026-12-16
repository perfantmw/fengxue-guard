package com.fengxue.guard;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 摇一摇弹出的卸载确认窗：识别当前最前台的应用，问你要不要卸掉它。
 * 拿不到前台应用（未授权使用情况访问）时，列出最近用过的应用让你自己选。
 */
public class UninstallPromptActivity extends Activity {

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService pool = Executors.newSingleThreadExecutor();

    private LinearLayout cardBox;
    private FrontApp.Info selected;
    private int scanGen = 0;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().setBackgroundDrawable(new ColorDrawable(0xCC000000));
        getWindow().setDimAmount(0.5f);
        buildShell();
        FrontApp.Info info = FrontApp.hasUsageAccess(this) ? FrontApp.current(this) : null;
        if (info == null) {
            renderPicker(FrontApp.hasUsageAccess(this)
                    ? "没识别到当前前台应用" : "需要一次性授权「使用情况访问」才能识别前台应用");
        } else {
            select(info);
        }
    }

    private void buildShell() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(0xCC000000);

        // ScrollView 撑满全屏 + fillViewport：内容少时垂直居中，内容多时能正常滚动
        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        sv.setClipToPadding(false);
        sv.setVerticalScrollBarEnabled(true);
        int sp = Ui.dp(this, 20);
        sv.setPadding(sp, Ui.dp(this, 40), sp, Ui.dp(this, 40));

        LinearLayout holder = new LinearLayout(this);
        holder.setOrientation(LinearLayout.VERTICAL);
        holder.setGravity(Gravity.CENTER_VERTICAL);

        cardBox = new LinearLayout(this);
        cardBox.setOrientation(LinearLayout.VERTICAL);
        cardBox.setBackground(Ui.round(0xFF15171C, Ui.dp(this, 20), 0));
        int p = Ui.dp(this, 20);
        cardBox.setPadding(p, p, p, p);
        LinearLayout.LayoutParams cabLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardBox.setLayoutParams(cabLp);
        cardBox.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                // 吃掉点击，避免穿透到遮罩
            }
        });
        holder.addView(cardBox);
        sv.addView(holder, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(sv, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 点遮罩空白处关闭（卡片和列表自己消费点击，不影响滚动）
        root.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        setContentView(root);
        // 反遮挡：拒绝其他应用在本窗口之上绘制悬浮窗，被遮挡时不接受触摸
        Ui.protectWindow(getWindow());
        Ui.protectTouch(root);
    }

    private void clearCard() {
        cardBox.removeAllViews();
    }

    /** 选中某个应用：显示名称、图标、风险，给"卸载"按钮 */
    private void select(final FrontApp.Info info) {
        selected = info;
        clearCard();

        TextView tag = Ui.text(this, "摇一摇 · 卸载当前应用", 11.5f, 0xFF8B93A1, true);
        tag.setLetterSpacing(0.12f);
        cardBox.addView(tag);

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams hlp = Ui.match();
        hlp.topMargin = Ui.dp(this, 14);
        head.setLayoutParams(hlp);

        ImageView icon = new ImageView(this);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(Ui.dp(this, 52), Ui.dp(this, 52));
        ilp.rightMargin = Ui.dp(this, 14);
        icon.setLayoutParams(ilp);
        if (info.icon != null) icon.setImageDrawable(info.icon);
        head.addView(icon);

        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.addView(Ui.text(this, info.label, 19, Color.WHITE, true));
        TextView pkg = Ui.text(this, info.pkg, 11.5f, 0xFF8B93A1, false);
        LinearLayout.LayoutParams plp = Ui.match();
        plp.topMargin = Ui.dp(this, 3);
        pkg.setLayoutParams(plp);
        texts.addView(pkg);
        head.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        cardBox.addView(head);

        final TextView risk = Ui.text(this, "正在分析风险…", 13, 0xFF9AA5B4, false);
        LinearLayout.LayoutParams rlp = Ui.match();
        rlp.topMargin = Ui.dp(this, 14);
        risk.setLayoutParams(rlp);
        cardBox.addView(risk);

        TextView q = Ui.text(this, "要卸载它吗？", 15, Color.WHITE, true);
        LinearLayout.LayoutParams qlp = Ui.match();
        qlp.topMargin = Ui.dp(this, 16);
        q.setLayoutParams(qlp);
        cardBox.addView(q);

        LinearLayout btns = new LinearLayout(this);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams blp = Ui.match();
        blp.topMargin = Ui.dp(this, 14);
        btns.setLayoutParams(blp);

        Button cancel = Ui.button(this, "取消", 0xFF2A2E36);
        cancel.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        Button del = Ui.button(this, "卸载", 0xFFD93025);
        del.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                uninstall(info.pkg);
            }
        });
        LinearLayout.LayoutParams half = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        half.rightMargin = Ui.dp(this, 8);
        btns.addView(cancel, half);
        btns.addView(del, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        cardBox.addView(btns);

        Button other = Ui.button(this, "不是它？从应用列表里选", 0xFF1F242C);
        other.setTextSize(13);
        LinearLayout.LayoutParams olp = Ui.match();
        olp.topMargin = Ui.dp(this, 10);
        other.setLayoutParams(olp);
        other.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                renderPicker("选择要卸载的应用");
            }
        });
        cardBox.addView(other);

        TextView note = Ui.text(this, "点「卸载」会进入系统卸载确认页，最终删除由你确认。",
                11, 0xFF6B7280, false);
        LinearLayout.LayoutParams nlp = Ui.match();
        nlp.topMargin = Ui.dp(this, 12);
        note.setLayoutParams(nlp);
        cardBox.addView(note);

        scanRisk(info, risk);
    }

    /** 后台跑一次查杀，把评分显示出来 —— 删之前先知道它是什么货色 */
    private void scanRisk(final FrontApp.Info info, final TextView riskView) {
        final int gen = ++scanGen;
        pool.execute(new Runnable() {
            @Override
            public void run() {
                String path = null;
                try {
                    ApplicationInfo ai = UninstallPromptActivity.this.getPackageManager()
                            .getApplicationInfo(info.pkg, 0);
                    path = ai.sourceDir;
                } catch (Throwable ignored) {
                }
                final Engine.App a = (path == null) ? null
                        : Engine.scanApkFile(UninstallPromptActivity.this, new File(path));
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        if (gen != scanGen) return;          // 用户已经换了别的应用
                        if (isFinishing() || riskView.getParent() == null) return;
                        if (a == null) {
                            riskView.setText("未取到安装包，无法静态分析");
                            return;
                        }
                        info.riskScore = a.score;
                        info.level = a.level;
                        String first = a.hits.isEmpty() ? "无命中项" : a.hits.get(0).text;
                        String chain = "";
                        if (a.graph != null) {
                            for (DexGraph.Chain c : a.graph.chains) {
                                if (c.steps.size() >= 2) {
                                    int from = Math.max(0, c.steps.size() - 3);
                                    StringBuilder sb = new StringBuilder("路径：");
                                    for (int k = from; k < c.steps.size(); k++) {
                                        if (k > from) sb.append(" → ");
                                        sb.append(c.steps.get(k));
                                    }
                                    chain = "\n" + sb;
                                    break;
                                }
                            }
                        }
                        riskView.setText("风雪防护评分 " + a.score + " 分（" + a.level + "）\n"
                                + first + chain);
                        riskView.setTextColor(Rules.levelColor(a.score, a.level));
                    }
                });
            }
        });
    }

    /** 列表模式：最近使用 + 全部已安装应用（带搜索，可滚动） */
    private void renderPicker(String reason) {
        clearCard();
        TextView tag = Ui.text(this, "摇一摇 · 卸载应用", 11.5f, 0xFF8B93A1, true);
        tag.setLetterSpacing(0.12f);
        cardBox.addView(tag);

        TextView t = Ui.text(this, reason, 15, Color.WHITE, true);
        LinearLayout.LayoutParams tlp = Ui.match();
        tlp.topMargin = Ui.dp(this, 10);
        t.setLayoutParams(tlp);
        cardBox.addView(t);

        if (!FrontApp.hasUsageAccess(this)) {
            cardBox.addView(Ui.text(this,
                    "开启「使用情况访问」后，摇一摇就能直接认出当前正在用的应用，不用翻列表。",
                    12.5f, 0xFF8B93A1, false));
            Button grant = Ui.button(this, "去授权「使用情况访问」", Ui.ACCENT);
            LinearLayout.LayoutParams glp = Ui.match();
            glp.topMargin = Ui.dp(this, 12);
            grant.setLayoutParams(glp);
            grant.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    try {
                        startActivity(FrontApp.usageAccessIntent());
                    } catch (Throwable ignored) {
                    }
                }
            });
            cardBox.addView(grant);
        }

        // 搜索框
        final EditText search = new EditText(this);
        search.setHint("搜索应用名或包名");
        search.setHintTextColor(0xFF6B7280);
        search.setTextColor(0xFFFFFFFF);
        search.setTextSize(13.5f);
        search.setSingleLine(true);
        search.setBackground(Ui.round(0xFF1F242C, Ui.dp(this, 10), 0xFF2E3440));
        int ep = Ui.dp(this, 10);
        search.setPadding(ep, ep, ep, ep);
        LinearLayout.LayoutParams slp = Ui.match();
        slp.topMargin = Ui.dp(this, 12);
        search.setLayoutParams(slp);
        cardBox.addView(search);

        // 列表容器：搜索时只重建这里
        final LinearLayout listBox = new LinearLayout(this);
        listBox.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams llp = Ui.match();
        llp.topMargin = Ui.dp(this, 8);
        listBox.setLayoutParams(llp);
        cardBox.addView(listBox);

        final List<FrontApp.Info> recent = new ArrayList<FrontApp.Info>();
        final List<FrontApp.Info> all = new ArrayList<FrontApp.Info>();
        final TextView loading = Ui.text(this, "正在读取应用列表…", 12.5f, 0xFF8B93A1, false);
        listBox.addView(loading);
        pool.execute(new Runnable() {
            @Override
            public void run() {
                final List<FrontApp.Info> r = FrontApp.recent(UninstallPromptActivity.this, 12);
                final List<FrontApp.Info> a = FrontApp.allLaunchable(UninstallPromptActivity.this);
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        if (isFinishing()) return;
                        recent.addAll(r);
                        all.addAll(a);
                        fillList(listBox, recent, all, "");
                    }
                });
            }
        });

        search.addTextChangedListener(new android.text.TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void onTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void afterTextChanged(android.text.Editable e) {
                fillList(listBox, recent, all, e == null ? "" : e.toString().trim());
            }
        });

        Button sys = Ui.button(this, "还是找不到？打开系统应用管理", 0xFF1F242C);
        sys.setTextSize(12.5f);
        LinearLayout.LayoutParams ylp = Ui.match();
        ylp.topMargin = Ui.dp(this, 12);
        sys.setLayoutParams(ylp);
        sys.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_APPLICATIONS_SETTINGS));
                } catch (Throwable ignored) {
                }
                finish();
            }
        });
        cardBox.addView(sys);

        Button cancel = Ui.button(this, "关闭", 0xFF2A2E36);
        LinearLayout.LayoutParams clp = Ui.match();
        clp.topMargin = Ui.dp(this, 8);
        cancel.setLayoutParams(clp);
        cancel.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        cardBox.addView(cancel);
    }

    /** 渲染列表：关键词为空时先"最近使用"再"全部应用"，有关键词时只显示筛选结果 */
    private void fillList(LinearLayout box, List<FrontApp.Info> recent, List<FrontApp.Info> all,
                          String q) {
        box.removeAllViews();
        String key = q.toLowerCase(Locale.US);
        boolean filtering = key.length() > 0;

        int shown = 0;
        if (!filtering) {
            if (!recent.isEmpty()) {
                box.addView(sectionLabel("最近使用 · " + recent.size()));
                for (FrontApp.Info info : recent) {
                    box.addView(row(info));
                    shown++;
                }
            }
        }

        List<FrontApp.Info> hit = new ArrayList<FrontApp.Info>();
        java.util.HashSet<String> inRecent = new java.util.HashSet<String>();
        if (!filtering) {
            for (FrontApp.Info i : recent) inRecent.add(i.pkg);
        }
        for (FrontApp.Info i : all) {
            if (!filtering && inRecent.contains(i.pkg)) continue;
            if (filtering && !(i.label.toLowerCase(Locale.US).contains(key)
                    || i.pkg.toLowerCase(Locale.US).contains(key))) continue;
            hit.add(i);
        }

        if (hit.isEmpty() && shown == 0) {
            box.addView(Ui.text(this, filtering ? "没有匹配的应用" : "没有可用的应用列表",
                    12.5f, 0xFF8B93A1, false));
            return;
        }
        box.addView(sectionLabel((filtering ? "搜索结果" : "全部应用") + " · " + hit.size() + " 个"));
        int cap = 250;
        for (int i = 0; i < hit.size() && i < cap; i++) {
            box.addView(row(hit.get(i)));
        }
        if (hit.size() > cap) {
            box.addView(Ui.text(this, "只列出前 " + cap + " 个，用上面的搜索框缩小范围",
                    11.5f, 0xFF6B7280, false));
        }
    }

    private TextView sectionLabel(String s) {
        TextView tv = Ui.text(this, s, 11.5f, 0xFF6B7280, true);
        LinearLayout.LayoutParams lp = Ui.match();
        lp.topMargin = Ui.dp(this, 12);
        lp.bottomMargin = Ui.dp(this, 2);
        tv.setLayoutParams(lp);
        return tv;
    }

    private View row(final FrontApp.Info info) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackground(Ui.round(0xFF1F242C, Ui.dp(this, 12), 0));
        int rp = Ui.dp(this, 10);
        row.setPadding(rp, rp, rp, rp);
        row.setClickable(true);
        LinearLayout.LayoutParams rlp = Ui.match();
        rlp.topMargin = Ui.dp(this, 6);
        row.setLayoutParams(rlp);

        ImageView iv = new ImageView(this);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(Ui.dp(this, 34), Ui.dp(this, 34));
        ilp.rightMargin = Ui.dp(this, 10);
        iv.setLayoutParams(ilp);
        if (info.icon != null) iv.setImageDrawable(info.icon);

        LinearLayout tt = new LinearLayout(this);
        tt.setOrientation(LinearLayout.VERTICAL);
        tt.addView(Ui.text(this, info.label, 14, Color.WHITE, false));
        tt.addView(Ui.text(this, info.pkg, 10.5f, 0xFF6B7280, false));

        row.addView(iv);
        row.addView(tt, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                select(info);
            }
        });
        return row;
    }

    private void uninstall(String pkg) {
        try {
            startActivity(new Intent(Intent.ACTION_DELETE, Uri.parse("package:" + pkg)));
            LogStore.add(this, "紧急", "摇一摇触发卸载：" + pkg, 2);
        } catch (Throwable t) {
            LogStore.add(this, "紧急", "卸载调用失败：" + pkg, 2);
        }
        finish();
    }

    @Override
    protected void onPause() {
        super.onPause();
        // 不是自己关的，而是被别的应用顶掉：这是抢占前台的直接证据，记下来交给常驻服务处置
        final FrontApp.Info sel = selected;
        ui.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (isFinishing()) return;
                FrontApp.Info now = FrontApp.current(UninstallPromptActivity.this);
                if (now == null) return;
                if (sel != null && now.pkg.equals(sel.pkg)) return;
                LockWatch.markCovered(UninstallPromptActivity.this, now.pkg);
                LogStore.add(UninstallPromptActivity.this, "拦截",
                        "处置界面被 " + now.pkg + " 顶掉", 2);
            }
        }, 900);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        pool.shutdownNow();
    }
}