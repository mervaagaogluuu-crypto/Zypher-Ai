# Zypher AI · Unified Autonomous Training

## Product decision

The Training tab becomes one control surface for a single autonomous run. The existing Start/Home page remains. Users should not need to import images or videos to start autonomous learning.

The unified run coordinates these workstreams:
1. Public AI research and source/metadata review.
2. Autonomous image discovery, license/provenance checks, image preprocessing and on-device image learning.
3. Autonomous video discovery, license/provenance checks, temporary media ingestion, decode and on-device video learning.
4. Development/evaluation work for Zypher-owned image and video generation models. This workstream must report BLOCKED/NOT_IMPLEMENTED until a real trainable generative architecture and verified on-device training path exist. Dataset collection or updates to reconstruction/temporal toy models must never be reported as a trained image/video generator.
5. Checkpoint persistence, reload verification, independent holdout evaluation where applicable, and concise per-run reporting.

## Single-run orchestration

Implement a single `UnifiedAutonomousTrainingCoordinator` as the owner of the run lifecycle. It launches bounded workstreams concurrently, shares one run ID and one global data budget, and owns cancellation, deadlines, temporary-file cleanup, aggregation and final report persistence. Existing video and research services may be retained as internal workers during migration, but the UI must expose one start/stop control and the coordinator must prevent duplicate or overlapping runs.

The coordinator should persist a durable run state so the UI can recover after process/activity recreation:
- run ID, mode (manual/night), start/end timestamps and elapsed duration;
- current phase and per-workstream state;
- actual downloaded bytes and configured hard limit;
- measured progress units and progress percentage;
- successful, skipped, rejected and failed source counts;
- model/checkpoint hashes, training steps and reload verification;
- concise summary and detailed report path.

Progress must be evidence-based. Use completed work units against a known plan when available. If total work is unknown, show the current phase and an indeterminate progress indicator instead of inventing a percentage. Elapsed time is monotonic while active and remains visible after completion.

## Global data budget and cleanup

- One shared hard cap of 2 GiB (2,147,483,648 bytes) of downloaded media per unified run, across image and video sources combined. Catalog metadata/API responses should be accounted separately and kept bounded.
- The budget is allocated dynamically across workstreams; one worker cannot independently consume its own 2-GiB allowance.
- Duration controls the available work window. Shorter runs naturally consume less data; longer runs may use more, never exceeding the hard cap.
- Respect network consent and device safety (battery, thermal state, free storage, Wi-Fi/mobile-data permission). Do not silently use mobile data when consent is absent.
- Download to app-private temporary storage, verify size/hash/type/license, process on device, and delete temporary source media in `finally` blocks after processing or cancellation. Preserve only model checkpoints, compact provenance/metadata, reports and explicitly retained training assets needed for reproducibility.
- Deduplicate by stable source ID/URL and SHA-256. Reject unknown, restricted, ambiguous or incompatible licenses instead of guessing.

## Image-learning pipeline

Add public-catalog image discovery (initially Wikimedia Commons and Internet Archive where direct image media and license metadata are available). For each candidate: record source page, creator, license, media URL, size and SHA-256; verify file type/size; decode safely; preprocess in memory; train the on-device image learner; verify finite updates and checkpoint save/reload; then remove the temporary image. No user import is required for autonomous runs.

The current image engine is a small CPU reconstruction-training prototype. It is not an image generator. Keep that distinction visible in UI and reports until a real Zypher-owned generative model is implemented and independently validated.

## Video-learning pipeline

Reuse the existing public video catalog, decoder and on-device temporal learner. Apply the same global byte budget, provenance checks, deduplication, cleanup, checkpoint and reload requirements. Keep independent holdout videos excluded from all training paths.

The current video learner is a temporal predictor, not a trained video diffusion model. It must not be described as a generative video model.

## One night run

The scheduled Europe/Berlin window 00:00–06:00 must invoke the same unified coordinator and the same workstreams as a manual run. It is not a separate implementation. It produces one compact combined final report with per-workstream sub-results. Outside the night window, manual unified runs produce their own report. Avoid launching a second run if any unified/manual/night run is active.

## Concise report contract

Every completed, partial or failed unified run updates a persistent latest report and keeps the detailed diagnostics separately available. The short report includes:
- overall status: COMPLETED / PARTIAL / FAILED;
- elapsed time and actual downloaded MB / 2,048 MB;
- AI research: sources reviewed/accepted/rejected;
- image learning: images processed, steps/parameter changes, checkpoint saved and reload verified;
- video learning: videos processed, steps/parameter changes, checkpoint saved and reload verified;
- image/video generation model status separately (READY only with real model evidence; otherwise BLOCKED/NOT_IMPLEMENTED);
- independent validation: measured result or NOT TESTED;
- temporary media cleanup result.

