"""BLE 帧落盘格式：

`data/audio/<session_id>/frames.bin` 由一条条记录顺序追加：
    <2B 序号 LE><2B 长度 LE><Opus 帧字节>

序号是 App 侧重组后的 Opus 帧序号（从 0 递增），用于服务端排序、去重与断点续传。
"""
from __future__ import annotations

import struct
from pathlib import Path
from typing import Iterator

RECORD_HEADER = struct.Struct("<HH")
MAX_FRAME_BYTES = 4096


class FrameStoreError(RuntimeError):
    pass


def append_frames(path: Path, frames: list[tuple[int, bytes]]) -> int:
    """追加若干帧，返回写入字节数。"""
    if not frames:
        return 0
    path.parent.mkdir(parents=True, exist_ok=True)
    payload = bytearray()
    for seq, frame in frames:
        if not frame:
            continue
        if len(frame) > MAX_FRAME_BYTES:
            raise FrameStoreError(f"单帧过大: {len(frame)} 字节")
        if not 0 <= seq <= 0xFFFF:
            raise FrameStoreError(f"帧序号超出 uint16 范围: {seq}")
        payload.extend(RECORD_HEADER.pack(seq, len(frame)))
        payload.extend(frame)
    with open(path, "ab") as handle:
        handle.write(payload)
        handle.flush()
    return len(payload)


def iter_frames(path: Path) -> Iterator[tuple[int, bytes]]:
    if not path.exists():
        return
    data = path.read_bytes()
    offset = 0
    while offset + RECORD_HEADER.size <= len(data):
        seq, length = RECORD_HEADER.unpack_from(data, offset)
        offset += RECORD_HEADER.size
        if length == 0 or offset + length > len(data):
            break
        yield seq, data[offset:offset + length]
        offset += length


def read_frames(path: Path) -> list[tuple[int, bytes]]:
    return list(iter_frames(path))


def count_frames(path: Path) -> int:
    return sum(1 for _ in iter_frames(path))
