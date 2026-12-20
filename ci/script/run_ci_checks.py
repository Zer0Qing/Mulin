"""Implementation of ci/run_ci_checks.ps1. Plan once and run each selected command once."""
from __future__ import annotations

import argparse
from collections import Counter
from datetime import datetime, timezone
import hashlib
import json
import os
import re
from pathlib import Path
import subprocess
import sys
import tempfile

import pr_check
from run_gates import run_command
from summarize_unit_test_evidence import class_name, current_units, gradle_tasks

ROOT = pr_check.PROJECT_ROOT
ANDROID = ("app", "memory", "ai", "common", "accessibility", "material3", "miniphone")
UNITS = [f":{m}:testDebugUnitTest" for m in ANDROID] + [":conversation-core:test", ":virtual-display-server:test"]
STATIC = ["detekt", "ktlintCheck", "ktlintKotlinSourceCheck", "lintDebug", "koverXmlReport",
          *[f":{m}:koverCachedVerifyDebug" for m in ANDROID[:6]]]
GUARDS = ("component_convergence", "translation_residue", "spanish_audit", "font_scale_clipping")
UI = ("design_tokens", "hardcoded_font_size", "ui_copy_budget", "icon_content_description",
      "touch_target", "horizontal_inset", "row_text_width")
REQUIRED_TESTS = {
    f"ci/test/test_{name}.py" for name in (
        "baseline_fail_closed", "check_detekt_debt", "check_ktlint_report", "check_localizations",
        "check_runtime_manifests", "ci_checks", "ci_review_paths", "component_convergence",
        "compute_node_asset_parity", "engineering_discipline", "font_scale_clipping", "global_wipe_owner",
        "hardcoded_cjk", "migration_coverage", "perf_hotspots", "pr_check", "release_preflight",
        "repo_hygiene", "row_text_width", "run_gates", "summarize_unit_test_evidence", "translation_residue",
    )
}
EXTRA_TESTS = {"ci/script/ci_runtime_bootstrap_test.py", "ci/script/test_resolve_release_version.py"}
MAIN_RES = {"app", "miniphone", "accessibility", "accessibility-provider", "virtual-display-server"}


def self_tests() -> list[str]:
    discovered = set(files("ci/test/test_*.py")) | {p for p in EXTRA_TESTS if (ROOT / p).is_file()}
    missing = (REQUIRED_TESTS | EXTRA_TESTS) - discovered
    if missing:
        raise ValueError(f"Missing required CI tests: {', '.join(sorted(missing))}")
    return sorted(discovered)


def resource_roots(paths, every):
    roots = {f"{m}/src/main/res" for m in MAIN_RES} if every else set()
    for path in paths:
        match = re.match(r"^([^/]+/src/[^/]+/res)/values(?:-[^/]+)?/", path)
        if match:
            roots.add(match[1])
        if path.endswith(("/AppLocales.kt", "/locales_config.xml")):
            roots.add("app/src/main/res")
    return roots or {"app/src/main/res"}


def kotlin_resource_roots(paths):
    sources = set()
    for path in paths:
        match = re.match(r"^([^/]+/src/([^/]+))/(?:java|kotlin)/.*\.kt$", path)
        if match and not match[2].startswith(("test", "androidTest")):
            sources.add(f"{match[1]}/res")
    return {res for res in sources if (ROOT / res / "values").is_dir()}


def files(pattern: str) -> list[str]:
    found = sorted(p.relative_to(ROOT).as_posix() for p in ROOT.glob(pattern))
    if not found:
        raise ValueError(f"No tests found for {pattern}")
    return found


def git(*args: str) -> str:
    return pr_check.worktree_git(ROOT, *args).decode().strip()


def route(args):
    head = git("rev-parse", "HEAD")
    worktree = args.source == "worktree"
    snapshot = pr_check.capture_worktree(ROOT, args.worktree_base if worktree else "HEAD")
    if worktree:
        paths, base = snapshot.paths(), snapshot.base
        discipline = ["--worktree", "--base", args.worktree_base, "--expect-fingerprint", snapshot.fingerprint]
    else:
        if snapshot.paths():
            raise ValueError("Commit requires a clean checkout. Use Worktree for local changes.")
        base_ref = "origin/" + (os.getenv("GITHUB_BASE_REF") or "main")
        if os.getenv("GITHUB_REF_TYPE") == "tag" or git("rev-parse", "--verify", base_ref) == head:
            base_ref = "HEAD^"
        base = git("merge-base", base_ref, head)
        paths = pr_check.get_changed_files(base)
        discipline = ["--diff", "--base", base, "--head", head]
    scopes = pr_check.scopes_for(paths)
    # A caller can widen the set, never remove a check inferred from the actual inputs.
    scopes.update(s.strip() for s in args.changed_scopes.split(",") if s.strip())
    metadata = {**snapshot.summary(), "source": args.source, "head": head, "base": base,
                "paths": len(paths), "scopes": sorted(scopes)}
    return metadata, paths, discipline


