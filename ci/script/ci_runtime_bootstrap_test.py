#!/usr/bin/env python3
"""Exercise runtime restoration trust checks with synthetic archives only."""

from __future__ import annotations

from contextlib import ExitStack, redirect_stderr
import hashlib
import io
import json
import os
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch
from urllib.error import HTTPError
import warnings
import zipfile

import ci_runtime_bootstrap as runtime


class RuntimeBootstrapTest(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name)
        self.repo = self.root / "repo"
        (self.repo / "app").mkdir(parents=True)
        (self.repo / "app/build.gradle.kts").touch()
        self.apk = self.root / "fixture.apk"
        self.contents = {}
        for index, member in enumerate(runtime.MEMBERS):
            data = bytearray(b"\x7fELF\x02\x01" + bytes(58))
            data[18:20] = (183 if member.startswith("arm64-v8a/") else 62).to_bytes(2, "little")
            data[-1] = index
            self.contents[member] = bytes(data)
        self.write_zip()
        self.stack = ExitStack()
        self.addCleanup(self.stack.close)
        self.stack.enter_context(patch.object(runtime, "MEMBERS", {
            member: (len(data), hashlib.sha256(data).hexdigest())
            for member, data in self.contents.items()
        }))
        self.pin_apk()

    def write_zip(self, omit=None, duplicate=None, change=None):
        with warnings.catch_warnings():
            warnings.simplefilter("ignore", UserWarning)
            with zipfile.ZipFile(self.apk, "w") as archive:
                for member, data in self.contents.items():
                    if member == omit:
                        continue
                    archive.writestr("lib/" + member, change if member == duplicate and change else data)
                    if member == duplicate and change is None:
                        archive.writestr("lib/" + member, data)
                archive.writestr("../../outside", b"must never extract")
                archive.writestr("lib/x86/libmuse_node.so", b"must never extract")

    def pin_apk(self):
        self.stack.enter_context(patch.object(runtime, "APK_SIZE", self.apk.stat().st_size))
        self.stack.enter_context(patch.object(runtime, "APK_SHA256", runtime.sha256(self.apk)))

    def first_member(self):
        return next(iter(self.contents))

    def assert_no_libraries(self):
        self.assertFalse((self.repo / runtime.JNI_ROOT).exists())

    def test_only_eight_members_restored_and_idempotent(self):
        with patch.object(runtime, "verify_signature") as signature:
            runtime.restore(self.repo, self.apk, None)
            signature.assert_called_once_with(self.apk, None)
            runtime.restore(self.repo, self.apk, None)
        paths = {p.relative_to(self.repo / runtime.JNI_ROOT).as_posix() for p in (self.repo / runtime.JNI_ROOT).rglob("*.so")}
        self.assertEqual(paths, set(self.contents))
        self.assertFalse((self.root / "outside").exists())
        runtime.check_existing(self.repo, require_all=True)

    def test_apk_hash_failure_precedes_signature_and_writes(self):
        with patch.object(runtime, "APK_SHA256", "0" * 64), patch.object(runtime, "verify_signature") as signer:
            with self.assertRaisesRegex(ValueError, "APK"):
                runtime.restore(self.repo, self.apk, None)
            signer.assert_not_called()
        self.assert_no_libraries()

    def test_apk_size_mismatch(self):
        with patch.object(runtime, "APK_SIZE", self.apk.stat().st_size + 1):
            with self.assertRaises(ValueError):
                runtime.verify_apk_digest(self.apk)

    def test_signature_failure_writes_nothing(self):
        with patch.object(runtime, "verify_signature", side_effect=ValueError("bad signature")):
            with self.assertRaises(ValueError):
                runtime.restore(self.repo, self.apk, None)
        self.assert_no_libraries()

    def test_duplicate_member_rejected(self):
        self.write_zip(duplicate=self.first_member())
        with self.assertRaisesRegex(ValueError, "duplicate"):
            runtime.read_members(self.apk)

    def test_missing_member_rejected(self):
        self.write_zip(omit=self.first_member())
        with self.assertRaisesRegex(ValueError, "Missing"):
            runtime.read_members(self.apk)

    def test_wrong_member_size_rejected(self):
        self.write_zip(duplicate=self.first_member(), change=b"short")
        with self.assertRaisesRegex(ValueError, "size"):
            runtime.read_members(self.apk)

    def test_last_member_hash_failure_writes_nothing(self):
        member = list(self.contents)[-1]
        self.write_zip(duplicate=member, change=b"x" * len(self.contents[member]))
        self.pin_apk()
        with patch.object(runtime, "verify_signature"):
            with self.assertRaisesRegex(ValueError, "APK library validation"):
                runtime.restore(self.repo, self.apk, None)
        self.assert_no_libraries()

    def test_wrong_elf_machine_rejected_even_with_matching_hash(self):
        member = self.first_member()
        bad = bytearray(self.contents[member])
        bad[18:20] = (62).to_bytes(2, "little")
        self.contents[member] = bytes(bad)
        self.write_zip()
        members = dict(runtime.MEMBERS)
        members[member] = (len(bad), hashlib.sha256(bad).hexdigest())
        with patch.object(runtime, "MEMBERS", members):
            with self.assertRaisesRegex(ValueError, "ELF"):
                runtime.read_members(self.apk)

    def test_symlink_member_rejected(self):
        with zipfile.ZipFile(self.apk, "w") as archive:
            for member, data in self.contents.items():
                info = zipfile.ZipInfo("lib/" + member)
                info.create_system = 3
                info.external_attr = 0o120777 << 16
                archive.writestr(info, data)
        with self.assertRaisesRegex(ValueError, "type"):
            runtime.read_members(self.apk)

    def test_existing_mismatch_never_overwritten_and_other_files_not_written(self):
        target = self.repo / runtime.JNI_ROOT / self.first_member()
        target.parent.mkdir(parents=True)
        target.write_bytes(b"existing bytes")
        with patch.object(runtime, "verify_signature"):
            with self.assertRaisesRegex(ValueError, "mismatched"):
                runtime.restore(self.repo, self.apk, None)
        self.assertEqual(target.read_bytes(), b"existing bytes")
        self.assertEqual(len(list((self.repo / runtime.JNI_ROOT).rglob("*.so"))), 1)

    def test_interrupted_install_can_retry_without_a_partial_library(self):
        first, second = list(self.contents)[:2]
        real_link = os.link

        def fail_second(candidate, target):
            if target.name == Path(second).name:
                raise OSError("simulated publish failure")
            real_link(candidate, target)

        with patch.object(runtime, "verify_signature"):
            with patch.object(runtime.os, "link", side_effect=fail_second):
                with self.assertRaisesRegex(OSError, "publish failure"):
                    runtime.restore(self.repo, self.apk, None)
            self.assertEqual((self.repo / runtime.JNI_ROOT / first).read_bytes(), self.contents[first])
            self.assertFalse((self.repo / runtime.JNI_ROOT / second).exists())
            runtime.restore(self.repo, self.apk, None)
        runtime.check_existing(self.repo, require_all=True)

    def test_concurrent_install_verifies_the_file_that_won(self):
        real_link = os.link

        def install_first(candidate, target):
            real_link(candidate, target)
            real_link(candidate, target)

        with patch.object(runtime, "verify_signature"), patch.object(runtime.os, "link", side_effect=install_first):
            runtime.restore(self.repo, self.apk, None)
        runtime.check_existing(self.repo, require_all=True)

    def test_destination_reparse_point_rejected(self):
        with patch.object(Path, "is_junction", return_value=True):
            with self.assertRaisesRegex(ValueError, "junction"):
                runtime.check_existing(self.repo, require_all=False)
        self.assert_no_libraries()

    def test_missing_library_check_fails(self):
        with self.assertRaises(ValueError):
            runtime.check_existing(self.repo, require_all=True)

    def test_valid_cached_apk_avoids_network(self):
        cache = self.root / "cache"
        cache.mkdir()
        cached = cache / runtime.APK_NAME
        cached.write_bytes(self.apk.read_bytes())
        with patch.object(runtime, "urlopen") as network:
            self.assertEqual(runtime.acquire_apk(cache), cached)
            network.assert_not_called()

    def test_corrupt_cached_apk_fails_without_fallback(self):
        cache = self.root / "cache"
        cache.mkdir()
        (cache / runtime.APK_NAME).write_bytes(b"invalid")
        with patch.object(runtime, "urlopen") as network:
            with self.assertRaises(ValueError):
                runtime.acquire_apk(cache)
            network.assert_not_called()

    def test_download_size_limit_and_temporary_cleanup(self):
        cache = self.root / "cache"
        with patch.object(runtime, "urlopen", return_value=io.BytesIO(bytes(runtime.APK_SIZE + 1))):
            with self.assertRaisesRegex(ValueError, "exceeds"):
                runtime.acquire_apk(cache)
        self.assertEqual(list(cache.iterdir()), [])

    def test_download_exact_pinned_bytes(self):
        cache = self.root / "cache"
        with patch.object(runtime, "urlopen", return_value=io.BytesIO(self.apk.read_bytes())) as network:
            cached = runtime.acquire_apk(cache)
            network.assert_called_once_with(runtime.APK_URL, timeout=60)
        self.assertEqual(cached.read_bytes(), self.apk.read_bytes())

    def test_certificate_identity_and_exit_are_both_required(self):
        correct = "Signer #1 certificate SHA-256 digest: " + runtime.CERT_SHA256
        cases = [(0, correct, True), (1, correct, False), (0, "", False),
                 (0, correct.replace(runtime.CERT_SHA256, "0" * 64), False),
                 (0, correct + "\n" + correct, False)]
        with patch.object(runtime, "signer_command", return_value=["fixture-signer"]):
            for code, output, accepted in cases:
                with self.subTest(code=code, output=output), patch.object(runtime.subprocess, "run", return_value=subprocess.CompletedProcess([], code, output, "")):
                    if accepted:
                        runtime.verify_signature(self.apk, None)
                    else:
                        with self.assertRaises(ValueError):
                            runtime.verify_signature(self.apk, None)

    def test_missing_signing_tool_fails(self):
        with patch.dict(runtime.os.environ, {}, clear=True), patch.object(runtime.shutil, "which", return_value=None):
            with self.assertRaises(FileNotFoundError):
                runtime.signer_command(None)

    def test_windows_launcher_uses_java_jar_without_shell(self):
        launcher = self.root / "sdk with spaces/apksigner.bat"
        launcher.parent.mkdir()
        launcher.touch()
        jar = launcher.parent / "lib/apksigner.jar"
        jar.parent.mkdir()
        jar.touch()
        with patch.object(runtime.shutil, "which", return_value="java"):
            self.assertEqual(runtime.signer_command(launcher), [
                "java", "-Duser.language=en", "-Duser.country=US", "-Dfile.encoding=UTF-8", "-jar", str(jar),
            ])

    def test_sdk_jar_is_preferred_and_missing_explicit_jar_cannot_fallback(self):
        tools = self.root / "sdk/build-tools/36.0.0"
        jar = tools / "lib/apksigner.jar"
        jar.parent.mkdir(parents=True)
        jar.touch()
        (tools / "apksigner").touch()
        with patch.dict(runtime.os.environ, {"ANDROID_HOME": str(self.root / "sdk")}, clear=True), patch.object(
            runtime.shutil, "which", return_value="java"
        ):
            self.assertEqual(runtime.signer_command(None)[-2:], ["-jar", str(jar)])
            with self.assertRaises(FileNotFoundError):
                runtime.signer_command(self.root / "missing.jar")

    def test_cli_reports_safe_download_status_without_url_or_exception(self):
        failure = HTTPError("https://release-assets.githubusercontent.com/download?sig=private", 403, "raw details", {}, None)
        output = io.StringIO()
        with patch.object(runtime, "urlopen", side_effect=failure), patch.object(
            runtime.sys, "argv", ["bootstrap", "--repo", str(self.repo)]
        ), redirect_stderr(output):
            self.assertEqual(runtime.main(), 1)
        self.assertEqual(output.getvalue(), "Runtime bootstrap failed: public APK download: HTTP 403.\n")
        self.assert_no_libraries()
        self.assertEqual(list((self.repo / "build/ci-runtime-cache").iterdir()), [])

    def test_cli_signature_tool_output_is_private(self):
        report = io.StringIO()
        args = ["bootstrap", "--repo", str(self.repo), "--apk", str(self.apk)]
        result = subprocess.CompletedProcess([], 1, "private stdout", "private stderr")
        with patch.object(runtime, "signer_command", return_value=["fixture-signer"]), patch.object(
            runtime.subprocess, "run", return_value=result
        ), patch.object(runtime.sys, "argv", args), redirect_stderr(report):
            self.assertEqual(runtime.main(), 1)
        self.assertEqual(report.getvalue(), "Runtime bootstrap failed: APK signature verification.\n")
        self.assert_no_libraries()

    def test_check_mode_receipt_is_relative_and_does_not_download(self):
        with patch.object(runtime, "verify_signature"):
            runtime.restore(self.repo, self.apk, None)
        with patch.object(runtime, "urlopen") as network, patch.object(runtime.sys, "argv", ["bootstrap", "--repo", str(self.repo), "--check"]):
            self.assertEqual(runtime.main(), 0)
            network.assert_not_called()
        document = json.loads((self.repo / "build/reports/ci-runtime-bootstrap.json").read_text())
        self.assertEqual(len(document["libraries"]), 8)
        self.assertNotIn(str(self.root), json.dumps(document))

    def test_cli_failure_has_no_success_receipt(self):
        with patch.object(runtime.sys, "argv", ["bootstrap", "--repo", str(self.repo), "--check"]):
            self.assertEqual(runtime.main(), 1)
        self.assertFalse((self.repo / "build/reports/ci-runtime-bootstrap.json").exists())


if __name__ == "__main__":
    unittest.main()
