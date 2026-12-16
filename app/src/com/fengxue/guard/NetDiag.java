package com.fengxue.guard;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkInfo;

import java.net.InetAddress;
import java.util.ArrayList;
import java.util.List;

/**
 * 网络诊断：验证 DNS 过滤到底有没有生效，以及现在用的是哪条链路。
 * 全部用系统 API，不碰 raw socket、不读 /proc。
 */
public final class NetDiag {

    public static final class Result {
        public final List<String> lines = new ArrayList<String>();
        public String summary = "";
        public int level = 0;   // 0 正常 1 注意 2 异常
    }

    public static Result run(Context c) {
        Result r = new Result();
        String ip = localIp();
        r.lines.add("本机地址：" + (ip.length() == 0 ? "未获取到" : ip));

        String conn = connectionType(c);
        r.lines.add("网络类型：" + conn);

        List<String> dns = dnsServers(c);
        r.lines.add("系统 DNS：" + (dns.isEmpty() ? "未知" : join(dns)));

        // 1. 普通域名解析（走系统 DNS，开着防护时会经过本机过滤器）
        long t0 = System.currentTimeMillis();
        String normal = lookup("www.baidu.com");
        long dt = System.currentTimeMillis() - t0;
        r.lines.add("解析 www.baidu.com：" + normal + "（" + dt + " ms）");

        // 2. 拦截测试：这个域名在规则库里，开启防护时应解析到 0.0.0.0
        String blocked = lookup("doubleclick.net");
        boolean filtered = blocked.contains("0.0.0.0") || blocked.contains("::");
        r.lines.add("解析 doubleclick.net：" + blocked);

        if (!DnsFilterService.running) {
            r.summary = "DNS 过滤未开启，拦截测试不适用";
            r.level = 1;
        } else if (filtered) {
            r.summary = "DNS 过滤生效：被拦域名已解析到 0.0.0.0，累计拦截 "
                    + LogStore.blocked(c) + " 次";
            r.level = 0;
        } else {
            r.summary = "DNS 过滤已开启但没拦住测试域名，检查上游是否绕过本机 DNS";
            r.level = 2;
        }
        return r;
    }

    private static String lookup(String host) {
        try {
            InetAddress[] as = InetAddress.getAllByName(host);
            if (as == null || as.length == 0) return "无结果";
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < as.length && i < 3; i++) {
                if (i > 0) sb.append(", ");
                sb.append(as[i].getHostAddress());
            }
            return sb.toString();
        } catch (Throwable t) {
            return "解析失败（" + t.getClass().getSimpleName() + "）";
        }
    }

    private static String join(List<String> l) {
        StringBuilder sb = new StringBuilder();
        for (String s : l) {
            if (sb.length() > 0) sb.append(", ");
            sb.append(s);
        }
        return sb.toString();
    }

    private static String connectionType(Context c) {
        try {
            ConnectivityManager cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return "未知";
            NetworkInfo ni = cm.getActiveNetworkInfo();
            if (ni == null || !ni.isConnected()) return "未联网";
            int t = ni.getType();
            if (t == ConnectivityManager.TYPE_WIFI) return "WiFi";
            if (t == ConnectivityManager.TYPE_MOBILE) return "移动数据";
            if (t == ConnectivityManager.TYPE_VPN) return "VPN";
            if (t == ConnectivityManager.TYPE_ETHERNET) return "以太网";
            return ni.getTypeName();
        } catch (Throwable t) {
            return "未知";
        }
    }

    private static List<String> dnsServers(Context c) {
        List<String> out = new ArrayList<String>();
        try {
            ConnectivityManager cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return out;
            for (Network n : cm.getAllNetworks()) {
                LinkProperties lp = cm.getLinkProperties(n);
                if (lp == null) continue;
                for (InetAddress a : lp.getDnsServers()) {
                    String s = a.getHostAddress();
                    if (s != null && !out.contains(s)) out.add(s);
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static String localIp() {
        try {
            java.util.Enumeration<java.net.NetworkInterface> en =
                    java.net.NetworkInterface.getNetworkInterfaces();
            while (en != null && en.hasMoreElements()) {
                java.net.NetworkInterface ni = en.nextElement();
                if (ni == null || !ni.isUp() || ni.isLoopback()) continue;
                java.util.Enumeration<InetAddress> addrs = ni.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress a = addrs.nextElement();
                    if (a instanceof java.net.Inet4Address && !a.isLoopbackAddress()) {
                        return a.getHostAddress();
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    private NetDiag() {
    }
}