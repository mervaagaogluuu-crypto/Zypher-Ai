from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
JAVA = ROOT / "app/src/main/java/studio/zypher/rendernode"
CATALOG = (JAVA / "PublicWebMediaCatalog.kt").read_text(encoding="utf-8")
RESEARCH = (JAVA / "ResearchEngine.kt").read_text(encoding="utf-8")
RESEARCH_SERVICE = (JAVA / "ResearchRunService.kt").read_text(encoding="utf-8")
IMAGE = (JAVA / "AutonomousImageTrainingService.kt").read_text(encoding="utf-8")
VIDEO = (JAVA / "OnDeviceVideoTrainingService.kt").read_text(encoding="utf-8")
ACTIVITY = (JAVA / "MainActivity.kt").read_text(encoding="utf-8")
COORDINATOR = (JAVA / "UnifiedAutonomousTrainingCoordinator.kt").read_text(encoding="utf-8")
NIGHT = (JAVA / "NightRunCoordinator.kt").read_text(encoding="utf-8")

checks = {
    "no arbitrary per-run query-attempt ceiling": "while (!shouldStop() && urls.size < target)" in CATALOG
        and "MAX_FRONTIER" not in CATALOG and "MAX_LINKS_PER_PAGE" not in CATALOG
        and "frontier.size <" not in CATALOG and ".take(MAX_FRONTIER)" not in CATALOG
        and "attempts = minOf" not in CATALOG and "queryPlans.size * engines.size" not in CATALOG,
    "search yields bounded result batches without imposing a run-wide query ceiling": "val target = maxUrls.coerceAtLeast(1)" in CATALOG and "while (!shouldStop() && urls.size < target)" in CATALOG and "pendingQueries" in CATALOG and "generatedQueryOrdinal" in CATALOG,
    "query queue and deduplication survive process restarts": all(x in CATALOG for x in (
        '"pendingQueries"', '"seenQueries"', '"generatedQueryOrdinal"', '"queryCursor"',
        'writeAtomic(stateFile, state.toString(2))')),
    "queries expand from learned titles, summaries, metadata and phrase context": all(x in CATALOG for x in (
        'val learned = linkedSetOf<String>()', 'item.optString("title")',
        'item.optString("summary")', 'item.optString("creator")', 'item.optString("category")',
        'item.optJSONArray("tags")', 'for (windowSize in 2..4)', 'learned.forEach', 'new approach'))
        and ".distinct().take(8)" not in CATALOG,
    "search result redirects are unwrapped without provider-specific parsers": (
        "unwrapSearchRedirect(absolute, searchHost)" in CATALOG
        and "internal fun unwrapSearchRedirect(raw: String, providerHost: String)" in CATALOG
        and all(f'"{key}"' in CATALOG for key in (
            "uddg", "url", "target", "dest", "destination", "redirect", "redirect_url",
            "mediaurl", "imgurl", "murl", "imageurl", "imgrefurl", "r", "u", "q",
        ))
        and "val sameProvider = host == provider || provider.endsWith(\".$host\") || host.endsWith(\".$provider\")" in CATALOG
        and 'when (providerId)' not in CATALOG
    ),
    "full query history is persisted without a fixed 300-entry truncation": '.put("searchHistory", history)' in CATALOG
        and 'trimJsonArray(history, 300)' not in CATALOG,
    "OpenSearch providers are discovered from ordinary pages": all(x in CATALOG for x in (
        'application/opensearchdescription+xml', 'discoverOpenSearchProviders',
        'template.contains("{searchTerms}", true)', 'learnSearchProviders')),
    "search provider registry is persisted and extensible": all(x in CATALOG for x in (
        'state.optJSONArray("searchProviders")', 'persistSearchProviders',
        'SearchProvider(id, template, descriptor)')),
    "independent search providers are discovered dynamically from a live directory": all(x in CATALOG for x in (
        'SEARCH_PROVIDER_DIRECTORY_URL = "https://searx.space/data/instances.json"',
        'discoverDirectorySearchProviders(state, providers, shouldStop)',
        'optJSONObject("instances")', 'http.optInt("status_code", -1) != 200',
        '"/search?q={searchTerms}"', 'SEARCH_PROVIDER_DIRECTORY_REFRESH_MS',
        '"providerDirectoryAttemptedAtEpochMs"', '15L * 60L * 1000L')),

    "temporary provider throttling does not end the run": all(x in CATALOG for x in (
        "val retryAt = providers.minOfOrNull", "Thread.sleep(pause)", "rateLimited = true",
        "continue")),
    "crawler cools down an isolated 429 or 503 and continues the frontier": (
        "if (isRateLimitedResponse)" in CATALOG
        and "rateLimited = true" in CATALOG
        and "rateLimitedPages.put(pageUrl, System.currentTimeMillis() + cooldownMs)" in CATALOG
        and "continue" in CATALOG[CATALOG.index("if (isRateLimitedResponse)"):CATALOG.index("if (isRateLimitedResponse)") + 1_000]
        and "prioritizeAfterRateLimit(frontier.filter { it !in visited }" in CATALOG
    ),
    "image and video workers handle temporary source throttling without ending the run": (
        "if (discovery.bootstrapRequired)" in IMAGE
        and "if (discovery.rateLimited)" not in IMAGE
        and "if (discovery.bootstrapRequired) break" not in IMAGE
        and all(x in VIDEO for x in ("discovery.rateLimited && candidates.isEmpty()", "Thread.sleep(1_000L)"))
    ),
    "content crawler has no fixed destination-domain allowlist": all(x in CATALOG for x in (
        'extractLinks(pageUrl, html)', 'normalizePublicUrl(URI(base).resolve(cleaned).toString())',
        'requirePublicHost(URI(normalized).host)')),
    "no total media-candidate ceiling truncates a run": "if (found.size >= maxCandidates)" not in CATALOG
        and "newCandidatesAdded >= maxCandidates" not in CATALOG
        and "MAX_CLIPS_PER_RUN" not in VIDEO
        and "}.take(MAX_CLIPS_PER_RUN)" not in VIDEO,
    "video discovery does not truncate the durable catalog to the first 500 records": "excludedIds: Set<String>" in CATALOG
        and "excludedMediaHashes: Set<String>" in CATALOG
        and "distinctBy { it.mediaUrl }.take(500)" not in CATALOG,
    "robots and network fetches receive the stop callback": all(x in CATALOG for x in (
        'isAllowedByRobots(address: String, shouldStop:', 'fetchText(rawUrl: String, checkRobots: Boolean = true, shouldStop:',
        'if (shouldStop()) throw InterruptedException', 'isAllowedByRobots(current, shouldStop)')),
    "web response body reads are interruptible": 'if (shouldStop()) throw InterruptedException("Öffentlicher Webabruf wurde gestoppt.")' in CATALOG,
    "research fetches honor manual cancellation, drain the active page on runtime expiry, and learn new providers": all(x in RESEARCH for x in (
        'get(address, shouldStop = shouldStop, onBytesRead =', 'learnSearchProviders(filesDir, "research"',
        'if (shouldStop() || shouldStopStartingNextPage()) break')),
    "exhausted research frontier triggers a fresh search, not old catalog replay": all(x in RESEARCH for x in (
        'if (batch.isEmpty() && frontier.isNotEmpty())', 'frontier.clear()',
        'discoverBootstrapUrls(')),
    "research byte totals count actual response bytes, not stripped visible text": all(x in RESEARCH for x in (
        'onBytesRead: (Long) -> Unit', 'onBytesRead(count.toLong())',
        'pageDownloadedBytes += count', 'onBytesRead(count)', 'put("downloadedTextBytes", pageDownloadedBytes)',
        'put("visibleTextBytes", visibleBytes)')),
    "research byte totals are reported to the foreground service": all(x in RESEARCH for x in (
        'totalDownloadedTextBytes', 'downloadedTextBytes', 'onProgress: (String, Int, Long) -> Unit', 'maxUrls = (limit.toLong() * 4L).coerceAtLeast(20L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()')),
    "research service publishes live byte totals": 'putLong("downloaded_bytes", downloadedBytes)' in RESEARCH_SERVICE,
    "all three workers disconnect active web requests immediately on stop": all(x in IMAGE + VIDEO + RESEARCH_SERVICE for x in (
        "PublicWebMediaCatalog.cancelActiveRequests()",)),
    "image learning keeps discovering until stop or deadline": all(x in IMAGE for x in (
        'while (PublicWebMediaCatalog.shouldContinueImageDiscovery(',
        'deadlineReached()',
        'discoverImages(filesDir, maxCandidates = imageDiscoveryTarget,', 'excludedMediaUrls = attemptedUrls',
        'attemptedUrls', 'candidates = emptyList()'))
        and "internal fun shouldContinueImageDiscovery(" in CATALOG,
    "image processing uses a duration-scaled file quota while source discovery remains broad": (
        "imageSourceBudgetForDuration" not in CATALOG
        and "sourceBudget" not in IMAGE
        and "calibratedSourceBudget" not in IMAGE
        and "calibrated_source_budget_reached" not in IMAGE
        and "imageProcessingQuotaReached" in CATALOG
        and "imageProcessingQuotaReached" in IMAGE
        and "processing_limit_reached" in IMAGE
        and "while (index < currentCandidates.size &&" in IMAGE
        and "deadlineReached()" in IMAGE
        and "remainingMediaBytes(this, \"image\") <= 0L" in IMAGE
    ),
    "image download drains the active file on runtime expiry and checks cancellation before the next image": (
        'val download = if (localImagePath != null)' in IMAGE and 'else downloadImage(' in IMAGE
        and 'shouldStop = { stopRequested() || deadlineReached() }' in IMAGE
        and 'if (shouldStop()) throw InterruptedException("Öffentlicher Medienabruf wegen pausiertem Lernlauf abgebrochen.")' in IMAGE[IMAGE.index('private fun openPublicMediaConnection'):IMAGE.index('private fun downloadImage(')]
        and 'shouldStop = shouldStop' in IMAGE[IMAGE.index('private fun openPublicMediaConnection'):IMAGE.index('private fun downloadImage(')]
        and 'private fun downloadImage(' in IMAGE
        and 'while (true)' in IMAGE[IMAGE.index('private fun downloadImage('):IMAGE.index('\n    private fun readText(', IMAGE.index('private fun downloadImage('))]
        and 'elapsedRealtime() >= deadline' not in IMAGE[IMAGE.index('private fun downloadImage('):IMAGE.index('\n    private fun readText(', IMAGE.index('private fun downloadImage('))]
    ),
    "video learning has no fixed clip-count, empty-page or frontier-exhaustion cutoff": "MAX_CLIPS_PER_RUN" not in VIDEO
        and "}.take(MAX_CLIPS_PER_RUN)" not in VIDEO
        and  'emptyPages >= 5' not in VIDEO
        and 'if (discovery.remainingFrontier == 0) {' not in VIDEO
        and 'while (!cancelled.get() && SystemClock.elapsedRealtime() < autonomousDeadlineElapsedRealtime)' in VIDEO,
    "dataset pagination has no fixed total page ceiling": 'while (next.isNotBlank() && !cancelled.get())' in VIDEO
        and "pages++ < 20" not in VIDEO and "überschreitet 20 Seiten" not in VIDEO,

    "image learning asks for another query batch after frontier exhaustion": 'discovery.remainingFrontier == 0) break' not in IMAGE
        and 'candidates = emptyList()' in IMAGE,
    "all three learning areas support the selected 5-minute to 6-hour deadline": all(x in IMAGE + VIDEO + RESEARCH for x in (
        "5L * 60_000L", "6L * 60L * 60L * 1000L"))
        and '"run_duration_ms", safeDuration' in (JAVA / "UnifiedAutonomousTrainingCoordinator.kt").read_text(encoding="utf-8")
        and "durationSlider" in (JAVA / "MainActivity.kt").read_text(encoding="utf-8"),
    "video connection opens honor cancellation and deadline": 'shouldStop = { cancelled.get() || SystemClock.elapsedRealtime() >= autonomousDeadlineElapsedRealtime }' in VIDEO,
    "live progress never exposes source titles, hosts, URLs or raw errors": all(x not in VIDEO for x in (
        'update("Video übersprungen", candidate.title',
        'update("Videoquelle vorübergehend gedrosselt", candidate.title',
        'update("Öffentliche Webvideo-Quelle wird geprüft", "Quelle:',
        'update("Webvideo wird heruntergeladen", "Quelle:',
        'lastFailure, 10, "running"', 'failureMessage = error.message')),
    "research live progress contains only counts and time, not source URLs": all(x not in RESEARCH_SERVICE for x in (
        'putString("message", error.message', 'candidate.title', 'safeDisplayUrl(')),
    "rate limits are recorded and not evaded": all(x in CATALOG for x in (
        'searchProviderCooldownMs(failure)?.let {',
        'cooldowns.put(provider.id, System.currentTimeMillis() + it)',
        'reason.contains("HTTP 429", ignoreCase = true)',
        'reason.contains("HTTP 503", ignoreCase = true)',
        'else -> null',
    )) and "15L * 60L * 1000L" in CATALOG,
    "image search refreshes its query cursor while old frontier entries remain": all(x in CATALOG for x in (
        "IMAGE_BOOTSTRAP_REFRESH_PAGE_INTERVAL = 20",
        'val refreshStateFile = File(root, "$kind-bootstrap-refresh-state-v1.json")',
        'pagesSinceBootstrap >= IMAGE_BOOTSTRAP_REFRESH_PAGE_INTERVAL',
        'if (bootstrap.urls.isNotEmpty()) pagesSinceBootstrap = 0',
        'refreshState.put("pagesSinceBootstrap", pagesSinceBootstrap)',
        'pagesScanned++',
        'pagesSinceBootstrap + pagesScanned',
    )) and all(x in CATALOG for x in (
        'val refreshBootstrap = if (mediaKind == "image") {',
        'shouldRefreshImageBootstrap(frontier.toList(), visited, cooldownSnapshot, pagesSinceBootstrap, nowMs)',
        'frontier.none { it !in visited && (cooldowns[it] ?: 0L) <= nowMs }',
    )),
    "image discovery excludes video elements and cached video records": all(x in CATALOG for x in (
        'Regex("(?is)<img\\\\b[^>]*>")',
        'Regex("(?is)<picture\\\\b[^>]*>(.*?)</picture>")',
        'isVideoMediaUrl(mediaUrl)',
        'isVideoMediaUrl(media.mediaUrl)',
        'media.mime.startsWith("video/", ignoreCase = true)',
        'crawl.mediaTypeSkips',
        'Bild-Medienfilter: <video>-Quelle aus Bildkandidaten ausgeschlossen',
        'Bild-Medienfilter: Video-<source> aus Bildkandidaten ausgeschlossen',
    )) and 'Regex("(?is)<(?:img|source)\\\\b[^>]*>")' not in CATALOG,
    "image HTTP MIME is classified before body download instead of left as downloading": all(x in IMAGE for x in (
        'mime.startsWith("video/", ignoreCase = true) -> "unsupported_media_type"',
        '!mime.startsWith("image/", ignoreCase = true) -> "unsupported_mime"',
    )),
    "empty image bootstrap retries within the selected deadline instead of ending early": all(x in IMAGE for x in (
        "fun waitForDiscoveryRetry(delayMs: Long): Boolean",
        "if (!waitForDiscoveryRetry(5_000L)) break",
        "if (candidates.isEmpty() && discovery.bootstrapRequired)",
        "while (PublicWebMediaCatalog.shouldContinueImageDiscovery(",
        "deadlineReached()",
    )) and "if (discovery.bootstrapRequired) break" not in IMAGE,
    "image filtered media types are preserved in run diagnostics": all(x in IMAGE for x in (
        "allDiscoveryMediaTypeSkips",
        '"discoveryMediaTypeSkips"',
        '"discoveryMediaTypeSkipCount"',
        "initialBootstrapSearchHistoryCount",
        'bootstrapHistory.length() - initialBootstrapSearchHistoryCount',
    )),
    "six-hour image runtime flows from the slider to the worker deadline without a five-minute cap": all(x in ACTIVITY for x in (
        "selectedMinutes = 5 + progress",
        "max = 355",
        "selectedMinutes.toLong() * 60_000L",
        '"laufzeit_ziel_sekunden"',
    )) and all(x in COORDINATOR for x in (
        "val safeDuration = durationMs.coerceIn(5L * 60_000L, 6L * 60L * 60L * 1000L)",
        '.putLong("run_duration_ms", safeDuration)',
        '.putExtra(AutonomousImageTrainingService.EXTRA_DURATION_MS, safeDuration)',
    )) and all(x in COORDINATOR for x in (
        'putLong("run_duration_ms", safeDuration)',
        '.putExtra(AutonomousImageTrainingService.EXTRA_DURATION_MS, safeDuration)',
    )) and all(x in IMAGE for x in (
        'intent.getLongExtra(EXTRA_DURATION_MS',
        'val deadline = started + duration',
        'while (PublicWebMediaCatalog.shouldContinueImageDiscovery(',
        'deadlineReached()',
        '.put("targetDurationMs", duration)',
    )) and 'duration.coerceAtMost(5L * 60_000L)' not in IMAGE,
}

failed = [name for name, ok in checks.items() if not ok]
for name, ok in checks.items():
    print(("PASS" if ok else "FAIL") + " · " + name)
if failed:
    raise SystemExit("Core 0.46 search hardening contract failed: " + "; ".join(failed))
print(f"Core 0.46 search hardening contract PASS · {len(checks)} checks")
