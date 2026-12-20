#!/usr/bin/env python3
"""Check the JUnit XML collected for an explicitly identified local unit test run."""

from __future__ import annotations

import argparse
from collections import Counter
from datetime import datetime, timezone
import hashlib
import json
from pathlib import Path
import re
import stat
import xml.etree.ElementTree as ET
from xml.parsers import expat


MODULE_NAME = re.compile(r"[A-Za-z0-9][A-Za-z0-9_-]{0,63}")
RUN_ID = re.compile(r"[A-Za-z0-9][A-Za-z0-9_.-]{0,127}")
SHA256 = re.compile(r"[0-9a-f]{64}")
TIMESTAMP = re.compile(r"\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d(\.\d{1,6})?(Z|[+-]\d\d:\d\d)")
COUNT = re.compile(r"[0-9]{1,12}")
RESULTS = {"failure": "failures", "error": "errors", "skipped": "skipped"}
REPORT_COUNTS = ("tests", "failures", "errors", "skipped")


class EvidenceProblem(Exception):
    def __init__(self, code: str, **location: str | int) -> None:
        super().__init__(code)
        self.issue = {"code": code, **location}


def json_object(items: list[tuple[str, object]]) -> dict[str, object]:
    obj: dict[str, object] = {}
    for key, value in items:
        if key in obj:
            raise EvidenceProblem("duplicate_manifest_key")
        obj[key] = value
    return obj


def timestamp(value: object, code: str) -> datetime:
    if not isinstance(value, str) or not TIMESTAMP.fullmatch(value):
        raise EvidenceProblem(code)
    try:
        return datetime.fromisoformat(value.replace("Z", "+00:00")).astimezone(timezone.utc)
    except (OverflowError, ValueError):
        raise EvidenceProblem(code) from None


def class_name(value: str) -> bool:
    return len(value) <= 512 and all(
        part.replace("$", "_").isidentifier() for part in value.split(".")
    )


def module_options(
    entries: list[str], allowed_value: re.Pattern[str], issue: str
) -> dict[str, str]:
    values: dict[str, str] = {}
    for entry in entries:
        module, _, value = entry.partition("=")
        if not MODULE_NAME.fullmatch(module) or not allowed_value.fullmatch(value):
            raise EvidenceProblem(issue)
        if module in values:
            raise EvidenceProblem("duplicate_option", module=module)
        values[module] = value
    return values


def report_manifest(path: Path) -> dict:
    checked_stat(path, expect_dir=False)
    try:
        with path.open(encoding="utf-8") as source:
            manifest = json.load(source, object_pairs_hook=json_object)
    except (OSError, ValueError, RecursionError):
        raise EvidenceProblem("unreadable_manifest") from None
    if (
        not isinstance(manifest, dict)
        or type(manifest.get("version")) is not int
        or manifest["version"] != 1
        or not isinstance(manifest.get("modules"), dict)
    ):
        raise EvidenceProblem("invalid_manifest")
    return manifest


def checked_stat(path: Path, expect_dir: bool) -> stat.stat_result:
    try:
        info = path.lstat()
    except (OSError, ValueError):
        raise EvidenceProblem("missing_evidence_path") from None
    type_matches = stat.S_ISDIR(info.st_mode) if expect_dir else stat.S_ISREG(info.st_mode)
    if not type_matches or getattr(info, "st_file_attributes", 0) & stat.FILE_ATTRIBUTE_REPARSE_POINT:
        raise EvidenceProblem("unsafe_evidence_path")
    return info


def module_directory(root: Path, directory: object) -> Path:
    if not isinstance(directory, str):
        raise EvidenceProblem("invalid_report_directory")
    if directory == ".":
        return root
    for part in directory.split("/"):
        if part in ("", ".", "..") or part.endswith((".", " ")) or any(
            char in part for char in '\\/:*?"<>|'
        ) or any(ord(char) < 32 for char in part):
            raise EvidenceProblem("invalid_report_directory")
        root = root / part
        checked_stat(root, expect_dir=True)
    return root


