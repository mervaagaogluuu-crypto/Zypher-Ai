# Zypher Render Node 0.9.0 benchmark

The Android app includes a CPU-versus-Vulkan tensor-add benchmark at 1,000, 100,000, and 1,000,000 float32 elements.

For each tensor size, the exporter generates a portable ExecuTorch CPU model and a Vulkan-partitioned model. The app runs three warmups and ten measured inferences per backend, validates the full output tensor, and reports average and median latency.

This is a synthetic elementwise-add microbenchmark. It is not an end-to-end AI or video-rendering benchmark. Vulkan delegate execution should be independently confirmed with ETDump profiling on the device.
