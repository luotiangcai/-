"""无大模型时的规则待办提取。

从最近的转写文本里挑出“像待办”的句子：同时具备动作词/提醒词，且带时间线索
（或两个以上动作词）。只是兜底功能，配置了 LLM 后由模型提取更准。
"""
from __future__ import annotations

import re

SPLIT_RE = re.compile(r"[。！？!?；;\n]+")

ACTION_CUES = (
    "记得", "别忘", "需要", "提醒", "安排", "约", "买", "发", "写", "确认",
    "订", "处理", "交", "准备", "联系", "回", "带", "拿", "查", "更新",
    "提交", "完成", "发邮件", "开会", "打给", "问问", "看一下", "整理",
)

TIME_CUES = (
    "明天", "后天", "下周", "下个月", "今天", "周", "点", "上午", "下午",
    "晚上", "之前", "前", "尽快", "马上", "一会儿", "月底", "周末",
)


def extract_todo_candidates(texts: list[str], limit: int = 50) -> list[str]:
    seen: set[str] = set()
    results: list[str] = []
    for text in texts:
        if not text:
            continue
        for sentence in SPLIT_RE.split(text):
            candidate = " ".join(sentence.split()).strip()
            if not 4 <= len(candidate) <= 80:
                continue
            if candidate.endswith(("吗", "呢")):
                continue
            action_hits = sum(1 for cue in ACTION_CUES if cue in candidate)
            if action_hits == 0:
                continue
            time_hits = sum(1 for cue in TIME_CUES if cue in candidate)
            if time_hits == 0 and action_hits < 2:
                continue
            key = re.sub(r"[\s，,。.!?！？、；;：:]+", "", candidate)
            if not key or key in seen:
                continue
            seen.add(key)
            results.append(candidate)
            if len(results) >= limit:
                return results
    return results
