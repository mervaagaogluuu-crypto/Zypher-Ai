# Zypher AI Core 0.18 — Public Web Video Ingestion

## Scope of this increment

Core 0.18 adds a user-supplied public direct-video-URL path. The app downloads
an HTTP(S) video file to temporary app cache, validates response type and size,
then hands the local temporary file to the existing on-device frame extraction
and training pipeline.

This is the first general web transport path. It is not yet a web crawler,
search engine, platform connector, or arbitrary webpage video extractor.

## Supported in this increment

- User pastes a direct public HTTP(S) video-file URL.
- HTTP redirects are followed only to another valid public HTTP(S) host.
- URLs containing embedded credentials and private/local network hosts are rejected.
- Response must declare a video content type or generic binary content type.
- Download limit: 512 MiB; 64 MiB free-storage reserve.
- Download progress is reported through the existing live training status.
- Downloaded source is passed to the existing local decoder/trainer.
- Temporary downloaded source is deleted after processing.
- Existing model weights, training metrics and checkpoints remain persistent.

The selected source must be reachable without a login, subscription, DRM bypass,
signed private playback API, or anti-bot circumvention. A normal page URL from
Facebook, YouTube, TikTok or another platform usually returns HTML or requires
session credentials; it is not a direct video-file URL and is intentionally
not treated as one.

## Next planned source adapters

- Internet Archive Advanced Search and item metadata for public video records.
- Wikimedia Commons MediaWiki API for freely licensed WebM/Theora video files.
- Optional provider adapters for services whose official API and terms allow
  video discovery and retrieval.
- A provenance/rights manifest per imported item: source page, direct media URL,
  creator, license, retrieval time, checksum and processing result.

Internet Archive exposes a public metadata search API and item metadata/file
listings. Wikimedia Commons exposes a MediaWiki API and hosts freely licensed
video media. Platform adapters must use official, permitted access methods.

## Not a claim

Core 0.18 does not yet search the whole web, extract video from arbitrary web
pages, or download private/social-feed videos. It does not bypass login walls,
DRM, paywalls, signed URLs, or platform restrictions. Search/catalog adapters
and a license-aware queue are separate implementation steps.

All frame decoding and model updates remain on the Android device. The internet
is used only to discover or retrieve allowed source files.


## Temporary storage policy

- Direct web-video downloads are written only to the app-private cache directory.
- The downloaded source is deleted in a `finally` block after the local processing attempt, including failure and cancellation paths.
- The second temporary local-import copy is also deleted in its own `finally` block.
- A force-stop or process crash can prevent `finally` from running. On the next training-service start, stale web downloads and temporary video copies are removed before a new job begins.
- The Training screen reports the current size of tracked temporary video-cache files. This is a live cache estimate, not a device-wide storage meter.
- Model weights, checkpoints, training metrics, hashes and source/license provenance remain persistent. Original videos and extracted frame files do not.
- Cleanup must never delete model weights or checkpoints. If model persistence verification fails, the run is marked failed and the source is still cleaned up; the model checkpoint is not treated as verified.
