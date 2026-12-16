package com.fengxue.guard;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 调用图与可达性分析（v1.8 新引擎）。
 *
 * 传统特征码只能回答"这个应用里有没有出现 sendTextMessage"。
 * 但工具类应用、SDK、反射字符串里都可能出现这个词，出现 ≠ 会执行。
 *
 * 这里做的事：
 *   1. 解析 classes*.dex，拿到每个方法的 code_item 字节码
 *   2. 逐条走指令（按 Dalvik 指令宽度表推进，不是字节扫），提取 invoke-* 的目标方法
 *   3. 建调用图：method_idx → 被调用 method_idx 集合（CSR 存储，省内存）
 *   4. 从生命周期入口（onCreate / onReceive / onStartCommand / run / main …）做 BFS
 *   5. 看敏感 API 是否真的"从入口走得到"，并还原那条路径
 *
 * 结论于是从"有嫌疑"变成"有路径"：哪一行代码能走到发短信，路径是什么。
 */
public final class DexGraph {

    /** 一条从入口到敏感 API 的调用链 */
    public static final class Chain {
        public String sink = "";           // 敏感 API 名
        public String tag = "";            // 分类：SMS_SEND / EXEC / DEX_LOAD …
        public int depth;
        public final List<String> steps = new ArrayList<String>();
    }

    public static final class Result {
        public int methods = 0;
        public int edges = 0;
        public int entries = 0;
        public int reachable = 0;
        public boolean truncated = false;
        public final List<Chain> chains = new ArrayList<Chain>();

        public boolean has(String tag) {
            for (Chain c : chains) if (tag.equals(c.tag)) return true;
            return false;
        }
    }

    private static final int MAX_METHODS = 400_000;
    private static final int MAX_EDGES = 6_000_000;
    private static final int MAX_INSNS = 40_000_000;
    private static final int MAX_CHAINS = 24;

    private static final String[] LIFECYCLE = {
            "onCreate", "onStart", "onResume", "onStartCommand", "onBind", "onReceive",
            "onHandleIntent", "doInBackground", "run", "main", "attachBaseContext",
            "onServiceConnected", "handleMessage", "onCreateView", "onViewCreated",
            "onActivityCreated", "onClick", "onNewIntent", "<clinit>", "onUpgrade"
    };

    /** 敏感落点：类描述符 + 方法名 + 分类 */
    private static final String[][] SINKS = {
            {"Landroid/telephony/SmsManager;", "sendTextMessage", "SMS_SEND"},
            {"Landroid/telephony/SmsManager;", "sendMultipartTextMessage", "SMS_SEND"},
            {"Landroid/telephony/SmsManager;", "sendDataMessage", "SMS_SEND"},
            {"Landroid/telephony/SmsMessage;", "createFromPdu", "SMS_READ"},
            {"Ljava/lang/Runtime;", "exec", "EXEC"},
            {"Ljava/lang/ProcessBuilder;", "start", "EXEC"},
            {"Ldalvik/system/DexClassLoader;", "<init>", "DEX_LOAD"},
            {"Ldalvik/system/InMemoryDexClassLoader;", "<init>", "DEX_LOAD"},
            {"Ljava/lang/System;", "load", "NATIVE_LOAD"},
            {"Ljava/lang/System;", "loadLibrary", "NATIVE_LOAD"},
            {"Landroid/telephony/TelephonyManager;", "getDeviceId", "PRIVACY"},
            {"Landroid/telephony/TelephonyManager;", "getSubscriberId", "PRIVACY"},
            {"Landroid/location/LocationManager;", "requestLocationUpdates", "PRIVACY"},
            {"Landroid/media/MediaRecorder;", "start", "RECORD"},
            {"Landroid/hardware/Camera;", "open", "CAMERA"},
            {"Landroid/content/pm/PackageManager;", "setComponentEnabledSetting", "HIDE_ICON"},
            {"Landroid/app/admin/DevicePolicyManager;", "lockNow", "ADMIN"},
            {"Ljava/net/HttpURLConnection;", "connect", "NET"},
            {"Lorg/apache/http/impl/client/DefaultHttpClient;", "execute", "NET"},
            {"Lokhttp3/OkHttpClient;", "newCall", "NET"}
    };

