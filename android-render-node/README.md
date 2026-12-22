# Zypher Render Node for Android

This is the native Android companion app planned to let Zypher Studio use the phone as a local compute node.

## Runtime foundation

The app now includes the official ExecuTorch Android runtime 1.0.0 (arm64-v8a) as its first on-device inference foundation. This dependency alone does not mean a model is loaded or accelerated by the phone GPU/NPU: a compatible exported model and backend-specific runtime are still required. The current generic Android package provides the XNNPACK CPU path; Vulkan GPU and Qualcomm QNN/HTP acceleration are separate integration steps.

## Current milestone: device diagnostics only

Version 0.2.0 starts a small HTTP service bound exclusively to `127.0.0.1:8765` while the app is open.

- `GET /health`: local service health.
- `GET /status`: device model, Android SDK, available/total RAM, battery level/temperature, Android thermal status and the nested hardware scan.\n- `GET /hardware`: SoC identification, OpenGL ES renderer/vendor/version, Vulkan feature declarations and a clear QNN readiness flag.
- Browser access is restricted to the Zypher Studio GitHub Pages origin.
- The service is not exposed to the LAN or public internet.
- No model weights or generated videos are downloaded or stored.
- No video generation is implemented yet.

## Build

Open this directory in Android Studio and build the `:app` debug variant. The project requires Android SDK 35, JDK 17, and AndroidX (`android.useAndroidX=true` is set in `gradle.properties`).

## Storage policy

The render engine must use bounded app-cache/temp storage only. A model may need to be downloaded temporarily if it cannot be streamed; it must never be treated as permanent user data. Generated MP4 files must be deleted after a confirmed download, with an expiry cleanup for abandoned jobs. RAM/GPU memory use during inference is unavoidable.

## Next milestones

1. Verify device diagnostics and browser-to-localhost connectivity.
2. Benchmark GPU/NPU delegate support on the actual device.
3. Select a model whose license permits this use and whose quantized weights fit practical memory limits.
4. Implement a bounded temporary model cache and inference runner.
5. Add job queue, download acknowledgement, expiry and crash cleanup.

Do not claim GPU/NPU video rendering until a real model has completed an on-device inference test.

## Continuous integration

GitHub Actions builds a debug APK on changes to this directory and publishes it as the `zypher-render-node-debug` workflow artifact. The APK is a diagnostics-only prototype; it does not yet execute video models.
