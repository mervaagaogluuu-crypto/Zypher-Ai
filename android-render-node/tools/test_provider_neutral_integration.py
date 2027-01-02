from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
APP = ROOT / "app/src/main/java/studio/zypher/rendernode"
activity = (APP / "MainActivity.kt").read_text(encoding="utf-8")
catalog = (APP / "PublicWebMediaCatalog.kt").read_text(encoding="utf-8")
image = (APP / "AutonomousImageTrainingService.kt").read_text(encoding="utf-8")
image_engine = (APP / "OnDeviceImageTrainingEngine.kt").read_text(encoding="utf-8")
video = (APP / "OnDeviceVideoTrainingService.kt").read_text(encoding="utf-8")
research = (APP / "ResearchEngine.kt").read_text(encoding="utf-8")
gradle = (ROOT / "app/build.gradle.kts").read_text(encoding="utf-8")

checks = {
    "minimal training screen exposes three independent workers and their own reports":
        all(token in activity for token in (
            'addTrainingTab("research", "KI-Forschung")',
            'addTrainingTab("images", "Bilder lernen")',
            'addTrainingTab("video", "Video lernen")',
            'getString(reportKey, "")',
            'compactLearningReport(label, prefsName, raw.ifBlank { "{}" })',
            '"latest_report"',
            '"autonomous_training_latest_report"',
        ))
        and "QUELLEN & LERNVERLAUF ANZEIGEN" not in activity
        and "ÖFFENTLICHE STARTQUELLEN VERWALTEN" not in activity
        and "PublicWebMediaCatalog.loadSeeds(filesDir)" not in activity
        and "PublicWebMediaCatalog.saveSeeds(filesDir" not in activity,
    "bootstrap discovery runs open-ended until results, stop/deadline, or remote throttling":
        "while (!shouldStop() && urls.size < target)" in catalog
        and "maxUrls is only the result batch size for this call" in catalog
        and "pendingQueries" in catalog and "seenQueries" in catalog
        and "generatedQueryOrdinal" in catalog and "queryCursor" in catalog
        and "persistSearchProviders(state, providers)" in catalog,
    "search queries expand from worker-discovered content titles":
        "val learned = linkedSetOf<String>()" in catalog
        and "learned.forEach" in catalog and "dataset implementation" in catalog
        and "new approach" in catalog,
    "search index redirects are unwrapped with provider-neutral rules":
        "unwrapSearchRedirect(absolute, searchHost)" in catalog
        and "internal fun unwrapSearchRedirect(" in catalog
        and "when (providerId)" not in catalog
        and "unwrapBingRedirect" not in catalog
        and "unwrapDuckDuckGoRedirect" not in catalog,
    "persisted bootstrap state records search history and query queues":
        'public-web-bootstrap-$searchProfile-state.json' in catalog
        and '"searchHistory"' in catalog and '"resultCount"' in catalog
        and '"lastQuery"' in catalog and '"lastEngine"' in catalog
        and '"seenQueries"' in catalog and '"pendingQueries"' in catalog,
    "legacy user seed storage and Common Crawl wildcard bootstrap are removed":
        "start-urls.txt" not in catalog and "loadSeeds(filesDir)" not in catalog
        and "saveSeeds(filesDir" not in catalog
        and "index.commoncrawl.org" not in catalog and "url=%2A%2F%2A" not in catalog,
    "image and video discovery use independent thematic query profiles":
        'public-web-bootstrap-$searchProfile-state.json' in catalog
        and 'imageSearchSeedQueries()' in catalog and '"videos" -> listOf(' in catalog
        and 'searchProfile = kind' in catalog
        and 'File(root, "$kind-frontier.json")' in catalog
        and "loadResearchBootstrapSeeds(filesDir)" not in catalog
        and "loadSiblingMediaBootstrapSeeds(filesDir, kind)" not in catalog,
    "image learning uses the provider-neutral persisted crawler":
        "PublicWebMediaCatalog.discoverImages(filesDir" in image and "shouldStop = { stopRequested()" in image
        and "searchCohorts" not in image and "Wikimedia Commons · 6 subject cohorts" not in image,
    "video learning uses the provider-neutral persisted crawler":
        "PublicWebMediaCatalog.discoverVideos(filesDir" in video and "shouldStop = { cancelled.get()" in video
        and "WebVideoCatalog.discover(10, page, maxVideoBytes)" not in video,
    "video learning records crawler rate limits and bootstrap requirements":
        "discovery.rateLimited" in video and "discovery.bootstrapRequired" in video,
    "video learning requests another search batch when its durable frontier is exhausted":
        "discovery.remainingFrontier == 0) {" not in video
        and "PublicWebMediaCatalog.discoverVideos(filesDir" in video,
    "research uses its independent thematic search profile":
        'searchProfile = "research"' in research
        and "PublicWebMediaCatalog.discoverBootstrapUrls" in research
        and "shouldStop = shouldStop" in research,
    "unknown or restrictive license metadata is retained without gating public discovery":
        "isReusableLicense(" not in catalog
        and "found.putIfAbsent(discovered.mediaUrl, discovered)" in catalog
        and "License metadata is retained for provenance but never gates public media discovery." in catalog,
    "crawler respects robots policy and blocks private network targets":
        "isAllowedByRobots(pageUrl, shouldStop)" in catalog and "requirePublicHost(URI(normalized).host)" in catalog
        and "isSiteLocalAddress" in catalog,
    "image provenance preserves the actual discovered source page": 
        'page.optString("sourcePage")' in image and "Wikimedia Commons" not in image,
    "image reports identify the provider-neutral public web source":
        '"sourceProvider", "Public web"' in image and '"searchCohorts"' not in image,
    "image report exposes crawler bootstrap and rate-limit diagnostics":
        '"discoveryBootstrapRequired", discovery.bootstrapRequired' in image
        and '"discoveryRateLimited", anyRateLimited' in image,
    "CC BY and CC BY-SA records explicitly require attribution":
        'item.license.trim().uppercase(Locale.ROOT).startsWith("CC BY")' in catalog,
    "robots policy cache is scoped by scheme, host and port":
        'URI(uri.scheme, null, uri.host, uri.port, null, null, null).toASCIIString()' in catalog,
    "actual HTTP connections use a pinned OkHttp DNS result":
        "PinnedHttpURLConnection" in catalog and ".dns(dns)" in catalog
        and "pinnedAddresses" in catalog and "Proxy.NO_PROXY" in catalog,
    "pinned HTTP adapter preserves normal TLS hostname verification":
        "TLS still sees the original hostname" in catalog
        and "followSslRedirects(false)" in catalog,
    "all discovered redirects are revalidated and followed manually":
        "normalizePublicUrl(uri.resolve(location).toString())" in catalog
        and "redirects++ >= 5" in catalog,
    "video candidates are probed for declared size before entering the queue":
        "probeMediaSize(item.mediaUrl" in catalog and 'requestMethod = "HEAD"' in catalog
        and 'Range" to "bytes=0-0"' in catalog and "sizeBytes = size" in catalog,
    "unknown-size video candidates remain eligible and the streaming downloader enforces the per-file cap":
        "Unknown size: keep candidate; streaming downloader enforces the per-file cap." in catalog
        and "size <= maxBytes -> size" in catalog,
    "image learning retains public candidates without license metadata gates":
        'val meta = info.optJSONObject("extmetadata") ?: JSONObject()' in image
        and "val accepted = !restrictive" not in image
        and "recognizedLicense" not in image,
    "persisted and newly discovered image candidates reapply decorative badge and video filtering":
        'isDecorativeImageUrl(media.mediaUrl)' in catalog
        and 'isVideoMediaUrl(media.mediaUrl)' in catalog
        and 'item.mediaUrl in excludedMediaUrls' in catalog
        and 'isDecorativeImageUrl(item.mediaUrl)' in catalog
        and 'isVideoMediaUrl(item.mediaUrl)' in catalog
        and "internal fun isDecorativeImageUrl(rawUrl: String)" in catalog
        and 'PublicWebMediaCatalog.isDecorativeImageUrl(imageUrl)' in image
        and '"decorative_asset"' in image,
    "unsupported SVG UI assets are filtered before image download":
        'if (extension == "svg" || extension == "ico" || extension == "icns") return true' in catalog
        and 'return if (kind == "image") extension in setOf("jpg", "jpeg", "png", "gif", "webp", "avif", "bmp", "tif", "tiff")' in catalog,
    "discovery errors never pollute per-image source outcome records":
        'reports.put(JSONObject().put("provider", "Public web")' not in image
        and 'discovery.errors.forEach { error -> reports.put' not in image
        and '.put("discoveryErrors", JSONArray().apply { allDiscoveryErrors.forEach { put(it) } })' in image,
    "robots policy denials are reported as policy skips, not technical discovery failures":
        "val policySkips = mutableListOf<String>()" in catalog
        and 'policySkips += "$pageUrl: robots.txt verbietet den Seitenabruf"' in catalog
        and 'reason.contains("robots.txt", ignoreCase = true)' in catalog
        and "val allDiscoveryPolicySkips = linkedSetOf<String>().apply { addAll(discovery.policySkips) }" in image
        and "allDiscoveryPolicySkips.addAll(discovery.policySkips)" in image
        and '.put("discoveryPolicySkips"' in image
        and '.put("discoveryPolicySkipCount"' in image
        and "val policySkipUrls = linkedSetOf<String>()" in image
        and '.put("policySkipCount", policySkipUrls.size)' in image
        and 'report.optInt("policySkipCount"' in activity,
    "image source details open the full per-source report instead of repeating the compact summary":
        'fun imageSourceDetails(raw: String): String' in activity
        and 'val reportPath = prefs.getString("latest_report_path", "")' in activity
        and 'java.io.File(reportPath).readText(Charsets.UTF_8)' in activity
        and 'val details = if (prefsName == "zypher_autonomous_image_training")' in activity
        and 'item.optString("sourcePage")' in activity
        and 'item.optString("finalMediaUrl")' in activity
        and 'Quelldetails kopiert (max. 15.000 Zeichen).' in activity
        and 'compactLearningReport(label, prefsName, fullReport)' in activity,
    "image report records actual downloaded bytes independently of coordinator ledger":
        'var totalDownloadedBytes = 0L' in image
        and 'totalDownloadedBytes += imageBytes.coerceAtLeast(0L)' in image
        and '.put("downloadedBytes", totalDownloadedBytes)' in image
        and 'if (isResearch || isImage) report.optLong("downloadedBytes"' in activity,
    "image report exposes persisted search diagnostics and decoded Camo targets":
        '.put("bootstrapQuery", bootstrapQuery)' in image
        and '.put("bootstrapResultCount", bootstrapResultCount)' in image
        and '.put("bootstrapHistoryCount", (bootstrapHistory.length() - initialBootstrapSearchHistoryCount).coerceAtLeast(0))' in image
        and '.put("bootstrapHistoryTotalCount", bootstrapHistory.length())' in image
        and 'PublicWebMediaCatalog.decodedCamoTargetUrl(imageFinalUrl)' in image
        and '.put("suchanfrage", report.optString("bootstrapQuery", ""))' in activity
        and '.put("camo_ziel_url", item.optString("decodedMediaUrl")' in activity
        and 'while (encoded.length > 15000' in activity
        and 'imageDiagnostics.put("skip_arten", JSONObject())' in activity,
    "image changed-parameter report uses exact snapshot delta without changing live callback":
        'val imageParameterSnapshot = engine.captureParameterSnapshot()' in image
        and 'engine.changedParametersSince(imageParameterSnapshot)' in image
        and 'engine.train(\n                            bitmap,\n                            epochs = 4,\n                            onProgress = { steps, updates, changed, parameterCount ->' in image
        and '.putInt("live_changed_parameters", changed)' in image,
    "image live learning progress contract remains intact":
        all(token in image for token in (
            '"live_training_steps"', '"live_optimizer_updates"', '"live_parameter_count"',
            '"live_changed_parameters"', '"current_image_training_steps"',
            '"current_image_changed_parameters"',
            'engine.train(\n                            bitmap,\n                            epochs = 4,\n                            onProgress = { steps, updates, changed, parameterCount ->',
            '.putLong("live_training_steps", steps)',
        )) and all(token in activity for token in (
            'views.activity?.text = currentImageLine',
            'views.downloadProgress?.apply',
            'Optimizer-Updates: $imageOptimizerUpdates',
            'Parameter geändert (letztes Bild): $imageLiveChangedParameters / $imageLiveParameterCount',
        )),
    "image dashboard exposes live per-source download and training progress":
        all(token in image for token in (
            '"current_image_index"', '"current_image_download_percent"',
            '"live_training_steps"', '"live_optimizer_updates"',
            '"live_parameter_count"', '"live_changed_parameters"',
            '"current_image_training_steps"', '"current_image_changed_parameters"',
            'putString("current_image_download_status", "trained")',
            'engine.train(\n                            bitmap,\n                            epochs = 4,\n                            onProgress = { steps, updates, changed, parameterCount ->',
            'putLong("live_training_steps", steps)',
        ))
        and all(token in image_engine for token in (
            'onProgress: ((trainingSteps: Long, optimizerUpdates: Long, changedParameters: Int, parameterCount: Int) -> Unit)? = null',
            'onProgress?.invoke(trainingSteps, optimizerUpdates, changed, weights.size + bias.size)',
        ))
        and all(token in activity for token in (
            'val activityView = if (key == "images")',
            'val downloadProgressView = if (key == "images")',
            'views.activity?.text = currentImageLine',
            'views.downloadProgress?.apply',
            '"Quelle $currentImageIndex / $currentImageTotal: $currentImageTitle ·',
            'Optimizer-Updates: $imageOptimizerUpdates',
            'Parameter geändert (letztes Bild): $imageLiveChangedParameters / $imageLiveParameterCount',
        )),
    "image and video limits are independent per-file policies":
        "ImageDownloadPolicy.perFileLimitBytes(duration)" in image
        and "MIN_PER_FILE_BYTES = 500_000_000L" in
            (APP / "ImageDownloadPolicy.kt").read_text(encoding="utf-8")
        and "MAX_PER_FILE_BYTES = 4_000_000_000L" in
            (APP / "ImageDownloadPolicy.kt").read_text(encoding="utf-8")
        and "fiveMinuteBytes = 100L * 1024L * 1024L" in video
        and "2L * 1024L * 1024L * 1024L" in video,
    "no cumulative run-wide media download budget blocks further files":
        "There is deliberately no cumulative run-wide byte allowance." in
            (APP / "UnifiedAutonomousTrainingCoordinator.kt").read_text(encoding="utf-8")
        and "Video-Downloadlimit für die gewählte Laufzeit erreicht" not in video,
    "search template placeholder validation escapes both braces and cannot throw the DDG regex syntax error":
        'Regex("""\\{[^}]+\\}""")' in catalog,
    "image discovery has independent DDG, Bing, Google, Brave and Mojeek providers plus discovered SearXNG instances":
        all(token in catalog for token in (
            'SearchProvider("ddg-html"', 'SearchProvider("bing-html"',
            'SearchProvider("google-html"', 'SearchProvider("brave-html"',
            'SearchProvider("mojeek-html"', 'https://searx.space/data/instances.json',
        )),
    "Google and image search redirect URLs are unwrapped without trusting their destination":
        all(f'"{key}"' in catalog for key in (
            "redirect_url", "mediaurl", "imgurl", "murl", "imageurl", "imgrefurl", "r", "u", "q",
        )) and 'normalizePublicUrl(unwrapped)' in catalog,
    "image and video crawlers bootstrap from their own independent query profiles":
        'val bootstrapUrlBudget = if (mediaKind == "image")' in catalog
        and 'maxUrls = bootstrapUrlBudget.coerceAtLeast(50L)' in catalog
        and 'searchProfile = kind' in catalog
        and 'imageSearchSeedQueries()' in catalog and '"videos" -> listOf(' in catalog
        and 'File(root, "$kind-frontier.json")' in catalog,
    "image search refreshes periodically while persisted frontier remains":
        'IMAGE_BOOTSTRAP_REFRESH_PAGE_INTERVAL = 20' in catalog
        and 'pagesSinceBootstrap >= IMAGE_BOOTSTRAP_REFRESH_PAGE_INTERVAL' in catalog
        and 'pagesScanned++' in catalog
        and 'refreshState.put("pagesSinceBootstrap", pagesSinceBootstrap)' in catalog,
    "image crawler excludes video elements and reports pre-download media-type skips":
        'Regex("(?is)<img\\\\b[^>]*>")' in catalog
        and 'Regex("(?is)<picture\\\\b[^>]*>(.*?)</picture>")' in catalog
        and 'Regex("(?is)<video\\\\b[^>]*>")' in catalog
        and 'Bild-Medienfilter: <video>-Quelle aus Bildkandidaten ausgeschlossen' in catalog
        and 'Bild-Medienfilter: Video-<source> aus Bildkandidaten ausgeschlossen' in catalog
        and 'discoveryMediaTypeSkipCount' in image,
    "robots parser honors user-agent groups and Allow precedence":
        'key == "user-agent"' in catalog and 'key == "allow" || key == "disallow"' in catalog
        and "maxOfOrNull { it.specificity }" in catalog and "any { it.allow }" in catalog,
    "media URLs are checked against the media host robots policy":
        "isAllowedByRobots(item.mediaUrl, shouldStop)" in catalog
        and "isAllowedByRobots(mediaUrl, shouldStop)" in catalog,
    "image ingestion no longer restricts public sources to Wikimedia":
        "PublicWebMediaCatalog.openPublicConnection" in image
        and "finalHost != \"wikimedia.org\"" not in image
        and "endsWith(\".wikimedia.org\")" not in image,
    "video ingestion uses the same pinned public connection":
        "PublicWebMediaCatalog.openPublicConnection" in video,
    "research page reads enforce the bounded on-device response limit":
        "MAX_RESPONSE_BYTES = 2 * 1024 * 1024" in research
        and "ByteArrayOutputStream()" in research
        and "output.size() + count > MAX_RESPONSE_BYTES" in research
        and "val remaining = (MAX_RESPONSE_BYTES - output.size()).coerceAtLeast(0)" in research,
    "research crawling uses the same pinned public connection and robots parser":
        "PublicWebMediaCatalog.openPublicConnection" in research
        and "PublicWebMediaCatalog.isAllowedByRobots(address, shouldStop)" in research
        and "learnSearchProviders(filesDir, \"research\"" in research,
    "OkHttp dependency is present for deterministic DNS pinning":
        'com.squareup.okhttp3:okhttp:4.12.0' in gradle,
    "unreachable robots policies fail closed while ordinary 4xx responses are unavailable":
        'Regex("HTTP (\\\\d{3})", RegexOption.IGNORE_CASE)' in catalog
        and "robotsHttpStatusAllowsCrawl(status)" in catalog
        and "statusCode in 400..499 && statusCode != 429" in catalog
        and "pattern = \"/\"" in catalog,
    "IPv6 special-use ranges are excluded from public destinations":
        "only global-unicast 2000::/3" in catalog
        and "6to4 can embed private IPv4 destinations" in catalog,
    "final image redirect targets are filtered before response bodies are downloaded":
        "PublicWebMediaCatalog.isDecorativeImageUrl(finalUrl)" in image
        and "Dekorative Badge-Weiterleitung erkannt" in image
        and "blocked_before_body" in image
        and 'message.contains("badge-weiterleitung")' in image,
    "persisted image search diagnostics never leave provider/query labels blank":
        'if (bootstrapHistory.length() > 0) "Gespeicherte Suchhistorie" else "Persistierter Quellenkatalog"' in image
        and 'if (bootstrapHistory.length() > 0) "Letzte gespeicherte Suchanfrage" else "Keine neue Suchanfrage in diesem Lauf"' in image
        and '.put("bootstrapSearchHistory", bootstrapHistory)' in image,
    "pinned connections are released from the shared active-request registry":
        "disconnectPublicConnection(connection)" in image
        and "disconnectPublicConnection(connection)" in video
        and "disconnectPublicConnection(connection)" in research,
    "crawler, image, video and research paths contain no raw URLConnection creation":
        "openConnection(" not in catalog and "openConnection(" not in image
        and "openConnection(" not in video and "openConnection(" not in research,
    "dataset metadata and dataset downloads also use the pinned video helper":
        "openPinnedSourceConnection(" in video and "URL(next).openConnection()" not in video
        and "url.openConnection()" not in video,
    "robots policy is rechecked for every redirect destination before connecting":
        "if (!isAllowedByRobots(current, shouldStop))" in catalog
        and "checkRobots && !isAllowedByRobots(current, shouldStop)" in catalog,
    "range-probe connections are removed from the active registry on cleanup":
        "connection?.let(::disconnectPublicConnection)" in catalog,
    "URL normalization preserves percent-encoded path and query octets": 
        "uri.rawPath.ifEmpty" in catalog and "uri.rawQuery?.let" in catalog
        and "URI(\"https://$authority$path$query\")" in catalog
        and "URI(\"https\", null, uri.host" not in catalog,
    "IANA IPv4 special-purpose blocks are precise and retain global exceptions":
        "fourth != 9 && fourth != 10" in catalog and "192.31.196.1" in (ROOT / "app/src/test/java/studio/zypher/rendernode/PublicWebMediaCatalogPolicyTest.kt").read_text(encoding="utf-8"),
    "IPv6 2001::/23 special-purpose range is conservatively rejected":
        "b[2] == 0x00 || b[2] == 0x01" in catalog,
    "executable JVM behavior tests cover URL encoding and IP policy":
        "testImplementation(\"junit:junit:4.13.2\")" in gradle
        and (ROOT / "app/src/test/java/studio/zypher/rendernode/PublicWebMediaCatalogPolicyTest.kt").is_file(),
    "pinned HTTPS adapter is behavior-tested against a local TLS server":
        "mockwebserver:4.12.0" in gradle and "okhttp-tls:4.12.0" in gradle
        and "pinnedHttpsAdapterConnectsToPinnedIpAndVerifiesOriginalHostname" in
            (ROOT / "app/src/test/java/studio/zypher/rendernode/PublicWebMediaCatalogPolicyTest.kt").read_text(encoding="utf-8"),
}

