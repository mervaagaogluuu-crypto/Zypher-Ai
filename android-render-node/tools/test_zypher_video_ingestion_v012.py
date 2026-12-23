"""Offline Core 0.12 tests for rights gates and durable ingestion state."""
import json
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from zypher_video_ingestion_v012 import (
    atomic_json, validate_item_rights, prepare_resumable, PIPELINE_VERSION,
)


class Core012IngestionTests(unittest.TestCase):
    def setUp(self):
        self.source = {
            "id": "test", "license": "CC-BY-4.0", "source_url": "https://example.org/dataset",
            "attribution": "Dataset creator", "reviewed": True,
            "ai_training_allowed": True, "commercial_use_allowed": True,
            "repository": "example/dataset",
        }

    def test_item_level_noncommercial_rights_are_blocked(self):
        with self.assertRaisesRegex(ValueError, "item_commercial_use_allowed_not_allowed"):
            validate_item_rights({"url": "https://example.org/clip", "commercial_use_allowed": False}, self.source)

    def test_unapproved_item_license_is_blocked(self):
        with self.assertRaisesRegex(ValueError, "item_license_not_approved"):
            validate_item_rights({"url": "https://example.org/clip", "license": "CC-BY-NC-4.0"}, self.source)

    def test_creator_provenance_is_required(self):
        with self.assertRaisesRegex(ValueError, "missing_creator_attribution"):
            validate_item_rights({"url": "http://example.org/clip"}, self.source)

    def test_atomic_checkpoint_write(self):
        with tempfile.TemporaryDirectory() as tmp:
            target = Path(tmp) / "state.json"
            atomic_json(target, {"pipeline": PIPELINE_VERSION, "done": 2})
            self.assertEqual(json.loads(target.read_text())["done"], 2)
            self.assertEqual(list(Path(tmp).glob("*.tmp")), [])

    def test_resume_skips_verified_completed_clip(self):
        with tempfile.TemporaryDirectory() as tmp:
            root, out = Path(tmp) / "source", Path(tmp) / "out"
            clip = root / "data/train/clip-a"
            clip.mkdir(parents=True)
            (clip / "animation.mp4").write_bytes(b"fixture")
            (clip / "metadata.json").write_text(json.dumps({"url": "https://example.org/clip"}))
            frames = out / "frames/clip-a"
            frames.mkdir(parents=True)
            (frames / "frame_00001.jpg").write_bytes(b"frame1")
            (frames / "frame_00002.jpg").write_bytes(b"frame2")
            import zypher_video_ingestion_v012 as module
            digest = module.sha256_file(clip / "animation.mp4")
            out.mkdir(parents=True)
            atomic_json(out / "test_train_checkpoint.json", {
                "pipeline": PIPELINE_VERSION, "source_id": "test", "split": "train",
                "duplicate_count": 0, "clips": {"clip-a": {
                    "clip_id": "clip-a", "sha256": digest, "frame_count": 2,
                    "frames_directory": "frames/clip-a",
                }},
            })
            with patch.object(module, "probe_video", side_effect=AssertionError("must resume without reprobe")):
                result = prepare_resumable(self.source, root, out, "train")
            self.assertEqual(result["clips"], 1)
            manifest = json.loads(Path(result["manifest"]).read_text())
            self.assertFalse(manifest["frames_are_latents"])
            self.assertFalse(manifest["training_ready"])


if __name__ == "__main__":
    unittest.main()
