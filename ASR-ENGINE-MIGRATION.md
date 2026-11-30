# 识别引擎迁移方案：Vosk → sherpa-onnx（流式 Zipformer）

> 状态：待 Codex 审查。本文档由 WorkBuddy 起草，2026-11-30。
> 目标读者：Codex（审查方）。本文只描述「要做什么、怎么验证、风险在哪」，不含已完成的代码改动。

## 一、为什么要换

手机端（android-app）当前识别引擎是 **Vosk**（`libvosk.so` + daanzu 模型，183MB 打包进 APK）。

用户实测反馈（2026-11-30）六项问题，其中五项直指识别引擎到顶：

1. **错字多** — Vosk 逐词识别、无整句语言模型纠错，daanzu 已是 Vosk 里英文最好的一档
2. **识别不准** — 同上，Kaldi 系老技术路线
3. **跟不上 / 漏句** — Vosk 端点检测 + 3 秒强制切，语速快时切在词中间
4. **断句奇怪** — Vosk 碎片 + 自研 SentenceSplitter 拼句，切碎后常拼错
5. **中文慢** — 识别切得碎 → 翻译队列被碎片塞满排队

这些不是调参能救的，是引擎代差。电脑端（pc-livesub）用的是 faster-whisper-small，准确率高一档，代价是整句识别 1.5s 延迟。

**结论**：换 **sherpa-onnx 的流式 Zipformer**（英文 int8），既保持流式实时（200-400ms 首字），准确率又比 Vosk 高一档，且模型只有 70MB（比 daanzu 183MB 还小一半）。

## 二、技术选型

| 维度 | 现状（Vosk） | 目标（sherpa-onnx） |
|---|---|---|
| 引擎 | libvosk.so | libsherpa-onnx-jni.so + c-api/cxx-api（arm64 共 31MB） |
| 模型 | daanzu 183MB | zipformer-en int8（encoder 68MB + decoder 1.3MB + joiner 0.25MB + tokens + bpe，约 70MB） |
| 识别方式 | 流式（getResult/getPartialResult 返回 JSON） | 流式（OnlineRecognizer + OnlineStream） |
| Java API | org.vosk.*（纯 Java） | com.k2fsa.sherpa.onnx.*（**Kotlin 写的**） |
| 断句 | setEndpointerDelays + SentenceSplitter | sherpa EndpointConfig + SentenceSplitter（复用） |

**sherpa-onnx 版本**：v2.0.3（2026-11-29 发布），`sherpa-onnx-2.0.3.aar`（50MB，含全 ABI .so + classes.jar）。

**模型文件**（已下载到 `deps/sherpa/`，走 hf-mirror 镜像）：
- `encoder-epoch-99-avg-1-chunk-16-left-64.int8.onnx`（68MB）
- `decoder-epoch-99-avg-1-chunk-16-left-64.int8.onnx`（1.3MB）
- `joiner-epoch-99-avg-1-chunk-16-left-64.int8.onnx`（254KB）
- `tokens.txt`（5KB）
- `bpe.model`（240KB）

> 选用 **left-64**（而非 left-128）：左上下文窗口小，流式延迟更低，适合实时字幕。

## 三、两个关键技术坎（重点审查）

### 坎 1：Kotlin 运行时依赖

sherpa-onnx 的 Java API 是 **Kotlin 编译产物**（`classes.jar` 里 `OnlineRecognizer.class` 引用 `kotlin/Metadata`、`kotlin/jvm/internal/Intrinsics` 等）。

当前项目是**纯 Java + 手写 javac + d8，不用 Gradle**（见 AGENTS.md 第五节）。引入 sherpa 意味着：

- 需要下载 `kotlin-stdlib.jar` 加入 javac 的 `-cp` 和 d8 的合并列表
- 打包链路从「3 个 aar（vosk/jna/ort）」变成「sherpa aar + kotlin-stdlib + ort aar」

**待确认**：kotlin-stdlib 版本（建议 1.9.x，与 sherpa 编译时的 Kotlin 版本兼容）。sherpa 2.0.3 用哪个 Kotlin 版本编译，需查其 build.gradle。

### 坎 2：onnxruntime 版本冲突（最关键）

- 翻译 `Translator.java` 用 onnxruntime **1.19.2**（`deps/ort.aar` 里的 `libonnxruntime.so` + `libonnxruntime4j_jni.so`，Java API `ai.onnxruntime.*`）
- sherpa-onnx 2.0.3 内置 onnxruntime **1.28.2**（aar 里 `libonnxruntime.so`，21.2MB，但**没有** `libonnxruntime4j_jni.so`）

两个 `libonnxruntime.so` 同名，打进 APK 会互相覆盖 → 必崩。

**解法（推荐）**：统一到 onnxruntime 1.28.2。
- 识别用 sherpa 自带的 `libonnxruntime.so`（1.28.2）
- 翻译需要 `libonnxruntime4j_jni.so`（1.28.2）——从 `onnxruntime-android:1.28.x` 的 Maven aar 里解包
- ONNX 模型格式向后兼容，1.28.2 能加载 1.19.2 导出的翻译模型（encoder.onnx/decoder.onnx），**理论上翻译代码不用改**

