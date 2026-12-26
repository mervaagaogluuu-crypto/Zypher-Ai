"""Static contract for the on-device independent video-quality cohort store."""
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
SOURCE = (ROOT / "app/src/main/java/studio/zypher/rendernode/ZypherVideoQualityCohorts.kt").read_text()

checks = {
    "cohorts stored in isolated app-private holdout directory": '"zypher-video-quality-holdout"' in SOURCE,
    "cohort carries unique persistent identifier": '"cohort-" + UUID.randomUUID().toString()' in SOURCE and '"cohortId", cohortId' in SOURCE,
    "holdout is explicitly excluded from training": '"split", "independent_holdout"' in SOURCE and '"trainingEligible", false' in SOURCE,
    "source provenance and license are required": 'sourceUrl.startsWith("https://")' in SOURCE and 'it.license.isNotBlank()' in SOURCE,
    "reference frames are copied and hashed": 'source.copyTo(target' in SOURCE and 'sha256(target)' in SOURCE,
    "before and after phases are separate": '"quality-before.json"' in SOURCE and '"quality-after.json"' in SOURCE,
    "after phase requires before phase": 'Vorher-Messung fehlt' in SOURCE,
    "each phase is immutable": 'Diese Kohortenphase wurde bereits ausgewertet und ist unveränderlich.' in SOURCE,
    "exact same pair set required for evaluation": 'inputs.map { it.pairId }.toSet() == expectedIds' in SOURCE,
    "reference digest is compared across phases": 'beforeReport.optString("referenceDigest") == referenceDigest' in SOURCE,
    "checkpoint hash is recorded": '"checkpointSha256", checkpointSha256.lowercase()' in SOURCE,
    "before-after metric deltas are recorded": '"deltaMaeVsBefore"' in SOURCE and '"deltaPsnrDbVsBefore"' in SOURCE and '"deltaTemporalDifferenceMaeVsBefore"' in SOURCE,
    "pixel and temporal metrics are recorded": '"meanMae"' in SOURCE and '"meanPsnrDb"' in SOURCE and '"meanTemporalDifferenceMae"' in SOURCE,
    "metrics are not misrepresented as semantic prompt score": '.put("metricsAreSemanticPromptScore", false)' in SOURCE,
}

failed = [name for name, passed in checks.items() if not passed]
for name, passed in checks.items():
    print(("PASS " if passed else "FAIL ") + name)
if failed:
    raise SystemExit(f"{len(failed)} cohort contract checks failed")
print(f"PASS all {len(checks)} independent video-quality cohort contracts")
