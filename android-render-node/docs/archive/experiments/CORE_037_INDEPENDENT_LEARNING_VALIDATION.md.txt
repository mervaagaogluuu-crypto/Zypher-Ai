# Independent Learning Validation

## Purpose
Core 1.29.1 adds a read-only on-device validation pass before the next learning curriculum. It evaluates the persisted temporal learner on deterministic holdout trajectories reserved for validation, with seeds outside the 007–100 curriculum namespace.

## Measurements
- Model MSE on unseen synthetic moving-dot frame pairs.
- Persistence baseline (predict the previous frame unchanged).
- Zero baseline (predict a neutral frame).
- Model SHA-256 and training-step count before and after checkpoint reload.

## Pass criteria
The checkpoint must remain unchanged across validation and its MSE must be lower than both baselines. A pass is reported as GENERALISIERUNGSINDIZ, not proof of general intelligence or real-world video understanding.

## Isolation
The validator does not train, does not call save, does not overwrite the checkpoint, and does not persist validation frames. It runs locally on Android. A failure is reported as insufficient evidence.

## Limitations
The corpus is synthetic and single-step. It does not establish multi-frame memory, long occlusion tracking, reasoning, real-video comprehension, or video generation. Causal attribution to one specific training run requires a preserved pre-training checkpoint and a matched randomized control experiment.