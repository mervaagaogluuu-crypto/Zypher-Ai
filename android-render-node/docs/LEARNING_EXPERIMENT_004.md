# Learning Experiment 004 · Three-Object Compositional Generalization

## Question
Can the on-device temporal learner combine three motion rules learned independently and predict a scene containing all three objects at once?

## Protocol
- Grid: 8×8.
- Rules trained independently: bright object RIGHT, gray object DOWN, dark-gray object LEFT.
- Each rule is trained alone across all start cells at speeds one and two, for four passes.
- Holdout contains all three objects simultaneously, with joint speed triples (1,2,1) and (2,1,2), never presented during training.
- Initial offsets and every held-out trajectory are checked for object collisions.
- Baseline: predict that the previous frame remains unchanged.
- Metrics: pre-training and post-training MSE on identical held-out pairs, parameter delta, SHA-256, and checkpoint reload hash.
- Storage: isolated at `filesDir/zypher-training/experiments/learning-experiment-004`; it does not overwrite autonomous video training or archived experiments.
- Runtime: Kotlin on the Android device. Synthetic frames are transient and recycled.

## Pass criteria
The model must change at least one parameter, produce a different model hash, beat both the persistence baseline and its own pre-training holdout loss, and reload to exactly the post-training hash.

## Interpretation
A pass demonstrates compositional next-frame prediction on this synthetic three-object grid only. It does not establish general reasoning, video understanding, object semantics, or video generation.
