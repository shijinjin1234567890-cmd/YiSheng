# 译声（Yisheng）实时字幕翻译 — 项目交接文档（给 Codex）

> 这份文档让接手者（AI 编程工具 / 新开发者）无需翻聊天记录就能继续开发。
> 全部以**主线项目 `android-app`** 为中心；workspace 里另有两个相关项目，见文末。

## 一、一句话定位

**「译声」是一款 Android 悬浮字幕 App**：抓取手机正在播放的声音（系统媒体投影）→ 本地英文语音识别 → 本地翻译成中文 → 屏幕顶部悬浮字幕条实时滚动显示。**全程离线、不联网、无 API Key。**

## 二、技术栈（主线 android-app）

| 环节 | 方案 | 关键文件 / 路径 |
|---|---|---|
| 英文识别 ASR | sherpa-onnx Zipformer-en int8（1.98 起，从 Vosk 迁移） | `assets/sherpa/`（打包进 APK） |
| 机器翻译 MT | Marian NMT（en→zh），ONNX Runtime 推理 | `assets/mt/`、`deps/ort-java.jar`、`deps/ort.aar` |
| 断句 | 自研 `SentenceSplitter`（句法打分 + 完整性判据） | `src/com/yisheng/sub/SentenceSplitter.java` |
| 悬浮字幕窗 | `WindowManager` + 前台服务（mediaProjection） | `src/com/yisheng/sub/SubtitleService.java` |
| 构建 | **纯 JDK + Android SDK，不用 Gradle** | `build-sub.sh` |

- 语音识别由 sherpa-onnx 流式 Zipformer 输出，靠 `SentenceSplitter` 把片段拼成完整句，再送翻译。
- 翻译模型 `assets/mt/` 是 en→zh 的 Marian 模型（fp16 量化），用 ONNX Runtime 跑。
- **集成关键**：sherpa 用 static-link 版 AAR（ORT 1.28.2 静态链接进 sherpa 的 so），翻译用 1.19.2 完整 ORT，两者井水不犯河水，避免同名 `libonnxruntime.so` 符号版本冲突。

## 三、源码清单（src/com/yisheng/）

**主线 `sub/`（App 实际使用）：**
- `MainActivity.java` — 主界面（开关、权限、版本显示）
- `SubtitleService.java` — 悬浮字幕核心：识别→断句→翻译→渲染→手势，**改动最频繁的文件**
- `SentenceSplitter.java` — 断句器（`isComplete()` 谓语判据、`takeRest(quietMs)` 压半句）
- `Text.java` — 纯文本工具（`forMt`/`stripTail`/`wordCount`/`startsContinuation`/`dedup` 口吃折叠），**App 与模拟器共用同一份**
- `NounFix.java` — 专名大写还原（Vosk 输出全小写，Marian 区分大小写，见「坑」）
- `ModelInstaller.java` — 首次启动解压/安装模型
- `CrashGuard.java` — 崩溃保护

**翻译 `mt/`：**
- `Translator.java` — Marian 翻译器，构造签名 `Translator(String modelDir, int numThreads, int beam)`
- `SpmTokenizer.java` — SentencePiece 分词

**`probe/`** — 早期技术验证版，**与主线无关，可忽略**。

## 四、当前版本状态

- **versionCode 27 / versionName 1.98**（`AndroidManifestSub.xml`）。
- 发布下载页：`https://yisheng-subtitle.app.workbuddy.host/?sharecode=ZVMSDWZCZO`
- 产物：`yisheng-1.98.apk`（约 336 MB），SHA256 前 8 位 `94e91803`
- 打包签名：`keystore.jks`（别名 `yisheng`，store/key 密码均为 `yisheng2024`；**不进 git，见 README 的签名说明**）

## 五、构建（重要，务必先读）

```bash
cd android-app
bash build-sub.sh
```

关键点（脚本已内置，不要改坏）：
1. **纯 JDK + Android SDK 手打包**，不走 Gradle。SDK 在 `android-app/sdk`（build-tools 36.1.0 / android-34），走 Git LFS；JDK 由脚本自动探测（优先 `JAVA_HOME` 环境变量，回退 `D:\实训\Java`）。
2. **产物文件名带版本号**（`yisheng-<version>.apk`）——手机下载管理器会缓存同名文件，不带版本号会导致「已下载过」而不再更新。
3. **编译失败必须让脚本停下**（`CLASS_COUNT < 4` 检查 + dex 里 grep 校验 `MainActivity`/`Translator`/`OnlineRecognizer`），**绝不要把编译错误吞掉**。
4. `d8` 合并 sherpa + kotlin-stdlib + ONNX Runtime 的 class；`resources.arsc` 必须保持 STORED。
5. 版本号只改 `AndroidManifestSub.xml` 的 `versionCode`/`versionName`，脚本会自动读出来命名产物。
6. **脚本路径已自动探测**（`APP_DIR` 取脚本所在目录、`JAVA_HOME` 优先读环境变量），协作者 clone 后无需改硬编码路径。

## 六、PC 回归模拟（sim/，先跑这里再发包）

**重要工作习惯：任何断句/翻译逻辑改动，先跑 PC 模拟验证，再打包发版（避免反复下载 300MB）。**

