from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
APP = ROOT / "app/src/main/java/studio/zypher/rendernode"
activity = (APP / "MainActivity.kt").read_text(encoding="utf-8")
coordinator = (APP / "UnifiedAutonomousTrainingCoordinator.kt").read_text(encoding="utf-8")
night = (APP / "NightRunCoordinator.kt").read_text(encoding="utf-8")
video_service = (APP / "OnDeviceVideoTrainingService.kt").read_text(encoding="utf-8")
research_service = (APP / "ResearchRunService.kt").read_text(encoding="utf-8")
research_engine = (APP / "ResearchEngine.kt").read_text(encoding="utf-8")
image_service = (APP / "AutonomousImageTrainingService.kt").read_text(encoding="utf-8")
image_catalog = (APP / "PublicWebMediaCatalog.kt").read_text(encoding="utf-8")
manifest = (ROOT / "app/src/main/AndroidManifest.xml").read_text(encoding="utf-8")

# Training exposes exactly three independent learning tabs.
for label in ('addTrainingTab("research", "KI-Forschung")', 'addTrainingTab("images", "Bilder lernen")',
              'addTrainingTab("video", "Video lernen")'):
    assert label in activity
assert 'getString(reportKey, "")' in activity
assert 'addLearningDetailsButton(trainingTabPages["research"]!!' in activity
assert 'addLearningDetailsButton(trainingTabPages["images"]!!' in activity
assert 'addLearningDetailsButton(trainingTabPages["video"]!!' in activity
assert 'action("Quellen- & Fehlerdetails")' in activity
assert 'action("Abschlussbericht kopieren")' in activity
assert 'fun addLearningReportCopyButton(' in activity
assert 'compactLearningReport(label, prefsName, raw.ifBlank { "{}" })' in activity
assert 'ClipData.newPlainText("Zypher " + label + " Abschlussbericht", compactReport)' in activity
for tab in ("research", "images", "video"):
    assert f'addLearningReportCopyButton(trainingTabPages["{tab}"]!!' in activity
assert 'researchTraining.optInt("trainingExamplesCreated", prefs.getInt("training_examples_created", 0))' in activity
assert 'researchTraining.optLong("trainingStepsDelta", prefs.getLong("training_steps_delta", 0L))' in activity
assert 'researchTraining.optInt("changedParameters", prefs.getInt("training_parameters_changed", 0))' in activity
assert 'Trainingsbeispiele: $researchTrainingExamples · Schritte: $researchTrainingSteps' in activity
assert 'Parameter geändert: $researchChangedParameters · Checkpoint-Reload: $researchReload' in activity
assert 'prefs.getInt("knowledge_records_saved", 0)' not in activity
assert '"latest_report"' in activity
assert '"autonomous_training_latest_report"' in activity
assert "NightRunCoordinator.startManual(" in activity
assert 'text = "Laufzeit: 5 Minuten"' in activity
assert 'var selectedMinutes = 5' in activity
assert "Mobile Daten erlauben" in activity

# Overnight automation is disabled and any legacy alarms are cancelled.
assert "Automatische Nachtläufe sind deaktiviert." in coordinator
assert "alarms.cancel(pending)" in night
assert "NightRunCoordinator.startManual(" in activity
assert "AKTIVES LERNEN ÜBER NACHT" not in activity
assert "00:00 bis 06:00" not in activity

