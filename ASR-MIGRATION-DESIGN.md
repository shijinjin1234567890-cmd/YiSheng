# 识别主循环迁移设计稿：Vosk → sherpa-onnx（供 Codex 审查）

> 状态：待 Codex 审查。WorkBuddy 起草，2026-11-30。
> 前置：集成探针三关全绿（sherpa 加载 Zipformer ✓ / 流式识别 ✓ / 翻译 ORT 兼容 ✓），
> 关键结论已写入 ASR-ENGINE-MIGRATION.md，本文只讲「识别主循环具体怎么改」。
>
> **第八节的 5 个 API 疑点已全部经官方资料（DeepWiki + k2-fsa 官方 README/示例）核实闭环，见文末「九、API 疑点核实结论」**。

## 零、探针已验证的事实（不再重审）

1. **sherpa 用 static-link 版**：`libsherpa-onnx-jni.so`（25MB，ORT 1.28.2 静态链接进 sherpa 自己的 so），**不依赖外部 `libonnxruntime.so`**。
2. **翻译继续用 1.19.2 完整 ORT**：`libonnxruntime.so` + `libonnxruntime4j_jni.so`，版本自洽，与 sherpa 无同名冲突、无符号版本冲突。
3. **kotlin-stdlib 1.9.24**：符号闭合，javac + d8 编译链接通过。
4. 模型：zipformer-en int8（encoder 71MB / decoder 1.3MB / joiner 259KB / tokens 5KB / bpe 240KB），通过 `newFromFile`（解压到 filesDir 后绝对路径加载）成功，905ms。

## 一、识别主循环改动的核心差异

Vosk 与 sherpa 的 API 语义不同，不是「换个类名」这么简单：

| 维度 | Vosk（现状） | sherpa-onnx（目标） |
|---|---|---|
| 喂音频 | `acceptWaveForm(short[], n)` 返回 `boolean end` | `stream.acceptWaveform(float[], n)` 无返回；端点用 `recognizer.isEndpoint(stream)` 判断 |
| 采样格式 | `short[]`（16bit PCM） | **`float[]`（-1.0~1.0）**，需除以 32768 转换 |
| 结果 | `getResult()` 返回 JSON（含 `text` + `result[].conf` 每词置信度） | `recognizer.getResult(stream)` 返回 `OnlineRecognizerResult`（`getText()` / `getTokens()` / `getYsProbs()`） |
| 部分结果 | `getPartialResult()` JSON `partial` | `getResult(stream)` 在非端点时也能取当前解码文本（partial = 未端点前的最新 text） |
| 端点 | `setEndpointerDelays(max_start, end, max)` | `EndpointConfig(rule1, rule2, rule3)` + `enableEndpoint=true` |
| 一句结束 | `end==true` 后 `getResult()` 取整句，下一段自动重置 | `isEndpoint(stream)==true` 后 `getResult()` 取整句，**需手动 `reset(stream)`** |
| 置信度 | 每词 `conf` | `getYsProbs()`（每个 token 的对数概率，无每词标量置信度） |

## 二、识别主循环伪代码（改动后的 prepareAndRun 音频循环）

```java
// 模型加载（prepareAndRun 前段）
OnlineRecognizer recognizer = new OnlineRecognizer(null, cfg); // null → newFromFile
OnlineStream stream = recognizer.createStream("");

// 音频循环（原 while(mRunning) 内，替换 acceptWaveForm 段）
float[] fbuf = new float[CHUNK];           // CHUNK=1600, 100ms@16k
// 每读满 n 个 short 后：
for (int i = 0; i < n; i++) fbuf[i] = buffer[i] / 32768f;      // short→float（-1.0~1.0）
stream.acceptWaveform(fbuf, SAMPLE_RATE);   // 第二参数是 sampleRate=16000，不是采样点数！
while (recognizer.isReady(stream)) {       // Codex 复核：ready 时持续 decode 到不 ready 为止
    recognizer.decode(stream);             // 不能只 if 一次，模型可能尚未攒够特征帧
}

if (recognizer.isEndpoint(stream)) {
    OnlineRecognizerResult r = recognizer.getResult(stream);
    String text = r.getText();             // 大写、无标点（LibriSpeech 风格）
    float conf = avgYsProb(r.getYsProbs()); // 替代 Vosk 的每词 conf（见第五节）
    recognizer.reset(stream);              // 关键：端点后必须 reset，否则上下文串扰
    // ↓ 原 Vosk 的 end==true 分支逻辑，把 pick(json,"text") 换成 text
    if (!text.trim().isEmpty() && acceptFragment(text, conf)) {
        mSplitter.push(text.toLowerCase());  // 归一成全小写，下游词表按小写工作
        drainSentences();
    } else if (++mRejectRun >= 4) { mRejectRun = 0; mSplitter.clear(); }
} else if (++mPartialTick % 3 == 0) {
    // partial：非端点时 getResult 返回当前 partial 文本（官方确认），走原有 pushPartial 上屏
    pushPartial(recognizer.getResult(stream).getText());
}
```

