"""Shared baseline validation helpers for CI gate scripts."""

from pathlib import Path
import sys


def require_baseline(path: Path, checker: str) -> bool:
    if path.is_file():
        return True
    print(f"[{checker}] ERROR: baseline 缺失或不是文件: {path}", file=sys.stderr)
    return False


def load_counts(path: Path) -> dict[str, int]:
    baseline: dict[str, int] = {}
    if not path.exists():
        return baseline
    for raw in path.read_text(encoding="utf-8").splitlines():
        line = raw.strip()
        if not line or line.startswith("#"):
            continue
        file_part, sep, count_part = line.rpartition(":")
        if not sep or not file_part.strip() or not count_part.strip().isdecimal() or file_part.strip() in baseline:
            raise ValueError(f"Invalid or duplicate baseline entry in {path.name}")
        baseline[file_part.strip()] = int(count_part.strip())
    return baseline
