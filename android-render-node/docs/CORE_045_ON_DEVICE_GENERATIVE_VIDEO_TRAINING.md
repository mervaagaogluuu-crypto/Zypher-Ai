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
- Video and image media allowances are independent and scale from 32 MiB at five minutes to 2 GiB at six hours.
- Image discovery searches six Wikimedia Commons subject cohorts with bounded pagination, deduplication and explicit license/creator checks. Only CC0, CC BY and CC BY-SA variants with a verifiable license URL, or verified public-domain files, may proceed; NC/ND, unknown licenses and missing creator attribution are rejected. Each accepted image retains source, creator, credit, license URL and SHA-256 provenance.
- Research discovery searches GitHub, Hugging Face and OpenAlex. OpenAlex abstracts enter a durable local JSONL retrieval corpus only when the record carries an explicitly recognized CC0/CC BY/CC BY-SA license and a substantive abstract. Unknown/restrictive licenses remain review-only.
- Research abstracts are archived as source-backed knowledge records. This is NOT neural-model training, does not update model weights and does not download paper PDFs or third-party model weights.
- Active research, image and video HTTP connections are tracked and disconnected when the global stop is requested; request timeouts remain a fallback rather than the primary stop mechanism.
- The automatic 00:00–06:00 overnight schedule is disabled. Legacy alarms are cancelled on app start and package replacement.
- The Training screen keeps model data and the compact final report; operational diagnostics remain in code/report storage, not as extra user-facing buttons.
- Video/image weights, checkpoints, provenance and research reports are persistent learning records and must never be removed by temporary-cache cleanup.

## Required next implementation

1. Integrate the licensed research corpus into a retrieval/learning workflow with independently evaluated knowledge extraction; do not describe corpus storage as model training.
2. Build a real semantic image model and image-generation training graph; the current 8×8 reconstruction prototype is only a CPU optimizer/checkpoint proof.
3. Build a Zypher-owned video autoencoder training graph with reconstruction and temporal-consistency losses.
4. Build a prompt-conditioning training graph with explicit clip/prompt pairs and held-out prompt/clip cohorts.
5. Build the latent diffusion training graph with noise prediction loss and schedule metadata.
6. Export training PTEs and mutable weights as packaging artifacts; all optimizer steps and checkpoint updates must execute on the Android phone.
7. Stream licensed clips through the existing Android decoder in bounded batches; never persist holdout samples in training data.
8. Persist model/optimizer state atomically, verify reload hashes and resume without resetting learned weights.
9. Validate real model updates against independent held-out clips and prompt-to-clip retrieval/alignment metrics.
10. Only after training evidence exists, convert/export inference PTEs matching the Android sampler signatures and test the complete local MP4 pipeline.

## Device and release gates

- Run the probe on the Galaxy S26 Ultra and capture the runtime report.
- Record CPU/Vulkan backend evidence separately; never infer GPU training from an AAR build or a symbol inventory.
- Profile RAM, battery, thermal state, duration and cancellation on-device.
- Keep Studio generation disabled until three or more materially different prompts, multiple seeds, repeated-output comparisons, file integrity checks and prompt/output alignment tests pass.
- No desktop Python runtime, PC, hosted training service or external generation provider is required at app runtime.

## Interpretation

This milestone adds a prerequisite runtime test. It does not increase the first-video completion percentage by itself until the probe has been run on the physical phone and the actual video-model training graphs are integrated.
