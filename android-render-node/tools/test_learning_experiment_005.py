from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
JAVA = ROOT / "app" / "src" / "main" / "java" / "studio" / "zypher" / "rendernode"
source = (ROOT / "docs" / "archive" / "experiments" / "LearningExperiment005.kt").read_text(encoding="utf-8")
main = (JAVA / "MainActivity.kt").read_text(encoding="utf-8")
checks = {
    "Dedicated temporal patch model uses two frames": "PATCH = 5 * 5 * 2" in source and "experiment-005-spatiotemporal.bin" in source,
    "Opaque wall hides the object in the middle frame": "frame(-1, row, true)" in source,
    "Spatially shared local patch supports unseen-row transfer": "private fun patch(" in source and "weights = FloatArray(PATCH)" in source,
    "Rows six and seven are independent holdout trajectories": "if (row <= 5) training += sample else holdout += sample" in source,
    "Holdout evaluation does not update weights": "mse(holdout)" in source and "for (sample in training) train(sample)" in source,
    "Persistence and initial baselines are compared": "after < baseline" in source and "after < before" in source,
    "Changed parameters and SHA-256 hashes are reported": "changed, weights.size + 1" in source and "beforeHash" in source,
    "Checkpoint reload is verified exactly": "restored.load()" in source and "reloadHash == afterHash" in source,
    "Scientific claim is bounded": "one-frame synthetic occlusion only" in source,
    "Experiment 005 source is archived outside the Android app": (ROOT / "docs" / "archive" / "experiments" / "LearningExperiment005.kt").is_file() and not (JAVA / "LearningExperiment005.kt").exists(),
    "Experiment 005 is not exposed in the public Android UI": "LEARNING EXPERIMENT 005 STARTEN" not in main,
}
failed = [name for name, ok in checks.items() if not ok]
for name, ok in checks.items():
    print(("PASS" if ok else "FAIL") + " · " + name)
if failed:
    raise SystemExit("Learning Experiment 005 contract failed: " + "; ".join(failed))
print(f"Learning Experiment 005 contract PASS · {len(checks)} checks")
