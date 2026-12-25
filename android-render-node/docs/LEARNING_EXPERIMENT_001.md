# Learning Experiment 001 · Next-frame prediction

## Purpose
Demonstrate a narrow, falsifiable capability: predict the next frame of a moving point on an 8×8 luminance grid.

## Device execution
The experiment runs in the native Android app. It uses the existing Kotlin `StreamingTemporalLearner` and stores its isolated checkpoint under:

`filesDir/zypher-training/experiments/learning-experiment-001`

It does not use a PC, Python runtime, remote training server, network download, or external inference API.

## Protocol
- Synthetic clips contain one white point moving one cell to the right on a black 8×8 grid.
- Training uses rows 0–5.
- Holdout uses rows 6–7, which are never passed to the trainer.
- The holdout is evaluated before and after training using the same fixed feature pairs.
- Baseline predicts that the next frame is identical to the previous frame.
- The report includes initial/final MSE, baseline MSE, improvement percentages, changed parameter count, training steps, and model SHA-256 values.
- Bitmaps are recycled immediately. Only the isolated model checkpoint is persisted.

## Pass criteria
A run passes only if:
1. At least one model parameter changes.
2. The final model hash differs from the initial hash.
3. Final holdout MSE is lower than both the persistence baseline and the initial model's holdout MSE.

A failed result is still useful evidence and must not be relabeled as success.

## Limits
This is a synthetic, single-motion task. It does not demonstrate general video understanding, visual semantics, diffusion, prompt conditioning, or video generation. A subsequent experiment must use varied motion, held-out trajectories, and real decoded video frames.
