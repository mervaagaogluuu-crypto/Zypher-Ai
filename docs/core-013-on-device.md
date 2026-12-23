# Zypher AI Core 0.13 · On-device video data preparation

Core 0.13 runs the dataset acquisition and frame-preparation pipeline directly on
the Android phone. No PC, Python installation, or separately hosted training
server is required.

## What runs on the phone

- Lists the reviewed Animation2Code dataset through the public Hugging Face dataset API.
- Downloads one clip and its metadata at a time over HTTPS, resuming partial downloads where the server supports HTTP Range.
- Requires HTTPS creator provenance and rejects explicit non-commercial / no-AI-training metadata and licenses outside the approved allow-list.
- Extracts up to 12 scaled JPEG frames per clip with Android MediaMetadataRetriever.
- Writes SHA-256 deduplication data and atomic local checkpoints in the app's private storage.
- Processes at most 25 new clips per run to limit heat, memory pressure and storage growth. Start another batch to continue.
- Runs as a user-started Android dataSync foreground service with a persistent notification and pause action.

## Use

Open **Training** and tap **VIDEO-DATEN AUF DIESEM HANDY AUFBEREITEN**.
The app reports progress in the Training page and Android notification. Use
**IMPORT PAUSIEREN** to request a safe pause; the current clip is allowed to
finish and completed clips remain checkpointed.

The prepared data stays inside Zypher AI's private app storage. Uninstalling the
app removes this data. Ensure the phone has at least 750 MB free before starting.
Use Wi-Fi and keep the phone cool. Android or the device vendor may still stop
background work under extreme battery, thermal, memory, or force-stop conditions.

## Important limits

This release performs local data acquisition and frame extraction. It does not
yet train the video encoder, decoder or conditioning encoder, create model
latents, or generate videos. A large video model cannot be trained merely by
downloading frames; the model architecture, memory footprint, training loop,
checkpoint format and thermal/battery budget must first be made suitable for
on-device execution. No external compute is silently used.


## 1.9.1 correction

Fixes Hugging Face repository-relative path matching for `data/train/<example>/animation.mp4`; valid training examples are no longer discarded because their paths do not begin with a slash.


## 1.9.2 correction

Improves Android frame decoding by trying sync-frame and closest-frame retrieval modes, samples timestamps across the clip duration, records codec/duration/resolution diagnostics when decoding fails, and stages frames before committing them so partial output cannot be mistaken for a successful extraction.
