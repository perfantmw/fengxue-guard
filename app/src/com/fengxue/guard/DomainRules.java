package com.fengxue.guard;

import android.content.Context;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 域名规则引擎：支持精确匹配与后缀匹配（a.b.c 命中规则 b.c），
 * 用 HashSet 做 O(标签数) 查询，比线性遍历几十万条规则快得多。
 */
public final class DomainRules {

    private final Set<String> block = new HashSet<String>();
    private final Set<String> allow = new HashSet<String>();
    private volatile boolean ready = false;

    public static DomainRules load(Context ctx) {
        DomainRules r = new DomainRules();
        r.readAsset(ctx, "domains_block.txt", r.block);
        r.readAsset(ctx, "domains_allow.txt", r.allow);
        r.ready = true;
        return r;
    }

    private void readAsset(Context ctx, String name, Set<String> into) {
        BufferedReader br = null;
        try {
            br = new BufferedReader(new InputStreamReader(ctx.getAssets().open(name), "UTF-8"));
            readFrom(br, into);
        } catch (Throwable ignored) {
        } finally {
            if (br != null) {
                try {
                    br.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /** 独立的解析入口，便于离线自测 */
    public static void readFrom(BufferedReader br, Set<String> into) throws java.io.IOException {
        String line;
        while ((line = br.readLine()) != null) {
            line = line.trim();
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("!")) continue;
            int hash = line.indexOf('#');
            if (hash > 0) line = line.substring(0, hash).trim();
            if (line.indexOf(' ') > 0) {
                String[] parts = line.split("\\s+");
                line = parts[parts.length - 1];
            }
            line = normalize(line);
            if (line.length() > 2) into.add(line);
        }
    }

    public static String normalize(String host) {
        if (host == null) return "";
        String h = host.trim().toLowerCase();
        if (h.startsWith("*.")) h = h.substring(2);
        while (h.endsWith(".")) h = h.substring(0, h.length() - 1);
        return h;
    }

    public boolean isBlocked(String host) {
        String h = normalize(host);
        if (h.isEmpty() || h.indexOf('.') < 0) return false;
        if (matches(allow, h)) return false;
        return matches(block, h);
    }

    private boolean matches(Set<String> set, String host) {
        if (set.isEmpty()) return false;
        if (set.contains(host)) return true;
        int idx = host.indexOf('.');
        while (idx > 0 && idx < host.length() - 1) {
            if (set.contains(host.substring(idx + 1))) return true;
            idx = host.indexOf('.', idx + 1);
        }
        return false;
    }

    public int blockCount() {
        return block.size();
    }

    public int allowCount() {
        return allow.size();
    }

    public boolean isReady() {
        return ready;
    }

    /** 供离线自测使用 */
    static DomainRules empty() {
        return new DomainRules();
    }

    java.util.Set<String> blockSet() {
        return block;
    }

    java.util.Set<String> allowSet() {
        return allow;
    }

    public List<String> sampleBlock(int n) {
        List<String> out = new ArrayList<String>();
        for (String s : block) {
            if (out.size() >= n) break;
            out.add(s);
        }
        return out;
    }

    public void addBlock(String host) {
        String h = normalize(host);
        if (h.length() > 2) block.add(h);
    }

    public void addAllow(String host) {
        String h = normalize(host);
        if (h.length() > 2) allow.add(h);
    }
}