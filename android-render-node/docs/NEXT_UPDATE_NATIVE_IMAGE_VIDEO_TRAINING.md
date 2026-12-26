# Zypher AI — Next Update: Native On-Device Image and Video Training

**Status:** implementation scope and engineering gates; not a claim that the model trainer or GPU backpropagation is already implemented.

## Non-negotiable product constraints

- The public Android app must perform dataset preparation, training, checkpointing, inference and MP4/image export locally on the user's Samsung Galaxy S26 Ultra. GitHub Actions is build/test infrastructure only.
- No PC, Python runtime, remote training server, hosted model inference, third-party model weights, or remote generation fallback may be required by the public app.
- Keep the generator fail-closed until a locally trained Zypher-owned model bundle passes the release gates below.
- Preserve all existing app-private checkpoints, experiment reports, source/license catalogues and run history during upgrades. Never reset a checkpoint silently.
- Do not merge any pull request without the user's explicit approval.
- **Ship one Android app only.** Image training, video training, rendering, chat and device management must be integrated as modules/features of the existing Zypher AI application and its single installable APK. Do not create a second public app, companion app, separate installer or user-facing training app.
- Separate AARs, build variants, test APKs or experimental modules may be used temporarily inside CI to evaluate risky dependencies. They are engineering/test artifacts only and must not become a second product or require the user to install another app.
- The production app must retain one application identity, package/install path, navigation shell, settings/data area and upgrade path. Integrate validated training components behind the existing app architecture and migrate existing app-private data safely.

## Current verified baseline and limitations

- The Core 0.06 diagnostic model has independent device evidence of ExecuTorch Vulkan delegate execution. This is inference evidence for that separate, untrained diagnostic model only.
- The current video ingestion service trains the existing lightweight temporal learner. Its successful training/checkpoint tests do not mean the diffusion denoiser, conditioner or decoder are being trained.
- `ZypherVideoInferenceEngine` is a local ExecuTorch inference path for three separately packaged modules. It is not a trainer.
- `train_zypher_video_v001.py` is a desktop PyTorch training script. It is not part of the permitted public phone-only training path and must not be used to satisfy the on-device requirement.
- The v0.1 architecture currently described in Python is a 3D latent diffusion denoiser. The end-to-end trainable Android path, owned conditioner/decoder training, latent preparation, optimizer, gradient execution, and real trained bundle are still missing.
- CI success and metadata such as `trained_from_scratch=true` are not proof of training provenance or useful generation quality.

## Implemented in this update branch (first executable training slice)

- Added `OnDeviceImageTrainingEngine` to the existing Android app. It imports a user-selected image, extracts a compact 8×8 luminance target in memory, executes a 64-feature tanh reconstruction model, computes analytic gradients, applies SGD updates, measures the actual before/after parameter delta, and atomically saves a local checkpoint. A fresh engine instance reloads the checkpoint and verifies the model hash and step count.
- Added a Training-page image picker and a device-local report containing input/checkpoint SHA-256, loss before/after, gradient norm/finite check, optimizer update count, changed parameter count, and reload verification.
- Extended the existing temporal video learner to record gradient norm, finite-gradient/weight checks, and optimizer-update count. The video training checkpoint/report now records those fields alongside the existing parameter-delta and reload evidence.
- Added a CI contract test for these code paths and wired it into the Android workflow.
- Added a separate CI job that attempts an ARM64 ExecuTorch 1.5.1 Training Extension ON + Vulkan AAR build and uploads the AAR plus a symbol inventory. This is deliberately isolated from the production inference AAR, which remains Training Extension OFF. The ON build and its operator/runtime compatibility are still pending CI results.
- The image prototype is a small reconstruction learner, not a generative image model. The temporal video learner remains a small frame-to-frame predictor, not the 3D diffusion model. Both currently execute training on Android CPU. Neither is GPU training proof, and neither unlocks image/video generation.

## Workstream A — Native on-device video model