**不变的部分**：底噪门控（noiseFloor/voiced/quietMs）、`flushRest`/`IDLE_MS`/`PAUSE_FLUSH_MS` 的停顿交付逻辑、`SentenceSplitter`、`commitSentence`/`enqueueMt` 翻译链路、字幕 UI 全部原样保留。

## 三、EndpointConfig 起测参数（Codex 复核：这是「起测值」，非「官方默认」）

Codex 之前给的起测值是「rule1 ≈ 2.4s / rule2 ≈ 1.2s / rule3 ≈ 0.4s」，sherpa Java API 字段已确认：

```java
EndpointRule rule1 = new EndpointRule(false, 2.4f, 0.0f); // 无语音约束，纯 2.4s 静音收尾
EndpointRule rule2 = new EndpointRule(true,  1.2f, 0.0f); // 已解码文本后，1.2s 静音收尾
EndpointRule rule3 = new EndpointRule(false, 0.4f, 20.0f); // 较长语音(20s)后，0.4s 即可收尾
EndpointConfig endpoint = new EndpointConfig(rule1, rule2, rule3);
```

- `mustContainNonSilence`（rule2=true）：规则 2 要求已有非静音内容才触发，避免空转。
- `minUtteranceLength`（rule3=20.0）：语音累计超 20s 后才放行更短的 0.4s 静音，防止长句被 1.2s 规则拖太久。

**注意（Codex 复核纠正）**：这组值**不能称为「与官方默认一致」**——
- `rule1=(false,2.4,0)` 符合官方常见默认；
- `rule2` 的 trailing silence 在 Kotlin API 源码里默认是 **1.4s**（部分示例/配置是 1.2s），以 v2.0.3 tag 源码为准；
- `rule3=(false,0.4,20)` **明确不是默认值**：默认 trailing silence 是 **0s**，20s 是 `minUtteranceLength`。

所以这是**显式起测配置**，三个规则是可分别触发端点的条件。落地前先确认 v2.0.3 tag 的 Kotlin API 默认值，再真机扫描调参。

**不照搬 Vosk 的 0.35s**：Vosk 是「切得碎 + SentenceSplitter 重拼」策略，sherpa Zipformer 上下文建模强，用较长的 trailing silence（1.2s）让它自己切到更自然的句界，减少碎片。

**待真机调参**：真实录音回放扫描 rule2 的 trailing silence（0.25/0.4/0.6/0.8/1.0/1.2/1.5s），记录端点延迟、句中切断、漏句、过长合并。这一步在探针阶段不做，留到迁移后真机迭代。

## 四、输出格式对 SentenceSplitter / forMt / NounFix 的影响（Codex 重点审）

sherpa Zipformer 输出是 **LibriSpeech 风格：全大写、无标点**（如 `"AND ELEVEN O'CLOCK AT PRESENT TRUMP"`）。

现状断句链路对大小写的处理：
- `SentenceSplitter` 内部多处 `toLowerCase()` 清理词，词表（STRONG/BAD_TAIL/NO_START）全小写 → **大写输入可消化**。
- `Text.forMt(s)` → `NounFix.apply()`：Vosk 全小写才需要专名还原。**Zipformer 本身大小写正常，NounFix 大概率不再必要**，但 Codex 已提醒「大小写正常 ≠ 专名准确，不能只凭此删除」→ **迁移阶段先保留 NounFix，只做一行 `toLowerCase()` 归一后再走原链路**，观察专名是否被误改，再决定删不删。
- 无标点：sherpa 输出无标点，与 Vosk 一致，`SentenceSplitter` 本就按「无标点碎片流」设计，**无需改**。但需确认 sherpa 是否偶尔输出标点（BPE 模型可能输出 `'` 撇号），若有，`SentenceSplitter` 的 `split(" ")` 词法仍兼容。

**归一策略（迁移落地）**：识别结果先 `text.toLowerCase()` 再喂 `mSplitter.push()`，让下游所有词表/规则按「全小写」工作，与 Vosk 时代完全一致，改动面最小。

## 五、置信度过滤的替代方案（Codex 重点审）

Vosk 的 `acceptFragment` 用每词 `conf`（标量 0~1）过滤 BGM 幻觉词。sherpa 的 `OnlineRecognizerResult` 只有 `getYsProbs()`——**每个 token 的 log 概率**（负数，越大越可信），没有直接可比的每词标量置信度。

