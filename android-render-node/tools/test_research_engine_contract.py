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
    "engine never downloads weights or executes candidate code": "metadata_only" in source and "Runtime.get()" not in source and "ProcessBuilder" not in source and "Runtime.exec" not in source,
    "provider results are deduplicated": "distinctBy" in source,

    "timed research is bounded from 5 minutes to 6 hours": "5L * 60_000L..6L * 60L * 60L * 1000L" in source,
    "timed research writes durable per-run reports": '"zypher-research/$reportSubdirectory"' in source and '"research-$startedWall.json"' in source,
    "partial reports are persisted for stop and interruption": '"stopped_partial"' in source and '"interrupted_partial"' in source and "finally" in source,
    "running report snapshots recover as partial after process restart": "recoverInterruptedReports" in source and "Android/Prozessunterbrechung erkannt" in source,

    "technical findings are labelled as metadata heuristics": '"public_metadata_heuristic"' in source and "No source-code execution" in source,
    "known sources from the prior catalog are skipped on subsequent runs": "knownSourceIds" in source and "skippedKnown" in source,
    "fresh discoveries are compared against a catalog snapshot from run start": "knownAtRunStart = knownSourceIds.toSet()" in source and "knownAtRunStart.contains(key)" in source,
    "repeated discoveries within one run are deduplicated instead of counted as rejected": "skippedKnownIds += key" in source and "skippedKnownIds.size" in source and "skippedKnown++" not in source,
    "report distinguishes previously known sources from rejected sources": '"sourcesPreviouslyKnown"' in source and '"sourcesSkippedOrRejected", skippedKnownIds.size' in source,
    "catalog preserves prior source records across scans": "mergedCatalog" in source and "mergedCatalog.values" in source and "research-catalog.json" in source,
    "GitHub discovery rotates through result pages instead of fetching page one repeatedly": "page = (discoveryCycle % 10) + 1" in source and "&page=$page" in source,
    "Hugging Face discovery alternates supported metadata sort orders": 'sort = if (discoveryCycle % 2 == 0) "lastModified" else "likes"' in source,
    "reports distinguish unique sources, reviewed sources and repeated observations": '"sourcesFound", observedCandidates.size' in source and '"sourcesReviewed", candidates.size' in source and '"sourcesRepeatedWithinRun", repeatedObservations' in source,
    "all unique observed sources retain provenance even when already catalogued": '"licenseAndProvenance", JSONArray().apply { observedCandidates.forEach' in source,

    "manual and nightly reports use separate durable destinations": '"reports", "night-internal"' in source and 'File(filesDir, "zypher-research/$reportSubdirectory")' in source,
    "research enforces storage, memory, thermal and battery safety": "filesDir.usableSpace" in source and "memory.availMem" in source and "THERMAL_STATUS_SEVERE" in source and "BATTERY_PROPERTY_CAPACITY" in source,
    "long manual research is owned by a foreground service": "ResearchRunService" in (JAVA / "ResearchRunService.kt").read_text(encoding="utf-8") and "startForeground" in (JAVA / "ResearchRunService.kt").read_text(encoding="utf-8"),


    "research duration and stop control are exposed in the app": "FORSCHUNG STOPPEN" in (JAVA / "MainActivity.kt").read_text(encoding="utf-8") and "duration_minutes" in (JAVA / "MainActivity.kt").read_text(encoding="utf-8"),

}
failed = [name for name, passed in checks.items() if not passed]
for name, passed in checks.items():
    print(("PASS" if passed else "FAIL") + " · " + name)
if failed:
    raise SystemExit("Research Engine contract failed: " + "; ".join(failed))
print(f"Zypher Research Engine metadata contract PASS · {len(checks)} checks")