def plan(args, metadata: dict, paths: list[str], discipline: list[str]) -> dict[str, list[str]]:
    lane = args.lane
    scopes = set(metadata["scopes"])
    affected = pr_check.compute_lanes(scopes)
    workflow = lane == "workflow"
    daily = lane == "affected"
    heavy = affected["debug"]
    full = (lane == "all" or daily and affected["full"]
            or workflow and (not os.getenv("GITHUB_BASE_REF") or heavy or not scopes))
    scripts = full or workflow or lane == "ci-scripts"
    static = full or lane == "static"
    unit = full or lane == "unit" or daily and affected["unit"]
    debug = full or lane == "debug" or daily and heavy
    lanes = full or daily or workflow or lane == "lanes"
    every = full or affected["full"] or (lane == "lanes" and (
        getattr(args, "full", False) or args.source == "commit" and not args.changed_scopes
    ))
    commands = {}

    def python(path, *extra, suffix=""):
        commands[Path(path).stem + suffix] = [sys.executable, path, *extra]

    def gate(name, *extra, suffix=""):
        python(f"ci/script/check_{name}.py", *extra, suffix=suffix)

    if scripts:
        for path in self_tests():
            python(path)
    if lanes:
        gate("repo_hygiene")
        gate("hardcoded_cjk")
        gate("engineering_discipline", *discipline)
        roots = resource_roots(paths, every) if every or "localization" in scopes else set()
        for res in sorted(roots | kotlin_resource_roots(paths)):
            module, _, variant, _ = res.split("/")
            suffix = "" if res == "app/src/main/res" else f"-{module}-{variant}"
            if res in roots:
                extra = ["--res-dir", res] if suffix else []
                # The server has English as its default and ships a separate Chinese bundle.
                if module == "virtual-display-server":
                    extra += ["--strict-locales", "zh"]
                gate("localizations", "--base", metadata["base"], *extra, suffix=suffix)
            if suffix:
                gate("string_resource_args", "--res-dir", res, suffix=suffix)
        if every or "android_resources" in scopes or ("localization" in scopes and "app/src/main/res" in roots):
            gate("strings_domain_hygiene")
        if every or scopes & {"android_jvm", "compute_node"}:
            gate("migration_coverage")
            gate("global_wipe_owner")
        if every or scopes & {"android_jvm", "android_resources", "compute_node"}:
            for name in UI:
                gate(name)
        if (every or scopes & {"android_jvm", "android_resources", "compute_node"}
                or "localization" in scopes and "app/src/main/res" in roots):
            gate("string_resource_args")
        if every or "compute_node" in scopes:
            if not scripts:
                python("ci/test/test_compute_node_asset_parity.py")
            commands["compute-node"] = ["node", "--test", *files("compute-node/test/*.test.mjs")]
        if every or any("/toolpkg/" in p or p.endswith(("/OperitToolPackage.kt", "/ToolPkgNodeGuest.kt")) for p in paths):
            commands["toolpkg"] = ["node", "--test", *files("app/src/test/toolpkg/*.test.cjs")]
        if every or any("/markdown/card/" in p or p.endswith("/WorkbenchSpacesTab.kt") for p in paths):
            for test in files("ci/script/*_contract_test.js"):
                commands[Path(test).stem] = ["node", test]
    if workflow and "check_horizontal_inset" not in commands:
        # Mandatory even for a docs-only route where static is absent.
        gate("horizontal_inset")
    if static or workflow or daily and scopes & {"android_jvm", "localization", "android_resources"}:
        for name in GUARDS:
            gate(name)
    tasks = (STATIC if static else []) + (UNITS if unit else []) + (["assembleDebug"] if debug else [])
    if tasks:
        flags = ["--console=plain", "--continue", "-PreleaseSkipVersionCheck=true",
                 "-PreleaseSkipKeystoreCheck=true"]
        if args.rerun_tasks:
            flags.append("--rerun-tasks")
        if args.offline:
            flags.append("--offline")
        wrapper = [os.path.join(".", "gradlew.bat")] if os.name == "nt" else ["sh", "./gradlew"]
        commands["gradle"] = [*wrapper, *tasks, *flags]
    if static:
        gate("detekt_debt")
        gate("ktlint_report")
    if args.gates:
        python("ci/script/run_gates.py", "--all", "--verbose")
    return commands