**替代方案**：`avgYsProb(float[] ysProbs)` 取均值，映射到可比的「可信度」：

```java
// ysProbs 是 log 概率，典型值 -0.1~-5.0；exp 均值 ≈ 置信度 0~1
private static float avgYsProb(float[] p) {
    if (p == null || p.length == 0) return 1f;
    double sum = 0;
    for (float x : p) sum += Math.exp(x);   // log→概率
    return (float) (sum / p.length);
}
```

得到 0~1 的伪置信度后，沿用 `acceptFragment(text, conf)` 的 0.62/0.45 阈值。**但这两个阈值是为 Vosk 每词 conf 标定的，sherpa 的 token 概率分布不同，阈值大概率要重调**。

**风险与兜底（Codex 复核采纳）**：**首轮直接关闭置信度过滤**（`acceptFragment` 恒 true），不要用 `exp(ysProbs)` 均值冒充词级置信度——不同长度、tokenization 和模型输出会改变分布，0.62/0.45 阈值不可直接沿用。首轮只保留「纯拟声词过滤（FILLER）+ 底噪门控（noiseFloor）」兜住 BGM，采集真实语音和 BGM 样本后再标定。同时先确认该 Zipformer 的 `ysProbs` 是否有有效填充、含义是 log 概率还是概率分数。

**这是迁移后第一个要真机调的点**，比端点参数优先级更高。

## 六、改动清单（精确到文件/方法）

### 6.1 `SubtitleService.java`

| 位置 | 改动 |
|---|---|
| import（42-43 行） | `org.vosk.Model` / `org.vosk.Recognizer` → `com.k2fsa.sherpa.onnx.*` |
| 字段（100-101 行） | `Model mVoskModel` / `Recognizer mRecognizer` → `OnlineRecognizer mAsr` / `OnlineStream mStream` |
| `prepareAndRun()` 前段（336-356 行） | 删 `System.loadLibrary("vosk")` + `new Model` + `setWords` + `setEndpointerDelays`；改 `new OnlineRecognizer(null, cfg)` + `createStream("")` |
| `obtainAsrModel()`（317-319 行） | 模型从 daanzu 目录结构 → zipformer 散文件（改 `ModelInstaller.ensure` 参数，见 6.2） |
| 音频循环（455-488 行） | 重写为第二节伪代码：short→float 转换 + `acceptWaveform` + `decode` + `isEndpoint`/`getResult`/`reset` |
| `avgConf(json)`（521 行） | → `avgYsProb(float[])`（第五节），`acceptFragment` 签名同步改 |
| `pick(json,key)`（623 行） | 删除（sherpa 无 JSON 结果，直接 `getText()`） |
| `onDestroy`/清理（1398-1410 行） | `mRecognizer.close()` → `mStream.release()` + `mAsr.release()` |

### 6.2 `ModelInstaller.java`

模型 assets 从 `model-en`（Vosk 目录树）改为 zipformer 的 5 个散文件（encoder/decoder/joiner/tokens/bpe）。`ensure()` 的复制逻辑需支持「散文件列表」而非「单目录树」。**具体：新增一个 zipformer 专用路径，或让 `ensure` 接受文件清单**。

### 6.3 `build-sub.sh`

| 步骤 | 改动 |
|---|---|
| 解包 | vosk.aar / jna.aar → 移除；sherpa static-link aar → 解出 `libsherpa-onnx-jni.so`（arm64）+ classes.jar；ort.aar 保留（翻译用） |
| classpath | 加 `kotlin-stdlib-1.9.24.jar` + `sherpa-classes.jar`；移除 vosk/jna |
| d8 | 合并 kotlin-stdlib + sherpa + ort 的 classes |
| so 列表 | `libsherpa-onnx-jni.so`（static-link）+ `libonnxruntime.so`（1.19.2 翻译）+ `libonnxruntime4j_jni.so`（1.19.2） |

> 探针的 `build-probe.sh` 已经把这套打包链路完整跑通，`build-sub.sh` 的改造直接照搬探针脚本已验证的部分即可。

## 七、验证计划（迁移后）

1. `javac` 编译通过（classpath 含 kotlin-stdlib + sherpa + ort）
2. `build-sub.sh` 打包 → 真机装
3. **置信度阈值**：真机看 BGM 环境下幻觉词是否被挡住（第一优先级）
4. **端点参数**：rule2 的 trailing silence 扫描调优
5. **断句质量**：对比 Vosk 时代的「错字/漏句/断句奇怪」是否改善
6. 翻译链路回归：确认英文出字幕、中文翻译正常、无 ORT 异常

## 八、风险与待 Codex 确认的点