**待验证**：
1. `onnxruntime-android:1.28.0`（或 1.28.2）aar 的确切下载源（Maven Central）
2. 翻译 ONNX 模型（1.19.2 导出）在 1.28.2 下推理结果是否一致（用 sim 环境的 result.json 基线对比）
3. `ai.onnxruntime.*` Java API 在 1.28.2 下 API 是否兼容（1.19→1.28 跨度大，可能有 breaking change）

## 四、改动清单

### 依赖（`deps/`）
- [ ] 新增 `deps/sherpa/sherpa-onnx-2.0.3.aar`（已下载）
- [ ] 新增 `deps/sherpa/` 下 5 个模型文件（已下载）
- [ ] 新增 `deps/kotlin-stdlib.jar`（待下载）
- [ ] 新增 `deps/ort-1.28.x/` 的 `libonnxruntime4j_jni.so`（待下载，替换旧的 1.19.2）

### 构建脚本 `build-sub.sh`
- [ ] 解包 sherpa aar（替换 vosk.aar 解包）
- [ ] 解包 ort-1.28.x 的 so（替换旧 ort.aar 的 libonnxruntime.so + libonnxruntime4j_jni.so）
- [ ] d8 合并 sherpa classes.jar + kotlin-stdlib + ort-java.jar（替换 vosk/jna）
- [ ] 组装 APK 时写入新的 .so 列表

### 源码
- [ ] `SubtitleService.java`：`org.vosk.*` → `com.k2fsa.sherpa.onnx.*`，重写识别主循环（`getResult`/`getPartialResult` JSON 解析 → `OnlineStream` 流式回调）
- [ ] 断句对接：sherpa `EndpointConfig` 替代 Vosk `setEndpointerDelays`，`SentenceSplitter` 复用
- [ ] `ModelInstaller.java`：模型目录从 daanzu 结构 → zipformer 散文件结构（encoder/decoder/joiner/tokens/bpe）
- [ ] 删除 `NounFix.java`？—— Vosk 输出全小写才需要专名还原，zipformer 输出大小写正常，可能不再需要（**待验证**，见坑点）

### 不改
- 音频采集（AudioRecord + MediaProjection，16kHz 单声道）
- 翻译链路（百度在线 + ONNX 离线兜底，`Translator.java` 本体）
- 字幕 UI、手势、横屏适配
- `SentenceSplitter`、`Text` 工具类

## 五、验证计划

1. **sim 环境先跑通**（电脑上，`sim/src/com/yisheng/sub/Harness.java` 已有语料 45 场景 255 片段）
   - 先用 sherpa-onnx 的 **JVM 版**（`sherpa-onnx-jvm-2.0.3.jar`，193KB）在电脑上跑通 zipformer 识别，确认 API 用法
   - 对比识别质量：同一段语料，Vosk vs zipformer 的识别结果
2. **翻译兼容性**：onnxruntime 1.28.2 下翻译模型的 result.json 基线对比（AGENTS.md 第七节：beam=2，半句 3 条/复读 0/残留英文 3/长度失真 1）
3. **javac 编译通过** → `build-sub.sh` 打包 → 真机验证

## 六、风险与未知（需 Codex 确认）

1. **kotlin-stdlib 版本**：sherpa 2.0.3 编译用哪个 Kotlin 版本？需要匹配，否则 NoSuchMethodError
2. **onnxruntime 1.19→1.28 的 Java API 兼容性**：`ai.onnxruntime` 包可能有 breaking change，翻译代码可能要改
3. **zipformer 输出格式**：LibriSpeech 风格（大写、无标点），与 Vosk 不同。`forMt()`/`NounFix`/`SentenceSplitter` 的适配工作量未知
4. **流式端点检测调参**：sherpa EndpointConfig 参数（rule1/rule2/rule3 的 min-trailing-silence）需要重新调，不能照搬 Vosk 的 0.35s
5. **首次集成工作量大**：这是架构级改动，预计 4-6 步，每步可验证，但总工时较长

## 七、分步计划（待审查通过后执行）

1. 下载 kotlin-stdlib.jar + onnxruntime-android 1.28.x aar，解包拿到 `libonnxruntime4j_jni.so`
2. 在 sim 环境用 sherpa-jvm 版跑通 zipformer 识别（电脑验证 API）
3. 验证 onnxruntime 1.28.2 翻译兼容性（result.json 基线）
4. 改 `SubtitleService.java` 识别段 + `ModelInstaller.java`
5. 改 `build-sub.sh`，javac 编译通过
6. 打包 + 真机验证

## 八、备选（如果审查认为风险过高）

- **方案 B**：先用 sherpa 的 **C API**（`libsherpa-onnx-c-api.so`）自写 JNI 桥接，绕开 Kotlin 依赖，但工作量大很多
- **方案 C**：退回「优化现有 Vosk 参数 + 修翻译熔断」，不换引擎（治标不治本，只改善中文慢，不解决错字/漏句/断句）
