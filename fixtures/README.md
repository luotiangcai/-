# fixtures

测试/回放用的 Opus 帧文件。格式（与 `tools/ble-probe` 保存的 `.bin` 一致）：

```
重复的记录：
  <2B 小端长度><Opus 帧字节>
```

- `test_3s.bin`：`scripts/make_fixture.py --seconds 3` 生成的测试音（正弦 + 停顿），
  没有真实语音内容，只用于验证「收流 → 解码 → VAD → 写库」链路。
  配合 `ASR_PROVIDER=mock` 使用最直观。
- `jfk_11s.bin`：真实的英文语音样本（11 秒，来自 whisper.cpp 仓库的 `samples/jfk.wav`），
  用于验证「Opus 解码 → VAD → whisper.cpp → 摘要」真实链路（配 `ASR_PROVIDER=whisper_cpp
  WHISPER_CPP_MODEL=ggml-tiny.bin LANGUAGE=en` 实测可转出 JFK 演讲文本）。
- 想验证真实语音识别：用手机 App 或 `tools/ble-probe` 录一段真实说话，
  保存 `.bin` 后放到这里（注意不要提交含隐私的录音到公开仓库）。

回放：

```bash
python scripts/replay_fixture.py fixtures/test_3s.bin --token "$SERVER_TOKEN"
```
