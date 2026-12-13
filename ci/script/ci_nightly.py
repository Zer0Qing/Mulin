"""Plan nightly verification and publish a minimal, provenance-bound receipt."""

from __future__ import annotations

import argparse
import io
import json
import os
from pathlib import Path
import re
import sys
import urllib.request
import zipfile
import zlib

import ci_nightly_debt as debt

REPOSITORY = "Zer0Qing/Mulin"
WORKFLOW = ".github/workflows/nightly.yml"
MAX_BYTES = 4 * 1024 * 1024
SHA = re.compile(r"[0-9a-f]{40}")
EVIDENCE_ERRORS = (OSError, ValueError, KeyError, TypeError, AttributeError,
                   RuntimeError, zipfile.BadZipFile, zlib.error)


class SafeRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        if not newurl.startswith("https://"):
            raise ValueError("insecure_redirect")
        redirected = super().redirect_request(req, fp, code, msg, headers, newurl)
        if redirected is not None:
            redirected.remove_header("Authorization")
        return redirected


class ActionsAPI:
    def __init__(self, token: str):
        self.token = token
        self.opener = urllib.request.build_opener(SafeRedirect())

    def get(self, endpoint: str, raw: bool = False):
        if not endpoint.startswith(f"/repos/{REPOSITORY}/actions/"):
            raise ValueError("unexpected_endpoint")
        request = urllib.request.Request(
            "https://api.github.com" + endpoint,
            headers={"Authorization": "Bearer " + self.token,
                     "Accept": "application/vnd.github+json",
                     "X-GitHub-Api-Version": "2022-11-28"},
        )
        with self.opener.open(request, timeout=10) as response:
            data = response.read(MAX_BYTES + 1)
        if len(data) > MAX_BYTES:
            raise ValueError("oversized_response")
        return data if raw else json.loads(data)

    def artifacts(self, run_id: int) -> list:
        if not positive(run_id):
            raise ValueError("invalid_run_id")
        listing = self.get(f"/repos/{REPOSITORY}/actions/runs/{run_id}/artifacts?per_page=100")
        return listing["artifacts"]

    def read_json(self, artifact_id: int, member: str, members: set[str]):
        if not positive(artifact_id):
            raise ValueError("invalid_artifact_id")
        data = self.get(f"/repos/{REPOSITORY}/actions/artifacts/{artifact_id}/zip", raw=True)
        with zipfile.ZipFile(io.BytesIO(data)) as archive:
            if len(archive.namelist()) != len(members) or set(archive.namelist()) != members:
                raise ValueError("unexpected_artifact_members")
            if archive.getinfo(member).file_size > MAX_BYTES:
                raise ValueError("oversized_artifact_member")
            return json.loads(archive.read(member))


def positive(value) -> bool:
    return type(value) is int and value > 0


def artifact_id(artifacts: list, name: str) -> int | None:
    matches = [artifact for artifact in artifacts if artifact.get("name") == name]
    if len(matches) != 1 or matches[0].get("expired") is not False:
        return None
    identifier = matches[0].get("id")
    return identifier if positive(identifier) else None


def trusted(context: dict) -> bool:
    return (context.get("repository") == REPOSITORY
            and context.get("ref") == "refs/heads/main"
            and context.get("workflow_ref") == f"{REPOSITORY}/{WORKFLOW}@refs/heads/main"
            and context.get("event") in {"schedule", "workflow_dispatch"}
            and SHA.fullmatch(context.get("sha", "")) is not None
            and all(positive(context.get(key)) for key in ("run_id", "run_number", "run_attempt")))


def reusable_passed(result: str, gate: str, checked_sha: str, sha: str) -> bool:
    return result == "success" and gate == "true" and checked_sha == sha


def trusted_run(run: dict) -> bool:
    return (run.get("head_branch") == "main"
            and SHA.fullmatch(run.get("head_sha", "")) is not None
            and run.get("path") == WORKFLOW
            and run.get("event") in {"schedule", "workflow_dispatch"}
            and run.get("repository", {}).get("full_name") == REPOSITORY
            and run.get("head_repository", {}).get("full_name") == REPOSITORY
            and all(positive(run.get(key)) for key in ("id", "run_number", "run_attempt")))


def bound_receipt(run: dict, receipt: dict) -> bool:
    return (trusted_run(run) and trusted(receipt)
            and receipt.get("schema_version") == 1
            and receipt.get("sha") == run.get("head_sha")
            and receipt.get("event") == run.get("event")
            and receipt.get("run_id") == run.get("id")
            and receipt.get("run_number") == run.get("run_number")
            and receipt.get("run_attempt") == run.get("run_attempt"))


