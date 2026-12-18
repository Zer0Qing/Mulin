#!/usr/bin/env python3
"""Exercise the independent unit test evidence CLI using generated reports."""

import hashlib
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
import xml.etree.ElementTree as ET


SCRIPT = Path(__file__).resolve().parents[1] / "script" / "summarize_unit_test_evidence.py"
RUN_ID = "offline-1"
SOURCE = hashlib.sha256(b"synthetic source").hexdigest()
START = "2026-12-12T01:00:00.020Z"
FINISH = "2026-12-12T01:00:10Z"
WHEN = "2026-12-12T01:00:01.108Z"
SENSITIVE_TEXT = "SYNTHETIC_PRIVATE_TEST_TEXT"


def suite(
    owner: str, cases: list[tuple[str, str]], when: str = WHEN
) -> ET.Element:
    tag_counts = {
        "tests": len(cases),
        "failures": sum(status == "failure" for _, status in cases),
        "errors": sum(status == "error" for _, status in cases),
        "skipped": sum(status == "skipped" for _, status in cases),
    }
    root = ET.Element("testsuite", {"name": owner, "timestamp": when})
    root.attrib.update({name: str(count) for name, count in tag_counts.items()})
    for name, status in cases:
        case = ET.SubElement(root, "testcase", name=name, classname=owner)
        if status:
            ET.SubElement(case, status, message=SENSITIVE_TEXT).text = SENSITIVE_TEXT
    ET.SubElement(root, "system-out").text = SENSITIVE_TEXT
    return root


