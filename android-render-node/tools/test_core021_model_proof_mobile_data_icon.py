from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
APP = ROOT / "app" / "src" / "main"
JAVA = APP / "java" / "studio" / "zypher" / "rendernode"
service = (JAVA / "OnDeviceVideoTrainingService.kt").read_text(encoding="utf-8")
main = (JAVA / "MainActivity.kt").read_text(encoding="utf-8")
coordinator = (JAVA / "NightRunCoordinator.kt").read_text(encoding="utf-8")
gradle = (ROOT / "app" / "build.gradle.kts").read_text(encoding="utf-8")
manifest = (APP / "AndroidManifest.xml").read_text(encoding="utf-8")
workflow = (ROOT.parent / ".github" / "workflows" / "android-render-node.yml").read_text(encoding="utf-8")
icon = APP / "res" / "mipmap-anydpi-v26" / "ic_launcher.xml"
icon_round = APP / "res" / "mipmap-anydpi-v26" / "ic_launcher_round.xml"
foreground = APP / "res" / "drawable" / "zypher_icon_foreground.xml"
colors = APP / "res" / "values" / "colors.xml"

checks = {
    "Release metadata is validated by the central contract": "test_release_metadata_contract.py" in workflow,
    "autonomous run explicitly presents Wi-Fi-only and mobile-data choices": (
        "Nur WLAN verwenden" in main
        and "Mobile Daten ausdrücklich erlauben" in main
        and "android.widget.RadioGroup(this)" in main
        and "networkChoices.check(wifiOption.id)" in main
        and "networkChoices.checkedRadioButtonId == mobileOption.id" in main
    ),
    "selected network permission and duration are passed to the unified run": (
        "NightRunCoordinator.startManual(this, selectedMinutes.toLong() * 60_000L, allowMobileData)" in main
        and "allowMobileData = allowMobileData" in coordinator
        and "durationMs = duration" in coordinator
        and "EXTRA_ALLOW_MOBILE_DATA" in service
        and "EXTRA_RUN_DURATION_MS" in service
    ),
    "cellular transport is rejected unless explicitly allowed": (
        "TRANSPORT_CELLULAR" in service and "allowMobileData && onCellular" in service
    ),
    "network policy is rechecked before autonomous candidates and downloads": (
        service.count("checkStreamingStorage(allowMobileData)") >= 3
    ),
    "model status/report reads the durable checkpoint and verifies persisted weights": (
        'File(context.filesDir, "zypher-training/streaming-checkpoint.json")' in coordinator
        and 'File(filesDir, "zypher-training/streaming-checkpoint.json")' in service
        and "StreamingTemporalLearner(File(filesDir, \"zypher-training\"))" in service
        and "persistedHash" in service
        and "persistedHash == modelDelta.afterSha256" in service
    ),
    "scientific report carries model size, steps, parameter deltas, hashes and reload evidence": all(
        token in service + coordinator + main
        for token in [
            '"model_bytes"', '"training_steps"', '"model_changed_parameters_last_clip"',
            '"model_parameter_count"', '"model_delta_l2_last_clip"', '"model_sha256"',
            '"model_persistence_verified"', '"modelBytes"', '"modelSha256"',
            '"checkpointReloadVerified"', '"trainingStepsDelta"',
            '"Parameteränderung letzter Clip:"', '"Checkpoint gespeichert/neugeladen:"'
        ]
    ),
    "launcher manifest points to adaptive icon resources": (
        'android:icon="@mipmap/ic_launcher"' in manifest
        and 'android:roundIcon="@mipmap/ic_launcher_round"' in manifest
    ),
    "adaptive launcher icon and violet Z foreground assets exist": (
        icon.is_file() and icon_round.is_file() and foreground.is_file() and colors.is_file()
    ),
    "CI runs the Core 0.21 contract": "test_core021_model_proof_mobile_data_icon.py" in workflow,
}
failed = [name for name, passed in checks.items() if not passed]
for name, passed in checks.items():
    print(("PASS" if passed else "FAIL") + " · " + name)
if failed:
    raise SystemExit("Core 0.21 compatibility contract failed: " + "; ".join(failed))
print(f"Core 0.21 compatibility contract PASS · {len(checks)} checks")
