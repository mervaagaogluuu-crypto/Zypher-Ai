# Zypher Studio – On-device AI on Android

## Goal

Use the Android phone as a local render node. Zypher Studio remains the user-facing interface; the phone performs inference locally. The first target is a measurable on-device inference, not a promise of full-resolution video generation.

## Runtime strategy

ExecuTorch is the first runtime candidate. The Android Vulkan AAR is integrated at version 1.5.1. A compatible model must be exported/partitioned for Vulkan and the matching runtime must be packaged.

Official references:
- https://docs.pytorch.org/executorch/stable/using-executorch-android.html
- https://docs.pytorch.org/executorch/stable/android-vulkan.html
- https://docs.pytorch.org/executorch/stable/backends-qualcomm.html

## Render-node stages

1. **Diagnostics:** device model, Android version, RAM availability, battery and thermal state.
2. **Runtime smoke test:** load a small ExecuTorch model and run a known input/output test.
3. **Accelerator validation:** compare CPU/XNNPACK, Vulkan GPU and Qualcomm QNN/HTP where the device and model support them.
4. **Video feasibility:** evaluate a compatible, licensed and quantized video model. Do not assume a desktop model can be moved to Android unchanged.
5. **Job bridge:** accept a render request from Zypher Studio, queue it locally, return progress, stage the MP4 temporarily, and acknowledge download.
6. **Cleanup:** delete job outputs after confirmed download; expire abandoned outputs; clear temporary model files after the render session if memory allows.

## Current implementation status: 0.4.1

- Native Android dashboard displays hardware and Vulkan capability data.
- Local HTTP service is bound only to `127.0.0.1:8765`.
- `/vulkan-test` loads a Vulkan-partitioned tensor-add model, reads the returned tensor, validates `[11, 22, 33, 44]`, and reports warm-up plus repeated-run timing.
- The app includes the ExecuTorch Vulkan AAR 1.5.1.
- `gpuExecutionConfirmed` remains false until backend-level evidence confirms that the Adreno GPU executed the delegated operator. A correct result alone is not enough.
- QNN runtime is not yet integrated.
- No video rendering is implemented; `renderingAvailable=false`.

## Storage and operational constraints

- No permanent video library on the phone.
- Output files live in a bounded app-cache/temp area only while being delivered.
- Delete output after a confirmed download; expire abandoned outputs and clean up after crashes.
- Temporary model weights may require disk space if they cannot be streamed. Prefer bounded cache and remove weights when the node stops.
- GPU/NPU working memory and RAM are required during inference.
- The first prototype runs only while the app is open. A foreground service with a visible notification is required for reliable long-running jobs.
- Android thermal management may throttle or stop sustained workloads. Pause or reject jobs when the phone is too hot, low on battery, or critically low on RAM.
- The local HTTP bridge must remain loopback-only and validate the Zypher Studio origin.

Do not claim GPU/NPU video rendering until a real model has completed a verified on-device inference test.
