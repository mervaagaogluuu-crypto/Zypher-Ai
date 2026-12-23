# Zypher AI Android Render Node

**Build target:** Zypher AI 1.2.1 · VersionCode 24  
**Core:** 0.06  
**ABI:** arm64-v8a  
**Runtime:** ExecuTorch 1.5.1, Vulkan backend, Android ETDump profiling enabled.

## Purpose

This is the Android-only diagnostics and inference-validation app for the Zypher Render Node. It is not yet a video renderer or a trained/generative AI model.

## Included functionality

- Device and SoC discovery, GPU renderer information, Vulkan capability and compute-queue inspection.
- Native Vulkan compute-shader proof with GPU dispatch and output readback.
- Core 0.06 CPU reference versus Vulkan-partitioned model comparison using five shared validation vectors.
- Three warmups and twenty measured inferences per vector and backend.
- Numerical accuracy, latency, load-time and speedup reporting.
- ExecuTorch method backend metadata and runtime log capture.
- ETDump generation from the Vulkan model after inference, with in-app Android share-sheet export.
- Foreground service, persistent progress notification, elapsed time / estimated remaining time, stop action and thermal safety abort.
- Localhost-only Render Node health, status, hardware and native Vulkan compute endpoints.

## GPU proof policy

Native Vulkan compute proves that the Adreno GPU can execute a Vulkan compute shader. It does not prove that the Core 0.06 model uses ExecuTorch's Vulkan delegate.

The app records backend metadata and ETDump. The ETDump must be inspected for actual delegate events (including `DELEGATE_CALL`) and correlated with Vulkan backend/runtime logs before GPU model execution is marked confirmed. Until then `gpuDelegateExecutionConfirmed` remains false.

## Build

The APK workflow runs once per branch push (plus manual dispatch), avoiding duplicate push/PR builds.

GitHub Actions exports only the Core 0.06 CPU and Vulkan model assets, builds a matching ExecuTorch 1.5.1 Android AAR with `EXECUTORCH_BUILD_VULKAN=ON` and `EXECUTORCH_ANDROID_PROFILING=ON`, then builds and uploads the debug APK.

The app uses the profiling-enabled AAR produced during CI. The ordinary Maven AAR is not substituted in the release build because its profiling configuration is not guaranteed.

## Device workflow

1. Install the debug APK on the arm64 Android device.
2. Run **GERÄT & VULKAN PRÜFEN** and verify the native compute result.
3. Run **CPU-/VULKAN-VERGLEICH STARTEN**.
4. Copy the JSON result and share **ETDUMP-PROFILING TEILEN** from the app.
5. Inspect the ETDump and runtime logs. Do not infer GPU execution from timing or numerical agreement alone.

No PC, ADB, USB debugging or external command-line runner is required for the on-device profiling flow.

## Scope discipline

Only the Core 0.06 CPU/Vulkan assets and the native Vulkan shader are packaged. Core 0.05 models, legacy soak-test actions and synthetic tensor-add benchmarks are not part of this APK. QNN is not linked or advertised as acceleration-ready. Video rendering remains explicitly unavailable until a real render pipeline is implemented and validated.

## Safety and project priorities

- Quality target: Maximum.
- Development priority: Balanced.
- User-started tests run with visible foreground progress and a stop action.
- Stop at battery temperature >= 42.0 °C or Android thermal status SEVERE and above.
- Evaluate temperature performance only when charging conditions are controlled.
- Never claim GPU/NPU model execution without independent backend evidence.
