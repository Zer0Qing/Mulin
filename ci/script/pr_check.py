#!/usr/bin/env python3
"""Classify Git inputs for ci/run_ci_checks.ps1. Use --worktree for edits on disk.

The scopes describe the changed files. lanes.full, lanes.debug and lanes.unit describe
the required build. Preview individual commands with ci/run_ci_checks.ps1 -Plan.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import subprocess
import sys
from collections import defaultdict
from dataclasses import dataclass
from pathlib import Path

PROJECT_ROOT = Path(__file__).resolve().parents[2]


@dataclass(frozen=True)
class WorktreeChange:
    path: str
    status: str
    kind: str
    digest: str = ""
    source: bytes | None = None


@dataclass(frozen=True)
class WorktreeSnapshot:
    base: str
    fingerprint: str
    changes: tuple[WorktreeChange, ...]
    staged: tuple[str, ...] = ()
    unstaged: tuple[str, ...] = ()
    untracked: tuple[str, ...] = ()

    def paths(self) -> list[str]:
        # Even an index change reverted on disk must influence routing.
        return sorted({c.path for c in self.changes} | set(self.staged) | set(self.unstaged))

    def require_fingerprint(self, expected: str | None) -> None:
        if expected is not None and self.fingerprint != expected:
            raise ValueError("工作树在检查期间发生变化，请重新运行 lanes。")

    def summary(self) -> dict:
        counts = defaultdict(int)
        for change in self.changes:
            counts[change.status] += 1
        return {
            "source": "worktree",
            "base": self.base,
            "fingerprint": self.fingerprint,
            "staged": len(self.staged),
            "unstaged": len(self.unstaged),
            "untracked": len(self.untracked),
            "base_changes": len(self.changes),
            "index_differs_from_disk": len(set(self.staged) & (set(self.unstaged) | set(self.untracked))),
            "statuses": dict(sorted(counts.items())),
        }


def worktree_git(root: Path, *args: str) -> bytes:
    return subprocess.run(
        ["git", *args], cwd=root, capture_output=True, check=True, timeout=60,
    ).stdout


def capture_worktree(root: Path, base: str = "HEAD", *, read_sources: bool = False) -> WorktreeSnapshot:
    """Capture routing and source bytes from the same local checkout."""
    if worktree_git(root, "rev-parse", "--show-prefix").strip():
        raise ValueError("工作树检查必须在 Android 仓库根运行。")
    revision = worktree_git(root, "rev-parse", "--verify", "--end-of-options", base).decode("ascii").strip()
    if worktree_git(root, "ls-files", "--unmerged", "-z"):
        raise ValueError("工作树仍有未解决的合并冲突。")
    staged_raw = worktree_git(
        root, "diff", "--cached", "--raw", "--no-abbrev", "--no-renames", "-z", "--",
    )
    staged = tuple(map(os.fsdecode, staged_raw.split(b"\0")[1::2]))
    unstaged = tuple(map(os.fsdecode, worktree_git(
        root, "diff", "--name-only", "--no-renames", "-z", "--",
    ).split(b"\0")[:-1]))
    fields = worktree_git(
        root, "diff", "--name-status", "--no-renames", "--no-ext-diff", "--no-textconv",
        "-z", revision, "--",
    ).split(b"\0")[:-1]
    statuses = {
        os.fsdecode(path): status.decode("ascii")
        for status, path in zip(fields[::2], fields[1::2], strict=True)
    }
    others = worktree_git(root, "ls-files", "--others", "--exclude-standard", "-z")
    untracked = tuple(map(os.fsdecode, others.split(b"\0")[:-1]))
    for path in untracked:
        # A file deleted from the index can still have replacement bytes on disk.
        statuses[path] = "M" if statuses.get(path) == "D" else "?"

    changes = []
    for path, status in sorted(statuses.items()):
        entry = root / path
        if status == "D":
            changes.append(WorktreeChange(path, status, "deleted"))
        elif entry.is_symlink():
            digest = hashlib.sha256(os.fsencode(os.readlink(entry))).hexdigest()
            changes.append(WorktreeChange(path, status, "symlink", digest))
        elif entry.is_file():
            if path.lower().endswith((".db", ".db-wal", ".db-shm")):
                # Hygiene rejects these. Do not open local databases to calculate a content digest.
                info = entry.stat()
                changes.append(WorktreeChange(path, status, "forbidden", f"{info.st_size}.{info.st_mtime_ns}"))
                continue
            digest = hashlib.sha256()
            source = None
            with entry.open("rb") as stream:
                if read_sources and entry.suffix in {".kt", ".java"}:
                    source = stream.read()
                    digest.update(source)
                else:
                    for chunk in iter(lambda: stream.read(128 * 1024), b""):
                        digest.update(chunk)
            changes.append(WorktreeChange(path, status, "file", digest.hexdigest(), source))
        else:
            raise ValueError(f"无法读取工作树变更: {path}")

    identity = [revision, hashlib.sha256(staged_raw).hexdigest(), unstaged, untracked,
                [(c.path, c.status, c.kind, c.digest) for c in changes]]
    fingerprint = hashlib.sha256(json.dumps(identity).encode("ascii")).hexdigest()
    return WorktreeSnapshot(revision, fingerprint, tuple(changes), staged, unstaged, untracked)


# ── 作用域分类规则 ──────────────────────────────────────────────────────────

# 文件路径 → 作用域的匹配规则(按优先级从高到低)
SCOPE_RULES = [
    ("docs", lambda p: p in {"ci/README.md", "compute-node/README.md", "compute-node/ACP.md",
                             "compute-node/BROWSER_PROFILES.md", "compute-node/MATERIAL_HANDOFFS.md"}),
    # These are packaged inputs, including .md and .py files.
    ("compute_node", lambda p: p.startswith(("compute-node/", "app/src/main/assets/compute-node/"))),
    ("android_full", lambda p: any(part in p for part in ("/assets/", "/jniLibs/", "/resources/"))
     or p.startswith(("runtime/", "assets/"))),
    ("android_jvm", lambda p: p.startswith("app/src/test/toolpkg/")),
    ("localization", lambda p: p.endswith(("/AppLocales.kt", "/locales_config.xml"))),
    # localization: values-* 目录下的资源文件
    (
        "localization",
        lambda p: (
            "/res/values/" in p or "/values-" in p
        ),
    ),
    # script: ci/ 目录下的脚本
    ("script", lambda p: p.startswith("ci/")),
    # android_full: 构建配置或 manifest 变更
    (
        "android_full",
        lambda p: (
            p.endswith("build.gradle.kts")
            or p.endswith("build.gradle")
            or p.endswith("AndroidManifest.xml")
            or p.startswith("gradle/")
            or p == "settings.gradle.kts"
            or p == "gradle.properties"
        ),
    ),
    # android_resources: res/ 下的资源文件(非 values-* 的 XML/drawable 等)
    (
        "android_resources",
        lambda p: (
            ("/res/" in p and p.endswith(".xml"))
            or ("/res/" in p and any(p.endswith(ext) for ext in (".png", ".webp", ".jpg", ".svg")))
            or "/res/" in p
        ),
    ),
    # android_jvm: Kotlin/Java 源码
    (
        "android_jvm",
        lambda p: p.endswith(".kt") or p.endswith(".java"),
    ),
    # docs: Markdown 文件
    ("docs", lambda p: p.endswith(".md") and ("/" not in p or p.startswith("docs/"))),
    # config: 配置文件
    (
        "config",
        lambda p: any(
            p.endswith(ext)
            for ext in (".properties", ".toml", ".yml", ".yaml", ".editorconfig", ".gitignore")
        ),
    ),
]


def classify_file(filepath: str) -> str:
    """将单个文件路径分类到作用域。"""
    filepath = filepath.replace("\\", "/").removeprefix("./")
    for scope, matcher in SCOPE_RULES:
        if matcher(filepath):
            return scope
    # 未匹配的文件归为 "other"
    return "other"


def get_changed_files(base: str) -> list[str]:
    """获取相对于 base 分支的变更文件列表。"""
    raw = worktree_git(PROJECT_ROOT, "diff", "--name-only", "--no-renames", "-z", f"{base}...HEAD", "--")
    return [os.fsdecode(path) for path in raw.split(b"\0")[:-1]]


def scopes_for(paths: list[str]) -> set[str]:
    scopes = {classify_file(p) for p in paths}
    if any(p.endswith("/AppLocales.kt") for p in paths):
        scopes.add("android_jvm")
    return scopes


def needs_full(scopes: set[str]) -> bool:
    """Unknown inputs, including new scope names, must never take the docs shortcut."""
    return bool(scopes - {"docs", "localization", "android_resources", "android_jvm", "compute_node"})


def compute_lanes(scopes: set[str]) -> dict[str, bool]:
    """根据作用域集合计算应运行的 Lane。"""
    # quick_checks 始终运行(卫生检查 + 工程纪律)
    lanes = {
        "debug": bool(scopes - {"docs"}),
        "unit": needs_full(scopes) or bool(scopes & {"android_jvm", "compute_node"}),
        "full": needs_full(scopes),
        "quick_checks": True,
        "localization": "localization" in scopes,
        "android_resources": "android_resources" in scopes or "android_full" in scopes,
        "android_jvm": "android_jvm" in scopes or "android_full" in scopes,
        "android_full": "android_full" in scopes,
        "script": "script" in scopes,
    }
    return lanes


def main() -> int:
    parser = argparse.ArgumentParser(description="PR 作用域分类与 Lane 路由")
    parser.add_argument(
        "--base",
        help="对比的基准(提交模式默认 origin/main，工作树模式默认 HEAD)",
    )
    parser.add_argument(
        "--output",
        choices=["json", "text"],
        default="text",
        help="输出格式(默认: text)",
    )
    source = parser.add_mutually_exclusive_group()
    source.add_argument("--worktree", action="store_true", help="使用暂存、未暂存和未跟踪的实际文件")
    source.add_argument(
        "--files",
        help="直接传入文件列表(用换行分隔),跳过 git diff",
    )
    parser.add_argument("--expect-fingerprint", help="核对工作树输入是否仍与先前一致")
    args = parser.parse_args()
    if args.expect_fingerprint is not None and not args.worktree:
        parser.error("--expect-fingerprint 需要 --worktree")

    # 获取变更文件
    snapshot = None
    if args.worktree:
        try:
            snapshot = capture_worktree(PROJECT_ROOT, args.base or "HEAD")
            snapshot.require_fingerprint(args.expect_fingerprint)
        except (subprocess.SubprocessError, OSError, ValueError) as error:
            print(f"无法检查工作树: {error}", file=sys.stderr)
            return 1
        changed_files = snapshot.paths()
    elif args.files is not None:
        changed_files = [f.strip() for f in args.files.split("\n") if f.strip()]
    else:
        changed_files = get_changed_files(args.base or "origin/main")

    # 分类
    classification: dict[str, int] = defaultdict(int)
    scopes = scopes_for(changed_files)
    for filepath in changed_files:
        classification[classify_file(filepath)] += 1

    # 计算 Lane
    lanes = compute_lanes(scopes)

    # 输出
    if args.output == "json":
        result = {
            "scopes": sorted(scopes),
            "lanes": lanes,
            "changed_files": len(changed_files),
            "classification": dict(classification),
        }
        if snapshot is not None:
            result.update(snapshot.summary())
        print(json.dumps(result, indent=2))
    else:
        if snapshot is not None:
            print(f"Worktree base: {snapshot.base}, statuses: {snapshot.summary()['statuses']}")
        print(f"Changed files: {len(changed_files)}")
        print(f"\nScope classification:")
        for scope in sorted(classification.keys()):
            print(f"  {scope}: {classification[scope]} files")
        print(f"\nLanes to run:")
        for lane, should_run in lanes.items():
            status = "RUN" if should_run else "skip"
            print(f"  [{status}] {lane}")

    return 0


if __name__ == "__main__":
    sys.exit(main())
