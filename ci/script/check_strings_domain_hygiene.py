#!/usr/bin/env python3
"""
check_strings_domain_hygiene.py — 多语言字符串资源 9 业务域归口门禁。

扫描 app/src/main/res/values*/strings*.xml，确保所有字符串资源文件均归属
9 个固定业务域，防止再次出现按工单、审计批次或临时功能命名的碎片文件。

用法：
  py -3 ci/script/check_strings_domain_hygiene.py
"""

from __future__ import annotations

import sys
from pathlib import Path

PROJECT_ROOT = Path(__file__).resolve().parents[2]
RES_DIR = PROJECT_ROOT / "app" / "src" / "main" / "res"

ALLOWED_STRINGS_FILES = frozenset(
    {
        "strings.xml",
        "strings_common.xml",
        "strings_home.xml",
        "strings_chat.xml",
        "strings_agent.xml",
        "strings_knowledge.xml",
        "strings_media.xml",
        "strings_tools.xml",
        "strings_settings.xml",
    }
)


def main() -> int:
    locale_dirs = sorted(
        p for p in RES_DIR.iterdir() if p.is_dir() and p.name.startswith("values")
    )
    total_files = 0
    violations: list[str] = []

    for locale_dir in locale_dirs:
        for xml_file in sorted(locale_dir.glob("strings*.xml")):
            total_files += 1
            if xml_file.name not in ALLOWED_STRINGS_FILES:
                rel = str(xml_file.relative_to(PROJECT_ROOT)).replace("\\", "/")
                violations.append(rel)

    if violations:
        print(
            f"[strings-domain] FAILED — 发现 {len(violations)} 个非标准业务域字符串分片:"
        )
        for path in violations:
            print(f"  {path}")
        print(
            "修复方式: 请将词条并入对应业务域文件 "
            f"({', '.join(sorted(ALLOWED_STRINGS_FILES))})，禁止新建工单/批次命名分片。"
        )
        return 1

    print(
        f"[strings-domain] PASS — {len(locale_dirs)} 个资源目录共 {total_files} 个字符串文件均归属 9 大业务域"
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
