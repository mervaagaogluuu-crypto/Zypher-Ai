# Zypher AI 1.28.0 implementation scope

Base: `feat/1.27.0-core-035-ingestion-reliability` at `8708b83c69df259a6f853a142eb0cef209ef6604`.

This branch is the implementation workstream for Experiment 006, experiment archival, and scheduled autonomous learning. This document is a scope and acceptance contract, not evidence that these features are already implemented.

## Experiment 006: multi-frame occlusion and motion generalization

- Keep Experiment 005's one-frame task as an archived, reproducible baseline.
- Train on synthetic 8x8 trajectories with occlusion gaps of 2 and 3 frames, both horizontal directions, and multiple speeds.
- Use independent holdout trajectories, rows/positions not present in training, and speed/gap combinations held out from training.
- Compare against persistence and a simple constant-velocity baseline, not persistence alone.
- Report training steps, changed parameter count, holdout sample count, baseline/before/after MSE, improvement percentages, model SHA-256 before/after/reload, and PASS only when checkpoint reload matches and held-out loss beats both baselines.
- State clearly that this is a synthetic motion-prediction benchmark, not evidence of general reasoning or real-world video understanding.
- Keep the experiment checkpoint isolated from the production streaming learner.

## Archive completed experiments 001-005

- Preserve protocols, source snapshots, CI contracts, user-provided device reports, metrics, and hashes in `docs/archive/experiments/`.
- Add complete records for Experiments 004 and 005 to the archive index.
- Remove completed experiment launch buttons and implementations from the public APK source only after archival and CI coverage are in place.
- Keep historical CI regression contracts where they validate reproducibility; do not make users rerun completed experiments.
- Experiment 006 remains the only active experiment UI entry until it too is completed and archived.

## Autonomous night schedule: two independent jobs

Schedule both jobs by default for 00:00-06:00 Europe/Berlin every day, with no daily manual start and no extra activation switch:

1. Public video-data discovery, rights/provenance checks, and on-device learning.
2. Public AI video model/tool/architecture/documentation research and local metadata analysis.

Requirements:
- Independent worker state, progress, timestamps, logs, and checkpoints for each job.
- Six hours is a maximum run window, not a requirement to run if there is no eligible work or device conditions are unsafe.
- Research runs multiple bounded discovery passes across sources; a single empty page or failed provider must not terminate all discovery.
- De-duplicate by stable source identity and content hash.
- Unknown, missing, or ambiguous licenses remain review-required and are never treated as approved.
- Never download model weights or execute third-party source code as part of metadata research.
- Keep all model learning and data processing on-device.
- Resume safely after process death/reboot without duplicate processing.
- Respect network consent, battery, thermal state, storage reserve, Android background/foreground-service restrictions, and notification permissions.
- Do not claim Android can guarantee uninterrupted six-hour execution; report pauses and resume reasons honestly.

## Acceptance gates

- Automated tests cover schedule calculations across Europe/Berlin daylight-saving transitions, default-enabled state, idempotent scheduling, independent job locks, deadline enforcement, checkpoint resume, and license gating.
- CI builds the Android APK and verifies manifest/service/receiver declarations.
- Device test verifies both schedules, progress reporting, interruption/restart, and local-only model/data writes.
- Do not publish a release or claim the nightly schedule is active until the APK build and on-device verification pass.
