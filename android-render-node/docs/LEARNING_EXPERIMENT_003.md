# Learning Experiment 003 · Two-Object Compositional Generalization

## Question
Can the on-device temporal learner combine two motion rules that it learned separately, and predict a frame containing both objects at once?

## Protocol
- Grid: 8×8.
- Object identity: bright marker (white) and gray marker (192/255 luminance).
- Training: bright object moves right; gray object moves down.
- Each object is trained alone, across every start cell, at speeds one and two, for four passes.
- Holdout: both objects appear simultaneously. The two joint speed pairings (bright 1 / gray 2 and bright 2 / gray 1) never appear in training because training clips contain only one object.
- The holdout starts the gray object three cells offset on both axes; trajectories are checked for collisions.
- Baseline: predict that the previous frame remains unchanged.
- Metrics: pre-training and post-training MSE on identical held-out pairs, parameter delta, SHA-256, and checkpoint reload hash.
- Storage: isolated at `filesDir/zypher-training/experiments/learning-experiment-003`; it does not overwrite autonomous video training or Experiments 001/002.
- Runtime: Kotlin on the Android device. Synthetic frames are transient and recycled.

## Pass criteria
The model must change at least one parameter, produce a different model hash, beat both the persistence baseline and its own pre-training holdout loss, and reload to exactly the post-training hash.

## Interpretation
A pass demonstrates compositional next-frame prediction on this synthetic two-object grid. It does not establish general video understanding, object semantics, or video generation.
