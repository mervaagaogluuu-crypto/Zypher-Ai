# Zypher AI 1.34.0 · Next-update implementation scope

## Delivery rule

This is the single bundled scope for the next update, stacked on PR #29 through PR #30. It is not a declaration that implementation, CI, device validation, or APK delivery is already complete. Every workstream below needs code, automated contracts, and explicit evidence. Do not mark a workstream complete from documentation alone.

All compute, training, inference, video processing, and checkpoint handling must remain on the Samsung Android device. GitHub Actions may compile and test the APK, but must not become a remote training/inference service. No PC, Python runtime, or external GPU service may be required by the installed app.

## Workstream 1 — Preserve the verified GPU milestone

- Archive the user's actual Zypher AI 1.32.0 Core 0.06 CPU/Vulkan report as an immutable evidence fixture and human-readable report.
- Preserve the exact model metadata, device/build identity, ETDump event counts, kernel-dispatch counts, numerical error, CPU/Vulkan latency, and measured speedup.
- Include the report hash and provenance in the app's diagnostic/evidence catalog.
- Keep the scope explicit: this proves Vulkan delegate execution for the separate, untrained Core 0.06 diagnostic model only. It does not prove GPU execution for the trained primary checkpoint or a video generator.
- Add a regression contract that prevents the archived evidence from being overwritten or relabelled as evidence for another model.

## Workstream 2 — Export and assess the actual trained primary checkpoint

- Identify the actual primary checkpoint and its architecture from the app's current persisted model state; do not substitute the Core 0.06 diagnostic model or the separate 007–105 experiment checkpoint.
- Preserve the source checkpoint and SHA-256 before any conversion.
- Implement a deterministic export path to the supported ExecuTorch format only if the architecture/operators are genuinely supported.
- Record unsupported operators, dynamic-shape constraints, quantization requirements, tensor layouts, memory estimates, and export failures in a structured diagnostic.
- Keep export and conversion on-device where feasible; build-time tooling may generate runtime assets only when they are reproducible and do not require user data or remote training.
- If the current learner cannot be exported faithfully, report the exact blocker and design a compatible model/runtime migration without overwriting the original checkpoint.
- The current primary checkpoint is the Kotlin 64×64 temporal luminance predictor stored in a custom binary format. Until a numerically equivalent ExecuTorch PTE exporter exists, its PTE status must remain NOT PRESENT and its Vulkan delegate status NOT CONFIRMED. The separate Core 0.06 diagnostic-model proof is not evidence for this checkpoint.

## Workstream 3 — Prove or disprove Vulkan execution for the trained model

- Load the exported representation on CPU and Vulkan on the actual device.
- Run identical deterministic inputs and compare outputs with predeclared absolute/relative tolerances.
- Collect ETDump evidence for delegate calls, Vulkan graph execution, backend execute events, and kernel dispatches; require counts to match the expected invocation sequence.
- Report load time, warm-up, median/mean latency, peak memory, numerical error, thermal state, and backend per operation.
- Report GPU confirmation only when runtime traces independently prove execution. A Vulkan partition in metadata alone is insufficient.
- If full or partial delegation occurs, identify exactly which operations ran on GPU versus CPU fallback. Never label partial delegation as full-model GPU execution.
- Preserve CPU fallback and checkpoint rollback if Vulkan is unsupported or numerically invalid.

## Workstream 4 — Fix compatibility and stability blockers

- Fix all discovered export, delegate, runtime, serialization, checkpoint restore, and numerical parity defects before producing the release APK.
- Add focused regression tests for each fixed defect and retain existing CI coverage; do not rerun already-passing long soak tests without a code or environment reason.
- Verify atomic save/reload, identical source hash, no checkpoint corruption, and safe fallback after failed export or Vulkan initialization.
- Add thermal, battery, memory-pressure, cancellation, and process-death safeguards appropriate to the phone.
- Do not silently downgrade requested backends or model capabilities; expose CPU fallback and partial results honestly.
- Preserve all historical experiment reports and checkpoints 001–105.

## Workstream 5 — First executable video-generation prototype

- Keep the 64→64 next-frame learner separate; it is not a video generator and must never be presented as one.
- Ship a first end-to-end on-device MP4 render path in the Projects page. The first bounded proof clip is 4 seconds, 320×180, 12 FPS, encoded as H.264 with Android MediaCodec/MediaMuxer.
- Accept a text prompt and use it to seed an original procedural motion-graphics scene. Render frames locally, encode them on-device, save the MP4 in app-owned Movies storage, show progress, persist the latest output path, and allow sharing through FileProvider.
- Label this honestly as a procedural render prototype, not neural text-to-video. It proves prompt-to-frame-to-MP4 execution and the device render/export path only; it does not prove semantic prompt understanding, trained diffusion, or generative-model quality.
- Separately design and implement the learned video-model path: Zypher-owned frame/video encoder, temporal representation, prompt-conditioning encoder, motion model, decoder, and Android inference/export.
- The diffusion model and encoder definitions currently in tools are untrained research code; they are not yet a packaged Android generator. Do not silently use synthetic random weights or claim model inference.
- Prioritize temporal consistency, stable original character identity, motion continuity, camera controls, scene composition, and bounded memory/thermal use in the learned-model roadmap.
- Use the user's selected 45.333-second 1280×720/24-fps action clip only as a high-level reference for visual energy, action rhythm, camera movement, and effects. Generate original characters, choreography, staging, and shot design; do not reproduce protected characters or exact frames.
- The first executable milestone is the short procedural proof clip. A later learned-model milestone must pass holdout, prompt-adherence, temporal-consistency, device-runtime, and export tests before it is called AI video generation.

## Experiments 106–115 integration

- Implement the on-device runner described in CORE_040_EXPERIMENTS_106_115.md; the specification alone is not sufficient.
- Keep the 10× initial workload target and 1.5× stage-to-stage progression. Experiment 115 is 384.43× Experiment 105's reference workload, not 38.44×.
- Keep experiments isolated from the primary production checkpoint and from the 007–105 checkpoint. Use independent train/holdout seeds, atomic per-stage checkpoints, SHA-256 reload checks, per-factor metrics, and PASS/FAIL/PARTIAL results.
- Add explicit user start/stop, progress, resume, thermal/battery/memory safeguards. Do not include these experiments in the default nightly 00:00–06:00 run.
- Before a stage uses capabilities absent from the current learner, implement and validate the needed architecture first. Unsupported stages must be marked BLOCKED/PARTIAL, never simulated as successful.
- Archive completed runner code from the public APK only after reports and regression evidence are safely retained; never delete existing 001–105 data.

## Release acceptance

The next update is not ready for APK release until:
1. All five workstreams have an implementation status and linked evidence.
2. Experiments 106–115 runner and CI contracts are implemented; no unsupported PASS claims.
3. Existing app compatibility and checkpoint integrity tests pass.
4. Android APK build, package identity, signing, and artifact integrity are verified.
5. The final APK is installed and exercised on the Samsung Galaxy S26 Ultra for the applicable CPU/Vulkan and on-device workflow checks.

The PR may remain draft while implementation or device evidence is pending. No APK link, build number, or GPU claim may be published without verifying the exact artifact/report.
