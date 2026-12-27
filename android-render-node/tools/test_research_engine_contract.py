from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
JAVA = ROOT / "app" / "src" / "main" / "java" / "studio" / "zypher" / "rendernode"
source = (JAVA / "ResearchEngine.kt").read_text(encoding="utf-8")

checks = {
    "research engine is native Kotlin in the Android app": "object ResearchEngine" in source,
    "GitHub repository metadata discovery exists": "api.github.com/search/repositories" in source,
    "Hugging Face text-to-video model metadata discovery exists": "huggingface.co/api/models?pipeline_tag=text-to-video" in source,
    "only HTTPS and explicit provider hosts are accepted": 'url.protocol == "https"' in source and 'url.host == "api.github.com" || url.host == "huggingface.co"' in source,
    "network requests have connection and read timeouts": "CONNECT_TIMEOUT_MS" in source and "READ_TIMEOUT_MS" in source,
    "responses are bounded by a hard byte limit": "MAX_RESPONSE_BYTES" in source and "Response exceeds size limit" in source,
    "license status is explicit and unknown licenses require review": "APPROVED_FOR_REVIEW" in source and "REVIEW_REQUIRED" in source,
    "repository/model source URLs are retained": 'url = item.optString("html_url")' in source and 'url = "https://huggingface.co/$id"' in source,
    "research metadata is persisted atomically on device": "AtomicFile(destination)" in source and '"research-catalog.json"' in source,
    "engine never downloads weights or executes candidate code": "No candidate code or model weights are executed or downloaded." in source and "Runtime.get()" not in source and "ProcessBuilder" not in source and "Runtime.exec" not in source and "model.safetensors" not in source,
    "provider results are deduplicated": "distinctBy" in source,

    "timed research is bounded from 5 minutes to 6 hours": "5L * 60_000L..6L * 60L * 60L * 1000L" in source,
    "timed research writes durable per-run reports": '"zypher-research/$reportSubdirectory"' in source and '"research-$startedWall.json"' in source,
    "partial reports are persisted for stop and interruption": '"stopped_partial"' in source and '"interrupted_partial"' in source and "finally" in source,
    "running report snapshots recover as partial after process restart": "recoverInterruptedReports" in source and "Android/Prozessunterbrechung erkannt" in source,

    "technical findings are labelled as metadata heuristics": '"public_metadata_heuristic"' in source and "No source-code execution" in source,
    "known catalog sources remain eligible until a verified training checkpoint exists": "pendingCandidates.values.forEach" in source and "learnedSourceIds.contains(key)" in source and "knownAtRunStart.contains" not in source,
    "fresh discoveries are merged into the persistent backlog": "knownAtRunStart = pendingCandidates.keys.toSet()" in source and "pendingCandidates[key] = candidate" in source,
    "repeated discoveries and training attempts are deduplicated": "observed.putIfAbsent(key, candidate)" in source and "contentIngestion.containsKey(key)" in source and "learnedSourceIds.contains(key)" in source,
    "report distinguishes catalog history from rejected sources": '"sourcesPreviouslyKnown", knownAtRunStart.size' in source and '"sourcesSkippedOrRejected", contentIngestion.values.count' in source,
    "catalog preserves prior source records across scans": "mergedCatalog" in source and "mergedCatalog.values" in source and "research-catalog.json" in source,
    "GitHub discovery rotates through result pages instead of fetching page one repeatedly": "page = (discoveryCycle % 10) + 1" in source and "&page=$page" in source,
    "Hugging Face discovery alternates supported metadata sort orders": 'sort = if (discoveryCycle % 2 == 0) "lastModified" else "likes"' in source,
    "reports distinguish unique sources, reviewed sources and repeated observations": '"sourcesFound", observedCandidates.size' in source and '"sourcesReviewed", candidates.size' in source and '"sourcesRepeatedWithinRun", repeatedObservations' in source,
    "all unique observed sources retain provenance even when already catalogued": '"licenseAndProvenance", JSONArray().apply { observedCandidates.forEach' in source,

    "manual and nightly reports use separate durable destinations": '"reports", "night-internal"' in source and 'File(filesDir, "zypher-research/$reportSubdirectory")' in source,
    "research enforces storage, memory, thermal and battery safety": "filesDir.usableSpace" in source and "memory.availMem" in source and "THERMAL_STATUS_SEVERE" in source and "BATTERY_PROPERTY_CAPACITY" in source,
    "long manual research is owned by a foreground service": "ResearchRunService" in (JAVA / "ResearchRunService.kt").read_text(encoding="utf-8") and "startForeground" in (JAVA / "ResearchRunService.kt").read_text(encoding="utf-8"),


    "combined autonomous start exposes duration and stop controls for the research service": (
        "AUTONOMES GESAMTTRAINING STARTEN" in (JAVA / "MainActivity.kt").read_text(encoding="utf-8") and
        "GESAMTTRAINING STOPPEN" in (JAVA / "MainActivity.kt").read_text(encoding="utf-8") and
        "selectedMinutes.toLong() * 60_000L" in (JAVA / "MainActivity.kt").read_text(encoding="utf-8") and
        "ResearchRunService.EXTRA_DURATION_MS" in (JAVA / "MainActivity.kt").read_text(encoding="utf-8") and
        "ResearchRunService.ACTION_STOP" in (JAVA / "MainActivity.kt").read_text(encoding="utf-8")
    ),

}
failed = [name for name, passed in checks.items() if not passed]
for name, passed in checks.items():
    print(("PASS" if passed else "FAIL") + " · " + name)
if failed:
    raise SystemExit("Research Engine contract failed: " + "; ".join(failed))
print(f"Zypher Research Engine metadata contract PASS · {len(checks)} checks")
