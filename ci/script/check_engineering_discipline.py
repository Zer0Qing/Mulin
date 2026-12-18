#!/usr/bin/env python3
"""
check_engineering_discipline.py — 工程纪律 CI 检查。

扫描代码 diff 中的违反 AGENTS.md 规范的模式:
  - 不安全的类型转换 (as String / as Int / as Any)
  - 无注释的非空断言 !!
  - 空 catch 块
  - 无条件 null 兜底
  - 无条件默认值兜底
  - 类型回退成 Any (val/var : Any 声明)
  - when 表达式 else -> null 联合类型兜底
  - 函数返回 Any 类型
  - TODO/FIXME 数量超限

用法:
  py -3 ci/script/check_engineering_discipline.py [--diff] [--base main] [--head HEAD]
"""

from __future__ import annotations

import argparse
from bisect import bisect_left, bisect_right
from difflib import SequenceMatcher
import re
import subprocess
import sys
from pathlib import Path

from pr_check import capture_worktree, worktree_git

# Windows 中文控制台默认 GBK,而本脚本会打印 ⚠/✓/✗(不在 GBK 字符集内),
# 直接输出会抛 UnicodeEncodeError。统一切到 UTF-8。
try:
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    sys.stderr.reconfigure(encoding="utf-8", errors="replace")
except Exception:  # noqa: BLE001 - 环境不支持时不应影响检查本身
    pass

# 项目根目录
PROJECT_ROOT = Path(__file__).resolve().parents[2]

# 检查规则
RULES = {
    "unsafe_cast": {
        "pattern": re.compile(r"\bas\s+(String|Int|Long|Float|Double|Boolean|Any|JsonObject)\b"),
        "severity": "warning",
        "message": "不安全的类型转换，请使用安全转换 (as? + ?: 或 if-let)",
    },
    "non_null_assertion": {
        # 匹配 !! 但允许同行后续有 // 注释说明
        # (?![^\n]*//) 表示: 如果 !! 后面同一行有 // 注释,则不标记
        "pattern": re.compile(r"!!(?![^\n]*//)"),
        "severity": "warning",
        "message": "无注释的非空断言 !!，请添加注释说明或使用 require/check",
    },
    "empty_catch": {
        "pattern": re.compile(r"catch\s*\([^)]+\)\s*\{\s*\}"),
        "severity": "error",
        "message": "空 catch 块，必须记录日志或处理异常",
    },
    "null_fallback": {
        "pattern": re.compile(r"\?:\s*null(?!\s*//)"),
        "severity": "warning",
        "message": "无条件 null 兜底，请说明原因或使用 error()",
    },
    "default_fallback": {
        "pattern": re.compile(r'\?:\s*"(?:unknown|default)"'),
        "severity": "warning",
        "message": "无条件默认值兜底，请说明原因",
    },
    # P3-5: 类型安全规则 (AGENTS.md §2.1 / §5)
    "any_type_declaration": {
        # 匹配 val/var x: Any 或 val/var x: Any? 的显式 Any 类型声明
        # 排除 Map<String, Any> 等(那是泛型参数,不是变量类型回退)
        "pattern": re.compile(r"\b(?:val|var)\s+\w+\s*:\s*Any\b(?!\s*[<,])"),
        "severity": "warning",
        "message": "变量类型回退成 Any，请使用具体类型或 sealed class (AGENTS.md §2.1)",
    },
    "any_return_type": {
        # 匹配 fun foo(...): Any 或 fun foo(...): Any? 的函数返回 Any
        "pattern": re.compile(r"\bfun\s+\w+\s*\([^)]*\)\s*:\s*Any\b(?!\s*[<,])"),
        "severity": "warning",
        "message": "函数返回 Any 类型，请使用具体类型或 sealed class (AGENTS.md §5)",
    },
    "when_else_null": {
        # 匹配 when 块中的 else -> null (联合类型兜底)
        "pattern": re.compile(r"\belse\s*->\s*null\b(?!\s*//)"),
        "severity": "warning",
        "message": "when 表达式 else -> null 联合类型兜底，请使用 error() 或 sealed class (AGENTS.md §5)",
    },
    # P3-5: 不安全的可空转换 (AGENTS.md §2.2)
    "nullable_unsafe_cast": {
        # 匹配 (value as String) 这种对可空值的不安全转换
        "pattern": re.compile(r"\(\s*\w+\s+as\s+(String|Int|Long|Float|Double|Boolean)\s*\)"),
        "severity": "warning",
        "message": "对可空值使用 as 转换，请使用 as? + ?: 或 if-let (AGENTS.md §2.2)",
    },
}

