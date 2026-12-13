#!/usr/bin/env python3
"""Tests for release version and signing preflight helpers."""

import base64
import json
import struct
import sys
import tempfile
import unittest
import zipfile
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import patch

SCRIPT_DIR = Path(__file__).resolve().parents[1] / "script"
sys.path.insert(0, str(SCRIPT_DIR))

from resolve_release_version import (
    VERSION_CODE_LINE_RE,
    VERSION_NAME_LINE_RE,
    resolve,
)
from validate_release_signing import decode_keystore, normalize_text
from generate_release_manifest import main as generate_manifest_main
from generate_release_manifest import db_version_of
from validate_release_manifest import validate_manifest
from validate_release_apks import (
    EXPECTED_SIGNING_CERT_SHA256,
    expand_apks,
    verify_apk,
)
import build_release_candidate as candidate
import ci_release_draft as draft
import ci_release_guard as guard
import ci_release_package as package
import publish_release


ROOT = Path(__file__).resolve().parents[2]


def test_candidate_refuses_dirty_checkout():
    with patch.object(candidate, "git", return_value=" M app/build.gradle.kts"):
        try:
            candidate.capture_source()
        except RuntimeError as error:
            assert "干净" in str(error)
        else:
            raise AssertionError("candidate accepted a dirty checkout")


def test_candidate_rejects_tag_on_another_commit(tmp_path):
    receipt = {"source": {"commit": "a" * 40, "tree": "b" * 40}}
    (tmp_path / "build-receipt.json").write_text(json.dumps(receipt), encoding="utf-8")
    with patch.object(candidate, "git", side_effect=["c" * 40, "d" * 40]):
        try:
            candidate.verify("v2.7.2", tmp_path)
        except RuntimeError as error:
            assert "标签不一致" in str(error)
        else:
            raise AssertionError("candidate accepted a different tag")


def test_release_requires_matching_remote_tag():
    ref = "refs/tags/v2.7.2"
    commit = "a" * 40
    output = "b" * 40 + "\t" + ref + "\n" + commit + "\t" + ref + "^{}"
    with patch.object(publish_release, "git", return_value=output):
        publish_release.verify_remote_tag("v2.7.2", commit)
        try:
            publish_release.verify_remote_tag("v2.7.2", "c" * 40)
        except RuntimeError as error:
            assert "远端发布标签" in str(error)
        else:
            raise AssertionError("release accepted another remote tag target")


def _read_gradle_defaults(gradle_file: Path) -> tuple[str, int]:
    """按 resolve_release_version 的同源规则读当前默认版本,测试不随版本号过时。"""
    lines = gradle_file.read_text(encoding="utf-8").splitlines()
    inside = False
    version_code: int | None = None
    for line in lines:
        stripped = line.strip()
        if stripped.startswith("versionCode ="):
            inside = True
            continue
        if inside and stripped.startswith("versionName ="):
            break
        if inside:
            match = VERSION_CODE_LINE_RE.fullmatch(line)
            if match:
                version_code = int(match.group(1))
    assert version_code is not None, "default versionCode not found in build.gradle.kts"
    inside = False
    version_name: str | None = None
    for line in lines:
        stripped = line.strip()
        if stripped.startswith("versionName ="):
            inside = True
            continue
        if inside and stripped.startswith("buildTypes"):
            break
        if inside:
            match = VERSION_NAME_LINE_RE.fullmatch(line)
            if match:
                version_name = match.group(1)
    assert version_name is not None, "default versionName not found in build.gradle.kts"
    return version_name, version_code


def test_release_version_matches_current_gradle_defaults():
    expected_name, expected_code = _read_gradle_defaults(ROOT / "app" / "build.gradle.kts")
    version_name, version_code = resolve(
        f"v{expected_name}",
        ROOT / "app" / "build.gradle.kts",
    )
    assert version_name == expected_name
    assert version_code == expected_code


def test_release_version_rejects_tag_drift():
    try:
        resolve("v9.9.9", ROOT / "app" / "build.gradle.kts")
    except ValueError as error:
        assert "does not match Gradle default" in str(error)
    else:
        raise AssertionError("tag/version drift should fail before building")


