"""Opus 解码与 PCM 工具。

设备通过 BLE 推上来的是裸 Opus 帧（16 kHz 单声道，10 ms/帧，32 kbps）。
这里用 PyAV 自带的 libopus 解码（pip 安装 av 即可，不依赖系统 ffmpeg/libopus）。
"""
from __future__ import annotations

import io
import wave
from typing import Iterable

import av

TARGET_RATE = 16_000
SAMPLE_WIDTH = 2  # s16le


class OpusDecoder:
    """顺序解码裸 Opus 帧；丢帧/坏帧只计数，不抛异常。"""

    def __init__(self) -> None:
        self._decoder = av.CodecContext.create("opus", "r")
        self._decoder.open()
        self._resampler = av.AudioResampler(format="s16", layout="mono", rate=TARGET_RATE)
        self.errors = 0

    def decode(self, packet: bytes) -> bytes:
        if not packet:
            return b""
        try:
            frames = self._decoder.decode(av.Packet(packet))
        except (av.FFmpegError, ValueError):
            self.errors += 1
            return b""
        out = bytearray()
        for frame in frames:
            try:
                resampled = self._resampler.resample(frame)
            except (av.FFmpegError, ValueError):
                self.errors += 1
                continue
            for rf in resampled:
                # PyAV 的 plane 缓冲带对齐填充，必须按 samples*2 截断
                expected = rf.samples * SAMPLE_WIDTH
                out.extend(bytes(rf.planes[0])[:expected])
        return bytes(out)


def pcm_duration_ms(pcm: bytes, sample_rate: int = TARGET_RATE) -> int:
    return int(len(pcm) / (sample_rate * SAMPLE_WIDTH) * 1000)


def pcm_slice(pcm: bytes, start_ms: int, end_ms: int, sample_rate: int = TARGET_RATE) -> bytes:
    start = max(0, int(start_ms * sample_rate / 1000)) * SAMPLE_WIDTH
    end = max(start, int(end_ms * sample_rate / 1000)) * SAMPLE_WIDTH
    return pcm[start:end]


def pcm_to_wav(pcm: bytes, sample_rate: int = TARGET_RATE) -> bytes:
    buffer = io.BytesIO()
    with wave.open(buffer, "wb") as wav:
        wav.setnchannels(1)
        wav.setsampwidth(SAMPLE_WIDTH)
        wav.setframerate(sample_rate)
        wav.writeframes(pcm)
    return buffer.getvalue()


def encode_pcm_to_opus_frames(
    pcm: bytes,
    sample_rate: int = TARGET_RATE,
    frame_ms: int = 10,
    bitrate: int = 32_000,
) -> Iterable[bytes]:
    """把 PCM 编成裸 Opus 帧（测试/回放用）。"""
    encoder = av.CodecContext.create("libopus", "w")
    encoder.sample_rate = sample_rate
    encoder.layout = "mono"
    encoder.format = "s16"
    encoder.bit_rate = bitrate
    encoder.open()

    samples_per_frame = int(sample_rate * frame_ms / 1000)
    step = samples_per_frame * SAMPLE_WIDTH
    packets: list[bytes] = []
    for offset in range(0, len(pcm), step):
        chunk = pcm[offset:offset + step]
        if not chunk:
            continue
        frame = av.AudioFrame(format="s16", layout="mono", samples=len(chunk) // SAMPLE_WIDTH)
        frame.sample_rate = sample_rate
        frame.planes[0].update(chunk)
        for packet in encoder.encode(frame):
            packets.append(bytes(packet))
    for packet in encoder.encode(None):
        packets.append(bytes(packet))
    return packets


def normalize_pcm(pcm: bytes, target_peak: float = 0.7, max_gain_db: float = 20.0) -> bytes:
    """把偏小的录音放大到合适音量，提升识别率；已经很响的录音原样返回。"""
    import array

    samples = array.array("h")
    samples.frombytes(pcm[: len(pcm) - (len(pcm) % 2)])
    if not samples:
        return pcm
    peak = max(abs(sample) for sample in samples)
    if peak <= 0:
        return pcm
    max_gain = 10.0 ** (max_gain_db / 20.0)
    gain = min((target_peak * 32767.0) / peak, max_gain)
    if gain <= 1.05:
        return pcm
    scaled = array.array(
        "h",
        (
            max(-32768, min(32767, int(sample * gain)))
            for sample in samples
        ),
    )
    return scaled.tobytes()
