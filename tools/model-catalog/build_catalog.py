#!/usr/bin/env python3
"""Build the schema 1 model catalog from a baseline and audited route data."""

from __future__ import annotations

import argparse
import json
from datetime import datetime, timezone
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
BUILTIN = ROOT / "app/src/main/assets/model-catalog.json"
ROUTES = Path(__file__).with_name("route_overrides.json")
TOKEN_FIELDS = ("context", "maxInput", "maxOutput")
BOOLEAN_FIELDS = ("image", "video", "audio", "reasoning")
STRING_LIST_FIELDS = ("inputModalities", "outputModalities", "thinkingLevels")


def unique_keys(pairs):
    result = {}
    for key, value in pairs:
        if key in result:
            raise ValueError(f"Duplicate JSON key: {key}")
        result[key] = value
    return result


def load(path: Path) -> dict:
    return json.loads(path.read_text(encoding="utf-8"), object_pairs_hook=unique_keys)


def validate_catalog(catalog: dict) -> None:
    if type(catalog.get("schemaVersion")) is not int or catalog["schemaVersion"] != 1:
        raise ValueError("Expected schemaVersion 1")
    published = datetime.fromisoformat(catalog["publishedAt"])
    if published.utcoffset() is None:
        raise ValueError("publishedAt must include a timezone")
    providers = catalog.get("providers")
    if not isinstance(providers, dict) or not providers:
        raise ValueError("Expected a nonempty providers object")
    for provider_id, models in providers.items():
        if not provider_id.strip() or not isinstance(models, dict):
            raise ValueError(f"Invalid provider: {provider_id}")
        for model_id, entry in models.items():
            if not model_id.strip() or not isinstance(entry, dict):
                raise ValueError(f"Invalid model: {provider_id}/{model_id}")
            validate_entry(f"{provider_id}/{model_id}", entry)


def validate_entry(route: str, entry: dict) -> None:
    for field in TOKEN_FIELDS:
        value = entry.get(field)
        if value is not None and (type(value) is not int or not 0 < value <= 2**31 - 1):
            raise ValueError(f"{route}: invalid {field}")
    for field in BOOLEAN_FIELDS:
        value = entry.get(field)
        if value is not None and type(value) is not bool:
            raise ValueError(f"{route}: invalid {field}")
    for field in STRING_LIST_FIELDS:
        if field in entry and (
            not isinstance(entry[field], list) or not all(isinstance(item, str) for item in entry[field])
        ):
            raise ValueError(f"{route}: invalid {field}")
    if not isinstance(entry.get("name"), str) or not entry["name"].strip():
        raise ValueError(f"{route}: missing name")
    if "defaultThinkingLevel" in entry and not isinstance(entry["defaultThinkingLevel"], str):
        raise ValueError(f"{route}: invalid defaultThinkingLevel")
    tool = entry.get("toolUse")
    if tool is not None and (
        not isinstance(tool, dict)
        or type(tool.get("supportsTools", False)) is not bool
        or any(not isinstance(tool.get(field, ""), str) for field in ("dialect", "toolResultFormat"))
    ):
        raise ValueError(f"{route}: invalid toolUse")
    compat = entry.get("compat")
    if compat is not None and (
        not isinstance(compat, dict)
        or any(compat.get(field) is not None and not isinstance(compat[field], str)
               for field in ("thinkingFormat", "reasoningProfile"))
    ):
        raise ValueError(f"{route}: invalid compat")


def import_route_names(providers: dict, upstream: dict, modelsdev: dict) -> None:
    for provider_id, models in upstream["providers"].items():
        bucket = providers.setdefault(provider_id, {})
        labels = modelsdev.get(provider_id, {}).get("models", {})
        for model_id, entry in models.items():
            if model_id not in bucket:
                name = entry.get("name") or labels.get(model_id, {}).get("name") or model_id
                bucket[model_id] = {"name": name}


def apply_routes(providers: dict, audited: dict) -> None:
    for provider_id, models in audited["providers"].items():
        bucket = providers.setdefault(provider_id, {})
        for model_id, record in models.items():
            if not record.get("source"):
                raise ValueError(f"{provider_id}/{model_id}: missing route source")
            fields = record["fields"]
            if not isinstance(fields, dict):
                raise ValueError(f"{provider_id}/{model_id}: invalid route fields")
            entry = bucket.setdefault(model_id, {"name": record.get("name", model_id)})
            for field, value in fields.items():
                if value is None:
                    entry.pop(field, None)
                else:
                    entry[field] = value


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--base", action="append", type=Path, help="Base catalog, first use takes precedence")
    parser.add_argument("--routes", type=Path, default=ROUTES)
    parser.add_argument("--hana", type=Path, help="Optional import of new route IDs and names")
    parser.add_argument("--modelsdev", type=Path, help="Optional exact provider/model labels for the import")
    parser.add_argument("--out", type=Path)
    parser.add_argument("--published-at", help="Override publishedAt; defaults to the current UTC timestamp")
    parser.add_argument("--check", type=Path, help="Validate a schema 1 catalog and exit")
    args = parser.parse_args()
    if args.check:
        validate_catalog(load(args.check))
        print(f"Validated {args.check}")
        return
    if not args.out:
        parser.error("--out is required to build a catalog")
    if args.modelsdev and not args.hana:
        parser.error("--modelsdev requires --hana")

    providers = {}
    for base_path in args.base or [BUILTIN]:
        baseline = load(base_path)
        validate_catalog(baseline)
        for provider_id, models in baseline["providers"].items():
            bucket = providers.setdefault(provider_id, {})
            for model_id, entry in models.items():
                bucket.setdefault(model_id, entry)
    if args.hana:
        import_route_names(providers, load(args.hana), load(args.modelsdev) if args.modelsdev else {})
    apply_routes(providers, load(args.routes))

    published = args.published_at or datetime.now(timezone.utc).isoformat(timespec="milliseconds").replace("+00:00", "Z")
    catalog = {"schemaVersion": 1, "publishedAt": published, "providers": providers}
    validate_catalog(catalog)
    args.out.parent.mkdir(parents=True, exist_ok=True)
    args.out.write_text(json.dumps(catalog, ensure_ascii=False, indent=0, separators=(",", ":")), encoding="utf-8")
    print(f"{args.out}: {len(providers)} providers, {sum(map(len, providers.values()))} models")


if __name__ == "__main__":
    main()
