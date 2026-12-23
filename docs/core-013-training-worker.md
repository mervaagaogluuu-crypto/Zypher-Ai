# Zypher AI Core 0.13 Training Worker

The Android app controls the worker; video files are downloaded and prepared on the
training machine. The worker deliberately accepts only the reviewed
`animation2code` source from the repository registry.

## Requirements

- Python 3.10+
- `huggingface_hub` installed in the same Python environment
- `ffmpeg` and `ffprobe` on PATH
- Outbound HTTPS access to Hugging Face
- An HTTPS reverse proxy in front of the worker when accessed from Android

From `android-render-node/tools`, install the dependency and verify the source
registry before starting:

```bash
python -m pip install huggingface_hub
ffmpeg -version
ffprobe -version
python -c "from prepare_zypher_video_data import load_registry, validate_source; s=next(x for x in load_registry()['sources'] if x['id']=='animation2code'); validate_source(s); print(s['id'], s['license'])"
```

## Start the authenticated worker

Generate a unique token with at least 32 characters. Do not commit it, put it in
a public issue, or reuse an unrelated password.

```bash
export ZYPHER_TRAINING_TOKEN="$(python -c 'import secrets; print(secrets.token_urlsafe(48))')"
export ZYPHER_TRAINING_BEHIND_HTTPS_PROXY=1
python zypher_training_service_v013.py --host 127.0.0.1 --port 8787
```

Keep the service bound to loopback. Configure the HTTPS reverse proxy to forward
only the worker API path to `127.0.0.1:8787`, preserving the Authorization header.
Do not expose port 8787 directly to the internet. Android accepts HTTPS URLs only.

## Android setup

In Zypher AI's Training page, enter the public HTTPS base URL and the generated
token, then tap **VERBINDUNG TESTEN**. The token is held only in the current
activity and is not written to app preferences. Start the Animation2Code import
after the connection reports Core 0.13 online.

The app can start one job, poll its state, and request cancellation. A cancelled
or interrupted import retains durable clip checkpoints; starting the import again
uses the existing Hugging Face cache and checkpoints.

## API

- `GET /v1/health`
- `GET /v1/jobs/current`
- `GET /v1/jobs/{job_id}`
- `POST /v1/jobs` with split, fps and max_frames
- `DELETE /v1/jobs/{job_id}`

Every endpoint requires `Authorization: Bearer <token>`. The service rejects
unreviewed sources, invalid splits and unsafe frame limits. It does not accept
arbitrary commands, dataset paths, or arbitrary Hugging Face repositories.

## Capability boundary

Core 0.13 controls the existing Core 0.12 frame-ingestion pipeline. It does not
produce model latents, train the untrained encoders, run Android inference, or
generate videos. The 1,069-item progress display is an estimate based on the
currently registered Animation2Code dataset size; the durable completed-clip
count is the authoritative value.