# Live tabs intentionally expose only file count, downloaded size and temporary cleanup.
assert 'Zuletzt gefundene Quellen:' not in activity
assert 'Aktivität:' not in activity
assert 'autoLinkMask = android.text.util.Linkify.WEB_URLS' not in activity[activity.index('val statsView ='):activity.index('val stopButton =')]
assert 'catch (failure: Throwable)' in activity
assert 'text = "Laufzeit: 5 Minuten"' in activity
assert 'runVideo = false, runResearch = true, runImages = false' in activity
assert 'runVideo = false, runResearch = false, runImages = true' in activity
assert 'runVideo = true, runResearch = false, runImages = false' in activity
assert 'fun hasActiveUnifiedRun(): Boolean' in activity
assert 'Bitte erst den laufenden Bereich abschließen oder abbrechen.' in activity
assert 'Ein anderer Trainingsbereich läuft bereits.' in activity
assert 'val videoFiles = fileCount(video, "autonomous_videos_trained", 0)' in activity
assert 'val imageFiles = fileCount(image, "images_processed", 0)' in activity
assert 'val researchFiles = fileCount(research, "sources_reviewed", 0)' in activity
assert 'putInt("autonomous_videos_trained", 0)' in video_service
assert 'putInt("autonomous_videos_trained", trained)' in video_service
assert 'putInt("images_processed", processed)' in image_service
assert 'putInt("sources_reviewed", reviewedFiles)' in research_service
assert 'zuletzt gefunden:' not in research_engine
assert 'last_source_title' not in research_service
assert 'wird heruntergeladen:' not in image_service
# All three workers use one bounded, copyable report schema.
for required in (
    'zypher_compact_report_v1',
    'fun compactLearningReport(label: String, prefsName: String, raw: String): String',
    '.setNeutralButton("Details kopieren")',
    'ClipData.newPlainText("Zypher " + label + " Quellen- und Fehlerdetails", details)',
    'val reportPath = prefs.getString("latest_report_path", "").orEmpty()',
    'imageSourceDetails(fullReport)',
    'val sourceItems = report.optJSONArray("items") ?: JSONArray()',
    'when (item.optString("outcome")) {',
    '"failed" -> 0',
    'item.optString("causeChain").take(180)',
    'val details = if (prefsName == "zypher_autonomous_image_training") {',
    'else compactLearningReport(label, prefsName, fullReport)',
    'latest_report_path',

    'Quelldetails kopiert (max. 15.000 Zeichen).',
    '.put("trainingsfaehige_quellen", if (isResearch) researchTrainingEligible else if (isImage) imageTrainingEligibleSources else JSONObject.NULL)',
    '.put("lizenzpruefung_offen", if (isResearch) researchLicenseReview else if (isImage) imageLicenseReviewOpen else JSONObject.NULL)',
    '.put("zusammenfassung_zu_kurz", if (isResearch) researchSummaryTooShort else JSONObject.NULL)',
    'while (encoded.length > 15000',
    'return encoded',
    'imageOutcomeItems.firstOrNull()',
    'item.optString("causeChain")',
    'item.optString("errorClass")',
    'item.optString("httpMimeType", "unbekannt")',
    '"http_format"',
    '"download_status"',
    'return encoded',
):
    assert required in activity, required

assert 'report.optJSONArray("discoveryMediaTypeSkips")' in activity
assert 'Nicht-Bildmedien vor Download gefiltert:' in activity
assert 'report.optJSONArray("discoveryErrors")' in activity
assert 'report.optInt("discoveryErrorCount", 0)' in activity

# One global stop stops every selected worker, and finalization waits for terminal worker states.
assert 'putBoolean("stop_requested", true)' in coordinator
assert 'putString("status", "stopping")' in coordinator
assert "tryFinalizeManual" in coordinator
assert "cleanupReady" in coordinator
assert "postDelayed" in coordinator
assert "1_500L" in coordinator
assert "context.stopService(Intent(context, OnDeviceVideoTrainingService::class.java))" in coordinator
assert "context.stopService(Intent(context, ResearchRunService::class.java))" in coordinator
# Image cancellation is immediate; force-stop is a fallback if ACTION_STOP stalls.
assert "context.stopService(Intent(context, AutonomousImageTrainingService::class.java))" in coordinator
assert "if (stopImages) context.stopService(Intent(context, AutonomousImageTrainingService::class.java))" in coordinator
assert "Image cancellation is immediate too" in coordinator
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
assert "worker.shutdownNow()" in research_service
assert "thread?.takeIf { it.isAlive && it !== Thread.currentThread() }?.interrupt()" in image_service

# Image learning is a user-started, long-running local training task. It must not
# inherit Android's six-hour-per-24h dataSync quota, which can cut off an active file.
image_service_declaration = manifest[
    manifest.index('<service\n            android:name=".AutonomousImageTrainingService"'):
    manifest.index('</service>', manifest.index('<service\n            android:name=".AutonomousImageTrainingService"')) + len('</service>')
]
assert 'android:foregroundServiceType="specialUse"' in image_service_declaration
assert 'android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE' in image_service_declaration
assert "User-started autonomous on-device image model training" in image_service_declaration
assert 'android:name=".ResearchRunService"' in manifest and 'android:name=".OnDeviceVideoTrainingService"' in manifest
assert 'android:foregroundServiceType="dataSync"' in manifest

# Independent download allowances remain scoped per worker and duration.
assert "durationBudgetBytes(safeDuration)" in coordinator
assert '"downloaded_media_bytes_$worker"' in coordinator
assert '"max_media_bytes_$worker"' in coordinator
assert 'consumeMediaBytes(this, runId, "image", count.toLong())' in image_service
assert 'consumeMediaBytes(this, unifiedRunId, "video", count.toLong())' in video_service

