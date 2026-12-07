"""闪烁度量：对一串连续截图算帧间差异，用来判断"半透明叠加稳不稳"。

用法：
    python tools/flicker.py run/screenshots [--from 2] [--to 20] [--sky 0.55] [--out diff.png]

为什么这么量：把动画放慢到 0.05 倍后，两帧之间姿态几乎不动，那么画面变化就只剩渲染本身的不稳定
（排序/叠加层数跳变），也就是用户说的"闪烁"。数值越小越稳，和"暂停动画"时的地板值（≈0）比较即可。

--sky 0.55 表示只统计画面下方 45%（模型和草地），跳过会飘的云。
"""

import sys
import glob
import numpy as np
from PIL import Image


def load(paths):
    return [np.asarray(Image.open(p).convert("RGB"), dtype=np.int16) for p in paths]


def main():
    args = sys.argv[1:]
    folder = args[0] if args else "run/screenshots"
    opts = {"--from": 0, "--to": 9999, "--sky": 1.0, "--out": "diff.png", "--thr": 12}
    i = 1
    while i < len(args):
        opts[args[i]] = args[i + 1]
        i += 2
    start, end = int(opts["--from"]), int(opts["--to"])
    sky = float(opts["--sky"])
    thr = int(opts["--thr"])

    paths = sorted(glob.glob(f"{folder}/tv_*.png"))[start:end]
    if len(paths) < 2:
        print("需要至少两张截图；实际", len(paths))
        return
    frames = load(paths)
    h, w, _ = frames[0].shape
    y0 = int(h * sky)

    diffs = []
    for a, b in zip(frames, frames[1:]):
        d = np.abs(a[y0:] - b[y0:]).max(axis=2)
        diffs.append(d)
    stack = np.stack(diffs)

    per_pair = [float(d.mean()) for d in diffs]
    hot = [int((d > thr).sum()) for d in diffs]
    print(f"帧数 {len(frames)}  尺寸 {w}x{h}  统计区域 y>={y0}")
    print(f"帧间平均绝对差：mean {np.mean(per_pair):.3f}  max {np.max(per_pair):.3f}")
    print(f"抖动像素（|Δ|>{thr}）：平均 {int(np.mean(hot))}  max {int(np.max(hot))}  占区域 "
          f"{100.0 * np.mean(hot) / (w * (h - y0)):.2f}%")

    # 时间上的"闪烁"特征：同一个像素一会儿亮一会儿暗（一阶差分符号反复变化）
    if len(frames) > 3:
        s = np.stack([f[y0:] for f in frames]).astype(np.int16)
        d1 = np.diff(s, axis=0)
        sign_flip = (d1[1:] * d1[:-1]) < 0
        mag = np.abs(d1[1:]).max(axis=3) > thr
        flip = (sign_flip.max(axis=3) & mag).sum()
        print(f"来回翻转像素（连续两次变化方向相反且幅度>{thr}）：{int(flip)}  占区域 "
              f"{100.0 * flip / (w * (h - y0)):.2f}%")

    heat = (stack.max(axis=0)).clip(0, 255).astype(np.uint8)
    img = np.zeros((h, w, 3), dtype=np.uint8)
    img[y0:] = np.stack([heat, heat, heat], axis=2)
    Image.fromarray(img).save(opts["--out"])
    print("差异热图 ->", opts["--out"])

    # 关键指标：只看"平坦区域"的变化。
    # 几何在动的时候，轮廓边缘每帧都会移一两个像素，那是真实的运动，不是闪烁；
    # 但一块半透明布的内部是平缓的，正常情况下只会随光照缓慢变化。
    # 所以把"梯度小"的像素挑出来单独统计，剩下的剧烈变化基本就是叠加层数在跳（闪烁）。
    smooth = []
    for a, b in zip(frames, frames[1:]):
        g = np.asarray(Image.fromarray(a.astype(np.uint8)).convert("L"), dtype=np.float32)
        gx = np.abs(np.diff(g, axis=1, append=g[:, -1:]))
        gy = np.abs(np.diff(g, axis=0, append=g[-1:, :]))
        flat = np.maximum(gx, gy) < 24
        d = np.abs(a - b).max(axis=2)
        smooth.append((d[flat] > thr).sum() if flat.any() else 0)
    print(f"平坦区域内的突变像素（|Δ|>{thr}，运动不算、叠加层数跳变算）：平均 "
          f"{int(np.mean(smooth))}  max {int(np.max(smooth))}")


if __name__ == "__main__":
    main()
