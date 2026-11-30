# 译声（Yisheng）— Android 实时字幕翻译

抓取手机正在播放的声音（媒体投影）→ 本地英文语音识别 → 本地翻译中文 → 屏幕顶部悬浮字幕条实时滚动。**全程离线、不联网、无 API Key。**

---

## 快速上手（协作者 10 分钟跑通）

### 1. 装工具链（一次性）

| 工具 | 版本要求 | 说明 |
|---|---|---|
| Git + Git LFS | 任意新版 | **必须先装 Git LFS**，否则 clone 下来的模型/sdk 是空指针占位符 |
| JDK | 21（或 17） | 脚本会从 `JAVA_HOME` 环境变量找 `javac` |
| Android SDK | build-tools 36.1.0 + platform android-34 | 本项目已把 SDK 放进仓库（`sdk/`，走 Git LFS），clone 下来即有，无需单独装 |

> **Git LFS 安装**：`git lfs install`（装完后 `git lfs version` 能打印版本即成功）。
> clone 时用普通 `git clone <url>` 即可，LFS 大文件会自动下载。

### 2. clone 并配置 JDK

```bash
git clone <你的仓库地址>
cd android-app
export JAVA_HOME="C:\Program Files\Java\jdk-21"   # 改成你电脑的 JDK 路径（Windows Git Bash）
```

### 3. 打包

```bash
bash build-sub.sh
```

产物在 `android-app/yisheng-<版本号>.apk`，文件名带版本号。

---

## 目录结构（协作者看这里）

| 路径 | 说明 |
|---|---|
| `src/com/yisheng/sub/` | 主线：字幕服务、断句、文本工具 |
| `src/com/yisheng/mt/` | 翻译：Marian en→zh + ONNX Runtime |
| `assets/sherpa/` | 识别模型（sherpa Zipformer，随 APK 内置） |
| `assets/mt/` | 翻译模型（Marian fp16，随 APK 内置） |
| `deps/` | 编译依赖（sherpa AAR / ORT / kotlin-stdlib，走 Git LFS） |
| `sdk/` | Android SDK（build-tools + platform，走 Git LFS） |
| `dl/` | 发布下载页 |
| `sim/` | PC 回归模拟（断句/翻译逻辑改动先跑这里） |
| `probe-sherpa/`、`build-probe.sh`、`build.sh` | 历史探针/旧脚本，**协作者不用管** |

---

## 关键约定（务必先读）

1. **大改动先交 Codex 审查**（git diff + 明确审查点），拿回结论、修完再往下走。
2. **纯 JDK + Android SDK 手打包**，不用 Gradle。改代码后 `bash build-sub.sh` 验证编译。
3. **改断句/翻译逻辑，先跑 `sim/` 模拟验证再发包**（避免反复下载 300MB 包）。
4. **版本号只改 `AndroidManifestSub.xml`** 的 `versionCode`/`versionName`，脚本自动读出来命名产物。
5. **产物文件名必须带版本号**——手机下载管理器会缓存同名文件。
6. **代码用 ASCII 直引号**（`"` `'`），中文文案才用中文引号。

### 签名说明

`keystore.jks` **不进 git**（在 .gitignore 里）。你打包时会自动生成一个**你自己的独立签名**。注意：
- 独立签名能正常安装运行；
- 但和主开发者（WorkBuddy）的正式签名不同，**同一台手机上不能从正式版直接「升级」到你的签名包**（会提示签名不一致，需先卸载正式版再装你的包）。

> 调试阶段用你自己的签名即可；正式发布由主开发者统一签名。

### 当前技术状态

- 识别引擎：**sherpa-onnx Zipformer-en int8**（1.98 起，已从 Vosk 迁移）
- 翻译：Marian en→zh（fp16），ONNX Runtime 1.19.2
- 集成关键：sherpa 用 **static-link 版 AAR**（ORT 静态链接进 sherpa 的 so），与翻译的 ORT 1.19.2 井水不犯河水，避免同名 `libonnxruntime.so` 符号版本冲突

---

## 详细交接文档

更完整的开发文档见 **[AGENTS.md](AGENTS.md)**（含断句器原理、坑清单、发布流程）。
