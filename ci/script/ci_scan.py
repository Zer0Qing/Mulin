#!/usr/bin/env python3
"""Produce comparable, baseline-free Kotlin scanner evidence from two source trees."""

import argparse
import hashlib
import json
import os
import re
import subprocess
import sys
import tempfile
import time
import tomllib
import xml.etree.ElementTree as ET
from dataclasses import dataclass
from pathlib import Path


SCANNERS = ("detekt", "ktlint")
KTLINT_ENGINES = {"12.1.1": "1.0.1"}
MAIN_CLASSES = {
    "detekt": "io.gitlab.arturbosch.detekt.cli.Main",
    "ktlint": "com.pinterest.ktlint.Main",
}
WRAPPER_FILES = (
    "gradle/wrapper/gradle-wrapper.jar",
    "gradle/wrapper/gradle-wrapper.properties",
    "gradlew.bat" if os.name == "nt" else "gradlew",
)
SETTINGS_TOKEN = re.compile(
    r'//[^\n]*|/\*.*?\*/|""".*?"""|"(?:\\.|[^"\\])*"|\w+|[^\s]', re.DOTALL
)
MODULE_TOKEN = re.compile(r'":([a-zA-Z0-9][a-zA-Z0-9_-]*)"')
DETEKT_STATISTICS = (
    "\nconsole-reports:\n"
    "  active: true\n"
    "  exclude: ['ComplexityReport', 'NotificationReport', 'FindingsReport', "
    "'FileBasedFindingsReport', 'LiteFindingsReport']\n"
)
TIMEOUT_SECONDS = 900


class ScanError(Exception):
    """A fixed diagnostic code safe to include in the scan summary."""


@dataclass
class Snapshot:
    root: Path
    modules: dict[str, dict[str, str]]
    detekt_config: bytes
    editorconfigs: dict[str, bytes]
    versions: dict[str, str]


