from app.frames import (
    FrameStoreError,
    append_frames,
    count_frames,
    iter_frames,
    read_frames,
)


def test_append_and_read(tmp_path):
    path = tmp_path / "frames.bin"
    payloads = [(0, b"a" * 10), (1, b"b" * 20), (2, b"c" * 5)]
    written = append_frames(path, payloads)
    assert written == sum(4 + len(p) for _, p in payloads)
    assert read_frames(path) == payloads
    assert count_frames(path) == 3


def test_truncated_tail_is_ignored(tmp_path):
    path = tmp_path / "frames.bin"
    append_frames(path, [(0, b"hello")])
    with open(path, "ab") as handle:
        handle.write(b"\x01\x00\x10\x00")  # 声明 16 字节但实际没写
    assert read_frames(path) == [(0, b"hello")]


def test_rejects_oversized_frame(tmp_path):
    path = tmp_path / "frames.bin"
    try:
        append_frames(path, [(0, b"x" * 5000)])
    except FrameStoreError:
        pass
    else:
        raise AssertionError("应拒绝超大帧")


def test_iter_empty_file(tmp_path):
    path = tmp_path / "frames.bin"
    assert list(iter_frames(path)) == []
