# Zypher AI

Zypher AI is being developed as an independent, video-first AI workspace. The
long-term product target is an own video model, followed by image generation
and chat. External model weights are not silently substituted for Zypher's
own model.

## Current Android build

- App: **1.6.8** · versionCode **50**
- Core: **0.10 — Video Data Pipeline**
- Target: Android arm64, including Samsung Galaxy S26 Ultra class hardware.
- Verified device-side foundation: native Vulkan compute and the separate
  ExecuTorch CPU/Vulkan diagnostic model.
- Video generation is **not yet available**. The own Core 0.09 diffusion
  architecture remains untrained and has no integrated video encoder/decoder
  or Android inference path.

## Core 0.10

The Android Training page now has one focused video-data pipeline view. The
pipeline registry and preparation tool provide:

- reviewed source records and commercial AI-training license gates;
- Hugging Face dataset retrieval;
- creator/source attribution and per-clip provenance;
- SHA-256 deduplication;
- video metadata inspection with ffprobe;
- normalized frame extraction with FFmpeg.

The initial enabled source is Animation2Code (CC BY 4.0), which contains web
animations, not anime fight footage. Anime sources with non-commercial-only
terms or unclear underlying rights are blocked. The final anime-focused
training corpus still requires a source with explicit commercial AI-training
rights.

See [Core 0.10 pipeline documentation](android-render-node/docs/CORE_010_VIDEO_DATA_PIPELINE.md).

## Run the Android project

GitHub Actions builds the arm64 debug APK:

[Open the latest Android build](https://github.com/mervaagaogluuu-crypto/Zypher-Ai/actions)

## Run the data pipeline

Install Python dependencies and FFmpeg:

```bash
python -m pip install huggingface_hub
python android-render-node/tools/prepare_zypher_video_data.py --source animation2code --split train
```

Core 0.10 produces provenance-tracked frame sequences. It does not yet create
latent tensors, train a useful diffusion model, or generate videos. Zypher-owned
video and conditioning encoders are still required.
