# Zypher Render Node for Android

This is the native Android companion app planned to let Zypher Studio use the phone as a local compute node.

## Runtime foundation

Version 0.4.0 upgrades the ExecuTorch Android runtime and adds the official Vulkan Android AAR, both pinned to 1.5.1:

- `org.pytorch:executorch-android:1.5.1` — core runtime and XNNPACK CPU fallback.
- `org.pytorch:executorch-android-vulkan:1.5.1` — Vulkan GPU delegate runtime.

The versions are deliberately matched. The device's Vulkan 1.4 capability exceeds ExecuTorch Vulkan's documented Vulkan 1.1 target requirement, but this alone does not prove that a model can execute on the Adreno GPU.

**Important:** Adding the AAR packages is only the native runtime integration step. It does not convert an ordinary model into a Vulkan-delegated model, load a model, prove that the delegate initialized, or activate video rendering. A compatible model must be exported/partitioned for Vulkan, loaded, and successfully benchmarked on the actual device. The current app still reports `renderingAvailable=false`.

## Current milestone: Vulkan smoke test integrated, device validation pending

Version 0.4.0 adds a tiny tensor-add model exported with `VulkanPartitioner`, plus `GET /vulkan-test`. The endpoint loads the bundled `.pte` model from app assets into temporary app cache, executes one inference, compares the output with `[11, 22, 33, 44]`, and reports elapsed time. The model and runtime are built from the same ExecuTorch 1.5.1 release. Device-side success is still pending until this APK is installed and the endpoint is run on physical hardware.

The Qualcomm QNN/NPU runtime remains a separate future integration. Qualcomm platform detection does not prove QNN availability.

## Local service

The app starts a small HTTP service bound exclusively to `127.0.0.1:8765` while the app is open.

- `GET /health`: local service health.
- `GET /status`: device model, Android SDK, available/total RAM, battery level/temperature, Android thermal status and the nested hardware scan.
- `GET /hardware`: SoC identification, OpenGL ES renderer/vendor/version, Vulkan feature declarations and a clear QNN readiness flag.
- `GET /vulkan-test`: executes the bundled Vulkan-partitioned ExecuTorch tensor-add smoke test and returns correctness plus inference timing.
- Browser access is restricted to the Zypher Studio GitHub Pages origin.
- The service is not exposed to the LAN or public internet.
- No model weights or generated videos are downloaded or stored.
- No video generation is implemented yet.

## Build

Open this directory in Android Studio and build the `:app` debug variant. The project requires Android SDK 35, JDK 17, and AndroidX (`android.useAndroidX=true` is set in `gradle.properties`).

## Storage policy

The render engine must use bounded app-cache/temp storage only. A model may need to be downloaded temporarily if it cannot be streamed; it must never be treated as permanent user data. Generated MP4 files must be deleted after a confirmed download, with an expiry cleanup for abandoned jobs. RAM/GPU memory use during inference is unavoidable.

## Next milestones

1. Build and install the Vulkan smoke-test APK.
2. Run `/vulkan-test` on the Adreno device and inspect delegate initialization, correctness and timing.
3. Add a CPU baseline and repeated-run/thermal measurements.
4. Investigate QNN only after the GPU path is measurable.
5. Select a video model whose license permits this use and whose quantized weights fit practical memory limits.
6. Implement a bounded temporary model cache, inference runner, job queue, download acknowledgement, expiry and crash cleanup.

Do not claim GPU/NPU video rendering until a real model has completed an on-device inference test.

## Continuous integration

GitHub Actions builds a debug APK on changes to this directory and publishes it as the `zypher-render-node-debug` workflow artifact. Version 0.4.0 includes a Vulkan-partitioned smoke-test model and endpoint. It remains a GPU validation prototype, not a video renderer.


## Device test procedure (0.4.0)

Build validation is triggered from the `main` branch after this milestone update.

With the app open on the phone, visit `http://127.0.0.1:8765/vulkan-test` in the device browser. A successful response must show `modelLoaded: true`, `inferencePassed: true`, `resultCorrect: true`, and output `[11, 22, 33, 44]`. The reported time is the model forward-pass time, not app startup or model-load time. A successful smoke test validates this small delegated operator only; it does not mean video generation is available.
