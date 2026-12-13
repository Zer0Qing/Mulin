"""Project debt receipts onto the aggregate fields allowed in nightly summaries."""

import re

LABEL = re.compile(r"[A-Za-z0-9][A-Za-z0-9_.:-]{0,79}")
DIGEST = re.compile(r"[0-9a-f]{64}")
COUNTS = ("current", "previous", "introduced", "persistent", "resolved", "unknown")
OVERLAP = ("located_lines", "multiple_findings_lines", "cross_scanner_lines",
           "additional_findings_on_shared_lines")
EXIT_CODES = {"pass": 0, "fail": 1, "unknown": 2}


def count(value):
    if type(value) is not int or value < 0:
        raise ValueError("invalid_debt_count")
    return value


def distribution(values, total):
    if not isinstance(values, dict):
        raise ValueError("invalid_debt_distribution")
    if any(not LABEL.fullmatch(label) for label in values):
        raise ValueError("invalid_debt_label")
    if sum(count(value) for value in values.values()) != total:
        raise ValueError("inconsistent_debt_distribution")
    return dict(values)


def metrics(document):
    gate = document["gate"]["status"]
    if (type(document.get("schema_version")) is not int or document["schema_version"] != 1
            or gate not in EXIT_CODES
            or count(document["gate"]["exit_code"]) != EXIT_CODES[gate]):
        raise ValueError("unknown_debt_schema_or_gate")
    totals = {key: document["counts"][key] for key in COUNTS}
    for value in totals.values():
        if value is not None:
            count(value)
    total = totals["current"]
    scope = document["gate"].get("scope_sha256")
    if (total is None and scope is not None) or (scope is not None and not DIGEST.fullmatch(scope)):
        raise ValueError("invalid_debt_scope")
    if gate == "pass" and (
        any(value is None for value in totals.values())
        or scope is None
        or totals["introduced"] != 0
        or totals["unknown"] != 0
        or total != totals["persistent"]
        or totals["previous"] != totals["persistent"] + totals["resolved"]
    ):
        raise ValueError("inconsistent_debt_pass")
    overlap = document["overlap"]
    if total is None:
        if overlap is not None or gate != "unknown":
            raise ValueError("invalid_missing_debt_inventory")
    else:
        overlap = {key: count(overlap[key]) for key in OVERLAP}
        located, repeated, cross_scanner, additional = (overlap[key] for key in OVERLAP)
        if not (cross_scanner <= repeated <= located and repeated <= additional
                and located + additional <= total):
            raise ValueError("inconsistent_debt_overlap")
    return {
        "schema_version": 1,
        "gate": {"status": gate, "exit_code": EXIT_CODES[gate], "scope_sha256": scope},
        "counts": totals,
        "by_rule": distribution(document.get("by_rule", {}), total or 0),
        "by_module": distribution(document.get("by_module", {}), total or 0),
        "overlap": overlap,
    }


def ranking(title, values, previous):
    top = sorted(values.items(), key=lambda item: (-item[1], item[0]))[:10]
    if not top:
        return []
    lines = ["", f"**{title}**", ""]
    for label, value in top:
        change = "" if previous is None else f"（较上次 {value - previous.get(label, 0):+d}）"
        lines.append(f"- `{label}` · {value}{change}")
    return lines


def summary(current, previous, previous_url):
    if current is None:
        return ["未验证。缺少有效的本轮债务统计。"]
    statuses = {"pass": "通过", "fail": "失败", "unknown": "未验证"}
    lines = [f"债务门禁 **{statuses[current['gate']['status']]}**。"]
    totals = current["counts"]
    if totals["current"] is not None:
        lines.append(f"本轮扫描记录 {totals['current']} 条。")
    if all(totals[key] is not None for key in COUNTS[1:]):
        lines.append(
            f"扫描基线 {totals['previous']} 条，新增 {totals['introduced']}，"
            f"持续 {totals['persistent']}，已消除 {totals['resolved']}，"
            f"归因未验证 {totals['unknown']}。"
        )
    scope = current["gate"]["scope_sha256"]
    comparable = previous and scope and previous["gate"]["scope_sha256"] == scope
    if comparable:
        change = totals["current"] - previous["counts"]["current"]
        lines.append(f"较[上次可比夜测]({previous_url})扫描记录净变化 **{change:+d}** 条。")
    else:
        lines.append("较上次夜测的变化未验证。")
    if overlap := current["overlap"]:
        lines.append(f"重复报告位置 {overlap['multiple_findings_lines']} 处，"
                     f"其中跨扫描器 {overlap['cross_scanner_lines']} 处，"
                     f"同位置额外记录 {overlap['additional_findings_on_shared_lines']} 条。")
    lines.extend(ranking("规则排名", current["by_rule"], previous["by_rule"] if comparable else None))
    lines.extend(ranking("模块排名", current["by_module"], previous["by_module"] if comparable else None))
    return lines
