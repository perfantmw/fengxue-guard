package com.fengxue.guard;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 解析 APK 内 classes*.dex 的结构化表：string_ids / type_ids / method_ids / class_defs。
 *
 * v2 相比 v1 的关键改动：读 class_defs 拿到 superclass，能判断"是否真的实现了
 * AccessibilityService / DeviceAdminReceiver / NotificationListenerService"，
 * 而不是"字符串里出现了这个类名"。后者是 MT管理器、Termux 被误判成木马的直接原因。
 */
public final class DexScan {

    private static final int MAX_DEX_BYTES = 16 * 1024 * 1024;
    private static final int MAX_DEX_FILES = 8;

    private static final String T_ACCESSIBILITY = "Landroid/accessibilityservice/AccessibilityService;";
    private static final String T_DEVICE_ADMIN = "Landroid/app/admin/DeviceAdminReceiver;";
    private static final String T_NOTIFY_LISTENER = "Landroid/service/notification/NotificationListenerService;";

    public static final class Result {
        public final Set<String> classes = new HashSet<String>();
        public final Set<String> methods = new HashSet<String>();
        public final Map<String, String> supers = new HashMap<String, String>();

        public int stringCount = 0;
        public int dexCount = 0;
        public int methodCount = 0;
        public boolean looksPacked = false;

        // 结构性事实（HARD 证据的原料）
        public boolean implAccessibility = false;   // 真的声明了继承无障碍服务的类
        public boolean implDeviceAdmin = false;     // 真的声明了设备管理器接收器
        public boolean implNotifyListener = false;  // 真的声明了通知监听服务
        public boolean callSmsSend = false;         // 真的调用了发短信 API
        public boolean callSmsRead = false;         // 真的调用了读短信 API
        public boolean useInMemoryDex = false;
        public boolean hasXposed = false;
        public boolean hasFrida = false;
        public boolean dexInAssets = false;

        public final List<String> notes = new ArrayList<String>();
    }

    public static Result scan(File apk) {
        Result r = new Result();
        ZipFile zip = null;
        try {
            zip = new ZipFile(apk);
            List<String> dexNames = new ArrayList<String>();
            Enumeration<? extends ZipEntry> en = zip.entries();
            while (en.hasMoreElements()) {
                ZipEntry e = en.nextElement();
                String n = e.getName();
                if (n.startsWith("classes") && n.endsWith(".dex") && n.indexOf('/') < 0) dexNames.add(n);
            }
            if (dexNames.isEmpty()) {
                r.looksPacked = true;
                r.notes.add("APK 内没有 classes*.dex，代码被藏到别处（疑似加壳）");
                return r;
            }
            int i = 0;
            for (String n : dexNames) {
                if (i++ >= MAX_DEX_FILES) break;
                ZipEntry e = zip.getEntry(n);
                if (e == null || e.getSize() > MAX_DEX_BYTES) continue;
                byte[] data;
                try {
                    data = readAll(zip.getInputStream(e), MAX_DEX_BYTES);
                } catch (IOException io) {
                    continue;
                }
                r.dexCount++;
                parse(data, r);
            }
            if (r.dexCount > 0 && r.methodCount < 200) {
                r.looksPacked = true;
                r.notes.add("方法表异常小（" + r.methodCount + " 个方法），代码可能被加密/抽取壳");
            }
            int hidden = 0;
            en = zip.entries();
            while (en.hasMoreElements()) {
                String n = en.nextElement().getName().toLowerCase();
                if (n.startsWith("assets/") && n.endsWith(".dex")) hidden++;
            }
            if (hidden > 0) {
                r.dexInAssets = true;
                r.notes.add("assets 目录下发现 " + hidden + " 个 dex，动态加载特征明显");
            }
        } catch (Throwable t) {
            r.notes.add("DEX 解析失败：" + t.getClass().getSimpleName());
        } finally {
            if (zip != null) {
                try {
                    zip.close();
                } catch (IOException ignored) {
                }
            }
        }
        return r;
    }

