package com.fengxue.guard;

import android.content.Context;
import android.os.Environment;
import android.os.FileObserver;
import android.os.PowerManager;
import android.os.SystemClock;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 文件行为监视器。
 *
 * 只能看到"某个目录里有文件被删/被创建"，Android 不给普通应用"是谁删的"这个字段。
 * 所以归因靠三件事叠加：当前前台是谁 + 该目录敏感度 + 应用自身的静态评分。
 * 这一点在 README 里写清楚了，不吹成"精确溯源"。
 */
public final class BehaviorWatch {

    public interface Listener {
        void onBurst(Snapshot s);
    }

    /** 一次突发事件的统计快照 */
    public static final class Snapshot {
        public int dels10;
        public int burst1s;
        public int creates10;
        public int renames10;
        public int distinctDirs;
        public float dirSensitive;
        public boolean mediaDel;
        public boolean docDel;
        public boolean hiddenDel;
        public boolean inAndroidData;
        public boolean screenOff;
        public boolean night;
        public String fgPkg = "";
        public String fgLabel = "";
        public String firstDir = "";
        public String summary = "";
    }

    private static final class Ev {
        long t;
        int kind;      // 0 删 1 建 2 改名
        int dirIdx;
        String name;
        String dirPath;
    }

    private static BehaviorWatch instance;

    private final Context ctx;
    private final List<FileObserver> observers = new ArrayList<FileObserver>();
    private final Deque<Ev> window = new ArrayDeque<Ev>();
    private final String[] dirs;
    private Listener listener;
    private long lastFire = 0;
    private boolean running = false;

    private BehaviorWatch(Context c) {
        this.ctx = c.getApplicationContext();
        this.dirs = collectDirs();
    }

    public static synchronized BehaviorWatch get(Context c) {
        if (instance == null) instance = new BehaviorWatch(c);
        return instance;
    }

    private String[] collectDirs() {
        List<String> out = new ArrayList<String>();
        try {
            File root = Environment.getExternalStorageDirectory();
            String[] subs = {
                    "/DCIM/Camera", "/DCIM", "/Pictures", "/Pictures/Screenshots",
                    "/Movies", "/Download", "/Documents", "/Music",
                    "/Android/data", "/Android/media"
            };
            for (String s : subs) {
                File f = new File(root, s);
                if (f.isDirectory() && f.canRead()) out.add(f.getAbsolutePath());
            }
        } catch (Throwable ignored) {
        }
        return out.toArray(new String[0]);
    }

    public String[] watchedDirs() {
        return dirs;
    }

    public boolean isRunning() {
        return running;
    }

    public void setListener(Listener l) {
        this.listener = l;
    }