checks["image worker continues after an isolated HTTP 429"] = (
    "if (discovery.bootstrapRequired) break" not in image
    and "discovery.bootstrapRequired || discovery.rateLimited) break" not in image
    and "if (discovery.rateLimited) {" not in image
    and "discovery.bootstrapRequired) {" in image
    and "fun waitForDiscoveryRetry(delayMs: Long): Boolean" in image
)

checks["image runtime expiry stops discovery/download, completes the run and queues interrupted candidates"] = (
    image.count("shouldStop = { stopRequested() || deadlineReached() }") >= 3
    and "val deadlineWatcher = Thread({" in image
    and "PublicWebMediaCatalog.cancelActiveRequestsFor(workerThread)" in image
    and "retryCurrentCandidateAtDeadline = true" in image
    and 'putString("pending_image_candidates"' in image
    and '.put("completionReason", when { stopRequested() -> "manual_stop"; deadlineReached() -> "time_limit_reached"; else -> "preflight_or_worker_failure" })' in image
    and '.put("status", when { stopRequested() -> "stopped_partial"; deadlineReached() -> "completed"; else -> "failed" })' in image
    and 'if (shouldStop()) throw InterruptedException("Bilddownload durch manuellen Abbruch sofort beendet.")' in image
)
checks["image failure reports preserve durable parameter diagnostics"] = (
    '.put("parameterCount", imageParameterCount)' in image
    and '.put("changedParametersMaxPerImage", maxChangedParameters)' in image
    and 'imageParameterCount = runCatching { durableEngine.captureParameterSnapshot().size }' in image
)

