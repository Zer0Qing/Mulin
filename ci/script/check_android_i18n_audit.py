#!/usr/bin/env python3
"""Reusable automated Android localization and layout-regression audit.

Checks any Android repository for:
1. Resource key and format-placeholder parity across values/, values-en/, and values-es/.
2. Hardcoded user-visible CJK literals in Kotlin files (outside comments and matcher tables).
3. Unsafe configuration.locales[0] access without isEmpty / getOrNull / runCatching guards.
4. Compose narrow-column heuristic (Row containing Text with weight(...) beside a button).

Usage:
  python3 ci/script/check_android_i18n_audit.py [--root .] [--res-dir app/src/main/res]
                                                [--src-dir app/src/main/java] [--json] [--strict]
"""
from __future__ import annotations

import argparse
import json
import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

PLACEHOLDER_RE = re.compile(r"%(?:\d+\$)?[-+# 0,(]*\d*(?:\.\d+)?[a-zA-Z%]")
CJK_STRING_RE = re.compile(r'"([^"\\\n]*(?:\\.)*[^"\\\n]*[\u3400-\u9fff][^"\\\n]*)"')
UNSAFE_LOCALE_RE = re.compile(r"\.locales\[0\]")
SAFE_CONTEXT_RE = re.compile(r"isEmpty|getOrNull|runCatching|primaryLocale|usesAuditLocalization")
IGNORE_FILE_NAMES = {"LegacyDisplayText.kt"}


def parse_strings(path: Path) -> dict[str, str]:
    root = ET.parse(path).getroot()
    out: dict[str, str] = {}
    for elem in root.findall("string"):
        name = elem.attrib.get("name")
        if not name or elem.attrib.get("translatable", "").lower() == "false":
            continue
        out[name] = "".join(elem.itertext())
    return out


def placeholders(text: str) -> list[str]:
    return sorted(p for p in PLACEHOLDER_RE.findall(text) if p != "%%")


def audit_resource_parity(res_dir: Path, locales: list[str]) -> list[dict]:
    findings: list[dict] = []
    base_dir = res_dir / "values"
    if not base_dir.is_dir():
        return findings

    base_map: dict[str, tuple[str, str]] = {}
    for base_xml in sorted(base_dir.glob("strings*.xml")):
        try:
            for k, v in parse_strings(base_xml).items():
                base_map[k] = (v, base_xml.name)
        except ET.ParseError as exc:
            findings.append({"check": "xml_parse", "severity": "ERROR", "file": str(base_xml), "detail": str(exc)})

    for loc in locales:
        loc_dir = res_dir / f"values-{loc}"
        if not loc_dir.is_dir():
            continue
        loc_map: dict[str, tuple[str, str]] = {}
        for loc_xml in sorted(loc_dir.glob("strings*.xml")):
            try:
                for k, v in parse_strings(loc_xml).items():
                    loc_map[k] = (v, loc_xml.name)
            except ET.ParseError as exc:
                findings.append({"check": "xml_parse", "severity": "ERROR", "file": str(loc_xml), "detail": str(exc)})

        missing = sorted(set(base_map) - set(loc_map))
        extra = sorted(set(loc_map) - set(base_map))
        if missing:
            findings.append({
                "check": "resource_missing_keys",
                "severity": "ERROR",
                "file": str(loc_dir),
                "detail": f"{len(missing)} missing keys (sample: {missing[:5]})",
            })
        if extra:
            findings.append({
                "check": "resource_extra_keys",
                "severity": "WARN",
                "file": str(loc_dir),
                "detail": f"{len(extra)} extra keys (sample: {extra[:5]})",
            })
        for k in sorted(set(base_map) & set(loc_map)):
            bv, _ = base_map[k]
            lv, lname = loc_map[k]
            bp, lp = placeholders(bv), placeholders(lv)
            if bp != lp:
                findings.append({
                    "check": "placeholder_mismatch",
                    "severity": "ERROR",
                    "file": f"{loc_dir}/{lname}:{k}",
                    "detail": f"base={bp} != {loc}={lp}",
                })
            if loc in ("es", "en") and re.search(r"[\u3400-\u9fff]", lv):
                findings.append({
                    "check": "cjk_residue_xml",
                    "severity": "ERROR",
                    "file": f"{loc_dir}/{lname}:{k}",
                    "detail": f"CJK characters left in values-{loc}",
                })
            if re.search(r"(?<!\\)'", lv) and not (lv.startswith('"') and lv.endswith('"')):
                findings.append({
                    "check": "unescaped_apostrophe",
                    "severity": "ERROR",
                    "file": f"{loc_dir}/{lname}:{k}",
                    "detail": "Unescaped apostrophe breaks Android aapt2 resource compilation",
                })
    return findings


