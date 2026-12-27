from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
KOTLIN = ROOT / "app/src/main/java/studio/zypher/rendernode/ZypherOnDeviceTrainingProbe.kt"
EXPORTER = Path(__file__).with_name("export_zypher_training_probe.py")
WORKFLOW = ROOT.parent / ".github/workflows/android-render-node.yml"

def main() -> None:
    kotlin = KOTLIN.read_text()
    exporter = EXPORTER.read_text()
    workflow = WORKFLOW.read_text()
    for token in [
        "TrainingModule.load", 'val method = "forward"', "executeForwardBackward", "namedParameters",
        "namedGradients", "SGD.create", "optimizer.step", "modelSha256",
        "diagnostic_training_runtime_passed", "does not prove video-model training",
    ]:
        assert token in kotlin, f"Android training probe is missing: {token}"
    for token in [
        "_export_forward_backward", "ExecutorchBackendConfig",
        "external_mutable_weights=False", "program.write_to_file", "diagnostic-only",
    ]:
        assert token in exporter, f"Training probe exporter is missing: {token}"
    assert "export_zypher_training_probe.py" in workflow
    assert "zypher_training_probe.pte" in workflow
    assert "python train_zypher_video_v001.py" not in workflow, "Retired legacy video trainer must not be reintroduced"
    print("Core 0.45 on-device ExecuTorch training probe contract: PASS")

if __name__ == "__main__":
    main()