def forbid_doctype(*_args: object) -> None:
    raise EvidenceProblem("xml_dtd_forbidden")


def parse_xml(data: bytes) -> ET.Element:
    # Reject declarations before expansion, including when the document uses UTF-16.
    tree = ET.TreeBuilder()
    parser = expat.ParserCreate()
    parser.StartDoctypeDeclHandler = forbid_doctype
    parser.ExternalEntityRefHandler = forbid_doctype
    parser.StartElementHandler = tree.start
    parser.EndElementHandler = tree.end
    try:
        parser.Parse(data, True)
        return tree.close()
    except (expat.ExpatError, LookupError, ValueError):
        raise EvidenceProblem("malformed_xml") from None


def check_counts(element: ET.Element, counted: Counter[str], *, required: bool) -> None:
    for key in REPORT_COUNTS:
        declared = element.get(key)
        if declared is None and not required:
            continue
        if declared is None or not COUNT.fullmatch(declared) or int(declared) != counted[key]:
            raise EvidenceProblem("xml_count_mismatch")


def collect_report(
    root: ET.Element,
    start: datetime,
    finish: datetime,
    cases: dict[tuple[str, str], str],
) -> Counter[str]:
    if root.tag == "testsuite":
        suites = [root]
    elif root.tag == "testsuites" and len(root) and all(child.tag == "testsuite" for child in root):
        suites = list(root)
    else:
        raise EvidenceProblem("invalid_xml_layout")

    total: Counter[str] = Counter()
    for suite in suites:
        suite_time = timestamp(suite.get("timestamp"), "invalid_suite_timestamp")
        if not start <= suite_time <= finish:
            raise EvidenceProblem("suite_outside_run_window")
        suite_counts: Counter[str] = Counter()
        for case in suite:
            if case.tag in ("properties", "system-out", "system-err"):
                continue
            if case.tag != "testcase":
                raise EvidenceProblem("invalid_xml_layout")
            owner, name = case.get("classname", ""), case.get("name", "")
            if not class_name(owner) or not name.strip():
                raise EvidenceProblem("invalid_testcase_identity")
            key = (owner, name)
            if key in cases:
                raise EvidenceProblem("duplicate_testcase")
            marks = [child.tag for child in case if child.tag not in ("system-out", "system-err")]
            if len(marks) > 1 or (marks and marks[0] not in RESULTS):
                raise EvidenceProblem("invalid_testcase_outcome")
            status = RESULTS[marks[0]] if marks else "passed"
            cases[key] = status
            suite_counts[status] += 1
            suite_counts["tests"] += 1
        if suite_counts["tests"] == 0:
            raise EvidenceProblem("empty_suite")
        check_counts(suite, suite_counts, required=True)
        total.update(suite_counts)
    if root.tag == "testsuites":
        check_counts(root, total, required=False)
    return total


def read_module(
    record: object,
    root: Path,
    start: datetime,
    finish: datetime,
    seen_files: set[tuple[int, int]],
) -> tuple[Counter[str], dict[tuple[str, str], str], int]:
    if not isinstance(record, dict) or not isinstance(record.get("reports"), dict):
        raise EvidenceProblem("invalid_module_manifest")
    reports = record["reports"]
    if not reports or any(
        not isinstance(digest, str) or not SHA256.fullmatch(digest) for digest in reports.values()
    ):
        raise EvidenceProblem("invalid_report_inventory")
    directory = module_directory(root, record.get("directory"))
    try:
        files = {
            path.name: path
            for path in directory.iterdir()
            if path.name.startswith("TEST-") and path.name.endswith(".xml")
        }
    except OSError:
        raise EvidenceProblem("unreadable_report_directory") from None
    if reports.keys() != files.keys():
        raise EvidenceProblem(
            "report_inventory_mismatch",
            missing=len(reports.keys() - files.keys()),
            unexpected=len(files.keys() - reports.keys()),
        )
    total: Counter[str] = Counter()
    cases: dict[tuple[str, str], str] = {}
    for index, name in enumerate(sorted(files), start=1):
        path = files[name]
        try:
            info = checked_stat(path, expect_dir=False)
            identity = (info.st_dev, info.st_ino)
            if identity in seen_files:
                raise EvidenceProblem("duplicate_report_file")
            seen_files.add(identity)
            data = path.read_bytes()
            if hashlib.sha256(data).hexdigest() != reports[name]:
                raise EvidenceProblem("report_hash_mismatch")
            total.update(collect_report(parse_xml(data), start, finish, cases))
        except OSError:
            raise EvidenceProblem("unreadable_report", report=index) from None
        except EvidenceProblem as error:
            raise EvidenceProblem(error.issue["code"], report=index) from None
    return total, cases, len(files)


