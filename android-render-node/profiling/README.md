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

## Run the Vulkan profiler on an Android arm64 device

The workflow artifact contains an Android arm64 `executor_runner` and the
Vulkan-lowered Core 0.06 `.pte` file. The runner is a command-line ELF
binary, not an APK. With Android platform-tools installed and USB debugging
enabled, transfer and run it from a host computer:

```bash
adb push executor_runner /data/local/tmp/executor_runner
adb push zypher_core_mlp_v006_vulkan.pte /data/local/tmp/zypher_core_mlp_v006_vulkan.pte
adb push zypher_core_mlp_v006_input.bin /data/local/tmp/zypher_core_mlp_v006_input.bin
adb shell chmod 755 /data/local/tmp/executor_runner
adb shell 'cd /data/local/tmp && ./executor_runner --model_path=zypher_core_mlp_v006_vulkan.pte --inputs=zypher_core_mlp_v006_input.bin --etdump_path=zypher_core_mlp_v006_vulkan.etdump --num_executions=20 --print_output=none'
adb pull /data/local/tmp/zypher_core_mlp_v006_vulkan.etdump .
```

The workflow also packages a raw float32 input tensor matching the first
reference vector. The ETDump file is the runtime trace to inspect. A successful model load or
ETDump creation alone does not prove Vulkan dispatch: inspect the trace and
runtime logs for Vulkan delegate initialization and delegated operator events.
If the Vulkan partitioner reports no supported subgraphs, the model has no
Vulkan delegation and the CPU fallback must be treated as the actual result.