def verified_receipt(run: dict, receipt: dict, sha: str) -> bool:
    return (bound_receipt(run, receipt) and run.get("head_sha") == sha
            and run.get("status") == "completed" and run.get("conclusion") == "success"
            and receipt.get("executed") is True
            and receipt.get("verified") is True
            and reusable_passed(receipt.get("reusable_result"), receipt.get("reusable_gate"),
                                receipt.get("checked_sha"), sha)
            and positive(receipt.get("debug_artifact"))
            and debt.metrics(receipt["debt"])["gate"]["status"] == "pass")


def decide(context: dict, run: dict | None, receipt: dict | None) -> dict:
    plan = {"run_checks": True, "reason": "no_trusted_history", "previous_run": None}
    if not trusted(context):
        return {**plan, "run_checks": False, "reason": "untrusted_source"}
    if context["event"] == "workflow_dispatch" or context["run_attempt"] > 1:
        return {**plan, "reason": "manual_full_verification"}
    if run and receipt and verified_receipt(run, receipt, context["sha"]):
        return {"run_checks": False, "reason": "previous_full_pass_same_sha", "previous_run": run["id"]}
    return plan


def prior_runs(api: ActionsAPI, context: dict) -> list:
    runs = api.get(f"/repos/{REPOSITORY}/actions/workflows/nightly.yml/runs?branch=main&per_page=100")
    numbers = [run.get("run_number") for run in runs["workflow_runs"]]
    if any(not positive(number) for number in numbers) or len(set(numbers)) != len(numbers):
        raise ValueError("invalid_history_order")
    candidates = [run for run in runs["workflow_runs"] if run["run_number"] < context["run_number"]]
    return sorted(candidates, key=lambda run: run["run_number"], reverse=True)


def history_receipt(api: ActionsAPI, run: dict) -> dict | None:
    if not trusted_run(run) or run.get("status") != "completed":
        return None
    name = f"nightly-state-{run['id']}-{run['run_attempt']}"
    identifier = artifact_id(api.artifacts(run["id"]), name)
    if identifier is None:
        return None
    receipt = api.read_json(identifier, "receipt.json", {"receipt.json", "summary.md"})
    return receipt if bound_receipt(run, receipt) else None


def previous_debt(api: ActionsAPI, context: dict) -> tuple[dict | None, str | None]:
    for run in prior_runs(api, context)[:7]:
        try:
            receipt = history_receipt(api, run)
            if receipt and receipt.get("executed") is True and receipt.get("debt") is not None:
                comparable = debt.metrics(receipt["debt"])
                if comparable["gate"]["scope_sha256"] is not None:
                    return comparable, run_url(run["id"])
        except EVIDENCE_ERRORS:
            print("A prior night's debt evidence is invalid or unavailable.")
            continue
    return None, None


def write_json(path: Path, data: dict):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(data, indent=2, sort_keys=True) + "\n", encoding="utf-8")


def environment() -> dict:
    return {"repository": os.environ.get("GITHUB_REPOSITORY", ""),
            "ref": os.environ.get("GITHUB_REF", ""),
            "workflow_ref": os.environ.get("GITHUB_WORKFLOW_REF", ""),
            "event": os.environ.get("GITHUB_EVENT_NAME", ""),
            "sha": os.environ.get("GITHUB_SHA", ""),
            "run_id": int(os.environ["GITHUB_RUN_ID"]),
            "run_number": int(os.environ["GITHUB_RUN_NUMBER"]),
            "run_attempt": int(os.environ["GITHUB_RUN_ATTEMPT"])}


def plan_command(args) -> int:
    context = environment()
    plan = decide(context, None, None)
    if trusted(context) and context["event"] == "schedule" and context["run_attempt"] == 1:
        try:
            api = ActionsAPI(os.environ["GH_TOKEN"])
            runs = prior_runs(api, context)
            if runs and runs[0].get("head_sha") == context["sha"] and runs[0].get("conclusion") == "success":
                plan = decide(context, runs[0], history_receipt(api, runs[0]))
        except EVIDENCE_ERRORS:
            print("History unavailable or invalid; full verification required.")
            plan["reason"] = "history_unavailable"
    plan["context"] = context
    write_json(args.output, plan)
    if args.github_output:
        with args.github_output.open("a", encoding="utf-8") as output:
            output.write(f"run_checks={str(plan['run_checks']).lower()}\n")
            output.write(f"plan_attempt={context['run_attempt']}\n")
    print("Nightly plan: " + plan["reason"])
    return 0 if trusted(context) else 1


def run_url(run_id: int) -> str:
    return f"https://github.com/{REPOSITORY}/actions/runs/{run_id}"