def test_db_version_accepts_companion_schema_constant(tmp_path):
    db_file = tmp_path / "MuseDb.kt"
    db_file.write_text(
        "abstract class MuseDb {\n"
        "    companion object {\n"
        "        const val LATEST_SCHEMA_VERSION = 124\n"
        "    }\n"
        "}\n"
        "@Database(version = MuseDb.LATEST_SCHEMA_VERSION)\n",
        encoding="utf-8",
    )

    assert db_version_of(db_file) == 124


def test_manifest_validator_uses_the_same_schema_constant_resolution(tmp_path):
    apk = tmp_path / "app-arm64-v8a-release.apk"
    apk.write_bytes(b"apk")
    db = tmp_path / "MuseDb.kt"
    db.write_text(
        "abstract class MuseDb {\n"
        "    companion object {\n"
        "        const val LATEST_SCHEMA_VERSION = 124\n"
        "    }\n"
        "}\n"
        "@Database(version = MuseDb.LATEST_SCHEMA_VERSION)\n",
        encoding="utf-8",
    )
    notes = tmp_path / "release_body.md"
    notes.write_text("notes", encoding="utf-8")
    manifest = tmp_path / "manifest.json"
    manifest.write_text(
        __import__("json").dumps(
            {
                "versionName": "2.6.21",
                "versionCode": 284,
                "dbVersion": 124,
                "apkSizeBytes": 3,
                "apkSha256": __import__("hashlib").sha256(b"apk").hexdigest(),
                "releaseNotesRef": notes.name,
                "sourceCommit": "a" * 40,
                "sourceRef": "v2.6.21",
            },
        ),
        encoding="utf-8",
    )

    assert validate_manifest(manifest, apk, db, "v2.6.21", "A" * 40) == []


def test_release_signing_never_falls_back_to_debug_keystore():
    gradle_text = (ROOT / "app" / "build.gradle.kts").read_text(encoding="utf-8")
    assert 'signingConfigs.getByName("debug")' not in gradle_text
    assert "缺失时不再回退到 debug keystore" in gradle_text


def test_secret_text_removes_bom_and_transport_whitespace():
    assert normalize_text("\ufeffï»¿ muse\r\n", "KEY_ALIAS") == "muse"


def test_keystore_base64_decoder_ignores_transport_whitespace():
    payload = b"valid keystore bytes"
    encoded = base64.b64encode(payload).decode("ascii")
    assert decode_keystore("\ufeff" + encoded[:5] + "\r\n" + encoded[5:]) == payload


def test_release_manifest_requires_and_records_provenance(tmp_path, monkeypatch):
    apk = tmp_path / "app-release.apk"
    secondary_apk = tmp_path / "app-arm64-release.apk"
    apk.write_bytes(b"apk")
    secondary_apk.write_bytes(b"arm64-apk")
    db = tmp_path / "MuseDb.kt"
    db.write_text("val version = 42", encoding="utf-8")
    notes = tmp_path / "release_body.md"
    notes.write_text("notes", encoding="utf-8")
    output = tmp_path / "release" / "manifest.json"
    monkeypatch.setattr(
        sys,
        "argv",
        [
            "generate_release_manifest.py",
            "--version-name", "1.2.3",
            "--version-code", "7",
            "--apk", str(apk),
            "--apk", str(secondary_apk),
            "--db-file", str(db),
            "--release-notes", str(notes),
            "--commit-sha", "A" * 40,
            "--source-ref", "v1.2.3",
            "--out", str(output),
        ],
    )
    assert generate_manifest_main() == 0
    manifest = __import__("json").loads(output.read_text(encoding="utf-8"))
    assert manifest["sourceCommit"] == "a" * 40
    assert manifest["sourceRef"] == "v1.2.3"
    assert [item["name"] for item in manifest["apkArtifacts"]] == [
        "app-release.apk",
        "app-arm64-release.apk",
    ]
    assert all("file" not in item for item in manifest["apkArtifacts"])


