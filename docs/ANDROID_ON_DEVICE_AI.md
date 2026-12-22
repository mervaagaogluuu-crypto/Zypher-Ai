# Zypher Studio – On-device AI on Android

## Goal

Use the Android phone as a local render node. Zypher Studio remains the user-facing interface; the phone performs inference locally. The first target is a measurable on-device inference, not a promise of full-resolution video generation.

## Runtime strategy

Use ExecuTorch as the first runtime candidate:

- Android integration is available as an AAR from Maven Central.
- Its Android backends include XNNPACK (CPU), Vulkan (GPU), and Qualcomm AI Engine (QNN/NPU).
- The Qualcomm backend uses Qualcomm AI Engine Direct (QNN); model export/lowering and runtime libraries must be compatible.
- Start with a tiny supported model and verify device execution before attempting a video diffusion model.

Official references:
- https://docs.pytorch.org/executorch/stable/using-executorch-android.html
- https://docs.pytorch.org/executorch/stable/backends-qualcomm.html
- https://docs.pytorch.org/executorch/stable/android-backends.html
- https://docs.qualcomm.com/bundle/publicresource/topics/80-63442-10/general_overview.html

## Render-node stages

1. **Diagnostics:** device model, Android version, RAM availability, battery and thermal state.
2. **Runtime smoke test:** load a small ExecuTorch model and run a known input/output test.
3. **Accelerator validation:** compare CPU/XNNPACK, Vulkan GPU and Qualcomm QNN/HTP where the device and model support them.
4. **Video feasibility:** evaluate a compatible, licensed and quantized video model. Do not assume a desktop model can be moved to Android unchanged.
5. **Job bridge:** accept a render request from Zypher Studio, queue it locally, return progress, stream or temporarily stage the MP4, and acknowledge download.
6. **Cleanup:** delete job outputs after confirmed download; expire abandoned outputs; clear temporary model files after the render session if memory allows.

## Storage and memory policy

- No permanent video library on the phone.
- Output files live in a bounded app-cache/temp area only while being delivered.
- Delete output after a confirmed download; also delete abandoned outputs after a short expiry and on next startup after a crash.
- Temporary model weights may still require disk space if the runtime cannot stream them directly. Prefer memory-mapped/streamed or bounded cache approaches, and remove cached weights when the user stops the render node.
- GPU/NPU working memory and RAM are required during inference. "No storage use at all" is not technically realistic; "no persistent user video storage" is the enforceable goal.

## Operational constraints

- The first prototype only runs while the app is open. A later foreground service with a visible Android notification is required for reliable long-running jobs.
- Android thermal management may throttle or stop sustained workloads. The node must pause or reject new jobs when the device is too hot, low on battery, or critically low on RAM.
- The local HTTP bridge must bind to loopback only, validate the Zypher Studio origin, and never expose the phone's render port to the public internet.
- A single phone is a single-worker queue, not a scalable multi-user GPU cluster.

## Current implementation status

- Android project scaffold exists under `android-render-node/`.
- Version 0.1.0 provides local-only health/status diagnostics.
- No model is bundled, downloaded, or executed yet.
- No GPU/NPU inference or video rendering is claimed until a real on-device model test passes.