class UnitEvidenceCliTest(unittest.TestCase):
    def setUp(self):
        scratch = tempfile.TemporaryDirectory(prefix="unit-evidence-")
        self.addCleanup(scratch.cleanup)
        self.root = Path(scratch.name)
        self.manifest_path = self.root / "manifest.json"
        self.manifest = {
            "version": 1,
            "runId": RUN_ID,
            "sourceSha256": SOURCE,
            "startedAt": START,
            "finishedAt": FINISH,
            "modules": {},
        }

    def put(self, module, root, name="TEST-class.xml"):
        return self.put_bytes(module, ET.tostring(root, encoding="utf-8"), name)

    def put_bytes(self, module, data, name="TEST-class.xml"):
        directory = self.root / module
        directory.mkdir(exist_ok=True)
        path = directory / name
        path.write_bytes(data)
        record = self.manifest["modules"].setdefault(
            module, {"directory": module, "reports": {}}
        )
        record["reports"][name] = hashlib.sha256(data).hexdigest()
        return path

    def invoke(self, *options, modules=("app=1",), run_id=RUN_ID, source=SOURCE, start=START, raw=None):
        manifest = json.dumps(self.manifest) if raw is None else raw
        self.manifest_path.write_text(manifest, encoding="utf-8")
        command = [
            sys.executable, "-I", "-B", str(SCRIPT),
            "--manifest", str(self.manifest_path),
            "--reports-root", str(self.root),
            "--run-id", run_id,
            "--source-sha256", source,
            "--started-at", start,
        ]
        for module in modules:
            command.extend(("--module", module))
        process = subprocess.run(
            [*command, *options], capture_output=True, encoding="utf-8", check=False
        )
        self.assertEqual("", process.stderr)
        self.assertNotIn(str(self.root), process.stdout)
        self.assertNotIn(SENSITIVE_TEXT, process.stdout)
        return process.returncode, json.loads(process.stdout)

    def reject(self, code, *options, **kwargs):
        status, result = self.invoke(*options, **kwargs)
        self.assertEqual(1, status, result)
        self.assertEqual("rejected", result["status"])
        self.assertIn(code, {issue["code"] for issue in result["issues"]})
        return result

    def test_accepts_gradle_reports_and_same_class_in_distinct_modules(self):
        owner = "example.SharedTest"
        self.put("app", suite(owner, [("regular", ""), ("windowsOnly", "skipped")]))
        self.put("app", suite("example.SecondTest", [("synthetic", "")]), "TEST-second.xml")
        self.put("core", suite(owner, [("regular", "")]))
        status, result = self.invoke(
            "--expect-class", "app=" + owner, "--expect-class", "core=" + owner,
            "--allow-skipped", "app=1", modules=("app=2", "core=1")
        )
        self.assertEqual(0, status, result)
        self.assertEqual("passed", result["status"])
        self.assertEqual(RUN_ID, result["runId"])
        self.assertEqual(2, result["modules"]["app"]["classes"])
        self.assertEqual(2, result["modules"]["app"]["executedClasses"])
        self.assertEqual(3, result["modules"]["app"]["tests"])
        self.assertEqual(1, result["modules"]["app"]["skipped"])
        self.assertEqual(1, result["modules"]["core"]["classes"])

    def test_accepts_aggregate_report_and_counts_reported_vs_executed(self):
        aggregate = ET.Element("testsuites", tests="2", skipped="1")
        aggregate.append(suite("example.Active", [("canRun", "")]))
        aggregate.append(suite("example.Optional", [("requiresLinux", "skipped")]))
        self.put("app", aggregate)
        status, result = self.invoke(
            "--allow-skipped", "app=1", "--expect-class", "app=example.Active", modules=("app=2",)
        )
        self.assertEqual(0, status, result)
        self.assertEqual(2, result["modules"]["app"]["classes"])
        self.assertEqual(1, result["modules"]["app"]["executedClasses"])
        self.reject(
            "target_all_skipped", "--allow-skipped", "app=1",
            "--expect-class", "app=example.Optional", modules=("app=2",)
        )

    def test_empty_inventory_and_missing_module_are_rejected(self):
        self.reject("missing_module")
        self.manifest["modules"]["app"] = {"directory": ".", "reports": {}}
        self.reject("invalid_report_inventory")

    def test_wrong_target_or_wrong_class_count_is_rejected(self):
        self.put("app", suite("example.Other", [("regular", "")]))
        self.reject("missing_target_class", "--expect-class", "app=example.Target")
        self.reject("class_count_mismatch", modules=("app=2",))

    def test_unexpected_module_is_rejected(self):
        self.put("app", suite("example.Test", [("regular", "")]))
        self.put("other", suite("example.Test", [("regular", "")]))
        self.reject("unexpected_modules")

    def test_duplicate_report_file_is_rejected_across_modules(self):
        self.put("app", suite("example.Shared", [("regular", "")]))
        self.manifest["modules"]["core"] = self.manifest["modules"]["app"]
        self.reject("duplicate_report_file", modules=("app=1", "core=1"))

    def test_duplicate_test_case_is_rejected_within_module(self):
        report = suite("example.Test", [("regular", "")])
        self.put("app", report)
        self.put("app", report, "TEST-copy.xml")
        self.reject("duplicate_testcase")

    def test_duplicate_manifest_keys_are_rejected(self):
        self.reject("duplicate_manifest_key", raw='{"version":1,"version":1,"modules":{}}')

    def test_wrong_run_source_or_start_rejects_old_receipt(self):
        self.put("app", suite("example.Test", [("regular", "")]))
        for expectation in (
            {"run_id": "offline-2"}, {"source": "4" * 64}, {"start": "2026-12-12T01:01:00Z"}
        ):
            with self.subTest(expectation=expectation):
                self.reject("run_identity_mismatch", **expectation)

    def test_suite_outside_recorded_window_is_rejected_even_with_valid_hash(self):
        for when in ("2026-12-12T01:00:00Z", "2026-12-12T01:00:11Z"):
            with self.subTest(when=when):
                self.put("app", suite("example.Test", [("regular", "")], when))
                self.reject("suite_outside_run_window")

    def test_missing_and_unlisted_reports_are_rejected(self):
        first = self.put("app", suite("example.Test", [("regular", "")]))
        first.unlink()
        result = self.reject("report_inventory_mismatch")
        self.assertEqual(1, result["issues"][0]["missing"])
        self.assertEqual(0, result["issues"][0]["unexpected"])
        first.write_bytes(b"report")
        first.with_name("TEST-unlisted.xml").write_bytes(b"another report")
        result = self.reject("report_inventory_mismatch")
        self.assertEqual(1, result["issues"][0]["unexpected"])

    def test_changed_report_hash_is_rejected(self):
        path = self.put("app", suite("example.Test", [("regular", "")]))
        path.write_bytes(path.read_bytes() + b"\n")
        self.reject("report_hash_mismatch")

    def test_truncated_and_unknown_encoding_xml_are_rejected(self):
        for data in (
            b'<testsuite>', b'<?xml version="1.0" encoding="invented-name"?><testsuite/>'
        ):
            with self.subTest(data=data):
                self.put_bytes("app", data)
                self.reject("malformed_xml")

    def test_declared_counts_must_match_cases(self):
        report = suite("example.Test", [("regular", "")])
        report.set("tests", "2")
        self.put("app", report)
        self.reject("xml_count_mismatch")

    def test_failure_and_error_counts_are_reported_without_details(self):
        self.put("app", suite("example.Test", [(SENSITIVE_TEXT, "failure"), ("oops", "error")]))
        result = self.reject("test_failure_or_error")
        self.assertEqual(1, result["modules"]["app"]["failures"])
        self.assertEqual(1, result["modules"]["app"]["errors"])

    def test_an_entirely_skipped_target_and_module_cannot_pass(self):
        self.put("app", suite("example.Test", [("regular", "skipped")]))
        result = self.reject(
            "target_all_skipped", "--allow-skipped", "app=1", "--expect-class", "app=example.Test"
        )
        self.assertIn("module_all_skipped", {issue["code"] for issue in result["issues"]})
        self.assertEqual(0, result["modules"]["app"]["executedClasses"])

    def test_skip_budget_defaults_to_zero(self):
        self.put("app", suite("example.Test", [("regular", ""), ("optional", "skipped")]))
        self.reject("skip_budget_exceeded")

    def test_empty_suite_is_rejected(self):
        self.put("app", suite("example.Test", []))
        self.reject("empty_suite")

    def test_parent_traversal_is_rejected(self):
        self.put("app", suite("example.Test", [("regular", "")]))
        self.manifest["modules"]["app"]["directory"] = "../app"
        self.reject("invalid_report_directory")

    def test_external_dtd_is_rejected_in_utf8_and_utf16(self):
        declaration = (
            '<!DOCTYPE testsuite SYSTEM "file:///SYNTHETIC_PRIVATE_TEST_TEXT">'
            '<testsuite/>'
        )
        for encoding in ("utf-8", "utf-16"):
            with self.subTest(encoding=encoding):
                self.put_bytes("app", declaration.encode(encoding))
                self.reject("xml_dtd_forbidden")


if __name__ == "__main__":
    unittest.main(verbosity=2)
