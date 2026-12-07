# YiSheng (译声) — Android real-time subtitle translation

Capture whatever your phone is playing (media projection) → transcribe English locally → translate to Chinese locally → a floating subtitle bar scrolling at the top of the screen. **Fully offline — no network, no API key.**

---

## What this is

Watch English videos or listen to English podcasts with subtitles translated to Chinese (or English) in real time, floating at the top of the screen. All recognition and translation runs on-device (sherpa-onnx + ONNX Runtime); audio never leaves the device, and no network or keys are required.

## Features

- **Real-time floating subtitles**: media-projection captures the audio the system is playing, transcribes English, translates to Chinese, and scrolls subtitles live at the top
- **Fully offline**: recognition (sherpa Zipformer-en) + translation (Marian en→zh) models are bundled into the APK — no network dependency
- **Adjustable subtitles**: font size, position, show/hide English original — tweakable at runtime

## Tech stack

| Module | Approach |
|---|---|
| Audio capture | Android MediaProjection |
| Speech recognition | sherpa-onnx Zipformer-en int8 (statically-linked AAR) |
| Translation | Marian en→zh (fp16), ONNX Runtime 1.19.2 |
| Build | Pure JDK + Android SDK manual build, no Gradle |

**Integration key**: sherpa uses a statically-linked AAR (ONNX Runtime linked statically into sherpa's .so), keeping it cleanly separated from the translation side's standalone ORT 1.19.2 — avoiding symbol-version clashes over the same `libonnxruntime.so`.

## Building

### Prerequisites

| Tool | Version |
|---|---|
| Git + Git LFS | Any recent (install LFS first — models/SDK use LFS) |
| JDK | 21 (or 17) |
| Android SDK | build-tools 36.1.0 + platform android-34 |

> The SDK ships with the repo (`sdk/`, via Git LFS), so cloning is enough — no separate install. Models/AARs are also LFS-tracked; run `git lfs install` before cloning.

### Build

```bash
git clone https://github.com/shijinjin1234567890-cmd/YiSheng.git
cd YiSheng
export JAVA_HOME="/path/to/jdk-21"   # your JDK path
bash build-sub.sh
```

The artifact is `yisheng-<version>.apk`, with the version in the filename.

## Project layout

| Path | Role |
|---|---|
| `src/com/yisheng/sub/` | Core: subtitle service, sentence segmentation, text utilities |
| `src/com/yisheng/mt/` | Translation: Marian en→zh + ONNX Runtime |
| `assets/sherpa/` | Recognition model (sherpa Zipformer, bundled in APK) |
| `assets/mt/` | Translation model (Marian fp16, bundled in APK) |
| `deps/` | Build deps (sherpa AAR / ORT / kotlin-stdlib, via Git LFS) |
| `sdk/` | Android SDK (build-tools + platform, via Git LFS) |
| `sim/` | PC regression harness (run segmentation/translation changes here first) |

## Signing

`keystore.jks` is not in git (it's in `.gitignore`); the build auto-generates an independent signature. Use your own signature during development.
