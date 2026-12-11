#!/usr/bin/env python3
"""Guard application-wide destructive APIs at their production call sites."""

from __future__ import annotations

import os
import re
import sys
from pathlib import Path

from check_engineering_discipline import mask_non_code

PROJECT_ROOT = Path(__file__).resolve().parents[2]
APP_SOURCE = "app/src/main/java/io/zer0/muse"
BROWSER_OWNER = f"{APP_SOURCE}/tools/BrowserSettings.kt"
APPLICATION_OWNER = f"{APP_SOURCE}/crash/SafeModeDataWipe.kt"
RULES = {
    "webstorage_delete_all_data": (
        BROWSER_OWNER, re.compile(r"\bWebStorage\s*\.\s*getInstance\s*\(\s*\)\s*\.\s*deleteAllData\s*\("),
    ),
    "cookie_remove_all": (BROWSER_OWNER, re.compile(r"\bremoveAllCookies\s*\(")),
    "application_clear_all": (APPLICATION_OWNER, re.compile(r"\bclearApplicationUserData\s*\(")),
}
EXCLUDED = {"build", ".git", ".gradle", ".kotlin", "node_modules"}


def discover_sources(root: Path):
    for directory, children, files in os.walk(root):
        children[:] = [name for name in children if name not in EXCLUDED]
        directory = Path(directory)
        if directory.name not in {"java", "kotlin"} or directory.parent.parent.name != "src":
            continue
        name = directory.parent.name.lower()
        if name.startswith(("test", "androidtest", "testfixtures")):
            children.clear()
            continue
        for child in sorted(directory.rglob("*")):
            if child.suffix in {".kt", ".java"} and child.is_file():
                yield child
        children.clear()


def scan_source(body: str) -> list[tuple[int, str]]:
    masked, _ = mask_non_code(body)
    return [
        (masked.count("\n", 0, match.start()) + 1, name)
        for name, (_, pattern) in RULES.items()
        for match in pattern.finditer(masked)
    ]


def main() -> int:
    files = list(discover_sources(PROJECT_ROOT))
    if len(files) < 300:
        print(f"FAIL: only {len(files)} production sources were discovered")
        return 1

    unique_owners = set()
    violations = []
    for path in files:
        relative = path.relative_to(PROJECT_ROOT).as_posix()
        for line, rule in scan_source(path.read_text(encoding="utf-8", errors="replace")):
            if relative == RULES[rule][0]:
                unique_owners.add(rule)
            else:
                violations.append(f"{relative}:{line} [{rule}]")

    missing = RULES.keys() - unique_owners
    for rule in sorted(missing):
        print(f"FAIL: {rule} was not found in its owner {RULES[rule][0]}")
    for violation in sorted(violations):
        print(f"FAIL: unauthorized application-wide wipe at {violation}")
    if missing or violations:
        return 1

    print(f"OK: {len(RULES)} application-wide wipe APIs use their declared owners across {len(files)} production sources")
    return 0


if __name__ == "__main__":
    sys.exit(main())
