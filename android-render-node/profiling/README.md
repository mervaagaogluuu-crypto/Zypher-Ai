# ExecuTorch Vulkan profiler

The Android arm64 profiler runner is built from ExecuTorch v1.5.1 with the Vulkan backend and event tracing enabled.

The GitHub Actions workflow installs the LunarG Vulkan SDK 1.4.341.1 on the Linux build host. Its `glslc` compiler is required to compile ExecuTorch's Vulkan shader library; the Android NDK-bundled `glslc` is not compatible with the required shader extension set.

The workflow uploads `executor_runner` as the `zypher-executorch-vulkan-profiler-arm64` artifact when the native build succeeds.

## Core 0.06 Vulkan delegate validation

The profiler workflow also exports the deterministic Core 0.06 MLP through
`VulkanPartitioner` and packages the resulting `.pte` plus reference vectors
alongside the Android arm64 `executor_runner`.

On-device execution and the ETDump trace are still required to prove that the
model actually dispatched work to Vulkan. A successful export/build alone is
not evidence of runtime GPU execution; unsupported partitions may fall back to
the portable CPU kernels.
