# Zypher AI Android App

**App version:** 1.5.0 · **Version code:** 40  
**Core:** 0.06 · **ABI:** arm64-v8a  
**Runtime:** ExecuTorch 1.5.1 with Vulkan backend and ETDump profiling.

## Native application direction

This Android project is evolving from a focused Render Node diagnostics app into the native Zypher AI workspace. The launcher activity remains a native Android Activity and uses native Android views; it does not embed the Studio website or a WebView.

The first native workspace shell introduces four destinations:

- **Studio:** native project prompt surface and product entry point. Generation is intentionally disabled until a real authenticated, cost-safe generator job pipeline is connected.
- **Training:** current Core 0.06 capability and the planned training workflow. The current 1,008,592-parameter validation network is untrained.
- **Render:** existing device/Vulkan preflight, CPU/Vulkan inference, five-minute soak, progress, cancellation and ETDump export controls.
- **Projects:** native destination reserved for generated artifacts and project persistence.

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
