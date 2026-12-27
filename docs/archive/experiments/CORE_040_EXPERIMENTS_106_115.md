# Zypher AI Core 0.40 · Experiments 106–115

## Status and scope

This document defines the next ten experiments after 101–105. It is an implementation and acceptance specification, not a claim that the experiments have already run or passed. The runner must be implemented on-device, with CI contract coverage, before any result is reported. The suite extends the existing learner only where its actual capabilities support the task; it must not relabel synthetic prediction as general video understanding or generation.

All runs start from a verified copy of the latest 101–105 continuation checkpoint. The original checkpoint, reports, and GPU Core 0.06 proof are immutable inputs and must never be overwritten. Use a new isolated directory:
`filesDir/zypher-training/experiments/continuous-learning-106-115`.
Persist stage-level and cumulative JSON reports, seeds, configuration, metrics, before/after hashes, parameter deltas, runtime/backend traces, and checkpoint reload verification. Holdout/test data must be generated from independent seed namespaces and must never update weights.

## Difficulty calibration

"10× harder" is defined as a measurable synthetic workload budget, not a claim that model intelligence or real-world difficulty has a universal numeric scale.

- Experiment 105 is the reference workload unit (1.0×).
- Experiment 106 targets a calibrated workload budget of at least 10.0× Experiment 105.
- Each following stage increases the target workload budget by 1.5× over the preceding stage. Experiment 115 therefore targets approximately 384.43× the reference budget (10.0 × 1.5^9).
- The budget is calculated from a documented composite of valid training transitions, active objects, trajectory horizon, occlusion/interference events, independent motion factors, and temporal context length. Publish each component and the normalized total in the report.
- Do not achieve the multiplier by simply repeating identical samples. Increase independent combinations, trajectory diversity, and held-out generalization demands.
- The runner must estimate memory, thermal headroom, battery, and runtime before each stage; process bounded chunks; checkpoint between chunks; and stop safely with a partial report if device limits are reached. Never silently lower the requested difficulty. A capped/incomplete stage is PARTIAL, not PASS.

## Progressive curriculum

| Experiment | Target workload vs. 105 | New challenge |
|---|---:|---|
| 106 | 10.00× | Large compositional scene: many independently moving objects, mixed speeds and directions, interactions, and unseen object combinations |
| 107 | 15.00× | Long-horizon trajectories with acceleration, deceleration, reversals, and independently held-out motion schedules |
| 108 | 22.50× | Partial and prolonged occlusion, reappearance, crossing trajectories, and identity-preserving tracking |
| 109 | 33.75× | Dense multi-agent interactions, near-collisions, collisions, obstacle avoidance, and simultaneous motion rules |
| 110 | 50.63× | Camera transforms: pan, zoom, translation, scale changes, and moving objects in camera-relative coordinates |
| 111 | 75.94× | Multi-scale scenes and parallax: foreground/background layers, depth ordering, and independently moving camera and layers |
| 112 | 113.91× | Temporal context stress: delayed effects, recurring objects, event order, and dependencies spanning long frame gaps |
| 113 | 170.86× | Distribution shift: unseen combinations of shapes, speeds, scene density, camera motion, occlusion and interaction rules |
| 114 | 256.29× | Robustness and adversarial stress: noisy frames, missing frames, variable frame intervals, distractors, and controlled corruption |
| 115 | 384.43× | Integrated capstone: combine all prior factors with unseen compositions and long-horizon held-out sequences |

The multipliers are workload targets relative to Experiment 105, not expected accuracy gains. If the device cannot safely complete a stage, retain the exact target in the report and mark it PARTIAL; do not reduce it and call it a pass.

## Evaluation and pass criteria

Each stage must:
1. Train only on its training partition and evaluate on fixed, independent holdout sequences.
2. Report pre/post MSE, persistence and zero baselines, per-factor breakdowns, parameter count and changed-parameter count, L2 delta, training steps, elapsed time, peak memory, battery and thermal observations.
3. Include ablations where applicable (for example with/without camera motion or occlusion) so a score cannot hide a failed capability behind easy samples.
4. Beat its pre-training holdout loss and the relevant baseline on the pre-registered primary metric, without a material regression on the pooled prior-stage holdout. Define tolerances in code before execution.
5. Save atomically and reload to an identical SHA-256 hash. Verify the source checkpoint hash is unchanged.
6. Record backend per operation. CPU/Vulkan comparisons must be numerically checked; report GPU delegate execution only when ETDump contains matching delegate, Vulkan graph, execute, and kernel-dispatch evidence. The existing Core 0.06 GPU proof is not evidence that this learner or the trained checkpoint ran on Vulkan.
7. Emit PASS, FAIL, or PARTIAL per stage and for the suite. No aggregate PASS if any mandatory stage is partial or failed.

