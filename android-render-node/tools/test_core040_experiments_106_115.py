#!/usr/bin/env python3
"""Static contract tests for the on-device Core 0.40 advanced experiment runner."""
from pathlib import Path
import re

ROOT = Path(__file__).resolve().parents[1]
APP = ROOT / "app/src/main/java/studio/zypher/rendernode"
RUNNER_PATH = ROOT.parent / "docs/archive/experiments/Core040AdvancedExperimentRunner.kt.txt"
RUNNER = RUNNER_PATH.read_text(encoding="utf-8")
ACTIVITY = (APP / "MainActivity.kt").read_text(encoding="utf-8")
SPEC = (ROOT.parent / "docs/archive/experiments/CORE_040_EXPERIMENTS_106_115.md").read_text(encoding="utf-8")
META = (ROOT / "release.properties").read_text(encoding="utf-8")

# This contract protects the Core 0.40 experiment runner, not a particular app
# release. Parse metadata for validity without pinning it to the old 1.34.0 build.
metadata = dict(
    line.split("=", 1)
    for line in META.splitlines()
    if "=" in line and not line.lstrip().startswith("#")
)
assert re.fullmatch(r"\d+\.\d+\.\d+", metadata.get("APP_VERSION", ""))
assert int(metadata.get("VERSION_CODE", "0")) > 0
assert re.fullmatch(r"\d+\.\d+", metadata.get("CORE_VERSION", ""))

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
# Prior stage reports are recovered and not executed again. Execution, completion,
# pass, fail and partial are separate facts in the cumulative suite report.
assert 'experiment-${stage.id}.json' in RUNNER
assert 'executedIds.add(stage.id)' in RUNNER
assert 'if (stage.id in executedIds) continue' in RUNNER
assert 'passedExperimentIds' in RUNNER
assert 'failedExperimentIds' in RUNNER
assert 'partialExperimentIds' in RUNNER
assert 'executedExperimentIds' in RUNNER
assert 'failedIds.isNotEmpty() -> "FAIL"' in RUNNER
assert 'completedIds.size < stages.size -> "PARTIAL"' in RUNNER
assert 'reports.put(priorReport)' in RUNNER

# The shared nightly run is default-on; it no longer has a separate activation
# switch. Keep the experiment contract aligned with the current navigation/UI.
assert 'NACHTLAUF AKTIVIEREN' not in ACTIVITY
assert 'Beide Aufgaben aktivieren' not in ACTIVITY
COORDINATOR = (APP / "NightRunCoordinator.kt").read_text(encoding="utf-8")
assert 'getBoolean("enabled", true)' in COORDINATOR
assert 'resumeExisting = true' in COORDINATOR
assert 'putLong("resume_attempt_at", nowMillis)' in COORDINATOR
assert 'NightRunCoordinator.schedule(context, startIfInWindow = true)' in COORDINATOR

# PARTIAL stages must not prevent diagnostics for later stages 107–115.
assert 'if (status == "FAIL") break' in RUNNER
assert 'if (status != "PASS") break' not in RUNNER
assert 'Thermal' in RUNNER or 'THERMAL_STATUS_SEVERE' in RUNNER
assert 'Battery unter 15 %' in RUNNER
assert 'PARTIAL' in RUNNER and 'FAIL' in RUNNER and 'PASS' in RUNNER
assert RUNNER_PATH.is_file()
assert not (APP / "Core040AdvancedExperimentRunner.kt").exists()
assert 'EXPERIMENTE 106–115 STARTEN' not in ACTIVITY
assert 'LETZTEN EXPERIMENTBERICHT KOPIEREN' not in ACTIVITY
assert 'EXPERIMENT-LAUF ABBRECHEN' not in ACTIVITY
assert 'Core040AdvancedExperimentRunner.run' not in ACTIVITY
assert 'suite-latest.json' in RUNNER
assert 'Experimentbericht kopiert' not in ACTIVITY
assert 'not video generation' in RUNNER
assert 'do not constitute a generative video model' in SPEC

multipliers = [float(x) for x in re.findall(r'Stage\(\d+,\s*([0-9.]+),', RUNNER)]
assert len(multipliers) == 10, multipliers
assert multipliers[0] == 10.0
assert all(b > a for a, b in zip(multipliers, multipliers[1:])), multipliers
assert abs(multipliers[-1] - 384.43) < 0.02, multipliers[-1]
print("Core 0.40 Experiments 106–115 contract: PASS")
