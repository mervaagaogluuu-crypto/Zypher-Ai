# Zypher AI Core 0.38 · Experiments 101–105

## Continuation checkpoint
Experiments 101–105 use the same on-device checkpoint directory as the completed 007–100 challenge:

`filesDir/zypher-training/experiments/continuous-learning-007-100`

The new runner does not create a fresh learner. It loads the persisted 007–100 checkpoint, runs five stages sequentially, and saves after each stage. The cumulative report is written as `continuous-learning-101-105-report.json` in that directory. Existing checkpoint and report files are not deleted or reset.

## Progressive curriculum

| Experiment | Objects | Max speed | Frames/clip | Obstacles | Additional challenge |
|---|---:|---:|---:|---:|---|
| 101 | 4 | 3 | 18 | 6 | Mixed scenes, turns, interactions, partial masking |
| 102 | 5 | 3 | 20 | 7 | More simultaneous objects and longer trajectories |
| 103 | 5 | 4 | 22 | 8 | Higher motion speed |
| 104 | 6 | 4 | 24 | 10 | Denser scenes and more obstacles |
| 105 | 6 | 4 | 26 | 12 | Final combined stress-transfer stage |

Each stage has training trajectories and separate deterministic holdout trajectories. Holdout seeds use a distinct namespace. The runner reports per-stage MSE, cumulative holdout MSE, parameter changes, training steps and model hashes. It compares the final pooled holdout against a persistence baseline and verifies checkpoint reload.

## Limits
The underlying learner predicts a single next frame from the immediately preceding frame. These experiments do not establish multi-frame memory, long-occlusion tracking, general reasoning, real-world video understanding or video generation. A PASS is evidence only for these synthetic holdout tasks.

## Public APK
The Training page exposes the combined 101–105 runner. The completed 007–100 runner and Core 0.37 independent-validation action are archived and no longer packaged in the public APK. Their source and contracts remain in the repository archive and CI. The autonomous learning service, import paths, checkpoint data, learning reports, source/license metadata and device/Vulkan diagnostics remain available.