    private static void parse(byte[] d, Result r) {
        if (d.length < 0x70) return;
        if (!(d[0] == 'd' && d[1] == 'e' && d[2] == 'x' && d[3] == '\n')) return;

        int stringIdsSize = readInt(d, 0x38);
        int stringIdsOff = readInt(d, 0x3C);
        int typeIdsSize = readInt(d, 0x40);
        int typeIdsOff = readInt(d, 0x44);
        int methodIdsSize = readInt(d, 0x58);
        int methodIdsOff = readInt(d, 0x5C);
        int classDefsSize = readInt(d, 0x60);
        int classDefsOff = readInt(d, 0x64);

        if (stringIdsSize <= 0 || stringIdsOff <= 0 || stringIdsOff >= d.length) return;
        if (stringIdsSize > 1_500_000) return;

        String[] strings = new String[stringIdsSize];
        for (int i = 0; i < stringIdsSize; i++) {
            int p = stringIdsOff + i * 4;
            if (p + 4 > d.length) break;
            int dataOff = readInt(d, p);
            if (dataOff <= 0 || dataOff >= d.length) continue;
            int q = dataOff;
            int shift = 0;
            while (q < d.length) {
                int b = d[q++] & 0xFF;
                shift += 7;
                if ((b & 0x80) == 0) break;
                if (shift > 28) break;
            }
            int end = q;
            while (end < d.length && d[end] != 0) end++;
            if (end <= q) continue;
            r.stringCount++;
            if (end - q > 200) continue;
            strings[i] = new String(d, q, end - q, java.nio.charset.Charset.forName("UTF-8"));
        }

        // 类型描述符
        if (typeIdsSize > 0 && typeIdsOff > 0 && typeIdsOff + typeIdsSize * 4 <= d.length) {
            for (int i = 0; i < typeIdsSize; i++) {
                int idx = readInt(d, typeIdsOff + i * 4);
                if (idx > 0 && idx < strings.length && strings[idx] != null) {
                    r.classes.add(strings[idx]);
                }
            }
        }

        // 方法表
        if (methodIdsSize > 0 && methodIdsOff > 0 && methodIdsOff + methodIdsSize * 8 <= d.length) {
            for (int i = 0; i < methodIdsSize; i++) {
                int p = methodIdsOff + i * 8;
                int classIdx = readShort(d, p);
                int nameIdx = readInt(d, p + 4);
                if (classIdx >= typeIdsSize || nameIdx <= 0 || nameIdx >= strings.length) continue;
                int typeOff = typeIdsOff + classIdx * 4;
                if (typeOff + 4 > d.length) continue;
                int descIdx = readInt(d, typeOff);
                if (descIdx <= 0 || descIdx >= strings.length) continue;
                String desc = strings[descIdx];
                String name = strings[nameIdx];
                if (desc == null || name == null) continue;
                r.methods.add(desc + "\u0000" + name);
                r.methodCount++;
            }
        }

        // class_defs：class_idx / access_flags / superclass_idx
        if (classDefsSize > 0 && classDefsOff > 0 && classDefsOff + classDefsSize * 32 <= d.length) {
            for (int i = 0; i < classDefsSize; i++) {
                int p = classDefsOff + i * 32;
                int classIdx = readInt(d, p);
                int superIdx = readInt(d, p + 8);
                String desc = typeDesc(classIdx, typeIdsSize, typeIdsOff, strings, d);
                if (desc == null) continue;
                r.classes.add(desc);
                if (desc.startsWith("Lde/robv/android/xposed/")) r.hasXposed = true;
                if (desc.startsWith("Lcom/frida/")) r.hasFrida = true;
                if (superIdx != -1) {
                    String sup = typeDesc(superIdx, typeIdsSize, typeIdsOff, strings, d);
                    if (sup != null) r.supers.put(desc, sup);
                }
            }
        }

        // 结构性事实
        if (!r.implAccessibility) r.implAccessibility = declaresSubclassOf(r, T_ACCESSIBILITY);
        if (!r.implDeviceAdmin) r.implDeviceAdmin = declaresSubclassOf(r, T_DEVICE_ADMIN);
        if (!r.implNotifyListener) r.implNotifyListener = declaresSubclassOf(r, T_NOTIFY_LISTENER);
        r.callSmsSend |= r.methods.contains("Landroid/telephony/SmsManager;\u0000sendTextMessage")
                || r.methods.contains("Landroid/telephony/SmsManager;\u0000sendMultipartTextMessage");
        r.callSmsRead |= r.methods.contains("Landroid/telephony/SmsMessage;\u0000createFromPdu");
        r.useInMemoryDex |= r.classes.contains("Ldalvik/system/InMemoryDexClassLoader;");
    }

    private static String typeDesc(int typeIdx, int typeSize, int typeOff, String[] strings, byte[] d) {
        if (typeIdx <= 0 || typeIdx >= typeSize) return null;
        int off = typeOff + typeIdx * 4;
        if (off + 4 > d.length) return null;
        int sIdx = readInt(d, off);
        if (sIdx <= 0 || sIdx >= strings.length) return null;
        return strings[sIdx];
    }

    /** 是否存在某个类，其父类链上出现 target（说明真的实现了该组件，而非只是引用） */
    private static boolean declaresSubclassOf(Result r, String target) {
        for (String desc : r.supers.keySet()) {
            String cur = desc;
            int guard = 0;
            while (cur != null && guard++ < 20) {
                String sup = r.supers.get(cur);
                if (sup == null) break;
                if (sup.equals(target)) return true;
                cur = sup;
            }
        }
        return false;
    }

    public static boolean hit(Rules.Token t, Result r) {
        if (t.method != null) return r.methods.contains(t.cls + "\u0000" + t.method);
        if (r.classes.contains(t.cls)) return true;
        if (t.cls.endsWith("/")) {
            for (String c : r.classes) if (c.startsWith(t.cls)) return true;
        }
        return false;
    }

    private static int readInt(byte[] d, int off) {
        return (d[off] & 0xFF) | ((d[off + 1] & 0xFF) << 8) | ((d[off + 2] & 0xFF) << 16) | ((d[off + 3] & 0xFF) << 24);
    }

    private static int readShort(byte[] d, int off) {
        return (d[off] & 0xFF) | ((d[off + 1] & 0xFF) << 8);
    }

    private static byte[] readAll(InputStream in, int cap) throws IOException {
        try {
            byte[] buf = new byte[64 * 1024];
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream(1 << 20);
            int n;
            int total = 0;
            while ((n = in.read(buf)) > 0) {
                bos.write(buf, 0, n);
                total += n;
                if (total >= cap) break;
            }
            return bos.toByteArray();
        } finally {
            try {
                in.close();
            } catch (IOException ignored) {
            }
        }
    }

    private DexScan() {
    }
}