def gradle_tasks(output: str) -> dict[str, str]:
    return {match[1]: match[2] or "EXECUTED" for match in re.finditer(
        r"^> Task (:[^\s]+)(?: ([A-Z-]+))?[ \t]*$", output, re.MULTILINE
    )}


# The Android aggregate schedules the Debug test task. Only the latter owns the XML.
TEST_PRODUCERS = {":virtual-display-server:test": ":virtual-display-server:testDebugUnitTest"}


def current_units(root: Path, tasks: list[str], output: str, start: datetime, finish: datetime,
                  targets: dict[str, list[str]] | None = None) -> dict:
    """Only read XML for requested tasks actually run by this Gradle invocation."""
    observed = gradle_tasks(output)
    modules = {}
    for task in tasks:
        producer = TEST_PRODUCERS.get(task, task)
        _, module, target = producer.split(":")
        state = observed.get(producer, "NOT-RUN")
        result = modules[module] = {"task": state}
        required = (targets or {}).get(module, [])
        issues = []
        if task != producer:
            result["producer"] = producer
            result["aggregate"] = observed.get(task, "NOT-RUN")
            if result["aggregate"] not in {"EXECUTED", "UP-TO-DATE", "FROM-CACHE"}:
                issues.append({"code": "aggregate_incomplete"})
            if state == "NOT-RUN":
                issues.append({"code": "missing_test_task"})
        if state not in ("EXECUTED", "FAILED"):
            if required:
                issues.append({"code": "targets_not_executed"})
            if issues:
                result["issues"] = issues
            continue
        directory = root / module / "build/test-results" / target
        counts = Counter()
        cases = {}
        try:
            checked_stat(directory, expect_dir=True)
            files = sorted(directory.glob("TEST-*.xml"))
            if not files:
                raise EvidenceProblem("missing_xml")
            for report in files:
                try:
                    checked_stat(report, expect_dir=False)
                    counts.update(collect_report(parse_xml(report.read_bytes()), start, finish, cases))
                except EvidenceProblem as error:
                    issues.append({"file": report.name, **error.issue})
        except EvidenceProblem as error:
            issues.append(error.issue)
        except OSError:
            issues.append({"code": "unreadable_report"})
        for spec in required:
            owner, _, method = spec.partition("#")
            outcomes = [value for (cls, name), value in cases.items()
                        if owner == cls and (not method or name == method)]
            if not outcomes:
                issues.append({"code": "missing_target_method" if method else "missing_target_class", "target": spec})
            elif all(value == "skipped" for value in outcomes):
                issues.append({"code": "target_all_skipped", "target": spec})
        result["counts"] = {key: counts[key] for key in REPORT_COUNTS}
        if issues:
            result["issues"] = issues
    return modules