def strip_kotlin_comments(text: str) -> str:
    text = re.sub(r"/\*.*?\*/", lambda m: "\n" * m.group(0).count("\n"), text, flags=re.S)
    return re.sub(r"//.*", "", text)


def audit_kotlin_sources(src_dir: Path, root: Path) -> dict:
    unsafe_locales: list[dict] = []
    cjk_literals: list[dict] = []
    narrow_rows: list[dict] = []
    if not src_dir.is_dir():
        return {"unsafe_locales": unsafe_locales, "cjk_literals": cjk_literals, "narrow_rows": narrow_rows}

    for kt in sorted(src_dir.rglob("*.kt")):
        rel = str(kt.relative_to(root))
        raw = kt.read_text(encoding="utf-8", errors="ignore")
        cleaned = strip_kotlin_comments(raw)
        lines = cleaned.splitlines()

        for i, line in enumerate(lines, 1):
            if UNSAFE_LOCALE_RE.search(line):
                ctx = "\n".join(lines[max(0, i - 3):min(len(lines), i + 1)])
                if not SAFE_CONTEXT_RE.search(ctx):
                    unsafe_locales.append({"file": f"{rel}:{i}", "line": line.strip()[:120]})

            if kt.name not in IGNORE_FILE_NAMES and CJK_STRING_RE.search(line):
                cjk_literals.append({"file": f"{rel}:{i}", "line": line.strip()[:120]})

        # Heuristic: Row block with Modifier.weight(...) and Button/CapsuleButton nearby
        for m in re.finditer(r"\bRow\s*\(", cleaned):
            start_line = cleaned[:m.start()].count("\n") + 1
            snippet = cleaned[m.start():m.start() + 650]
            if "Text(" in snippet and re.search(r"\.weight\(", snippet) and re.search(r"(CapsuleButton|OutlinedButton|Button\()", snippet):
                narrow_rows.append({"file": f"{rel}:{start_line}", "detail": "Row + weight() + Button (check narrow-column text wrap)"})

    return {"unsafe_locales": unsafe_locales, "cjk_literals": cjk_literals, "narrow_rows": narrow_rows}


def main() -> int:
    ap = argparse.ArgumentParser(description="Reusable Android i18n & layout audit")
    ap.add_argument("--root", default=".", help="Repository root")
    ap.add_argument("--res-dir", default="app/src/main/res", help="Relative Android res directory")
    ap.add_argument("--src-dir", default="app/src/main/java", help="Relative Kotlin source directory")
    ap.add_argument("--locales", default="es,en", help="Comma-separated locales to validate")
    ap.add_argument("--json", action="store_true", help="Emit JSON report")
    ap.add_argument("--strict", action="store_true", help="Fail on WARN-level resource findings too")
    args = ap.parse_args()

    root = Path(args.root).resolve()
    res_dir = root / args.res_dir
    src_dir = root / args.src_dir
    locales = [x.strip() for x in args.locales.split(",") if x.strip()]

    res_findings = audit_resource_parity(res_dir, locales)
    kt_findings = audit_kotlin_sources(src_dir, root)

    errors = [f for f in res_findings if f["severity"] == "ERROR"]
    warns = [f for f in res_findings if f["severity"] == "WARN"]

    report = {
        "root": str(root),
        "locales": locales,
        "resource_errors": len(errors),
        "resource_warnings": len(warns),
        "unsafe_locales_count": len(kt_findings["unsafe_locales"]),
        "cjk_literals_count": len(kt_findings["cjk_literals"]),
        "narrow_row_candidates_count": len(kt_findings["narrow_rows"]),
        "resource_findings": res_findings[:50],
        "unsafe_locales_sample": kt_findings["unsafe_locales"][:15],
        "cjk_literals_sample": kt_findings["cjk_literals"][:15],
        "narrow_row_sample": kt_findings["narrow_rows"][:10],
    }

    if args.json:
        print(json.dumps(report, ensure_ascii=False, indent=2))
    else:
        print(
            f"i18n_audit: res_errors={report['resource_errors']} res_warnings={report['resource_warnings']} "
            f"unsafe_locales={report['unsafe_locales_count']} cjk_literals={report['cjk_literals_count']} "
            f"narrow_row_candidates={report['narrow_row_candidates_count']}"
        )
        for item in errors[:10]:
            print(f"  [ERROR] {item['check']} {item['file']}: {item['detail']}")

    if errors or (args.strict and warns):
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