    public static Result analyze(File apk) {
        Result out = new Result();
        ZipFile zip = null;
        try {
            zip = new ZipFile(apk);
            List<String> names = new ArrayList<String>();
            Enumeration<? extends ZipEntry> en = zip.entries();
            while (en.hasMoreElements()) {
                String n = en.nextElement().getName();
                if (n.startsWith("classes") && n.endsWith(".dex") && n.indexOf('/') < 0) names.add(n);
            }
            // 多 dex 合并成一张图：每个 dex 单独解析后并图代价高，这里按 dex 顺序拼装偏移空间
            Graph g = new Graph();
            for (String n : names) {
                ZipEntry e = zip.getEntry(n);
                if (e == null || e.getSize() <= 0 || e.getSize() > 24L * 1024 * 1024) continue;
                byte[] d = readAll(zip.getInputStream(e), 24 * 1024 * 1024);
                if (d == null) continue;
                parseDex(d, g);
                if (g.methods >= MAX_METHODS || g.edgeN >= MAX_EDGES) {
                    out.truncated = true;
                    break;
                }
            }
            out.methods = g.methods;
            out.edges = g.edgeN;
            build(out, g);
        } catch (Throwable t) {
            out.truncated = true;
        } finally {
            if (zip != null) {
                try {
                    zip.close();
                } catch (IOException ignored) {
                }
            }
        }
        return out;
    }

    // ---------------- 图结构 ----------------

    private static final class Graph {
        int methods = 0;
        int edgeN = 0;
        int[] edgeFrom = new int[1 << 16];
        int[] edgeTo = new int[1 << 16];
        String[] methodCls = new String[1 << 12];
        String[] methodName = new String[1 << 12];
        String[] entries = new String[1 << 12];

        int addMethod(String cls, String name) {
            if (methods >= methodCls.length) {
                int cap = Math.min(MAX_METHODS, methodCls.length * 2);
                String[] a = new String[cap];
                String[] b = new String[cap];
                System.arraycopy(methodCls, 0, a, 0, methods);
                System.arraycopy(methodName, 0, b, 0, methods);
                methodCls = a;
                methodName = b;
                if (cap > entries.length) {
                    String[] c = new String[cap];
                    System.arraycopy(entries, 0, c, 0, entries.length);
                    entries = c;
                }
            }
            methodCls[methods] = cls;
            methodName[methods] = name;
            return methods++;
        }

        void addEdge(int from, int to) {
            if (from < 0 || to < 0 || from >= methods || to >= methods) return;
            if (edgeN >= edgeFrom.length) {
                if (edgeN >= MAX_EDGES) return;
                int cap = Math.min(MAX_EDGES, edgeFrom.length * 2);
                int[] a = new int[cap];
                int[] b = new int[cap];
                System.arraycopy(edgeFrom, 0, a, 0, edgeN);
                System.arraycopy(edgeTo, 0, b, 0, edgeN);
                edgeFrom = a;
                edgeTo = b;
            }
            edgeFrom[edgeN] = from;
            edgeTo[edgeN] = to;
            edgeN++;
        }
    }

    // ---------------- DEX 解析 ----------------

