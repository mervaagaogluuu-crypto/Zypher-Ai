from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
APP = ROOT / "app/src/main/java/studio/zypher/rendernode"
activity = (APP / "MainActivity.kt").read_text(encoding="utf-8")
catalog = (APP / "PublicWebMediaCatalog.kt").read_text(encoding="utf-8")
image = (APP / "AutonomousImageTrainingService.kt").read_text(encoding="utf-8")
video = (APP / "OnDeviceVideoTrainingService.kt").read_text(encoding="utf-8")
research = (APP / "ResearchEngine.kt").read_text(encoding="utf-8")

checks = {
    "user can manage public HTTPS bootstrap URLs from the Training screen":
        "ÖFFENTLICHE STARTQUELLEN VERWALTEN" in activity
        and "PublicWebMediaCatalog.loadSeeds(filesDir)" in activity
        and "PublicWebMediaCatalog.saveSeeds(filesDir" in activity,
    "bootstrap URLs are normalized, deduplicated and bounded":
        "normalizePublicUrl(it)" in catalog and ".distinct().take(50)" in catalog,
    "image learning uses the provider-neutral persisted crawler":
        "PublicWebMediaCatalog.discoverImages(filesDir" in image
        and "searchCohorts" not in image and "Wikimedia Commons · 6 subject cohorts" not in image,
    "video learning uses the provider-neutral persisted crawler":
        "PublicWebMediaCatalog.discoverVideos(filesDir" in video
        and "WebVideoCatalog.discover(10, page, maxVideoBytes)" not in video,
    "video learning records crawler rate limits and bootstrap requirements":
        "discovery.rateLimited" in video and "discovery.bootstrapRequired" in video,
    "video learning exits when its durable frontier is exhausted":
        "discovery.remainingFrontier == 0" in video,
    "research bootstraps from the same user-managed seed list":
        "PublicWebMediaCatalog.loadSeeds(filesDir)" in research,
    "all three discovery workers share the same provider-neutral seed store":
        'File(directory, "start-urls.txt")' in catalog,
    "unknown or restrictive media licenses are rejected before ingestion":
        "isReusableLicense(item.license" in catalog and "NON-COMMERCIAL" in catalog
        and "NO DERIVATIVES" in catalog,
    "crawler respects robots policy and blocks private network targets":
        "robotsAllowed(pageUrl)" in catalog and "requirePublicHost(uri.host)" in catalog
        and "isSiteLocalAddress" in catalog,
    "image provenance preserves the actual discovered source page": 
        'page.optString("sourcePage")' in image and "Wikimedia Commons" not in image,
    "image reports identify the provider-neutral public web source":
        '"sourceProvider", "Public web"' in image and '"searchCohorts"' not in image,
    "image report exposes crawler bootstrap and rate-limit diagnostics":
        '"discoveryBootstrapRequired", discovery.bootstrapRequired' in image
        and '"discoveryRateLimited", discovery.rateLimited' in image,
    "CC BY and CC BY-SA records explicitly require attribution":
        'item.license.trim().uppercase(Locale.ROOT).startsWith("CC BY")' in catalog,
    "robots policy cache is scoped by scheme, host and port":
        'URI(uri.scheme, null, uri.host, uri.port, null, null, null).toASCIIString()' in catalog,
}

failed = [name for name, passed in checks.items() if not passed]
for name, passed in checks.items():
    print(("PASS" if passed else "FAIL") + " · " + name)
if failed:
    raise SystemExit("Provider-neutral integration contract failed: " + "; ".join(failed))
print(f"Provider-neutral public-web integration contract PASS · {len(checks)} checks")
