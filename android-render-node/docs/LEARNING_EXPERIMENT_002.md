# Learning Experiment 002 · Unseen Direction Generalization

## Question
Can the on-device temporal learner predict motion in directions that were completely excluded from gradient training?

## Protocol
- Grid: 8×8, one white point on a black background.
- Training directions: right and down.
- Training speeds: one and two cells per frame.
- Training coverage: every starting cell, four passes over the training trajectories.
- Holdout directions: left and up, never used in a training update.
- Holdout speeds: one and two cells per frame.
- Baseline: predict that the previous frame remains unchanged.
- Metrics: pre-training and post-training MSE on the same held-out pairs, parameter delta, SHA-256, and checkpoint reload hash.
- Storage: isolated at `filesDir/zypher-training/experiments/learning-experiment-002`; it does not overwrite the autonomous video model or Experiment 001.
- Runtime: Kotlin on the Android device. Synthetic frames are transient and recycled.

## Pass criteria
The model must change at least one parameter, produce a different model hash, beat both the persistence baseline and its own pre-training holdout loss, and reload to exactly the post-training hash.

## Interpretation
This is a narrow synthetic directional-generalization test. A pass is not evidence of general video understanding or video generation. A fail is still useful: it means the current learner did not demonstrate the tested generalization.