    private static void parseDex(byte[] d, Graph g) {
        if (d.length < 0x70) return;
        if (!(d[0] == 'd' && d[1] == 'e' && d[2] == 'x' && d[3] == '\n')) return;

        int stringIdsSize = u4(d, 0x38), stringIdsOff = u4(d, 0x3C);
        int typeIdsSize = u4(d, 0x40), typeIdsOff = u4(d, 0x44);
        int methodIdsSize = u4(d, 0x58), methodIdsOff = u4(d, 0x5C);
        int classDefsSize = u4(d, 0x60), classDefsOff = u4(d, 0x64);
        if (stringIdsSize <= 0 || stringIdsOff <= 0 || methodIdsSize <= 0) return;
        if (methodIdsSize > MAX_METHODS) return;

        String[] strings = new String[stringIdsSize];
        for (int i = 0; i < stringIdsSize; i++) {
            int p = stringIdsOff + i * 4;
            if (p + 4 > d.length) break;
            int off = u4(d, p);
            if (off <= 0 || off >= d.length) continue;
            int q = off;
            int shift = 0;
            while (q < d.length) {
                int b = d[q++] & 0xFF;
                shift += 7;
                if ((b & 0x80) == 0 || shift > 28) break;
            }
            int end = q;
            while (end < d.length && d[end] != 0) end++;
            if (end <= q || end - q > 256) continue;
            strings[i] = new String(d, q, end - q, java.nio.charset.Charset.forName("UTF-8"));
        }

        String[] types = new String[Math.max(0, typeIdsSize)];
        for (int i = 0; i < typeIdsSize; i++) {
            int p = typeIdsOff + i * 4;
            if (p + 4 > d.length) break;
            int si = u4(d, p);
            if (si >= 0 && si < strings.length) types[i] = strings[si];
        }

        // 方法表：本地 method_idx → 全局节点
        int[] localToGlobal = new int[methodIdsSize];
        java.util.Arrays.fill(localToGlobal, -1);
        for (int i = 0; i < methodIdsSize; i++) {
            int p = methodIdsOff + i * 8;
            if (p + 8 > d.length) break;
            int clsIdx = u2(d, p);
            int nameIdx = u4(d, p + 4);
            String cls = (clsIdx >= 0 && clsIdx < types.length) ? types[clsIdx] : null;
            String nm = (nameIdx > 0 && nameIdx < strings.length) ? strings[nameIdx] : null;
            if (cls == null || nm == null) continue;
            localToGlobal[i] = g.addMethod(cls, nm);
        }

        if (classDefsSize <= 0 || classDefsOff <= 0) return;
        long insnBudget = MAX_INSNS;

        for (int ci = 0; ci < classDefsSize; ci++) {
            int p = classDefsOff + ci * 32;
            if (p + 32 > d.length) break;
            int classDataOff = u4(d, p + 24);
            if (classDataOff <= 0 || classDataOff >= d.length) continue;

            int[] cur = new int[]{classDataOff};
            int staticFields = uleb(d, cur);
            int instanceFields = uleb(d, cur);
            int directMethods = uleb(d, cur);
            int virtualMethods = uleb(d, cur);
            for (int i = 0; i < staticFields + instanceFields; i++) {
                uleb(d, cur);
                uleb(d, cur);
            }
            int methodIdx = 0;
            for (int block = 0; block < 2; block++) {
                int count = block == 0 ? directMethods : virtualMethods;
                if (block == 1) methodIdx = 0;
                for (int i = 0; i < count; i++) {
                    int diff = uleb(d, cur);
                    uleb(d, cur);              // access_flags
                    int codeOff = uleb(d, cur);
                    methodIdx += diff;
                    if (codeOff <= 0 || codeOff >= d.length) continue;
                    if (methodIdx < 0 || methodIdx >= methodIdsSize) continue;
                    int gid = localToGlobal[methodIdx];
                    if (gid < 0) continue;
                    String nm = g.methodName[gid];
                    if (nm != null && isLifecycle(nm) && g.entries[gid] == null) {
                        g.entries[gid] = nm;
                    }
                    if (insnBudget > 0) {
                        insnBudget -= decodeCode(d, codeOff, gid, g, localToGlobal, methodIdsSize);
                    }
                }
            }
        }
    }

    /** 走一遍某个方法的字节码，把 invoke 的目标记成边；返回处理的指令数 */
    private static int decodeCode(byte[] d, int codeOff, int caller, Graph g,
                                  int[] localToGlobal, int methodIdsSize) {
        if (codeOff + 16 > d.length) return 0;
        int insnsSize = u4(d, codeOff + 12);
        if (insnsSize <= 0 || insnsSize > 200_000) return 0;
        int base = codeOff + 16;
        if (base + (long) insnsSize * 2 > d.length) return 0;

        int i = 0;
        int processed = 0;
        while (i < insnsSize) {
            int unit = u2(d, base + i * 2);
            int op = unit & 0xFF;
            int hi = (unit >>> 8) & 0xFF;

            // payload 伪指令（packed-switch 0x0100、sparse-switch 0x0200、fill-array-data 0x0300）
            // 的低 8 位都是 0，会被当成 nop 按 1 个单位走过去，后面整段数据被当指令解析，
            // 方法内偏移全错、调用边丢掉或造假。按 payload 自带长度整块跳过。
            if (op == 0x00) {
                if (hi == 0x01 && i + 1 < insnsSize) {     // packed-switch-payload
                    int size = u2(d, base + (i + 1) * 2);
                    if (size < 0 || size > 65535) break;
                    i += 4 + size * 2;
                    processed++;
                    continue;
                }
                if (hi == 0x02 && i + 1 < insnsSize) {     // sparse-switch-payload
                    int size = u2(d, base + (i + 1) * 2);
                    if (size < 0 || size > 65535) break;
                    i += 2 + size * 4;
                    processed++;
                    continue;
                }
                if (hi == 0x03 && i + 2 < insnsSize) {     // fill-array-data-payload
                    int elemWidth = u2(d, base + (i + 1) * 2) & 0xFF;
                    int size = u4(d, base + (i + 2) * 2);
                    if (size < 0 || size > 1_000_000 || elemWidth <= 0) break;
                    i += 4 + (size * elemWidth + 1) / 2;
                    processed++;
                    continue;
                }
            }

            int w = width(op);
            if (w <= 0) w = 1;
            processed++;

            if (op >= 0x6e && op <= 0x72 || op >= 0x74 && op <= 0x78) {
                if (i + 1 < insnsSize) {
                    int midx = u2(d, base + (i + 1) * 2);
                    if (midx >= 0 && midx < methodIdsSize) {
                        int callee = localToGlobal[midx];
                        if (callee >= 0) g.addEdge(caller, callee);
                    }
                }
            }
            i += w;
        }
        return processed;
    }

