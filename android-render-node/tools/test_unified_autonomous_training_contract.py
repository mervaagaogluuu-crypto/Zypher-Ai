from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
JAVA = ROOT / "app/src/main/java/studio/zypher/rendernode"
COORDINATOR = (JAVA / "UnifiedAutonomousTrainingCoordinator.kt").read_text(encoding="utf-8")
IMAGE = (JAVA / "AutonomousImageTrainingService.kt").read_text(encoding="utf-8")
CATALOG = (JAVA / "PublicWebMediaCatalog.kt").read_text(encoding="utf-8")
VIDEO = (JAVA / "OnDeviceVideoTrainingService.kt").read_text(encoding="utf-8")
NIGHT = (JAVA / "NightRunCoordinator.kt").read_text(encoding="utf-8")
ACTIVITY = (JAVA / "MainActivity.kt").read_text(encoding="utf-8")
MANIFEST = (ROOT / "app/src/main/AndroidManifest.xml").read_text(encoding="utf-8")
RESEARCH = (JAVA / "ResearchRunService.kt").read_text(encoding="utf-8")
RESEARCH_ENGINE = (JAVA / "ResearchEngine.kt").read_text(encoding="utf-8")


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
        "reconcileOrphanedRun(context)",
        "reconcileOrphanedWorkerStatuses(context)",
        "Veralteter Status ohne aktiven Android-Dienst bereinigt",
        "val fiveMinuteBytes = 100L * 1024L * 1024L",
        "durationBudgetBytes(safeDuration)",
        "fiveMinutesMs",
        "sixHoursMs",
        "getRunningServices(Int.MAX_VALUE)",
        'val stoppingRunId = unified.getString("run_id", "").orEmpty()',
        "putExtra(OnDeviceVideoTrainingService.EXTRA_RUN_ID, stoppingRunId)",
        "putExtra(ResearchRunService.EXTRA_RUN_ID, stoppingRunId)",
        "putExtra(AutonomousImageTrainingService.EXTRA_RUN_ID, stoppingRunId)",
        "interrupted_partial",
        "blocked_bootstrap_required",
        "Automatische Nachtläufe sind deaktiviert.",
        "durationBudgetBytes(safeDuration)",
        '"downloaded_media_bytes_$worker"',
        '"max_media_bytes_$worker"',
        "EXTRA_ALLOW_MOBILE_DATA, allowMobileData",
        '"imageGeneration", "BLOCKED"',
        '"videoGeneration", "BLOCKED"',
        'imageReport.optLong("trainingSteps", 0L)',
        'imageReport.optBoolean("checkpointReloadVerified", false)',
        'imageReport.optString("modelSha256", "")',
        'imageReport.optJSONObject("searchProviderRuntime")',
        'imageReport.optJSONObject("candidateProvenance")',
        'imageReport.optInt("discoveryPagesAttempted", 0)',
        'imageReport.optInt("notAttemptedSources", imageOutcomeCounts.optInt("not_attempted", 0))',
        'imageReport.optInt("unclassifiedCandidateCount", 0)',
    ), "unified coordinator")
    require(IMAGE, (
        "PublicWebMediaCatalog.discoverImages(filesDir, maxCandidates = imageDiscoveryTarget,",
        "shouldStop = { stopRequested() }",
        "while (PublicWebMediaCatalog.shouldContinueImageDiscovery(",
        "attemptedUrls",
        "candidates = emptyList()",
        "LicenseShortName",
        "Search indexes supply entry points; the crawler validates every content URL.",
        "Discover from the independent thematic public-web query profile.",
        "discovery.pagesVisited",
        "discovery.pagesAttempted",
        "candidateProvenanceSamples",
        "discoveryPagesAttempted",
        "candidatesFound",
        "publishProgress(index)",
        '"images_skipped", skipped',
        "totalTrainingSteps",
        "totalOptimizerUpdates",
        "averageLossBefore",
        "checkpointReloadVerified",
        "LicenseUrl",
        '"licenseShortName", cleanedLicense',
        'meta.optJSONObject("UsageTerms")?.optString("value")',
        'meta.optJSONObject("Credit")?.optString("value")',
        'meta.optJSONObject("AttributionRequired")?.optString("value")',
        '"creator", creator',
        '"attributionRequired", meta.optJSONObject("AttributionRequired")?.optString("value").orEmpty()',
        "discovery.linksQueued",
        "discovery.bootstrapRequired",
        "excludedMediaUrls = attemptedUrls",
        "current_image_download_percent",
        "current_image_downloaded_bytes",
        "current_image_expected_bytes",
        "current_image_download_status",
        "onProgress = { downloaded, expected ->",
        "SkippedImageException",
        "Bild wird analysiert und dekodiert",
        "discovery.rateLimited",
        "totalCandidatesFound",
        "allDiscoveryErrors.addAll(discovery.errors)",
        "PublicWebMediaCatalog.openPublicConnection",
        "cancelled.get()",
        "activeConnection?.disconnect()",
        "consumeMediaBytes",
        "ImageDownloadPolicy.perFileLimitBytes(duration)",
        "val perFileLimit = ImageDownloadPolicy.perFileLimitBytes(duration)",
        "val download = if (localImagePath != null)",
        "shouldStop = { stopRequested() },",
        "Manual cancellation is immediate: abort the active HTTP request and interrupt the worker.",
        "val maxImage = maxImageBytes",
        "OnDeviceImageTrainingEngine",
        "shouldStop = { stopRequested() }",
        "publishNotification(imagePhase, force = true)",
        "setChronometerCountDown(true)",
        "builder.addAction(android.R.drawable.ic_media_pause, \"Abbrechen\", pendingStop)",
        "temp.delete()",
        "cleanupImageTempFiles()",
        "requestedStopRunId != currentRunId",
        "generationReady",
        "networkDiagnostics(allowMobile)",
        "activeVpn",
        "underlyingCellular",
        "activeValidated",
        "connectedNetworkInventory",
        "NET_CAPABILITY_INTERNET",
        "(activeCellular && allowMobile && activeHasInternet)",
        "(activeVpn && ((allowMobile && underlyingCellular) || underlyingWifi))",
        "(active == null && (underlyingWifi || (allowMobile && underlyingCellular)))",
        "classifyImageFailure(error)",
        '"resolution", "${imageWidth}x${imageHeight}"',
        '"mimeType", imageMime',
        '"errorType", classifyImageFailure(error)',
        "putBoolean(\"allow_mobile_data\", allowMobile)",
        "run_temp_bytes_freed",
        "allDiscoveryErrors.addAll(discovery.errors)",
        "trainingEligibleSources",
        "licenseReviewOpen",
        "notAttemptedSources",
        "unclassifiedCandidateCount",
        "searchProviderRuntime",
        "skipReasonCounts",
        "failureTypeCounts",
        "classifyImageSkip(error)",
        "imageDownloadStatus = when {",
        'mime.startsWith("video/", ignoreCase = true) -> "unsupported_media_type"',
        '!mime.startsWith("image/", ignoreCase = true) -> "unsupported_mime"',
        "expectedMime = info.optString(\"mime\").orEmpty()",
        "val effectiveMime = if (genericMime && sourceMime.startsWith(\"image/\")) sourceMime else mime",
        "decodeImageWithPlatformFallback(temp)",
        "fallbackBitmap?.let { if (!it.isRecycled) it.recycle() }",
        "ImageDecoder.decodeBitmap(ImageDecoder.createSource(file))",
        "\"httpMimeType\", imageHttpMime)",
    ), "autonomous image worker")
    image_engine = (JAVA / "OnDeviceImageTrainingEngine.kt").read_text(encoding="utf-8")
    assert "shouldStop: () -> Boolean" in image_engine
    assert "Bildtraining durch manuellen Abbruch sofort beendet." in image_engine
    assert "beforeWeights.copyInto(weights)" in image_engine and "beforeBias.copyInto(bias)" in image_engine
    assert "save(inputHash, shouldStop)" in image_engine
    assert 'Checkpoint-Speicherung durch manuellen Abbruch sofort beendet.' in image_engine
    image_failure_message_index = IMAGE.index("val failureMessage = error.message")
    image_catch_start = IMAGE.rindex("} catch (error: Throwable) {", 0, image_failure_message_index)
    image_catch = IMAGE[image_catch_start:IMAGE.index("\n        } finally {", image_failure_message_index)]
    assert "val durableEngine = runCatching" in image_catch
    assert 'putLong("live_training_steps", totalTrainingSteps)' in image_catch
    assert 'putString("current_image_download_status", if (stopRequested()) "aborted" else "failed")' in image_catch
    image_download = IMAGE[IMAGE.index("private fun downloadImageAttempt("):IMAGE.index("\n    private fun readText(", IMAGE.index("private fun downloadImageAttempt("))]
    retry_wrapper = IMAGE[IMAGE.index("private fun downloadImage("):IMAGE.index("private fun downloadImageAttempt(")]
    assert "elapsedRealtime() >= deadline" not in image_download, "runtime deadline must not interrupt an active image download"
    assert "if (shouldStop())" in image_download, "manual stop must interrupt the active image file"
    assert "error.status == 429" in retry_wrapper and "error.status in 500..599" in retry_wrapper, "transient HTTP image responses must use bounded retries"
    assert "imageErrorCauseChain(error)" in IMAGE and '"errorClass", error.javaClass.name' in IMAGE, "image failures must retain root-cause diagnostics"
    stop_start = IMAGE.index('if (intent?.action == ACTION_STOP)')
    start_start = IMAGE.index('if (intent?.action == ACTION_START', stop_start)
    stop_block = IMAGE[stop_start:start_start]
    assert "thread?.takeIf { it.isAlive && it !== Thread.currentThread() }?.interrupt()" in stop_block and "activeConnection?.disconnect()" in stop_block, "manual stop must immediately interrupt active image work"
    # General page metadata remains provenance only. URL suppression is based on
    # explicit learned/duplicate/terminal state, not the ambiguous legacy seen set.
    require(IMAGE, (
        'val meta = info.optJSONObject("extmetadata") ?: JSONObject()',
        'val learnedImageUrls = prefs.getStringSet("learned_image_urls", emptySet())',
        'val duplicateImageUrls = prefs.getStringSet("duplicate_image_urls", emptySet())',
        'val terminalImageUrls = prefs.getStringSet("terminal_image_urls", emptySet())',
        'val alreadyHandled = PublicWebMediaCatalog.isImageUrlAlreadyHandled(',
        'imageUrl, learnedImageUrls, duplicateImageUrls, terminalImageUrls',
        'if (!imageUrl.startsWith("https://") || alreadyHandled)',
        'candidate.put("resumedFromPreviousRun", true)',
        '.put("usageTerms", meta.optJSONObject("UsageTerms")?.optString("value").orEmpty().stripHtml())',
        '.put("attributionRequired", meta.optJSONObject("AttributionRequired")?.optString("value").orEmpty())',
    ), "image URL state, retry eligibility and provenance-preserving resume")
    for obsolete_license_gate in (
        "publicDomainVerified",
        "licenseNeedsAttribution",
        "attributionPresent",
        "recognizedLicense",
        "ccLicenseUrlMatches",
    ):
        assert obsolete_license_gate not in IMAGE, obsolete_license_gate
    require(CATALOG, (
        'internal fun imageDiscoveryTargetForDuration(durationMs: Long): Int',
        'boundedDuration * 12L + 59_999L',
        'fun discoverImages(',
        'maxCandidates: Int = 1',
        "pageBudget = imageDiscoveryPageBudget(maxCandidates),",
        'mediaKind = "image", shouldStop = shouldStop)',
        'internal fun imageDiscoveryPageBudget(maxCandidates: Int): Int',
        'mergeResumedAndDiscoveredImageCandidates(',
        'shouldRefreshImageBootstrap(',
        'frontier.none { it !in visited && (cooldowns[it] ?: 0L) <= nowMs }',
        '.take(maxCandidates.coerceAtLeast(1))',
        'item.mediaUrl in excludedMediaUrls',
        'onRejected: (String, String) -> Unit',
        'robots.txt verbietet den Seitenabruf',
        'robots.txt verbietet den Medienabruf',
        'metMuseumOpenAccessSearchUrls',
        'isMetMuseumOpenAccessSearchUrl',
        'extractMetMuseumOpenAccessObjectIds',
        'extractMetMuseumOpenAccessMedia',
        'isPublicDomain',
        'searchProviderEmptyCooldownMs',
        'providerEmptyStreaks',
        'Keine parsebare JSON-/Textantwort',
    ), "one-at-a-time image catalog discovery and rights-first Met/provider handling")
    require(COORDINATOR, (
        'latestVideoReport.optJSONArray("failure_details")',
        'latestVideoReport.optBoolean("failure_details_truncated", false)',
        'latestVideoReport.optString("last_failure", "")',
    ), "unified report preserves actionable video failure diagnostics")
    require(COORDINATOR, (
        'researchReport.optJSONArray("providerDiagnostics")',
        'researchReport.optInt("cyclesCompleted", 0)',
    ), "unified report exposes actual research discovery diagnostics")
    require(IMAGE, (
        'completionReason == "time_limit_reached"',
        'processed > 0 -> "partial"',
        '.put("completionReason", completionReason)',
    ), "image source exhaustion is not reported as full completion")
    require(IMAGE, (
        "archiveImagesExtracted += extracted.images.size",
        'if (page.optString("archiveEntryPath").isNotBlank()) archiveImagesTrained++',
        '.put("archiveImagesExtracted", archiveImagesExtracted)',
        '.put("archiveImagesTrained", archiveImagesTrained)',
        '.put("trainingStepsBefore", initialTrainingSteps)',
        '.put("trainingStepsAfter", totalTrainingSteps)',
        '.put("trainingStepsDelta", (totalTrainingSteps - initialTrainingSteps).coerceAtLeast(0L))',
        '.put("checkpointFileSha256Before", initialCheckpointFileSha256)',
        '.put("checkpointFileSha256After",',
        '.putLong("training_steps_delta", (totalTrainingSteps - initialTrainingSteps).coerceAtLeast(0L))',
    ), "image archive learning and checkpoint continuity diagnostics")
    require(COORDINATOR, (
        'imageReport.optInt("archiveImagesExtracted", 0)',
        'imageReport.optInt("archiveImagesTrained", 0)',
        'imageReport.optLong("trainingStepsDelta", 0L)',
        'imageReport.optString("checkpointFileSha256Before", "")',
        'imageReport.optString("checkpointFileSha256After", "")',
    ), "unified image report exposes archive learning and checkpoint continuity")
    require(VIDEO, (
        "UnifiedAutonomousTrainingCoordinator.consumeMediaBytes",
        "Video-Download konnte keinem aktiven Lauf zugeordnet werden.",
        "sourceRateLimited",
        '"source_rate_limited", sourceRateLimited',
        'sourceRateLimited -> "partial"',
        "restliche Kandidaten dieser Seite werden ohne weitere Abrufe zurückgestellt.",
        'message.contains("HTTP 503", true)',
        "setOf(429, 503)",
        "requestedStopRunId != currentServiceRunId",
        "partial.delete()",
        "downloaded.delete()",
        "processPublicWebVideo(candidate.mediaUrl, false, candidate, allowMobileData)",
        "if (catalogCandidate != null) checkStreamingStorage(allowMobileData)",
    ), "video worker budget, cleanup and mobile-data consent")
    require(RESEARCH, (
        "EXTRA_RUN_ID",
        'runPrefs.edit().putString("run_id", runId)',
        "UnifiedAutonomousTrainingCoordinator.tryFinalizeManual",
        "ResearchEngine.cancelActiveRequests()",
        "putLong(\"downloaded_bytes\", downloadedBytes)",
        "requestedStopRunId != currentRunId",
        "networkAllowed(allowMobileData)",
        "TRANSPORT_CELLULAR",
    ), "research worker lifecycle")
    require(NIGHT, (
        "UnifiedAutonomousTrainingCoordinator.start(",
        "alarms.cancel(pending)",
    ), "night/manual coordinator integration")
    require(IMAGE, (
        "coerceIn(5L * 60_000L, 6L * 60L * 60L * 1000L)",
        "Manual cancellation is immediate: abort the active HTTP request and interrupt the worker.",
        "Lauf wird sofort abgebrochen · aktiver Download und Verarbeitung werden beendet",
        "networkDiagnostics(allowMobile)",
    ), "image runtime and immediate manual stop")
    assert "Graceful stop: once this image download starts" not in IMAGE, "manual stop must not drain the active image download"
    assert "Abbruch angefordert · aktuelles Bild wird vollständig abgeschlossen" not in IMAGE, "manual stop must not finish the active image"
    require(VIDEO, (
        "durationMs.coerceIn(5L * 60_000L, 6L * 60L * 60L * 1000L)",
        "autonomousDeadlineElapsedRealtime = startedAt + boundedDurationMs",
    ), "video runtime is clamped to 5 minutes through 6 hours")
    require(RESEARCH_ENGINE, (
        "durationMs in 5L * 60_000L..6L * 60L * 60L * 1000L",
        "val deadline = startedElapsed + durationMs",
    ), "research engine enforces a 5-minute through 6-hour runtime and deadline")
    require(ACTIVITY, (
        "max = 355",
        "selectedMinutes = 5 + progress",
        "Laufzeit: 5 Minuten",
    ), "duration selector exposes 5 minutes through 6 hours")
    require(ACTIVITY, (
        'report.optLong("trainingStepsDelta", prefs.getLong("training_steps_delta", 0L))',
        'report.optInt("archiveImagesExtracted", 0)',
        'report.optInt("archiveImagesTrained", 0)',
        'report.optString("checkpointFileSha256Before", "")',
        'report.optString("checkpointFileSha256After", "")',
    ), "compact image report exposes actual step delta, archive learning and checkpoint continuity")
    require(ACTIVITY, (
        'addTrainingTab("research", "KI-Forschung")',
        'addTrainingTab("images", "Bilder lernen")',
        'addTrainingTab("video", "Video lernen")',
        'getString(reportKey, "")',
        'compactLearningReport(label, prefsName, raw.ifBlank { "{}" })',
        '"latest_report"',
        '"autonomous_training_latest_report"',
        "NightRunCoordinator.startManual",
        'Laufzeit: 5 Minuten',
        'var selectedMinutes = 5',
        'views.elapsed.text = "Laufzeit: $timerText / $targetText"',
        '"bilddiagnose"',
        '"skip_arten"',
        '"fehler_arten"',
        '"trainingsfaehige_quellen"',
        '"lizenzpruefung_offen"',
        '"auflösung"',
        '"parameter_geaendert_max_pro_bild"',
        'report.optLong("trainingStepsDelta", prefs.getLong("training_steps_delta", 0L))',
        '"Quelle $currentImageIndex / $currentImageTotal: $currentImageTitle · Download $currentImagePercent %',
        'image.getInt("current_image_download_percent", -1)',
        '"quellen_bilanziert"',
        '"nicht_begonnen"',
        '"nicht_klassifiziert"',
        'report.optInt("unclassifiedCandidateCount", 0)',
    ), "minimal independent training page and separate worker reports")
    for visible_page_element in (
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
        assert visible_page_element not in ACTIVITY, visible_page_element
    for forbidden in (
        "ABBRUCH ERZWINGEN",
        "forceStopTrainingButton",
        "UnifiedAutonomousTrainingCoordinator.forceStop(this)",
        "ÖFFENTLICHE WEB-VIDEO-URL IMPORTIEREN",
        "EIGENES TESTVIDEO IMPORTIEREN",
        "EIGENES TESTBILD IMPORTIEREN",
        "WEITERE IMPORTOPTIONEN ANZEIGEN",
        "ÖFFENTLICHE KI-FORSCHUNG STARTEN",
        "https://commons.wikimedia.org/w/api.php",
        "searchCohorts",
        "gsroffset=$pageOffset",
        "openCommonsConnection",
    ):
        assert forbidden not in ACTIVITY, forbidden
    require(MANIFEST, (
        'android:name=".AutonomousImageTrainingService"',
        'android:foregroundServiceType="dataSync"',
    ), "Android manifest")
    print("Unified autonomous training contracts: PASS")


if __name__ == "__main__":
    main()
