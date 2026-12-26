# Zypher AI 1.35.0 · Core 0.42 · Bundled implementation scope

## Delivery contract

This branch is stacked on the exact current head of PR #31. It is a work branch, not a release. Do not publish an APK until every release gate below has implementation and evidence. Keep all inference, training, media decoding/encoding, research-content processing, and checkpoint writes on the Android device. GitHub Actions is build/test infrastructure only.

## 1. Real prompt-conditioned video generation

- The Core 0.41 renderer is a procedural motion-graphics template. It must not be presented as semantic AI video generation.
- Replace the single fixed composition with a prompt-conditioned scene representation and renderer that parses scene entities, actions, environment, camera and visual style. Different semantic prompts must produce materially different scene graphs and frame sequences, not merely a hue/seed/caption change.
- Preserve the local H.264 MP4 export path and device resource safeguards.
- Do not claim a trained neural generator unless a trained, packaged model is actually loaded and used. If a genuine learned generator cannot be implemented and validated in this update, label the capability as a scene-composition prototype and keep the neural-generator gate blocked rather than misrepresenting it.
- Mandatory acceptance: at least two opposing prompts, multiple repeat generations per prompt, semantic scene-graph assertions, output frame/content comparison, and on-device playback. Color-only or seed-only changes fail.

## 2. Research must become a verifiable learning pipeline

Current ResearchEngine is explicitly metadata-only: it discovers GitHub/Hugging Face metadata, does not fetch/read candidate technical content, and does not train the model. That is not successful learning.

Implement explicit stages and persist evidence for each candidate:
1. discovered;
2. license/provenance checked;
3. public technical content fetched from allowlisted HTTPS sources within strict size/time limits;
4. content parsed into structured, source-attributed findings;
5. learning examples produced and validated against a schema;
6. compatible examples passed to the on-device learner;
7. model training actually executed;
8. checkpoint atomically saved, SHA-256 recorded, reloaded and verified.

- Never execute third-party code or install/run discovered model packages.
- Never download model weights or archives in this pipeline unless a separately reviewed, explicit safe format and license policy exists.
- Do not treat metadata, a README link, or a candidate count as training data.
- Distinguish the states FOUND, REVIEWED, CONTENT_EXTRACTED, DATASET_CREATED, TRAINED, CHECKPOINT_VERIFIED, SKIPPED, BLOCKED, and FAILED.
- A source is counted as learned only when it contributed validated examples to a completed training update and the resulting checkpoint reload hash matches.
- Unsupported content must include a concrete reason and must not silently increment learned counts.
- Preserve catalog, source provenance, all prior reports and checkpoints.

## 3. Experiments 106–115

- Inspect existing suite reports, per-stage reports, runner state and isolated checkpoints before doing anything.
- Do not rerun Experiment 115 or any already completed stage merely because the suite status is PARTIAL.
- Re-run only a stage proven affected by the transition-accounting fix or a recorded failure.
- Preserve the original 007–105 and 101–105 checkpoints and all reports.
- Unsupported synthetic tasks must be BLOCKED/PARTIAL, not simulated as successful capabilities.

## 4. UI restructuring in the same update

Use the agreed primary navigation:
- Startseite: general app overview and user-facing status.
- Training: on-device training, autonomous learning/research, model status, reports and experiment diagnostics.
- Rendern: video and image creation, prompt, output history and sharing.

Remove or consolidate obsolete/duplicate controls only after checking their actions and stored data. Do not add a new opt-in activation switch for the daily autonomous run. The shared run remains default-on after setup and required Android permissions/system conditions, daily 00:00–06:00 Europe/Berlin. Wi-Fi remains the default network policy; mobile data requires the already agreed permission flow.

## 5. Device and integrity validation

- Preserve app identity, signing/update compatibility, app-private user data, reports and checkpoints.
- Verify build metadata matches the actual implementation.
- Run focused CI contracts and Android build.
- Verify exact APK artifact, package, versionCode and signature before sharing.
- Install and test on Samsung Galaxy S26 Ultra. Test two contrasting prompts and repeat generation; compare exported files and decoded frames.
- Validate the research pipeline with at least one source whose content is actually extracted, converted into validated examples, trained on-device, and checkpoint-reloaded. Also test a rejected/unsupported source and ensure it is not counted as learned.
- Do not claim Vulkan execution for the primary checkpoint without independent runtime/ETDump evidence.

## Release gates

No APK is ready until all applicable gates pass. If true semantic video generation or research-to-learning remains unimplemented, report that plainly and keep the corresponding capability blocked. A passing static contract alone is not device validation.
