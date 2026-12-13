"""Regression tests for scanner evidence and changed-line attribution."""

from contextlib import redirect_stdout
import io
import json
import os
from pathlib import Path
import subprocess
import tempfile
import unittest
import xml.etree.ElementTree as ET

import debt_report as debt


class DebtReportTest(unittest.TestCase):
    first = "app/src/main/kotlin/First.kt"
    second = "app/src/main/kotlin/Second.kt"

    def setUp(self):
        self.sandbox = tempfile.TemporaryDirectory(dir=os.getenv("DEBT_REPORT_TEST_TMP"))
        self.addCleanup(self.sandbox.cleanup)
        self.root = Path(self.sandbox.name)
        self.base = self.root / "base"
        self.head = self.root / "head"
        self.out = self.root / "reports"
        self.base.mkdir()
        self.head.mkdir()

    def source(self, root, path, content):
        target = root / path
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_bytes(content.encode("utf-8"))

    def checkstyle(self, findings):
        root = ET.Element("checkstyle", version="8.0")
        for path, rule, line, col in findings:
            node = ET.SubElement(root, "file", name=path)
            ET.SubElement(node, "error", source=rule, line=str(line), column=str(col), message="private source excerpt")
        return ET.tostring(root)

    def with_message(self, scanner, root, rule, message, *, line=1):
        report = ET.fromstring(self.checkstyle([(self.first, rule, line, 1)]))
        report.find("file/error").set("message", message)
        return self.scan(root, scanner, [self.first], xml=ET.tostring(report), exit_code=1)

    def test_detekt_mirror_path_is_normalized_only_for_the_verified_file(self):
        old_prefix = "/tmp/mulin-ci-scan-one/sources/"
        new_prefix = "D:/Temp Dir/mulin-ci-scan-two/sources/"
        rule = "detekt.TooManyFunctions"

        def message(path, limit=30):
            return f"File '{path}' with '39' functions detected. Defined threshold inside files is set to '{limit}'"

        for root in (self.base, self.head):
            self.source(root, self.first, "fun first() = Unit\n")
        previous = self.with_message("detekt", self.base, rule, message(old_prefix + self.first))
        windows = (new_prefix + self.first).replace("/", "\\")
        for label, report_message, expected in (
            ("same file on another platform", message(windows), 0),
            ("other file", message(new_prefix + self.second), 2),
            ("same count with changed threshold", message(windows, 31), 2),
            ("path outside scanner mirror", message("/tmp/other/sources/" + self.first), 2),
            ("path traversal", message("/tmp/../mulin-ci-scan-two/sources/" + self.first), 2),
            ("message body changed", message(windows) + " detected again", 2),
        ):
            with self.subTest(label=label):
                current = self.with_message("detekt", self.head, rule, report_message)
                status, summary, _ = self.reports([current], [previous])
                self.assertEqual(status, expected)
                self.assertEqual(summary["counts"]["persistent"], int(expected == 0))

    def test_ktlint_terminal_position_only_pairs_exact_trusted_anchors(self):
        rule = "standard:no-consecutive-blank-lines"
        for label, before, after, column, reported_rule, expected in (
            ("LF", "fun f() = Unit\n\n", "fun f() = Unit\n\n", 1, rule, 0),
            ("CRLF", "fun f() = Unit\r\n\r\n", "fun f() = Unit\r\n\r\n", 1, rule, 0),
            ("missing newline", "fun f() = Unit\n// comment", "fun f() = Unit\n// comment", 1, rule, 2),
            ("invalid column", "fun f() = Unit\n\n", "fun f() = Unit\n\n", 2, rule, 2),
            ("different rule", "fun f() = Unit\n\n", "fun f() = Unit\n\n", 1, "standard:indent", 2),
            ("last line edited", "fun f() = Unit\n\n", "fun f() = Unit\n// comment\n", 1, rule, 2),
            ("line ending changed", "fun f() = Unit\r\n\r\n", "fun f() = Unit\n\n", 1, rule, 2),
        ):
            with self.subTest(label=label):
                self.source(self.base, self.first, before)
                self.source(self.head, self.first, after)
                findings = [(self.first, reported_rule, 3, column)]
                previous = self.scan(self.base, "ktlint", [self.first], findings)
                current = self.scan(self.head, "ktlint", [self.first], findings)
                status, summary, _ = self.reports([current], [previous])
                self.assertEqual(status, expected)
                self.assertEqual(summary["counts"]["persistent"], int(expected == 0))
                self.assertEqual(summary["overlap"]["located_lines"], 0)

        for root in (self.base, self.head):
            self.source(root, self.first, "fun f() = Unit\n\n")
        previous = self.with_message("ktlint", self.base, rule, "old finding", line=3)
        current = self.with_message("ktlint", self.head, rule, "different finding", line=3)
        status, summary, full = self.reports([current], [previous])
        self.assertEqual(status, 2)
        self.assertEqual(summary["counts"]["unknown"], 1)
        self.assertEqual(full["classification"]["unknown_previous"], 1)

    def scan(self, root, scanner, sources, findings=(), xml=None, **receipt):
        name = f"{root.name}-{scanner}.xml"
        data = self.checkstyle(findings) if xml is None else xml
        (self.root / name).write_bytes(data)
        return {
            "scanner": scanner, "module": "app", "path": name, "sha256": debt.digest(data),
            "coverage": "full", "status": "completed", "exit_code": int(bool(findings)),
            "config_sha256": "b" * 64,
            "source_files": {path: debt.digest((root / path).read_bytes()) for path in sources},
            **receipt,
        }

    def manifest(self, filename, reports, **extra):
        output = self.root / filename
        output.write_text(json.dumps({
            "schema_version": 1, "reports": reports,
            "expected_reports": [{"scanner": row["scanner"], "module": row["module"]} for row in reports],
            **extra,
        }), encoding="utf-8")
        return output

    def reports(self, current, previous=None, git_base=None, previous_summary=None):
        args = ["--root", str(self.head), "--current", str(self.manifest("current.json", current)),
                "--output-dir", str(self.out), "--details-json", str(self.out / "details.json")]
        if previous is not None:
            args.extend(["--previous", str(self.manifest("previous.json", previous))])
            args.extend(["--git-base", git_base] if git_base else ["--base-root", str(self.base)])
        if previous_summary is not None:
            args.extend(["--previous-summary", str(previous_summary)])
        with redirect_stdout(io.StringIO()):
            exit_code = debt.main(args)
        summary = json.loads((self.out / "debt.json").read_text(encoding="utf-8"))
        details = json.loads((self.out / "details.json").read_text(encoding="utf-8"))
        self.assertEqual(exit_code, summary["gate"]["exit_code"])
        self.assertEqual({"schema_version", "gate", "counts", "by_module", "by_rule", "overlap"}, summary.keys())
        if summary["counts"]["current"] is not None:
            for name in ("by_module", "by_rule"):
                self.assertEqual(summary["counts"]["current"], sum(summary[name].values()))
        for result in self.out.iterdir():
            self.assertNotIn("private source excerpt", result.read_text(encoding="utf-8"))
            self.assertNotIn("First.kt", result.read_text(encoding="utf-8"))
            self.assertNotIn(self.root.as_posix(), result.read_text(encoding="utf-8"))
        return exit_code, summary, details

    def test_line_insertion_preserves_old_and_same_line_duplicates_are_new(self):
        self.source(self.base, self.first, "existing\nsecond\n")
        self.source(self.head, self.first, "inserted\nexisting\nsecond\n")
        old = [self.scan(self.base, "detekt", [self.first], [(self.first, "Old", 1, 2)]),
               self.scan(self.base, "ktlint", [self.first])]
        new = [self.scan(self.head, "detekt", [self.first], [(self.first, "Old", 2, 2), (self.first, "New", 1, 1)]),
               self.scan(self.head, "ktlint", [self.first], [(self.first, "standard:style", 1, 2)] * 2)]
        status, summary, full = self.reports(new, old)
        self.assertEqual(status, 1)
        self.assertEqual(summary["counts"], dict(current=4, previous=1, introduced=3, persistent=1, resolved=0, unknown=0))
        self.assertEqual(summary["overlap"], dict(located_lines=2, multiple_findings_lines=1, cross_scanner_lines=1, additional_findings_on_shared_lines=2))
        self.assertEqual(full["delta"]["total"], 3)

    def test_rule_in_untouched_lines_of_modified_file_is_unknown(self):
        self.source(self.base, self.first, "old value\nshared anchor\n")
        self.source(self.head, self.first, "new value\nshared anchor\n")
        status, summary, full = self.reports(
            [self.scan(self.head, "detekt", [self.first], [(self.first, "Rule", 2, 1)])],
            [self.scan(self.base, "detekt", [self.first])],
        )
        self.assertEqual(status, 2)
        self.assertEqual(summary["counts"]["unknown"], 1)
        self.assertEqual(full["changes"]["changed_lines"], 1)

    def test_exact_rename_and_deletion_do_not_introduce_debt(self):
        self.source(self.base, self.first, "identical\n")
        self.source(self.head, self.second, "identical\n")
        status, summary, full = self.reports(
            [self.scan(self.head, "detekt", [self.second], [(self.second, "Rule", 1, 1)])],
            [self.scan(self.base, "detekt", [self.first], [(self.first, "Rule", 1, 1), (self.first, "Removed", 1, 1)])],
        )
        self.assertEqual(status, 0)
        self.assertEqual(summary["counts"]["resolved"], 1)
        self.assertEqual(summary["counts"]["persistent"], 1)
        self.assertEqual(full["changes"]["renamed_files"], 1)

    def test_equal_coordinates_in_different_files_do_not_match(self):
        self.source(self.base, self.first, "same\n")
        self.source(self.head, self.first, "same\n")
        self.source(self.head, self.second, "unrelated file\n")
        status, summary, full = self.reports(
            [self.scan(self.head, "detekt", [self.first, self.second], [(self.second, "Rule", 1, 1)])],
            [self.scan(self.base, "detekt", [self.first], [(self.first, "Rule", 1, 1)])],
        )
        self.assertEqual(status, 1)
        self.assertEqual(summary["counts"]["introduced"], 1)
        self.assertEqual(summary["counts"]["resolved"], 1)
        self.assertEqual(full["delta"]["total"], 0)

    def test_repeated_line_growth_is_ambiguous(self):
        self.source(self.base, self.first, "duplicate\nend\n")
        self.source(self.head, self.first, "duplicate\nduplicate\nend\n")
        status, summary, full = self.reports(
            [self.scan(self.head, "detekt", [self.first], [(self.first, "Rule", 1, 1)])],
            [self.scan(self.base, "detekt", [self.first], [(self.first, "Rule", 1, 1)])],
        )
        self.assertEqual(status, 2)
        self.assertEqual(summary["counts"]["unknown"], 1)
        self.assertEqual(full["classification"]["unknown_previous"], 1)

    def test_heavily_edited_possible_move_does_not_create_false_regression(self):
        self.source(self.base, self.first, "completely old content\n")
        self.source(self.head, self.second, "entirely different content\n")
        status, summary, full = self.reports(
            [self.scan(self.head, "detekt", [self.second], [(self.second, "Rule", 1, 1)])],
            [self.scan(self.base, "detekt", [self.first], [(self.first, "Rule", 1, 1)])],
        )
        self.assertEqual(status, 2)
        self.assertEqual(summary["counts"]["unknown"], 1)
        self.assertEqual(full["classification"]["unknown_previous"], 1)
        self.assertEqual(full["changes"]["ambiguous_renames"], 1)

    def test_line_move_with_stable_unique_content_stays_persistent(self):
        self.source(self.base, self.first, "movable\na\nb\nc\n")
        self.source(self.head, self.first, "a\nb\nc\nmovable\n")
        status, summary, _ = self.reports(
            [self.scan(self.head, "detekt", [self.first], [(self.first, "Rule", 4, 1)])],
            [self.scan(self.base, "detekt", [self.first], [(self.first, "Rule", 1, 1)])],
        )
        self.assertEqual(status, 0)
        self.assertEqual(summary["counts"]["persistent"], 1)

    def test_clean_completed_xml_passes_with_full_coverage_and_history(self):
        self.source(self.base, self.first, "clean\n")
        self.source(self.head, self.first, "clean\r\n")
        status, summary, full = self.reports([self.scan(self.head, "ktlint", [self.first])],
                                             [self.scan(self.base, "ktlint", [self.first])])
        self.assertEqual(status, 0)
        self.assertEqual(summary["counts"]["current"], 0)
        self.assertEqual(full["changes"]["changed_lines"], 0)

    def test_overwritten_line_with_old_same_rule_is_unknown(self):
        self.source(self.base, self.first, "old value\n")
        self.source(self.head, self.first, "new value\n")
        status, summary, full = self.reports(
            [self.scan(self.head, "detekt", [self.first], [(self.first, "Rule", 1, 2), (self.first, "Added", 1, 1)])],
            [self.scan(self.base, "detekt", [self.first], [(self.first, "Rule", 1, 1)])],
        )
        self.assertEqual(status, 2)
        self.assertEqual(summary["counts"]["introduced"], 1)
        self.assertEqual(summary["counts"]["unknown"], 1)
        self.assertEqual(full["classification"]["unknown_previous"], 1)

    def test_changed_coverage_on_existing_file_and_config_are_unknown(self):
        for root in (self.base, self.head):
            self.source(root, self.first, "existing\n")
            self.source(root, self.second, "also existing\n")
        previous = [self.scan(self.base, "detekt", [self.first, self.second], [(self.second, "Rule", 1, 1)])]
        status, summary, full = self.reports(
            [self.scan(self.head, "detekt", [self.first], config_sha256="c" * 64)], previous,
        )
        self.assertEqual(status, 2)
        self.assertEqual(summary["counts"]["resolved"], 0)
        self.assertIsNone(full["delta"])
        self.assertIn("scanner_coverage_changed", full["diagnostics"])
        self.assertIn("scanner_configuration_changed", full["diagnostics"])

    def test_missing_history_and_scope_verified_prior_summary(self):
        self.source(self.head, self.first, "content\n")
        current = [self.scan(self.head, "ktlint", [self.first])]
        status, summary, _ = self.reports(current)
        self.assertEqual(status, 2)
        self.assertEqual(summary["counts"]["current"], 0)
        self.assertIsNone(summary["counts"]["previous"])
        history = self.root / "historical.json"
        history.write_text(json.dumps(summary), encoding="utf-8")
        status, _, full = self.reports(current, previous_summary=history)
        self.assertEqual(status, 2)
        self.assertEqual(full["delta"]["total"], 0)
        self.assertIn("summary_history_not_attribution_evidence", full["diagnostics"])

    def test_invalid_and_empty_xml_and_scanner_failure_are_rejected(self):
        self.source(self.head, self.first, "content\n")
        cases = [(b"", {}, "empty_report"), (b"<bad>", {}, "invalid_report_xml"),
                 (b'<checkstyle version="8" />', {"exit_code": 1}, "scanner_failed_without_findings"),
                 (b'<checkstyle version="8" />', {"exit_code": 3}, "scanner_not_completed"),
                 (self.checkstyle([(self.first, "ParserError", 1, 1)]), {}, "scanner_reported_failure")]
        for contents, extra, expected in cases:
            with self.subTest(expected=expected):
                status, summary, full = self.reports([self.scan(self.head, "ktlint", [self.first], xml=contents, **extra)])
                self.assertEqual(status, 2)
                self.assertIsNone(summary["counts"]["current"])
                self.assertIn(expected, full["diagnostics"])

    def test_expected_receipt_and_digest_validation(self):
        self.source(self.head, self.first, "content\n")
        good = self.scan(self.head, "detekt", [self.first])
        current = self.manifest("missing.json", [good], expected_reports=[{"scanner": "ktlint", "module": "app"}])
        with self.assertRaisesRegex(debt.EvidenceError, "expected_reports_mismatch"):
            debt.load_snapshot(current, debt.SourceTree(self.head))
        failed = self.manifest("failed.json", [good], status="failed")
        with self.assertRaisesRegex(debt.EvidenceError, "scan_manifest_not_completed"):
            debt.load_snapshot(failed, debt.SourceTree(self.head))
        for receipt, expected in [({**good, "sha256": "c" * 64}, "report_digest_mismatch"),
                                  ({**good, "source_files": {self.first: "c" * 64}}, "source_digest_mismatch"),
                                  ({**good, "path": "absent.xml"}, "report_missing"),
                                  ({**good, "findings": 7}, "report_finding_count_mismatch"),
                                  ({**good, "source_files": {}}, "scan_sources_missing")]:
            status, _, full = self.reports([receipt])
            self.assertEqual(status, 2)
            self.assertIn(expected, full["diagnostics"])

    def test_lint_metadata_external_and_secondary_locations(self):
        self.source(self.head, self.first, "content\n")
        root = ET.Element("issues", format="6", by="lint")
        issue = ET.SubElement(root, "issue", id="Rule", errorLine1="private source excerpt")
        ET.SubElement(issue, "location", file="Q:\\scan\\" + self.first.replace("/", "\\"), line="1", column="2")
        ET.SubElement(issue, "location", file=self.first, line="1", column="4")
        issue = ET.SubElement(root, "issue", id="External")
        ET.SubElement(issue, "location", file="Q:\\cache\\private.jar")
        ET.SubElement(root, "issue", id="LintBaseline")
        status, summary, full = self.reports([
            self.scan(self.head, "lint", [self.first], xml=ET.tostring(root), source_root="q:/scan"),
        ])
        self.assertEqual(status, 2)
        self.assertEqual(full["current"]["raw_total"], 3)
        self.assertEqual(full["current"]["metadata"], {"LintBaseline": 1})
        self.assertEqual(summary["counts"]["current"], 2)
        self.assertEqual(summary["overlap"]["multiple_findings_lines"], 0)
        self.assertNotIn("scope_sha256", summary["gate"])
        self.assertCountEqual(full["diagnostics"], ["filtered_scan", "finding_position_unknown", "previous_snapshot_missing"])

    def test_out_of_range_positions_do_not_count_as_physical_overlap(self):
        self.source(self.head, self.first, "only line\n")
        status, summary, full = self.reports([
            self.scan(self.head, "detekt", [self.first], [(self.first, "First", 9, 1), (self.first, "Second", 9, 2)]),
        ])
        self.assertEqual(status, 2)
        self.assertEqual(summary["counts"]["current"], 2)
        self.assertEqual(summary["overlap"]["located_lines"], 0)
        self.assertIn("finding_position_out_of_range", full["diagnostics"])

    def test_git_base_comparison_reads_blobs_and_tracked_change_counts(self):
        def git(*args):
            process = subprocess.run(["git", "-C", str(self.head), *args], check=True, capture_output=True)
            return process.stdout.strip().decode()

        git("init", "--quiet")
        git("config", "core.autocrlf", "false")
        self.source(self.head, self.first, "old\n")
        self.source(self.base, self.first, "old\n")
        git("add", "--", self.first)
        base_sha = git("write-tree")
        self.source(self.head, self.first, "new\nold\n")
        status, summary, full = self.reports(
            [self.scan(self.head, "detekt", [self.first], [(self.first, "Rule", 2, 1)])],
            [self.scan(self.base, "detekt", [self.first], [(self.first, "Rule", 1, 1)])], git_base=base_sha,
        )
        self.assertEqual(status, 0)
        self.assertEqual(summary["counts"]["persistent"], 1)
        self.assertEqual(full["changes"]["git_diff"]["tracked_files"], 1)


if __name__ == "__main__":
    unittest.main()
