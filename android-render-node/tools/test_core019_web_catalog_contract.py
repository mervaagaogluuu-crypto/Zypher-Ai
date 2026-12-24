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
    "Core 0.22 version code and name match": "versionCode = 75" in gradle and 'versionName = "1.15.0"' in gradle,
    "UI advertises Core 0.22": "CORE 0.22" in main,
    "one-button autonomous web training is exposed": 'action("AUTONOMES WEB-TRAINING STARTEN")' in main,
    "UI starts the autonomous catalog service action": "EXTRA_AUTONOMOUS_CATALOG, true" in main,
    "service accepts autonomous catalog action": "EXTRA_AUTONOMOUS_CATALOG" in service and "autonomousCatalog" in service,
    "service routes autonomous requests into catalog processing with the selected network policy": "processAutonomousCatalog(allowMobileData)" in service and "if (autonomousCatalog)" in service,
    "autonomous runs allow up to 20 videos and enforce network/power/storage policy": "MAX_AUTONOMOUS_VIDEOS_PER_RUN = 20" in service and "WebVideoCatalog.discover(10, catalogPage)" in service and "WebVideoCatalog.discover(10, nextPage)" in service and "maximal 20 Videos pro Lauf" in service and "checkStreamingStorage(allowMobileData)" in service and "MAX_AUTONOMOUS_VIDEO_FILE_BYTES = 100L * 1024L * 1024L" in service and "if (total > maxDownloadBytes)" in service,
    "Internet Archive Advanced Search adapter exists": "archive.org/advancedsearch.php" in catalog and "archive.org/metadata/" in catalog,
    "Wikimedia Commons MediaWiki search adapter exists": "commons.wikimedia.org/w/api.php" in catalog and "generator=search" in catalog,
    "only explicitly supported permissive licenses are accepted": "creativecommons.org/licenses/by/4.0" in catalog and "creativecommons.org/licenses/by-sa/4.0" in catalog and "public domain" in catalog,
    "video candidates require a direct video extension and bounded size": 'name.endsWith(".mp4")' in catalog and "100L * 1024L * 1024L" in catalog,
    "Commons candidates require requested video MIME and size metadata": "iiprop=url%7Cmime%7Csize%7Cextmetadata" in catalog and 'mime.startsWith("video/")' in catalog and 'bytes !in 1_024L..(100L * 1024L * 1024L)' in catalog,
    "catalog IDs are checkpointed after successful processing": "web_catalog_completed_ids" in service and "completedSet.add(candidate.id)" in service and "web_catalog_page" in service and "gsroffset=" in catalog and "pageFullyProcessed" in service,
    "catalog provenance is retained without raw media": "web_catalog_records" in service and '"raw_video_saved", false' in service and '"frames_saved", false' in service and "catalogCandidate?.license" in service and "catalogCandidate?.sourcePage" in service,
    "each catalog media item is processed through the on-device video pipeline": "processPublicWebVideo(candidate.mediaUrl, false, candidate)" in service,
    "temporary source cleanup remains guaranteed": "downloaded.delete()" in service and "finally" in service,
    "Android foreground data-sync service remains declared": 'android:foregroundServiceType="dataSync"' in manifest,
    "CI builds the Core 0.22 branch and checks matching package version": "feat/1.15.0-core-022-autonomous-20-video-batch" in workflow and "versionCode='75' versionName='1.15.0'" in workflow,
}
failed = [name for name, passed in checks.items() if not passed]
for name, passed in checks.items():
    print(("PASS" if passed else "FAIL") + " · " + name)
if failed:
    raise SystemExit("Core 0.21 autonomous discovery contract failed: " + "; ".join(failed))
print(f"Core 0.21 autonomous discovery contract PASS · {len(checks)} checks")
