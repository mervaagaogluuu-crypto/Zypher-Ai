#!/usr/bin/env python3
"""Historical contract for the archived Core 0.40 experiments 106–115."""
from pathlib import Path
import re

ROOT = Path(__file__).resolve().parents[1]
APP = ROOT / "app/src/main/java/studio/zypher/rendernode"
RUNNER = (ROOT / "docs/archive/Core040AdvancedExperimentRunner.kt.txt").read_text(encoding="utf-8")
ACTIVITY = (APP / "MainActivity.kt").read_text(encoding="utf-8")
ARCHIVE = (ROOT / "docs/archive/CORE_040_EXPERIMENTS_106_115.md").read_text(encoding="utf-8")

# Preserve the completed suite as historical source while keeping it out of the
# active Android source set and Training page.
assert 'continuous-learning-106-115' in RUNNER
assert 'continuous-learning-007-100' in RUNNER
assert 'independentHoldoutSeed' in RUNNER
assert 'checkpointReloadVerified' in RUNNER
assert 'THERMAL_STATUS_SEVERE' in RUNNER
assert 'Battery unter 15 %' in RUNNER
assert 'PARTIAL' in RUNNER and 'FAIL' in RUNNER and 'PASS' in RUNNER
assert 'not video generation' in RUNNER
assert 'synthetic 64×64 next-frame' in ARCHIVE
assert 'already been run and tested' in ARCHIVE or 'already been run' in ARCHIVE
assert 'EXPERIMENTE 106–115 STARTEN' not in ACTIVITY
assert 'EXPERIMENT-LAUF ABBRECHEN' not in ACTIVITY
assert 'Core040AdvancedExperimentRunner.run' not in ACTIVITY
assert not (APP / "Core040AdvancedExperimentRunner.kt").exists()

multipliers = [float(x) for x in re.findall(r'Stage\(\d+,\s*([0-9.]+),', RUNNER)]
assert len(multipliers) == 10, multipliers
assert multipliers[0] == 10.0
assert all(b > a for a, b in zip(multipliers, multipliers[1:])), multipliers
assert abs(multipliers[-1] - 384.43) < 0.02, multipliers[-1]
print("Archived Core 0.40 Experiments 106–115 contract: PASS")
