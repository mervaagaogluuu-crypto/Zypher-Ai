# Zypher video quality cohorts

## Purpose

Every before/after quality comparison uses one persistent, unique `cohortId`. Its independent reference frame pairs are copied into:

`filesDir/zypher-video-quality-holdout/<cohortId>/`

This location is deliberately separate from the video-learning and model-training directories. The cohort manifest records the prompt, source ID, HTTPS source URL, license, relative frame paths and SHA-256 hashes. It marks the split as `independent_holdout` and `trainingEligible=false`.

## Comparison protocol

1. Create a cohort once from reviewed, licensed reference clips and their prompt/frame pairs.
2. Run the pre-training evaluation and save `quality-before.json` with the baseline checkpoint SHA-256.
3. Train only on the training split. The holdout directory must never be passed to a trainer or dataset exporter.
4. Run the post-training evaluation against the same cohort and save `quality-after.json` with the new checkpoint SHA-256.
5. The evaluator refuses a post-training report if the pre-training report is missing, if the reference digest changed, if any reference frame hash differs, or if the pair set/frame counts do not match.

Each phase is immutable once written. The report stores mean pixel MAE, PSNR and temporal-difference MAE per cohort and per pair. These are reconstruction/motion similarity measurements only. They are **not** semantic prompt-alignment scores and must not be presented as proof that the generated scene follows its prompt. Prompt alignment still requires a separate blinded human or independently validated semantic evaluation.

## Current implementation boundary

The Android cohort store and CI source contract are added in this branch. They are not yet connected to a live training UI or to an Android video-model trainer. The existing `train_zypher_video_v001.py` is a desktop PyTorch denoiser-only script; it does not meet the phone-only training requirement and does not train the video encoder/decoder and text conditioner end-to-end.

Therefore this change does not create a trained model, does not alter the generator gate, and does not claim that training has started. The next blocker is a complete, memory-/thermal-bounded on-device training path for the Zypher encoder, conditioner and denoiser, followed by export and real-device validation. Until then the generator must remain locked.
