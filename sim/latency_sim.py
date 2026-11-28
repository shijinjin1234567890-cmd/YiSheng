# -*- coding: utf-8 -*-
"""
节奏延迟模拟：模拟真实视频语速下，句子按时间到达、翻译串行排队，
看「中文翻译」平均落后几句话 / 多少毫秒，以及有多少句被队列挤掉。

beam=4 / beam=2 的单句翻译耗时用 PC 实测中位数（298ms / 170ms），
再乘以手机相对 PC 的慢速倍数（int8 小模型在低功耗手机上通常 3~8 倍）。
"""
import random
from collections import deque

PC_BEAM4 = 298.0   # PC 实测 beam=4 单句中位耗时 (ms)
PC_BEAM2 = 170.0   # PC 实测 beam=2 单句中位耗时 (ms)

QUEUE_CAP = 3      # 与 App 一致：翻译队列容量 3，满则挤掉最旧
N_SENT = 300       # 模拟句子数


def simulate(per_sent_ms, gap_ms):
    """per_sent_ms: 单句翻译耗时；gap_ms: 相邻两句到达间隔。
    返回 (完成延迟列表ms, 丢句数)"""
    rnd = random.Random(42)
    queue = deque()          # 队里存「到达时刻」
    lat = []                 # 每句完成延迟 = 完成时刻 - 到达时刻
    dropped = 0
    arrive = 0.0             # 下一句到达时刻
    free = 0.0               # 翻译线程空闲时刻

    for _ in range(N_SENT):
        arrive += gap_ms * rnd.uniform(0.85, 1.15)

        # 句子到达：入队（满则挤掉最旧，和 App 的 enqueueMt 一致）
        if len(queue) < QUEUE_CAP:
            queue.append(arrive)
        else:
            queue.popleft()
            dropped += 1
            queue.append(arrive)

        # 翻译线程只要在「本句到达时」是空闲的，就不断从队首取句翻译，
        # 直到忙不过来（free 超过 arrive）或队列空
        while queue and free <= arrive:
            a = queue.popleft()
            dur = per_sent_ms * rnd.uniform(0.8, 1.2)
            start = max(free, a)
            finish = start + dur
            lat.append(finish - a)
            free = finish

    # 收尾：把队列里积压的翻完
    while queue:
        a = queue.popleft()
        dur = per_sent_ms * rnd.uniform(0.8, 1.2)
        start = max(free, a)
        finish = start + dur
        lat.append(finish - a)
        free = finish

    return lat, dropped


def stat(per_sent_ms, gap_ms):
    lat, dropped = simulate(per_sent_ms, gap_ms)
    if not lat:
        return None
    s = sorted(lat)
    avg = sum(lat) / len(lat)
    p90 = s[int(len(lat) * 0.9)]
    return avg, p90, dropped


print("=" * 88)
print("语速 / 手机倍率           beam=4                     beam=2                提速")
print("=" * 88)
for gap_s in [3.0, 2.5, 2.0]:
    for factor in [3, 5, 8]:
        gap = gap_s * 1000
        a4 = stat(PC_BEAM4 * factor, gap)
        a2 = stat(PC_BEAM2 * factor, gap)
        label = f"{gap_s:.1f}秒/句 · 慢{factor}倍"
        b4 = f"延迟{int(a4[0]):>5}ms 落后{a4[0]/gap:.2f}句 丢{a4[2]}" if a4 else "—"
        b2 = f"延迟{int(a2[0]):>5}ms 落后{a2[0]/gap:.2f}句 丢{a2[2]}" if a2 else "—"
        speed = f"{a4[0]/a2[0]*100:.0f}%" if (a4 and a2) else "—"
        print(f"{label:<22} {b4:<32} {b2:<32} {speed}")
    print("-" * 88)