def check_evidence(args: argparse.Namespace, result: dict) -> None:
    if not RUN_ID.fullmatch(args.run_id) or not SHA256.fullmatch(args.source_sha256):
        raise EvidenceProblem("invalid_expected_identity")
    start = timestamp(args.started_at, "invalid_expected_start")
    result.update(runId=args.run_id, sourceSha256=args.source_sha256, startedAt=start.isoformat())
    expected = module_options(args.module, COUNT, "invalid_module_expectation")
    allowed_skips = module_options(args.allow_skipped, COUNT, "invalid_skip_budget")
    if any(int(count) == 0 for count in expected.values()) or allowed_skips.keys() - expected.keys():
        raise EvidenceProblem("invalid_module_expectation")
    targets: dict[str, set[str]] = {module: set() for module in expected}
    for item in args.expect_class:
        module, _, owner = item.partition("=")
        if module not in expected or not class_name(owner):
            raise EvidenceProblem("invalid_class_expectation")
        if owner in targets[module]:
            raise EvidenceProblem("duplicate_class_expectation", module=module)
        targets[module].add(owner)

    manifest = report_manifest(args.manifest)
    if (
        args.run_id != manifest.get("runId")
        or args.source_sha256 != manifest.get("sourceSha256")
        or start != timestamp(manifest.get("startedAt"), "invalid_manifest_start")
    ):
        raise EvidenceProblem("run_identity_mismatch")
    finish = timestamp(manifest.get("finishedAt"), "invalid_manifest_finish")
    if finish < start:
        raise EvidenceProblem("invalid_run_window")
    result["finishedAt"] = finish.isoformat()
    modules = manifest["modules"]
    issues = result["issues"]
    for module in sorted(expected.keys() - modules.keys()):
        issues.append({"code": "missing_module", "module": module})
    if modules.keys() - expected.keys():
        issues.append({"code": "unexpected_modules", "count": len(modules.keys() - expected.keys())})
    checked_stat(args.reports_root, expect_dir=True)
    seen_files: set[tuple[int, int]] = set()
    for module in sorted(expected.keys() & modules.keys()):
        try:
            counts, cases, file_count = read_module(
                modules[module], args.reports_root, start, finish, seen_files
            )
        except EvidenceProblem as error:
            issues.append({"module": module, **error.issue})
            continue
        owners = {owner for owner, _ in cases}
        ran = {owner for (owner, _), status in cases.items() if status != "skipped"}
        result["modules"][module] = {
            "reports": file_count,
            "classes": len(owners),
            "executedClasses": len(ran),
            **{key: counts[key] for key in REPORT_COUNTS},
        }
        if len(owners) != int(expected[module]):
            issues.append({"code": "class_count_mismatch", "module": module, "expected": int(expected[module])})
        if not ran:
            issues.append({"code": "module_all_skipped", "module": module})
        if counts["failures"] or counts["errors"]:
            issues.append({"code": "test_failure_or_error", "module": module})
        if counts["skipped"] > int(allowed_skips.get(module, "0")):
            issues.append({"code": "skip_budget_exceeded", "module": module})
        for owner in sorted(targets[module] - ran):
            code = "target_all_skipped" if owner in owners else "missing_target_class"
            issues.append({"code": code, "module": module, "class": owner})


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, allow_abbrev=False)
    parser.add_argument("--manifest", type=Path, required=True, help="Version 1 run receipt")
    parser.add_argument("--reports-root", type=Path, required=True, help="Root for receipt's report directories")
    parser.add_argument("--run-id", required=True, help="Expected unique run ID")
    parser.add_argument("--source-sha256", required=True, help="Expected source snapshot manifest SHA-256")
    parser.add_argument("--started-at", required=True, help="Expected run start in ISO 8601 with UTC offset")
    parser.add_argument("--module", action="append", required=True, metavar="MODULE=CLASSES", help="Exact reported class count")
    parser.add_argument("--expect-class", action="append", default=[], metavar="MODULE=CLASS", help="Class required to have run")
    parser.add_argument("--allow-skipped", action="append", default=[], metavar="MODULE=COUNT", help="Per-module skip budget, default 0")
    args = parser.parse_args()
    result = {"version": 1, "modules": {}, "issues": []}
    try:
        check_evidence(args, result)
    except EvidenceProblem as error:
        result["issues"].append(error.issue)
    failed = bool(result["issues"])
    result["status"] = "rejected" if failed else "passed"
    print(json.dumps(result, indent=2))
    return int(failed)


if __name__ == "__main__":
    raise SystemExit(main())
