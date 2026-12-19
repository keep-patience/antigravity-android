#!/usr/bin/env python3
"""
test_full_pipeline.py - Integration tests for the modular OS-compatibility patch pipeline on language_server.
"""
import unittest
import os
import sys
import tempfile
import shutil

TESTS_DIR = os.path.dirname(os.path.abspath(__file__))
PATCHES_ROOT = os.path.dirname(TESTS_DIR)
MODULES_ROOT = os.path.dirname(PATCHES_ROOT)
sys.path.insert(0, PATCHES_ROOT)
sys.path.insert(0, os.path.join(MODULES_ROOT, "core", "unpack"))

import pipeline
import extractor

EXPECTED_NO_GATES_SHA = "6db8d811639663e671d5d4a6afe3209eb367b84fca77ca7bf9b0714592edf4bd"

class TestFullPipeline(unittest.TestCase):
    def setUp(self):
        self.tmp_dir = tempfile.mkdtemp()
        self.archive_path = os.path.join(MODULES_ROOT, "core", "pristine", "language_server.tar.gz")
        self.staged_bin = os.path.join(self.tmp_dir, "language_server")
        extractor.extract_core(self.archive_path, self.staged_bin)

    def tearDown(self):
        shutil.rmtree(self.tmp_dir, ignore_errors=True)

    def test_01_dry_run_pipeline(self):
        ok = pipeline.run_pipeline(self.staged_bin, dry_run=True, allow_missing=False, skip_gates=True)
        self.assertTrue(ok)

    def test_02_apply_verify_and_idempotency(self):
        manifest_out = os.path.join(self.tmp_dir, "runtime.manifest.json")
        ok_apply = pipeline.run_pipeline(
            self.staged_bin, skip_gates=True, allow_missing=False, manifest_path=manifest_out
        )
        self.assertTrue(ok_apply)
        self.assertTrue(os.path.isfile(manifest_out))

        with open(self.staged_bin, "rb") as f:
            final_sha = pipeline.sha256_bytes(f.read())
        self.assertEqual(final_sha, EXPECTED_NO_GATES_SHA)

        ok_verify = pipeline.run_pipeline(self.staged_bin, verify=True, skip_gates=True, allow_missing=False)
        self.assertTrue(ok_verify)

        ok_reapply = pipeline.run_pipeline(self.staged_bin, skip_gates=True, allow_missing=False)
        self.assertTrue(ok_reapply)

if __name__ == "__main__":
    unittest.main()
