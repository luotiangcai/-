"""摘要 / 会话问答：OpenAI 兼容接口 + 本地 mock 摘要。"""
from __future__ import annotations

import json
import re

import httpx

from .config import Settings


class LLMError(RuntimeError):
    pass


SYSTEM_PROMPT = (
    "你是用户私人录音助手的整理器。用户会给你一段中文（或英文）对话转写。"
    "请输出严格的 JSON，不要输出任何其他文字，格式："
    '{"title": "不超过 20 字的中文标题", "summary": "3-5 句话的摘要", '
    '"action_items": ["待办1", "待办2"]}。'
    "待办只保留明确要做的事；没有就返回空数组。不要编造转写里没有的信息。"
)


class LLMClient:
    def __init__(self, settings: Settings):
        self.settings = settings
        self.enabled = bool(settings.llm_base_url and settings.llm_api_key)
        self.model = settings.llm_model
        self.base_url = settings.llm_base_url.rstrip("/")

    # ---------- 摘要 ----------
    def summarize(self, transcript: str) -> dict:
        transcript = transcript.strip()
        fallback = self._mock_summary(transcript)
        if not self.enabled or not transcript:
            return fallback
        try:
            content = self._chat(
                [
                    {"role": "system", "content": SYSTEM_PROMPT},
                    {"role": "user", "content": transcript[:12_000]},
                ],
                temperature=0.2,
            )
        except Exception:  # noqa: BLE001 - 摘要失败不应让整条流水线失败
            return fallback
        parsed = _extract_json(content)
        if not parsed:
            return fallback
        action_items = parsed.get("action_items") or []
        if not isinstance(action_items, list):
            action_items = [str(action_items)]
        return {
            "title": str(parsed.get("title") or fallback["title"])[:80],
            "summary": str(parsed.get("summary") or fallback["summary"]),
            "action_items": [str(item) for item in action_items][:20],
        }

    # ---------- 问答 ----------
    def answer(self, question: str, context: str) -> str:
        if not self.enabled:
            return (
                "（未配置 LLM，显示检索到的原文片段）\n\n" + context
                if context
                else "（未配置 LLM，且没有检索到相关内容）"
            )
        prompt = (
            "以下是用户最近的录音摘要/片段，请根据这些内容回答用户问题。"
            "如果内容里没有答案，直接说没有找到，不要编造。回答用中文，尽量简短。\n\n"
            f"【资料】\n{context or '（无）'}\n\n【问题】\n{question}"
        )
        try:
            return self._chat(
                [
                    {"role": "system", "content": "你是用户私人录音库的问答助手。"},
                    {"role": "user", "content": prompt},
                ],
                temperature=0.3,
            )
        except Exception as exc:  # noqa: BLE001
            raise LLMError(str(exc)) from exc

    # ---------- internals ----------
    def _chat(self, messages: list[dict], temperature: float = 0.3) -> str:
        headers = {"Authorization": f"Bearer {self.settings.llm_api_key}"}
        payload = {
            "model": self.model,
            "messages": messages,
            "temperature": temperature,
        }
        response = httpx.post(
            f"{self.base_url}/chat/completions", headers=headers, json=payload, timeout=120
        )
        if response.status_code >= 400:
            raise LLMError(f"LLM 返回 {response.status_code}: {response.text[:500]}")
        body = response.json()
        choices = body.get("choices") or []
        if not choices:
            raise LLMError("LLM 响应没有 choices")
        return str(choices[0].get("message", {}).get("content") or "")

    @staticmethod
    def _mock_summary(transcript: str) -> dict:
        if not transcript:
            return {"title": "（无语音）", "summary": "", "action_items": []}
        sentence = re.split(r"(?<=[。！？!?])", transcript.strip())[0] or transcript
        title = sentence.strip()[:20] or "录音"
        return {
            "title": title,
            "summary": transcript[:200],
            "action_items": [],
        }


def _extract_json(text: str) -> dict | None:
    """从模型输出里尽量抠出 JSON（允许 ```json 包裹、前后废话）。"""
    text = text.strip()
    candidates = [text]
    fenced = re.search(r"```(?:json)?\s*(\{.*?\})\s*```", text, re.S)
    if fenced:
        candidates.append(fenced.group(1))
    brace = re.search(r"\{.*\}", text, re.S)
    if brace:
        candidates.append(brace.group(0))
    for candidate in candidates:
        try:
            data = json.loads(candidate)
            if isinstance(data, dict):
                return data
        except (json.JSONDecodeError, TypeError):
            continue
    return None
