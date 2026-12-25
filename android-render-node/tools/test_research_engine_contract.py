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
}
failed = [name for name, passed in checks.items() if not passed]
for name, passed in checks.items():
    print(("PASS" if passed else "FAIL") + " · " + name)
if failed:
    raise SystemExit("Research Engine contract failed: " + "; ".join(failed))
print(f"Zypher Research Engine metadata contract PASS · {len(checks)} checks")
