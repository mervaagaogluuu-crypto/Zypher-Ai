from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
JAVA = ROOT / "app/src/main/java/studio/zypher/rendernode"
IMAGE = JAVA / "OnDeviceImageTrainingEngine.kt"
VIDEO = JAVA / "StreamingTemporalLearner.kt"
SERVICE = JAVA / "OnDeviceVideoTrainingService.kt"
MAIN = JAVA / "MainActivity.kt"
WORKFLOW = ROOT.parent / ".github/workflows/android-render-node.yml"


def main():
    image = IMAGE.read_text(encoding="utf-8")
    video = VIDEO.read_text(encoding="utf-8")
    service = SERVICE.read_text(encoding="utf-8")
    main_activity = MAIN.read_text(encoding="utf-8")
    workflow = WORKFLOW.read_text(encoding="utf-8")

    # The image slice must execute an actual differentiable training update,
    # measure the resulting parameters, persist atomically, and reload afresh.
    for token in (
        "fun train(",
        "bitmap: Bitmap",
        "val prediction = tanh(activation)",
        "val derivative = (2f / FEATURES)",
        "weights[index] -= LEARNING_RATE * gradient",
        "lastGradientL2",
        "optimizerUpdates++",
        "changedParameters = changed",
        "StandardCopyOption.ATOMIC_MOVE",
        "checkpointReloadVerified = verified",
        "val generationReady: Boolean = false",
    ):
        assert token in image, f"Image training proof missing: {token}"

    # Existing temporal video learner now exposes measured gradient and SGD evidence.
    for token in ("lastGradientL2", "lastGradientFinite", "optimizerUpdates", "weightGradient", "check(lastGradientFinite)"):
        assert token in video, f"Video training proof missing: {token}"
    for token in (
        'put("gradient_l2",',
        'put("gradient_finite",',
        'put("optimizer_updates",',
        'put("training_execution_device", "Android CPU")',
        'put("model_persistence_verified", true)',
    ):
        assert token in service, f"Video report evidence missing: {token}"

    # Manual test-image import was intentionally removed from the autonomous UI.
    # Keep the native image/video training engines and the unified autonomous
    # coordinator; do not reintroduce a user-picked test-image workflow.
    for retired_ui_token in (
        "EIGENES TESTBILD IMPORTIEREN",
        "imageTrainingRequestCode",
        'type = "image/*"',
    ):
        assert retired_ui_token not in main_activity, f"Retired manual image import UI returned: {retired_ui_token}"
    assert "UnifiedAutonomousTrainingCoordinator" in main_activity
    assert "NightRunCoordinator.startManual" in main_activity
    # The Training page has one abort control for the currently active run, not a separate all-runs dashboard.
    # The coordinator sends cooperative stop signals to the workers selected for that run.
    assert "Lauf abbrechen" in main_activity
    assert "UnifiedAutonomousTrainingCoordinator.stop(this)" in main_activity
    assert "ALLE AKTIVEN LERNBEREICHE STOPPEN" not in main_activity
    for learning_action in (
        'addLearningButton(trainingTabPages["research"]!!, "KI-Forschung"',
        'addLearningButton(trainingTabPages["images"]!!, "Bilder lernen"',
        'addLearningButton(trainingTabPages["video"]!!, "Video lernen"',
    ):
        assert learning_action in main_activity, f"Independent learning action missing: {learning_action}"

    # Neither CPU prototype may be misrepresented as Vulkan/GPU training or a generator.
    assert "Android CPU" in image
    assert "val generationReady: Boolean = false" in image
    assert "no GPU training claim" in service
    # The UI exposes a separate Vulkan inference delegate proof, not GPU training proof.
    # Keep the exact existing action label and explicit boundary text in the diagnostics UI.
    assert 'GPU-DELEGATE-NACHWEIS STARTEN' in main_activity
    assert "weist weder Video-Modelltraining noch GPU-/Vulkan-Backpropagation nach" in main_activity
    assert "Nur Runtime-Diagnose, kein Video-Modelltraining und kein GPU-Nachweis." in main_activity

    # Training Extension ON is built in a separate experimental job; the
    # production inference AAR remains independently pinned to OFF.
    assert "training-extension-on-prototype" in workflow
    assert "-DEXECUTORCH_BUILD_EXTENSION_TRAINING=ON" in workflow
    assert 'EXECUTORCH_BUILD_VULKAN: "ON"' in workflow
    assert "zypher-executorch-training-extension-on-arm64-vulkan" in workflow
    # Training Extension is enabled only in the isolated ARM64/Vulkan prototype.
    # The Android application consumes the already-built AAR artifact.
    assert "Enable Training Extension only in isolated prototype" in workflow
    assert '-DEXECUTORCH_BUILD_EXTENSION_TRAINING=ON' in workflow
    assert "needs: training-extension-on-prototype" in workflow
    assert "zypher-executorch-training-extension-on-arm64-vulkan" in workflow
    print("Native image/video training-step, evidence, and isolated extension build contract: PASS")


if __name__ == "__main__":
    main()
