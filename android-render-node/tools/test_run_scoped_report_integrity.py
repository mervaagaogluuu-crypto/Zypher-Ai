from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
APP = ROOT / "app/src/main/java/studio/zypher/rendernode"
coordinator = (APP / "UnifiedAutonomousTrainingCoordinator.kt").read_text(encoding="utf-8")
catalog = (APP / "PublicWebMediaCatalog.kt").read_text(encoding="utf-8")
research = (APP / "ResearchEngine.kt").read_text(encoding="utf-8")
research_service = (APP / "ResearchRunService.kt").read_text(encoding="utf-8")
image = (APP / "AutonomousImageTrainingService.kt").read_text(encoding="utf-8")
video = (APP / "OnDeviceVideoTrainingService.kt").read_text(encoding="utf-8")

# A unified report must never combine data from a previous worker run.
assert 'imageReportCandidate.takeIf { it.optString("runId") == runId }' in coordinator
assert 'researchReportCandidate.takeIf { it.optString("runId") == runId }' in coordinator
assert 'latestVideoReportCandidate.takeIf { it.optString("run_id") == runId }' in coordinator

# Research reports carry the same run ID all the way through durable persistence.
assert 'runId: String = ""' in research
assert '.put("runId", runId)' in research
assert 'runId = runId' in research_service

# The research status card reads counters that must be written from this run's report.
for key in (
    '"sources_found"', '"sources_reviewed"', '"sources_rejected"',
    '"sources_already_known"', '"sources_requiring_license_review"',
    '"knowledge_records_saved"'
):
    assert f'.putInt({key}' in research_service or f'.putLong({key}' in research_service
assert '.putString("latest_report", report.toString())' in research_service

# Starting a new research/image run clears stale report pointers and counters.
assert '.putString("latest_report_path", "")' in research_service
assert '.putInt("sources_found", 0)' in research_service
assert '.putString("latest_report_path", "").putString("latest_report", "")' in image

# Image report inventory must distinguish processed, skipped and failed candidates.
assert '.put("outcome", "skipped")' in image
assert '.put("outcome", "processed")' in image
assert '.put("outcome", "failed")' in image
assert 'val candidateOutcomesRecorded = (0 until reports.length()).count' in image
assert '.put("candidateOutcomesRecorded", candidateOutcomesRecorded)' in image
assert '.put("outcome", "not_attempted")' in image

# Video reports already carry a run ID and per-run catalog/training metrics.
assert '.put("run_id", prefs.getString("run_id", "") ?: "")' in video
assert '.put("catalog_candidates_found"' in video
assert '.put("training_steps_delta"' in video

print("Run-scoped report integrity contract: PASS")


# Unified reports expose worker-report availability and run-ID matching.
assert "workerReportProvenance" in coordinator
assert "imageReportMatchedRunId" in coordinator
assert "researchReportMatchedRunId" in coordinator
assert "videoReportMatchedRunId" in coordinator
assert "imageCandidateOutcomes" in coordinator
assert "discoveryBootstrapRequired" in coordinator
assert "researchBootstrapRequired" in coordinator


# Public discovery uses independent thematic search profiles, not manual URLs
# or an unfiltered Common Crawl wildcard.
assert "discoverBootstrapUrls(filesDir" in catalog
assert "PublicWebMediaCatalog.discoverBootstrapUrls" in research
assert "html.duckduckgo.com/html/" in catalog and "www.bing.com/search" in catalog
assert "url=%2A%2F%2A" not in catalog
assert "index.commoncrawl.org" not in catalog
assert "start-urls.txt" not in catalog
assert '"searchHistory"' in catalog and '"resultCount"' in catalog
assert '"lastQuery"' in catalog and '"lastEngine"' in catalog

