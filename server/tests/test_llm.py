from app.config import Settings
from app.llm import LLMClient, _extract_json


def test_mock_summary_without_llm(tmp_path):
    client = LLMClient(Settings.from_env(data_dir=tmp_path, llm_base_url="", llm_api_key=""))
    assert client.enabled is False
    meta = client.summarize("今天下午三点开会，讨论下周的发布计划。明天上午写纪要。")
    assert meta["title"]
    assert meta["summary"]
    assert meta["action_items"] == []
    empty = client.summarize("")
    assert empty["title"] == "（无语音）"


def test_extract_json_variants():
    assert _extract_json('{"title":"a"}') == {"title": "a"}
    assert _extract_json('好的，结果如下：\n```json\n{"title":"b"}\n```\n以上') == {"title": "b"}
    assert _extract_json('前缀 {"title":"c"} 后缀') == {"title": "c"}
    assert _extract_json("不是 json") is None


def test_llm_summarize_parses_provider_output(monkeypatch, tmp_path):
    class FakeResponse:
        status_code = 200

        @staticmethod
        def json():
            return {
                "choices": [
                    {
                        "message": {
                            "content": '{"title":"周会","summary":"讨论发布计划","action_items":["写纪要","发邮件"]}'
                        }
                    }
                ]
            }

    monkeypatch.setattr("app.llm.httpx.post", lambda *a, **k: FakeResponse())
    settings = Settings.from_env(
        data_dir=tmp_path,
        llm_base_url="https://api.example.com/v1",
        llm_api_key="key",
        llm_model="test",
    )
    client = LLMClient(settings)
    assert client.enabled
    meta = client.summarize("讨论下周发布计划，会后写纪要并发邮件")
    assert meta["title"] == "周会"
    assert meta["action_items"] == ["写纪要", "发邮件"]


def test_llm_answer(monkeypatch, tmp_path):
    class FakeResponse:
        status_code = 200

        @staticmethod
        def json():
            return {"choices": [{"message": {"content": "你下周一有发布计划。"}}]}

    monkeypatch.setattr("app.llm.httpx.post", lambda *a, **k: FakeResponse())
    settings = Settings.from_env(
        data_dir=tmp_path, llm_base_url="https://api.example.com/v1", llm_api_key="key"
    )
    answer = LLMClient(settings).answer("下周有什么安排？", "2026-12-14 发布计划")
    assert "发布计划" in answer
