from app.audio import OpusDecoder, pcm_duration_ms, pcm_slice
from app.vad import detect_segments

from .conftest import make_opus_frames, make_pcm, make_silence


def test_opus_roundtrip_duration():
    pcm = make_pcm(seconds=1.0)
    frames = make_opus_frames(pcm)
    assert frames, "至少应编出一帧"
    decoder = OpusDecoder()
    decoded = b"".join(decoder.decode(frame) for frame in frames)
    assert decoder.errors == 0
    duration = pcm_duration_ms(decoded)
    assert 1000 <= duration <= 1100
    # PyAV plane 带对齐填充，解码器必须按 samples*2 截断
    assert len(decoded) % 2 == 0


def test_decoder_survives_bad_frame():
    decoder = OpusDecoder()
    assert decoder.decode(b"") == b""
    assert decoder.decode(b"\x01\x02\x03\x04") == b""
    assert decoder.errors >= 1


def test_pcm_slice_bounds():
    pcm = make_pcm(seconds=1.0)
    chunk = pcm_slice(pcm, 100, 200)
    assert len(chunk) == 3200  # 100ms * 16000Hz * 2B
    assert pcm_slice(pcm, 5000, 6000) == b""


def test_vad_detects_speech():
    pcm = make_silence(0.3) + make_pcm(1.0) + make_silence(0.3)
    segments = detect_segments(pcm)
    assert len(segments) == 1
    start, end = segments[0]
    assert 0 <= start <= 400
    assert 1200 <= end <= 1700


def test_vad_silence_only():
    assert detect_segments(make_silence(2.0)) == []


def test_vad_long_region_is_split():
    pcm = make_pcm(seconds=65.0)
    segments = detect_segments(pcm)
    assert len(segments) >= 2
    for start, end in segments:
        assert end - start <= 30_000 and end > start