1. Define and version a complete Android-native training contract for the Zypher-owned conditioner, denoiser and decoder. Specify tensor layouts, dtypes, shapes, losses, optimizer state, gradient clipping, deterministic seeds and checkpoint schema.
2. Build the smallest executable training slice first: real forward pass, loss, backward/gradient computation, optimizer update, finite-value checks, parameter-delta proof, save, fresh-instance reload and identical checkpoint hash.
3. Extend from a small denoiser block to the complete 3D latent denoiser; then integrate the Zypher-owned conditioning and decoder components. Do not count synthetic smoke tests as useful model training.
4. Implement phone-side video-to-latent preparation and prompt/condition pairing. Record source URL, licence, content SHA-256, frame sampling, preprocessing version and dataset split. Keep validation/holdout examples out of training.
5. Persist model weights, optimizer state, scheduler state, RNG state, data cursor and schema/version metadata atomically. Resume after process death, reboot and app update without restarting completed work or corrupting prior checkpoints.
6. Keep the generation gate closed until all required modules have trained provenance, compatible signatures, integrity hashes and passed independent quality checks.

## Workstream B — Native on-device image model

1. Inventory whether a Zypher-owned image model/encoder/decoder architecture and any image training code already exist. Do not silently substitute an external pretrained model.
2. If the architecture is absent, define a small original image-model baseline and a phone-feasible training workload before expanding it.
3. Implement and prove the same full training lifecycle as video: forward, loss, backward, optimizer update, measurable weight change, checkpoint persistence, reload and independent holdout evaluation.
4. Keep image-model checkpoints and metrics separate from video-model checkpoints and metrics.

## Workstream C — GPU training feasibility on Adreno 840

The existing Vulkan inference result is not sufficient. Run a separately reported capability investigation for **both** image and video training:

1. Inventory supported Vulkan compute operations, precision, memory limits, dispatch limits and synchronization on the target device.
2. Verify forward execution on GPU, then gradient/backward operations, then optimizer/weight updates. A forward-only Vulkan dispatch is not GPU training.
3. Capture ETDump or equivalent dispatch evidence for the actual model's training step, including forward, backward and parameter-update kernels. Bind the evidence to model/checkpoint hashes and device/runtime versions.
4. Compare CPU and GPU losses, gradients and updated weights using fixed inputs and tolerances. Include finite-value checks and repeated runs.
5. Measure throughput, peak memory, battery drain and thermal behaviour under sustained load. Add safe pause/resume and CPU fallback only where explicitly reported.
6. **Controlled ExecuTorch Training Extension risk trial:** create a separate ARM64 experimental build of the ExecuTorch 1.5.1 Android AAR with `EXECUTORCH_BUILD_EXTENSION_TRAINING=ON`, without changing or replacing the existing known-good Vulkan inference AAR. Verify that the training extension actually builds, is packaged and exposes the required training/autograd/optimizer operators. Record exact build flags, symbols/operators, binary size and runtime compatibility. Keep this trial isolated in CI until it passes.
7. Test whether the extension's required training operators can execute on the Vulkan backend. Enabling the extension is not proof of Vulkan backpropagation. Explicitly classify each operation as Vulkan, CPU fallback, unsupported or untested.
8. If ExecuTorch Vulkan does not provide the required autograd/training operators, do not imply that its inference delegate can train. Evaluate a separately implemented native Vulkan compute training backend, including required gradient kernels, optimizer kernels and numerical validation.
9. If the extension cannot be built or integrated safely, preserve the production inference path and document the precise failure; do not silently downgrade or break the existing app.

**GPU training pass criterion:** a real optimizer step for the target image/video model is independently shown to execute its forward, backward/gradient and weight-update work on Vulkan, with numerical comparison, changed parameters, persisted checkpoint and device-bound dispatch evidence. If only some operations use GPU, report partial GPU acceleration, not GPU training fully confirmed.

## Workstream D — Data ingestion, learning proof and diagnostics

- Distinguish discovered, reviewed, licensed, downloaded, decoded, sampled, encoded, used for training, skipped and failed sources in both state and reports.
- Record exact source and reason for every failure. Validate file length, container/codec, decoder result and content hash before training.
- Keep temporary media disposable; retain only permitted model/checkpoint/provenance data. Deduplicate by content SHA-256 and canonical source identity.
- Audit all artificial item/frame/step/duration limits, including the previously discussed 12,000 limit. Remove arbitrary product caps where technically safe; retain explicit device-memory, thermal, licence, storage and user-selected safety limits, and explain them in the UI.
- Show actual model identity, architecture/version, parameter count, training steps, model bytes, checkpoint ID/hash, optimizer state, last successful update, reload verification and GPU training status on the Training page.
- Ensure a failed/partial run cannot increment completed training counters or be reported as learned without a verified parameter update and checkpoint reload.

