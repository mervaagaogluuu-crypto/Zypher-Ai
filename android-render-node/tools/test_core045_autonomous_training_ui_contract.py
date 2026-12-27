from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
APP = ROOT / "app/src/main/java/studio/zypher/rendernode"
activity = (APP / "MainActivity.kt").read_text(encoding="utf-8")
coordinator = (APP / "UnifiedAutonomousTrainingCoordinator.kt").read_text(encoding="utf-8")
video_service = (APP / "OnDeviceVideoTrainingService.kt").read_text(encoding="utf-8")
research_service = (APP / "ResearchRunService.kt").read_text(encoding="utf-8")
image_service = (APP / "AutonomousImageTrainingService.kt").read_text(encoding="utf-8")

# The Training page exposes one unified autonomous start, one stop, and one
# compact copyable report. Manual file/URL import affordances must not return.
assert 'AUTONOMES GESAMTTRAINING STARTEN' in activity
assert 'GESAMTTRAINING STOPPEN' in activity
assert 'ABSCHLUSSBERICHT ANZEIGEN · KOPIEREN' in activity
assert 'Bericht kopieren' in activity

# Source/error diagnostics are an intentional part of the unified Training UI.
assert 'QUELLEN- & FEHLERDETAILS ANZEIGEN' in activity
assert 'Medienadresse:' in activity
assert 'Letzter Fehler:' in activity
for forbidden in (
    'ÖFFENTLICHE WEB-VIDEO-URL IMPORTIEREN',
    'EIGENES TESTVIDEO IMPORTIEREN',
    'EIGENES TESTBILD IMPORTIEREN',
    'WEITERE IMPORTOPTIONEN ANZEIGEN',
    'EXPERIMENTE 106–115 STARTEN',
    'ÖFFENTLICHE KI-FORSCHUNG STARTEN',
    'FORSCHUNG STOPPEN · TEILBERICHT SPEICHERN',
):
    assert forbidden not in activity, forbidden
assert 'onActivityResult(requestCode: Int' not in activity

# A coordinated stop is terminal only after workers settle; it freezes the
# elapsed-time endpoint and resets the displayed progress without deleting
# persistent model/checkpoint data.
assert 'putBoolean("stop_requested", true)' in coordinator
assert 'if (wasStopped) "stopped"' in coordinator
assert 'putInt("progress", 0)' in coordinator
assert 'workerThread?.interrupt()' in video_service
assert 'cleanupLegacyVideoArtifacts()' in video_service
assert 'thread?.interrupt()' in image_service
assert 'tempDir.listFiles()?.forEach { it.delete() }' in image_service
assert 'worker.shutdownNow()' in research_service
assert 'stopped_partial' in research_service
assert 'stopped_partial' in image_service

# The completed synthetic experiment runner is archived, not exposed by the app.
assert not (APP / "Core040AdvancedExperimentRunner.kt").exists()
archive = ROOT / "docs/archive/CORE_040_EXPERIMENTS_106_115.md"
assert archive.is_file()
assert (ROOT / "docs/archive/Core040AdvancedExperimentRunner.kt.txt").is_file()

print("Core 0.45 autonomous training UI contract: PASS")