def test_release_manifest_validator_accepts_matching_inputs(tmp_path):
    apk = tmp_path / "app-release.apk"
    secondary_apk = tmp_path / "app-arm64-release.apk"
    apk.write_bytes(b"apk")
    secondary_apk.write_bytes(b"arm64-apk")
    db = tmp_path / "MuseDb.kt"
    db.write_text("val version = 42", encoding="utf-8")
    manifest = tmp_path / "manifest.json"
    import hashlib
    manifest.write_text(
        __import__("json").dumps(
            {
                "versionName": "1.2.3",
                "versionCode": 7,
                "dbVersion": 42,
                "apkSizeBytes": 3,
                "apkSha256": hashlib.sha256(b"apk").hexdigest(),
                "apkArtifacts": [
                    {
                        "name": "app-release.apk",
                        "sizeBytes": 3,
                        "sha256": hashlib.sha256(b"apk").hexdigest(),
                    },
                    {
                        "name": "app-arm64-release.apk",
                        "sizeBytes": 9,
                        "sha256": hashlib.sha256(b"arm64-apk").hexdigest(),
                    },
                ],
                "releaseNotesRef": "notes.md",
                "sourceCommit": "a" * 40,
                "sourceRef": "v1.2.3",
            }
        ),
        encoding="utf-8",
    )
    assert validate_manifest(manifest, [apk, secondary_apk], db, "v1.2.3", "A" * 40) == []


def test_release_manifest_validator_rejects_apk_drift(tmp_path):
    apk = tmp_path / "app-release.apk"
    apk.write_bytes(b"changed")
    db = tmp_path / "MuseDb.kt"
    db.write_text("val version = 42", encoding="utf-8")
    manifest = tmp_path / "manifest.json"
    manifest.write_text(
        __import__("json").dumps(
            {
                "versionName": "1.2.3",
                "versionCode": 7,
                "dbVersion": 42,
                "apkSizeBytes": 3,
                "apkSha256": "0" * 64,
                "releaseNotesRef": "notes.md",
                "sourceCommit": "a" * 40,
                "sourceRef": "v1.2.3",
            }
        ),
        encoding="utf-8",
    )
    errors = validate_manifest(manifest, apk, db, "v1.2.3", "A" * 40)
    assert "apkSizeBytes 与实际 APK 不一致" in errors
    assert "apkSha256 与实际 APK 不一致" in errors


def test_release_apk_glob_expansion_deduplicates_and_filters():
    with tempfile.TemporaryDirectory() as raw_dir:
        tmp_path = Path(raw_dir)
        first = tmp_path / "app-arm64.apk"
        second = tmp_path / "app-universal.apk"
        ignored = tmp_path / "notes.txt"
        first.write_bytes(b"apk")
        second.write_bytes(b"apk")
        ignored.write_text("not an apk", encoding="utf-8")

        result = expand_apks([str(tmp_path / "*"), str(first)])

        assert result == [first, second]


def test_release_apk_verification_requires_pinned_certificate():
    with tempfile.TemporaryDirectory() as raw_dir:
        root = Path(raw_dir)
        apk = root / "app-release.apk"
        apk.write_bytes(b"apk")
        apksigner = root / "apksigner"
        output = f"Signer #1 certificate SHA-256 digest: {EXPECTED_SIGNING_CERT_SHA256}\n"
        with patch(
            "validate_release_apks.subprocess.run",
            return_value=SimpleNamespace(returncode=0, stdout=output, stderr=""),
        ) as run:
            verify_apk(apk, apksigner)
        assert "--print-certs" in run.call_args.args[0]


def test_release_apk_verification_rejects_unexpected_certificate():
    with tempfile.TemporaryDirectory() as raw_dir:
        root = Path(raw_dir)
        apk = root / "app-release.apk"
        apk.write_bytes(b"apk")
        apksigner = root / "apksigner"
        output = "Signer #1 certificate SHA-256 digest: " + ("0" * 64)
        with patch(
            "validate_release_apks.subprocess.run",
            return_value=SimpleNamespace(returncode=0, stdout=output, stderr=""),
        ):
            try:
                verify_apk(apk, apksigner)
            except RuntimeError as error:
                assert "证书与发布证书不一致" in str(error)
            else:
                raise AssertionError("unexpected release certificate must fail")


