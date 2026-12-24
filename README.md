# Zypher AI

Zypher AI is being developed as an independent, video-first AI workspace. The
long-term product target is an own video model, followed by image generation
and chat. External model weights are not silently substituted for Zypher's
own model.

## Current Android build

- App: **1.9.7** · versionCode **60**
- Core: **0.13 — On-device video data preparation**
- Target: Android arm64, including Samsung Galaxy S26 Ultra class hardware.
- Verified device-side foundation: native Vulkan compute and the separate
  ExecuTorch CPU/Vulkan diagnostic model.
- Core 0.13 downloads and prepares licensed clips locally on Android, extracts frames, records provenance and resumes from checkpoints. Full video-model training and video generation are **not yet available**.

## Core 0.13

The Android Training page provides an on-device video-data preparation pipeline with:

- Hugging Face dataset retrieval directly on the phone;
- license checks using the official dataset card when individual clip metadata omits the license;
- creator/source attribution and per-clip provenance;
- SHA-256 deduplication;
- Android-native video metadata inspection and frame extraction;
- local checkpoints and resumable batches.

The initial enabled source is Animation2Code (CC BY 4.0), which contains web
animations, not anime fight footage. Anime sources with non-commercial-only
terms or unclear underlying rights are blocked. The final anime-focused
training corpus still requires a source with explicit commercial AI-training
rights.

See the Android app's Core 0.13 implementation in `android-render-node/app/src/main/java/studio/zypher/rendernode/OnDeviceVideoTrainingService.kt`.

## Run the Android project

GitHub Actions builds the arm64 debug APK:

[Open the latest Android build](https://github.com/mervaagaogluuu-crypto/Zypher-Ai/actions)

## Current capability boundary

Core 0.13 performs local data acquisition and frame preparation only. It does not yet train the full video model, create a trained checkpoint, or generate videos. No PC, Python installation, separate training computer or external training server is required for the Android preparation workflow.