def gradle_result(record, root, output, start, finish):
    tasks = gradle_tasks(output)
    command = record["command"]
    expected = [t for t in UNITS if t in command or t in tasks]
    units = current_units(root, expected, output, start, finish, record.get("targets"))
    record["units"] = units
    record["tasks"] = tasks
    counts = Counter()
    incomplete = False
    cached = {"FROM-CACHE", "UP-TO-DATE"}
    for module, item in units.items():
        state = item["task"]
        counts.update(item.get("counts", {}))
        incomplete |= bool(item.get("issues")) or state not in {*cached, "EXECUTED"}
        print(f"  {module} {state} {item.get('counts', '')} issues={len(item.get('issues', []))}")
    if "assembleDebug" in command:
        state = tasks.get(":app:assembleDebug", "NOT-RUN")
        print(f"  :app:assembleDebug {state}")
        incomplete |= state not in {*cached, "EXECUTED"}
    if "detekt" in command:
        for target in STATIC:
            states = [state for name, state in tasks.items()
                      if (name == target if target.startswith(":") else name.endswith(":" + target))]
            if not states or all(state in {"NO-SOURCE", "SKIPPED"} for state in states):
                incomplete = True
                print(f"  {target} NOT-RUN")
    detail = f"tasks={dict(Counter(tasks.values()))} fresh XML={dict(counts)}"
    if record["exit"] != 0:
        record["detail"] = detail
        return
    if incomplete or counts["errors"] or counts["failures"] or not tasks:
        record["status"] = "INCOMPLETE"
    elif counts["skipped"]:
        record["status"] = "WITH-SKIPS"
    elif any(item["task"] in cached for item in units.values()) or tasks.get(":app:assembleDebug") in cached:
        record["status"] = "CACHED/PARTIAL"
    record["detail"] = detail


def check_summary(name, record):
    return f"{name} {record['status']} exit={record['exit']} {record.get('detail', '')}".rstrip()


