# Learning Experiment 005 · Occluded Motion Generalization

## Scope
A dedicated, isolated 128-input / 64-output linear temporal predictor receives two consecutive 8×8 luminance frames. The first frame shows a moving object immediately before an opaque one-cell wall; the second frame shows the wall hiding the object. The target is the object's reappearance immediately beyond the wall.

## Split
- Training trajectories: rows 0–5, both horizontal directions.
- Independent holdout trajectories: rows 6–7, both horizontal directions.
- The holdout is not used for gradient updates.
- The persistence baseline predicts the second (occluded) input frame unchanged.

## Evidence and limits
The experiment reports baseline, pre-training and post-training MSE, changed parameter count, SHA-256 hashes and exact checkpoint reload hash. PASS requires lower holdout MSE than both baseline and initial model, changed weights and identical reload hash.

This is a deliberately narrow one-frame synthetic occlusion test. It does not establish general object permanence, multi-frame memory, real-world video understanding, reasoning or video generation. The dedicated checkpoint is isolated from the production streaming model.
