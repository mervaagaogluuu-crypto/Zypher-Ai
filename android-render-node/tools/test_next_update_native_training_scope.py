from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
DOC = ROOT / "docs/NEXT_UPDATE_NATIVE_IMAGE_VIDEO_TRAINING.md"
WORKFLOW = ROOT.parent / ".github/workflows/android-render-node.yml"
VIDEO_SERVICE = ROOT / "app/src/main/java/studio/zypher/rendernode/OnDeviceVideoTrainingService.kt"
VIDEO_INFERENCE = ROOT / "app/src/main/java/studio/zypher/rendernode/ZypherVideoInferenceEngine.kt"
PY_TRAINER = ROOT / "tools/train_zypher_video_v001.py"


def main():
    doc = DOC.read_text(encoding="utf-8")
    workflow = WORKFLOW.read_text(encoding="utf-8")
    service = VIDEO_SERVICE.read_text(encoding="utf-8")
    inference = VIDEO_INFERENCE.read_text(encoding="utf-8")
    trainer = PY_TRAINER.read_text(encoding="utf-8")

    required_sections = [
        "Workstream A — Native on-device video model",
        "Workstream B — Native on-device image model",
        "Workstream C — GPU training feasibility on Adreno 840",
        "Workstream D — Data ingestion, learning proof and diagnostics",
        "Workstream E — Autonomous schedule and update resilience",
        "Workstream F — Quality, diversity and release gates",
        "Workstream G — UI and compatibility",
        "Required CI contract coverage",
    ]
    for section in required_sections:
        assert section in doc, f"Missing required scope section: {section}"

    # Guard against confusing the existing diagnostic inference result with training.
    # Training Extension is intentionally ON only in the isolated ARM64/Vulkan
    # prototype. The Android app consumes that verified AAR as an artifact;
    # requiring the global workflow flag to be OFF would contradict this design.
    assert "Enable Training Extension only in isolated prototype" in workflow
    assert '-DEXECUTORCH_BUILD_EXTENSION_TRAINING=ON' in workflow
    assert "needs: training-extension-on-prototype" in workflow
    assert "zypher-executorch-training-extension-on-arm64-vulkan" in workflow
    assert "StreamingTemporalLearner" in service
    assert "fun generate(" in inference
    assert "loss.backward()" in trainer
    assert "optimizer.step()" in trainer
    assert "desktop PyTorch" in doc
    assert "not sufficient" in doc
    assert "backward/gradient and weight-update" in doc
    print("Native image/video training scope and current GPU-training gap contract: PASS")


if __name__ == "__main__":
    main()