def current_artifacts(api: ActionsAPI, context: dict) -> tuple[dict | None, int | None]:
    artifacts = api.artifacts(context["run_id"])
    suffix = f"{context['sha']}-{context['run_id']}-{context['run_attempt']}"
    debt_id = artifact_id(artifacts, f"debt-summary-{suffix}")
    debug_id = artifact_id(artifacts, f"debug-apk-{suffix}")
    if debt_id is None:
        return None, debug_id
    try:
        document = api.read_json(debt_id, "debt.json", {"debt.json"})
        return debt.metrics(document), debug_id
    except EVIDENCE_ERRORS:
        print("Current debt summary evidence is invalid or unavailable.")
        return None, debug_id


def finalize_command(args) -> int:
    context = environment()
    plan = json.loads(args.plan.read_text(encoding="utf-8"))
    planned_context = plan["context"]
    planned_attempt = planned_context["run_attempt"]
    if (not trusted(context) or not trusted(planned_context)
            or planned_context != {**context, "run_attempt": planned_attempt}
            or planned_attempt > context["run_attempt"] or type(plan.get("run_checks")) is not bool):
        raise ValueError("invalid_plan_provenance")
    previous_run = plan.get("previous_run")
    reuse_requested = (plan["run_checks"] is False and plan.get("reason") == "previous_full_pass_same_sha"
                       and context["event"] == "schedule" and context["run_attempt"] == 1
                       and positive(previous_run) and previous_run != context["run_id"])
    skipped = reuse_requested and args.result == "skipped" and not (args.gate or args.checked_sha)
    executed = plan["run_checks"] and args.result in {"success", "failure", "cancelled"}
    current_debt, debug_id = None, None
    previous, previous_url = None, None
    if executed:
        try:
            api = ActionsAPI(os.environ["GH_TOKEN"])
            current_debt, debug_id = current_artifacts(api, context)
            if current_debt is not None and current_debt["gate"]["scope_sha256"] is not None:
                previous, previous_url = previous_debt(api, context)
        except EVIDENCE_ERRORS:
            print("Nightly artifact evidence is invalid or unavailable.")
    full_gate = executed and reusable_passed(args.result, args.gate, args.checked_sha, context["sha"])
    verified = (full_gate and debug_id is not None
                and current_debt is not None and current_debt["gate"]["status"] == "pass")
    receipt = {"schema_version": 1, **context, "executed": executed,
               "verified": verified, "reused_run": previous_run if skipped else None,
               "reusable_result": args.result if executed or skipped else "unverified",
               "reusable_gate": args.gate if args.gate in {"true", "false"} else None,
               "checked_sha": args.checked_sha if SHA.fullmatch(args.checked_sha) else None,
               "debug_artifact": debug_id if verified else None, "debt": current_debt}
    write_json(args.output_dir / "receipt.json", receipt)
    state = "本轮完整验证通过" if verified else "本轮失败或证据未验证"
    if skipped:
        state = "本轮未执行验证，沿用同一提交的上次完整结果"
    url = run_url(context["run_id"])
    lines = ["# 夜测", "", state, "", f"提交 `{context['sha']}`", "",
             f"[本轮检查详情]({url})"]
    if skipped:
        lines.extend(["", f"[上次完整验证]({run_url(previous_run)})", "", "本轮债务变化未验证。"])
    else:
        gate_state = "通过" if full_gate else "失败或未验证"
        lines.extend(["", f"五条检查与单设备验证 **{gate_state}**。"])
        if verified:
            lines.extend(["", f"[下载 Debug 夜测包]({url}/artifacts/{debug_id})，保留 3 天。"])
        elif full_gate and debug_id is None:
            lines.extend(["", "本轮 Debug 包缺失或未验证。"])
        lines.extend(["", "## 技术债", "", *debt.summary(current_debt, previous, previous_url)])
    (args.output_dir / "summary.md").write_text("\n".join(lines) + "\n", encoding="utf-8")
    return 0 if verified or skipped else 1


def main(argv=None) -> int:
    parser = argparse.ArgumentParser(__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    plan = commands.add_parser("plan")
    plan.add_argument("--output", type=Path, required=True)
    plan.add_argument("--github-output", type=Path)
    plan.set_defaults(func=plan_command)
    finalize = commands.add_parser("finalize")
    finalize.add_argument("--plan", type=Path, required=True)
    finalize.add_argument("--result", required=True)
    finalize.add_argument("--gate", default="")
    finalize.add_argument("--checked-sha", default="")
    finalize.add_argument("--output-dir", type=Path, required=True)
    finalize.set_defaults(func=finalize_command)
    args = parser.parse_args(argv)
    try:
        return args.func(args)
    except EVIDENCE_ERRORS:
        print("Nightly evidence invalid or unavailable.", file=sys.stderr)
        return 2


if __name__ == "__main__":
    sys.exit(main())