- `sim/src/com/yisheng/sub/Corpus.java` — 语料库，**45 个场景 255 个片段**（日常、脱口秀、说唱、连麦、直播带货、体育解说、播客辩论等）
- `sim/src/com/yisheng/sub/Harness.java` — 全量模拟入口：**真实 `SentenceSplitter` + 真实 ONNX 翻译模型**，自动打标 `HALF/TINY/LONG/REPEAT/ENLEFT/SHORTZH/RATIO`
- `sim/latency_sim.py` — 节奏延迟模拟（300 句按真实语速逐句到达，算「落后句数」）

编译 + 运行（在 android-app 下）：

```bash
rm -rf sim/out && mkdir -p sim/out
javac -encoding UTF-8 -cp "deps/ort-java.jar" -sourcepath "src;sim/src" -d sim/out sim/src/com/yisheng/sub/Harness.java
java -cp "sim/out;deps/ort-java.jar" com.yisheng.sub.Harness deps/mt sim/resultN.json
```

**基线结果（result8.json，beam=2）**：半句送翻 3 条、译文复读 0 条、残留英文 3 条（专名，正确）、长度失真 1 条（误报）。**任何改动都应跑一遍确认这几个标签不退化。**

## 七、关键约定与坑（务必先读，全是踩过的）

1. **Vosk 输出全小写、Marian 区分大小写**：`trump` 会被译成「王位」。→ `NounFix` 做专名大写还原（已含 Dow Jones / Nasdaq / S&P 500 等）。
2. **翻译用 beam=2**（`SubtitleService.java` 里 `new Translator(dir, th, 2)`，`Harness.java` 里 `new Translator(mtDir, 4, 2)`）。beam 4→2 提速 43%（298ms→170ms/句），质量无退化。**App 与模拟器的 beam 参数必须保持一致。**
3. **断句靠句法，不靠固定时间**：`hasPredicate()` 判「有没有谓语」；句首系动词缩写（`it's/that's/there's/what's` 等）也算谓语。祈使句首动词也入表。
4. **半句压住机制**：`isComplete()` 为 false 时不送翻，用 `takeRest(quietMs)` 等后续补全；`mOpenId` 原地补全；`mLastId` 短尾巴回上一行。
5. **发版时 web 目录只留「当前版 + 上一版」两个 APK**：多堆几个 300MB 旧包会触发上传 `ENOBUFS` 失败。旧版删掉（根目录 `android-app/` 仍有完整备份）。
6. **发布复用 appId 后，检查 `.wbapp_*.genie` 的 `appType` 是否为 `web`**：早期小程序 appId 残留 `miniprogram` 会导致预览误报「找不到 app.json」。
7. **代码里用 ASCII 直引号**（`"` `'`），中文文案才用中文引号。
8. 中国股票「涨红跌绿」约定（本项目不直接涉及，但如加金融功能要遵守）。

## 八、待办 / 下一步方向

1. **换 medium 识别模型（约 500MB）**：可修掉「Chen's 误听」类错误、改善 rap/体育术语，代价包体 314MB→700MB+。**建议先在模拟器用 medium 的识别结果验证收益再决定**（未决定）。
2. **rap / 体育术语译错**（`paper`→报纸、`goal`→目标、`keeper`→守护者）：属当前小模型能力上限，规则修不动。
3. **剩余 3 条半句**：2 条 Vosk 误听、1 条纯音乐拟声——短期无解，属识别模型精度问题。

## 九、workspace 里另两个相关项目

| 目录 | 说明 | 状态 |
|---|---|---|
| `../pc-livesub` | **Windows 桌面版**：Python + `faster-whisper-small` + `opus-mt-en-zh`，抓系统环回声卡，屏幕底部字幕条。`run.bat` 启动、`doctor.bat` 体检、`Alt+M` 菜单 | 独立完成，与主线共享同一产品思路 |
| `../yisheng` | 微信小程序早期原型（`app.json` 等） | 早期，非主线 |

## 十、发布流程备忘

0. **大改动先交 Codex 审查**（git diff + 明确审查点），拿回结论、修完再往下走——用户定的铁律。分工：外部 API 对接核实/不确定的细节归 Codex；App 内部逻辑、编译、打包、发布归 WorkBuddy。
1. 改代码 → 2. PC 模拟验证（第七节命令）→ 3. bump `versionCode`/`versionName`（**小改动可用 1.81/1.82 这种小版本号，不必等大版本**）→ 4. `bash build-sub.sh`（若触发批量删除确认，先手动分批清理 build-sub 目录至文件 <50 再跑）→ 5. `cp yisheng-<v>.apk dl/` + 删旧包只留「当前版+上一版」→ 6. 更新 `dl/index.html` 的下载链接/说明/SHA256 → 7. `workbuddy_sites_deploy` 发布 **dl 目录** → 8. git commit。

> ⚠️ 发布目录已迁到 `dl/`（appId wbapp_JXYps22IAYdgZaARmDqcj1）；`web/` 目录绑定的旧 appId 属另一个账号，勿再用。

**⚠️ 关键：每次发版的下载链接必须不同。** 在分享链接末尾追加版本参数 `&v=<versionCode>`（如 1.8 → `&v=18`、1.81 → `&v=181`），让完整 URL 唯一，否则手机浏览器/微信会按 URL 缓存下载页和 APK，用户下载不到新版本。APK 文件名也要继续带版本号。