# TODO/FIXME 限制
MAX_TODO_COUNT = 10
TODO_PATTERN = re.compile(r"\b(?:TODO|FIXME)\b")

# 扫描的文件扩展名
SCAN_EXTENSIONS = {".kt", ".java"}


def git_output(*args: str) -> str:
    return subprocess.run(
        ["git", *args], cwd=PROJECT_ROOT, capture_output=True, check=True,
        encoding="utf-8", errors="replace", timeout=30,
    ).stdout


def diff_line_numbers(diff: str) -> set[int]:
    numbers: set[int] = set()
    for match in re.finditer(r"^@@ -\d+(?:,\d+)? \+(\d+)(?:,(\d+))? @@", diff, re.M):
        start = int(match[1])
        count = int(match[2]) if match[2] is not None else 1
        numbers.update(range(start, start + count))
    return numbers


TOKEN = re.compile(r'//[^\n]*|/\*|"""|"(?:\\.|[^"\\\n])*"|\'(?:\\.|[^\'\\\n])*\'')
BLOCK_DELIMITER = re.compile(r"/\*|\*/")
ANNOTATED_RULES = {"non_null_assertion", "null_fallback", "when_else_null"}


def mask_non_code(content: str) -> tuple[str, set[int]]:
    """Mask literals and comments while preserving offsets and line breaks."""
    masked = list(content)
    annotations = set()
    end = 0
    while match := TOKEN.search(content, end):
        start, end = match.span()
        token = match[0]
        if token == "/*":
            depth = 1
            for delimiter in BLOCK_DELIMITER.finditer(content, end):
                depth += 1 if delimiter[0] == "/*" else -1
                if depth == 0:
                    end = delimiter.end()
                    break
            else:
                end = len(content)
        elif token == '"""':
            closing = content.find('"""', end)
            end = len(content) if closing < 0 else closing + 3
        elif token.startswith("//"):
            annotations.add(start)
        elif token in {'"unknown"', '"default"'}:
            continue

        for i in range(start, end):
            if content[i] != "\n":
                masked[i] = " "
        if token.startswith(('"', "'")):
            masked[start] = "\0"

    return "".join(masked), annotations


def scan_file(
    file_path: Path, added_lines: set[int] | None = None, *, content: str | None = None,
) -> list[dict]:
    """Scan complete source and use changed line numbers to filter matches."""
    if content is None:
        content = file_path.read_text(encoding="utf-8", errors="ignore")
    lines = content.split("\n")
    newlines = [match.start() for match in re.finditer("\n", content)]
    masked, annotations = mask_non_code(content)
    comment_offsets = sorted(annotations)
    violations = []

    for rule_name, rule in RULES.items():
        for match in rule["pattern"].finditer(masked):
            line_num = bisect_left(newlines, match.start()) + 1
            last_line = bisect_left(newlines, match.end() - 1) + 1
            if added_lines is not None and added_lines.isdisjoint(range(line_num, last_line + 1)):
                continue
            if rule_name in ANNOTATED_RULES:
                after_match = bisect_left(comment_offsets, match.end())
                if after_match < len(comment_offsets) and bisect_right(newlines, comment_offsets[after_match]) + 1 == last_line:
                    continue
            violations.append({
                "file": str(file_path.relative_to(PROJECT_ROOT)),
                "line": line_num,
                "rule": rule_name,
                "severity": rule["severity"],
                "message": rule["message"],
                "match": content[match.start():match.end()],
                "code": lines[line_num - 1].strip(),
            })

    # TODO/FIXME 计数(全文)
    todo_count = len(TODO_PATTERN.findall(content))
    if todo_count > MAX_TODO_COUNT:
        violations.append({
            "file": str(file_path.relative_to(PROJECT_ROOT)),
            "line": 0,
            "rule": "todo_overflow",
            "severity": "warning",
            "message": f"TODO/FIXME 数量超限 ({todo_count} > {MAX_TODO_COUNT})",
            "match": "",
            "code": "",
        })

    return violations