def test_release_manifest_multi_apk_round_trip_without_pytest_fixtures():
    with tempfile.TemporaryDirectory() as raw_dir:
        root = Path(raw_dir)
        apk = root / "app-universal-release.apk"
        secondary_apk = root / "app-arm64-v8a-release.apk"
        db = root / "MuseDb.kt"
        notes = root / "release_body.md"
        output = root / "release" / "manifest.json"
        apk.write_bytes(b"universal-apk")
        secondary_apk.write_bytes(b"arm64-apk")
        db.write_text("val version = 96", encoding="utf-8")
        notes.write_text("notes", encoding="utf-8")
        old_argv = sys.argv
        try:
            sys.argv = [
                "generate_release_manifest.py",
                "--version-name", "1.0.86",
                "--version-code", "186",
                "--apk", str(apk),
                "--apk", str(secondary_apk),
                "--db-file", str(db),
                "--release-notes", str(notes),
                "--commit-sha", "4" * 40,
                "--source-ref", "v1.0.86",
                "--out", str(output),
            ]
            assert generate_manifest_main() == 0
        finally:
            sys.argv = old_argv
        assert validate_manifest(
            output,
            [apk, secondary_apk],
            db,
            "v1.0.86",
            "4" * 40,
        ) == []


def test_release_manifest_rejects_invalid_provenance(tmp_path, monkeypatch):
    apk = tmp_path / "app-release.apk"
    apk.write_bytes(b"apk")
    db = tmp_path / "MuseDb.kt"
    db.write_text("val version = 42", encoding="utf-8")
    monkeypatch.setattr(
        sys,
        "argv",
        [
            "generate_release_manifest.py",
            "--version-name", "1.2.3",
            "--version-code", "7",
            "--apk", str(apk),
            "--db-file", str(db),
            "--release-notes", "notes.md",
            "--commit-sha", "not-a-sha",
            "--source-ref", "v1.2.3",
            "--out", str(tmp_path / "manifest.json"),
        ],
    )
    assert generate_manifest_main() == 1


def test_release_workflow_drafts_only_distribution_apks():
    workflow = (ROOT / ".github" / "workflows" / "release.yml").read_text(encoding="utf-8")
    assert "publish_release.py" not in workflow
    assert "upload-artifact@" not in workflow
    assert "download-artifact@" not in workflow
    assert "ci_release_package.py" in workflow and "ci_release_draft.py" in workflow
    assert "gate-passed == 'true'" in workflow and "checked-sha == github.sha" in workflow
    assert package.ABIS == {
        "arm64-v8a": {"arm64-v8a"},
        "armeabi-v7a": {"armeabi-v7a"},
        "universal": {"arm64-v8a", "armeabi-v7a", "x86_64"},
    }


