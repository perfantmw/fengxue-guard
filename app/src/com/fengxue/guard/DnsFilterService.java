package com.fengxue.guard;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.VpnService;
import android.os.Build;
import android.os.ParcelFileDescriptor;

import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

/**
 * DNS 层过滤：只把 10.111.0.2/32 这一条路由拉进 VPN，
 * 因此除 DNS 外的所有流量完全不经过本程序（不影响速度、不劫持业务流量）。
 * 命中规则的域名返回 0.0.0.0 / :: ，其余查询透传到上游 DNS。
 */
public class DnsFilterService extends VpnService {

    public static final String ACTION_START = "com.fengxue.guard.START";
    public static final String ACTION_STOP = "com.fengxue.guard.STOP";
    /** 紧急模式：route 0.0.0.0/0，所有流量进 tun 直接丢弃 = 立刻断掉一切外传 */
    public static final String ACTION_EMERGENCY = "com.fengxue.guard.EMERGENCY";
    public static volatile boolean running = false;
    public static volatile boolean blockAll = false;
    public static volatile DomainRules rules;

    private static final String TUN_ADDR = "10.111.0.1";
    private static final String DNS_ADDR = "10.111.0.2";
    private static final String[] UPSTREAM = new String[]{"223.5.5.5", "119.29.29.29"};
    private static final int NOTIF_ID = 1001;

    private ParcelFileDescriptor tun;
    private Thread worker;
    private volatile boolean stop;
    private DatagramSocket upstream;

    private final Map<String, CacheEntry> cache = new HashMap<String, CacheEntry>();
    private final Map<String, Long> recentLog = new HashMap<String, Long>();

    private static final class CacheEntry {
        byte[] payload;
        long expire;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        if (rules == null) rules = DomainRules.load(this);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        if (ACTION_STOP.equals(action)) {
            stopFilter();
            blockAll = false;
            stopSelf();
            return START_NOT_STICKY;
        }
        boolean wantBlockAll = ACTION_EMERGENCY.equals(action);
        if (running) {
            if (wantBlockAll == blockAll) return START_STICKY;
            stopFilter();          // 路由不同，必须重建 tun
        }
        startForegroundCompat();
        if (!startFilter(wantBlockAll)) {
            stopSelf();
            return START_NOT_STICKY;
        }
        return START_STICKY;
    }

