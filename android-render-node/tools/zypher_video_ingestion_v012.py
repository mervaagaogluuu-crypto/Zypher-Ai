"""Core 0.12 resumable, provenance-first video dataset ingestion.

This prepares frame sequences only. It does not create latents, train weights,
or provide Android inference/video generation. Hugging Face Hub's local cache
provides resumable file downloads; this module adds durable per-clip checkpoints.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import os
import shutil
import subprocess
import tempfile
from pathlib import Path
from typing import Any

from prepare_zypher_video_data import (
    ACCEPTED_LICENSES, REGISTRY, extract_frames, load_registry, probe_video,
    validate_source,
)

PIPELINE_VERSION = "zypher-video-data-v0.12"


def atomic_json(path: Path, payload: dict[str, Any]) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    fd, temporary = tempfile.mkstemp(prefix=path.name + ".", suffix=".tmp", dir=path.parent)
    try:
        with os.fdopen(fd, "w", encoding="utf-8") as stream:
            json.dump(payload, stream, indent=2, ensure_ascii=False)
            stream.write("\n")
            stream.flush()
            os.fsync(stream.fileno())
        os.replace(temporary, path)
    finally:
        if os.path.exists(temporary):
            os.unlink(temporary)


def sha256_file(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def validate_item_rights(metadata: dict[str, Any], source: dict[str, Any]) -> None:
    """Reject explicit item-level restrictions; require creator provenance."""
    creator_url = str(metadata.get("url", "")).strip()
    if not creator_url.startswith("https://"):
        raise ValueError("missing_creator_attribution")
    item_license = str(metadata.get("license", source["license"])).strip()
    if item_license not in ACCEPTED_LICENSES:
        raise ValueError("item_license_not_approved_for_product_training")
    for field in ("ai_training_allowed", "commercial_use_allowed"):
        if field in metadata and metadata[field] is not True:
            raise ValueError(f"item_{field}_not_allowed")
    if metadata.get("rights_reviewed") is False:
        raise ValueError("item_rights_not_reviewed")


def download_dataset(source: dict[str, Any], cache_dir: Path, split: str) -> Path:
    validate_source(source)
    if source.get("kind") != "huggingface_dataset":
        raise ValueError("source_is_not_a_huggingface_dataset")
    try:
        from huggingface_hub import snapshot_download
    except ImportError as exc:
        raise RuntimeError("install huggingface_hub to download approved datasets") from exc

    cache_dir.mkdir(parents=True, exist_ok=True)
    state_path = cache_dir / f"{source['id']}_{split}_download.json"
    atomic_json(state_path, {
        "pipeline": PIPELINE_VERSION, "source_id": source["id"], "split": split,
        "status": "downloading_or_resuming", "cache_dir": str(cache_dir.resolve()),
    })
    # snapshot_download resumes incomplete files from the Hub cache on subsequent runs.
    snapshot = Path(snapshot_download(
        repo_id=str(source["repository"]), repo_type="dataset",
        revision=str(source.get("revision", "main")), cache_dir=str(cache_dir),
        allow_patterns=[f"data/{split}/*/animation.mp4", f"data/{split}/*/metadata.json"],
    ))
    atomic_json(state_path, {
        "pipeline": PIPELINE_VERSION, "source_id": source["id"], "split": split,
        "status": "download_complete", "snapshot": str(snapshot.resolve()),
    })
    return snapshot


def prepare_resumable(source: dict[str, Any], source_root: Path, output: Path,
                      split: str, fps: int = 8, max_frames: int = 64) -> dict[str, Any]:
    validate_source(source)
    if fps < 1 or max_frames < 2:
        raise ValueError("fps_must_be_positive_and_max_frames_at_least_two")
    videos = sorted(source_root.glob(f"data/{split}/*/animation.mp4"))
    if not videos:
        raise ValueError(f"no_video_files_found_for_split_{split}")

    output.mkdir(parents=True, exist_ok=True)
    checkpoint_path = output / f"{source['id']}_{split}_checkpoint.json"
    manifest_path = output / f"{source['id']}_{split}_manifest.json"
    index_path = output / "sha256_index.json"
    checkpoint = json.loads(checkpoint_path.read_text(encoding="utf-8")) if checkpoint_path.exists() else {}
    if checkpoint.get("pipeline") != PIPELINE_VERSION or checkpoint.get("source_id") != source["id"] or checkpoint.get("split") != split:
        checkpoint = {"pipeline": PIPELINE_VERSION, "source_id": source["id"], "split": split, "clips": {}}
    index = json.loads(index_path.read_text(encoding="utf-8")) if index_path.exists() else {}
    records = list(checkpoint.get("clips", {}).values())
    duplicates = int(checkpoint.get("duplicate_count", 0))
    duplicate_clips = set(checkpoint.get("duplicate_clips", []))
    # Rebuild missing global index entries from the durable checkpoint.
    for saved in records:
        digest = saved.get("sha256")
        if digest:
            index.setdefault(digest, {"source_id": source["id"], "split": split, "clip_id": saved.get("clip_id", "")})

    for video in videos:
        clip_id = video.parent.name
        metadata_path = video.parent / "metadata.json"
        if not metadata_path.is_file():
            raise ValueError(f"missing_provenance_metadata:{clip_id}")
        metadata = json.loads(metadata_path.read_text(encoding="utf-8"))
        validate_item_rights(metadata, source)
        digest = sha256_file(video)

        previous = checkpoint["clips"].get(clip_id)
        if previous and previous.get("sha256") == digest and previous.get("frame_count", 0) >= 2:
            frame_dir = output / previous["frames_directory"]
            if len(list(frame_dir.glob("frame_*.jpg"))) == previous["frame_count"]:
                continue

        existing = index.get(digest)
        if existing:
            if clip_id not in duplicate_clips:
                duplicate_clips.add(clip_id)
                duplicates += 1
                checkpoint["duplicate_count"] = duplicates
                checkpoint["duplicate_clips"] = sorted(duplicate_clips)
                atomic_json(checkpoint_path, checkpoint)
            continue

        frame_dir = output / "frames" / clip_id
        if frame_dir.exists():
            shutil.rmtree(frame_dir)
        technical = probe_video(video)
        frame_count = extract_frames(video, frame_dir, fps, max_frames)
        if frame_count < 2:
            shutil.rmtree(frame_dir, ignore_errors=True)
            raise ValueError(f"insufficient_frames:{clip_id}")

        record = {
            "clip_id": clip_id, "source_id": source["id"], "dataset": source["repository"],
            "source_url": source["source_url"], "creator_url": metadata["url"],
            "license": metadata.get("license", source["license"]),
            "license_url": source.get("license_url", ""), "attribution": source["attribution"],
            "sha256": digest, **technical, "prepared_fps": fps, "frame_count": frame_count,
            "frames_directory": str(frame_dir.relative_to(output)), "split": split,
        }
        checkpoint["clips"][clip_id] = record
        checkpoint["duplicate_count"] = duplicates
        index[digest] = {"source_id": source["id"], "split": split, "clip_id": clip_id}
        atomic_json(checkpoint_path, checkpoint)
        atomic_json(index_path, index)
        records = list(checkpoint["clips"].values())
        atomic_json(manifest_path, {
            "schema_version": 1, "pipeline": PIPELINE_VERSION, "source_id": source["id"],
            "source_license": source["license"], "source_reviewed": True,
            "ai_training_allowed": True, "commercial_use_allowed": True, "split": split,
            "clip_count": len(records), "duplicate_count": duplicates,
            "frames_are_latents": False, "training_ready": False,
            "blocked_reason": "Frame sequences are not latents; encoder integration and latent validation remain required.",
            "clips": records,
        })

    records = list(checkpoint["clips"].values())
    atomic_json(manifest_path, {
        "schema_version": 1, "pipeline": PIPELINE_VERSION, "source_id": source["id"],
        "source_license": source["license"], "source_reviewed": True,
        "ai_training_allowed": True, "commercial_use_allowed": True, "split": split,
        "clip_count": len(records), "duplicate_count": duplicates,
        "frames_are_latents": False, "training_ready": False,
        "blocked_reason": "Frame sequences are not latents; encoder integration and latent validation remain required.",
        "clips": records,
    })
    return {"manifest": str(manifest_path), "checkpoint": str(checkpoint_path),
            "clips": len(records), "duplicates": duplicates, "resumed": True}


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source", default="animation2code")
    parser.add_argument("--split", choices=["train", "val", "test"], default="train")
    parser.add_argument("--cache", type=Path, default=Path("data/cache"))
    parser.add_argument("--output", type=Path, default=Path("data/prepared"))
    parser.add_argument("--fps", type=int, default=8)
    parser.add_argument("--max-frames", type=int, default=64)
    args = parser.parse_args()
    source = next((item for item in load_registry()["sources"] if item.get("id") == args.source), None)
    if source is None:
        raise ValueError("unknown_source")
    validate_source(source)
    root = download_dataset(source, args.cache.resolve(), args.split)
    print(json.dumps(prepare_resumable(source, root, args.output.resolve(),
                                       args.split, args.fps, args.max_frames), indent=2))


if __name__ == "__main__":
    main()
