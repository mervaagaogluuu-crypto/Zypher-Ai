# Zypher AI Core 0.15 — Streaming Learning Prototype

## Goal

Validate that Zypher can inspect approved public videos without storing complete
video files or extracted frame images on the phone, while retaining a small
trainable model and resumable progress.

## Data path

1. Read the Animation2Code dataset tree and its official Hugging Face dataset
   card.
2. Require the repository-level CC BY 4.0 declaration and HTTPS creator
   provenance for each clip. The experimental test-mode license bypass is not
   used by this streaming path.
3. Open each MP4 through `HttpRangeMediaDataSource`, which requests HTTP byte
   ranges and refuses servers that return a full-file HTTP 200 response.
4. Keep at most four 256-KiB blocks in an in-memory LRU (maximum 1 MiB of
   compressed source data). Android's media framework may have additional
   internal decoder buffers; the application does not write the source MP4.
5. Read duration with `MediaMetadataRetriever`. If it reports zero or missing
   duration, probe the video track with a separate `ISO-BMFF `moov`/`mvhd`/`mdhd` parser backed by
   another bounded HTTP-range reader. No complete file is downloaded.
6. Decode up to 12 sampled frames per clip with `MediaMetadataRetriever`.
   Convert each frame to an 8×8 luminance feature vector and recycle the bitmap.
6. Train a small 64-to-64 next-frame luminance predictor using online gradient
   descent.
7. Atomically save model weights/bias and a JSON checkpoint containing clip
   IDs, dataset revision, provenance, counters and training metrics.

## Persistent storage policy

Allowed persistent files:
- `streaming-temporal-model-v001.bin`: model weights, bias, format version,
  training step count and last loss.
- `streaming-checkpoint.json`: completed clip IDs, source/license provenance,
  byte counters and resume metadata.

Not persisted:
- Original MP4 videos.
- Extracted frame images.
- Per-clip feature tensors or latent arrays.

The in-memory HTTP block cache is capped at four 256-KiB blocks. If a source
does not support HTTP 206 range responses, the importer fails closed rather
than downloading the full file.

## Current limitations

- Initial source is Animation2Code (CC BY 4.0), which contains web animations,
  not anime fight footage.
- This prototype trains a deliberately small temporal luminance predictor.
  It proves the streaming and checkpoint lifecycle, but it is not the planned
  diffusion/video model, does not learn semantic concepts, and cannot generate
  videos.
- The Android media framework can maintain its own short-lived internal decode
  buffers. The app controls its own range cache and persistent files, not every
  internal platform allocation.
- Wi-Fi, battery and thermal checks are applied. The service runs as a visible
  foreground service and can be paused/resumed from completed-clip checkpoints.
- The current trainer is a proof-of-concept; no claim of production model
  quality is made.

## Verification

The CI contract test checks the no-full-download path, range enforcement,
bounded application cache, the MediaExtractor duration fallback, frame-to-model
path and weights/checkpoint-only persistence. The Android workflow then compiles the APK. Real codec/network
compatibility still requires testing on the Samsung Galaxy S26 Ultra.
