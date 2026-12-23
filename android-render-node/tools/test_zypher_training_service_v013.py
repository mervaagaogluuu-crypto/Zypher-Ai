import json
import os
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

import zypher_training_service_v013 as service


class Core013ServiceTests(unittest.TestCase):
    def test_only_approved_animation2code_source_is_selected(self):
        with patch.object(service, "REGISTRY") as registry:
            registry.read_text.return_value = json.dumps({"sources": [
                {"id": "animation2code", "license": "CC-BY-4.0", "source_url": "https://example.org",
                 "attribution": "Creator", "reviewed": True, "ai_training_allowed": True,
                 "commercial_use_allowed": True},
                {"id": "unreviewed-anime", "license": "CC-BY-NC-4.0"}
            ]})
            with patch("prepare_zypher_video_data.validate_source") as validate:
                source = service.load_source()
            self.assertEqual(source["id"], "animation2code")
            validate.assert_called_once_with(source)

    def test_invalid_split_is_rejected_before_launch(self):
        with patch.object(service, "load_source", return_value={"id": "animation2code"}):
            with self.assertRaisesRegex(ValueError, "invalid_split"):
                service.start_job({"split": "../outside"})

    def test_invalid_limits_are_rejected(self):
        with patch.object(service, "load_source", return_value={"id": "animation2code"}):
            with self.assertRaisesRegex(ValueError, "fps_out_of_range"):
                service.start_job({"fps": 0})

    def test_atomic_state_replacement(self):
        with tempfile.TemporaryDirectory() as tmp:
            with patch.object(service, "STATE_DIR", Path(tmp)):
                service.save_state({"id": "job-1", "status": "queued"})
                saved = json.loads((Path(tmp) / "job-1.json").read_text())
                self.assertEqual(saved["status"], "queued")
                self.assertFalse((Path(tmp) / "job-1.tmp").exists())


if __name__ == "__main__":
    unittest.main()
