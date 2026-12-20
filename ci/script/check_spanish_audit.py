#!/usr/bin/env python3
"""Validate the Spanish resources used for dynamically rendered audit text."""

from collections import Counter
from pathlib import Path
import re
import sys
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[2]
MAIN = ROOT / "app/src/main"
# These entries live in their application domains alongside older, unrelated audit keys.
AUDIT_KEY = re.compile(
    r"audit_(?:debug|kb|plugin_market|proactive|skill|tool)_\w+"
    r"|audit_memory_(?:facts|today|week|longterm|empty)"
)
PLACEHOLDER = re.compile(r"%\d+\$[sd]")
RESIDUE = re.compile(r"[\u3400-\u9fff]|\b(?:MemoryTicker|MuseApp|UpdateNotifier)\b")


def read_strings(locale):
    values = {}
    for path in sorted((MAIN / "res" / locale).glob("strings*.xml")):
        for node in ET.parse(path).findall("string"):
            key = node.attrib["name"]
            if not AUDIT_KEY.fullmatch(key):
                continue
            if key in values:
                raise ValueError(f"{locale}: duplicate resource key {key}")
            values[key] = node.text or ""
    if len(values) < 407:
        raise ValueError(f"{locale}: incomplete dynamic text resources ({len(values)})")
    return values


def main():
    original = read_strings("values")
    english = read_strings("values-en")
    spanish = read_strings("values-es")
    errors = []
    if original.keys() != spanish.keys():
        errors.append(f"Resource keys differ (values vs values-es): {original.keys() ^ spanish.keys()}")
    if original.keys() != english.keys():
        errors.append(f"Resource keys differ (values vs values-en): {original.keys() ^ english.keys()}")

    source_names = {
        "AgentSettingsPage.kt", "AssistantRepository.kt", "DebugLogPresentation.kt",
        "DefaultLibraryPresentation.kt", "MemorySummaryPresentation.kt",
        "PluginManagePage.kt", "SkillScreen.kt", "SpanishCatalogText.kt",
    }
    sources = {path.name: path.read_text(encoding="utf-8") for path in (MAIN / "java").rglob("*.kt") if path.name in source_names}
    kotlin = "\n".join(sources.values())
    used = set(re.findall(r"\bR\.string\.(audit_(?:debug|kb|plugin_market|proactive|memory|skill|tool)_\w+)", kotlin))
    if used - original.keys():
        errors.append(f"Unresolved resource keys: {used - original.keys()}")
    if original.keys() - used:
        errors.append(f"Unused resources: {original.keys() - used}")

    for name, src in sources.items():
        if re.search(r'configuration\.locales\[0\]\.language\s*[!=]=\s*"es"', src):
            errors.append(f"{name}: hardcoded locales[0].language es check; use usesAuditLocalization()")

    for locale_name, entries in (("values-es", spanish), ("values-en", english)):
        for key, text in entries.items():
            if not text.strip() or RESIDUE.search(text):
                errors.append(f"{locale_name}/{key}: empty or untranslated text")
            if Counter(PLACEHOLDER.findall(text)) != Counter(PLACEHOLDER.findall(original.get(key, ""))):
                errors.append(f"{locale_name}/{key}: format arguments differ")

    titles = sources["SpanishCatalogText.kt"]
    skills = (MAIN / "java/io/zer0/muse/tools/SkillExecutor.kt").read_text(encoding="utf-8")
    skill_ids = set(re.findall(r'id = "([^"]+)",\s*name = "[^"]+",', skills))
    localized_ids = set(re.findall(r'"([^"]+)" to R\.string\.audit_skill_', titles))
    if skill_ids - localized_ids != {"http_get", "http_post"} or localized_ids - skill_ids:
        errors.append(f"Built-in skill titles differ: {skill_ids ^ localized_ids}")

    if errors:
        print("\n".join(errors), file=sys.stderr)
        return 1
    print(f"OK: {len(spanish)} es/en audit resources and {len(localized_ids)} built-in skill titles")
    return 0


if __name__ == "__main__":
    sys.exit(main())
