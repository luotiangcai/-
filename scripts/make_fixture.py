#!/usr/bin/env python3
"""生成测试用 Opus 帧文件（自检 / 回放用）。

输出格式（与 tools/ble-probe 保存格式一致）：
    每条记录 = <2B 小端长度><Opus 帧字节>

用法：
    python scripts/make_fixture.py                 # 生成 fixtures/test_1s.bin
    python scripts/make_fixture.py --seconds 3 --out fixtures/test_3s.bin
"""
from __future__ import annotations

import argparse
import math
import struct
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "server"))

from app.audio import encode_pcm_to_opus_frames  # noqa: E402


def make_pcm(seconds: float, rate: int = 16_000) -> bytes:
    samples = int(seconds * rate)
    frames = []
    for i in range(samples):
        # 前 0.4 秒静音，之后 440Hz 正弦 + 每 0.5 秒小停顿，模拟“语音/停顿”
        t = i / rate
        amplitude = 12_000 if t > 0.4 and (t % 0.5) < 0.35 else 0
        frames.append(struct.pack("<h", int(amplitude * math.sin(2 * math.pi * 220 * t))))
    return b"".join(frames)


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--seconds", type=float, default=1.0)
    parser.add_argument("--out", default=str(ROOT / "fixtures/test_1s.bin"))
    args = parser.parse_args()

    pcm = make_pcm(args.seconds)
    frames = encode_pcm_to_opus_frames(pcm)
    out = Path(args.out)
    out.parent.mkdir(parents=True, exist_ok=True)
    with open(out, "wb") as handle:
        for frame in frames:
            handle.write(struct.pack("<H", len(frame)) + frame)
    print(f"写出 {out}：{len(frames)} 帧，{out.stat().st_size} 字节")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
