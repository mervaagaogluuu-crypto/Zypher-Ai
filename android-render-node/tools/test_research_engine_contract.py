from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
JAVA = ROOT / "app" / "src" / "main" / "java" / "studio" / "zypher" / "rendernode"
source = (JAVA / "ResearchEngine.kt").read_text(encoding="utf-8")
catalog = (JAVA / "PublicWebMediaCatalog.kt").read_text(encoding="utf-8")
feature_learner = (JAVA / "OnDeviceImageTrainingEngine.kt").read_text(encoding="utf-8")
training_test = (ROOT / "app/src/test/java/studio/zypher/rendernode/ResearchFeatureTrainingTest.kt").read_text(encoding="utf-8")

checks = {
    "provider-neutral web discovery uses thematic search profiles": "provider_neutral_public_web_discovery" in source and "provider_neutral_web_frontier" in source
        and 'searchProfile = "research"' in source
        and "html.duckduckgo.com/html/" in catalog and "www.bing.com/search" in catalog,
    "no fixed providers, hosts, or topic lists remain": all(term not in source for term in ("discoverGitHub", "discoverHuggingFace", "discoverOpenAlex", "discoverArxiv", "api.github.com", "huggingface.co/api", "api.openalex.org", "export.arxiv.org", "val topics = listOf(")),
    "frontier persists and resumes across runs": "discovery-frontier.json" in source and '"visited"' in source and "writeAtomic(frontierFile" in source,
    "empty research searches are retried instead of permanently blocking the worker": '"bootstrapRequired", bootstrapRequired' in source and "Search again whenever the saved frontier is exhausted" in source and "discoverBootstrapUrls" in source and '"blocked_bootstrap_required"' not in source,
    "new pages expand discovery through extracted links": "extractPublicLinks" in source and "newLinksDiscovered" in source,
    "discovery diagnostics expose actual crawl progress": all(term in source for term in ('"frontierSize"', '"fetchedCount"', '"newLinksDiscovered"', '"remainingFrontier"')),
    "empty or already-visited search batches are surfaced as errors with actionable diagnostics": all(term in source for term in (
        'val bootstrapRequired = batch.isEmpty()',
        '"fetchBatchSize"',
        '"bootstrapResultCount"',
        '"bootstrapLastProvider"',
        '"noProgressReason"',
        'Suchanbieter lieferten ausschließlich bereits besuchte URLs',
    )),
    "source URLs require HTTPS and reject embedded credentials": 'uri.scheme.equals("https", true)' in source and "uri.rawUserInfo == null" in source,
    "network responses remain time-limited": "CONNECT_TIMEOUT_MS" in source and "READ_TIMEOUT_MS" in source,
    # ResearchEngine delegates network policy to PublicWebMediaCatalog. Validate the
    # complete call chain instead of requiring duplicate guards in the caller.
    "robots.txt 4xx status parsing allows unavailable robots files but remains fail-closed for throttling/server errors": (
        'Regex("HTTP (\\\\d{3})", RegexOption.IGNORE_CASE)' in catalog
        and "robotsHttpStatusAllowsCrawl(status)" in catalog
        and "statusCode in 400..499 && statusCode != 429" in catalog
    ),
    "compact research report exposes provider, query, bootstrap failure and actual crawl progress": all(term in (JAVA / "MainActivity.kt").read_text(encoding="utf-8") for term in (
        '"suchdiagnose"', '"bootstrap_fehler"', '"suchanfrage"', '"seiten_abgerufen"', '"letzte_suche"'
    )) and all(term in source for term in ('"bootstrapLastQuery", bootstrapQuery', '"bootstrapResultCount", bootstrapResultCount')),
    "robots.txt disallow rules are respected": (
        "PublicWebMediaCatalog.openPublicConnection(" in source
        and "fun isAllowedByRobots(address: String, shouldStop:" in catalog
        and "if (!isAllowedByRobots(current, shouldStop))" in catalog
        and 'fetchText("$origin/robots.txt", checkRobots = false, shouldStop = shouldStop)' in catalog
        and 'key == "disallow"' in catalog
    ),
    "private and local network destinations are blocked": (
        "PublicWebMediaCatalog.openPublicConnection(" in source
        and "private fun newPinnedConnection(" in catalog
        and "resolvePublicAddresses(uri.host)" in catalog
        and "InetAddress.getAllByName(host)" in catalog
        and "addresses.all(::isGloballyRoutable)" in catalog
        and "Private, reservierte oder lokale Netzwerkziele sind blockiert." in catalog
    ),
    "research engine is native Kotlin in the Android app": "object ResearchEngine" in source,
    "HTML titles and descriptions are extracted as source metadata": "<title" in source and "og:description" in source,
    "publicly reachable summaries are retained with license provenance in a local knowledge corpus": "knowledge-corpus.jsonl" in source and "knowledgeRecordsSaved" in source,
    "research HTTP requests can be disconnected on stop": "cancelActiveRequests" in source and "activeConnections" in source,
    "network requests have connection and read timeouts": "CONNECT_TIMEOUT_MS" in source and "READ_TIMEOUT_MS" in source,
    "research page reads are bounded on device": "MAX_RESPONSE_BYTES = 2 * 1024 * 1024" in source and "output.size() + count > MAX_RESPONSE_BYTES" in source,
    "license status is explicit and unknown licenses require review": "APPROVED_FOR_REVIEW" in source and "REVIEW_REQUIRED" in source,
    "research metadata is persisted atomically on device": "writeAtomic(catalogFile" in source and '"research-catalog.json"' in source,
    "engine never downloads weights or executes candidate code": "provider_neutral_public_web_discovery" in source and "Runtime.get()" not in source and "ProcessBuilder" not in source and "Runtime.exec" not in source,
    "provider results are deduplicated": "distinctBy" in source,

    "timed research is bounded from 5 minutes to 6 hours": "5L * 60_000L..6L * 60L * 60L * 1000L" in source,
    "research deadline stops starting new pages but does not interrupt the active page": "shouldStopStartingNextPage" in source and "if (shouldStop() || shouldStopStartingNextPage()) break" in source,
    "image deadline does not interrupt an active media download": (
        "downloadImage(" in (JAVA / "AutonomousImageTrainingService.kt").read_text(encoding="utf-8")
        and "shouldStop = { stopRequested() }" in (JAVA / "AutonomousImageTrainingService.kt").read_text(encoding="utf-8")
        and "if (shouldStop())" not in (JAVA / "AutonomousImageTrainingService.kt").read_text(encoding="utf-8").split("private fun downloadImageAttempt(", 1)[1].split("private fun readText(", 1)[0]
        and "elapsedRealtime() >= deadline" not in (JAVA / "AutonomousImageTrainingService.kt").read_text(encoding="utf-8").split("private fun downloadImageAttempt(", 1)[1].split("private fun readText(", 1)[0]
        and "error.status == 429" in (JAVA / "AutonomousImageTrainingService.kt").read_text(encoding="utf-8").split("private fun downloadImage(", 1)[1].split("private fun downloadImageAttempt(", 1)[0]
    ),
    "video deadline does not interrupt active download or clip processing": all(token in (JAVA / "OnDeviceVideoTrainingService.kt").read_text(encoding="utf-8") for token in ("shouldStop = { cancelled.get() }", "if (cancelled.get()) throw InterruptedException(\"Webvideo-Download pausiert\")")) and "if (SystemClock.elapsedRealtime() >= autonomousDeadlineElapsedRealtime) throw LearningTimeExpiredException()" not in (JAVA / "OnDeviceVideoTrainingService.kt").read_text(encoding="utf-8"),
    "publicly reachable summaries remain eligible while license review stays visible": "candidate.licenseStatus != \"REJECTED\" && candidate.summary.length >= 200" in source and "if (summaryLongEnough) researchTrainingEligible++" in (JAVA / "MainActivity.kt").read_text(encoding="utf-8"),
    "timed research writes durable per-run reports": '"zypher-research/$reportSubdirectory"' in source and '"research-$startedWall.json"' in source,
    "research completion report contains the ten-point compact summary": '"tenPointSummary"' in source and '"schemaVersion", 3' in source,
    "research summary records requested and actual runtime": '"requestedMs", durationMs' in source and '"actualMs", elapsedMs' in source,
    "detailed source records remain in the catalog rather than bloating each report": '"research-catalog.json"' in source and '"licenseAndProvenance"' not in source,
    "approved research summaries train the existing on-device feature learner": all(token in source for token in (
        "researchLearner.trainFeatures(features, epochs = 4)",
        "licenseStatus != \"REJECTED\"",
        "summary.length >= 200",
        "research-feature-reconstruction-v001.bin",
        "researchTextFeatures",
        "knowledge-corpus.jsonl",
    )) and all(token in feature_learner for token in ("fun trainFeatures(", "target: FloatArray")),
    "shared feature learner verifies real parameter movement and checkpoint reload for research vectors": all(token in feature_learner for token in (
        "fun captureParameterSnapshot()",
        "fun changedParametersSince(snapshot: FloatArray)",
        "fun trainFeatures(",
        "target: FloatArray",
        "checkpointReloadVerified = verified",
        "OnDeviceImageTrainingEngine(directory, checkpoint.name, modelName, trainingScope)",
    )) and all(token in training_test for token in (
        "learner.trainFeatures(features, epochs = 4)",
        "changedParametersSince(before) > 0",
        "report.checkpointReloadVerified",
        "report.lossAfter < report.lossBefore",
    )),
    "research training proves parameter movement, optimizer steps, loss and checkpoint reload": all(token in source for token in (
        '"trainingStepsDelta"',
        '"optimizerUpdatesDelta"',
        '"parameterCount"',
        '"changedParameters"',
        '"lossBefore"',
        '"lossAfter"',
        '"checkpointSha256"',
        '"reloadedSha256"',
        '"checkpointReloadVerified"',
        "changedParametersSince(initialResearchParameters)",
    )),
    "older archived research records are backfilled once without duplicate training": all(token in source for token in (
        "existingCorpus",
        "trained-source-ids.txt",
        "trainedSourceIds",
        "trainResearchExample(record.optString",
    )),
    "research feature learner is explicitly not represented as an LLM or video-generation training": all(token in source for token in (
        "not an LLM",
        "not language understanding",
        "trainiert nicht das Video-Diffusionsmodell",
    )),
    "partial reports are persisted for stop and interruption": '"stopped_partial"' in source and '"interrupted_partial"' in source and "finally" in source,
    "running report snapshots recover as partial after process restart": "recoverInterruptedReports" in source and "Android/Prozessunterbrechung erkannt" in source,

    "technical findings are labelled as metadata heuristics": '"public_metadata_heuristic"' in source and "No source-code execution" in source,
    "adaptive planner identifies evidence gaps and persists next research questions": all(token in source for token in ("AdaptiveResearchPlanner.update(filesDir, reviewed.values.toList(), cycles, report.diagnostics)", "adaptiveResearchPlan", "researchPlanningMode")) and all(token in (JAVA / "AdaptiveResearchPlanner.kt").read_text(encoding="utf-8") for token in ("knowledgeGaps", "coverageScore", "nextQueries", "gapScore", "researchQuestions", "discoveryFeedback", "failureRate", "supportingDocuments", "AtomicFile")),
    "adaptive research questions feed the next public-web search cycle": 'if (searchProfile == "research")' in catalog and '"nextQueries"' in catalog and "learned += it" in catalog,
    "known sources from the prior catalog are skipped on subsequent runs": "knownSourceIds" in source and "skippedKnown" in source,
    "catalog preserves prior source records across scans": "val merged = linkedMapOf" in source and "merged.values" in source and "research-catalog.json" in source,

    "manual and nightly reports use separate durable destinations": '"reports", "night-internal"' in source and 'File(filesDir, "zypher-research/$reportSubdirectory")' in source,
    "research enforces storage, memory, thermal and battery safety": "filesDir.usableSpace" in source and "memory.availMem" in source and "THERMAL_STATUS_SEVERE" in source and "BATTERY_PROPERTY_CAPACITY" in source,
    "long manual research is owned by a foreground service": "ResearchRunService" in (JAVA / "ResearchRunService.kt").read_text(encoding="utf-8") and "startForeground" in (JAVA / "ResearchRunService.kt").read_text(encoding="utf-8"),


    "research duration and network consent are exposed in the start dialog": all(token in (JAVA / "MainActivity.kt").read_text(encoding="utf-8") for token in ("durationSlider", "max = 355", "selectedMinutes = 5 + progress", "Mobile Daten erlauben", "NightRunCoordinator.startManual")),

}
checks.update({
    "unsupported media types are classified as skips, not research fetch errors": (
        "UnsupportedPublicDocumentTypeException" in source
        and "unsupportedContentTypeCount" in source
        and '"outcome", "skipped"' in source
        and "errors += \"$address: $message\"" in source
    ),
    "unsupported media responses are rejected by MIME type before HTML parsing": (
        "mime.contains(\"json\")" in source
        and "mime.contains(\"html\")" in source
        and "UnsupportedPublicDocumentTypeException(mime.substringBefore(';').trim())" in source
    ),
    "empty search results preserve provider and query in durable bootstrap state": all(token in catalog for token in (
        '.put("lastQuery", lastQuery)', '.put("lastEngine", lastProvider)',
        '.put("lastError", failure)', '.put("status", "empty")',
        "0 extrahierbare Ergebnislinks"
    )),
    "research report diagnostics fall back to durable search state and last search record": all(token in source for token in (
        "loadResearchBootstrapState(filesDir)", 'bootstrapState.optString("lastQuery"',
        'bootstrapState.optString("lastEngine"', '"lastSearch", JSONObject(lastSearch.toString())',
        'bootstrapState.optString("lastError"'
    )),
    "compact report exposes unsupported content-type skips and last search errors": all(token in (JAVA / "MainActivity.kt").read_text(encoding="utf-8") for token in (
        '"unsupported_content_type"', 'lastProviderCycle.optJSONObject("lastSearch")',
        'lastSearch.optString("error", "")'
    )),
})
failed = [name for name, passed in checks.items() if not passed]
for name, passed in checks.items():
    print(("PASS" if passed else "FAIL") + " · " + name)
if failed:
    raise SystemExit("Research Engine contract failed: " + "; ".join(failed))
print(f"Zypher Research Engine metadata contract PASS · {len(checks)} checks")


assert 'val pageOutcomes = JSONArray()' in source
assert 'put("outcome", if (relevant) "candidate_found" else "skipped")' in source
assert 'put("outcome", "rejected")' in source
assert 'put("outcome", "failed")' in source
assert 'put("pageOutcomes", pageOutcomes)' in source