# The old explanatory dashboard and combined report UI are absent.
for removed in (
    "QUELLEN & LERNVERLAUF ANZEIGEN",
    "ALLE AKTIVEN LERNBEREICHE STOPPEN",
    "ABSCHLUSSBERICHT ANZEIGEN · KOPIEREN",
    "KI-FORSCHUNG STARTEN",
    "VIDEOLERNEN STARTEN",
    "BILDLERNEN STARTEN",
    "MODELLDATEN ANZEIGEN",
    "AUTONOMES LERNEN",
    "DOWNLOADBUDGET:",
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

print("Current independent training UI/stop/cleanup contract: PASS")


# Image cancellation is cooperative even if Android drops/delays ACTION_STOP delivery.
assert "private fun stopRequested(): Boolean" in image_service
assert 'workerState in setOf("stopping", "cancelling")' in image_service
assert 'unified.getString("run_id", "") == runId && unified.getBoolean("stop_requested", false)' in image_service
# Image discovery and transfer stop at the hard runtime deadline; manual stop remains immediate.
assert 'shouldStop = { stopRequested() || deadlineReached() }' in image_service
assert 'val deadlineWatcher = Thread({' in image_service
assert 'PublicWebMediaCatalog.cancelActiveRequestsFor(workerThread)' in image_service
assert 'putString("pending_image_candidates"' in image_service
assert 'completionReason == "time_limit_reached" || completionReason == "processing_limit_reached" -> "completed"' in image_service
assert 'if (stopRequested() || android.os.SystemClock.elapsedRealtime() >= deadline ||' in image_service

# Completed image metrics come from the matching final report, not reset live counters.
assert 'val imageReportMatchesRun = imageReport.optString("runId") == image.getString("run_id", "")' in activity
assert 'else if (imageReportMatchesRun)' in activity
assert '.putLong("training_steps_delta", (totalTrainingSteps - initialTrainingSteps).coerceAtLeast(0L))' in image_service
assert '.putInt("training_examples_created", processed)' in image_service
assert 'report.optInt("imagesProcessed", report.optInt("images_processed"' in activity


# Manual image cancellation is immediate, including an active HTTP download.
assert 'cancelled.set(true)' in image_service
assert 'activeConnection?.disconnect()' in image_service
assert 'thread?.takeIf { it.isAlive && it !== Thread.currentThread() }?.interrupt()' in image_service
assert 'cancelActiveRequestsFor(thread)' in image_service
assert 'fun cancelActiveRequestsFor(owner: Thread?)' in image_catalog
assert 'activeConnectionsByThread' in image_catalog
assert 'shouldStop = { stopRequested() || deadlineReached() }' in image_service
assert 'stopRequested() -> "stopped_partial"' in image_service
assert 'putString("status", when { stopRequested() -> "stopped_partial"; deadlineReached() -> "completed"; else -> "failed" })' in image_service
assert 'Bildlernen abgebrochen' in image_service
# Android's shade notification must expose the current phase and a native remaining-time chronometer.
assert 'setUsesChronometer(true)' in image_service
assert 'setChronometerCountDown(true)' in image_service
assert 'setWhen(deadlineEpoch)' in image_service
assert '            acquire()' in image_service
assert 'wakeLock?.let { if (it.isHeld) it.release() }' in image_service
assert 'acquire(6L * 60L * 60L * 1000L + 60_000L)' not in image_service
assert 'builder.addAction(android.R.drawable.ic_media_pause, "Abbrechen", pendingStop)' in image_service
assert 'publishNotification("Öffentliche Bildquellen werden gesucht", force = true)' in image_service
assert 'publishNotification(imagePhase, force = true)' in image_service

# A visible worker Stop button must not be gated only by the unified ledger.
assert 'val workerActive = worker.getString("status", "idle") in activeStates' in activity
assert 'if (unifiedActive || workerActive)' in activity
assert 'val shouldStop = recorded || workerActive' in coordinator
assert 'if (workerActive && !recorded) unified.edit().putBoolean(selectedKey, true).apply()' in coordinator


# Image report counters are derived from the exact per-source outcomes used by details.
assert "val imageLicenseReviewOpen = imageOutcomeItems.count" in activity
assert "val imageTrainingEligibleSources = imageOutcomeItems.count" in activity
assert "val imageSkipReasonCounts = JSONObject()" in activity
assert '.put("lizenzpruefung_offen", imageLicenseReviewOpen)' in activity
assert '.put("trainingsfaehige_quellen", if (isResearch) researchTrainingEligible else if (isImage) imageTrainingEligibleSources else JSONObject.NULL)' in activity
assert '.put("skip_arten", if (imageItems.length() > 0) imageSkipReasonCounts' in activity
