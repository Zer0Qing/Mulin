#!/usr/bin/env python3
"""Validate the Spanish resources used for dynamically rendered audit text."""

from collections import Counter
from pathlib import Path
import re
import sys
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[2]
MAIN = ROOT / "app/src/main"
AUDIT_FILE = "strings_spanish_audit.xml"
PLACEHOLDER = re.compile(r"%\d+\$[sd]")
RESIDUE = re.compile(r"[\u3400-\u9fff]|\b(?:MemoryTicker|MuseApp|UpdateNotifier)\b")


def read_strings(locale):
    root = ET.parse(MAIN / "res" / locale / AUDIT_FILE).getroot()
    values = {node.attrib["name"]: node.text or "" for node in root}
    if len(values) != len(root):
        raise ValueError(f"{locale}: duplicate resource keys")
    return values


def main():
    original = read_strings("values")
    spanish = read_strings("values-es")
    errors = []
    if original.keys() != spanish.keys():
        errors.append(f"Resource keys differ: {original.keys() ^ spanish.keys()}")

    source_names = {
        "AgentSettingsPage.kt", "DebugLogPresentation.kt", "DefaultLibraryPresentation.kt",
        "MemorySummaryPresentation.kt", "PluginManagePage.kt", "SpanishCatalogText.kt",
    }
    kotlin = "\n".join(path.read_text() for path in (MAIN / "java").rglob("*.kt") if path.name in source_names)
    used = set(re.findall(r"\bR\.string\.(audit_(?:debug|kb|plugin_market|proactive|memory|skill|tool)_\w+)", kotlin))
    if used - original.keys():
        errors.append(f"Unresolved resource keys: {used - original.keys()}")
    if original.keys() - used:
        errors.append(f"Unused resources: {original.keys() - used}")

    for key, text in spanish.items():
        if not text.strip() or RESIDUE.search(text):
            errors.append(f"{key}: empty or untranslated text")
        if Counter(PLACEHOLDER.findall(text)) != Counter(PLACEHOLDER.findall(original.get(key, ""))):
            errors.append(f"{key}: format arguments differ")

    titles = (MAIN / "java/io/zer0/muse/ui/screen/SpanishCatalogText.kt").read_text()
    skills = (MAIN / "java/io/zer0/muse/tools/SkillExecutor.kt").read_text()
    skill_ids = set(re.findall(r'id = "([^"]+)",\s*name = "[^"]+",', skills))
    localized_ids = set(re.findall(r'"([^"]+)" to R\.string\.audit_skill_', titles))
    if skill_ids - localized_ids != {"http_get", "http_post"} or localized_ids - skill_ids:
        errors.append(f"Built-in skill titles differ: {skill_ids ^ localized_ids}")

    if errors:
        print("\n".join(errors), file=sys.stderr)
        return 1
    print(f"OK: {len(spanish)} Spanish resources and {len(localized_ids)} built-in skill titles")
    return 0


if __name__ == "__main__":
    sys.exit(main())
