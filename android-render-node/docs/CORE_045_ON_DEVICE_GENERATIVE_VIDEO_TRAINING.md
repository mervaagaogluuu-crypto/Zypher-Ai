# Core 0.45 · Phone-only generative video training foundation

## Purpose

Prove that the Android application can invoke the ExecuTorch 1.5.1 Training Extension API and perform a real forward/backward/SGD update locally. This is the runtime foundation required before migrating Zypher's video encoder, decoder, prompt conditioner and diffusion denoiser to on-device training.

## Implemented in this milestone

- CI exports a tiny, independently initialized diagnostic PTE using the pinned ExecuTorch exporter. Export is a build/package step only.
- The PTE is packaged as an Android app asset.
- ZypherOnDeviceTrainingProbe copies that asset to app-private storage and invokes TrainingModule, namedParameters, executeForwardBackward, namedGradients and SGD.step on Android.
- The probe checks finite loss/gradients/weights, observes parameter changes, records step count and hashes the local PTE.
- Probe state is isolated from all user video checkpoints and product model bundles.

## Explicit scope boundary

A probe PASS proves only that the Android Training Extension can execute this small diagnostic graph and mutate its parameters. It does NOT prove:
- the Zypher video encoder, decoder, conditioner or diffusion model has been trained;
- training uses Vulkan or the Adreno GPU;
- gradients or optimizer kernels are GPU-dispatched;
- video generation is available or prompt-aligned.

No diagnostic weights may be copied into zypher_video_v001/, included in its manifest, or used to unlock the generator.

## Autonomous training controls in Core 0.45

- KI-Forschung, Videolernen and Bildlernen are separate user-started workers. Each has its own duration and network-consent choice; multiple workers may join the same manual session.
- A single global stop signals only the selected workers. The session is not marked stopped until every selected worker reaches a terminal state and disposable video/image ingestion data has been successfully deleted and counted.
- Video and image media allowances are independent and scale from 32 MiB at five minutes to 2 GiB at six hours. Research is metadata-only and does not download model/media payloads.
- The automatic 00:00–06:00 overnight schedule is disabled. Legacy alarms are cancelled on app start and package replacement.
- The Training screen keeps model data and the compact final report; operational diagnostics remain in code/report storage, not as extra user-facing buttons.
- Video/image weights, checkpoints, provenance and research reports are persistent learning records and must never be removed by temporary-cache cleanup.

## Required next implementation

1. Build a Zypher-owned video autoencoder training graph with reconstruction and temporal-consistency losses.
2. Build a prompt-conditioning training graph with explicit clip/prompt pairs and held-out prompt/clip cohorts.
3. Build the latent diffusion training graph with noise prediction loss and schedule metadata.
4. Export training PTEs and mutable weights as packaging artifacts; all optimizer steps and checkpoint updates must execute on the Android phone.
5. Stream licensed clips through the existing Android decoder in bounded batches; never persist holdout samples in training data.
6. Persist model/optimizer state atomically, verify reload hashes and resume without resetting learned weights.
7. Validate real model updates against independent held-out clips and prompt-to-clip retrieval/alignment metrics.
8. Only after training evidence exists, convert/export inference PTEs matching the Android sampler signatures and test the complete local MP4 pipeline.

## Device and release gates

- Run the probe on the Galaxy S26 Ultra and capture the runtime report.
- Record CPU/Vulkan backend evidence separately; never infer GPU training from an AAR build or a symbol inventory.
- Profile RAM, battery, thermal state, duration and cancellation on-device.
- Keep Studio generation disabled until three or more materially different prompts, multiple seeds, repeated-output comparisons, file integrity checks and prompt/output alignment tests pass.
- No desktop Python runtime, PC, hosted training service or external generation provider is required at app runtime.

## Interpretation

This milestone adds a prerequisite runtime test. It does not increase the first-video completion percentage by itself until the probe has been run on the physical phone and the actual video-model training graphs are integrated.
