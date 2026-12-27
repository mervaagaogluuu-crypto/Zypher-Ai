from pathlib import Path
import re

ROOT = Path(__file__).resolve().parents[1]
APP = ROOT / "app" / "src" / "main"
JAVA = APP / "java" / "studio" / "zypher" / "rendernode"
service = (JAVA / "OnDeviceVideoTrainingService.kt").read_text(encoding="utf-8")
main = (JAVA / "MainActivity.kt").read_text(encoding="utf-8")
gradle = (ROOT / "app" / "build.gradle.kts").read_text(encoding="utf-8")
manifest = (APP / "AndroidManifest.xml").read_text(encoding="utf-8")
workflow = (ROOT.parent / ".github" / "workflows" / "android-render-node.yml").read_text(encoding="utf-8")
icon = APP / "res" / "mipmap-anydpi-v26" / "ic_launcher.xml"
icon_round = APP / "res" / "mipmap-anydpi-v26" / "ic_launcher_round.xml"
foreground = APP / "res" / "drawable" / "zypher_icon_foreground.xml"
colors = APP / "res" / "values" / "colors.xml"

checks = {
    "Release metadata is validated by the central contract": "test_release_metadata_contract.py" in workflow,
    "mobile data consent is explicitly asked for each autonomous run": "Mobile Daten für diesen Lauf erlauben" in main and "android.widget.RadioGroup(this)" in main and "setView(networkDialogContent)" in main and "networkChoices.checkedRadioButtonId == mobileOption.id" in main and "setSingleChoiceItems(networkOptions" not in main,
    "mobile data and user-selected duration are passed to the foreground service": "EXTRA_ALLOW_MOBILE_DATA, allowMobileData" in main and "EXTRA_RUN_DURATION_MS, selectedMinutes.toLong() * 60_000L" in main and "EXTRA_ALLOW_MOBILE_DATA" in service,
    "cellular transport is rejected unless explicitly allowed": "TRANSPORT_CELLULAR" in service and "allowMobileData && onCellular" in service,
    "network policy is rechecked before every autonomous candidate": service.count("checkStreamingStorage(allowMobileData)") >= 2,
    "compact combined report reads the durable per-video checkpoint": "streaming-checkpoint.json" in main and "training_steps_after_clip" in main and "model_sha256_after" in main,
    "compact combined report displays model size, steps, parameter changes, hashes and validation": all(token in main for token in ["Modellgröße:", "Trainingsschritte gesamt:", "Parameter geändert", "Letzter Modellhash:", "model_delta_l2", "validation_loss_before", "validation_loss_after"]),
    "launcher manifest points to adaptive icon resources": 'android:icon="@mipmap/ic_launcher"' in manifest and 'android:roundIcon="@mipmap/ic_launcher_round"' in manifest,
    "adaptive launcher icon and violet Z foreground assets exist": icon.is_file() and icon_round.is_file() and foreground.is_file() and colors.is_file(),
    "CI runs the Core 0.21 contract": "test_core021_model_proof_mobile_data_icon.py" in workflow,
}
failed = [name for name, passed in checks.items() if not passed]
for name, passed in checks.items():
    print(("PASS" if passed else "FAIL") + " · " + name)
if failed:
    raise SystemExit("Core 0.21 model proof/mobile-data/icon contract failed: " + "; ".join(failed))
print(f"Core 0.21 contract PASS · {len(checks)} checks")
