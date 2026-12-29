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

print("Core 0.45 run-scoped report integrity contract: PASS")


# Unified reports expose worker-report availability and run-ID matching.
assert "workerReportProvenance" in coordinator
assert "imageReportMatchedRunId" in coordinator
assert "researchReportMatchedRunId" in coordinator
assert "videoReportMatchedRunId" in coordinator
assert "imageCandidateOutcomes" in coordinator
assert "discoveryBootstrapRequired" in coordinator
assert "researchBootstrapRequired" in coordinator


# Public discovery self-bootstraps from an open web index without user-managed URLs.
assert "discoverBootstrapUrls(filesDir" in catalog
assert "index.commoncrawl.org/collinfo.json" in catalog
assert "url=%2A%2F%2A" in catalog
assert "PublicWebMediaCatalog.discoverBootstrapUrls" in research
assert "bootstrapSource" in research and "bootstrapPage" in research

assert "filter=url%3A%5Ehttps%3A%2F%2F" in catalog

# Each worker has its own discovery profile, cursor and media-type filter.
assert 'searchProfile: String = "research"' in catalog
assert 'public-web-bootstrap-$searchProfile-state.json' in catalog
assert '"images" -> "image/"' in catalog
assert '"videos" -> "video/"' in catalog
assert 'discoverBootstrapUrls(filesDir, maxUrls = (pageBudget * 20).coerceIn(50, 500), searchProfile = kind)' in catalog
assert 'isDirectMediaUrl(pageUrl, mediaKind)' in catalog
assert "loadResearchBootstrapSeeds(filesDir)" not in catalog
assert "loadSiblingMediaBootstrapSeeds(filesDir, kind)" not in catalog
assert 'searchProfile = "research"' in research
assert 'isAiRelevant(title + " " + description)' in research
assert '.put("searchProfile", "ai_research")' in research
