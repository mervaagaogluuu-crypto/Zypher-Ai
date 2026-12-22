# Zypher Render Node for Android

Current development version: **0.6.0** (Core 0.06 validation build).

This is the native Android companion app planned to let Zypher Studio use the phone as a local compute node.

## Runtime foundation

Version 0.5.0 uses the ExecuTorch 1.5.1 Vulkan Android AAR:

- `org.pytorch:executorch-android-vulkan:1.5.1` — Vulkan GPU delegate runtime and core Android bindings.

The device's reported Vulkan capability is a prerequisite, not proof that a model actually runs on the Adreno GPU. The model must be exported/partitioned for Vulkan and the delegate must be available at runtime.

## Version 0.6.0 milestone

- Adds a native Vulkan compute-shader test. It submits a real compute dispatch to the device queue, reads back the storage buffer, and checks the expected values `[3, 5, 7, 9]`.
- The native compute test proves that Vulkan compute work executes on the selected GPU. It does not by itself prove that ExecuTorch delegated its model operators to Vulkan.
- The existing ExecuTorch tensor-add test remains a separate numerical correctness test.

- Native Android dashboard displays SoC, GPU renderer, OpenGL ES, Vulkan feature status, and QNN readiness.
- A button runs the hardware scan directly in the app.
- A second button runs the ExecuTorch tensor-add smoke test.
- The smoke test reads the returned tensor and validates the expected values `[11, 22, 33, 44]`.
- It performs one warm-up and ten measured runs, reporting model-load time, average latency, and median latency.
- A native JNI probe enumerates Vulkan physical devices and checks for a compute-capable queue; it reports device name, vendor/device IDs and API version.
- Native Vulkan device discovery is not proof that ExecuTorch delegated a model operator to the GPU.
- `gpuExecutionConfirmed` deliberately remains false: the current Java result API does not independently prove that the delegated operator executed on the Adreno GPU. Do not treat correct output or timing as GPU proof.

The app still reports `renderingAvailable=false`. This is a diagnostics and inference-validation prototype, not a video renderer.

## Local service

The app starts a small HTTP service bound exclusively to `127.0.0.1:8765` while the app is open.

- `GET /health`: local service health and app version.
- `GET /status`: device model, Android SDK, available/total RAM, battery level/temperature, thermal state, and hardware scan.
- `GET /hardware`: SoC, OpenGL ES renderer/vendor/version, Vulkan feature declarations, and QNN readiness.
- `GET /vulkan-test`: runs the same correctness-checked tensor-add smoke test and returns timing data.
- Browser access is restricted to the Zypher Studio GitHub Pages origin.
- The service is not exposed to the LAN or public internet.

## Build

Open this directory in Android Studio and build the `:app` debug variant. The project requires Android SDK 35, JDK 17, and Gradle 8.11.1.

## Core 0.07 unified thermal soak validation

The Android dashboard provides 5-, 15-, and 30-minute soak-test actions. Each cycle runs the existing CPU-versus-Vulkan tensor-add benchmark at 1K, 100K, and 1M elements and records per-cycle safety and process-memory samples.

Thermal policy:
- Pause new benchmark work at battery temperature >=40.0 °C or Android thermal status MODERATE.
- Resume only after battery temperature <=38.0 °C and Android thermal status is below MODERATE.
- Abort at battery temperature >=42.0 °C, Android thermal status SEVERE or higher, low-memory state, or failure to cool within five minutes.
- The app stops its own workload; it does not and cannot power off the phone.
- Native Vulkan compute is reported separately from ExecuTorch delegate execution. The benchmark does not claim that the Core MLP model itself ran on the GPU.

## Storage and thermal policy

The smoke-test model is copied to app cache only. The future render engine must use bounded temporary storage, delete generated videos after confirmed download, and clean abandoned jobs. RAM/GPU memory use during inference is unavoidable. Long-running jobs will require a foreground service and thermal/battery safeguards.

## Next milestones

1. Validate Core 0.06 numerical correctness, memory footprint and repeated-run latency on the physical phone.
2. Add backend-level ETDump evidence that the Vulkan delegate actually executed on the Adreno GPU.
3. Compare equivalent CPU and Vulkan-partitioned neural-network workloads, including thermal behavior.
4. Investigate Qualcomm QNN only after the GPU path is measurable.
5. Evaluate a compatible, licensed image model that fits practical phone memory limits.
6. Implement bounded local model caching, a render queue, progress reporting, download acknowledgement, and cleanup.

Do not claim GPU/NPU video rendering until a real model has completed a verified on-device inference test.

## Zypher AI Core 0.05

The Core 0.05 milestone extends the deterministic, untrained multilayer perceptron (Linear 8→16, ReLU, Linear 16→4) with five validation vectors. The Android app loads the versioned `zypher_core_mlp_v005.pte` asset, runs inference on the portable CPU backend, validates each output against generated reference values, and reports model-load time plus min/average/median/p90/max latency.

- Dashboard action: **ZYPHER AI CORE 0.05: INFERENZTEST**
- Local endpoint: `GET /core-inference`
- Model input shape: `[1, 8]`; output shape: `[1, 4]`
- This is a runtime, numerical-validation, and latency-distribution milestone, not a trained or generative model.
- Vulkan acceleration for neural-network operators remains a separate future profiling task.

## Continuous integration

GitHub Actions builds a debug APK on changes to this directory and publishes it as the `zypher-render-node-debug` workflow artifact.


## Vulkan runtime profiling experiment

A separate GitHub Actions workflow, `.github/workflows/android-vulkan-profiler.yml`, builds the matching ExecuTorch 1.5.1 Android arm64 `executor_runner` with Vulkan enabled, `EXECUTORCH_ENABLE_EVENT_TRACER=ON`, and `EXECUTORCH_BUILD_DEVTOOLS=ON` for ETDump support. Its artifact is a diagnostic command-line runner, not an APK and not a video renderer.

The intended next validation is to run the same Vulkan-partitioned smoke-test model through this runner with an ETDump output path, then inspect the ETDump for a real `DELEGATE_CALL` event and delegate timing. A delegate event is evidence that ExecuTorch entered the delegate; it must still be interpreted together with Vulkan backend logs/device evidence before claiming GPU execution. The standard Java `Module.forward()` latency alone is not sufficient.

The profiling runner is a temporary engineering diagnostic. It is not yet integrated into the Android app. The workflow may require build-system adjustments as ExecuTorch source dependencies and Android toolchains evolve.


## Zypher AI Core 0.06

Core 0.06 adds a scaled deterministic MLP for on-device CPU capacity measurements:

- Architecture: Linear(8,512) -> ReLU -> Linear(512,512) -> ReLU -> Linear(512,256) -> ReLU -> Linear(256,64) -> ReLU -> Linear(64,16).
- 416,080 deterministic, untrained parameters.
- Five fixed input/reference-output vectors.
- Three warmups and forty measured inferences per vector (200 measured inferences total).
- Reports model load time, model file size, process PSS before/after load, latency distribution and numerical error.
- Uses the existing 42 °C battery / Android SEVERE thermal safety abort.
- Local endpoint: `GET /core-006-inference`.

This is a larger CPU inference and memory/latency scaling test. It is not a trained model, image generator, video generator, or proof of GPU delegate execution. Vulkan/ExecuTorch delegate profiling remains a separate validation task.