def sha256(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def encode_json(value: object) -> bytes:
    return (json.dumps(value, sort_keys=True, ensure_ascii=False, indent=2) + "\n").encode("utf-8")


def write_atomic(path: Path, data: bytes) -> None:
    if path.parent.resolve() != path.parent:
        raise OSError("Linked output directory")
    path.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.NamedTemporaryFile(dir=path.parent, delete=False) as pending:
        pending_path = Path(pending.name)
        try:
            pending.write(data)
            pending.close()
            pending_path.replace(path)
        finally:
            pending_path.unlink(missing_ok=True)


def read_source(root: Path, relative: str) -> bytes:
    path = root / relative
    if path.resolve() != path or not path.is_file():
        raise ScanError("invalid_snapshot_input")
    return path.read_bytes()


def enabled_modules(settings: str) -> list[str]:
    tokens = [token for token in SETTINGS_TOKEN.findall(settings) if not token.startswith(("//", "/*"))]
    names = []
    depth = 0
    index = 0
    while index < len(tokens):
        token = tokens[index]
        if token in ("includeBuild", "includeFlat", "projectDir", "apply", "setProjectDir"):
            raise ScanError("unsupported_module_settings")
        if depth == 0 and token in ("if", "else", "when", "for", "while", "do", "fun", "val", "var", "project"):
            raise ScanError("unsupported_module_settings")
        if token == "{":
            depth += 1
        elif token == "}":
            depth -= 1
        elif token == "include":
            if depth or tokens[index + 1:index + 2] != ["("]:
                raise ScanError("unsupported_module_settings")
            index += 2
            while index < len(tokens):
                match = MODULE_TOKEN.fullmatch(tokens[index])
                if not match or match[1] in names:
                    raise ScanError("unsupported_module_settings")
                names.append(match[1])
                index += 1
                if tokens[index:index + 1] != [","]:
                    break
                index += 1
                if tokens[index:index + 1] == [")"]:
                    break
            if tokens[index:index + 1] != [")"]:
                raise ScanError("unsupported_module_settings")
        index += 1
    if not names or depth:
        raise ScanError("unsupported_module_settings")
    return sorted(names)


def discover(root: Path) -> Snapshot:
    names = enabled_modules(read_source(root, "settings.gradle.kts").decode("utf-8-sig"))
    modules: dict[str, dict[str, str]] = {name: {} for name in names}
    for name in names:
        read_source(root, f"{name}/build.gradle.kts")

    editorconfigs = {".editorconfig": read_source(root, ".editorconfig")}
    root_config = re.split(r"(?m)^[ \t]*\[", editorconfigs[".editorconfig"].decode("utf-8-sig"), maxsplit=1)[0]
    if not re.search(r"(?mi)^\s*root\s*=\s*true\s*(?:[#;].*)?$", root_config):
        raise ScanError("unbounded_editorconfig")

    def walk_error(error: OSError) -> None:
        raise error

    for directory, subdirectories, filenames in os.walk(root, onerror=walk_error):
        parent = Path(directory).relative_to(root)
        module = parent.parts[0] if parent.parts else None
        # Gradle places mutable products here. All other source-set paths are discovered.
        if not parent.parts or (module in modules and len(parent.parts) == 1):
            subdirectories[:] = [name for name in subdirectories if name not in {".git", ".gradle", ".kotlin", "build"}]
        for name in subdirectories:
            child = root / parent / name
            if child.resolve() != child:
                raise ScanError("linked_source_directory")
        for name in sorted(filenames):
            relative = (parent / name).as_posix()
            if name == ".editorconfig" and module in modules:
                editorconfigs[relative] = read_source(root, relative)
            if not name.endswith(".kt"):
                continue
            if module not in modules:
                raise ScanError("kotlin_outside_enabled_modules")
            if "\\" in relative or any(ord(char) < 32 for char in relative):
                raise ScanError("invalid_source_path")
            modules[module][relative] = sha256(read_source(root, relative))

    if not any(modules.values()):
        raise ScanError("no_kotlin_sources")
    catalog = tomllib.loads(read_source(root, "gradle/libs.versions.toml").decode("utf-8-sig"))
    try:
        detekt = catalog["versions"]["detekt"]
        ktlint = KTLINT_ENGINES[catalog["versions"]["ktlint"]]
    except (KeyError, TypeError) as error:
        raise ScanError("unsupported_scanner_versions") from error
    if detekt != "1.23.8":
        raise ScanError("unsupported_scanner_versions")
    detekt_config = read_source(root, "detekt.yml")
    if re.search(rb"(?m)^console-reports\s*:", detekt_config):
        raise ScanError("unsupported_detekt_console_config")
    return Snapshot(root, modules, detekt_config, editorconfigs, {"detekt": detekt, "ktlint": ktlint})


def snapshot_manifest(snapshot: Snapshot) -> dict:
    return {
        "schema_version": 1,
        "modules": [
            {"module": module, "source_file_count": len(files)} for module, files in snapshot.modules.items()
        ],
        "expected_reports": [
            {"scanner": scanner, "module": module}
            for module, files in snapshot.modules.items() if files for scanner in SCANNERS
        ],
        "reports": [],
    }


def stage_sources(snapshot: Snapshot, mirror: Path) -> dict[str, str]:
    owners = {}
    for relative, data in snapshot.editorconfigs.items():
        write_atomic(mirror / relative, data)
    for module, files in snapshot.modules.items():
        for relative, expected_hash in files.items():
            data = read_source(snapshot.root, relative)
            if sha256(data) != expected_hash:
                raise ScanError("source_changed_during_snapshot")
            destination = mirror / relative
            destination.parent.mkdir(parents=True, exist_ok=True)
            destination.write_bytes(data)
            owners[relative] = module
    return owners


def run_process(
    command: list[str], working_dir: Path, env: dict[str, str], *, input_text: str | None = None,
) -> subprocess.CompletedProcess[str]:
    return subprocess.run(
        command, cwd=working_dir, env=env, input=input_text,
        stdin=subprocess.DEVNULL if input_text is None else None, stdout=subprocess.PIPE,
        stderr=subprocess.STDOUT, timeout=TIMEOUT_SECONDS, check=False, encoding="utf-8", errors="replace",
    )


def resolve_scanners(snapshot: Snapshot, project: Path, offline: bool, env: dict[str, str]) -> dict[str, list[Path]]:
    for relative in WRAPPER_FILES:
        write_atomic(project / relative, read_source(snapshot.root, relative))
    write_atomic(project / "settings.gradle", b"rootProject.name = 'ci-kotlin-scanners'\n")
    build_script = Path(__file__).with_name("ci_scan.gradle")
    write_atomic(project / "build.gradle", build_script.read_bytes())
    wrapper = ["cmd.exe", "/d", "/c", "gradlew.bat"] if os.name == "nt" else ["sh", "./gradlew"]
    options = ["--quiet", "--console=plain", "--no-build-cache", "--no-configuration-cache"]
    if offline:
        options.append("--offline")
    result = run_process(wrapper + options + [
        f"-PscanDetekt={snapshot.versions['detekt']}", f"-PscanKtlint={snapshot.versions['ktlint']}",
        "resolveScannerClasspaths",
    ], project, env)
    if result.returncode != 0:
        raise ScanError("gradle_resolution_failed")
    classpaths = {}
    for scanner in SCANNERS:
        files = [Path(line) for line in (project / "receipts" / f"{scanner}.classpath").read_text(encoding="utf-8").splitlines()]
        if not files or any(not path.is_absolute() or path.suffix != ".jar" or not path.is_file() for path in files):
            raise ScanError("invalid_scanner_classpath")
        classpaths[scanner] = files
    return classpaths


def scanner_resolution_key(snapshot: Snapshot) -> str:
    return sha256(encode_json({
        "versions": snapshot.versions,
        "wrapper": {relative: sha256(read_source(snapshot.root, relative)) for relative in WRAPPER_FILES},
    }))


def parse_reports(raw: Path, mirror: Path, owners: dict[str, str], scanner: str) -> tuple[dict[str, ET.Element], int]:
    data = raw.read_bytes()
    if b"<!DOCTYPE" in data or b"<!ENTITY" in data:
        raise ScanError("invalid_checkstyle")
    report = ET.fromstring(data)
    if report.tag != "checkstyle":
        raise ScanError("invalid_checkstyle")
    partition = {module: ET.Element("checkstyle", report.attrib) for module in dict.fromkeys(owners.values())}
    count = 0
    reported_files = set()
    for file in report:
        raw_path = file.get("name", "").replace("\\", "/")
        path = Path(raw_path)
        if path.is_absolute():
            try:
                relative = path.relative_to(mirror).as_posix()
            except ValueError as error:
                raise ScanError("unexpected_report_file") from error
        else:
            relative = path.as_posix()
        if file.tag != "file" or relative not in owners or relative in reported_files:
            raise ScanError("unexpected_report_file")
        reported_files.add(relative)
        for finding in file:
            rule = finding.get("source", "")
            prefix_ok = rule.startswith("detekt.") if scanner == "detekt" else ":" in rule
            if finding.tag != "error" or len(finding) or not prefix_ok:
                raise ScanError("scanner_reported_diagnostic")
            count += 1
        # The analyzer findings are retained while paths are made independent of the mirror.
        file.set("name", relative)
        partition[owners[relative]].append(file)
    return partition, count


def scanner_config_hash(
    snapshot: Snapshot, scanner: str, classpath: list[Path], settings: bytes, options: list[str],
) -> str:
    config_hashes = {"detekt.yml": sha256(settings)} if scanner == "detekt" else {
        path: sha256(data) for path, data in snapshot.editorconfigs.items()
    }
    with (Path(__file__).with_name("ci_scan.gradle")).open("rb") as build:
        resolver_hash = hashlib.file_digest(build, "sha256").hexdigest()
    artifact_hashes = []
    for path in classpath:
        with path.open("rb") as artifact:
            artifact_hashes.append([path.name, hashlib.file_digest(artifact, "sha256").hexdigest()])
    return sha256(encode_json({
        "artifacts": artifact_hashes, "configs": config_hashes, "scanner": scanner,
        "version": snapshot.versions[scanner], "resolver_sha256": resolver_hash,
        "scope": "all-discovered-module-kt-syntax-v1", "baseline": "disabled", "format": "checkstyle",
        "engine_options": options,
    }))


def scan_tool(
    snapshot: Snapshot, scanner: str, classpath: list[Path], mirror: Path, owners: dict[str, str], env: dict[str, str],
) -> tuple[dict[str, ET.Element], str, int]:
    raw = mirror.parent / f"{scanner}.xml"
    settings = snapshot.detekt_config + DETEKT_STATISTICS.encode("utf-8")
    if scanner == "detekt":
        config = mirror.parent / "detekt-scan.yml"
        config.write_bytes(settings)
        options = [
            "--input", ".", "--base-path", ".", "--build-upon-default-config",
            "--config", "../detekt-scan.yml", "--report", "xml:../detekt.xml",
        ]
        findings_code = 2
    else:
        # The mirror contains only the inventoried Kotlin sources and their configuration.
        options = [
            "--relative", "--log-level=debug", "--reporter=checkstyle,output=../ktlint.xml", ".",
        ]
        findings_code = 1
    java_home = env.get("JAVA_HOME")
    java = str(Path(java_home) / "bin" / ("java.exe" if os.name == "nt" else "java")) if java_home else "java"
    result = run_process([
        java, "-Xmx4g", "-XX:ActiveProcessorCount=4", "-Dfile.encoding=UTF-8", "-Duser.language=en", "-Duser.country=US",
        "-cp", os.pathsep.join(map(str, classpath)), MAIN_CLASSES[scanner], *options,
    ], mirror, env)
    if result.returncode not in {0, findings_code}:
        raise ScanError("scanner_execution_failed")
    if not raw.is_file():
        raise ScanError("missing_checkstyle")
    reports, count = parse_reports(raw, mirror, owners, scanner)
    if scanner == "detekt":
        counts = re.findall(r"(?m)^\s*- number of kt files: (\d+)\s*$", result.stdout)
        complete = counts == [str(len(owners))]
        consistent = result.returncode == 0 or count > 0
    else:
        counts = re.findall(r"Finished processing in \d+ms / (\d+) file\(s\) scanned / (\d+) error\(s\) found", result.stdout)
        complete = counts == [(str(len(owners)), str(count))]
        consistent = result.returncode == (findings_code if count else 0)
    if not complete or not consistent:
        raise ScanError("incomplete_scanner_evidence")
    if any(sha256(read_source(mirror, path)) != snapshot.modules[module][path] for path, module in owners.items()):
        raise ScanError("scanner_source_changed")
    return reports, scanner_config_hash(snapshot, scanner, classpath, settings, options), result.returncode


def failure_code(error: Exception) -> str:
    if isinstance(error, ScanError):
        return str(error)
    if isinstance(error, subprocess.TimeoutExpired):
        return "scan_timeout"
    if isinstance(error, ET.ParseError):
        return "invalid_checkstyle"
    if isinstance(error, (UnicodeError, tomllib.TOMLDecodeError)):
        return "invalid_snapshot_config"
    return "scan_io_failure"


SCAN_FAILURES = (ScanError, OSError, UnicodeError, tomllib.TOMLDecodeError, ET.ParseError, subprocess.TimeoutExpired)


def scan_snapshot(
    root: Path | None, label: str, out: Path, offline: bool, resolved: dict[str, dict[str, list[Path]]],
) -> dict:
    manifest = {"schema_version": 1, "status": "missing" if root is None else "failed", "reports": []}
    if root is None:
        manifest["diagnostic"] = "missing_history"
        return manifest
    try:
        snapshot = discover(root)
        manifest.update(snapshot_manifest(snapshot))
        with tempfile.TemporaryDirectory(prefix="mulin-ci-scan-") as directory:
            scratch = Path(directory).resolve()
            mirror = scratch / "sources"
            owners = stage_sources(snapshot, mirror)
            env = os.environ.copy()
            key = scanner_resolution_key(snapshot)
            if key not in resolved:
                resolved[key] = resolve_scanners(snapshot, scratch / "project", offline, env)
            classpaths = resolved[key]
            for scanner in SCANNERS:
                started = time.monotonic()
                try:
                    reports, config_hash, tool_exit = scan_tool(snapshot, scanner, classpaths[scanner], mirror, owners, env)
                    for module, report in reports.items():
                        relative = f"{label}/{module}/{scanner}.xml"
                        xml = ET.tostring(report, encoding="utf-8", xml_declaration=True) + b"\n"
                        write_atomic(out / relative, xml)
                        findings = sum(len(file) for file in report)
                        manifest["reports"].append({
                            "scanner": scanner, "module": module, "path": relative, "sha256": sha256(xml),
                            "status": "completed", "exit_code": int(findings > 0), "coverage": "full",
                            "config_sha256": config_hash, "source_files": snapshot.modules[module], "findings": findings,
                        })
                    summary = {"status": "completed", "tool_exit": tool_exit}
                except SCAN_FAILURES as error:
                    summary = {"status": "failed", "diagnostic": failure_code(error)}
                summary["seconds"] = round(time.monotonic() - started, 3)
                manifest.setdefault("scanners", {})[scanner] = summary
    except SCAN_FAILURES as error:
        manifest["diagnostic"] = failure_code(error)
    present = {(item["scanner"], item["module"]) for item in manifest["reports"]}
    for expected in manifest.get("expected_reports", []):
        if (expected["scanner"], expected["module"]) not in present:
            manifest["reports"].append({**expected, "status": "failed", "coverage": "incomplete"})
    if manifest.get("scanners") and all(item["status"] == "completed" for item in manifest["scanners"].values()):
        if len(manifest["scanners"]) == len(SCANNERS) and "diagnostic" not in manifest:
            manifest["status"] = "completed"
    return manifest


def produce(roots: dict[str, Path | None], out: Path, offline: bool) -> int:
    pending = encode_json({"schema_version": 1, "status": "pending", "reports": []})
    for label in roots:
        write_atomic(out / f"{label}.json", pending)
    write_atomic(out / "scan-summary.json", encode_json({"status": "pending", "exit_code": 2}))
    summary = {}
    resolved: dict[str, dict[str, list[Path]]] = {}
    for label, root in roots.items():
        started = time.monotonic()
        manifest = scan_snapshot(root, label, out, offline, resolved)
        write_atomic(out / f"{label}.json", encode_json(manifest))
        summary[label] = {
            "status": manifest["status"], "findings": sum(item.get("findings", 0) for item in manifest["reports"]),
            "seconds": round(time.monotonic() - started, 3),
        }
        for key in ("diagnostic", "scanners"):
            if key in manifest:
                summary[label][key] = manifest[key]
    exit_code = 2 if any(item["status"] != "completed" for item in summary.values()) else int(
        any(item["findings"] for item in summary.values())
    )
    write_atomic(out / "scan-summary.json", encode_json({"schema_version": 1, "exit_code": exit_code, **summary}))
    print(f"Kotlin scanner evidence status {exit_code}. See scan-summary.json.")
    return exit_code


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, required=True)
    parser.add_argument("--base-root", type=Path)
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--offline", action="store_true", help="Use cached Gradle and scanner dependencies.")
    parser.add_argument("--plan", action="store_true", help="Inventory source scopes without running Gradle.")
    args = parser.parse_args(argv)
    roots = {"current": args.root.resolve(), "previous": args.base_root.resolve() if args.base_root else None}
    out = args.out.resolve()
    if any(out.is_relative_to(root) for root in roots.values() if root is not None):
        parser.error("--out must be outside both source trees")
    if roots["current"] == roots["previous"]:
        parser.error("--base-root and --root must be separate checkouts")

    if args.plan:
        plan = {}
        for label, root in roots.items():
            if root is not None:
                try:
                    snapshot = discover(root)
                    plan[label] = {"status": "planned", "versions": snapshot.versions, **snapshot_manifest(snapshot)}
                except SCAN_FAILURES as error:
                    plan[label] = {"status": "failed", "diagnostic": failure_code(error)}
        write_atomic(out / "scan-plan.json", encode_json(plan))
        return 2 if any(item["status"] == "failed" for item in plan.values()) else 0

    out.mkdir(parents=True, exist_ok=True)
    lock = out / ".ci-scan-running"
    try:
        lock.mkdir()
    except FileExistsError:
        print("Kotlin scanner output is in use. Choose a fresh --out directory.", file=sys.stderr)
        return 2
    try:
        return produce(roots, out, args.offline)
    finally:
        lock.rmdir()


if __name__ == "__main__":
    try:
        sys.exit(main())
    except (OSError, RuntimeError):
        print("Could not write Kotlin scanner evidence.", file=sys.stderr)
        sys.exit(2)