class SecureReleaseTests(unittest.TestCase):
    candidate = guard.Candidate("v3.0.1", "a" * 40, "b" * 40, 400)

    def context(self):
        return {
            "GITHUB_REPOSITORY": guard.REPOSITORY,
            "RELEASE_SIGNING_ENABLED": "true",
            "GITHUB_ACTOR": "Zer0Qing",
            "GITHUB_TRIGGERING_ACTOR": "Zer0Qing",
            "GITHUB_EVENT_NAME": "workflow_dispatch",
            "GITHUB_REF": "refs/heads/main",
            "GITHUB_REF_PROTECTED": "true",
            "GITHUB_SHA": self.candidate.commit,
            "GITHUB_WORKFLOW_SHA": self.candidate.commit,
            "GITHUB_WORKFLOW_REF": f"{guard.REPOSITORY}/.github/workflows/release.yml@refs/heads/main",
            "GITHUB_RUN_ID": "5",
            "GITHUB_RUN_ATTEMPT": "1",
        }

    def test_manual_source_refuses_wrong_ref_actor_attempt_and_malformed_requests(self):
        version = self.candidate
        inputs = {"tag": version.tag, "commit": version.commit, "confirmation": "CREATE SIGNED DRAFT"}
        self.assertEqual(guard.validate_event(self.context(), {"inputs": inputs}), (version.tag, version.commit))
        for key, value in {
            "GITHUB_REPOSITORY": "other/Mulin", "RELEASE_SIGNING_ENABLED": "", "GITHUB_ACTOR": "contributor",
            "GITHUB_TRIGGERING_ACTOR": "contributor", "GITHUB_EVENT_NAME": "pull_request", "GITHUB_RUN_ATTEMPT": "2",
            "GITHUB_REF": "refs/heads/ci/quality-97", "GITHUB_REF_PROTECTED": "false", "GITHUB_WORKFLOW_SHA": "c" * 40,
        }.items():
            with self.subTest(key=key), self.assertRaises(ValueError):
                guard.validate_event({**self.context(), key: value}, {"inputs": inputs})
        for key, value in {"tag": "v3.0.1; touch test", "commit": "a" * 39, "confirmation": ""}.items():
            with self.subTest(key=key), self.assertRaises(ValueError):
                guard.validate_event(self.context(), {"inputs": {**inputs, key: value}})

    def test_remote_tag_requires_stable_object_and_current_protected_main(self):
        version = self.candidate
        tag = "refs/tags/" + version.tag
        output = f"{version.commit}\trefs/heads/main\n{version.tag_object}\t{tag}\n{version.commit}\t{tag}^{{}}"
        branch = {"protected": True, "commit": {"sha": version.commit}}
        with patch.object(guard, "api", return_value=branch), patch.object(guard, "git", side_effect=[version.commit, output]):
            self.assertEqual(guard.check_source(version.tag, version.commit, version.tag_object), version.tag_object)
        with patch.object(guard, "api", return_value=branch), patch.object(guard, "git", side_effect=[version.commit, output]):
            with self.assertRaisesRegex(ValueError, "tag object changed"):
                guard.check_source(version.tag, version.commit, "c" * 40)
        with patch.object(guard, "api", return_value=branch), patch.object(guard, "git", side_effect=[version.commit, ""]):
            with self.assertRaisesRegex(ValueError, "tag is missing"):
                guard.check_source(version.tag, version.commit)
        with patch.object(guard, "api", return_value={**branch, "protected": False}), patch.object(guard, "git", return_value=version.commit):
            with self.assertRaisesRegex(ValueError, "protected main"):
                guard.check_source(version.tag, version.commit)

    def test_full_gate_requires_all_three_results_and_tag_identity(self):
        version = self.candidate
        evidence = {"GATE_RESULT": "success", "GATE_PASSED": "true", "GATE_SHA": version.commit,
                    "PREFLIGHT_TAG_OBJECT": version.tag_object}
        guard.check_gate(evidence, version.commit)
        for key, value in (("GATE_RESULT", "cancelled"), ("GATE_RESULT", "failure"), ("GATE_RESULT", "skipped"),
                           ("GATE_PASSED", ""), ("GATE_SHA", "b" * 40), ("PREFLIGHT_TAG_OBJECT", "")):
            with self.subTest(key=key, value=value), self.assertRaises(ValueError):
                guard.check_gate({**evidence, key: value}, version.commit)

    def test_environment_requires_exact_reviewer_branch_and_approval(self):
        version = self.candidate
        reviewer = {"type": "required_reviewers", "prevent_self_review": False,
                    "reviewers": [{"type": "User", "reviewer": {"login": "Zer0Qing"}}]}
        environment = {"id": 20, "name": guard.ENVIRONMENT, "can_admins_bypass": False, "protection_rules": [reviewer],
                       "deployment_branch_policy": {"custom_branch_policies": True, "protected_branches": False}}
        policies = [{"name": "main", "type": "branch"}]
        self.assertEqual(guard.validate_environment(environment, policies), 20)
        for config in ({**environment, "protection_rules": []}, {**environment, "can_admins_bypass": True}):
            with self.assertRaises(ValueError):
                guard.validate_environment(config, policies)
        with self.assertRaises(ValueError):
            guard.validate_environment(environment, policies + [{"name": "v*", "type": "tag"}])
        approval = {"state": "approved", "comment": f"SIGN {version.tag} {version.commit}", "user": {"login": "Zer0Qing"},
                    "environments": [{"id": 20, "name": guard.ENVIRONMENT}]}
        guard.check_approval([approval], 20, version.tag, version.commit)
        for reviews in ([], [approval, approval], [{**approval, "state": "rejected"}], [{**approval, "comment": ""}],
                        [{**approval, "user": {"login": "contributor"}}], [{**approval, "environments": []}]):
            with self.assertRaises(ValueError):
                guard.check_approval(reviews, 20, version.tag, version.commit)

    def test_elf_alignment_and_abi_fail_closed(self):
        elf = bytearray(120)
        elf[:7] = b"\x7fELF\x02\x01\x01"
        struct.pack_into("<HHI", elf, 16, 3, 183, 1)
        struct.pack_into("<Q", elf, 32, 64)
        struct.pack_into("<HH", elf, 54, 56, 1)
        struct.pack_into("<IIQQQQQQ", elf, 64, 1, 0, 0, 0, 0, 120, 120, 16384)
        package.verify_elf(bytes(elf), "arm64-v8a")
        with self.assertRaisesRegex(ValueError, "machine"):
            package.verify_elf(bytes(elf), "x86_64")
        with self.assertRaisesRegex(ValueError, "program headers"):
            package.verify_elf(bytes(elf[:90]), "arm64-v8a")
        struct.pack_into("<Q", elf, 112, 4096)
        with self.assertRaisesRegex(ValueError, "not aligned"):
            package.verify_elf(bytes(elf), "arm64-v8a")

    def test_archive_refuses_x86_only_apk_or_bad_checksum_before_using_sdk(self):
        with tempfile.TemporaryDirectory() as temporary, patch.object(package, "verify_apks") as verify:
            folder = Path(temporary)
            for name in ("manifest.json", "release_body.md", "build-receipt.json", "SHA256SUMS.txt"):
                (folder / name).write_text("invalid", encoding="ascii")
            for abi in ("arm64-v8a", "armeabi-v7a", "universal", "x86_64"):
                (folder / f"Muse_{self.candidate.tag}_{abi}.apk").write_bytes(b"apk")
            with self.assertRaisesRegex(ValueError, "file set"):
                package.verify_archive(folder, self.candidate)
            (folder / f"Muse_{self.candidate.tag}_x86_64.apk").unlink()
            with self.assertRaisesRegex(ValueError, "checksums"):
                package.verify_archive(folder, self.candidate)
            verify.assert_not_called()

    def test_zip_refuses_unsafe_path_and_native_code_in_provider(self):
        with tempfile.TemporaryDirectory() as temporary:
            path = Path(temporary, "provider.apk")
            with zipfile.ZipFile(path, "w") as archive:
                archive.writestr("../escape", "invalid")
            with self.assertRaisesRegex(ValueError, "unsafe APK"):
                package.inspect_zip(path, set(), {})
            with zipfile.ZipFile(path, "w") as archive:
                archive.writestr("lib/arm64-v8a/unexpected.so", "invalid")
            with self.assertRaisesRegex(ValueError, "unexpected native library"):
                package.inspect_zip(path, set(), {})

    def test_existing_draft_blocks_all_remote_mutations(self):
        with tempfile.TemporaryDirectory() as temporary, patch.object(draft, "verify_archive", return_value=[]):
            folder = Path(temporary)
            (folder / "release_body.md").write_text("notes", encoding="utf-8")
            with patch.object(draft, "api", return_value=[{"tag_name": self.candidate.tag, "draft": True}]) as api:
                with self.assertRaisesRegex(ValueError, "already exists"):
                    draft.create_draft(folder, self.candidate)
                self.assertEqual([call.args[0] for call in api.call_args_list], ["GET"])

    def test_failed_upload_rolls_back_only_new_draft(self):
        version = self.candidate
        release = {"id": 20, "draft": True, "prerelease": False, "tag_name": version.tag,
                   "name": f"[INCOMPLETE — DO NOT PUBLISH] Muse {version.tag}",
                   "target_commitish": version.commit, "body": "notes", "assets": [], "published_at": None}
        with tempfile.TemporaryDirectory() as temporary:
            folder = Path(temporary)
            body = folder / "release_body.md"
            body.write_text("notes", encoding="utf-8")
            with (patch.object(draft, "verify_archive", return_value=[body]), patch.object(draft, "check_source"),
                  patch.object(draft, "api", side_effect=[[], release, release, None]) as api,
                  patch.object(draft, "upload", side_effect=RuntimeError("bad digest"))):
                with self.assertRaisesRegex(RuntimeError, "bad digest"):
                    draft.create_draft(folder, version)
                self.assertEqual(api.call_args_list[1].args[2]["draft"], True)
                self.assertEqual(api.call_args_list[-1].args, ("DELETE", draft.RELEASES + "/20"))

    def test_success_creates_one_draft_and_uploads_only_verified_archive(self):
        version = self.candidate
        with tempfile.TemporaryDirectory() as temporary:
            folder = Path(temporary)
            body = folder / "release_body.md"
            body.write_text("notes", encoding="utf-8")
            files = [body, *(folder / f"Muse_{version.tag}_{abi}.apk" for abi in package.ABIS)]
            for path in files[1:]:
                path.write_bytes(b"apk")
            created = {"id": 20, "draft": True, "prerelease": False, "tag_name": version.tag,
                       "name": f"[INCOMPLETE — DO NOT PUBLISH] Muse {version.tag}",
                       "target_commitish": version.commit, "body": "notes",
                       "assets": [], "published_at": None}
            assets = [{"name": path.name, "size": path.stat().st_size, "state": "uploaded",
                       "digest": "sha256:" + package.sha256_of(path)} for path in files]
            uploaded = {**created, "assets": assets}
            completed = {**uploaded, "name": f"Muse {version.tag}"}
            with (patch.object(draft, "verify_archive", return_value=files), patch.object(draft, "check_source"),
                  patch.object(draft, "api", side_effect=[[], created, uploaded, [uploaded], completed]) as api,
                  patch.object(draft, "upload") as upload):
                draft.create_draft(folder, version)
                self.assertEqual([call.args[0] for call in api.call_args_list], ["GET", "POST", "GET", "GET", "PATCH"])
                self.assertTrue(api.call_args_list[1].args[2]["draft"])
                self.assertEqual(api.call_args_list[-1].args[2], {"name": f"Muse {version.tag}", "draft": True})
                self.assertEqual([call.args for call in upload.call_args_list], [(20, path) for path in files])

    def test_remote_must_return_the_complete_asset_set_and_exact_digests(self):
        with tempfile.TemporaryDirectory() as temporary:
            path = Path(temporary, "manifest.json")
            path.write_bytes(b"manifest")
            asset = {"name": path.name, "size": path.stat().st_size, "state": "uploaded",
                     "digest": "sha256:" + package.sha256_of(path)}
            draft.validate_remote({"assets": [asset]}, [path])
            with self.assertRaisesRegex(ValueError, "incomplete"):
                draft.validate_remote({"assets": []}, [path])
            with self.assertRaisesRegex(ValueError, "integrity"):
                draft.validate_remote({"assets": [{**asset, "digest": "bad"}]}, [path])


if __name__ == "__main__":
    test_candidate_refuses_dirty_checkout()
    test_release_requires_matching_remote_tag()
    with tempfile.TemporaryDirectory() as candidate_dir:
        test_candidate_rejects_tag_on_another_commit(Path(candidate_dir))
    test_release_version_matches_current_gradle_defaults()
    test_release_version_rejects_tag_drift()
    test_release_signing_never_falls_back_to_debug_keystore()
    test_secret_text_removes_bom_and_transport_whitespace()
    test_keystore_base64_decoder_ignores_transport_whitespace()
    test_release_apk_glob_expansion_deduplicates_and_filters()
    test_release_apk_verification_requires_pinned_certificate()
    test_release_apk_verification_rejects_unexpected_certificate()
    test_release_manifest_multi_apk_round_trip_without_pytest_fixtures()
    test_release_workflow_drafts_only_distribution_apks()
    suite = unittest.defaultTestLoader.loadTestsFromTestCase(SecureReleaseTests)
    if not unittest.TextTestRunner(verbosity=2).run(suite).wasSuccessful():
        raise SystemExit(1)
    print("test_release_preflight OK")
