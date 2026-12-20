#!/usr/bin/env python3
"""Run standalone checks. Historical colours are context only. Every failure stays red."""
from __future__ import annotations

import argparse
import json
import os
import re
import subprocess
import sys
import tempfile
from pathlib import Path

import gate_delta
from pr_check import capture_worktree

PROJECT_ROOT = Path(__file__).resolve().parents[2]
SCRIPT_DIR = PROJECT_ROOT / "ci" / "script"
BASELINE_PATH = PROJECT_ROOT / "ci" / "baseline" / "gate_status.json"
TIMEOUT_SECONDS = 600
GATE_ARGUMENTS = {"check_runtime_manifests.py": ["--repo", str(PROJECT_ROOT)]}
CONTEXTUAL_GATES = {"check_release_body_bilingual.py": "requires a release body"}


def discover() -> list[Path]:
    return sorted(p for p in SCRIPT_DIR.glob("check_*.py"))


def run_command(command: list[str], log: Path | None, previous: Path | None = None,
                timeout: int | None = TIMEOUT_SECONDS) -> tuple[int | None, str, str]:
    """Keep stdout and stderr together. Work in a fresh directory for every invocation."""
    env = {**os.environ, "PYTHONIOENCODING": "utf-8"}
    env.pop("MULIN_FINDINGS", None)
    compare = log and log.stem in gate_delta.GATES
    if compare:
        env["MULIN_FINDINGS"] = str(log.with_suffix(".findings.json"))
    try:
        if log:
            with log.open("xb") as output:
                completed = subprocess.run(command, cwd=PROJECT_ROOT, env=env, stdout=output,
                                           stderr=subprocess.STDOUT, timeout=timeout)
            text = log.read_text(encoding="utf-8", errors="replace")
            sanitized = re.sub(r"https?://[^\s\"'<>]+", "[URL]", text)
            if sanitized != text:
                log.write_text(sanitized, encoding="utf-8")
            text = sanitized
        else:
            completed = subprocess.run(command, cwd=PROJECT_ROOT, env=env, capture_output=True,
                                       text=True, encoding="utf-8", errors="replace", timeout=timeout)
            text = completed.stderr + "\n" + completed.stdout
    except (subprocess.TimeoutExpired, OSError) as error:
        if log:
            with log.open("a", encoding="utf-8") as output:
                print(type(error).__name__, file=output)
        return None, "error", f"UNKNOWN ({type(error).__name__})"
    code = completed.returncode
    crashed = "Traceback (most recent call last):" in text
    status = "error" if crashed or code not in (0, 1) else ("red" if code else "green")
    reason = next((line.strip() for line in text.splitlines() if line.strip()), "")[:140] if code else ""
    if compare:
        reason = gate_delta.finish(log, code, previous, crashed)
    elif crashed:
        reason = "UNKNOWN (script exception)"
    return code, status, reason


def run_gate(path: Path, directory: Path | None = None, previous: Path | None = None,
             record: dict | None = None) -> tuple[str, str]:
    if path.name in CONTEXTUAL_GATES:
        if record is not None:
            record.update(status="skip", exit=None, detail=CONTEXTUAL_GATES[path.name])
        return "skip", CONTEXTUAL_GATES[path.name]
    command = [sys.executable, str(path), *GATE_ARGUMENTS.get(path.name, [])]
    if directory and path.stem == "check_localizations":
        command.extend(["--detail-log", str(directory / "localizations-full.log")])
    code, status, reason = run_command(command, directory / f"{path.stem}.log" if directory else None, previous)
    if record is not None:
        record.update(status=status, exit=code, detail=reason, command=command)
    return status, f"exit {code}: {reason}"


def load_baseline() -> dict[str, str]:
    return json.loads(BASELINE_PATH.read_text(encoding="utf-8"))


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--all", action="store_true", help="兼容旧入口，默认已对任何红灯返回非零")
    parser.add_argument("--update-baseline", action="store_true")
    parser.add_argument("--verbose", action="store_true")
    parser.add_argument("--compare", type=Path, help="以前一次的完整运行目录作逐项对照")
    parser.add_argument("--log-dir", type=Path, default=PROJECT_ROOT / "build/ci")
    args = parser.parse_args()
    args.log_dir.mkdir(parents=True, exist_ok=True)
    directory = Path(tempfile.mkdtemp(prefix="gates-", dir=args.log_dir))
    print(f"详细日志 {directory}")

    gates = discover()
    if not gates:
        print("没有找到任何 check_*.py 门禁脚本。")
        return 2

    baseline = load_baseline()
    snapshot = capture_worktree(PROJECT_ROOT)
    results: dict[str, tuple[str, str]] = {}
    checks = {}
    for gate in gates:
        checks[gate.stem] = {}
        results[gate.name] = run_gate(gate, directory, args.compare, checks[gate.stem])
    capture_worktree(PROJECT_ROOT).require_fingerprint(snapshot.fingerprint)
    failed = any(status in {"red", "error"} for status, _ in results.values())
    review = args.compare and any(item["detail"].startswith(("UNKNOWN", "REVIEW")) for item in checks.values())
    receipt = {"checks": checks, "fingerprint": snapshot.fingerprint,
               "status": "FAILED" if failed or review else "OK"}
    (directory / "result.json").write_text(json.dumps(receipt, indent=2), encoding="utf-8")

    if args.update_baseline:
        if any(status == "error" for status, _ in results.values()):
            return 1
        snapshot = {name: status for name, (status, _) in results.items()}
        BASELINE_PATH.parent.mkdir(parents=True, exist_ok=True)
        BASELINE_PATH.write_text(
            json.dumps(dict(sorted(snapshot.items())), indent=2, ensure_ascii=False) + "\n",
            encoding="utf-8",
        )
        red = sum(1 for v in snapshot.values() if v == "red")
        print(f"已写入基线：{BASELINE_PATH.relative_to(PROJECT_ROOT)}（{len(snapshot)} 条，其中红 {red} 条）")
        return int(red > 0)

    name_width = max(len(name) for name in results) + 2
    regressions: list[str] = []
    improvements: list[str] = []

    print(f"{'门禁'.ljust(name_width)}{'当前':<8}{'基线':<8}")
    print("-" * (name_width + 16))
    for name, (current, reason) in sorted(results.items()):
        was = baseline.get(name, "unknown")
        note = ""
        if current == "error" or (current == "red" and was != "red"):
            note = "  ← 异常或新失败"
            regressions.append(name)
        elif current == "green" and was == "red":
            note = "  ← 本轮绿，旧记录红"
            improvements.append(name)
        print(f"{name.ljust(name_width)}{current:<8}{was:<8}{note}")
        if reason and (args.verbose or current != "green" or args.compare):
            print(f"    {reason[:140]}")

    print()
    red_now = [name for name, (status, _) in results.items() if status == "red"]
    if improvements:
        print(f"本轮转绿 {len(improvements)} 条：{', '.join(improvements)}")

    if review:
        print("本轮有待复核或缺失的增量证据。")
        return 1
    if regressions or red_now:
        print(f"FAILED — {len(red_now)} 条红，{len(regressions)} 条异常或新失败")
        return 1

    print("OK: 已执行脚本通过，跳过项另列。")
    return 0


if __name__ == "__main__":
    sys.exit(main())
