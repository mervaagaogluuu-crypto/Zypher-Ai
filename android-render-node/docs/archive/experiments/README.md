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

## Experiment 004 · PASS
- Task: three-object compositional next-frame prediction on an 8x8 grid.
- Training: bright RIGHT, gray DOWN, dark gray LEFT; objects trained separately at speeds 1 and 2.
- Holdout: all three objects together; unseen joint speed triples (1,2,1) and (2,1,2).
- Training steps: 10,752.
- Changed parameters: 4,160/4,160.
- Independent three-object holdout pairs: 896.
- Persistence baseline MSE: 0.200136.
- Before MSE: 0.973702.
- After MSE: 0.103172.
- Improvement vs baseline: 48.45%.
- Improvement vs initial model: 89.40%.
- Checkpoint reload: exact SHA-256 match.
- Before SHA-256: af06c95b066477742f815814f36b6c986ceca43765bc7b5fa978052ec736844f
- After/reload SHA-256: bc6fdf58ecc55b0e9e50186bf01e9595de3630f2f7c5e95f2ca8e1ea42be642b

## Experiment 005 · PASS
- Task: synthetic 8x8 motion prediction after one opaque occlusion frame, using two-frame temporal input.
- Training: horizontal motion in rows 0-5, both directions, one hidden frame.
- Holdout: 4 independent trajectories in rows 6-7, never used for training.
- Training steps: 21,600.
- Changed parameters: 51/51.
- Persistence baseline MSE: 0.562500.
- Before MSE: 1.000000.
- After MSE: 0.000481.
- Improvement vs baseline: 99.91%.
- Improvement vs initial model: 99.95%.
- Checkpoint reload: exact SHA-256 match.
- Before SHA-256: c0c74543cc9dcc7f0ddc24eaced85c278aa3e357d3cb319977a8140d26268d06
- After/reload SHA-256: 7283141750ca575abf21f32860b849b73cc7ceff6f72a0434455f0d74f380c0a
- Limitation: this is a narrow synthetic one-frame occlusion task with only four independent holdout trajectories. It does not establish general reasoning, real-world object permanence, or broad video understanding.

## Archive maintenance · Experiments 004 and 005
- The original Kotlin implementations are retained as `LearningExperiment004.kt` and `LearningExperiment005.kt` in this archive directory.
- They are no longer compiled into the public Android app and their individual start buttons have been removed from the app UI.
- Their CI contracts continue to validate the archived implementations and the absence of the old UI entries.

## Continuous Learning Challenge · Experiments 007–100
- The app exposes one combined local challenge instead of 94 separate start buttons.
- Experiments 007 through 100 inclusive are 94 stages, executed sequentially.
- All stages continue training the same dedicated `StreamingTemporalLearner` checkpoint; it is saved after every stage.
- The curriculum has ten explicit difficulty bands:
  1. 007–015: one moving object, basic directions and speeds.
  2. 016–025: two objects in one scene.
  3. 026–035: three-object composition.
  4. 036–045: three objects with mid-sequence direction changes and longer clips.
  5. 046–055: obstacle fields and path changes.
  6. 056–065: four objects with partial visual masking.
  7. 066–075: four-object scenes with proximity-dependent motion changes.
  8. 076–085: combined interactions, obstacles and partial masking.
  9. 086–095: transfer-oriented combinations with new seeded positions, directions and speeds.
  10. 096–100: final mixed-scene challenge with the longest clips and densest obstacle layouts.
- Every stage creates separate training and immutable holdout trajectories. Per-stage loss, family, object count, clip length, obstacle count, parameter changes and model hash are recorded.
- A bounded representative sample (up to 384 pairs) drawn across the accumulated stage holdouts is re-evaluated after each stage to expose forgetting without unbounded phone-side compute. The final report also compares against a persistence baseline and verifies checkpoint reload by exact SHA-256.
- **Model limitation:** `StreamingTemporalLearner` predicts the next frame from only the immediately previous frame. The curriculum therefore tests increasingly complex one-step synthetic scene prediction. Partial masking is not multi-frame occlusion memory; it does not test hidden-object persistence across multiple frames.
- The challenge measures performance only on these controlled synthetic scenes. It does not establish general reasoning, consciousness, broad real-world video understanding or video generation.
- The progressive curriculum is implemented and CI-guarded in source. A successful Android build and an on-device run are still required before it can be marked complete.
