# Zypher AI Android App

**App version:** 1.9.11 · **Version code:** 64  
**Core:** 0.15 bounded streaming learning prototype · **ABI:** arm64-v8a  
**Runtime:** ExecuTorch 1.5.1 with Vulkan backend and ETDump profiling.

## Native application direction

This Android project is evolving from a focused Render Node diagnostics app into the native Zypher AI workspace. The launcher activity remains a native Android Activity and uses native Android views; it does not embed the Studio website or a WebView.

The first native workspace shell introduces four destinations:

- **Studio:** native project prompt surface and product entry point. Generation is intentionally disabled until a real authenticated, cost-safe generator job pipeline is connected.
- **Training:** Core 0.15 streams licensed video clips through a bounded HTTP-range cache, learns with a compact on-device temporal predictor, and persists only model weights, training progress and provenance.
- **Render:** existing device/Vulkan preflight, CPU/Vulkan inference, five-minute soak, progress, cancellation and ETDump export controls.
- **Projects:** native destination reserved for generated artifacts and project persistence.

## Core 0.07: adaptive runtime foundation

- Adds an on-device capability preflight for Android version, supported ABIs, CPU core count, total/available RAM, low-memory state and thermal status.
- Selects Vulkan only when Vulkan hardware support and the matching Vulkan model artifact are both present. Otherwise it selects the CPU artifact when available.
- Blocks backend execution under low-memory or severe thermal conditions.
- Explicitly labels the current Core 0.06 MLP as an untrained validation model. It is not a generative model and cannot unlock Studio generation.
- Checks for a future video-model manifest and weights; video generation remains blocked until a trained, licensed and runtime-verified model package plus the generation pipeline are supplied.
- This milestone is a capability/selection preflight, not a claim that inference or video generation is now connected to Studio jobs.

## Studio Core 1.6.2: hardened local job lifecycle

- Studio can save a prompt as a durable local draft.
- The on-device Render Node reads the same persisted job store and exposes a read-only `GET /jobs` status endpoint on loopback.
- Projects and Render show saved job summaries and the explicit `awaiting_generator` state.
- Jobs are capped at 50 entries; prompt length is capped at 4,000 characters. Status transitions use synchronous SharedPreferences commits before success is reported.\n- Bulk enqueue affects only untouched saved drafts. Failed or cancelled jobs require an explicit per-job retry action; retry count and timestamp are retained.
- This is a local hand-off and persistence layer only. It does not execute inference, contact a remote service, or generate video. The Generate action remains unavailable until an authenticated, quota-aware generator pipeline is implemented.

## Current verified engine capability

Core 0.06 CPU and Vulkan model inference has been confirmed on the Samsung Galaxy S26 Ultra class device through ETDump delegate events. The 1.4.0 5-minute soak completed 18,015/18,015 inferences with zero failures. These tests validate inference, not video generation or model training.

## Product architecture and next milestones

1. Native workspace shell (this change).
2. Native project and prompt state model.
3. Secure generator-job API client and job lifecycle.
4. Native progress, cancellation, preview, download and local artifact library.
5. Training data pipeline, trainer, checkpoints and model export.
6. Connect trained models to the Android Render Node.

No paid provider fallback is permitted. Provider quotas, credentials, licenses and user data handling must be validated before enabling a generator. Do not claim video generation or training is available until the end-to-end pipeline is implemented and tested.

## Build

GitHub Actions builds the arm64 Android APK. Device testing and profiling remain possible without a PC, ADB or USB debugging.


## Core 0.08: generator model package foundation

- Adds a generic local ExecuTorch generator-package preflight for image or video tasks.
- Requires a trained model declaration, an explicitly reviewed license record, a matching ExecuTorch runtime version, at least one backend artifact and SHA-256 verification before a package can be considered structurally valid.
- Chooses Vulkan only when the device supports it and a verified Vulkan artifact is present; otherwise it may choose a verified CPU artifact.
- Applies package-declared minimum available RAM plus the existing low-memory and severe-thermal guards.
- Reports package validation separately from generation readiness. A structurally valid package is not treated as a working generator until task-specific preprocessing, inference, decoding and end-to-end output validation are implemented.
- No model weights are bundled in this milestone. No generation button is unlocked and no paid provider fallback is introduced.
- Corrects all remaining Core 0.06 soak report version labels to use the installed BuildConfig.VERSION_NAME.

See docs/GENERATOR_MODEL_PACKAGE.md for the package contract.


## Core 0.10: historical video-first data pipeline

- Replaces the old Core 0.06/0.07/0.08/0.09 milestone cards with one focused video-data workspace.
- Adds a reviewed source registry, commercial AI-training license gates, Hugging Face dataset retrieval, per-clip provenance, SHA-256 deduplication, ffprobe metadata inspection, and FFmpeg frame extraction.
- Animation2Code (CC BY 4.0) is the initial enabled source for temporal web-animation pipeline validation. It is not anime footage.
- Anime candidates with non-commercial-only terms or uncleared third-party footage rights are explicitly blocked.
- The Core 0.06 CPU/Vulkan model remains only as an internal Render-page regression diagnostic; it is not presented as the product model or used for video generation.
- Core 0.07 runtime/package preflight classes are removed from the app because the single Core 0.10 pipeline UI supersedes those milestone cards.

Run the data pipeline from the repository root after installing FFmpeg and `huggingface_hub`:

```bash
python -m pip install huggingface_hub
python android-render-node/tools/prepare_zypher_video_data.py --source animation2code --split train
```

Core 0.10 produces provenance-tracked frame sequences, not latent tensors or a trained video model. A Zypher-owned video encoder and conditioning encoder are still required before real diffusion training.


## Core 0.15: bounded streaming learning prototype

- Reads approved public MP4 clips through HTTP byte ranges using Android `MediaDataSource`; sources without HTTP 206 range support are rejected rather than downloaded in full.
- Keeps at most four 256-KB network blocks in an in-memory LRU cache (maximum 1 MiB of compressed source data).
- Uses Android `MediaMetadataRetriever` to inspect sampled frames directly from the stream. If container duration metadata is missing, a bounded ISO-BMFF parser locates `moov` even after `mdat` and reads `mvhd`/`mdhd` timing fields through HTTP byte ranges without downloading or persisting the MP4. Decoded bitmaps are reduced to 8×8 luminance features and recycled immediately.
- Trains a small self-supervised 64-to-64 temporal luminance predictor on-device using consecutive frames.
- Persists only the compact model weights/bias, training-step count, resumable clip checkpoint and source/license provenance. It does not persist original videos, extracted frames or per-clip tensors.
- The initial enabled source remains Animation2Code (CC BY 4.0), subject to dataset-card license and creator-provenance checks. This is a pipeline/learning proof of concept, not a trained diffusion model or video generator.
- Uses Wi-Fi, battery and thermal guards; requires only 64 MB free storage for the run.

See `docs/CORE_015_STREAMING_LEARNING.md` for the prototype contract and limitations.
