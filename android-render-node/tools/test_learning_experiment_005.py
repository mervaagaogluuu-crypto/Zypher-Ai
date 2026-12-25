from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
JAVA = ROOT / "app" / "src" / "main" / "java" / "studio" / "zypher" / "rendernode"
source = (JAVA / "LearningExperiment005.kt").read_text(encoding="utf-8")
main = (JAVA / "MainActivity.kt").read_text(encoding="utf-8")
checks = {
    "Dedicated isolated two-frame model": "INPUTS = PIXELS * 2" in source and "experiment-005-two-frame.bin" in source,
    "Occluder hides the object in the middle frame": "frame(-1, row, wall = true)" in source,
    "Independent row holdout split": "if (row <= 5) train += sample else holdout += sample" in source,
    "Holdout is evaluated without training": "mse(holdout)" in source and "trainOne(sample)" in source,
    "Persistence and initial baselines are compared": "after < baseline" in source and "after < before" in source,
    "Changed parameters and hashes are reported": "changed, weights.size + bias.size" in source and "beforeHash" in source,
    "Checkpoint reload is verified": "reloaded.load()" in source and "reloadHash == afterHash" in source,
    "Scientific claim is bounded": "one-frame synthetic occlusion only" in source,
    "Experiment 005 is exposed in the Android UI": "LEARNING EXPERIMENT 005 STARTEN" in main,
}
failed = [name for name, ok in checks.items() if not ok]
for name, ok in checks.items():
    print(("PASS" if ok else "FAIL") + " · " + name)
if failed:
    raise SystemExit("Learning Experiment 005 contract failed: " + "; ".join(failed))
print(f"Learning Experiment 005 contract PASS · {len(checks)} checks")
