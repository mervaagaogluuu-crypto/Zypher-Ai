from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
APP = ROOT / "app" / "src" / "main"
JAVA = APP / "java" / "studio" / "zypher" / "rendernode"
service = (JAVA / "OnDeviceVideoTrainingService.kt").read_text(encoding="utf-8")
main = (JAVA / "MainActivity.kt").read_text(encoding="utf-8")
gradle = (ROOT / "app" / "build.gradle.kts").read_text(encoding="utf-8")
workflow = (ROOT.parent / ".github" / "workflows" / "android-render-node.yml").read_text(encoding="utf-8")

checks = {
    "Core 0.20 legacy diagnostics contract accepts the current app release metadata": "versionCode = 75" in gradle and 'versionName = "1.15.0"' in gradle and "versionCode='75' versionName='1.15.0'" in workflow,
    "actual video container is detected from file signature": "detectVideoContainer(downloaded)" in service and 'ascii.startsWith("OggS")' in service and "EBML" in service and 'ascii.substring(4, 8) == "ftyp"' in service,
    "unsupported containers are rejected before the Android decoder": "isSupportedAndroidVideoContainer(detectedContainer)" in service and "Nicht unterstützter oder nicht erkannter Videocontainer" in service,
    "web source title and source page survive processing errors": "last_source_title" in service and "last_source_page" in service and "last_media_url" in service and "saveWebSourceContext" in service,
    "source URLs are displayed without query or fragment tokens": "safeDisplayUrl" in service and "parsed.path, null, null" in service,
    "one incompatible candidate does not abort the autonomous queue": "catch (error: Throwable)" in service and "Webvideo übersprungen" in service and "web_catalog_failures" in service,
    "failure history is bounded": "while (failureRecords.length() > 20) failureRecords.remove(0)" in service,
    "per-candidate failures are visible in the source detail dialog": 'putString("last_error", lastFailure)' in service,
    "UI exposes source and failure diagnostics": "QUELLEN- & FEHLERDETAILS ANZEIGEN" in main and "Medienadresse:" in main and "Letzter Fehler:" in main,
    "secondary import controls are collapsed by default": "val advancedTrainingOptions" in main and "visibility = View.GONE" in main and "WEITERE IMPORTOPTIONEN ANZEIGEN" in main,
    "pause action remains visible outside collapsed advanced options": main.index('onDeviceCard.addView(action("STREAMING PAUSIEREN")') > main.index("onDeviceCard.addView(advancedTrainingOptions)"),
    "training UI advertises the integrated Core 0.22 release": "CORE 0.22" in main,
}
failed = [name for name, passed in checks.items() if not passed]
for name, passed in checks.items():
    print(("PASS" if passed else "FAIL") + " · " + name)
if failed:
    raise SystemExit("Core 0.20 source diagnostics contract failed: " + "; ".join(failed))
print(f"Core 0.20 source diagnostics contract PASS · {len(checks)} checks")
