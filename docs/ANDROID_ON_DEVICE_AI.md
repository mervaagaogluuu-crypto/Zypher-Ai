# Zypher AI — Android Render Node

## Current target

The Android device is a local execution and diagnostics target for Zypher's
own models. The product roadmap is video generation first, image generation
second, then chat. The current app does not generate video.

## Verified device foundation

- Native Android workspace with Studio, Training, Render and Projects pages.
- Device profile, RAM and thermal reporting.
- Native Vulkan compute probe on Adreno hardware.
- ExecuTorch 1.5.1 CPU/Vulkan diagnostic model with ETDump-based delegate
  verification on the target device.
- Persistent local job hand-off and cancellation; jobs remain
  `awaiting_generator` until a real local generator exists.

The Core 0.06 network is a deliberately untrained diagnostic fixture. It is
not the Zypher product model and is retained only for regression checks.

## Current model and data stages

- **Core 0.09:** Zypher-owned 3D latent diffusion architecture and
  from-scratch training scaffold. It has no trained weights.
- **Core 0.10:** licensed source registry, rights gate, dataset retrieval,
  provenance, clip hashing, video metadata inspection and frame extraction.
- **Not yet implemented:** Zypher-owned video autoencoder/latent encoder,
  conditioning encoder, trained checkpoint, decoder, Android model export,
  and end-to-end video generation.

## Android constraints

- The app targets arm64 Android and uses ExecuTorch 1.5.1 with Vulkan.
- Vulkan hardware detection is not by itself proof that a particular model
  runs on the GPU. Keep ETDump delegate evidence for model execution.
- Protect device RAM, battery and thermal limits during sustained work.
- Do not unlock generation based on a manifest or package check alone.
  Require a trained model, reviewed rights, compatible runtime artifacts,
  task-specific preprocessing, inference, decoding and end-to-end output
  validation.

## Data pipeline

See [Core 0.10 Video Data Pipeline](CORE_010_VIDEO_DATA_PIPELINE.md).
