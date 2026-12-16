package com.fengxue.guard;

import java.io.File;

/** 离线验证调用图：对真实 APK 跑图并打印统计与证据链 */
public class GraphProbe {
    public static void main(String[] args) {
        for (String p : args) {
            File f = new File(p);
            System.out.println("== " + f.getName() + " (" + f.length() + " B)");
            long t0 = System.currentTimeMillis();
            try {
                DexGraph.Result r = DexGraph.analyze(f);
                long ms = System.currentTimeMillis() - t0;
                System.out.println("  方法 " + r.methods + " / 边 " + r.edges
                        + " / 入口 " + r.entries + " / 可达 " + r.reachable
                        + " / 链 " + r.chains.size() + " / 截断 " + r.truncated + " / " + ms + "ms");
                int n = 0;
                for (DexGraph.Chain c : r.chains) {
                    if (n++ >= 6) break;
                    StringBuilder sb = new StringBuilder("  [" + c.tag + "] " + c.sink + "  ");
                    for (int k = 0; k < c.steps.size(); k++) {
                        if (k > 0) sb.append(" -> ");
                        sb.append(c.steps.get(k));
                    }
                    System.out.println(sb);
                }
            } catch (Throwable t) {
                System.out.println("  失败: " + t);
            }
        }
    }
}