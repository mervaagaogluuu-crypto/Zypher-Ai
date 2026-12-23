"""Fetch and prepare explicitly approved video datasets for Zypher.
This prepares provenance-tracked frame sequences. It does NOT create latents,
train the diffusion model, or enable Android video generation.
"""
from __future__ import annotations
import argparse, hashlib, json, shutil, subprocess
from pathlib import Path
from typing import Any

ROOT = Path(__file__).resolve().parents[1]
REGISTRY = ROOT / "data" / "video_sources.json"
ACCEPTED_LICENSES = {"CC0-1.0", "CC-BY-4.0", "EXPLICIT-COMMERCIAL-TRAINING-PERMISSION"}

def load_registry(path: Path = REGISTRY) -> dict[str, Any]:
    payload = json.loads(path.read_text(encoding="utf-8"))
    if payload.get("schema_version") != 1 or not isinstance(payload.get("sources"), list):
        raise ValueError("unsupported_or_invalid_source_registry")
    return payload

def validate_source(source: dict[str, Any]) -> None:
    for key in ("id", "license", "source_url", "attribution"):
        if not str(source.get(key, "")).strip():
            raise ValueError(f"missing_{key}")
    if source.get("reviewed") is not True: raise ValueError("source_not_reviewed")
    if source.get("ai_training_allowed") is not True: raise ValueError("ai_training_not_allowed")
    if source.get("commercial_use_allowed") is not True: raise ValueError("commercial_training_not_allowed")
    if source.get("license") not in ACCEPTED_LICENSES:
        raise ValueError("license_not_approved_for_product_training")

def sha256_file(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""): digest.update(chunk)
    return digest.hexdigest()

def probe_video(path: Path) -> dict[str, Any]:
    executable = shutil.which("ffprobe")
    if not executable: raise RuntimeError("ffprobe_not_installed")
    result = subprocess.run([executable, "-v", "error", "-show_entries",
        "format=duration:stream=codec_type,width,height,r_frame_rate", "-of", "json", str(path)],
        check=True, capture_output=True, text=True)
    payload = json.loads(result.stdout)
    video = next((s for s in payload.get("streams", []) if s.get("codec_type") == "video"), None)
    if not video: raise ValueError("no_video_stream")
    return {"duration_seconds": float(payload.get("format", {}).get("duration", 0)),
        "width": int(video.get("width", 0)), "height": int(video.get("height", 0)),
        "frame_rate": str(video.get("r_frame_rate", "unknown"))}

def extract_frames(video: Path, destination: Path, fps: int, max_frames: int) -> int:
    executable = shutil.which("ffmpeg")
    if not executable: raise RuntimeError("ffmpeg_not_installed")
    destination.mkdir(parents=True, exist_ok=True)
    pattern = destination / "frame_%05d.jpg"
    subprocess.run([executable, "-hide_banner", "-loglevel", "error", "-y", "-i", str(video),
        "-vf", f"fps={fps},scale='min(512,iw)':-2", "-frames:v", str(max_frames), "-q:v", "3", str(pattern)],
        check=True, capture_output=True, text=True)
    return len(list(destination.glob("frame_*.jpg")))

def download_huggingface_dataset(source: dict[str, Any], cache_dir: Path, split: str) -> Path:
    validate_source(source)
    if source.get("kind") != "huggingface_dataset": raise ValueError("source_is_not_a_huggingface_dataset")
    try:
        from huggingface_hub import snapshot_download
    except ImportError as exc:
        raise RuntimeError("install huggingface_hub to download approved datasets") from exc
    return Path(snapshot_download(repo_id=str(source["repository"]), repo_type="dataset",
        revision=str(source.get("revision", "main")), cache_dir=str(cache_dir),
        allow_patterns=[f"data/{split}/*/animation.mp4", f"data/{split}/*/metadata.json"]))

def prepare_dataset(source: dict[str, Any], source_root: Path, output: Path,
                    split: str, fps: int, max_frames: int) -> dict[str, Any]:
    validate_source(source)
    videos = sorted(source_root.glob(f"data/{split}/*/animation.mp4"))
    if not videos: raise ValueError(f"no_video_files_found_for_split_{split}")
    output.mkdir(parents=True, exist_ok=True)
    seen: set[str] = set(); records = []; duplicates = 0
    for video in videos:
        clip_id = video.parent.name
        metadata_path = video.parent / "metadata.json"
        if not metadata_path.is_file(): raise ValueError(f"missing_provenance_metadata:{clip_id}")
        metadata = json.loads(metadata_path.read_text(encoding="utf-8"))
        creator_url = str(metadata.get("url", "")).strip()
        if not creator_url.startswith("https://"): raise ValueError(f"missing_creator_attribution:{clip_id}")
        digest = sha256_file(video)
        if digest in seen: duplicates += 1; continue
        seen.add(digest)
        technical = probe_video(video)
        frame_dir = output / "frames" / clip_id
        frame_count = extract_frames(video, frame_dir, fps, max_frames)
        if frame_count < 2: raise ValueError(f"insufficient_frames:{clip_id}")
        records.append({"clip_id":clip_id,"source_id":source["id"],"dataset":source["repository"],
            "source_url":source["source_url"],"creator_url":creator_url,"license":source["license"],
            "license_url":source.get("license_url",""),"attribution":source["attribution"],
            "sha256":digest,**technical,"prepared_fps":fps,"frame_count":frame_count,
            "frames_directory":str(frame_dir.relative_to(output)),"split":split})
    manifest = {"schema_version":1,"pipeline":"zypher-video-data-v0.10","source_id":source["id"],
        "source_license":source["license"],"source_reviewed":True,"ai_training_allowed":True,
        "commercial_use_allowed":True,"split":split,"clip_count":len(records),"duplicate_count":duplicates,
        "frames_are_latents":False,"training_ready":False,
        "blocked_reason":"Zypher-owned video encoder and conditioning encoder are not integrated yet.","clips":records}
    manifest_path = output / f"{source['id']}_{split}_manifest.json"
    manifest_path.write_text(json.dumps(manifest,indent=2,ensure_ascii=False)+"\\n",encoding="utf-8")
    return {"manifest":str(manifest_path),"clips":len(records),"duplicates":duplicates}

def main() -> None:
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source",default="animation2code")
    parser.add_argument("--split",choices=["train","val","test"],default="train")
    parser.add_argument("--cache",type=Path,default=Path("data/cache"))
    parser.add_argument("--output",type=Path,default=Path("data/prepared"))
    parser.add_argument("--fps",type=int,default=8)
    parser.add_argument("--max-frames",type=int,default=64)
    args=parser.parse_args()
    if args.fps<1 or args.max_frames<2: raise ValueError("fps must be positive and max-frames at least 2")
    registry=load_registry()
    source=next((x for x in registry["sources"] if x.get("id")==args.source),None)
    if source is None: raise ValueError("unknown_source")
    validate_source(source)
    root=download_huggingface_dataset(source,args.cache.resolve(),args.split)
    print(json.dumps(prepare_dataset(source,root,args.output.resolve(),args.split,args.fps,args.max_frames),indent=2))

if __name__=="__main__": main()
