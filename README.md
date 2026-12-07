# 译声（Yisheng）— Android 实时字幕翻译

抓取手机正在播放的声音（媒体投影）→ 本地英文语音识别 → 本地翻译中文 → 屏幕顶部悬浮字幕条实时滚动。**全程离线、不联网、无 API Key。**

---

## 这是什么

看英文视频、听英文播客时，把声音实时转成中文/英文字幕悬浮在屏幕顶部。所有识别和翻译都在手机本地完成（sherpa-onnx + ONNX Runtime），音频不离开设备，不需要任何网络或密钥。

## 功能

- **实时悬浮字幕**：媒体投影抓取系统正在播放的声音，识别成英文、翻译成中文，字幕条顶部实时滚动
- **全程离线**：识别（sherpa Zipformer-en）+ 翻译（Marian en→zh）模型内置在 APK 里，无网络依赖
- **字幕可调**：字号、位置、显隐英文原文等，运行中可随时调整

## 技术栈

| 模块 | 方案 |
|---|---|
| 声音采集 | Android MediaProjection 媒体投影 |
| 语音识别 | sherpa-onnx Zipformer-en int8（静态链接 AAR） |
| 翻译 | Marian en→zh（fp16），ONNX Runtime 1.19.2 |
| 打包 | 纯 JDK + Android SDK 手打包，不用 Gradle |

**集成关键**：sherpa 使用静态链接版 AAR（ONNX Runtime 静态链接进 sherpa 的 so），与翻译侧独立的 ORT 1.19.2 互不冲突，避免同名 `libonnxruntime.so` 的符号版本冲突。

## 构建

### 前置条件

| 工具 | 版本要求 |
|---|---|
| Git + Git LFS | 任意新版（必须先装 LFS，模型/SDK 走 LFS） |
| JDK | 21（或 17） |
| Android SDK | build-tools 36.1.0 + platform android-34 |

> SDK 已随仓库提供（`sdk/`，走 Git LFS），clone 下来即有，无需单独安装。模型/AAR 等大文件也走 LFS，clone 前先 `git lfs install`。

### 打包

```bash
git clone https://github.com/shijinjin1234567890-cmd/YiSheng.git
cd YiSheng
export JAVA_HOME="/path/to/jdk-21"   # 改成你的 JDK 路径
bash build-sub.sh
```

产物为 `yisheng-<版本号>.apk`，文件名带版本号。

## 目录结构

| 路径 | 说明 |
|---|---|
| `src/com/yisheng/sub/` | 主线：字幕服务、断句、文本工具 |
| `src/com/yisheng/mt/` | 翻译：Marian en→zh + ONNX Runtime |
| `assets/sherpa/` | 识别模型（sherpa Zipformer，随 APK 内置） |
| `assets/mt/` | 翻译模型（Marian fp16，随 APK 内置） |
| `deps/` | 编译依赖（sherpa AAR / ORT / kotlin-stdlib，走 Git LFS） |
| `sdk/` | Android SDK（build-tools + platform，走 Git LFS） |
| `sim/` | PC 回归模拟（断句/翻译逻辑改动先跑这里） |

## 签名

`keystore.jks` 不进 git（在 `.gitignore` 里），打包时会自动生成独立签名。调试阶段用你自己的签名即可。
