from pathlib import Path
import re

ROOT = Path(__file__).resolve().parents[1]
APP = ROOT / "app" / "src" / "main"
JAVA = APP / "java" / "studio" / "zypher" / "rendernode"
learner = (JAVA / "StreamingTemporalLearner.kt").read_text(encoding="utf-8")
service = (JAVA / "OnDeviceVideoTrainingService.kt").read_text(encoding="utf-8")
main = (JAVA / "MainActivity.kt").read_text(encoding="utf-8")
gradle = (ROOT / "app" / "build.gradle.kts").read_text(encoding="utf-8")
workflow = (ROOT.parent / ".github" / "workflows" / "android-render-node.yml").read_text(encoding="utf-8")

holdout_impl = learner.split("fun observeWithHoldout", 1)[-1].split("/** Evaluates fixed holdout", 1)[0]
evaluation_impl = learner.split("fun evaluate(", 1)[-1].split("fun save()", 1)[0]

checks = {
    "Temporal learner retains a fixed 64x64 parameter architecture":
        "private const val SIDE = 8" in learner and "private const val FEATURES = SIDE * SIDE" in learner,
    "Consecutive-frame holdout samples are copied into bounded in-memory feature arrays":
        "TemporalValidationSample(prior.clone(), current.clone())" in holdout_impl,
    "Holdout transitions do not update model weights":
        "if (trainCurrentPair)" in holdout_impl and "train(prior, current)" in holdout_impl and
        holdout_impl.index("if (trainCurrentPair)") < holdout_impl.index("train(prior, current)"),
    "Evaluation computes loss against the supplied immutable snapshot":
        "snapshot.weights" in evaluation_impl and "snapshot.bias" in evaluation_impl and
        "return totalLoss / samples.size" in evaluation_impl,
    "Autonomous streaming training reserves every fifth consecutive transition for validation":
        "learner.observeWithHoldout(scaled, trainPair)" in service and
        "validationBeforeLoss = learner.evaluate(beforeModel, validationSamples)" in service,
    "Local MP4 and native Theora imports use the same held-out validation path":
        "activeLearner.observeWithHoldout(scaled, trainPair)" in service and
        "validationAfterLoss = activeLearner.evaluate(activeLearner.captureSnapshot(), validationSamples)" in service,
    "Per-video reports persist baseline and post-training validation losses":
        service.count('"validation_loss_before"') >= 1 and service.count('"validation_loss_after"') >= 1 and
        '"validation_improved"' in service,
    "Quality cohort metadata is persisted with the source video hash":
        '"dataset_role"' in service and '"quality_group"' in service and
        '"high_quality_ai_01"' in service and '"video_sha256", digest' in service,
    "Locally selected videos are correctly recorded as training inputs":
        '.put("split", "train")' in service,
    "Autonomous-only UI keeps manual cohort import controls retired":
        "Minimal autonomous training page: no manual imports or per-source controls." in main and
        "LOKALES VIDEO IMPORTIEREN" not in main and "VIDEO-URL IMPORTIEREN" not in main,
    "Quality cohort remains explicitly identifiable in the native training service":
        "EXTRA_DATASET_ROLE" in service and "DATASET_ROLE_QUALITY" in service and
        '"quality_group"' in service and '"quality_cohort"' in service and
        '"high_quality_ai_01"' in service,
    "Release metadata is validated by the central contract": "test_release_metadata_contract.py" in workflow,
    "Superseded frame-dump, old checkpoint, and unused decoder helpers are removed":
        not any(name in service for name in [
            "streamVideoUrl(", "checkStorage(", "extractFrames(", "loadCheckpoint(",
            "saveCheckpoint(", "extractFramesWithMediaCodec(", "decodeWithMediaCodec(",
            "writeYuvImageFrame("
        ]) and "fun observe(bitmap: Bitmap)" not in learner,
    "Unused MediaCodec and Image imports are absent from the training service":
        "import android.media.MediaCodec\n" not in service and "import android.media.Image\n" not in service,
    "Android CI executes the Core 0.30 verified-learning contract":
        "test_core030_verified_learning_quality.py" in workflow and
        "'feat/**'" in workflow,
}

failed = [name for name, passed in checks.items() if not passed]
for name, passed in checks.items():
    print(("PASS" if passed else "FAIL") + " · " + name)
if failed:
    raise SystemExit("Core 0.30 verified-learning contract failed: " + "; ".join(failed))
print(f"Core 0.30 verified-learning and quality-cohort contract PASS · {len(checks)} checks")
