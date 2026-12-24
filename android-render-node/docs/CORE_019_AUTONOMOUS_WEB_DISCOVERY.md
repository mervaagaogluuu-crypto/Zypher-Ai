# Zypher AI 1.12.0 — Core 0.19 Autonomous Public Video Discovery

## What this increment adds

Core 0.19 adds a one-button autonomous discovery path in the Android Training screen. It searches two public catalogs:

- Internet Archive Advanced Search and item metadata.
- Wikimedia Commons MediaWiki search and image metadata.

Discovery is bounded to at most 8 candidates per catalog (16 total). Each selected media file must be at most 100 MiB, and at most 4 videos are trained per run. Training requires Wi-Fi, at least 64 MiB free storage, a non-critical battery level and a non-severe thermal state. Each candidate must expose a direct video file URL and pass a conservative license allowlist. The initial allowlist accepts CC0, public-domain declarations, CC BY 4.0 and CC BY-SA 4.0. Unsupported or unclear licenses are skipped.

For each selected candidate, Zypher downloads the direct media file into app-private cache, routes it through the existing on-device video decoder and learner, and deletes the temporary source. Candidate ID, title, source page, direct media URL, creator, license and processing timestamp are kept in a local catalog ledger. Completed IDs and catalog pagination are checkpointed so the same candidate is not learned again and later catalog pages can be discovered on subsequent runs.

## Device-only processing

Discovery metadata and media are fetched over the network. Video decoding, frame extraction and model updates continue to run on the Android device. The existing foreground data-sync service, progress notification, cancellation path and temporary-file cleanup are reused.

The current candidate queue is deliberately bounded. Android may pause or terminate long-running foreground work due to OS execution budgets, force-stop, battery or OEM restrictions. The last completed catalog item remains checkpointed; interrupted in-flight work may need to be retried.

## Important limits

- This is not a crawler of the entire web.
- Facebook, YouTube, TikTok and other social feeds are not scraped.
- No login, private session, DRM, paywall, signed playback API or anti-bot restriction is bypassed.
- Facebook support is not included. It requires a permitted official API integration and the relevant user/app authorization.
- Catalog metadata and license labels are best-effort source declarations, not a legal determination. The app records the source and declared license so it can be reviewed.
- A candidate may still fail download or Android decoding; such a failure is reported and does not count as completed.
- Catalog candidates pass through the same verified on-device learner as local imports, with their declared source and license written into the training checkpoint. This release adds discovery and queue orchestration; it does not yet turn the learned temporal model into a generative video model.

## Validation

CI runs the Core 0.19 source-contract test alongside the existing Core 0.18 web-import and Core 0.17 model-persistence checks. A successful CI build does not replace testing the actual APK on the target Samsung device.