    /** Dalvik 指令宽度（单位：16 位 code unit），0 表示非法/未使用 */
    private static int width(int op) {
        if (op <= 0x00) return 1;                       // nop
        if (op <= 0x09) return op == 0x02 ? 2 : (op == 0x03 ? 3
                : (op == 0x05 ? 2 : (op == 0x06 ? 3 : (op == 0x08 ? 2 : (op == 0x09 ? 3 : 1)))));
        if (op <= 0x11) return 1;
        if (op == 0x12) return 1;                       // const/4
        if (op == 0x13) return 2;
        if (op == 0x14) return 3;
        if (op == 0x15) return 2;
        if (op == 0x16) return 2;
        if (op == 0x17) return 3;
        if (op == 0x18) return 5;
        if (op == 0x19) return 2;
        if (op == 0x1a) return 2;
        if (op == 0x1b) return 3;
        if (op == 0x1c) return 2;
        if (op == 0x1d || op == 0x1e) return 1;
        if (op == 0x1f) return 2;
        if (op == 0x20) return 2;
        if (op == 0x21) return 1;
        if (op == 0x22) return 2;
        if (op == 0x23) return 2;
        if (op == 0x24) return 3;
        if (op == 0x25) return 3;
        if (op == 0x26) return 3;
        if (op == 0x27) return 1;
        if (op == 0x28) return 1;
        if (op == 0x29) return 2;
        if (op == 0x2a) return 3;
        if (op == 0x2b || op == 0x2c) return 3;
        if (op >= 0x2d && op <= 0x31) return 2;
        if (op >= 0x32 && op <= 0x3d) return 2;
        if (op >= 0x3e && op <= 0x43) return 2;
        if (op >= 0x44 && op <= 0x51) return 2;
        if (op >= 0x52 && op <= 0x6d) return 2;
        if (op >= 0x6e && op <= 0x72) return 3;
        if (op == 0x73) return 1;
        if (op >= 0x74 && op <= 0x78) return 3;
        if (op >= 0x79 && op <= 0x7a) return 1;
        if (op >= 0x7b && op <= 0x8f) return 1;
        if (op >= 0x90 && op <= 0xaf) return 2;
        if (op >= 0xb0 && op <= 0xcf) return 1;
        if (op >= 0xd0 && op <= 0xd7) return 2;
        if (op >= 0xd8 && op <= 0xe2) return 2;
        if (op >= 0xe3 && op <= 0xf9) return 1;
        if (op == 0xfa || op == 0xfb) return 4;
        if (op == 0xfc || op == 0xfd) return 3;
        if (op == 0xfe || op == 0xff) return 2;
        return 1;
    }

    // ---------------- 可达性与路径 ----------------