    @SuppressWarnings("deprecation")
    public synchronized void start() {
        if (running) return;
        for (int i = 0; i < dirs.length; i++) {
            final int idx = i;
            watchOne(dirs[i], idx);
            // FileObserver 不递归：只盯 DCIM/Camera 顶层的话，DCIM/Camera/2026/ 里的批量删除看不见。
            // 再给每个根目录挂一层子目录（相机按年月分目录，实际文件都在这一层）。
            try {
                File root = new File(dirs[i]);
                File[] subs = root.listFiles();
                if (subs != null) {
                    for (File sub : subs) {
                        if (sub != null && sub.isDirectory()) watchOne(sub.getAbsolutePath(), idx);
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        running = true;
    }

    @SuppressWarnings("deprecation")
    private void watchOne(String path, final int idx) {
        try {
            FileObserver fo = new FileObserver(path,
                    FileObserver.DELETE | FileObserver.CREATE | FileObserver.MOVED_FROM
                            | FileObserver.MOVED_TO | FileObserver.DELETE_SELF) {
                @Override
                public void onEvent(int event, String name) {
                    if (name == null) return;
                    int k = -1;
                    if ((event & FileObserver.DELETE) != 0 || (event & FileObserver.MOVED_FROM) != 0) k = 0;
                    else if ((event & FileObserver.CREATE) != 0 || (event & FileObserver.MOVED_TO) != 0) k = 1;
                    if (k < 0) return;
                    record(k, idx, name, path);
                }
            };
            fo.startWatching();
            observers.add(fo);
        } catch (Throwable ignored) {
        }
    }

    public synchronized void stop() {
        for (FileObserver fo : observers) {
            try {
                fo.stopWatching();
            } catch (Throwable ignored) {
            }
        }
        observers.clear();
        window.clear();
        running = false;
    }

    private void record(int kind, int dirIdx, String name, String dirPath) {
        Ev e = new Ev();
        e.t = SystemClock.elapsedRealtime();
        e.kind = kind;
        e.dirIdx = dirIdx;
        e.name = name;
        e.dirPath = dirPath;
        Snapshot s;
        synchronized (this) {
            window.addLast(e);
            long now = e.t;
            while (!window.isEmpty() && now - window.peekFirst().t > 10000) window.pollFirst();
            if (kind != 0) return;
            if (now - lastFire < 12000) return;
            s = snapshotLocked(now);
            if (s.dels10 < 4 && !(s.mediaDel && s.dels10 >= 2)) return;
            lastFire = now;
        }
        Listener l = listener;
        if (l != null) l.onBurst(s);
    }

    private Snapshot snapshotLocked(long now) {
        Snapshot s = new Snapshot();
        Set<Integer> seen = new HashSet<Integer>();
        int dels1sMax = 0;
        long[] times = new long[64];
        int tn = 0;
        for (Ev e : window) {
            if (now - e.t <= 10000) {
                if (e.kind == 0) {
                    s.dels10++;
                    seen.add(e.dirIdx);
                    if (tn < 64) times[tn++] = e.t;
                    String n = e.name == null ? "" : e.name.toLowerCase(Locale.US);
                    if (isMedia(n)) s.mediaDel = true;
                    if (isDoc(n)) s.docDel = true;
                    if (n.startsWith(".")) s.hiddenDel = true;
                    if (e.dirPath != null && e.dirPath.contains("/Android/")) s.inAndroidData = true;
                    if (s.firstDir.length() == 0) s.firstDir = e.dirPath;
                } else if (e.kind == 1) {
                    s.creates10++;
                } else {
                    s.renames10++;
                }
            }
        }
        // 统计 1 秒内的最大删除密度
        for (int i = 0; i < tn; i++) {
            int c = 0;
            for (int j = i; j < tn; j++) {
                if (times[j] - times[i] <= 1000) c++;
                else break;
            }
            if (c > dels1sMax) dels1sMax = c;
        }
        s.burst1s = dels1sMax;
        s.distinctDirs = seen.size();
        s.dirSensitive = sensitivity(s.firstDir);
        try {
            PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
            s.screenOff = pm != null && !pm.isInteractive();
        } catch (Throwable ignored) {
        }
        int h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
        s.night = h >= 0 && h < 6;
        try {
            FrontApp.Info info = FrontApp.current(ctx);
            if (info != null) {
                s.fgPkg = info.pkg == null ? "" : info.pkg;
                s.fgLabel = info.label == null ? "" : info.label;
            }
        } catch (Throwable ignored) {
        }
        s.summary = buildSummary(s);
        return s;
    }

    private String buildSummary(Snapshot s) {
        SimpleDateFormat f = new SimpleDateFormat("HH:mm:ss", Locale.US);
        StringBuilder sb = new StringBuilder();
        sb.append(f.format(new java.util.Date())).append(" 10 秒内删除 ").append(s.dels10)
                .append(" 个文件，峰值 ").append(s.burst1s).append(" 个/秒");
        if (s.distinctDirs > 1) sb.append("，跨 ").append(s.distinctDirs).append(" 个目录");
        if (s.mediaDel) sb.append("，含照片/视频");
        if (s.docDel) sb.append("，含文档");
        if (s.hiddenDel) sb.append("，含隐藏文件");
        if (s.inAndroidData) sb.append("，位于 Android/data");
        if (s.firstDir.length() > 0) sb.append("，起始目录 ").append(s.firstDir);
        return sb.toString();
    }

    static boolean isMedia(String n) {
        return n.endsWith(".jpg") || n.endsWith(".jpeg") || n.endsWith(".png")
                || n.endsWith(".heic") || n.endsWith(".webp") || n.endsWith(".gif")
                || n.endsWith(".mp4") || n.endsWith(".mov") || n.endsWith(".mkv")
                || n.endsWith(".3gp") || n.endsWith(".avi");
    }

    static boolean isDoc(String n) {
        return n.endsWith(".pdf") || n.endsWith(".doc") || n.endsWith(".docx")
                || n.endsWith(".xls") || n.endsWith(".xlsx") || n.endsWith(".ppt")
                || n.endsWith(".pptx") || n.endsWith(".txt") || n.endsWith(".db")
                || n.endsWith(".sqlite") || n.endsWith(".zip") || n.endsWith(".rar");
    }

    /** 目录敏感度：相册 > 下载/文档 > Android/data */
    static float sensitivity(String dir) {
        if (dir == null) return 0.3f;
        String d = dir.toLowerCase(Locale.US);
        if (d.contains("/dcim") || d.contains("/pictures")) return 1.0f;
        if (d.contains("/download")) return 0.7f;
        if (d.contains("/documents")) return 0.8f;
        if (d.contains("/movies")) return 0.6f;
        if (d.contains("/android/data")) return 0.4f;
        return 0.5f;
    }
}