1. **`acceptWaveform(float[], n)` 的 n 语义**：是「float 数组有效元素数」还是「采样点数」？探针里传的是 `n`（short 数），需确认 sherpa 期望的 sampleCount 语义（若传错会导致喂音频长度偏差）。**待确认**：sherpa Java 层 `acceptWaveform` 是否内部做 16k 重采样，还是必须喂 16k 浮点。
2. **`decode(stream)` 的必要性**：sherpa 流式 Zipformer 的 Java 封装是否「acceptWaveform 后自动 decode」，还是必须手动 `decode`。探针 v3 里测试2 没显式调 `decode` 也「pipeline 跑通」了（但喂的是正弦波，无文本，无法确认 decode 是否被自动触发）。**待确认**：正确流式调用序列。
3. **`getResult` 在非端点时取 partial 的语义**：sherpa 的 `getResult(stream)` 是否在未端点时返回「当前 partial 文本」，还是只在端点后返回 final。**待确认**：partial 的正确取法（可能要用 `getResult` 的返回值，也可能有专门的 partial 接口）。
4. **`reset(stream)` vs `createStream` 新实例**：端点后是 `reset` 复用，还是新建 stream 更稳（性能 vs 正确性权衡）。
5. **`ys_probs` 的符号与量纲**：`getYsProbs()` 返回的是 log 概率还是线性概率、是「每 token」还是「每帧」？影响第五节置信度映射的准确性。

**这 5 个点是我从探针结果里没 100% 确定、需要 Codex 对照 sherpa 源码/官方示例核实的地方。** 其中 1/2/3 直接影响主循环正确性（喂错音频、漏 decode、取错 partial 会导致识别失效或重复），是动手前必须敲定的。

## 九、API 疑点核实结论（WorkBuddy 已对照官方资料闭环，Codex 只需复核）

以下 5 点原本是「待确认」，现已经 k2-fsa 官方 README、官方 Java 示例（DecodeFile.java）、DeepWiki 对 sherpa Android 封装的逐方法文档核实：

1. **`acceptWaveform(float[], int)` 的第二参数是 sampleRate（16000），不是采样点数** ✅ 已确认
   - 官方签名：`acceptWaveform(samples: FloatArray, sampleRate: Int)`
   - 喂的是归一化 float（-1.0~1.0），sampleRate 固定传 16000
   - **这是我设计稿初版写错的地方，已修正**（初版误写成传采样点数 n）

2. **必须手动 `decode(stream)`** ✅ 已确认
   - 官方工作流明确：`acceptWaveform → isReady → decode → isEndpoint → getResult → reset`
   - `isReady(stream)` 判断「是否攒够数据可解码」，`decode` 才是真正跑识别
   - 探针测试2 没显式 decode 也「跑通」，是因为喂的是正弦波无文本，空结果不暴露问题

3. **`getResult` 未端点时返回 partial，端点后返回 final** ✅ 已确认
   - 官方：`getResult()` 返回「current recognition result (partial or final)」
   - partial 取法就是同一接口，无需专门 partial 方法

4. **端点后 `reset(stream)` 复用** ✅ 已确认
   - 官方工作流：端点检测到后 `reset(stream)` 清空状态进入下一句，复用同一 stream

5. **`ysProbs` 是每个 token 的概率得分（log 概率）** ✅ 已确认
   - `OnlineRecognizerResult` 四字段：text / tokens / timestamps / ysProbs
   - `ysProbs` 语义是「token 的概率得分」，第五节映射方案成立，但阈值需真机标定

**端点默认值官方确认**（README config.cfg）：`rule1_min_trailing_silence=2.4 / rule2_min_trailing_silence=1.2 / rule3_min_utterance_length=20`，与本文第三节一致。注意 DeepWiki 一处表述「rule2 = 1.4s」与 README 的 1.2s 有出入，以 README 的 1.2s 为准（Codex 可再确认）。

**Codex 需复核的剩余点**（已复核闭环，见下）：
- ~~`isReady` 的判定阈值~~ → **Codex 结论：每 100ms 喂 chunk 后 `while (isReady) decode` 到不 ready 为止**，不能用固定 100ms 直接 decode 替代 readiness（模型可能没攒够特征帧）。
- ~~`inputFinished()` 是否需要~~ → **Codex 结论：实时运行和可恢复待机不调用**；它表示该 stream 不再收音频，调用后不能继续 acceptWaveform。仅应用彻底停止收尾时，可选调用它 + `while(isReady)` 解码取尾部。

## 十、分工建议

- 我（WorkBuddy）：落地改动（6.1/6.2/6.3），javac 编译验证，打包真机
- Codex：复核第九节「剩余点」（isReady 策略、inputFinished 语义），以及审阅整体设计（尤其第三节端点参数、第五节置信度过滤）有无遗漏