Parameter changes and training steps are evidence of an optimizer update, not proof of semantic understanding, generalization or visual quality. Reports must say so. A workstream is not counted as successful learning unless finite updates, checkpoint persistence and reload verification pass. Semantic/prompt quality remains NOT MEASURED unless a suitable independent test actually runs.

## Training UI

Keep the Start/Home tab. Replace the fragmented Training controls with:
- one prominent **AUTONOMES GESAMTTRAINING STARTEN** button;
- one **PAUSIEREN / FORTSETZEN** or safe stop control;
- elapsed time, real progress percentage (or indeterminate phase), current phase and downloaded MB / 2,048 MB;
- compact latest completion report, refreshed after each run;
- one diagnostics/detail action for logs, source failures and proof records.

Legacy standalone controls should be removed from the primary Training surface only after their capabilities are migrated and contract tests pass. Preserve useful diagnostics and old reports in an archive/diagnostics area; do not delete user data or checkpoints.

## App icon

Refresh the Android adaptive icon around a strong, legible electric-violet Z mark with a restrained neural/network motif. It must remain recognizable at small launcher sizes, respect adaptive-icon safe zones, and use matching foreground/background resources. Do not rely on tiny decorative nodes or fine strokes.

## Required tests before APK

1. Only one unified run can be active; duplicate start and night/manual overlap are rejected.
2. All workstreams share the same 2-GiB byte budget and cannot exceed it under concurrent downloads.
3. Duration and deadline are honored; progress never exceeds 100% and is not fabricated when totals are unknown.
4. Wi-Fi/mobile-data consent, battery, thermal and storage gates work.
5. Temporary files are removed on success, failure and cancellation; checkpoints/reports remain.
6. Image and video source provenance, license checks and SHA-256 deduplication work.
7. Holdout video/image cohorts cannot enter training.
8. Checkpoint save and reload hashes match before reporting verified learning.
9. Compact reports refresh after every run and distinguish training updates from independent/semantic quality evidence.
10. The night run uses the same coordinator and produces one combined report.
11. Existing generation stays fail-closed until real local generative models pass prompt diversity, repeated-output diversity, prompt/output alignment, file integrity and device tests.
12. Android build and real Galaxy S26 Ultra tests pass before distributing an APK.

## Migration order

1. Preserve and finish the in-flight PR #35/#36 learning-proof work; fix its CI and source-review issues.
2. Add the unified coordinator, global budget manager, run-state store and concise report contract with tests.
3. Add autonomous image catalog ingestion and connect the existing image learner.
4. Migrate video and public research into coordinator-owned workstreams.
5. Switch manual and scheduled night-run entry points to the same coordinator.
6. Redesign the Training screen, archive redundant controls safely and improve the adaptive icon.
7. Run CI, build APK, test on the Galaxy S26 Ultra, then publish only a verified artifact.

This specification does not claim that autonomous image discovery, a true image/video generator, or the unified UI is already implemented. Those are implementation milestones.


## Implementation snapshot · Core 0.44

The unified implementation branch now contains:
- `UnifiedAutonomousTrainingCoordinator` as the shared manual/night-run entry point and persistent run ledger.
- A single 2-GiB media-byte budget consumed by both autonomous image and video downloads.
- An autonomous Wikimedia Commons image worker that requires explicit reusable licenses (CC0, CC BY, CC BY-SA or public domain), rejects NC/ND variants, records provenance, deduplicates by source URL and SHA-256, trains the existing CPU reconstruction prototype, and deletes temporary files.
- Existing autonomous video catalog ingestion and public AI metadata research started by the same coordinator.
- The night-run entry point delegates to the same coordinator; manual worker completion writes one compact combined report even if the Activity is no longer visible.
- Training UI exposes one overall start/stop control, elapsed time, phase, worker progress and shared MB/2,048 MB budget. Research status/report details are shown within Training.

## Verified scope boundaries

- Image learning is still the small 64-feature CPU reconstruction prototype. It is not a generative image model.
- Video learning is still the CPU temporal predictor. It is not a generative video model.
- Image and video generation remain BLOCKED. Semantic prompt alignment and visual quality remain NOT MEASURED.
- The shared 2-GiB accounting covers downloaded image/video media bytes. Research API metadata is bounded separately and is not counted as media.
- The autonomous image adapter currently uses Wikimedia Commons only. Other catalog adapters are not claimed.
- CI compilation/contracts and real Galaxy S26 Ultra testing are release gates. No APK is considered ready until those checks pass.
