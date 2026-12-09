"""轻量能量 VAD：纯 Python，无模型依赖。

输入 16 kHz 单声道 s16le PCM，输出语音区间 [(start_ms, end_ms), ...]。
安静环境下噪声底自适应；过短的静音间隙合并；过长区间切分。
"""
from __future__ import annotations

import array
import math
from typing import Sequence

FRAME_MS = 20
MIN_SPEECH_MS = 300
MAX_SEGMENT_MS = 30_000
PAD_MS = 200
MERGE_GAP_MS = 400


def _rms(values: Sequence[int]) -> float:
    if not values:
        return 0.0
    total = sum(v * v for v in values)
    return math.sqrt(total / len(values))


def frame_energies(pcm: bytes, sample_rate: int = 16_000, frame_ms: int = FRAME_MS) -> list[float]:
    samples = array.array("h")
    usable = len(pcm) - (len(pcm) % 2)
    samples.frombytes(pcm[:usable])
    if not samples:
        return []
    step = max(1, int(sample_rate * frame_ms / 1000))
    return [_rms(samples[i:i + step]) for i in range(0, len(samples), step)]


def detect_segments(
    pcm: bytes,
    sample_rate: int = 16_000,
    frame_ms: int = FRAME_MS,
    *,
    min_speech_ms: int = MIN_SPEECH_MS,
    max_segment_ms: int = MAX_SEGMENT_MS,
    pad_ms: int = PAD_MS,
    merge_gap_ms: int = MERGE_GAP_MS,
) -> list[tuple[int, int]]:
    energies = frame_energies(pcm, sample_rate, frame_ms)
    if not energies:
        return []

    ordered = sorted(energies)
    noise_floor = ordered[max(0, len(ordered) // 10)]
    peak = ordered[-1]
    if peak < 200:
        # 整段接近静音
        return []
    if noise_floor >= peak * 0.5:
        # 没有明显底噪（例如持续稳定的声音）：用峰值比例做阈值
        threshold = max(300.0, peak * 0.25)
    else:
        threshold = max(300.0, noise_floor * 3.0, peak * 0.06)

    # 1) 标记语音帧
    flags = [energy > threshold for energy in energies]

    # 2) 合并短间隙
    gap_frames = max(1, merge_gap_ms // frame_ms)
    last_speech = -10_000
    for idx, is_speech in enumerate(flags):
        if is_speech:
            if idx - last_speech <= gap_frames:
                for fill in range(last_speech + 1, idx):
                    flags[fill] = True
            last_speech = idx

    # 3) 连续区间 + 前后留白
    regions: list[list[int]] = []
    start = None
    for idx, is_speech in enumerate(flags):
        if is_speech and start is None:
            start = idx
        elif not is_speech and start is not None:
            regions.append([start, idx])
            start = None
    if start is not None:
        regions.append([start, len(flags)])

    pad_frames = pad_ms // frame_ms
    segments: list[tuple[int, int]] = []
    for start_frame, end_frame in regions:
        start_ms = max(0, (start_frame - pad_frames) * frame_ms)
        end_ms = min(len(energies) * frame_ms, (end_frame + pad_frames) * frame_ms)
        if end_ms - start_ms < min_speech_ms:
            continue
        cursor = start_ms
        while cursor < end_ms:
            chunk_end = min(end_ms, cursor + max_segment_ms)
            segments.append((cursor, chunk_end))
            cursor = chunk_end
    return segments
