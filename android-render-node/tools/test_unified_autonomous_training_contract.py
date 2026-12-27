from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
JAVA = ROOT / "app/src/main/java/studio/zypher/rendernode"
COORDINATOR = (JAVA / "UnifiedAutonomousTrainingCoordinator.kt").read_text(encoding="utf-8")
IMAGE = (JAVA / "AutonomousImageTrainingService.kt").read_text(encoding="utf-8")
VIDEO = (JAVA / "OnDeviceVideoTrainingService.kt").read_text(encoding="utf-8")
NIGHT = (JAVA / "NightRunCoordinator.kt").read_text(encoding="utf-8")
ACTIVITY = (JAVA / "MainActivity.kt").read_text(encoding="utf-8")
MANIFEST = (ROOT / "app/src/main/AndroidManifest.xml").read_text(encoding="utf-8")
RESEARCH = (JAVA / "ResearchRunService.kt").read_text(encoding="utf-8")


def require(source: str, tokens: tuple[str, ...], label: str) -> None:
    for token in tokens:
        assert token in source, f"{label}: missing {token!r}"


def main() -> None:
    require(COORDINATOR, (
        "MAX_MEDIA_BYTES = 2L * 1024L * 1024L * 1024L",
        "consumeMediaBytes",
        "OnDeviceVideoTrainingService.EXTRA_AUTONOMOUS_CATALOG",
        "ResearchRunService.ACTION_START",
        "AutonomousImageTrainingService.ACTION_START",
        "writeCompactReport",
        "tryFinalizeManual",
        "MAX_MEDIA_BYTES - used",
        "EXTRA_ALLOW_MOBILE_DATA, allowMobileData",
        '"imageGeneration", "BLOCKED"',
        '"videoGeneration", "BLOCKED"',
    ), "unified coordinator")
    require(IMAGE, (
        "https://commons.wikimedia.org/w/api.php",
        "LicenseShortName",
        "startsWith(\"CC0\")",
        "startsWith(\"CC BY-SA\")",
        "consumeMediaBytes",
        "OnDeviceImageTrainingEngine",
        "temp.delete()",
        "tempDir.listFiles()?.forEach { it.delete() }",
        "generationReady",
        "allowMobile && caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)",
    ), "autonomous image worker")
    require(VIDEO, (
        "UnifiedAutonomousTrainingCoordinator.consumeMediaBytes",
        "Gemeinsames 2-GiB-Downloadlimit",
        "partial.delete()",
        "downloaded.delete()",
        "processPublicWebVideo(candidate.mediaUrl, false, candidate, allowMobileData)",
        "if (catalogCandidate != null) checkStreamingStorage(allowMobileData)",
    ), "video worker budget, cleanup and mobile-data consent")
    require(RESEARCH, (
        "EXTRA_RUN_ID",
        "runPrefs.edit().putString(\"run_id\", runId)",
        "UnifiedAutonomousTrainingCoordinator.tryFinalizeManual",
        "networkAllowed(allowMobileData)",
        "TRANSPORT_CELLULAR",
    ), "research worker lifecycle")
    require(NIGHT, (
        "UnifiedAutonomousTrainingCoordinator.start(",
        "UnifiedAutonomousTrainingCoordinator.writeCompactReport",
    ), "night/manual coordinator integration")
    require(ACTIVITY, (
        "AKTIVES LERNEN ÜBER NACHT",
        "AUTONOMES LERNEN · MANUELL",
        "AUTONOMES LERNEN STARTEN",
        "Videotraining",
        "KI-Forschung",
        "Bildtraining",
        "MODELLDATEN ANZEIGEN",
        "Gemeinsames Downloadbudget:",
        "UnifiedAutonomousTrainingCoordinator.stop(this)",
        "ABSCHLUSSBERICHT ANZEIGEN · KOPIEREN",
    ), "separate overnight, manual and model-data Training UI")
    for forbidden in (
        "ÖFFENTLICHE WEB-VIDEO-URL IMPORTIEREN",
        "EIGENES TESTVIDEO IMPORTIEREN",
        "EIGENES TESTBILD IMPORTIEREN",
        "WEITERE IMPORTOPTIONEN ANZEIGEN",
        "ÖFFENTLICHE KI-FORSCHUNG STARTEN",
    ):
        assert forbidden not in ACTIVITY, forbidden
    require(MANIFEST, (
        'android:name=".AutonomousImageTrainingService"',
        'android:foregroundServiceType="dataSync"',
    ), "Android manifest")
    print("Unified autonomous training contracts: PASS")


if __name__ == "__main__":
    main()
