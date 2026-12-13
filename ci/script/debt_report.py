#!/usr/bin/env python3
"""Validate scanner evidence and report debt without publishing source details."""

from __future__ import annotations

import argparse
from bisect import bisect_left
from collections import Counter, defaultdict
from collections.abc import Iterable
from dataclasses import dataclass, field, replace
import difflib
import hashlib
import json
import os
from pathlib import Path, PurePosixPath
import re
import subprocess
import sys
import xml.etree.ElementTree as ET


SCANNERS = {"detekt", "ktlint", "lint"}
HASH = re.compile(r"[0-9a-f]{64}\Z")
TOKEN = re.compile(r"[A-Za-z0-9_][A-Za-z0-9_.:-]{0,159}\Z")
MODULE = re.compile(r"[A-Za-z0-9_][A-Za-z0-9_.-]{0,159}\Z")
LINT_METADATA = {"LintBaseline", "LintBaselineFixed", "LintBaselineIgnored"}
SCANNER_FAILURES = {"linterror", "lintwarning", "internalerror", "parsererror", "parseerror", "cannotparsefile"}
FUNCTION_COUNT_DETAIL = re.compile(
    r"File '([^'\r\n]+)' with '[0-9]+' functions detected\. Defined threshold inside files is set to '[0-9]+'"
)
SCAN_MIRROR = re.compile(r"(?:[A-Za-z]:)?/(?:[^/]+/)*mulin-ci-scan-[a-zA-Z0-9_-]+/sources")


class EvidenceError(Exception):
    """Carry fixed diagnostic codes, never scanner exception text or local paths."""


