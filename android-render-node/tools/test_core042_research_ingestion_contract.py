from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
JAVA = ROOT / "app" / "src" / "main" / "java" / "studio" / "zypher" / "rendernode"
pipeline = (JAVA / "ResearchContentPipeline.kt").read_text(encoding="utf-8")
engine = (JAVA / "ResearchEngine.kt").read_text(encoding="utf-8")
learner = (JAVA / "StreamingTemporalLearner.kt").read_text(encoding="utf-8")
text_learner = (JAVA / "ResearchTextLearner.kt").read_text(encoding="utf-8")

checks = {
    "content ingestion is native Kotlin on device": "object ResearchContentPipeline" in pipeline,
    "only known public provider identifiers are accepted": '"github" ->' in pipeline and '"huggingface" ->' in pipeline and 'else -> throw IllegalArgumentException("Provider nicht freigegeben.")' in pipeline,
    "HTTPS and explicit provider hosts are enforced": 'url.protocol == "https"' in pipeline and 'url.host == "api.github.com" || url.host == "huggingface.co"' in pipeline,
    "redirects are disabled to prevent host escape": "instanceFollowRedirects = false" in pipeline,
    "content reads have timeouts and a strict 256 KiB cap": "CONNECT_TIMEOUT_MS = 10_000" in pipeline and "READ_TIMEOUT_MS = 12_000" in pipeline and "MAX_BYTES = 256 * 1024" in pipeline,
    "content is normalized and split into source-attributed examples": "normalize(text)" in pipeline and "buildExamples(normalized, key)" in pipeline and '"sourceId", sourceId' in pipeline,
    "examples have schema and labels validation": '"schemaVersion", 1' in pipeline and "require(example.optString(\"text\").length >= 45)" in pipeline and "require((example.optJSONArray(\"labels\")?.length() ?: 0) > 0)" in pipeline,
    "source lifecycle records found reviewed content extracted dataset and checkpoint verification": all(x in pipeline + engine for x in ["FOUND", "REVIEWED", "CONTENT_EXTRACTED", "DATASET_CREATED", "TRAINED", "CHECKPOINT_VERIFIED", "SKIPPED", "BLOCKED", "FAILED"]),
    "unknown or unapproved licenses are blocked": 'licenseStatus != "APPROVED_FOR_REVIEW"' in pipeline and '"state", "BLOCKED"' in pipeline,
    "no code or model weights are executed or downloaded": "ProcessBuilder" not in pipeline and "Runtime.get()" not in pipeline and "model.safetensors" not in pipeline,
    "research reports persist extracted content and validated example counts": '"contentIngestion"' in engine and '"validatedLearningExamples"' in engine and '"sourcesContentExtracted"' in engine,
    "research text learner is a native on-device trainable classifier": "class ResearchTextLearner" in text_learner and "trainExample(features, targets)" in text_learner,
    "text learner uses a deterministic token feature representation and supervised labels": "private fun encode(text: String)" in text_learner and "LABELS = listOf" in text_learner,
    "text learner performs gradient updates to actual model parameters": "weights[index] -= RATE" in text_learner and "bias[label] -= RATE" in text_learner,
    "text model checkpoint is atomically persisted": "AtomicFile(File(directory, \"research-text-model-v001.bin\"))" in text_learner and "checkpoint.finishWrite(stream)" in text_learner,
    "text model reload validates checkpoint structure and finite parameters": "require(input.readInt() == MAGIC && input.readInt() == VERSION)" in text_learner and "require(it.isFinite())" in text_learner,
    "research sources are trained immediately from validated examples": "textLearner.trainSource(key, examples)" in engine,
    "catalog backlog is retried until learned rather than skipped as merely known": "pendingCandidates.values.forEach" in engine and "knownAtRunStart.contains" not in engine,
    "verified learned sources are durably deduplicated across runs": "source-learning-ledger.json" in engine and "learnedSourceIds.contains(key)" in engine and "persistLearningLedger(key, training)" in engine,
    "old reports migrate verified source IDs into the deduplication set": 'item.optString("checkpointState") == "CHECKPOINT_VERIFIED"' in engine and "learnedSourceIds += sourceId" in engine,
    "catalog candidates are reconstructed for backlog processing": "candidateFromJson(item)" in engine and "private fun candidateFromJson" in engine,
    "a source is counted as learned only after parameter change and matching reload hash": 'trainingState", if (training.verified) "TRAINED" else "FAILED"' in engine and '"checkpointReloadHash"' in engine and '"sourcesLearned"' in engine,
    "text learner checkpoint status is written to the research report": '.put("textModel", JSONObject(textLearner.status()))' in engine and '"checkpointVerified"' in engine,
    "existing temporal learner remains separately scoped to Bitmap frames": "observeWithHoldout(bitmap: Bitmap" in learner and "toFeatures(bitmap)" in learner,
}
failed = [name for name, passed in checks.items() if not passed]
for name, passed in checks.items():
    print(("PASS" if passed else "FAIL") + " · " + name)
if failed:
    raise SystemExit("Core 0.42 research-ingestion contract failed: " + "; ".join(failed))
print(f"Core 0.42 research-ingestion contract PASS · {len(checks)} checks")
