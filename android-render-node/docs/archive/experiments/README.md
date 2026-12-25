# Archived learning experiments

Completed on-device experiments are removed from the public APK UI and compiled Android source after their results are documented. Their original Kotlin implementations, protocols, CI contracts, and verified reports remain here for reproducibility.

## Experiment 001 · PASS
- Task: one-cell rightward next-frame prediction on an 8×8 grid.
- Independent holdout: unseen rows 6–7.
- Training steps: 4,032.
- Changed parameters: 4,160/4,160.
- Holdout pairs: 112.
- Baseline MSE: 0.125000.
- Before MSE: 1.000000.
- After MSE: 0.062980.
- Improvement vs baseline: 49.62%.
- Improvement vs initial model: 93.70%.
- Before SHA-256: af06c95b066477742f815814f36b6c986ceca43765bc7b5fa978052ec736844f
- After SHA-256: be86060839d62405553aeb58b36bac9321838b1256b115b3f426c9e631f7df6f

## Experiment 002 · PASS
- Task: right/down training; left/up directional holdout, speeds 1 and 2.
- Training steps: 7,168.
- Changed parameters: 4,160/4,160.
- Holdout pairs: 1,792.
- Baseline MSE: 0.125000.
- Before MSE: 1.000000.
- After MSE: 0.061618.
- Improvement vs baseline: 50.71%.
- Improvement vs initial model: 93.84%.
- Checkpoint reload: exact SHA-256 match.
- Before SHA-256: af06c95b066477742f815814f36b6c986ceca43765bc7b5fa978052ec736844f
- After SHA-256: e9afea03b76ff9d138c903b0bfcbecd6feb45b680d9eab487c2297ee1ec73b1c

## Experiment 003 · PASS
- Task: bright object RIGHT and gray object DOWN trained separately; simultaneous two-object holdout.
- Unseen joint speed pairs: (1,2) and (2,1).
- Training steps: 7,168.
- Changed parameters: 4,160/4,160.
- Holdout pairs: 896.
- Baseline MSE: 0.195865.
- Before MSE: 0.988374.
- After MSE: 0.094994.
- Improvement vs baseline: 51.50%.
- Improvement vs initial model: 90.39%.
- Checkpoint reload: exact SHA-256 match.
- Before SHA-256: af06c95b066477742f815814f36b6c986ceca43765bc7b5fa978052ec736844f
- After SHA-256: 19f65a6f601f8faa31858343d2092028f5d115e54063b5fb78a0265389104117

These are synthetic next-frame prediction results. They do not establish general reasoning, consciousness, broad video understanding, or video generation.
