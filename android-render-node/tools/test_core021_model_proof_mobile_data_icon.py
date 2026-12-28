from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
APP = ROOT / "app" / "src" / "main"
JAVA = APP / "java" / "studio" / "zypher" / "rendernode"
service = (JAVA / "OnDeviceVideoTrainingService.kt").read_text(encoding="utf-8")
main = (JAVA / "MainActivity.kt").read_text(encoding="utf-8")
night_coordinator = (JAVA / "NightRunCoordinator.kt").read_text(encoding="utf-8")
unified_coordinator = (JAVA / "UnifiedAutonomousTrainingCoordinator.kt").read_text(encoding="utf-8")
manifest = (APP / "AndroidManifest.xml").read_text(encoding="utf-8")
workflow = (ROOT.parent / ".github" / "workflows" / "android-render-node.yml").read_text(encoding="utf-8")
icon = APP / "res" / "mipmap-anydpi-v26" / "ic_launcher.xml"
icon_round = APP / "res" / "mipmap-anydpi-v26" / "ic_launcher_round.xml"
foreground = APP / "res" / "drawable" / "zypher_icon_foreground.xml"
colors = APP / "res" / "values" / "colors.xml"

checks = {
    "Release metadata is validated by the central contract": "test_release_metadata_contract.py" in workflow,
    "autonomous run exposes Wi-Fi-only and explicit mobile-data choices, defaulting to Wi-Fi": (
        "Nur WLAN verwenden" in main
        and "Mobile Daten ausdrücklich erlauben" in main
        and "android.widget.RadioGroup(this)" in main
        and "isChecked = true" in main
        and "check(wifiOption.id)" in main
        and "networkChoices.checkedRadioButtonId == mobileOption.id" in main
    ),
    "selected network permission and duration reach the unified coordinator and all workers": (
        "NightRunCoordinator.startManual(" in main
        and "runVideo = videoChoice.isChecked" in main
        and "runResearch = researchChoice.isChecked" in main
        and "runImages = imageChoice.isChecked" in main
        and "runVideo: Boolean = true" in night_coordinator
        and "runResearch: Boolean = true" in night_coordinator
        and "runImages: Boolean = true" in night_coordinator
        and "runVideo = runVideo" in night_coordinator
        and "runResearch = runResearch" in night_coordinator
        and "runImages = runImages" in night_coordinator
        and "durationMs = duration" in night_coordinator
        and "allowMobileData = allowMobileData" in night_coordinator
        and "durationMs: Long" in unified_coordinator
        and ".putExtra(OnDeviceVideoTrainingService.EXTRA_ALLOW_MOBILE_DATA, allowMobileData)" in unified_coordinator
        and ".putExtra(ResearchRunService.EXTRA_ALLOW_MOBILE_DATA, allowMobileData)" in unified_coordinator
        and ".putExtra(AutonomousImageTrainingService.EXTRA_ALLOW_MOBILE_DATA, allowMobileData)" in unified_coordinator
        and ".putExtra(OnDeviceVideoTrainingService.EXTRA_RUN_DURATION_MS, safeDuration)" in unified_coordinator
        and "EXTRA_RUN_DURATION_MS" in service
    ),
    "cellular transport is rejected unless explicitly allowed": (
        "TRANSPORT_CELLULAR" in service and "allowMobileData && onCellular" in service
    ),
    "network policy is rechecked before autonomous candidates and downloads": (
        service.count("checkStreamingStorage(allowMobileData)") >= 3
    ),
    "trained weights are reloaded from disk and their persisted hash is compared with the trained hash": (
        'File(filesDir, "zypher-training/streaming-checkpoint.json")' in service
        and 'File(filesDir, "zypher-training")' in service
        and "StreamingTemporalLearner(File(filesDir, \"zypher-training\"))" in service
        and "persistedHash" in service
        and "persistedHash != modelDelta.afterSha256" in service
        and "persistedHash != delta.afterSha256" in service
        and "saveStreamingCheckpoint(checkpoint)" in service
        and '"model_persistence_verified"' in service
    ),
    "unified scientific report reads durable checkpoint and exposes model, learning and reload evidence": (
        'File(context.filesDir, "zypher-training/streaming-checkpoint.json")' in unified_coordinator
        and '"model_bytes"' in service
        and '"training_steps"' in service
        and '"model_changed_parameters_last_clip"' in service
        and '"model_parameter_count"' in service
        and '"model_delta_l2_last_clip"' in service
        and '"model_sha256"' in service
        and '"model_persistence_verified"' in service
        and '"modelBytes"' in unified_coordinator
        and '"modelSha256"' in unified_coordinator
        and '"checkpointReloadVerified"' in unified_coordinator
        and '"trainingStepsDelta"' in unified_coordinator
        and 'Parameteränderung letzter Clip:' in main
        and 'Checkpoint gespeichert/neugeladen:' in main
        and 'Modell-SHA-256:' in main
    ),
    "launcher manifest points to adaptive icon resources": (
        'android:icon="@mipmap/ic_launcher"' in manifest
        and 'android:roundIcon="@mipmap/ic_launcher_round"' in manifest
    ),
    "adaptive launcher icon and violet Z foreground assets exist": (
        icon.is_file() and icon_round.is_file() and foreground.is_file() and colors.is_file()
    ),
    "CI runs the active network, checkpoint and launcher regression contract": "test_core021_model_proof_mobile_data_icon.py" in workflow,
}
failed = [name for name, passed in checks.items() if not passed]
for name, passed in checks.items():
    print(("PASS" if passed else "FAIL") + " · " + name)
if failed:
    raise SystemExit("Active unified training/device-policy regression contract failed: " + "; ".join(failed))
print(f"Active unified training and device-policy contract PASS · {len(checks)} checks")