## Workstream E — Autonomous schedule and update resilience

- Preserve the shared 00:00–06:00 Europe/Berlin autonomous night run, running video learning and public AI research in parallel within battery, thermal, storage, network-consent and Android background-execution limits.
- Only that combined night run receives the combined report. Manual and other scheduled runs retain separate reports.
- Preserve schedule, consent, selected duration, progress, source history, checkpoint identity and resumable cursor across app updates and reboot. Reconcile migrations before resuming; never overwrite a newer checkpoint with an older one.
- Mobile data remains opt-in. Wi-Fi default and pause/cancel behaviour remain explicit.
- Report actual elapsed/requested duration, interruptions, completed stages and resume status. Never call a partial run complete.

## Workstream F — Quality, diversity and release gates

1. Use independent held-out reference cohorts; do not train on the holdout set.
2. Run multiple semantically contrasting prompts and repeat prompts with different seeds. Inspect decoded frames and actual exported files, not only metadata or hashes.
3. Verify prompt-to-scene alignment, meaningful variation between prompts, temporal coherence, character consistency where requested, and repeat-generation diversity.
4. Compare outputs with independent metrics and human-readable frame review. Pixel MAE/PSNR alone are not semantic quality evidence.
5. Test actual image output and actual MP4 playback/export on the Galaxy S26 Ultra.
6. Verify checkpoint recovery after force-stop, reboot and app update, plus sustained-run battery/thermal safety.
7. Keep generator locked if any mandatory module, provenance check, training proof, export path, prompt-alignment check or device test is missing.

## Workstream G — UI and compatibility

- Keep primary navigation clearly separated into Startseite, Training and Rendern.
- Remove only obsolete/duplicate controls after verifying their data and workflows are preserved. Do not remove active autonomous learning, diagnostics, consent, pause/resume or checkpoint visibility.
- Keep the Training model-status action prominent and distinguish the primary model from experiment checkpoints and image/video model bundles.
- Preserve Android-first delivery and ARM64 support. No PC workflow is a prerequisite for the user.
- Integrate image/video training controls and model status into the existing Zypher app. The user must never need to install or switch to a second app to train, manage checkpoints or render.

## Required CI contract coverage

- Native training step contract: forward/loss/backward/optimizer/parameter delta.
- GPU training contract: distinct forward, gradient and optimizer dispatch proof; CPU/GPU numerical comparison; no inference-only false positive.
- ExecuTorch Training Extension ON prototype build, operator/symbol inventory, packaging and runtime smoke test, isolated from the production Vulkan inference AAR.
- Image and video checkpoint schema, atomic save, reload, resume and migration tests.
- Dataset licence, provenance, deduplication, train/holdout isolation and failed-source accounting.
- Night-run schedule, update/reboot recovery, consent, partial-run and combined-report contracts.
- Prompt diversity, repeat-generation output comparison, output decode/playback and fail-closed generator gate.
- APK package/version/signing/artifact integrity and no remote generation/training dependency in the public Android path.
- Single-app packaging contract: one public Android application/package and one installable APK; experimental AARs/build artifacts must not introduce a second user-facing app or separate installation requirement.

## Delivery sequence

1. Audit architecture and operator support; publish the exact gaps for image and video training.
2. Build the isolated ExecuTorch Training Extension ON prototype while preserving the existing Vulkan inference AAR.
3. Implement and test a minimal native CPU training step to establish correct gradients and checkpoint semantics.
4. Implement/validate Vulkan training kernels and prove actual optimizer-step dispatch on device.
5. Integrate video model components and image model path independently into the **same Zypher Android app**.
6. Integrate resilient training orchestration, reports and UI without creating a second app.
7. Run CI, build the single APK, verify artifact and then perform required Galaxy S26 Ultra tests.
8. Unlock generation only after every relevant gate passes.

**Release honesty rule:** a plan, interface, synthetic smoke test, model metadata flag, successful build, Vulkan inference test or changed hash alone is never sufficient evidence of a trained, useful, GPU-trained image/video generator.
