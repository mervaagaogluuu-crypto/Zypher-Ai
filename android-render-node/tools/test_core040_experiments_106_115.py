#!/usr/bin/env python3
"""Static contract tests for the on-device Core 0.40 advanced experiment runner."""
from pathlib import Path
import re

ROOT = Path(__file__).resolve().parents[1]
APP = ROOT / "app/src/main/java/studio/zypher/rendernode"
RUNNER = (APP / "Core040AdvancedExperimentRunner.kt").read_text(encoding="utf-8")
ACTIVITY = (APP / "MainActivity.kt").read_text(encoding="utf-8")
SPEC = (ROOT / "docs/CORE_040_EXPERIMENTS_106_115.md").read_text(encoding="utf-8")
META = (ROOT / "release.properties").read_text(encoding="utf-8")

assert "APP_VERSION=1.34.0" in META
assert "VERSION_CODE=93" in META
assert "CORE_VERSION=0.41" in META
assert 'continuous-learning-106-115' in RUNNER
assert 'continuous-learning-007-100' in RUNNER
assert 'independentHoldoutSeed' in RUNNER
assert 'checkpointReloadVerified' in RUNNER
# Training observations return null by design; completed pairs must be counted from
# the learner's training-step delta, not from the holdout sample return value.
assert 'val transitions = (learner.trainingSteps - stepsBefore)' in RUNNER
assert 'if (sample != null) { transitions++' not in RUNNER
assert 'framesPresented' in RUNNER
assert 'transitionCountBasis' in RUNNER
assert 'val requestedFrames = requestedTransitions + 1' in RUNNER
assert 'for (index in 0 until requestedFrames)' in RUNNER
assert '.put("requestedFrames", requestedFrames)' in RUNNER
assert 'N transitions require N+1 frames' in RUNNER
assert '12000' not in RUNNER
assert 'partialStopReason' in RUNNER
assert 'NACHTLAUF AKTIVIEREN' in ACTIVITY
assert 'Beide Aufgaben aktivieren' in ACTIVITY
assert 'putBoolean("enabled", true)' in ACTIVITY
COORDINATOR = (APP / "NightRunCoordinator.kt").read_text(encoding="utf-8")
assert 'resumeExisting = true' in COORDINATOR
assert 'putLong("resume_attempt_at", nowMillis)' in COORDINATOR
assert 'NightRunCoordinator.schedule(context, startIfInWindow = true)' in COORDINATOR
# PARTIAL stages must not prevent diagnostics for later stages 107–115.
assert 'if (status == "FAIL") break' in RUNNER
assert 'if (status != "PASS") break' not in RUNNER
assert 'Thermal' in RUNNER or 'THERMAL_STATUS_SEVERE' in RUNNER
assert 'Battery unter 15 %' in RUNNER
assert 'PARTIAL' in RUNNER and 'FAIL' in RUNNER and 'PASS' in RUNNER
assert 'EXPERIMENTE 106–115 STARTEN' in ACTIVITY
assert 'LETZTEN EXPERIMENTBERICHT KOPIEREN' in ACTIVITY
assert 'suite-latest.json' in ACTIVITY
assert 'Experimentbericht kopiert' in ACTIVITY
assert 'EXPERIMENT-LAUF ABBRECHEN' in ACTIVITY
assert 'Core040AdvancedExperimentRunner.run' in ACTIVITY
assert 'not video generation' in RUNNER
assert 'do not constitute a generative video model' in SPEC

multipliers = [float(x) for x in re.findall(r'Stage\(\d+,\s*([0-9.]+),', RUNNER)]
assert len(multipliers) == 10, multipliers
assert multipliers[0] == 10.0
assert all(b > a for a, b in zip(multipliers, multipliers[1:])), multipliers
assert abs(multipliers[-1] - 384.43) < 0.02, multipliers[-1]
print("Core 0.40 Experiments 106–115 contract: PASS")