## Architectural honesty and safety gates

The current 64-to-64 next-frame learner is a small proof-of-concept. Before implementing stages whose demands exceed that architecture (long temporal context, camera compensation, multi-scale layers, robust variable-rate sequences), first add and independently validate the required model capability. Do not simulate unsupported memory or depth reasoning with labels alone. If a capability requires a model upgrade, version it, preserve the prior checkpoint, and run a controlled migration/compatibility test.

These experiments remain synthetic diagnostics. They do not constitute a generative video model, prompt conditioning, character identity generation, photorealistic synthesis, or proof of real-world understanding. The separate video-generation architecture and first original action-scene prototype remain subsequent development work.

## Public APK and archive policy

The 106–115 runner must be a deliberate, clearly labelled advanced validation workflow, not an always-on training task. It must not run automatically during the nightly 00:00–06:00 workflow. Provide explicit user start/stop, progress, thermal/battery safeguards, and resumable stage checkpoints. Keep completed experiment source and reports archived and out of the public APK once their required evidence is preserved, unless a specific regression workflow needs them. Never delete existing 001–105 checkpoints or reports.


## Transition accounting correction

The on-device learner returns no validation-sample object for a training pair; that return value is reserved for holdout observations. The runner therefore counts completed training transitions from the measured delta in `trainingSteps`, and reports the number of frames presented plus the counting basis. This prevents successful training pairs from being misreported as zero completed transitions.

The arbitrary 12,000-transition per-stage cap has been removed. Each stage attempts its full declared transition workload and checkpoints every 128 transitions. During processing, the runner rechecks battery/power-save state, thermal status, and Android low-memory state at each checkpoint boundary. User cancellation and these device-protection gates may stop a stage safely; the exact requested target and actual completed count remain in the report, and incomplete work is marked `PARTIAL`. No fixed replacement transition cap is applied. A `PARTIAL` stage does not suppress diagnostics for later stages; a hard `FAIL` still stops the dependent curriculum. The workload is still the declared curriculum target, not an infinite loop.


## Explicit shared night-run consent

The nightly video-learning and public-AI-research tasks are enabled together through one in-app confirmation. The user's consent is persisted in the night-run preferences and is not requested again on each night or app launch. If consent is absent, scheduling and start actions are disabled. The user can deactivate the shared schedule from the same control. The nightly window remains 00:00–06:00 Europe/Berlin, and only that shared run is eligible for the combined morning report. On app replacement, the boot/package receiver re-arms the schedule and attempts to resume a still-running night session when one or both foreground services are no longer active. Resume reuses the original shared run ID and start timestamp, restarts only unfinished tasks, and throttles repeat attempts. Android foreground-service launch restrictions and OEM background policies still require CI plus real-device update/reboot tests before release.


## Historical result recovery and Experiment 114

The previously recorded device run reported that Experiment 114 worsened its held-out MSE. This is a regression, not a pass, and must remain visible in the stage report. No numeric loss values are stated here because the original report values have not been independently re-read in this change.

The runner now reconstructs its cumulative suite from the already persisted per-stage JSON files before scheduling any work. A stage with an existing report is treated as already executed and is not silently run again. The suite report distinguishes:
- `executedExperimentIds`: a stage has a persisted result, regardless of outcome;
- `completedExperimentIds`: a stage reached a terminal PASS or FAIL result;
- `passedExperimentIds`, `failedExperimentIds`, and `partialExperimentIds`: the actual outcome classes.

A prior FAIL remains a suite FAIL and blocks dependent stages that have not yet run. A PARTIAL remains visible as partial and is not misrepresented as completed. The runner preserves prior stage JSON files and checkpoint contents; it does not rewrite Experiment 114 as a success or rerun 106–115 merely to populate the summary. If a persisted report is absent, the runner cannot infer a historical result and will report only what is verifiably present.

This is result-accounting and recovery work, not a new scientific validation. The historical Experiment 114 regression still requires a separately designed model/data correction and a new, explicitly versioned evaluation before that capability can be called improved.
