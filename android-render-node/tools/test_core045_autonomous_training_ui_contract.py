from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
APP = ROOT / "app/src/main/java/studio/zypher/rendernode"
activity = (APP / "MainActivity.kt").read_text(encoding="utf-8")
coordinator = (APP / "UnifiedAutonomousTrainingCoordinator.kt").read_text(encoding="utf-8")
night = (APP / "NightRunCoordinator.kt").read_text(encoding="utf-8")
video_service = (APP / "OnDeviceVideoTrainingService.kt").read_text(encoding="utf-8")
research_service = (APP / "ResearchRunService.kt").read_text(encoding="utf-8")
image_service = (APP / "AutonomousImageTrainingService.kt").read_text(encoding="utf-8")

# Three independently started workers can join one manual session.
for label in ("KI-FORSCHUNG STARTEN", "VIDEOLERNEN STARTEN", "BILDLERNEN STARTEN"):
    assert label in activity
assert "fun addTrainingStartButton" in activity
assert "Weitere Bereiche können parallel gestartet werden." in activity
assert "startVideo = runVideo && !wasVideo" in coordinator
assert "startResearch = runResearch && !wasResearch" in coordinator
assert "startImages = runImages && !wasImage" in coordinator
assert "if (startVideo) runCatching { context.startForegroundService(videoIntent) }" in coordinator
assert "if (startResearch) runCatching { context.startForegroundService(researchIntent) }" in coordinator
assert "if (startImages) runCatching { context.startForegroundService(imageIntent) }" in coordinator

# Overnight automation is disabled and any legacy alarms are cancelled.
assert "Automatische Nachtläufe sind deaktiviert." in coordinator
assert "alarms.cancel(pending)" in night
assert "NightRunCoordinator.startManual(" in activity
assert "AKTIVES LERNEN ÜBER NACHT" not in activity
assert "00:00 bis 06:00" not in activity

# One global stop stops every selected worker, and finalization waits for terminal worker states.
assert 'putBoolean("stop_requested", true)' in coordinator
assert 'putString("status", "stopping")' in coordinator
assert "tryFinalizeManual" in coordinator
assert "cleanupReady" in coordinator
assert "postDelayed" in coordinator
assert "8_000L" in coordinator
assert "context.stopService(Intent(context, OnDeviceVideoTrainingService::class.java))" in coordinator
assert "context.stopService(Intent(context, ResearchRunService::class.java))" in coordinator
assert "context.stopService(Intent(context, AutonomousImageTrainingService::class.java))" in coordinator
assert "reconcileOrphanedRun(context)" in coordinator
assert "getRunningServices(Int.MAX_VALUE)" in coordinator
assert "interrupted_partial" in coordinator
assert "reconcileOrphanedRun(this)" in activity
assert "ABBRUCH ERZWINGEN" not in activity
assert "forceStopTrainingButton" not in activity
assert "fun forceStop(context: Context)" not in coordinator
assert 'if (runVideo) video.edit().putString("status", "stopped")' in coordinator
assert 'if (runResearch) research.edit().putString("status", "stopped")' in coordinator
assert 'if (runImages) image.edit().putString("status", "stopped")' in coordinator
assert "workerThread?.interrupt()" in video_service
assert "thread?.interrupt()" in image_service
assert "worker.shutdownNow()" in research_service

# Independent download allowances scale with the chosen duration.
assert "durationBudgetBytes(safeDuration)" in coordinator
assert '"downloaded_media_bytes_$worker"' in coordinator
assert '"max_media_bytes_$worker"' in coordinator
assert 'consumeMediaBytes(this, runId, "image", count.toLong())' in image_service
assert 'consumeMediaBytes(this, unifiedRunId, "video", count.toLong())' in video_service
assert 'Downloads gesamt: Video $videoUsedMb MB · Bilder $imageUsedMb MB' in activity
assert 'Verbleibend: Video $videoRemaining · Bild $imageRemaining Dateien' in activity
assert 'Fehler:' in activity
assert "Bereinigung:" in activity and "last_cleanup_files" in activity

# Only the essential model and final report actions remain visible on Training.
assert "MODELLDATEN ANZEIGEN" in activity
assert "model_parameter_count" in activity
assert "model_sha256" in activity
assert "model_persistence_verified" in activity
assert "ABSCHLUSSBERICHT ANZEIGEN · KOPIEREN" in activity
assert "Bericht kopieren" in activity
for removed in (
    "AUTONOMES LERNPROTOKOLL ANZEIGEN",
    "VIDEOGENERIERUNG · TECHNISCHEN FORTSCHRITT ANZEIGEN",
    "QUELLEN- & FEHLERDETAILS ANZEIGEN",
    "VIDEOFORMAT-INVENTAR ANZEIGEN",
):
    assert removed not in activity, removed

# Temporary cleanup remains scoped to disposable ingestion data, never checkpoints/weights.
assert "cleanupLegacyVideoArtifacts()" in video_service
assert 'putString("last_cleanup_status", "completed")' in video_service
assert "cleanupImageTempFiles()" in image_service
assert 'putString("last_cleanup_status", "completed")' in image_service

# Historical experiment sources and reports remain archived.
assert not (APP / "Core040AdvancedExperimentRunner.kt").exists()
archive = ROOT / "docs/archive/CORE_040_EXPERIMENTS_106_115.md"
assert archive.is_file()
assert (ROOT / "docs/archive/Core040AdvancedExperimentRunner.kt.txt").is_file()

print("Core 0.45 independent training UI/stop/cleanup contract: PASS")