    private static void build(Result out, Graph g) {
        int n = g.methods;
        if (n <= 0) return;

        // CSR
        int[] start = new int[n + 1];
        for (int e = 0; e < g.edgeN; e++) {
            int f = g.edgeFrom[e];
            if (f >= 0 && f < n) start[f + 1]++;
        }
        for (int i = 0; i < n; i++) start[i + 1] += start[i];
        int[] adj = new int[g.edgeN];
        int[] cursor = new int[n];
        System.arraycopy(start, 0, cursor, 0, n);
        for (int e = 0; e < g.edgeN; e++) {
            int f = g.edgeFrom[e];
            if (f < 0 || f >= n) continue;
            int idx = cursor[f]++;
            if (idx < adj.length) adj[idx] = g.edgeTo[e];
        }

        // BFS from entries
        int[] parent = new int[n];
        java.util.Arrays.fill(parent, -2);
        int[] queue = new int[n];
        int head = 0, tail = 0;
        for (int i = 0; i < n; i++) {
            if (g.entries[i] != null) {
                parent[i] = i;
                queue[tail++] = i;
                out.entries++;
            }
        }
        while (head < tail) {
            int cur = queue[head++];
            for (int k = start[cur]; k < start[cur + 1]; k++) {
                int nx = adj[k];
                if (nx < 0 || nx >= n || parent[nx] != -2) continue;
                parent[nx] = cur;
                queue[tail++] = nx;
            }
        }
        out.reachable = tail;

        // 找可达的敏感落点，还原路径。
        // 每个 tag 最多留 2 条：以前按方法索引截断，先扫到的 EXEC / NATIVE_LOAD 会把后面的
        // SMS_READ 之类整类挤掉，用户看到「有链」但看不到是哪一类。
        java.util.Map<String, Integer> perTag = new java.util.HashMap<String, Integer>();
        for (int i = 0; i < n; i++) {
            if (out.chains.size() >= MAX_CHAINS) break;
            if (parent[i] == -2) continue;
            String cls = g.methodCls[i];
            String nm = g.methodName[i];
            if (cls == null || nm == null) continue;
            for (String[] s : SINKS) {
                if (!s[0].equals(cls) || !s[1].equals(nm)) continue;
                Integer got = perTag.get(s[2]);
                if (got != null && got >= 2) break;
                Chain c = new Chain();
                c.sink = simple(cls) + "." + nm;
                c.tag = s[2];
                List<String> rev = new ArrayList<String>();
                int cur = i;
                int guard = 0;
                while (cur >= 0 && cur != parent[cur] && guard++ < 40) {
                    rev.add(fmt(g, cur));
                    cur = parent[cur];
                }
                if (cur >= 0) rev.add(fmt(g, cur));
                java.util.Collections.reverse(rev);
                c.depth = rev.size();
                // 只保留首尾 + 中间最多 4 层，避免刷屏
                if (rev.size() <= 6) {
                    c.steps.addAll(rev);
                } else {
                    c.steps.addAll(rev.subList(0, 3));
                    c.steps.add("…（跳过 " + (rev.size() - 5) + " 层）");
                    c.steps.addAll(rev.subList(rev.size() - 2, rev.size()));
                }
                out.chains.add(c);
                perTag.put(s[2], (got == null ? 0 : got) + 1);
                break;
            }
        }
    }

    private static String fmt(Graph g, int idx) {
        String cls = g.methodCls[idx];
        String nm = g.methodName[idx];
        return simple(cls) + "." + nm;
    }

    private static String simple(String desc) {
        if (desc == null) return "?";
        int i = desc.lastIndexOf('/');
        String s = i >= 0 ? desc.substring(i + 1) : desc;
        if (s.endsWith(";")) s = s.substring(0, s.length() - 1);
        return s;
    }

    private static boolean isLifecycle(String name) {
        for (String l : LIFECYCLE) if (l.equals(name)) return true;
        return false;
    }

    // ---------------- 字节读取 ----------------

    private static int u4(byte[] d, int off) {
        return (d[off] & 0xFF) | ((d[off + 1] & 0xFF) << 8)
                | ((d[off + 2] & 0xFF) << 16) | ((d[off + 3] & 0xFF) << 24);
    }

    private static int u2(byte[] d, int off) {
        return (d[off] & 0xFF) | ((d[off + 1] & 0xFF) << 8);
    }

    private static int uleb(byte[] d, int[] pos) {
        int result = 0;
        int shift = 0;
        int p = pos[0];
        while (p < d.length) {
            int b = d[p++] & 0xFF;
            result |= (b & 0x7F) << shift;
            if ((b & 0x80) == 0) break;
            shift += 7;
            if (shift > 28) break;
        }
        pos[0] = p;
        return result;
    }

    private static byte[] readAll(InputStream in, long cap) {
        try {
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream(1 << 20);
            byte[] buf = new byte[64 * 1024];
            long total = 0;
            int n;
            while ((n = in.read(buf)) > 0) {
                bos.write(buf, 0, n);
                total += n;
                if (total >= cap) break;
            }
            return bos.toByteArray();
        } catch (Throwable t) {
            return null;
        } finally {
            try {
                in.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private DexGraph() {
    }
}