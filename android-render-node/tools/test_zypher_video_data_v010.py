"""Offline tests for Core 0.10 dataset license gates."""
import unittest
from prepare_zypher_video_data import load_registry, validate_source

class VideoDataPipelineTests(unittest.TestCase):
    def test_only_reviewed_commercial_source_is_enabled(self):
        registry=load_registry()
        enabled=[x for x in registry["sources"] if x.get("ai_training_allowed") is True]
        self.assertEqual([x["id"] for x in enabled],["animation2code"])
        self.assertEqual(enabled[0]["license"],"CC-BY-4.0")
    def test_noncommercial_anime_sources_are_blocked(self):
        for source in load_registry()["sources"]:
            if source["id"] in {"sakuga-42m","re-anime600"}:
                with self.assertRaises(ValueError): validate_source(source)
    def test_noncommercial_license_is_rejected(self):
        source={"id":"test","license":"CC-BY-NC-4.0","source_url":"https://example.org",
            "attribution":"test","reviewed":True,"ai_training_allowed":True,"commercial_use_allowed":True}
        with self.assertRaisesRegex(ValueError,"license_not_approved"): validate_source(source)
    def test_explicit_commercial_permission_is_accepted(self):
        validate_source({"id":"test","license":"EXPLICIT-COMMERCIAL-TRAINING-PERMISSION",
            "source_url":"https://example.org","attribution":"rights holder","reviewed":True,
            "ai_training_allowed":True,"commercial_use_allowed":True})

if __name__=="__main__": unittest.main()
