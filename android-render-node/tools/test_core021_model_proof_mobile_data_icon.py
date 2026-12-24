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
    "Core 0.21 app version metadata is consistent": bool(re.search(r"\bversionCode\s*=\s*75\b", gradle)) and bool(re.search(r'\bversionName\s*=\s*"1\.15\.0"', gradle)) and bool(re.search(r"""versionCode=['"]75['"]\s+versionName=['"]1\.15\.0['"]""", workflow)),
    "mobile data consent is explicitly asked for each autonomous run": "Mobile Daten für diesen Lauf erlauben" in main and "android.widget.RadioGroup(this)" in main and "setView(networkDialogContent)" in main and "networkChoices.checkedRadioButtonId == mobileOption.id" in main and "setSingleChoiceItems(networkOptions" not in main,
    "mobile data and user-selected duration are passed to the foreground service": "EXTRA_ALLOW_MOBILE_DATA, allowMobileData" in main and "EXTRA_RUN_DURATION_MS, selectedMinutes.toLong() * 60_000L" in main and "EXTRA_ALLOW_MOBILE_DATA" in service,
    "cellular transport is rejected unless explicitly allowed": "TRANSPORT_CELLULAR" in service and "allowMobileData && onCellular" in service,
    "network policy is rechecked before every autonomous candidate": service.count("checkStreamingStorage(allowMobileData)") >= 2,
    "model status reads the durable checkpoint and reloads the learner": "streaming-checkpoint.json" in main and 'StreamingTemporalLearner(File(filesDir, "zypher-training"))' in main,
    "model status displays size, steps, parameter changes, hashes and reload verification": all(token in main for token in ["Modellgröße:", "Trainingsschritte:", "Veränderte Parameter", "Gespeicherter Modellhash:", "Hash nach erneutem Laden:", "Wiederherstellung geprüft:"]),
    "launcher manifest points to adaptive icon resources": 'android:icon="@mipmap/ic_launcher"' in manifest and 'android:roundIcon="@mipmap/ic_launcher_round"' in manifest,
    "adaptive launcher icon and violet Z foreground assets exist": icon.is_file() and icon_round.is_file() and foreground.is_file() and colors.is_file(),
    "CI runs the Core 0.21 contract": "test_core021_model_proof_mobile_data_icon.py" in workflow and "fix/1.14.1-core-021-mobile-consent-dialog" in workflow,
}
failed = [name for name, passed in checks.items() if not passed]
for name, passed in checks.items():
    print(("PASS" if passed else "FAIL") + " · " + name)
if failed:
    raise SystemExit("Core 0.21 model proof/mobile-data/icon contract failed: " + "; ".join(failed))
print(f"Core 0.21 contract PASS · {len(checks)} checks")