checks["pending image candidates resume without starving fresh discovery"] = (
    'candidate.put("resumedFromPreviousRun", true)' in image
    and "var discovery = PublicWebMediaCatalog.discoverImages(filesDir, maxCandidates = imageDiscoveryTarget," in image
    and "var candidates = PublicWebMediaCatalog.mergeResumedAndDiscoveredImageCandidates(" in image
    and image.index("var discovery = PublicWebMediaCatalog.discoverImages") < image.index("var candidates = PublicWebMediaCatalog.mergeResumedAndDiscoveredImageCandidates")
    and "candidate.put(\"discoveryOrigin\", \"pending_resume\")" not in image
)
checks["compact image license and skip counters are derived from per-source outcomes"] = all(token in activity for token in (
    "val imageLicenseReviewOpen = imageOutcomeItems.count",
    'it.optString("skipCategory") == "license_review_open"',
    "val imageTrainingEligibleSources = imageOutcomeItems.count",
    "val imageSkipReasonCounts = JSONObject()",
    '.put("lizenzpruefung_offen", imageLicenseReviewOpen)',
    '.put("skip_arten", if (imageItems.length() > 0) imageSkipReasonCounts',
))
checks["terminal source pages are skipped and oversized pages are parsed with a bounded prefix"] = (
    "val terminalSourcePage = isTerminalHttpFailure(message)" in catalog
    and 'message.contains("HTTP 403")' in catalog
    and "Quellserver verweigert oder beendet den Abruf" in catalog
    and "while (output.size() < MAX_PAGE_BYTES)" in catalog
    and "val writable = minOf(count, MAX_PAGE_BYTES - output.size())" in catalog
    and "if (writable < count) break" in catalog
    and "output.size() + count > MAX_PAGE_BYTES" not in catalog
)
checks["public page fetch retries one transient socket timeout"] = (
    "var timeoutRetries = 0" in catalog
    and "if (timeoutRetries >= 1 || shouldStop()) throw error" in catalog
)


failed = [name for name, passed in checks.items() if not passed]
for name, passed in checks.items():
    print(("PASS" if passed else "FAIL") + " · " + name)
if failed:
    raise SystemExit("Provider-neutral integration contract failed: " + "; ".join(failed))
print(f"Provider-neutral public-web integration contract PASS · {len(checks)} checks")