def run(args) -> int:
    metadata, paths, discipline = route(args)
    commands = plan(args, metadata, paths, discipline)
    targets = {}
    for item in getattr(args, "expect_test", []):
        module, _, spec = item.partition("=")
        owner, sep, method = spec.partition("#")
        if (not class_name(owner) or sep and not method.strip()
                or not any(task.split(":")[1] == module and task in commands.get("gradle", []) for task in UNITS)):
            raise ValueError("Expected test must be a selected module=class or module=class#method")
        targets.setdefault(module, []).append(spec)
    plan_id = hashlib.sha256(json.dumps([metadata, commands, targets], sort_keys=True).encode()).hexdigest()
    if args.plan:
        print(json.dumps({**metadata, "planned_only": commands, "targets": targets, "plan_id": plan_id}, indent=2))
        return 0
    if args.lane == "workflow" and os.getenv("MULIN_PLAN_ID", plan_id) != plan_id:
        raise ValueError("Workflow input or selection changed after planning")
    args.log_dir.mkdir(parents=True, exist_ok=True)
    directory = Path(tempfile.mkdtemp(prefix=f"{args.lane}-", dir=args.log_dir)).resolve()
    print(f"{args.source} {metadata['head'][:12]} paths={len(paths)} scopes={metadata['scopes']}")
    if metadata["index_differs_from_disk"]:
        print("Index differs from disk. Only final working files are tested.")
    print(f"Logs {directory}", flush=True)
    records = {name: {"command": cmd, "status": "NOT-RUN", "exit": None} for name, cmd in commands.items()}
    if targets:
        records["gradle"]["targets"] = targets
    result = {**metadata, "plan_id": plan_id, "status": "INCOMPLETE", "exit": None, "checks": records, "androidTest": "NOT-RUN"}
    report = directory / "result.json"

    def save():
        report.write_text(json.dumps(result, ensure_ascii=False, indent=2), encoding="utf-8")

    save()
    try:
        for name, record in records.items():
            command = record["command"]
            log = directory / f"{name}.log"
            if name.startswith("check_localizations"):
                filename = name.removeprefix("check_") + "-full.log"
                command.extend(["--detail-log", str(directory / filename)])
            if name == "run_gates":
                command.extend(["--log-dir", str(directory)])
                if args.compare:
                    command.extend(["--compare", str(args.compare)])
            if name == "check_ktlint_report" and records["gradle"]["exit"] != 0:
                from check_ktlint_report import MODULES

                states = records["gradle"].get("tasks", {})
                if not all(states.get(f":{m}:ktlintKotlinSourceCheck") == "EXECUTED" for m in MODULES):
                    record["detail"] = "Gradle failed before all lint reports were refreshed"
                    print("NOT-RUN check_ktlint_report (old reports excluded)")
                    continue
            start = datetime.now(timezone.utc)
            record.update(status="RUNNING", started=start.isoformat())
            save()
            code, status, detail = run_command(command, log, args.compare, None if name == "gradle" else 600)
            finish = datetime.now(timezone.utc)
            record.update(exit=code, status={"green": "OK", "red": "FAIL", "error": "ERROR"}[status],
                          detail=detail, finished=finish.isoformat(), log=log.name)
            if (name.startswith(("check_localizations", "check_string_resource_args"))
                    or name in ("gradle", "run_gates", "compute-node", "toolpkg")):
                output = log.read_text(encoding="utf-8", errors="replace")
                if name in ("compute-node", "toolpkg"):
                    stats = dict(re.findall(r"(?m)^[#ℹ] (tests|pass|fail|cancelled|skipped|todo) (\d+)", output))
                    if stats:
                        record["detail"] = str(stats)
                    if not code and (not int(stats.get("tests", 0)) or int(stats.get("cancelled", 0))):
                        record["status"] = "INCOMPLETE"
                    elif not code and (int(stats.get("skipped", 0)) or int(stats.get("todo", 0))):
                        record["status"] = "WITH-SKIPS"
                elif name == "gradle":
                    gradle_result(record, ROOT, output, start, finish)
                else:
                    print(output.rstrip())
            if args.compare and record["status"] == "OK" and detail.startswith(("UNKNOWN", "REVIEW")):
                record["status"] = "REVIEW"
            print(check_summary(name, record), flush=True)
            save()
        final = route(args)[0]
        if final != metadata:
            result["final_source"] = final
            raise ValueError("Source changed during checks. Results are incomplete.")
        failed = any(row["status"] in {"NOT-RUN", "ERROR", "FAIL", "INCOMPLETE", "REVIEW"} for row in records.values())
        result["status"] = "FAILED" if failed else ("PARTIAL" if any(
            row["status"] != "OK" for row in records.values()) else "OK")
        result["exit"] = int(failed)
        if args.lane == "workflow" and os.getenv("GITHUB_OUTPUT"):
            assembled = records.get("gradle", {}).get("tasks", {}).get(":app:assembleDebug")
            built = not failed and assembled in {"EXECUTED", "UP-TO-DATE", "FROM-CACHE"}
            with open(os.environ["GITHUB_OUTPUT"], "a", encoding="utf-8") as output_file:
                print("debug_built=" + str(built).lower(), file=output_file)
        return int(failed)
    except KeyboardInterrupt:
        for item in records.values():
            if item["status"] == "RUNNING":
                item["status"] = "INTERRUPTED"
        result.update(status="INTERRUPTED", exit=130)
        raise
    except (OSError, ValueError, subprocess.SubprocessError):
        result.update(status="INCOMPLETE", exit=2)
        raise
    finally:
        for item in records.values():
            if item["status"] == "RUNNING":
                item["status"] = "INCOMPLETE"
        save()
        conclusion = f"{args.lane} {result['status']} androidTest NOT-RUN | {report}"
        print(conclusion)
        if not args.no_report:
            summary = [check_summary(name, row) for name, row in records.items()]
            (directory / "summary.txt").write_text("\n".join([*summary, conclusion]) + "\n", encoding="utf-8")
        if args.lane == "workflow" and os.getenv("GITHUB_STEP_SUMMARY"):
            with open(os.environ["GITHUB_STEP_SUMMARY"], "a", encoding="utf-8") as summary_file:
                for name, row in records.items():
                    print(f"- {name} **{row['status']}** exit={row['exit']}", file=summary_file)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--lane", required=True,
                        choices=["affected", "all", "workflow", "ci-scripts", "lanes", "static", "unit", "debug"])
    parser.add_argument("--source", choices=["worktree", "commit"], required=True)
    parser.add_argument("--worktree-base", default="HEAD")
    parser.add_argument("--changed-scopes", default="")
    parser.add_argument("--log-dir", type=Path, default=ROOT / "build/ci")
    parser.add_argument("--compare", type=Path)
    parser.add_argument("--expect-test", action="append", default=[], metavar="MODULE=CLASS[#METHOD]")
    for flag in ("offline", "rerun-tasks", "no-report", "plan", "gates", "full"):
        parser.add_argument("--" + flag, action="store_true")
    args = parser.parse_args()
    if args.full and args.lane != "lanes":
        parser.error("--full only applies to lanes")
    if args.gates and args.lane != "unit":
        parser.error("--gates is only supported with unit")
    if args.changed_scopes and args.lane not in {"lanes", "affected", "workflow"}:
        parser.error("ChangedScopes requires a routed lane")
    if args.source == "worktree" and (args.changed_scopes or args.lane == "workflow"):
        parser.error("Worktree derives its own scopes. The workflow requires Commit.")
    try:
        return run(args)
    except (ValueError, OSError, subprocess.SubprocessError) as error:
        print(f"INCOMPLETE {error}", file=sys.stderr)
        return 2
    except KeyboardInterrupt:
        print("INTERRUPTED", file=sys.stderr)
        return 130


if __name__ == "__main__":
    sys.exit(main())
