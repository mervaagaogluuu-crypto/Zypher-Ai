# Zypher AI Core 0.17 — Verifiable On-Device Learning

## Goal

Core 0.17 does not replace the existing Core 0.16 trainer. It adds evidence that the
existing temporal learner changes actual trainable parameters and that those exact
parameters survive persistence and reload on the Android device.

## Model being trained

- 8×8 luminance feature grid (64 input features).
- 64 output units predicting the next frame's luminance features.
- 4,096 matrix weights plus 64 bias parameters (4,160 trainable parameters).
- Online gradient descent with tanh activation, mean squared error, and weight decay.
- Training uses consecutive decoded frames; the first frame initializes temporal
  context and each subsequent frame can complete one training step.

This is a deliberately small self-supervised temporal predictor. It is not a
semantic vision model, diffusion model, or video generator.

## Per-clip verification

1. Capture the model parameters before processing the clip.
2. Compute a SHA-256 fingerprint over the exact float32 weight and bias values.
3. Process decoded frames and run gradient updates.
4. Compare the before/after parameter arrays and calculate:
   - number of changed parameters,
   - total trainable parameter count,
   - L2 norm of the parameter delta,
   - before/after SHA-256 fingerprints.
5. Atomically save the model file.
6. Instantiate a fresh learner from the saved file and compare its fingerprint
   with the in-memory post-training fingerprint.
7. Mark persistence verified only when those hashes match.

The checkpoint and per-video record store the fingerprints, parameter delta,
training step count, model size, and persistence verification result.

## Persistent storage policy

Allowed persistent files:
- model weights, bias, training counters and loss;
- training checkpoint and provenance/verification metadata.

Not persisted:
- source video files after processing;
- extracted frame images;
- per-clip frame tensors or embeddings.

The local MP4 remains temporary and is deleted after processing.

## Verification limits

A changed parameter count and non-zero L2 delta prove that the selected frames
changed this small model's parameters. A matching reloaded SHA-256 proves that
the changed parameters were persisted. Neither metric alone proves semantic
understanding, generalization, or video-generation capability. Those require
separate held-out prediction tests and a future generative architecture.