    private void startForegroundCompat() {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (Build.VERSION.SDK_INT >= 26) {
                NotificationChannel ch = new NotificationChannel("guard",
                        "防护服务", NotificationManager.IMPORTANCE_MIN);
                ch.setShowBadge(false);
                nm.createNotificationChannel(ch);
            }
            Intent i = new Intent(this, MainActivity.class);
            int pf = Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0;
            PendingIntent pi = PendingIntent.getActivity(this, 0, i, pf);
            Notification.Builder b = Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(this, "guard")
                    : new Notification.Builder(this);
            b.setContentTitle("风雪防护运行中")
                    .setContentText("DNS 过滤已开启，点击查看拦截统计")
                    .setSmallIcon(android.R.drawable.ic_lock_lock)
                    .setOngoing(true)
                    .setContentIntent(pi);
            Notification n = b.build();
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            } else {
                startForeground(NOTIF_ID, n);
            }
        } catch (Throwable ignored) {
        }
    }

    private boolean startFilter(boolean wantBlockAll) {
        try {
            Builder b = new Builder();
            b.setSession("风雪防护");
            b.addAddress(TUN_ADDR, 32);
            if (wantBlockAll) {
                // 全量路由 —— 所有流量都进 tun，而 loop 只读不写，等于全部丢弃。
                // 必须同时挂 IPv6：只加 IPv4 默认路由时，IPv6 流量照常从原网卡出去，
                // "阻断全部外传"就对支持 IPv6 的站点失效了。
                b.addRoute("0.0.0.0", 0);
                try {
                    b.addAddress("fd00::1", 128);
                    b.addRoute("::", 0);
                } catch (Throwable ignored) {
                    // 少数内核不认 IPv6 路由，IPv4 那条仍然生效
                }
            } else {
                b.addDnsServer(DNS_ADDR);
                b.addRoute(DNS_ADDR, 32);
            }
            b.setMtu(1500);
            b.setBlocking(true);
            try {
                b.addDisallowedApplication(getPackageName());
            } catch (Throwable ignored) {
            }
            tun = b.establish();
            if (tun == null) return false;
        } catch (Throwable t) {
            LogStore.add(this, "防护", "启动失败：" + t.getMessage(), 2);
            return false;
        }
        blockAll = wantBlockAll;
        stop = false;
        running = true;
        LogStore.add(this, "防护", wantBlockAll
                ? "紧急断网已生效：全部流量已阻断"
                : "DNS 过滤已启动，规则 " + (rules == null ? 0 : rules.blockCount()) + " 条", wantBlockAll ? 2 : 0);
        worker = new Thread(new Runnable() {
            @Override
            public void run() {
                loop();
            }
        }, "fengxue-dns");
        worker.start();
        return true;
    }

    private void stopFilter() {
        stop = true;
        running = false;
        blockAll = false;
        try {
            if (tun != null) tun.close();
        } catch (Throwable ignored) {
        }
        tun = null;
        if (worker != null) worker.interrupt();
        worker = null;
        LogStore.add(this, "防护", "DNS 过滤已停止", 0);
    }

    @Override
    public void onRevoke() {
        stopFilter();
        super.onRevoke();
    }

    @Override
    public void onDestroy() {
        stopFilter();
        super.onDestroy();
    }

    private void loop() {
        try {
            upstream = new DatagramSocket();
            protect(upstream);
            upstream.setSoTimeout(3000);
        } catch (Throwable t) {
            LogStore.add(this, "防护", "上游 DNS 初始化失败", 2);
        }
        FileInputStream in = new FileInputStream(tun.getFileDescriptor());
        FileOutputStream out = new FileOutputStream(tun.getFileDescriptor());
        byte[] buf = new byte[4096];
        while (!stop) {
            try {
                int len = in.read(buf);
                if (len <= 0) continue;
                if (blockAll) continue;   // 紧急断网：读走即丢，不回包
                byte[] reply = handle(buf, len, out);
                if (reply != null) {
                    out.write(reply);
                    out.flush();
                }
            } catch (Throwable t) {
                if (stop) break;
                try {
                    Thread.sleep(20);
                } catch (InterruptedException ignored) {
                }
            }
        }
        try {
            in.close();
            out.close();
        } catch (Throwable ignored) {
        }
        if (upstream != null) upstream.close();
    }

    /** 解析一个 IP 包，若是发往虚拟 DNS 的查询则处理 */
    private byte[] handle(byte[] p, int len, FileOutputStream out) {
        if (len < 28) return null;
        int vihl = p[0] & 0xFF;
        if ((vihl >> 4) != 4) return null;
        int ihl = (vihl & 0x0F) * 4;
        if (ihl < 20 || len < ihl + 8) return null;
        if ((p[9] & 0xFF) != 17) return null; // 只处理 UDP
        int srcIp = ihl, dstIp = ihl + 4;
        if (!ipEquals(p, dstIp, DNS_ADDR)) return null;
        int udp = ihl;
        int sport = ((p[udp] & 0xFF) << 8) | (p[udp + 1] & 0xFF);
        int dport = ((p[udp + 2] & 0xFF) << 8) | (p[udp + 3] & 0xFF);
        if (dport != 53) return null;
        int dnsOff = udp + 8;
        int dnsLen = len - dnsOff;
        if (dnsLen < 12) return null;

        String host = qname(p, dnsOff);
        int qtype = qtype(p, dnsOff);
        boolean blocked = host != null && rules != null && rules.isBlocked(host);

        byte[] dnsReply;
        if (blocked) {
            dnsReply = blockAnswer(p, dnsOff, qtype);
            countBlocked(host);
        } else {
            dnsReply = forward(p, dnsOff, dnsLen, host, qtype);
            if (dnsReply == null) {
                dnsReply = servFail(p, dnsOff);
            }
        }
        if (dnsReply == null) return null;
        return wrap(p, ihl, srcIp, sport, dnsReply);
    }

    private void countBlocked(String host) {
        LogStore.incBlocked(this);
        long now = System.currentTimeMillis();
        Long last = recentLog.get(host);
        if (last == null || now - last > 60000) {
            recentLog.put(host, now);
            LogStore.add(this, "拦截", "已拦截 " + host, 1);
            if (recentLog.size() > 200) {
                Iterator<String> it = recentLog.keySet().iterator();
                if (it.hasNext()) {
                    it.next();
                    it.remove();
                }
            }
        }
    }

    private byte[] forward(byte[] p, int off, int len, String host, int qtype) {
        String key = host + "|" + qtype;
        CacheEntry ce = cache.get(key);
        long now = System.currentTimeMillis();
        if (ce != null && ce.expire > now) {
            byte[] r = new byte[ce.payload.length];
            System.arraycopy(ce.payload, 0, r, 0, ce.payload.length);
            r[0] = p[off];
            r[1] = p[off + 1];
            return r;
        }
        if (upstream == null) return null;
        byte[] q = new byte[len];
        System.arraycopy(p, off, q, 0, len);
        for (String up : UPSTREAM) {
            try {
                DatagramPacket req = new DatagramPacket(q, q.length, InetAddress.getByName(up), 53);
                upstream.send(req);
                byte[] rb = new byte[4096];
                DatagramPacket resp = new DatagramPacket(rb, rb.length);
                upstream.receive(resp);
                if (resp.getLength() <= 0) continue;
                byte[] copy = new byte[resp.getLength()];
                System.arraycopy(rb, 0, copy, 0, resp.getLength());
                if (copy[0] != p[off] || copy[1] != p[off + 1]) {
                    copy[0] = p[off];
                    copy[1] = p[off + 1];
                }
                if (cache.size() > 600) cache.clear();
                CacheEntry n = new CacheEntry();
                n.payload = copy.clone();
                if (n.payload.length > 1) {
                    n.payload[0] = 0;
                    n.payload[1] = 0;
                }
                n.expire = now + 60000;
                cache.put(key, n);
                return copy;
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    /** 命中规则：A 返回 0.0.0.0，AAAA 返回 :: */
    private byte[] blockAnswer(byte[] p, int off, int qtype) {
        int qEnd = questionEnd(p, off);
        if (qEnd < 0) return null;
        int qLen = qEnd - off;
        boolean aaaa = qtype == 28;
        int rdataLen = aaaa ? 16 : 4;
        byte[] r = new byte[qLen + 12 + rdataLen];
        r[0] = p[off];
        r[1] = p[off + 1];
        r[2] = (byte) 0x81;
        r[3] = (byte) 0x80;
        r[4] = 0;
        r[5] = 1;
        r[6] = 0;
        r[7] = 1;
        r[8] = 0;
        r[9] = 0;
        r[10] = 0;
        r[11] = 0;
        System.arraycopy(p, off + 12, r, 12, qLen - 12);
        // answer
        int a = qLen;
        r[a] = (byte) 0xC0;
        r[a + 1] = 0x0C;
        r[a + 2] = 0;
        r[a + 3] = (byte) (aaaa ? 28 : 1);
        r[a + 4] = 0;
        r[a + 5] = 1;
        r[a + 6] = 0;
        r[a + 7] = 0;
        r[a + 8] = 0;
        r[a + 9] = 60;
        r[a + 10] = 0;
        r[a + 11] = (byte) rdataLen;
        // rdata 全 0 即 0.0.0.0 / ::
        return r;
    }

    private byte[] servFail(byte[] p, int off) {
        int qEnd = questionEnd(p, off);
        if (qEnd < 0) return null;
        int qLen = qEnd - off;
        byte[] r = new byte[qLen];
        r[0] = p[off];
        r[1] = p[off + 1];
        r[2] = (byte) 0x81;
        r[3] = (byte) 0x82; // SERVFAIL
        r[4] = 0;
        r[5] = 1;
        System.arraycopy(p, off + 12, r, 12, qLen - 12);
        return r;
    }

    private static int questionEnd(byte[] p, int off) {
        int i = off + 12;
        int guard = 0;
        while (i < p.length && guard++ < 255) {
            int l = p[i] & 0xFF;
            if (l == 0) {
                int end = i + 5;
                return end <= p.length ? end : -1;
            }
            if ((l & 0xC0) != 0) return -1;
            i += l + 1;
        }
        return -1;
    }

    private static String qname(byte[] p, int off) {
        int i = off + 12;
        StringBuilder sb = new StringBuilder();
        int guard = 0;
        while (i < p.length && guard++ < 128) {
            int l = p[i] & 0xFF;
            if (l == 0) break;
            if ((l & 0xC0) != 0) break;
            if (i + 1 + l > p.length) return null;
            if (sb.length() > 0) sb.append('.');
            sb.append(new String(p, i + 1, l, java.nio.charset.Charset.forName("UTF-8")));
            i += l + 1;
        }
        return sb.length() == 0 ? null : sb.toString();
    }

    private static int qtype(byte[] p, int off) {
        int i = off + 12;
        int guard = 0;
        while (i < p.length && guard++ < 128) {
            int l = p[i] & 0xFF;
            if (l == 0) {
                if (i + 3 < p.length) return ((p[i + 1] & 0xFF) << 8) | (p[i + 2] & 0xFF);
                return 1;
            }
            if ((l & 0xC0) != 0) return 1;
            i += l + 1;
        }
        return 1;
    }

    private boolean ipEquals(byte[] p, int off, String ip) {
        try {
            byte[] t = InetAddress.getByName(ip).getAddress();
            for (int i = 0; i < 4; i++) if (p[off + i] != t[i]) return false;
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 把 DNS 响应封装成回给客户端的 IP/UDP 包 */
    private byte[] wrap(byte[] req, int ihl, int srcIpOff, int sport, byte[] dns) {
        int total = 20 + 8 + dns.length;
        byte[] o = new byte[total];
        o[0] = 0x45;
        o[1] = 0;
        o[2] = (byte) (total >> 8);
        o[3] = (byte) total;
        o[8] = 64;
        o[9] = 17;
        // src = 虚拟DNS
        try {
            byte[] src = InetAddress.getByName(DNS_ADDR).getAddress();
            for (int i = 0; i < 4; i++) o[12 + i] = src[i];
        } catch (Throwable ignored) {
        }
        o[16] = req[srcIpOff];
        o[17] = req[srcIpOff + 1];
        o[18] = req[srcIpOff + 2];
        o[19] = req[srcIpOff + 3];
        o[20] = (byte) (53 >> 8);
        o[21] = 53;
        o[22] = (byte) (sport >> 8);
        o[23] = (byte) sport;
        int ulen = 8 + dns.length;
        o[24] = (byte) (ulen >> 8);
        o[25] = (byte) ulen;
        o[26] = 0;
        o[27] = 0; // UDP 校验和可置 0（IPv4）
        System.arraycopy(dns, 0, o, 28, dns.length);
        int sum = 0;
        for (int i = 0; i < 20; i += 2) {
            sum += ((o[i] & 0xFF) << 8) | (o[i + 1] & 0xFF);
        }
        while ((sum >> 16) != 0) sum = (sum & 0xFFFF) + (sum >> 16);
        int ck = ~sum & 0xFFFF;
        o[10] = (byte) (ck >> 8);
        o[11] = (byte) ck;
        return o;
    }
}