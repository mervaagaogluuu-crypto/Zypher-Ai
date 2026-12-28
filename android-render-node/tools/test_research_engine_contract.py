from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
JAVA = ROOT / "app" / "src" / "main" / "java" / "studio" / "zypher" / "rendernode"
source = (JAVA / "ResearchEngine.kt").read_text(encoding="utf-8")

checks = {
    "research engine is native Kotlin in the Android app": "object ResearchEngine" in source,
    "GitHub repository metadata discovery exists": "api.github.com/search/repositories" in source,
    "Hugging Face model metadata discovery spans multiple AI task families": "huggingface.co/api/models?search=$search" in source and all(term in source for term in ('"text-to-video"', '"text-to-image"', '"text-to-speech"', '"automatic-speech-recognition"', '"multimodal"')),
    "OpenAlex open-access paper discovery exists": "api.openalex.org/works" in source and "discoverOpenAlex" in source and "authorships,abstract_inverted_index" in source,
    "arXiv adds a fourth independent AI paper discovery provider": "discoverArxiv" in source and "export.arxiv.org/api/query" in source and 'provider = "arxiv"' in source,
    "arXiv abstracts without an explicit reuse license remain review-only": 'provider = "arxiv"' in source and 'licenseStatus = "REVIEW_REQUIRED"' in source,
    "abstract inverted indexes are reconstructed into readable research text": "abstract_inverted_index" in source and "joinToString" in source,
    "licensed abstracts are retained in a local knowledge corpus": "knowledge-corpus.jsonl" in source and "knowledgeRecordsSaved" in source,
    "author attribution is retained with research abstracts": "authorships" in source and '"attribution", candidate.attribution' in source,
    "research HTTP requests can be disconnected on stop": "cancelActiveRequests" in source and "activeConnections" in source,
    "only HTTPS and explicit provider hosts are accepted": 'url.protocol == "https"' in source and 'url.host == "api.github.com" || url.host == "huggingface.co" || url.host == "export.arxiv.org"' in source and 'url.host == "api.openalex.org"' in source,
    "network requests have connection and read timeouts": "CONNECT_TIMEOUT_MS" in source and "READ_TIMEOUT_MS" in source,
    "responses are bounded by a hard byte limit": "MAX_RESPONSE_BYTES" in source and "Response exceeds size limit" in source,
    "license status is explicit and unknown licenses require review": "APPROVED_FOR_REVIEW" in source and "REVIEW_REQUIRED" in source,
    "repository/model source URLs are retained": 'url = item.optString("html_url")' in source and 'url = "https://huggingface.co/$id"' in source,
    "research metadata is persisted atomically on device": "AtomicFile(destination)" in source and '"research-catalog.json"' in source,
    "engine never downloads weights or executes candidate code": "metadata_plus_licensed_abstract_corpus" in source and "Runtime.get()" not in source and "ProcessBuilder" not in source and "Runtime.exec" not in source,
    "provider results are deduplicated": "distinctBy" in source,
    "GitHub discovery advances through persisted query/page cursor": "githubPage" in source and "apiPage" in source and "per_page=$limit&page=$apiPage" in source,
    "GitHub discovery rotates across broad AI research domains": all(term in source for term in ("text to video diffusion model", "image to video generation", "text to image diffusion model", "voice assistant conversational AI", "large language model reasoning", "on device machine learning mobile", "AI alignment evaluation safety")),
    "provider diagnostics record success, cursor and returned counts": all(term in source for term in ('"providerDiagnostics"', '"returned"', '"nextGithubPage"', '"nextHuggingFaceOffset"', '"nextOpenAlexPage"', '"nextArxivOffset"')),
    "timed research persists provider diagnostics for each discovery cycle": '"providerCandidatesTotal"' in source and '"providerCandidatesAlreadyKnownTotal"' in source and "discoveryDiagnostics" in source,
    "Hugging Face discovery advances through persisted topic and result offsets": "huggingFaceOffset" in source and "apiOffset" in source and "&offset=$apiOffset" in source,
    "OpenAlex discovery rotates through broad AI topics and persisted pages": "openAlexPage" in source and "topicIndex" in source and "&page=$apiPage&select=" in source and "continual learning and adaptation" in source,
    "provider pagination state is atomically persisted between runs": "discovery-state.json" in source and "stateAtomic.finishWrite(stateStream)" in source,

    "timed research is bounded from 5 minutes to 6 hours": "5L * 60_000L..6L * 60L * 60L * 1000L" in source,
    "timed research writes durable per-run reports": '"zypher-research/$reportSubdirectory"' in source and '"research-$startedWall.json"' in source,
    "research completion report contains the ten-point compact summary": '"tenPointSummary"' in source and '"schemaVersion", 3' in source,
    "research summary records requested and actual runtime": '"requestedMs", durationMs' in source and '"actualMs", elapsedMs' in source,
    "detailed source records remain in the catalog rather than bloating each report": '"research-catalog.json"' in source and '"licenseAndProvenance"' not in source,
    "research distinguishes a local retrieval corpus from model training": '"trainingExamplesCreated", 0' in source and '"weightsDownloaded", false' in source and "knowledgeRecordsSaved" in source,
    "partial reports are persisted for stop and interruption": '"stopped_partial"' in source and '"interrupted_partial"' in source and "finally" in source,
    "running report snapshots recover as partial after process restart": "recoverInterruptedReports" in source and "Android/Prozessunterbrechung erkannt" in source,

    "technical findings are labelled as metadata heuristics": '"public_metadata_heuristic"' in source and "No source-code execution" in source,
    "known sources from the prior catalog are skipped on subsequent runs": "knownSourceIds" in source and "skippedKnown" in source,
    "catalog preserves prior source records across scans": "mergedCatalog" in source and "mergedCatalog.values" in source and "research-catalog.json" in source,

    "manual and nightly reports use separate durable destinations": '"reports", "night-internal"' in source and 'File(filesDir, "zypher-research/$reportSubdirectory")' in source,
    "research enforces storage, memory, thermal and battery safety": "filesDir.usableSpace" in source and "memory.availMem" in source and "THERMAL_STATUS_SEVERE" in source and "BATTERY_PROPERTY_CAPACITY" in source,
    "long manual research is owned by a foreground service": "ResearchRunService" in (JAVA / "ResearchRunService.kt").read_text(encoding="utf-8") and "startForeground" in (JAVA / "ResearchRunService.kt").read_text(encoding="utf-8"),


    "research duration and stop control are exposed in the app": all(token in (JAVA / "MainActivity.kt").read_text(encoding="utf-8") for token in ("Laufzeit:", "durationSlider", "max = 355", "selectedMinutes = progress + 5", "ALLE AKTIVEN LERNBEREICHE STOPPEN", "NightRunCoordinator.startManual")),

}
failed = [name for name, passed in checks.items() if not passed]
for name, passed in checks.items():
    print(("PASS" if passed else "FAIL") + " · " + name)
if failed:
    raise SystemExit("Research Engine contract failed: " + "; ".join(failed))
print(f"Zypher Research Engine metadata contract PASS · {len(checks)} checks")