def scan_worktree(base: str, expected: str | None) -> list[dict]:
    snapshot = capture_worktree(PROJECT_ROOT, base, read_sources=True)
    snapshot.require_fingerprint(expected)
    violations = []
    scanned = 0
    for change in snapshot.changes:
        path = PROJECT_ROOT / change.path
        if change.status == "D" or path.suffix not in SCAN_EXTENSIONS:
            continue
        if change.source is None:
            raise ValueError(f"无法读取代码文件: {change.path}")
        content = change.source.decode("utf-8").replace("\r\n", "\n")
        added_lines = None
        if change.status == "M":
            previous = worktree_git(PROJECT_ROOT, "show", f"{snapshot.base}:{change.path}")
            old_lines = previous.decode("utf-8").replace("\r\n", "\n").split("\n")
            new_lines = content.split("\n")
            matcher = SequenceMatcher(None, old_lines, new_lines, autojunk=False)
            added_lines = {
                line
                for operation, _, _, start, end in matcher.get_opcodes()
                if operation in {"insert", "replace"}
                for line in range(start + 1, end + 1)
            }
        violations.extend(scan_file(path, added_lines, content=content))
        scanned += 1

    capture_worktree(PROJECT_ROOT, base).require_fingerprint(snapshot.fingerprint)
    print(f"Scanning {scanned} changed files (worktree mode, base {snapshot.base})")
    return violations


def main():
    parser = argparse.ArgumentParser(description="Muse 工程纪律 CI 检查")
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--diff", action="store_true", help="只检查 diff 中的新增行")
    mode.add_argument("--worktree", action="store_true", help="检查工作树中的新增及修改行")
    parser.add_argument("--base", help="diff 基准(提交模式默认 main，工作树模式默认 HEAD)")
    parser.add_argument("--head", help="提交 diff 目标(默认: HEAD)")
    parser.add_argument("--path", default=None, help="只扫描指定路径")
    parser.add_argument("--expect-fingerprint", help="核对与作用域路由使用相同的工作树输入")
    args = parser.parse_args()
    if args.worktree and (args.head is not None or args.path is not None):
        parser.error("--worktree 不能与 --head 或 --path 一起使用")
    if args.expect_fingerprint is not None and not args.worktree:
        parser.error("--expect-fingerprint 需要 --worktree")

    print("=" * 60)
    print("Engineering Discipline Check")
    print("=" * 60)

    # 收集要扫描的文件
    all_violations = []
    if args.worktree:
        try:
            all_violations = scan_worktree(args.base or "HEAD", args.expect_fingerprint)
        except (subprocess.SubprocessError, OSError, ValueError) as error:
            print(f"Worktree scan failed: {error}", file=sys.stderr)
            return 2
        files = []
    elif args.diff:
        head = args.head or "HEAD"
        comparison = f"{args.base or 'main'}...{head}"
        try:
            names = git_output("diff", "--name-only", "--diff-filter=ACMRT", "-z", comparison).split("\0")
        except (subprocess.SubprocessError, OSError) as error:
            print(f"Diff scan failed: {error}", file=sys.stderr)
            return 2
        files = [PROJECT_ROOT / name for name in names if Path(name).suffix in SCAN_EXTENSIONS]
        print(f"Scanning {len(files)} changed files (diff mode)")
    else:
        scan_path = Path(args.path).resolve() if args.path else PROJECT_ROOT
        files = []
        for ext in SCAN_EXTENSIONS:
            files.extend(scan_path.rglob(f"*{ext}"))
        if scan_path.is_file() and scan_path.suffix in SCAN_EXTENSIONS:
            files = [scan_path]
        # 过滤 build 目录
        files = [f for f in files if "build" not in f.parts]
        print(f"Scanning {len(files)} files (full mode)")

    for file_path in files:
        if args.diff:
            relative = file_path.relative_to(PROJECT_ROOT).as_posix()
            try:
                diff = git_output("diff", "--no-ext-diff", "--unified=0", comparison, "--", relative)
                content = git_output("show", f"{head}:{relative}")
            except (subprocess.SubprocessError, OSError) as error:
                print(f"Diff scan failed: {error}", file=sys.stderr)
                return 2
            violations = scan_file(file_path, diff_line_numbers(diff), content=content)
        else:
            violations = scan_file(file_path)
        all_violations.extend(violations)

    # 输出结果
    errors = [v for v in all_violations if v["severity"] == "error"]
    warnings = [v for v in all_violations if v["severity"] == "warning"]

    if all_violations:
        print(f"\nFound {len(errors)} errors, {len(warnings)} warnings:\n")
        for v in all_violations:
            icon = "✗" if v["severity"] == "error" else "⚠"
            print(f"  {icon} [{v['severity'].upper()}] {v['file']}:{v['line']}")
            print(f"    Rule: {v['rule']} — {v['message']}")
            if v["code"] and not args.worktree:
                print(f"    Code: {v['code']}")
            print()
    else:
        print("\n✓ No violations found")

    print(f"\n{'=' * 60}")
    print(f"Summary: {len(errors)} errors, {len(warnings)} warnings")
    print(f"{'=' * 60}")

    # error 阻止合并, warning 只提醒
    return 1 if errors else 0


if __name__ == "__main__":
    sys.exit(main())
