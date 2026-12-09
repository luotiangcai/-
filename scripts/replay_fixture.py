#!/usr/bin/env python3
"""把 BLE 帧文件回放到自建后端，验证端到端链路。

输入文件格式：每条记录 = <2B 小端长度><Opus 帧字节>（tools/ble-probe 保存的 .bin，或
scripts/make_fixture.py 生成的文件）。

用法：
    python scripts/replay_fixture.py fixtures/test_1s.bin \
        --server http://127.0.0.1:8787 --token dev-token

流程：POST /api/v1/sessions → WS 发帧（每条 = 2B 小端序号 + Opus 帧字节）
→ 发 {"type":"end"} → 等 ack → 拉取会话详情。
"""
from __future__ import annotations

import argparse
import asyncio
import json
import struct
from pathlib import Path

import httpx
import websockets


def read_frames(path: Path) -> list[bytes]:
    data = path.read_bytes()
    frames: list[bytes] = []
    offset = 0
    while offset + 2 <= len(data):
        (length,) = struct.unpack_from("<H", data, offset)
        offset += 2
        if length == 0 or offset + length > len(data):
            break
        frames.append(data[offset:offset + length])
        offset += length
    return frames


async def replay(server: str, token: str, frames: list[bytes], device: str) -> dict:
    server = server.rstrip("/") + "/"
    headers = {"Authorization": f"Bearer {token}"}
    async with httpx.AsyncClient(headers=headers, timeout=60) as client:
        response = await client.post(
            f"{server}api/v1/sessions", json={"device_name": device, "firmware": ""}
        )
        response.raise_for_status()
        session = response.json()
        session_id = session["session_id"]
        print(f"会话 {session_id}，发送 {len(frames)} 帧…")

        ws_url = (
            server.replace("https://", "wss://").replace("http://", "ws://")
            + f"ws/audio?session_id={session_id}&token={token}"
        )
        async with websockets.connect(ws_url, max_size=8 * 1024 * 1024) as ws:
            for seq, frame in enumerate(frames):
                await ws.send(seq.to_bytes(2, "little") + frame)
            await ws.send(json.dumps({"type": "end"}))
            while True:
                message = await ws.recv()
                if isinstance(message, str):
                    payload = json.loads(message)
                    if payload.get("type") == "ack":
                        print(f"服务端确认收到 {payload.get('frames')} 帧")
                        break

        # 等服务端处理（mock ASR 很快；whisper.cpp 可能需要几秒到几十秒）
        conversation = None
        for _ in range(120):
            await asyncio.sleep(1)
            listing = await client.get(f"{server}api/v1/conversations")
            items = [i for i in listing.json()["items"] if i["session_id"] == session_id]
            if not items:
                continue
            detail = await client.get(f"{server}api/v1/conversations/{items[0]['id']}")
            if detail.status_code != 200:
                continue
            conversation = detail.json()
            if conversation["status"] in {"done", "failed"}:
                break
        return conversation or {}


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("fixture", help="帧文件路径")
    parser.add_argument("--server", default="http://127.0.0.1:8787")
    parser.add_argument("--token", default="dev-token")
    parser.add_argument("--device", default="Omi")
    args = parser.parse_args()

    path = Path(args.fixture)
    if not path.exists():
        print(f"文件不存在: {path}")
        return 1
    frames = read_frames(path)
    if not frames:
        print("文件里没有帧")
        return 1
    conversation = asyncio.run(replay(args.server, args.token, frames, args.device))
    if not conversation:
        print("没有拿到会话结果（查看服务端日志）")
        return 1
    print("\n=== 会话结果 ===")
    print(f"状态: {conversation.get('status')}  时长: {conversation.get('duration_ms')} ms")
    print(f"标题: {conversation.get('title')}")
    print(f"摘要: {conversation.get('summary')}")
    for segment in conversation.get("segments", [])[:10]:
        print(f"  [{segment['start_ms']}-{segment['end_ms']}ms] {segment['text']}")
    print(f"\n会话 id: {conversation.get('id')}")
    return 0 if conversation.get("status") == "done" else 2


if __name__ == "__main__":
    raise SystemExit(main())
