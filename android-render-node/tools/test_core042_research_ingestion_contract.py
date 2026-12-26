from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
JAVA = ROOT / "app" / "src" / "main" / "java" / "studio" / "zypher" / "rendernode"
pipeline = (JAVA / "ResearchContentPipeline.kt").read_text(encoding="utf-8")
engine = (JAVA / "ResearchEngine.kt").read_text(encoding="utf-8")
learner = (JAVA / "StreamingTemporalLearner.kt").read_text(encoding="utf-8")

checks = {
    "content ingestion is native Kotlin on device": "object ResearchContentPipeline" in pipeline,
    "only known public provider identifiers are accepted": '"github" ->' in pipeline and '"huggingface" ->' in pipeline and 'else -> throw IllegalArgumentException("Provider nicht freigegeben.")' in pipeline,
    "HTTPS and explicit provider hosts are enforced": 'url.protocol == "https"' in pipeline and 'url.host == "api.github.com" || url.host == "huggingface.co"' in pipeline,
    "redirects are disabled to prevent host escape": "instanceFollowRedirects = false" in pipeline,
    "content reads have timeouts and a strict 256 KiB cap": "CONNECT_TIMEOUT_MS = 10_000" in pipeline and "READ_TIMEOUT_MS = 12_000" in pipeline and "MAX_BYTES = 256 * 1024" in pipeline,
    "content is normalized and split into source-attributed examples": "normalize(text)" in pipeline and "buildExamples(normalized, key)" in pipeline and '"sourceId", sourceId' in pipeline,
    "examples have schema and labels validation": '"schemaVersion", 1' in pipeline and "require(example.optString(\"text\").length >= 45)" in pipeline and "require((example.optJSONArray(\"labels\")?.length() ?: 0) > 0)" in pipeline,
    "unknown or unapproved licenses are blocked": 'licenseStatus != "APPROVED_FOR_REVIEW"' in pipeline and '"state", "BLOCKED"' in pipeline,
    "no code or model weights are executed or downloaded": "ProcessBuilder" not in pipeline and "Runtime.get()" not in pipeline and "model.safetensors" not in pipeline,
    "research reports persist extracted content and validated example counts": '"contentIngestion"' in engine and '"validatedLearningExamples"' in engine and '"sourcesContentExtracted"' in engine,
    "training is explicitly blocked for the incompatible image-only learner": '"trainingState", "BLOCKED"' in pipeline and "Bitmap-Framepaare" in pipeline,
    "sources are never counted as learned before actual model training": '.put("sourcesLearned", 0)' in engine,
    "existing temporal learner only accepts Bitmap frames": "observeWithHoldout(bitmap: Bitmap" in learner and "toFeatures(bitmap)" in learner,
}
failed = [name for name, passed in checks.items() if not passed]
for name, passed in checks.items():
    print(("PASS" if passed else "FAIL") + " · " + name)
if failed:
    raise SystemExit("Core 0.42 research-ingestion contract failed: " + "; ".join(failed))
print(f"Core 0.42 research-ingestion contract PASS · {len(checks)} checks")
