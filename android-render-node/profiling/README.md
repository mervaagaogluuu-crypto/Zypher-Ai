# ExecuTorch Vulkan profiler

The Android arm64 profiler runner is built from ExecuTorch v1.5.1 with the Vulkan backend and event tracing enabled.

The GitHub Actions workflow installs the LunarG Vulkan SDK 1.4.341.1 on the Linux build host. Its `glslc` compiler is required to compile ExecuTorch's Vulkan shader library; the Android NDK-bundled `glslc` is not compatible with the required shader extension set.

The workflow uploads `executor_runner` as the `zypher-executorch-vulkan-profiler-arm64` artifact when the native build succeeds.
