"""Compare individual UI findings. A comparison never changes the original gate verdict."""
from collections import Counter, defaultdict
import hashlib
import json
import os
from pathlib import Path
import re

GATES = {"check_ui_copy_budget", "check_touch_target", "check_row_text_width",
         "check_component_convergence"}
FUNCTION = re.compile(r"\bfun\s+(?:<.*?>\s+)?([\w.]+)\s*\(")


def digest(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def capture(script: str, root: Path, baseline: Path, hits: dict) -> None:
    """Record all occurrences, including those within a per-file allowance, without source text."""
    destination = os.environ.get("MULIN_FINDINGS")
    if not destination:
        return
    gate = Path(script).stem
    rules = [Path(script), Path(__file__), Path(__file__).with_name("baseline_utils.py"), baseline]
    matches = []
    for path, entries in sorted(hits.items()):
        lines = (root / path).read_text(encoding="utf-8").splitlines()
        owner = ""
        owners = []
        for line in lines:
            declaration = FUNCTION.search(line)
            if declaration:
                owner = declaration[1]
            owners.append(owner)
        for number, detail in entries:
            index = number - 1
            # The adjacent control, expression and resource key distinguish equal counts.
            rule = detail if gate == "check_component_convergence" else gate
            source = detail if gate == "check_touch_target" else lines[index].strip()
            context = [line.strip() for line in lines[max(0, index - 2):index + 5] if line.strip()]
            if source.startswith("import "):
                context = [source]
            matches.append([path, number, rule, owners[index], digest(source.encode()),
                            digest("\n".join(context).encode())])
    data = {"gate": gate, "rules": [digest(p.read_bytes()) for p in rules], "matches": matches}
    Path(destination).write_text(json.dumps(data, ensure_ascii=False), encoding="utf-8")


def compare(before: list, after: list) -> dict:
    # Match exact duplicates as a multiset first. Line offsets are locations, never identities.
    def index(rows):
        result = defaultdict(list)
        for path, line, rule, owner, source, context in rows:
            result[path, rule, owner, source, context].append(line)
        return result

    old, new = index(before), index(after)
    missing, extra = defaultdict(list), defaultdict(list)
    for key in sorted(set(old) | set(new)):
        path, rule, owner, source, _ = key
        count = min(len(old[key]), len(new[key]))
        for grouped, lines in ((missing, old[key]), (extra, new[key])):
            for number in lines[count:]:
                grouped[rule, source].append([path, number, owner])
    changes = []
    for key in sorted(set(missing) | set(extra)):
        left, right = missing[key], extra[key]
        # Same text in a different control/file is a candidate move, never an automatic waiver.
        for i in range(max(len(left), len(right))):
            src = left[i] if i < len(left) else None
            dst = right[i] if i < len(right) else None
            kind = "move_or_context" if src and dst else ("added" if dst else "removed")
            changes.append({"kind": kind, "rule": key[0], "before": src, "after": dst})
    return {"counts": dict(Counter(change["kind"] for change in changes)), "changes": changes}


def finish(log: Path, code: int | None, previous: Path | None, crashed: bool) -> str:
    """Only a completed gate with its matching raw log can supply comparison evidence."""
    current = log.with_suffix(".findings.json")
    if code not in (0, 1) or crashed or not current.is_file():
        return "UNKNOWN (incomplete scan)"
    data = json.loads(current.read_text(encoding="utf-8"))
    data["exit"] = code
    data["log"] = digest(log.read_bytes())
    data["inventory"] = digest(json.dumps(data["matches"]).encode())
    current.write_text(json.dumps(data, ensure_ascii=False), encoding="utf-8")
    if previous is None:
        return "UNKNOWN (no previous run)"
    try:
        old = json.loads((previous / current.name).read_text(encoding="utf-8"))
        receipt = json.loads((previous / "result.json").read_text(encoding="utf-8"))
        if (receipt["status"] not in {"OK", "FAILED", "PARTIAL"} or not receipt["fingerprint"]
                or receipt["checks"][log.stem]["exit"] != old["exit"]):
            return "UNKNOWN (incomplete previous run)"
        if (old["exit"] not in (0, 1) or old["gate"] != data["gate"] or old["rules"] != data["rules"]
                or old["log"] != digest((previous / log.name).read_bytes())
                or old["inventory"] != digest(json.dumps(old["matches"]).encode())):
            return "UNKNOWN (rules or evidence differ)"
        diff = compare(old["matches"], data["matches"])
    except (OSError, TypeError, ValueError, KeyError):
        return "UNKNOWN (invalid or missing evidence)"
    log.with_suffix(".delta.json").write_text(json.dumps(diff, ensure_ascii=False, indent=2), encoding="utf-8")
    if diff["counts"].keys() - {"removed"}:
        return f"REVIEW {diff['counts']}"
    return f"recorded changes {diff['counts']}"
