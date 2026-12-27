from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
APP = ROOT / "app/src/main/java/studio/zypher/rendernode"
activity = (APP / "MainActivity.kt").read_text(encoding="utf-8")
coordinator = (APP / "UnifiedAutonomousTrainingCoordinator.kt").read_text(encoding="utf-8")
video_service = (APP / "OnDeviceVideoTrainingService.kt").read_text(encoding="utf-8")
research_service = (APP / "ResearchRunService.kt").read_text(encoding="utf-8")
image_service = (APP / "AutonomousImageTrainingService.kt").read_text(encoding="utf-8")

# The Training page separates the scheduled overnight mode from manual autonomous learning,
# with independently selectable workers, one coordinated stop, and copyable reports.
assert 'AKTIVES LERNEN ÜBER NACHT' in activity
assert 'AUTONOMES LERNEN · MANUELL' in activity
assert 'AUTONOMES LERNEN STARTEN' in activity
assert 'Der automatische Nachtlauf ist gerade aktiv.' in coordinator
assert 'Vorheriger Lauf als unterbrochen erkannt' in coordinator
assert 'AUTONOMES GESAMTTRAINING STARTEN' not in activity
assert 'videoChoice' in activity and 'imageChoice' in activity and 'researchChoice' in activity
assert 'runVideo = videoChoice.isChecked' in activity
assert 'runResearch = researchChoice.isChecked' in activity
assert 'runImages = imageChoice.isChecked' in activity
assert 'runVideo: Boolean = true' in coordinator
assert 'runResearch: Boolean = true' in coordinator
assert 'runImages: Boolean = true' in coordinator
assert 'if (runVideo) runCatching { context.startForegroundService(videoIntent) }' in coordinator
assert 'if (runResearch) runCatching { context.startForegroundService(researchIntent) }' in coordinator
assert 'if (runImages) runCatching { context.startForegroundService(imageIntent) }' in coordinator
assert 'not_selected' in coordinator
assert 'if (now.hour in 0..5) return' not in (APP / 'NightRunCoordinator.kt').read_text(encoding='utf-8')
assert 'MODELLDATEN ANZEIGEN' in activity
assert 'model_parameter_count' in activity
assert 'model_sha256' in activity
assert 'model_persistence_verified' in activity
assert 'GESAMTTRAINING STOPPEN' in activity
assert 'val runVideo = unified.getBoolean("selected_video", true)' in activity
assert 'val runResearch = unified.getBoolean("selected_research", true)' in activity
assert 'val runImages = unified.getBoolean("selected_images", true)' in activity
assert '(!runVideo || trainingPrefs.getString("status", "") in setOf("completed", "completed_without_training"))' in activity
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
