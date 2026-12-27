from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
APP = ROOT / "app" / "src" / "main"
JAVA = APP / "java" / "studio" / "zypher" / "rendernode"
catalog = (JAVA / "WebVideoCatalog.kt").read_text(encoding="utf-8")
service = (JAVA / "OnDeviceVideoTrainingService.kt").read_text(encoding="utf-8")
main = (JAVA / "MainActivity.kt").read_text(encoding="utf-8")
gradle = (ROOT / "app" / "build.gradle.kts").read_text(encoding="utf-8")
manifest = (APP / "AndroidManifest.xml").read_text(encoding="utf-8")
workflow = (ROOT.parent / ".github" / "workflows" / "android-render-node.yml").read_text(encoding="utf-8")

checks = {
    "Release metadata is validated by the central contract": "test_release_metadata_contract.py" in workflow,
    "UI reads its Core version from generated release metadata": "BuildConfig.CORE_VERSION" in main,
    "manual autonomous learning is a distinct action beneath the scheduled overnight card": (\n        'AKTIVES LERNEN ÜBER NACHT' in main\n        and 'AUTONOMES LERNEN · MANUELL' in main\n        and 'action("AUTONOMES LERNEN STARTEN")' in main\n    ),
    "unified UI routes manual start through the shared coordinator and enables autonomous catalog processing": (
        "NightRunCoordinator.startManual(" in main
        and "runVideo = videoChoice.isChecked" in main
        and "runResearch = researchChoice.isChecked" in main
        and "runImages = imageChoice.isChecked" in main
        and "UnifiedAutonomousTrainingCoordinator.start(" in (JAVA / "NightRunCoordinator.kt").read_text(encoding="utf-8")
        and ".putExtra(OnDeviceVideoTrainingService.EXTRA_AUTONOMOUS_CATALOG, true)" in (JAVA / "UnifiedAutonomousTrainingCoordinator.kt").read_text(encoding="utf-8")
    ),
    "service accepts autonomous catalog action": "EXTRA_AUTONOMOUS_CATALOG" in service and "autonomousCatalog" in service,
    "service routes timed autonomous requests into catalog processing": "processAutonomousCatalog(allowMobileData, intentDurationMs)" in service and "EXTRA_RUN_DURATION_MS" in service,
    "autonomous learning uses the configured elapsed-time deadline without a video-count cap": "while (!cancelled.get() && SystemClock.elapsedRealtime() < autonomousDeadlineElapsedRealtime)" in service and "autonomousDeadlineElapsedRealtime = startedAt + boundedDurationMs" in service and "MAX_AUTONOMOUS_VIDEOS_PER_RUN" not in service and "checkStreamingStorage(allowMobileData)" in service,
    "500 frame observations per video are enabled": "FRAMES_PER_CLIP = 500" in service,
    "user can choose a continuous learning duration in the unified dialog": (
        "android.widget.SeekBar(this)" in main
        and "max = 355" in main
        and "selectedMinutes = progress + 5" in main
        and "selectedMinutes.toLong() * 60_000L" in main
        and "durationMs = duration" in (JAVA / "NightRunCoordinator.kt").read_text(encoding="utf-8")
        and ".putExtra(OnDeviceVideoTrainingService.EXTRA_RUN_DURATION_MS, safeDuration)" in (JAVA / "UnifiedAutonomousTrainingCoordinator.kt").read_text(encoding="utf-8")
        and "EXTRA_RUN_DURATION_MS" in service
    ),
    "Internet Archive pagination advances beyond the first page": "&rows=$limit&page=$page&output=json" in catalog,
    "Internet Archive Advanced Search adapter exists": "archive.org/advancedsearch.php" in catalog and "archive.org/metadata/" in catalog,
    "Wikimedia Commons MediaWiki search adapter exists": "commons.wikimedia.org/w/api.php" in catalog and "generator=search" in catalog,
    "only explicitly supported permissive licenses are accepted": "creativecommons.org/licenses/by/4.0" in catalog and "creativecommons.org/licenses/by-sa/4.0" in catalog and "public domain" in catalog,
    "video candidates require a direct video extension and the duration-derived size ceiling": 'name.endsWith(".mp4")' in catalog and "size in 1_024L..maxFileBytes" in catalog,
    "Commons candidates require requested video MIME and size metadata within the duration-derived ceiling": "iiprop=url%7Cmime%7Csize%7Cextmetadata" in catalog and 'mime.startsWith("video/")' in catalog and "bytes !in 1_024L..maxFileBytes" in catalog,
    "completed and rejected source IDs are persisted to skip repeat work": "web_catalog_completed_ids" in service and "web_catalog_rejected_ids" in service and "writeCatalogSet(\"web_catalog_seen_media\"" in service and "web_catalog_page" in service and "gsroffset=" in catalog,
    "catalog provenance is retained without raw media": "web_catalog_records" in service and '"raw_video_saved", false' in service and '"frames_saved", false' in service and "catalogCandidate?.license" in service and "catalogCandidate?.sourcePage" in service,
    "each catalog media item is processed through the on-device video pipeline": "processPublicWebVideo(candidate.mediaUrl, false, candidate, allowMobileData)" in service and "if (catalogCandidate != null) checkStreamingStorage(allowMobileData)" in service,
    "temporary source cleanup remains guaranteed": "downloaded.delete()" in service and "finally" in service,
    "Android foreground data-sync service remains declared": 'android:foregroundServiceType="dataSync"' in manifest,
    "CI uses branch globs and the central release contract": "'feat/**'" in workflow and "test_release_metadata_contract.py" in workflow,
}
failed = [name for name, passed in checks.items() if not passed]
for name, passed in checks.items():
    print(("PASS" if passed else "FAIL") + " · " + name)
if failed:
    raise SystemExit("Active unified autonomous training contract failed: " + "; ".join(failed))
print(f"Active unified autonomous discovery contract PASS · {len(checks)} checks")