def digest(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def safe_path(value: str) -> str:
    if not isinstance(value, str):
        raise EvidenceError("invalid_source_path")
    value = value.replace("\\", "/")
    parts = value.split("/")
    if ":" in value or any(
        part in {"", "..", "."} or any(ord(char) < 32 or ord(char) == 127 for char in part) for part in parts
    ):
        raise EvidenceError("invalid_source_path")
    return "/".join(parts)


def token(value: str, pattern: re.Pattern = TOKEN) -> str:
    if not isinstance(value, str) or not pattern.fullmatch(value):
        raise EvidenceError("invalid_identifier")
    return value


class SourceTree:
    def __init__(self, root: Path, ref: str | None = None, *, require_commit: bool = False):
        self.root = root.resolve()
        self.ref = ref
        self.cache: dict[str, bytes] = {}
        self.text: dict[str, list[str] | None] = {}
        self.git_paths: set[str] | None = None
        if not self.root.is_dir():
            raise EvidenceError("source_root_unavailable")
        if ref:
            kind = "commit" if require_commit else "tree"
            self.ref = self.git("rev-parse", "--verify", "--end-of-options", f"{ref}^{{{kind}}}").decode("ascii").strip()

    def git(self, *args: str, data: bytes | None = None) -> bytes:
        result = subprocess.run(
            ["git", "-C", str(self.root), *args], input=data, capture_output=True, check=False,
            env={**os.environ, "GIT_NO_LAZY_FETCH": "1", "GIT_OPTIONAL_LOCKS": "0"},
        )
        if result.returncode:
            raise EvidenceError("git_evidence_unavailable")
        return result.stdout

    def paths_at_ref(self) -> set[str]:
        if self.git_paths is None:
            self.git_paths = set()
            for record in self.git("ls-tree", "-r", "-z", self.ref).split(b"\0"):
                if record:
                    header, path = record.split(b"\t", 1)
                    if header.startswith((b"100644 blob ", b"100755 blob ")):
                        self.git_paths.add(path.decode("utf-8", errors="surrogateescape"))
        return self.git_paths

    def preload(self, paths: Iterable[str]) -> None:
        if not self.ref:
            return
        names = sorted(self.paths_at_ref().intersection(paths) - self.cache.keys())
        if not names:
            return
        requests = "".join(f"{self.ref}:{path}\n" for path in names).encode("utf-8")
        data = self.git("cat-file", "--batch", data=requests)
        cursor = 0
        for path in names:
            end = data.index(b"\n", cursor)
            _, kind, size = data[cursor:end].split()
            cursor = end + 1
            end = cursor + int(size)
            if kind != b"blob" or data[end:end + 1] != b"\n":
                raise EvidenceError("git_blob_invalid")
            self.cache[path] = data[cursor:end]
            cursor = end + 1
        if cursor != len(data):
            raise EvidenceError("git_blob_invalid")

    def exists(self, path: str) -> bool:
        if self.ref:
            return path in self.paths_at_ref()
        target = self.root / path
        if not target.resolve().is_relative_to(self.root):
            raise EvidenceError("source_outside_root")
        return target.is_file()

    def read(self, path: str) -> bytes:
        path = safe_path(path)
        if path not in self.cache:
            if self.ref:
                self.preload({path})
            else:
                if not self.exists(path):
                    raise EvidenceError("source_unavailable")
                try:
                    self.cache[path] = (self.root / path).read_bytes()
                except OSError as error:
                    raise EvidenceError("source_unavailable") from error
        if path not in self.cache:
            raise EvidenceError("source_unavailable")
        return self.cache[path]

    def lines(self, path: str) -> list[str] | None:
        if path not in self.text:
            data = self.read(path)
            try:
                content = None if b"\0" in data else data.decode("utf-8-sig")
            except UnicodeError:
                content = None
            lines = re.split(r"\r\n|\n|\r", content) if content else []
            if lines and lines[-1] == "":
                lines.pop()
            self.text[path] = lines if content is not None else None
        return self.text[path]


@dataclass(frozen=True)
class Location:
    path: str | None
    line: int
    column: int
    eof: bool = False


@dataclass(frozen=True)
class Finding:
    scanner: str
    module: str
    rule: str
    locations: tuple[Location, ...]
    detail: str


@dataclass
class Snapshot:
    findings: list[Finding] = field(default_factory=list)
    metadata: Counter = field(default_factory=Counter)
    raw: int = 0
    reports: dict[tuple[str, str], str] = field(default_factory=dict)
    sources: dict[str, str] = field(default_factory=dict)
    report_sources: dict[tuple[str, str], set[str]] = field(default_factory=dict)
    diagnostics: set[str] = field(default_factory=set)


def report_location(raw: str, module: str, source_root: str | None) -> str | None:
    if not isinstance(raw, str) or not raw:
        raise EvidenceError("missing_finding_path")
    name = raw.replace("\\", "/")
    if name.startswith("$PROJECT_DIR$/"):
        return safe_path(name[len("$PROJECT_DIR$/"):])
    if name.startswith("/") or re.match(r"^[A-Za-z]:", name):
        if not source_root:
            raise EvidenceError("absolute_path_requires_source_root")
        root = str(source_root).replace("\\", "/").rstrip("/")
        folded = bool(re.match(r"^[A-Za-z]:", root))
        matches = name.lower().startswith(root.lower() + "/") if folded else name.startswith(root + "/")
        if not matches:
            return None
        name = name[len(root) + 1:]
    elif name.startswith(("src/", "build.gradle")):
        name = module + "/" + name
    return safe_path(name)


def integer(value: str | int | None, default: int = 0) -> int:
    if value is None:
        return default
    try:
        result = int(value)
    except (TypeError, ValueError) as error:
        raise EvidenceError("invalid_position") from error
    if result < 0:
        raise EvidenceError("invalid_position")
    return result


def finding_detail(scanner: str, rule: str, locations: tuple[Location, ...], message: str) -> str:
    if scanner == "detekt" and rule == "detekt.TooManyFunctions" and len(locations) == 1 and locations[0].path:
        match = FUNCTION_COUNT_DETAIL.fullmatch(message)
        if match:
            relative = locations[0].path
            reported = match[1].replace("\\", "/")
            suffix = "/" + relative
            mirror = reported.removesuffix(suffix)
            if (mirror != reported and SCAN_MIRROR.fullmatch(mirror)
                    and not {".", ".."}.intersection(mirror.split("/"))):
                message = message[:match.start(1)] + relative + message[match.end(1):]
    return digest(message.encode("utf-8"))


def parse_report(data: bytes, scanner: str, module: str, source_root: str | None) -> Snapshot:
    if not data.strip():
        raise EvidenceError("empty_report")
    markup = data.replace(b"\0", b"").upper()
    if b"<!DOCTYPE" in markup or b"<!ENTITY" in markup:
        raise EvidenceError("xml_declaration_not_allowed")
    try:
        root = ET.fromstring(data)
    except ET.ParseError as error:
        raise EvidenceError("invalid_report_xml") from error
    result = Snapshot()

    def location(node: ET.Element, raw_path: str) -> Location:
        return Location(report_location(raw_path, module, source_root), integer(node.get("line")), integer(node.get("column")))

    def finding(node: ET.Element, rule: str, locations: tuple[Location, ...]) -> None:
        result.raw += 1
        rule = token(rule)
        if re.split(r"[.:]", rule)[-1].replace("-", "").replace("_", "").lower() in SCANNER_FAILURES:
            raise EvidenceError("scanner_reported_failure")
        if scanner == "lint" and rule in LINT_METADATA:
            result.metadata[rule] += 1
            result.diagnostics.add("filtered_scan")
            return
        if not locations or any(item.line <= 0 or item.path is None for item in locations):
            result.diagnostics.add("finding_position_unknown")
        detail = finding_detail(scanner, rule, locations, node.get("message", ""))
        result.findings.append(Finding(scanner, module, rule, locations, detail))

    if scanner in {"detekt", "ktlint"}:
        if root.tag != "checkstyle" or not root.get("version"):
            raise EvidenceError("unexpected_report_format")
        for file_node in root:
            if file_node.tag != "file":
                raise EvidenceError("unexpected_checkstyle_element")
            for node in file_node:
                if node.tag != "error":
                    raise EvidenceError("unexpected_checkstyle_element")
                finding(node, node.get("source", ""), (location(node, file_node.get("name", "")),))
    else:
        if root.tag != "issues" or not root.get("format") or not root.get("by"):
            raise EvidenceError("unexpected_report_format")
        for node in root:
            if node.tag != "issue":
                raise EvidenceError("unexpected_lint_element")
            rule = node.get("id", "")
            if rule in LINT_METADATA:
                finding(node, rule, ())
            else:
                locations = tuple(location(item, item.get("file", "")) for item in node.findall("location"))
                finding(node, rule, locations)
    return result


def read_json(path: Path) -> dict:
    def object_from_pairs(pairs: list[tuple]) -> dict:
        result = dict(pairs)
        if len(result) != len(pairs):
            raise EvidenceError("duplicate_manifest_key")
        return result

    try:
        data = json.loads(path.read_text(encoding="utf-8-sig"), object_pairs_hook=object_from_pairs)
    except (OSError, ValueError) as error:
        raise EvidenceError("manifest_unreadable") from error
    if not isinstance(data, dict):
        raise EvidenceError("manifest_invalid")
    return data


def load_snapshot(path: Path, tree: SourceTree) -> Snapshot:
    manifest = read_json(path)
    if type(manifest.get("schema_version")) is not int or manifest["schema_version"] != 1:
        raise EvidenceError("manifest_version_invalid")
    if manifest.get("status") == "missing":
        raise EvidenceError("previous_snapshot_missing")
    if manifest.get("status") not in (None, "completed"):
        raise EvidenceError("scan_manifest_not_completed")
    entries = manifest.get("reports")
    if not isinstance(entries, list) or not entries:
        raise EvidenceError("reports_missing")
    expected = manifest.get("expected_reports")
    if not isinstance(expected, list) or not expected:
        raise EvidenceError("expected_reports_missing")
    try:
        expected_pairs = [(token(item["scanner"]), token(item["module"], MODULE)) for item in expected]
    except (KeyError, TypeError) as error:
        raise EvidenceError("expected_reports_invalid") from error
    if len(set(expected_pairs)) != len(expected_pairs) or any(item[0] not in SCANNERS for item in expected_pairs):
        raise EvidenceError("expected_reports_invalid")
    result = Snapshot()
    for entry in entries:
        if not isinstance(entry, dict):
            raise EvidenceError("report_entry_invalid")
        scanner = token(entry.get("scanner"))
        module = token(entry.get("module"), MODULE)
        if scanner not in SCANNERS:
            raise EvidenceError("scanner_invalid")
        pair = (scanner, module)
        if pair in result.reports:
            raise EvidenceError("duplicate_report")
        if entry.get("status") != "completed" or type(entry.get("exit_code")) is not int or entry["exit_code"] not in (0, 1):
            raise EvidenceError("scanner_not_completed")
        if entry.get("coverage") != "full":
            raise EvidenceError("scan_coverage_incomplete")
        config_hash = entry.get("config_sha256", "")
        report_hash = entry.get("sha256", "")
        if not isinstance(config_hash, str) or not HASH.fullmatch(config_hash) or not isinstance(report_hash, str) or not HASH.fullmatch(report_hash):
            raise EvidenceError("receipt_digest_invalid")
        sources = entry.get("source_files")
        if not isinstance(sources, dict) or not sources:
            raise EvidenceError("scan_sources_missing")
        normalized: dict[str, str] = {}
        for name, checksum in sources.items():
            name = safe_path(name)
            if name in normalized:
                raise EvidenceError("duplicate_covered_source")
            if not isinstance(checksum, str) or not HASH.fullmatch(checksum):
                raise EvidenceError("source_digest_mismatch")
            normalized[name] = checksum
        tree.preload(normalized.keys())
        for name, checksum in normalized.items():
            verified = result.sources.get(name)
            if verified is None:
                verified = digest(tree.read(name))
            if verified != checksum:
                raise EvidenceError("source_digest_mismatch")
        try:
            report_path = Path(entry["path"])
            if not report_path.is_absolute():
                report_path = path.parent / report_path
            data = report_path.read_bytes()
        except (KeyError, TypeError, OSError) as error:
            raise EvidenceError("report_missing") from error
        if digest(data) != report_hash:
            raise EvidenceError("report_digest_mismatch")
        source_root = entry.get("source_root", str(tree.root))
        if not isinstance(source_root, str) or not source_root:
            raise EvidenceError("invalid_report_source_root")
        parsed = parse_report(data, scanner, module, source_root)
        if "findings" in entry and (type(entry["findings"]) is not int or entry["findings"] != parsed.raw):
            raise EvidenceError("report_finding_count_mismatch")
        if entry["exit_code"] == 1 and not parsed.findings:
            raise EvidenceError("scanner_failed_without_findings")
        for finding in parsed.findings:
            checked = []
            for loc in finding.locations:
                if loc.path is not None:
                    if loc.path not in normalized:
                        raise EvidenceError("finding_outside_scan_coverage")
                    if loc.line:
                        lines = tree.lines(loc.path)
                        if (lines is not None and loc.line == len(lines) + 1 and loc.column == 1
                                and scanner == "ktlint" and finding.rule == "standard:no-consecutive-blank-lines"
                                and tree.read(loc.path).endswith(b"\n")):
                            loc = replace(loc, eof=True)
                        elif lines is None or loc.line > len(lines):
                            result.diagnostics.add("finding_position_out_of_range")
                            loc = replace(loc, line=0)
                checked.append(loc)
            result.findings.append(replace(finding, locations=tuple(checked)))
        result.reports[pair] = config_hash
        result.report_sources[pair] = set(normalized)
        result.sources.update(normalized)
        result.raw += parsed.raw
        result.metadata.update(parsed.metadata)
        result.diagnostics.update(parsed.diagnostics)
    if set(result.reports) != set(expected_pairs):
        raise EvidenceError("expected_reports_mismatch")
    return result


@dataclass
class FileMap:
    old_path: str | None
    identity: bool = False
    lines: dict[int, int] = field(default_factory=dict)
    changed: set[int] = field(default_factory=set)
    ambiguous: set[int] = field(default_factory=set)
    replaced_old: dict[int, tuple[int, int]] = field(default_factory=dict)


def line_map(old: list[str], new: list[str], old_path: str) -> FileMap:
    if old == new:
        return FileMap(old_path, identity=True)
    result = FileMap(old_path)
    old_counts, new_counts = Counter(old), Counter(new)
    opcodes = difflib.SequenceMatcher(a=old, b=new, autojunk=False).get_opcodes()
    aligned = Counter(text for tag, _, _, a, b in opcodes if tag == "equal" for text in new[a:b])
    unique_old = {text: index for index, text in enumerate(old, 1) if old_counts[text] == 1}
    for tag, i, j, a, b in opcodes:
        for index in range(a, b):
            text, line = new[index], index + 1
            if tag == "equal":
                if aligned[text] == old_counts[text] == new_counts[text]:
                    result.lines[line] = i + index - a + 1
                else:
                    result.ambiguous.add(line)
            else:
                result.changed.add(line)
                result.replaced_old[line] = (i + 1, j + 1)
                if old_counts[text] == new_counts[text] == 1:
                    result.lines[line] = unique_old[text]
                    result.changed.remove(line)
                elif old_counts[text]:
                    result.ambiguous.add(line)
    return result


def rename_maps(
    removed: set[str], added: set[str], previous: Snapshot, current: Snapshot,
    old_tree: SourceTree, new_tree: SourceTree,
) -> tuple[dict[str, str], dict[str, set[str]]]:
    old_by_hash = defaultdict(list)
    new_by_hash = defaultdict(list)
    for path in removed:
        old_by_hash[previous.sources[path]].append(path)
    for path in added:
        new_by_hash[current.sources[path]].append(path)
    renames, ambiguous = {}, defaultdict(set)
    for checksum, new_paths in new_by_hash.items():
        old_paths = old_by_hash[checksum]
        if len(old_paths) == len(new_paths) == 1:
            renames[new_paths[0]] = old_paths[0]
        elif old_paths:
            for path in new_paths:
                ambiguous[path].update(old_paths)

    remaining_old = removed - set(renames.values())
    old_by_suffix = defaultdict(list)
    for path in sorted(remaining_old):
        old_by_suffix[PurePosixPath(path).suffix].append(path)
    candidates = defaultdict(list)
    reverse = defaultdict(list)
    same_names = defaultdict(set)
    for path in sorted(added - renames.keys() - ambiguous.keys()):
        new_lines = new_tree.lines(path)
        for old_path in old_by_suffix[PurePosixPath(path).suffix]:
            if PurePosixPath(path).name == PurePosixPath(old_path).name:
                same_names[path].add(old_path)
            old_lines = old_tree.lines(old_path)
            if not old_lines or not new_lines:
                continue
            matcher = difflib.SequenceMatcher(a=old_lines, b=new_lines, autojunk=False)
            if matcher.real_quick_ratio() < 0.6 or matcher.quick_ratio() < 0.6:
                continue
            score = matcher.ratio()
            if score >= 0.6:
                candidates[path].append((score, old_path))
                reverse[old_path].append((score, path))
    for path, matches in sorted(candidates.items()):
        matches.sort(reverse=True)
        score, old = matches[0]
        tied = len(matches) > 1 and matches[1][0] == score
        claimed = sum(other >= score for other, _ in reverse[old]) > 1
        same_name = PurePosixPath(path).name == PurePosixPath(old).name
        if tied or claimed or (score < 0.8 and not same_name):
            ambiguous[path].update(old_path for _, old_path in matches)
        else:
            renames[path] = old
    for path in same_names.keys() - renames.keys():
        ambiguous[path].update(same_names[path])
    # A heavily edited move may leave no matching lines. Old debt in a deleted file makes that attribution uncertain.
    unmatched_old = remaining_old - set(renames.values())
    old_findings = defaultdict(set)
    for finding in previous.findings:
        for point in finding.locations:
            if point.path in unmatched_old:
                old_findings[finding.scanner, finding.rule, PurePosixPath(point.path).suffix].add(point.path)
    for finding in current.findings:
        for point in finding.locations:
            if point.path in added and point.path not in renames:
                candidates = old_findings.get((finding.scanner, finding.rule, PurePosixPath(point.path).suffix))
                if candidates:
                    ambiguous[point.path].update(candidates)
    return renames, ambiguous


def source_maps(previous: Snapshot, current: Snapshot, old_tree: SourceTree, new_tree: SourceTree) -> tuple[dict[str, FileMap], dict, dict[str, set[str]]]:
    old_paths, new_paths = set(previous.sources), set(current.sources)
    removed, added = old_paths - new_paths, new_paths - old_paths
    renames, ambiguous = rename_maps(removed, added, previous, current, old_tree, new_tree)
    maps, files = {}, []
    for path in sorted(new_paths):
        old_path = path if path in old_paths else renames.get(path)
        same_bytes = old_path is not None and previous.sources[old_path] == current.sources[path]
        if same_bytes:
            mapping = FileMap(old_path, identity=True)
        else:
            current_lines = new_tree.lines(path)
            if old_path is None:
                changed = set(range(1, len(current_lines or []) + 1))
                mapping = FileMap(None, changed=changed, ambiguous=changed if path in ambiguous else set())
            else:
                previous_lines = old_tree.lines(old_path)
                mapping = line_map(previous_lines, current_lines, old_path) if previous_lines is not None and current_lines is not None else FileMap(old_path)
        maps[path] = mapping
        if not same_bytes or old_path != path:
            status = "modified" if old_path == path else "renamed" if old_path else "added"
            files.append({"file_id": digest(path.encode()), "status": status, "changed_lines": len(mapping.changed)})
    deleted = removed - set(renames.values())
    files.extend({"file_id": digest(path.encode()), "status": "deleted", "changed_lines": 0} for path in sorted(deleted))
    return maps, {
        "files": len(files),
        "added_files": len(added - renames.keys()),
        "deleted_files": len(deleted),
        "renamed_files": len(renames),
        "ambiguous_renames": len(ambiguous),
        "changed_lines": sum(len(item.changed) for item in maps.values()),
        "covered_files": files,
    }, ambiguous


def finding_key(finding: Finding, locations: tuple[Location, ...] | None = None) -> tuple:
    return (finding.scanner, finding.module, finding.rule,
            finding.locations if locations is None else locations, finding.detail)


def coverage_changed(previous: Snapshot, current: Snapshot, old_tree: SourceTree, new_tree: SourceTree) -> bool:
    for pair in previous.report_sources.keys() & current.report_sources.keys():
        old_paths, new_paths = previous.report_sources[pair], current.report_sources[pair]
        if any(new_tree.exists(path) for path in old_paths - new_paths):
            return True
        if any(old_tree.exists(path) for path in new_paths - old_paths):
            return True
    return False


def compare(previous: Snapshot, current: Snapshot, old_tree: SourceTree, new_tree: SourceTree) -> tuple[dict, dict, set[str]]:
    maps, changes, ambiguous_renames = source_maps(previous, current, old_tree, new_tree)
    diagnostics = set()
    if previous.reports != current.reports:
        diagnostics.add("scanner_configuration_changed")
    if coverage_changed(previous, current, old_tree, new_tree):
        diagnostics.add("scanner_coverage_changed")
    if diagnostics or "filtered_scan" in previous.diagnostics | current.diagnostics:
        return {"introduced": 0, "persistent": 0, "resolved": 0,
                "unknown": len(current.findings), "unknown_previous": len(previous.findings)}, changes, diagnostics

    def positions_valid(finding: Finding) -> bool:
        return bool(finding.locations) and all(loc.path is not None and loc.line > 0 for loc in finding.locations)

    valid_previous = [item for item in previous.findings if positions_valid(item)]
    available = Counter(finding_key(item) for item in valid_previous)
    classified = Counter({"introduced": 0, "persistent": 0, "resolved": 0, "unknown": 0})
    unmatched = []
    for finding in current.findings:
        mapped = []
        uncertain = not positions_valid(finding)
        changed = False
        affected = []
        for loc in finding.locations:
            if loc.path is None:
                continue
            mapping = maps[loc.path]
            if loc.eof:
                # A terminal anchor has no physical source line to map across edits.
                if mapping.old_path == loc.path and previous.sources[loc.path] == current.sources[loc.path]:
                    mapped.append(loc)
                else:
                    uncertain = True
                continue
            if loc.line in mapping.ambiguous:
                uncertain = True
            old_line = loc.line if mapping.identity else mapping.lines.get(loc.line)
            if old_line is not None:
                mapped.append(Location(mapping.old_path, old_line, loc.column))
                affected.append((mapping.old_path, old_line, old_line + 1))
            elif loc.line in mapping.changed:
                changed = True
                if loc.line in mapping.replaced_old:
                    start, end = mapping.replaced_old[loc.line]
                    affected.append((mapping.old_path, start, end))
            else:
                uncertain = True
        key = finding_key(finding, tuple(mapped))
        if not uncertain and len(mapped) == len(finding.locations) and available[key]:
            available[key] -= 1
            classified["persistent"] += 1
        else:
            unmatched.append((finding, changed, uncertain, affected))

    remaining = defaultdict(list)
    for key, count in available.items():
        if count:
            scanner, _, rule, locations, _ = key
            for point in locations:
                remaining[scanner, rule, point.path].append((point.line, key))
    by_line = {key: sorted(points, key=lambda point: point[0]) for key, points in remaining.items()}
    line_numbers = {key: [line for line, _ in points] for key, points in by_line.items()}
    uncertain_previous = {key for key, count in available.items() if count and any(loc.eof for loc in key[3])}
    for finding, changed, uncertain, affected in unmatched:
        related = set()
        for path, start, end in affected:
            index = (finding.scanner, finding.rule, path)
            if index in by_line:
                first = bisect_left(line_numbers[index], start)
                last = bisect_left(line_numbers[index], end)
                related.update(key for _, key in by_line[index][first:last])
        if uncertain or not changed or related:
            classified["unknown"] += 1
            uncertain_previous.update(related)
            if uncertain:
                for location in finding.locations:
                    if location.path is None:
                        continue
                    paths = ambiguous_renames.get(location.path) or {maps[location.path].old_path}
                    for old_path in paths:
                        uncertain_previous.update(key for _, key in by_line.get((finding.scanner, finding.rule, old_path), []))
        else:
            classified["introduced"] += 1
    classified["resolved"] = sum(count for key, count in available.items() if key not in uncertain_previous)
    classified["unknown_previous"] = len(previous.findings) - len(valid_previous) + sum(available[key] for key in uncertain_previous)
    return dict(classified), changes, diagnostics


def inventory(snapshot: Snapshot) -> dict:
    by_scanner, by_module, by_rule = Counter(), Counter(), Counter()
    lines = defaultdict(Counter)
    for finding in snapshot.findings:
        by_scanner[finding.scanner] += 1
        by_module[finding.module] += 1
        by_rule[finding.scanner + ":" + finding.rule] += 1
        for physical_line in {(loc.path, loc.line) for loc in finding.locations
                              if loc.path is not None and loc.line > 0 and not loc.eof}:
            lines[physical_line][finding.scanner] += 1
    groups = Counter((item.scanner, item.module, item.rule) for item in snapshot.findings)
    return {
        "raw_total": snapshot.raw,
        "total": len(snapshot.findings),
        "metadata_total": sum(snapshot.metadata.values()),
        "metadata": dict(sorted(snapshot.metadata.items())),
        "reports": len(snapshot.reports),
        "analyzed_files": len(snapshot.sources),
        "by_scanner": dict(sorted(by_scanner.items())),
        "by_module": dict(sorted(by_module.items())),
        "by_rule": dict(sorted(by_rule.items())),
        "overlap": {
            "located_lines": len(lines),
            "multiple_findings_lines": sum(sum(counts.values()) > 1 for counts in lines.values()),
            "cross_scanner_lines": sum(len(counts) > 1 for counts in lines.values()),
            "additional_findings_on_shared_lines": sum(sum(counts.values()) - 1 for counts in lines.values()),
        },
        "groups": [
            {"id": digest((scanner + "\0" + module + "\0" + rule).encode()), "scanner": scanner, "module": module, "rule": rule, "count": count}
            for (scanner, module, rule), count in sorted(groups.items(), key=lambda pair: (-pair[1], pair[0]))
        ],
    }


def distribution_delta(current: dict, previous: dict) -> dict:
    return {key: current.get(key, 0) - previous.get(key, 0) for key in sorted(current.keys() | previous.keys())}


def scope_digest(snapshot: Snapshot) -> str:
    scope = [[scanner, module, config] for (scanner, module), config in sorted(snapshot.reports.items())]
    return digest(json.dumps(scope, separators=(",", ":")).encode("ascii"))


def safe_summary(report: dict) -> dict:
    current = report["current"]
    previous = report["previous"]
    classification = report["classification"] or {}
    return {
        "schema_version": 1,
        "gate": report["gate"],
        "counts": {
            "current": current["total"] if current is not None else None,
            "previous": previous["total"] if previous is not None else None,
            **{name: classification.get(name) for name in ("introduced", "persistent", "resolved", "unknown")},
        },
        "by_rule": current["by_rule"] if current is not None else {},
        "by_module": current["by_module"] if current is not None else {},
        "overlap": current["overlap"] if current is not None else None,
    }


def prior_inventory(summary: dict, current_scope: str | None) -> tuple[dict, bool]:
    if type(summary.get("schema_version")) is not int or summary["schema_version"] != 1:
        raise EvidenceError("previous_summary_invalid")
    counts = summary.get("counts")
    if not isinstance(counts, dict) or type(counts.get("current")) is not int or counts["current"] < 0:
        raise EvidenceError("previous_summary_invalid")
    old = {"total": counts["current"]}
    for key in ("by_module", "by_rule"):
        group = summary.get(key)
        if not isinstance(group, dict) or any(not TOKEN.fullmatch(name) or type(count) is not int or count <= 0 for name, count in group.items()):
            raise EvidenceError("previous_summary_invalid")
        if sum(group.values()) != old["total"]:
            raise EvidenceError("previous_summary_invalid")
        old[key] = group
    gate = summary.get("gate")
    comparable = current_scope is not None and isinstance(gate, dict) and gate.get("scope_sha256") == current_scope
    return old, comparable


def git_change_counts(tree: SourceTree, base: str) -> dict:
    records = iter(tree.git("diff", "--no-ext-diff", "--name-status", "-z", "--find-renames", base, "--").split(b"\0"))
    counts = Counter()
    for record in records:
        if not record:
            break
        counts[record[:1].decode("ascii")] += 1
        next(records)
        if record[:1] in (b"R", b"C"):
            next(records)
    return {"tracked_files": sum(counts.values()), "added": counts["A"], "deleted": counts["D"], "renamed": counts["R"]}


def markdown(report: dict) -> str:
    gate = report["gate"]
    lines = ["# Technical debt", "", f"Gate **{gate['status']}** (exit {gate['exit_code']}).", ""]
    current = report["current"]
    if current is not None:
        lines.extend([f"Found {current['raw_total']} raw entries, including {current['total']} debt findings and {current['metadata_total']} scanner notices.", ""])
        previous = report["previous"]
        if previous is not None:
            lines.extend([f"The previous snapshot contained {previous['total']} debt findings.", ""])
        if report["delta"]:
            lines.extend([f"Net debt change **{report['delta']['total']:+d}**.", ""])
        if report["classification"]:
            lines.extend(["| Attribution | Findings |", "| --- | ---: |"])
            for name, count in report["classification"].items():
                lines.append(f"| {name.replace('_', ' ')} | {count} |")
            lines.append("")
        if report["changes"]:
            changes = report["changes"]
            lines.extend([f"The scan covered {changes['files']} changed files and {changes['changed_lines']} changed current lines. It mapped {changes['renamed_files']} renames.", ""])
        for title, name in [("Scanner", "by_scanner"), ("Module", "by_module"), ("Rule", "by_rule")]:
            delta = (report["delta"] or {}).get(name)
            keys = current[name].keys() | (delta.keys() if delta is not None else set())
            lines.extend([f"| {title} | Findings |" + (" Net change |" if delta is not None else ""),
                          "| --- | ---: |" + (" ---: |" if delta is not None else "")])
            for key in sorted(keys, key=lambda key: (-current[name].get(key, 0), key)):
                row = f"| {key} | {current[name].get(key, 0)} |"
                if delta is not None:
                    row += f" {delta.get(key, 0):+d} |"
                lines.append(row)
            lines.append("")
        overlap = current["overlap"]
        lines.extend([f"{overlap['multiple_findings_lines']} physical lines contain multiple findings, of which {overlap['cross_scanner_lines']} contain findings from more than one scanner.", ""])
    if report["diagnostics"]:
        lines.extend(["The evidence has these diagnostics.", ""])
        lines.extend(f"- `{code}`" for code in report["diagnostics"])
        lines.append("")
    lines.extend(["Existing full scanner and debt-cap checks remain required.", ""])
    return "\n".join(lines)


def run(args: argparse.Namespace) -> dict:
    result = {
        "schema_version": 1, "gate": {"status": "unknown", "exit_code": 2}, "current": None,
        "previous": None, "delta": None, "classification": None, "changes": None, "diagnostics": [],
    }
    diagnostics = set()
    try:
        tree = SourceTree(Path(args.root))
        pinned = None
        if args.head:
            pinned = SourceTree(tree.root, args.head, require_commit=True)
            if pinned.ref != SourceTree(tree.root, "HEAD", require_commit=True).ref:
                raise EvidenceError("head_does_not_match_checkout")
        current = load_snapshot(Path(args.current), tree)
        if pinned:
            dirty = tree.git("diff", "--no-ext-diff", "--name-only", "-z", pinned.ref, "--").split(b"\0")
            if current.sources.keys() & {path.decode("utf-8", errors="surrogateescape") for path in dirty} or current.sources.keys() - pinned.paths_at_ref():
                raise EvidenceError("checked_out_sources_differ_from_head")
        result["current"] = inventory(current)
        if "filtered_scan" not in current.diagnostics:
            result["gate"]["scope_sha256"] = scope_digest(current)
        diagnostics.update(current.diagnostics)
        comparable = False
        if args.previous:
            if not args.base_root and not args.git_base:
                raise EvidenceError("previous_source_snapshot_missing")
            old_tree = SourceTree(Path(args.base_root or args.root), args.git_base)
            previous = load_snapshot(Path(args.previous), old_tree)
            result["previous"] = inventory(previous)
            diagnostics.update(previous.diagnostics)
            classification, changes, extra = compare(previous, current, old_tree, tree)
            if args.git_base:
                changes["git_diff"] = git_change_counts(tree, old_tree.ref)
            result["classification"], result["changes"] = classification, changes
            diagnostics.update(extra)
            if "scanner_coverage_changed" in extra:
                result["gate"].pop("scope_sha256", None)
            if classification["unknown"] or classification["unknown_previous"]:
                diagnostics.add("attribution_unknown")
            comparable = not extra and "filtered_scan" not in diagnostics
        elif args.previous_summary:
            scope = result["gate"].get("scope_sha256")
            result["previous"], comparable = prior_inventory(read_json(Path(args.previous_summary)), scope)
            if not comparable:
                diagnostics.add("summary_scope_unverified")
            diagnostics.add("summary_history_not_attribution_evidence")
        else:
            diagnostics.add("previous_snapshot_missing")
        if comparable:
            old = result["previous"]
            result["delta"] = {
                key: result["current"][key] - old[key]
                for key in ("raw_total", "total", "metadata_total") if key in old
            }
            for key in ("by_scanner", "by_module", "by_rule"):
                if key in old:
                    result["delta"][key] = distribution_delta(result["current"][key], old[key])
        if not diagnostics:
            introduced = result["classification"]["introduced"]
            result["gate"].update(status="fail" if introduced else "pass", exit_code=1 if introduced else 0)
    except EvidenceError as error:
        diagnostics.add(str(error))
    except (OSError, TypeError, ValueError, KeyError, StopIteration, RuntimeError):
        diagnostics.add("invalid_evidence_structure")
    result["diagnostics"] = sorted(diagnostics)
    return result


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--current", required=True)
    history = parser.add_mutually_exclusive_group()
    history.add_argument("--previous")
    history.add_argument("--previous-summary")
    parser.add_argument("--root", "--repo", default=str(Path(__file__).resolve().parents[2]))
    sources = parser.add_mutually_exclusive_group()
    sources.add_argument("--base-root")
    sources.add_argument("--git-base", "--base")
    parser.add_argument("--head")
    parser.add_argument("--json")
    parser.add_argument("--markdown")
    parser.add_argument("--details-json")
    parser.add_argument("--output-dir")
    parser.add_argument("--inventory", action="store_true", help="produce current inventory without a history gate")
    args = parser.parse_args(argv)
    if args.output_dir:
        args.json = args.json or str(Path(args.output_dir) / "debt.json")
        args.markdown = args.markdown or str(Path(args.output_dir) / "debt.md")
    if not args.json or not args.markdown:
        parser.error("provide --json and --markdown, or --output-dir")
    if args.inventory and (args.previous or args.previous_summary):
        parser.error("--inventory cannot be used with history")
    paths = [Path(value).resolve() for value in (args.json, args.markdown, args.details_json) if value]
    if len(set(paths)) != len(paths):
        parser.error("output paths must be distinct")
    result = run(args)
    outputs = [(args.json, json.dumps(safe_summary(result), indent=2, ensure_ascii=True) + "\n"),
               (args.markdown, markdown(result))]
    if args.details_json:
        outputs.append((args.details_json, json.dumps(result, indent=2, ensure_ascii=True) + "\n"))
    try:
        for target, text in outputs:
            path = Path(target)
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(text, encoding="utf-8", newline="\n")
    except OSError:
        print("debt_report: output_write_failed", file=sys.stderr)
        return 2
    print(f"debt_report: {result['gate']['status']} (exit {result['gate']['exit_code']})")
    return result["gate"]["exit_code"]


if __name__ == "__main__":
    sys.exit(main())
