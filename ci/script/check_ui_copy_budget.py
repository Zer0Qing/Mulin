#!/usr/bin/env python3
"""
check_ui_copy_budget.py — UI 副标题与冗余说明文案预算门禁（只降不升）。

扫描 app/src/main/java/io/zer0/muse/ui/ 目录（排除 theme/ 与 dev/），
统计非空 subtitle = / supportingContent = 传参；仅允许随基线持平或下降，
防止在列表项、设置行与菜单项重新堆砌说明性副标题。
若确属不可逆风险提示或关键动态状态且需新增，可在同行标注 // essential: 理由。

用法：
  py -3 ci/script/check_ui_copy_budget.py
  py -3 ci/script/check_ui_copy_budget.py --update-baseline
"""

from __future__ import annotations

import argparse
import re
import sys
from pathlib import Path

from baseline_utils import require_baseline

PROJECT_ROOT = Path(__file__).resolve().parents[2]
UI_DIR = PROJECT_ROOT / "app" / "src" / "main" / "java" / "io" / "zer0" / "muse" / "ui"
BASELINE_PATH = PROJECT_ROOT / "ci" / "baseline" / "ui_subtitle_baseline.txt"

SUBTITLE_ASSIGN = re.compile(r"\b(?:subtitle|supportingContent)\s*=(?!=)")
NULL_ASSIGN = re.compile(r"\b(?:subtitle|supportingContent)\s*=\s*null\b")
EXCLUDED_TOP_DIRS = frozenset({"theme", "dev"})


def scan_file(path: Path) -> list[tuple[int, str]]:
    hits: list[tuple[int, str]] = []
    try:
        lines = path.read_text(encoding="utf-8").splitlines()
    except (OSError, UnicodeDecodeError):
        return hits
    for idx, line in enumerate(lines):
        stripped = line.strip()
        if not stripped or stripped.startswith("//") or stripped.startswith("*"):
            continue
        if not SUBTITLE_ASSIGN.search(line):
            continue
        if NULL_ASSIGN.search(line):
            continue
        if "// essential:" in line:
            continue
        hits.append((idx + 1, stripped))
    return hits


def scan_all() -> dict[str, list[tuple[int, str]]]:
    result: dict[str, list[tuple[int, str]]] = {}
    for kt in sorted(UI_DIR.rglob("*.kt")):
        try:
            rel = kt.relative_to(UI_DIR)
        except ValueError:
            continue
        if rel.parts and rel.parts[0] in EXCLUDED_TOP_DIRS:
            continue
        hits = scan_file(kt)
        if hits:
            result[str(kt.relative_to(PROJECT_ROOT)).replace("\\", "/")] = hits
    return result


def load_baseline(path: Path) -> dict[str, int]:
    baseline: dict[str, int] = {}
    if not path.exists():
        return baseline
    for raw in path.read_text(encoding="utf-8").splitlines():
        line = raw.strip()
        if not line or line.startswith("#"):
            continue
        file_part, sep, count_part = line.rpartition(":")
        if not sep:
            continue
        try:
            baseline[file_part.strip()] = int(count_part.strip())
        except ValueError:
            continue
    return baseline


def write_baseline(path: Path, violations: dict[str, list[tuple[int, str]]]) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    lines = [
        "# ui_subtitle baseline — UI subtitle / supportingContent 存量清单",
        "# 格式: <file>: <数量>; 新增或上升都会失败, 只允许持平或下降",
        "# 清理存量后运行: py -3 ci/script/check_ui_copy_budget.py --update-baseline",
        "#",
        f"# 当前共 {sum(len(v) for v in violations.values())} 处, 分布 {len(violations)} 个文件",
    ]
    for file, hits in sorted(violations.items()):
        lines.append(f"{file}: {len(hits)}")
    path.write_text("\n".join(lines) + "\n", encoding="utf-8")


def main() -> int:
    parser = argparse.ArgumentParser(description="UI 副标题文案预算检查")
    parser.add_argument("--baseline", type=Path, default=BASELINE_PATH)
    parser.add_argument("--update-baseline", action="store_true")
    args = parser.parse_args()

    violations = scan_all()
    total = sum(len(v) for v in violations.values())

    if args.update_baseline:
        write_baseline(args.baseline, violations)
        print(f"baseline 已更新: {args.baseline}")
        print(f"  共 {total} 处, 分布 {len(violations)} 个文件")
        return 0

    print(
        f"[ui-copy-budget] 扫描 ui/ 目录: {total} 处 subtitle/supportingContent, 分布 {len(violations)} 个文件"
    )

    if not require_baseline(args.baseline, "ui-copy-budget"):
        return 2

    baseline = load_baseline(args.baseline)
    failures: list[str] = []
    improved: list[str] = []
    for file, hits in sorted(violations.items()):
        current = len(hits)
        allowed = baseline.get(file, 0)
        if current > allowed:
            failures.append(
                f"  {file}: {current} 处 (baseline {allowed}, 新增 {current - allowed})"
            )
        elif current < allowed:
            improved.append(f"  {file}: {allowed} → {current}")
    cleaned = [f for f in baseline if f not in violations]
    for f in cleaned:
        improved.append(f"  {f}: 已清零")

    if improved:
        print("[ui-copy-budget] 有改善, 建议 --update-baseline 收紧:")
        for line in improved:
            print(line)

    if failures:
        print("[ui-copy-budget] FAILED — 新增 UI subtitle/supportingContent:")
        for line in failures:
            print(line)
        print(
            "修复方式: 保持标题与控件自解释并省略静态副标题; 确属关键动态值或风险提示请在同行加 // essential: 理由"
        )
        return 1

    print(
        f"[ui-copy-budget] PASS — 无新增 UI 副标题 (存量 {total} 处, 按 baseline 豁免)"
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
