#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
风雪防护 · 超小行为裁决模型训练脚本（纯 Python，无 numpy）

模型结构:  24 -> 16 (tanh) -> 3 (softmax)
参数总量:  24*16 + 16 + 16*3 + 3 = 451 个 float，导出文本约 4 KB
训练方式:  合成样本（按场景规则造，加噪声） + 手写 SGD + 动量

输出: app/assets/tiny_model.txt
格式:
  24 16
  <W1: 24*16 个数字，行主序>
  <b1: 16>
  <W2: 16*3>
  <b2: 3>
"""
import math
import random

N_IN, N_HID, N_OUT = 24, 16, 3
random.seed(20261209)


# ---------------- 特征定义（必须与 TinyModel.java 完全一致） ----------------
FEATS = [
    "del_rate", "burst", "del_ratio", "media_del", "doc_del", "hidden_del",
    "create_rate", "rename_rate", "multi_dir", "dir_sensitive",
    "fg_is_gallery", "fg_is_filemgr", "app_score", "app_hard", "app_tool",
    "app_exec_chain", "app_new_install", "app_background", "screen_off",
    "since_touch", "night", "app_manage_storage", "app_system", "in_android_data",
]


def clip01(v):
    return max(0.0, min(1.0, v))


def gauss(mu, sd):
    return max(0.0, min(1.0, random.gauss(mu, sd)))


def make(kind):
    """按场景造一条样本，返回 (x, label)"""
    x = [0.0] * N_IN
    if kind == "manual":
        # 用户在相册里手动删图：前台是相册，删除慢、有触摸、白天
        x[0] = gauss(0.06, 0.04); x[1] = gauss(0.05, 0.05); x[2] = gauss(0.10, 0.08)
        x[3] = 1.0; x[9] = 1.0; x[10] = 1.0
        x[12] = gauss(0.05, 0.03); x[19] = gauss(0.02, 0.02)
        x[20] = 0.0; x[18] = 0.0
        return x, 0
    if kind == "filemgr":
        # 文件管理器批量删：前台是文件管理器、用户知情
        x[0] = gauss(0.35, 0.15); x[1] = gauss(0.25, 0.12); x[2] = gauss(0.40, 0.20)
        x[3] = gauss(0.4, 0.3); x[4] = gauss(0.5, 0.3); x[9] = 0.7
        x[11] = 1.0; x[12] = gauss(0.05, 0.03); x[19] = gauss(0.03, 0.03)
        return x, 0
    if kind == "gallery_async":
        # 相册后台缩略图清理：删除多但前台是相册、有系统签名
        x[0] = gauss(0.55, 0.2); x[1] = gauss(0.4, 0.2); x[2] = gauss(0.3, 0.15)
        x[3] = 1.0; x[5] = 0.8; x[9] = 1.0; x[10] = 1.0; x[22] = 1.0
        return x, 0
    if kind == "app_cache":
        # 普通 App 清自己的缓存：只动 Android/data 自己的目录
        x[0] = gauss(0.5, 0.2); x[1] = gauss(0.3, 0.15); x[2] = gauss(0.6, 0.2)
        x[5] = 1.0; x[9] = 0.4; x[17] = 1.0; x[21] = 0.0; x[23] = 1.0
        x[12] = gauss(0.15, 0.1)
        return x, 0
    if kind == "suspicious":
        # 来路不明的 App 在后台扫相册，删除量中等，无触摸
        x[0] = gauss(0.6, 0.2); x[1] = gauss(0.45, 0.2); x[2] = gauss(0.35, 0.15)
        x[3] = 1.0; x[8] = gauss(0.6, 0.3); x[9] = 1.0
        x[12] = gauss(0.45, 0.15); x[13] = 0.0; x[16] = gauss(0.6, 0.3)
        x[17] = 1.0; x[19] = gauss(0.9, 0.1); x[21] = gauss(0.5, 0.4)
        return x, 1
    if kind == "wiper":
        # 勒索/擦除型：高速批量删除、跨目录、深夜、熄屏、有 exec 链
        x[0] = gauss(0.95, 0.05); x[1] = gauss(0.9, 0.08); x[2] = gauss(0.85, 0.1)
        x[3] = 1.0; x[4] = 1.0; x[5] = gauss(0.7, 0.3); x[6] = gauss(0.7, 0.2)
        x[8] = 1.0; x[9] = 1.0; x[12] = gauss(0.75, 0.15); x[13] = 1.0
        x[15] = 1.0; x[18] = 1.0; x[19] = 1.0; x[20] = gauss(0.8, 0.3)
        x[21] = gauss(0.7, 0.3)
        return x, 2
    if kind == "stealer":
        # 盗图 / 清痕迹型：删的少但都在敏感目录、App 本身高危
        x[0] = gauss(0.3, 0.15); x[1] = gauss(0.2, 0.1); x[2] = gauss(0.25, 0.12)
        x[3] = 1.0; x[8] = gauss(0.5, 0.2); x[9] = 1.0
        x[12] = gauss(0.8, 0.12); x[13] = 1.0; x[15] = gauss(0.7, 0.3)
        x[17] = 1.0; x[19] = gauss(0.8, 0.2)
        return x, 2
    if kind == "tool_del":
        # 工具类 App（清理软件）批量删缓存：高危评分但无硬证、动缓存目录
        x[0] = gauss(0.8, 0.15); x[1] = gauss(0.6, 0.2); x[2] = gauss(0.9, 0.08)
        x[5] = 1.0; x[9] = 0.4; x[12] = gauss(0.55, 0.15); x[13] = 0.0
        x[14] = 1.0; x[17] = 1.0; x[19] = gauss(0.5, 0.3)
        return x, 1
    raise ValueError(kind)


KINDS = ["manual", "filemgr", "gallery_async", "app_cache",
         "suspicious", "wiper", "stealer", "tool_del"]
WEIGHT = {"manual": 600, "filemgr": 500, "gallery_async": 500, "app_cache": 600,
          "suspicious": 600, "wiper": 500, "stealer": 500, "tool_del": 500}


def gen():
    X, Y = [], []
    for k in KINDS:
        for _ in range(WEIGHT[k]):
            x, y = make(k)
            # 特征噪声 + 随机置零（模拟采集缺失）
            x = [clip01(v + random.gauss(0, 0.02)) for v in x]
            if random.random() < 0.1:
                x[random.randrange(N_IN)] = 0.0
            X.append(x)
            Y.append(y)
    idx = list(range(len(X)))
    random.shuffle(idx)
    return [X[i] for i in idx], [Y[i] for i in idx]


def mat_vec(M, v, rows, cols):
    return [sum(M[r * cols + c] * v[c] for c in range(cols)) for r in range(rows)]


def softmax(z):
    m = max(z)
    e = [math.exp(v - m) for v in z]
    s = sum(e)
    return [v / s for v in e]


def tanh(v):
    return math.tanh(v)


def init():
    s1 = math.sqrt(2.0 / N_IN)
    s2 = math.sqrt(2.0 / N_HID)
    W1 = [random.gauss(0, s1) for _ in range(N_IN * N_HID)]
    b1 = [0.0] * N_HID
    W2 = [random.gauss(0, s2) for _ in range(N_HID * N_OUT)]
    b2 = [0.0] * N_OUT
    return W1, b1, W2, b2


def forward(p, x):
    W1, b1, W2, b2 = p
    hz = mat_vec(W1, x, N_HID, N_IN)
    h = [tanh(v + b1[i]) for i, v in enumerate(hz)]
    oz = mat_vec(W2, h, N_OUT, N_HID)
    o = softmax([v + b2[i] for i, v in enumerate(oz)])
    return h, o


def train(X, Y, epochs=120, lr=0.02):
    p = init()
    W1, b1, W2, b2 = p
    mW1 = [0.0] * len(W1); mW2 = [0.0] * len(W2)
    mb1 = [0.0] * N_HID; mb2 = [0.0] * N_OUT
    mom = 0.9
    n = len(X)
    for ep in range(epochs):
        loss = 0.0
        order = list(range(n)); random.shuffle(order)
        for i in order:
            x, y = X[i], Y[i]
            h, o = forward(p, x)
            loss += -math.log(max(o[y], 1e-9))
            # 输出层梯度
            dzo = o[:]
            dzo[y] -= 1.0
            gW2 = [0.0] * len(W2)
            gb2 = dzo[:]
            for r in range(N_OUT):
                for c in range(N_HID):
                    gW2[r * N_HID + c] = dzo[r] * h[c]
            # 隐层梯度
            dzh = [0.0] * N_HID
            for c in range(N_HID):
                s = 0.0
                for r in range(N_OUT):
                    s += dzo[r] * W2[r * N_HID + c]
                dzh[c] = s * (1.0 - h[c] * h[c])
            gW1 = [0.0] * len(W1)
            gb1 = dzh[:]
            for r in range(N_HID):
                for c in range(N_IN):
                    gW1[r * N_IN + c] = dzh[r] * x[c]
            # 动量更新
            for k in range(len(W1)):
                mW1[k] = mom * mW1[k] - lr * gW1[k]
                W1[k] += mW1[k]
            for k in range(N_HID):
                mb1[k] = mom * mb1[k] - lr * gb1[k]
                b1[k] += mb1[k]
            for k in range(len(W2)):
                mW2[k] = mom * mW2[k] - lr * gW2[k]
                W2[k] += mW2[k]
            for k in range(N_OUT):
                mb2[k] = mom * mb2[k] - lr * gb2[k]
                b2[k] += mb2[k]
        if ep % 40 == 0 or ep == epochs - 1:
            print("  epoch %3d  loss %.4f" % (ep, loss / n))
    return p


def evaluate(p, X, Y):
    ok = 0
    conf = [[0] * N_OUT for _ in range(N_OUT)]
    for x, y in zip(X, Y):
        _, o = forward(p, x)
        pred = max(range(N_OUT), key=lambda i: o[i])
        conf[y][pred] += 1
        if pred == y:
            ok += 1
    return ok / len(X), conf


def main():
    print("生成合成样本…")
    X, Y = gen()
    split = int(len(X) * 0.85)
    Xtr, Ytr, Xte, Yte = X[:split], Y[:split], X[split:], Y[split:]
    print("训练 %d / 测试 %d，特征 %d 维，隐层 %d" % (len(Xtr), len(Xte), N_IN, N_HID))
    p = train(Xtr, Ytr)
    acc, conf = evaluate(p, Xte, Yte)
    print("测试集准确率: %.2f%%" % (acc * 100))
    names = ["安全", "可疑", "恶意"]
    print("混淆矩阵（行=真实，列=预测）")
    print("        " + "".join("%8s" % n for n in names))
    for i, n in enumerate(names):
        print("%6s  " % n + "".join("%8d" % v for v in conf[i]))

    W1, b1, W2, b2 = p
    def fmt(v):
        return ("%.6f" % v).rstrip("0").rstrip(".") or "0"
    out = []
    out.append("%d %d" % (N_IN, N_HID))
    out.append(" ".join(fmt(v) for v in W1))
    out.append(" ".join(fmt(v) for v in b1))
    out.append(" ".join(fmt(v) for v in W2))
    out.append(" ".join(fmt(v) for v in b2))
    text = "\n".join(out) + "\n"
    with open("app/assets/tiny_model.txt", "w", encoding="utf-8", newline="\n") as f:
        f.write(text)
    print("已导出 app/assets/tiny_model.txt  参数 %d 个  %d 字节"
          % (len(W1) + len(b1) + len(W2) + len(b2), len(text.encode("utf-8"))))


if __name__ == "__main__":
    main()