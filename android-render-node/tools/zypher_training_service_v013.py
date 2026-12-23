"""Authenticated control API for the Core 0.13 training-system worker.

Run behind an HTTPS reverse proxy. The service itself uses the Python standard
library and never exposes arbitrary shell commands or arbitrary dataset paths.
"""
from __future__ import annotations

import argparse
import json
import os
import secrets
import signal
import subprocess
import sys
import threading
import time
import uuid
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from typing import Any
from urllib.parse import urlparse

ROOT = Path(__file__).resolve().parents[1]
TOOLS = Path(__file__).resolve().parent
REGISTRY = ROOT / "data" / "video_sources.json"
STATE_DIR = ROOT / "data" / "training_jobs"
ALLOWED_SOURCE = "animation2code"
LOCK = threading.RLock()
ACTIVE: dict[str, Any] | None = None


def load_source() -> dict[str, Any]:
    payload = json.loads(REGISTRY.read_text(encoding="utf-8"))
    source = next((item for item in payload.get("sources", [])
                   if item.get("id") == ALLOWED_SOURCE), None)
    if source is None:
        raise ValueError("approved_source_not_found")
    from prepare_zypher_video_data import validate_source
    validate_source(source)
    return source


def save_state(state: dict[str, Any]) -> None:
    STATE_DIR.mkdir(parents=True, exist_ok=True)
    target = STATE_DIR / (state["id"] + ".json")
    temporary = target.with_suffix(".tmp")
    temporary.write_text(json.dumps(state, indent=2) + "\n", encoding="utf-8")
    os.replace(temporary, target)


def current_state() -> dict[str, Any] | None:
    global ACTIVE
    with LOCK:
        if ACTIVE is None:
            return None
        process = ACTIVE.get("_process")
        if process is not None and process.poll() is not None and ACTIVE["status"] == "running":
            ACTIVE["status"] = "completed" if process.returncode == 0 else "failed"
            ACTIVE["progress"] = 100 if process.returncode == 0 else ACTIVE.get("progress", 0)
            ACTIVE["exit_code"] = process.returncode
            ACTIVE["updated_at"] = int(time.time())
            stream = ACTIVE.get("_log_stream")
            if stream:
                stream.close()
            save_state({k: v for k, v in ACTIVE.items() if not k.startswith("_")})
        return {k: v for k, v in ACTIVE.items() if not k.startswith("_")}


def start_job(payload: dict[str, Any]) -> dict[str, Any]:
    global ACTIVE
    source = load_source()
    split = payload.get("split", "train")
    fps = payload.get("fps", 8)
    max_frames = payload.get("max_frames", 64)
    if split not in ("train", "val", "test"):
        raise ValueError("invalid_split")
    if type(fps) is not int or not 1 <= fps <= 24:
        raise ValueError("fps_out_of_range")
    if type(max_frames) is not int or not 2 <= max_frames <= 256:
        raise ValueError("max_frames_out_of_range")
    with LOCK:
        existing = current_state()
        if existing and existing["status"] == "running":
            raise RuntimeError("job_already_running")
        job_id = uuid.uuid4().hex
        STATE_DIR.mkdir(parents=True, exist_ok=True)
        log_path = STATE_DIR / (job_id + ".log")
        log_stream = log_path.open("w", encoding="utf-8")
        command = [
            sys.executable, str(TOOLS / "zypher_video_ingestion_v012.py"),
            "--source", source["id"], "--split", split, "--fps", str(fps),
            "--max-frames", str(max_frames),
            "--cache", str(ROOT / "data" / "cache"),
            "--output", str(ROOT / "data" / "prepared"),
        ]
        process = subprocess.Popen(command, cwd=TOOLS, stdout=log_stream,
                                   stderr=subprocess.STDOUT, text=True)
        ACTIVE = {
            "id": job_id, "source_id": source["id"], "split": split,
            "status": "running", "progress": 0, "phase": "downloading_and_preparing",
            "message": "Worker started. Progress is updated from durable checkpoint data.",
            "created_at": int(time.time()), "updated_at": int(time.time()),
            "log_path": str(log_path), "pid": process.pid,
            "_process": process, "_log_stream": log_stream,
        }
        save_state({k: v for k, v in ACTIVE.items() if not k.startswith("_")})
        return current_state() or {}