# Each worker has its own thematic query plan, cursor, and durable frontier.
assert 'searchProfile: String = "research"' in catalog
assert 'public-web-bootstrap-$searchProfile-state.json' in catalog
assert 'imageSearchSeedQueries()' in catalog
assert '"videos" -> listOf(' in catalog
assert 'val bootstrapUrlBudget = if (mediaKind == "image")' in catalog
assert 'maxUrls = bootstrapUrlBudget.coerceAtLeast(50L)' in catalog
assert 'pageBudget.toLong() * 20L' in catalog
assert 'searchProfile = kind' in catalog
assert '.put("anbieter_fehler_gesamt", providerErrorsTotal)' in (ROOT / "app/src/main/java/studio/zypher/rendernode/MainActivity.kt").read_text()
assert '.put("anbieter_timeouts_gesamt", providerTimeoutsTotal)' in (ROOT / "app/src/main/java/studio/zypher/rendernode/MainActivity.kt").read_text()
assert 'val refreshBootstrap = if (mediaKind == "image") {' in catalog
assert 'shouldRefreshImageBootstrap(frontier.toList(), visited, cooldownSnapshot, pagesSinceBootstrap, nowMs)' in catalog
assert 'frontier.none { it !in visited && (cooldowns[it] ?: 0L) <= nowMs }' in catalog
assert 'MAX_MET_OBJECT_PRIORITY_PER_BATCH = 8' in catalog
assert 'val boundedMetPriority = metObjectDetails.take(MAX_MET_OBJECT_PRIORITY_PER_BATCH)' in catalog
assert 'val ordinarySearchPages = existing.filterNot' in catalog
assert 'if (freshIndex < freshPages.size) prioritized += freshPages[freshIndex++]' in catalog
assert 'pagesSinceBootstrap >= IMAGE_BOOTSTRAP_REFRESH_PAGE_INTERVAL' in catalog
assert 'pagesScanned++' in catalog
assert 'isDirectMediaUrl(pageUrl, mediaKind)' in catalog
assert "loadResearchBootstrapSeeds(filesDir)" not in catalog
assert "loadSiblingMediaBootstrapSeeds(filesDir, kind)" not in catalog
assert 'searchProfile = "research"' in research
assert 'isAiRelevant(title + " " + description' in research
assert '.put("searchProfile", "ai_research")' in research


# Video reports include every discovered candidate's terminal or deferred outcome.
assert "candidate_outcomes" in video
assert "candidate_outcomes_recorded" in video
assert "recordCandidateOutcome(candidate, \"trained\"" in video
assert "recordCandidateOutcome(candidate, \"skipped\"" in video
assert 'put("outcome", "not_attempted")' in video
assert "temporary_cleanup_status" in video
assert 'getString(reportKey, "")' in (APP / "MainActivity.kt").read_text(encoding="utf-8")
assert 'compactLearningReport(label, prefsName, raw.ifBlank { "{}" })' in (APP / "MainActivity.kt").read_text(encoding="utf-8")
assert '"autonomous_training_latest_report"' in (APP / "MainActivity.kt").read_text(encoding="utf-8")

# Research reports include per-page fetch, relevance, robots and failure outcomes.
assert 'put("pageOutcomes", pageOutcomes)' in research
assert 'put("outcome", if (relevant) "candidate_found" else "skipped")' in research
assert 'put("outcome", "rejected")' in research
assert 'put("outcome", "failed")' in research
assert 'put("pageOutcomes", pageOutcomes)' in research
assert 'searchHistory' in research
assert 'loadResearchSearchHistory(filesDir)' in research
assert 'compactLearningReport(label, prefsName, raw.ifBlank { "{}" })' in (APP / "MainActivity.kt").read_text(encoding="utf-8")

# Duplicate content keeps its training history separate from the current asset's rights.
assert 'image_rights_evidence_by_sha256' in image
assert 'recordApprovedDuplicateRightsEvidence' in image
assert '.put("recoveredRightsEvidence", recoveredRightsEvidence ?: JSONObject.NULL)' in image
assert '.put("rightsHistoryRecoveredThisRun", rightsHistory.recoveredThisRun)' in image
assert 'recordApprovedDuplicateRightsEvidence' in catalog
assert '.put("recoveredRightsEvidence", JSONObject(currentEvidence.toString()))' in catalog
assert 'previously_learned_with_recorded_rights' in catalog
assert 'previously_learned_rights_recovered' in catalog
assert 'previously_learned_legacy_rights_record_missing' in catalog
assert 'currentEvidence.optString("scope") == "asset_level"' in catalog
activity = (APP / "MainActivity.kt").read_text(encoding="utf-8")
assert 'duplicateContentStatus' in activity
assert 'previousTrainingRightsEvidence' in activity
