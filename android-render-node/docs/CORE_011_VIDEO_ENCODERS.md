# Zypher Core 0.11: Video and Conditioning Encoders

## Scope

Core 0.11 adds newly authored, randomly initialized Zypher-owned encoder and
decoder components. It does not import third-party model weights.

## Components

- `ZypherVideoEncoderV001`: 3D convolutional video encoder producing a
  diagonal-Gaussian latent distribution from RGB clips in [B,3,T,H,W] layout.
- `ZypherVideoDecoderV001`: mirrored 3D transposed-convolution decoder for
  reconstruction previews and future latent round-trip training.
- `ZypherConditioningEncoderV001`: learned UTF-8 byte-token embedding and
  Transformer encoder producing 256-dimensional pooled prompt conditions.
- CPU tests validate tensor shapes, invalid-input handling, forward/backward
  gradients and video reconstruction dimensions.

## Data and training boundary

The Core 0.10 ingestion pipeline prepares provenance-tracked frame sequences.
A future dataset builder must normalize and batch those frames into clips,
run the Zypher video encoder, and persist latent means/log-variances or sampled
latents alongside conditions from the Zypher conditioning encoder.

The encoder weights are initialized from scratch and are not pretrained.
Passing synthetic smoke tests does not establish semantic understanding,
temporal quality, or useful video generation. Real training requires cleared
video data, aligned prompts, train/validation splits, reconstruction and
temporal losses, checkpointing, and quality evaluation.

## Not yet shipped

- No trained encoder, decoder, or denoiser checkpoint.
- No end-to-end video generation or MP4 export.
- No Android/ExecuTorch deployment of these models.
- No claim of parity with commercial video systems.

## Acceptance

1. CPU encoder/decoder and conditioning tests pass.
2. Gradients propagate through all three components.
3. Video round-trip preserves expected temporal/spatial dimensions.
4. Existing Core 0.09 denoiser tests and Core 0.10 license tests continue to pass.
5. APK build retains application ID, persistent signing identity and increments
   Android versionCode for in-place update installation.