def cancel_job(job_id: str) -> dict[str, Any]:
    global ACTIVE
    with LOCK:
        state = current_state()
        if not state or state["id"] != job_id:
            raise KeyError("job_not_found")
        process = ACTIVE.get("_process") if ACTIVE else None
        if process is not None and process.poll() is None:
            process.terminate()
            try:
                process.wait(timeout=10)
            except subprocess.TimeoutExpired:
                process.kill()
                process.wait(timeout=5)
        if ACTIVE:
            stream = ACTIVE.get("_log_stream")
            if stream:
                stream.close()
            ACTIVE["status"] = "cancelled"
            ACTIVE["message"] = "Cancelled. Durable clip checkpoints are kept for resume."
            ACTIVE["updated_at"] = int(time.time())
            save_state({k: v for k, v in ACTIVE.items() if not k.startswith("_")})
        return current_state() or {}


def progress_state() -> dict[str, Any] | None:
    state = current_state()
    if not state:
        return None
    if state["status"] == "running":
        checkpoint = ROOT / "data" / "prepared" / f"{state['source_id']}_{state['split']}_checkpoint.json"
        if checkpoint.is_file():
            try:
                payload = json.loads(checkpoint.read_text(encoding="utf-8"))
                clips = payload.get("clips", {})
                state["completed_clips"] = len(clips)
                state["duplicate_clips"] = payload.get("duplicate_count", 0)
                state["progress"] = min(99, int(len(clips) * 100 / 1069))
                state["phase"] = "preparing_frames"
                state["message"] = f"{len(clips)} of 1,069 clips durably checkpointed."
            except (OSError, ValueError):
                pass
    log_path = Path(state["log_path"])
    if log_path.is_file():
        state["log_tail"] = log_path.read_text(encoding="utf-8", errors="replace")[-4000:]
    return state


class Handler(BaseHTTPRequestHandler):
    server_version = "ZypherTraining/0.13"

    def _authorized(self) -> bool:
        expected = self.server.token
        supplied = self.headers.get("Authorization", "")
        return secrets.compare_digest(supplied, "Bearer " + expected)

    def _send(self, status: int, payload: dict[str, Any]) -> None:
        body = json.dumps(payload).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        self.wfile.write(body)

    def _body(self) -> dict[str, Any]:
        length = int(self.headers.get("Content-Length", "0"))
        if length < 2 or length > 4096:
            raise ValueError("invalid_request_body_size")
        value = json.loads(self.rfile.read(length))
        if not isinstance(value, dict):
            raise ValueError("json_object_required")
        return value

    def do_GET(self) -> None:
        if not self._authorized():
            self._send(401, {"error": "unauthorized"})
            return
        path = urlparse(self.path).path
        if path == "/v1/health":
            self._send(200, {"service": "zypher-training-worker", "status": "online", "core": "0.13"})
        elif path == "/v1/jobs/current":
            self._send(200, {"job": progress_state()})
        elif path.startswith("/v1/jobs/"):
            state = progress_state()
            if state and state["id"] == path.rsplit("/", 1)[-1]:
                self._send(200, {"job": state})
            else:
                self._send(404, {"error": "job_not_found"})
        else:
            self._send(404, {"error": "not_found"})

    def do_POST(self) -> None:
        if not self._authorized():
            self._send(401, {"error": "unauthorized"})
            return
        if urlparse(self.path).path != "/v1/jobs":
            self._send(404, {"error": "not_found"})
            return
        try:
            self._send(202, {"job": start_job(self._body())})
        except RuntimeError as exc:
            self._send(409, {"error": str(exc)})
        except (ValueError, KeyError) as exc:
            self._send(400, {"error": str(exc)})

    def do_DELETE(self) -> None:
        if not self._authorized():
            self._send(401, {"error": "unauthorized"})
            return
        job_id = urlparse(self.path).path.rsplit("/", 1)[-1]
        try:
            self._send(200, {"job": cancel_job(job_id)})
        except KeyError as exc:
            self._send(404, {"error": str(exc)})

    def log_message(self, fmt: str, *args: Any) -> None:
        print("training-api:", fmt % args)


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--host", default="127.0.0.1")
    parser.add_argument("--port", type=int, default=8787)
    args = parser.parse_args()
    token = os.environ.get("ZYPHER_TRAINING_TOKEN", "")
    if len(token) < 32:
        raise SystemExit("Set ZYPHER_TRAINING_TOKEN to a random secret of at least 32 characters.")
    if args.host not in ("127.0.0.1", "localhost") and os.environ.get("ZYPHER_TRAINING_BEHIND_HTTPS_PROXY") != "1":
        raise SystemExit("Non-loopback binding requires ZYPHER_TRAINING_BEHIND_HTTPS_PROXY=1 and an HTTPS reverse proxy.")
    server = ThreadingHTTPServer((args.host, args.port), Handler)
    server.token = token
    print(f"Zypher Core 0.13 training API listening on {args.host}:{args.port}")
    server.serve_forever()


if __name__ == "__main__":
    main()
