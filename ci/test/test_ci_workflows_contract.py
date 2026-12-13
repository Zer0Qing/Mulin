#!/usr/bin/env python3
"""Verify the checked-in workflow graph and exercise its trust decisions offline."""

from __future__ import annotations

import json
import os
import re
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from test_ci_workflows import (
    ancestors,
    as_list,
    command_lines,
    entrypoints,
    evaluate_condition,
    evaluate_expression,
    events,
    exposes_secret,
    load_workflow,
    validate_workflow,
)


ROOT = Path(__file__).resolve().parents[2]
WORKFLOWS = ROOT / ".github" / "workflows"
REUSABLE = "./.github/workflows/ci.yml"
SHA = "a" * 40
OTHER_SHA = "b" * 40
LANES = ("ci-scripts", "lanes", "static", "unit", "debug")
OUTPUTS = {"gate-passed": "true", "checked-sha": SHA}
LANE_COMMAND = re.compile(r"^(?:&\s+|pwsh\s+-File\s+)?(?:\./)?ci/run_ci_checks\.ps1\s+-Lane\s+(['\"]?)([\w-]+)\1(?=\s|$)")
JOB_OUTPUT = re.compile(r"\$\{\{\s*jobs\.([\w-]+)\.outputs\.([\w-]+)\s*\}\}")
STEP_OUTPUT = re.compile(r"\$\{\{\s*steps\.([\w-]+)\.outputs\.([\w-]+)\s*\}\}")
ARTIFACT = "actions/upload-artifact@"
INTERPOLATION = re.compile(r"\$\{\{(.+?)\}\}", re.DOTALL)


def scenario(event, ref="refs/heads/main", **settings):
    repo = "Zer0Qing/Mulin"
    return {"github": {
        "event_name": event, "ref": ref, "ref_name": ref.split("/", 2)[-1], "sha": SHA,
        "ref_type": "tag" if ref.startswith("refs/tags/") else "branch",
        "repository": repo, "repository_id": "123456", "repository_owner": "Zer0Qing",
        "run_id": "22", "run_attempt": "1", "workflow": "CI", "actor": "Zer0Qing", "triggering_actor": "Zer0Qing",
        "event": {
            "number": 17, "repository": {"full_name": repo, "default_branch": "main"},
            "pull_request": {
                "number": 17, "head": {"sha": OTHER_SHA, "repo": {"full_name": "contributor/Mulin", "fork": True}},
                "base": {"ref": "main", "repo": {"full_name": repo}},
            },
        },
        **settings,
    }}


def active(node, context, status="success"):
    return evaluate_condition(node.get("if", True), context, status)


def update_gate(context, job, *, result="success", outputs=None):
    context.setdefault("needs", {})[job] = {"result": result, "outputs": OUTPUTS if outputs is None else outputs}


def render(template, context):
    def substitute(match):
        value = evaluate_expression(match[1], context)
        return str(value).lower() if isinstance(value, bool) else str(value)

    return INTERPOLATION.sub(substitute, template)


def steps(jobs):
    for job_id, job in jobs.items():
        for step in job.get("steps", []):
            yield job_id, step


def commands(step):
    return command_lines(step.get("run", step.get("with", {}).get("script", "")))


def run_router(source, event, payload, git_result, workflow="ci.yml", ref="refs/heads/main"):
    script = re.fullmatch(r"python - <<'PY'\n(.+)\nPY\n?", source, re.DOTALL)
    if not script:
        raise ValueError("expected the route step to execute an inline Python program")
    router = compile(script[1], "workflow route", "exec")
    with tempfile.TemporaryDirectory() as directory:
        output = Path(directory) / "output"
        event_path = Path(directory) / "event.json"
        event_path.write_text(json.dumps(payload), encoding="utf-8")
        environment = {
            "GITHUB_SHA": SHA, "GITHUB_EVENT_NAME": event, "GITHUB_REPOSITORY": "Zer0Qing/Mulin",
            "GITHUB_REF": ref, "GITHUB_WORKFLOW_REF": f"Zer0Qing/Mulin/.github/workflows/{workflow}@{ref}",
            "GITHUB_EVENT_PATH": str(event_path), "GITHUB_OUTPUT": str(output),
        }
        with patch.dict(os.environ, environment), patch("subprocess.run", side_effect=git_result):
            exec(router, {"__name__": "__main__"})
        return dict(line.split("=", 1) for line in output.read_text(encoding="utf-8").splitlines())


def lane_calls(jobs):
    for job_id, step in steps(jobs):
        for line in commands(step):
            match = LANE_COMMAND.match(line)
            if match:
                yield job_id, step, match.group(2)


def can_write_cache(step, context):
    action = str(step.get("uses", "")).split("@", 1)[0]
    options = step.get("with", {})
    if not active(step, context):
        return False
    if action in {"actions/cache", "actions/cache/save"}:
        return True
    if action == "gradle/actions/setup-gradle":
        return not any(evaluate_condition(options.get(key, False), context)
                       for key in ("cache-disabled", "cache-read-only"))
    if action in {"actions/setup-java", "actions/setup-python", "actions/setup-node"}:
        return bool(options.get("cache"))
    return False


def release_gate_failures(node, event, verify_id, *, ref="refs/heads/main", prior=()):
    context = scenario(event, ref)
    for job in prior:
        update_gate(context, job)
    update_gate(context, verify_id)
    failures = []
    if not active(node, context):
        failures.append("matching SHA and successful evidence did not open the gate")
    invalid = (
        ("failed", "failure", OUTPUTS, "failure"),
        ("cancelled", "cancelled", OUTPUTS, "cancelled"),
        ("skipped", "skipped", OUTPUTS, "skipped"),
        ("missing result", "", OUTPUTS, "success"),
        ("missing outputs", "success", {}, "success"),
        ("false gate", "success", {**OUTPUTS, "gate-passed": "false"}, "success"),
        ("different SHA", "success", {**OUTPUTS, "checked-sha": OTHER_SHA}, "success"),
        ("cancelled run", "success", OUTPUTS, "cancelled"),
    )
    for label, result, outputs, status in invalid:
        update_gate(context, verify_id, result=result, outputs=outputs)
        if active(node, context, status):
            failures.append(f"gate opened with {label}")
    return failures


class ContractMutationTests(unittest.TestCase):
    def test_gradle_cache_can_read_but_cannot_write_on_fork_pr(self):
        step = {"uses": "gradle/actions/setup-gradle@v6", "with": {
            "cache-read-only": "${{ github.event_name == 'pull_request' }}",
        }}
        self.assertFalse(can_write_cache(step, scenario("pull_request")))
        self.assertTrue(can_write_cache(step, scenario("push")))
        step["with"].clear()
        self.assertTrue(can_write_cache(step, scenario("pull_request")))

    def test_release_only_accepts_same_sha_complete_evidence(self):
        good = {"if": "!cancelled() && needs.verify.result == 'success' && "
                      "needs.verify.outputs.gate-passed == 'true' && needs.verify.outputs.checked-sha == github.sha"}
        broken = {"if": good["if"].replace(" && needs.verify.outputs.checked-sha == github.sha", "")}
        self.assertEqual(release_gate_failures(good, "push", "verify"), [])
        self.assertIn("gate opened with different SHA", release_gate_failures(broken, "push", "verify"))

    def test_release_rejects_fabricated_success_after_skipped_gate(self):
        broken = {"if": "always() && needs.verify.outputs.checked-sha == github.sha"}
        self.assertIn("gate opened with skipped", release_gate_failures(broken, "push", "verify"))

    def test_command_mentions_are_not_lane_execution(self):
        jobs = {"quality": {"steps": [{"run": "# ./ci/run_ci_checks.ps1 -Lane unit\n"
                                               "echo ./ci/run_ci_checks.ps1 -Lane static\n"
                                               "./ci/run_ci_checks.ps1 -Lane debug"}]}}
        self.assertEqual([lane for _, _, lane in lane_calls(jobs)], ["debug"])


class RepositoryWorkflowTests(unittest.TestCase):
    def workflow(self, name):
        path = WORKFLOWS / name
        self.assertTrue(path.is_file(), f"required workflow missing: {name}")
        return load_workflow(path)

    def test_every_workflow_respects_trust_and_local_paths(self):
        paths = sorted([*WORKFLOWS.glob("*.yml"), *WORKFLOWS.glob("*.yaml")])
        self.assertTrue(paths, "workflow directory is empty")
        for path in paths:
            with self.subTest(workflow=path.name):
                errors = validate_workflow(load_workflow(path), ROOT, path.name)
                self.assertEqual(errors, [], "\n".join(errors))

    def test_ci_entrypoints_and_concurrency(self):
        workflow = self.workflow("ci.yml")
        self.assertTrue({"pull_request", "push", "workflow_dispatch", "workflow_call"} <= events(workflow))
        for event in ("push", "pull_request"):
            with self.subTest(event=event):
                trigger = workflow["on"][event]
                self.assertIn("main", trigger["branches"])
                self.assertTrue(any(re.fullmatch("ci/(?:\\*\\*|quality-97)", branch) for branch in trigger["branches"]))
                self.assertNotIn("paths-ignore", trigger)
                self.assertNotIn("paths", trigger)
        concurrency = workflow["concurrency"]
        pr = scenario("pull_request", "refs/pull/17/merge")
        main = scenario("push")
        self.assertTrue(evaluate_condition(concurrency["cancel-in-progress"], pr))
        self.assertFalse(evaluate_condition(concurrency["cancel-in-progress"], main))
        group = concurrency["group"]
        same_pr = scenario("pull_request", "refs/pull/17/merge", run_id="23")
        another_pr = scenario("pull_request", "refs/pull/18/merge", run_id="24")
        another_pr["github"]["event"]["number"] = 18
        another_pr["github"]["event"]["pull_request"]["number"] = 18
        self.assertEqual(render(group, pr), render(group, same_pr))
        self.assertNotEqual(render(group, pr), render(group, another_pr))
        self.assertNotEqual(render(group, main), render(group, scenario("push", run_id="23")))

    def test_ci_fork_cannot_write_shared_caches(self):
        workflow = self.workflow("ci.yml")
        jobs = workflow["jobs"]
        context = scenario("pull_request", "refs/pull/17/merge")
        for name, job in jobs.items():
            self.assertIn(job.get("cache-mode", workflow.get("cache-mode")), {"read", "none"}, name)
        for job_id, step in steps(jobs):
            action = str(step.get("uses", ""))
            if not action.startswith(("actions/cache", "actions/setup-java@", "actions/setup-node@",
                                      "actions/setup-python@", "gradle/actions/setup-gradle@")):
                continue
            with self.subTest(job=job_id, action=action):
                self.assertFalse(can_write_cache(step, context))

    def test_ci_full_output_comes_from_all_original_lanes_and_device(self):
        workflow = self.workflow("ci.yml")
        self.assertIn("workflow_call", events(workflow), "full verification must be reusable")
        call = workflow["on"]["workflow_call"]
        self.assertFalse(call.get("inputs"))
        self.assertFalse(call.get("secrets"))
        exports = {}
        for name in OUTPUTS:
            value = call["outputs"][name]["value"]
            match = JOB_OUTPUT.fullmatch(value)
            self.assertIsNotNone(match, f"{name} must be bound to an evaluated job output")
            job, key = match.groups()
            exports[name] = job
            declaration = workflow["jobs"][job]["outputs"][key]
            producer = STEP_OUTPUT.fullmatch(declaration)
            if producer:
                producers = [step for step in workflow["jobs"][job]["steps"] if step.get("id") == producer[1]]
                self.assertEqual(len(producers), 1, f"{name} must have exactly one producer step")
                self.assertFalse(producers[0].get("continue-on-error"))
                self.assertTrue(any("GITHUB_OUTPUT" in line for line in commands(producers[0])), f"{name} producer writes no job output")
            else:
                self.assertEqual(name, "checked-sha", "success must be produced by an executed step")
                self.assertEqual(declaration, "${{ github.sha }}")
        jobs = workflow["jobs"]
        final = exports["gate-passed"]
        upstream = ancestors(jobs, final) | {final}
        observed = {lane for job, _, lane in lane_calls(jobs) if job in upstream}
        self.assertEqual(observed, set(LANES))
        device = {job for job, step in steps(jobs) if any(re.search(r"\bconnected\w*AndroidTest\b", line) for line in commands(step))}
        self.assertTrue(device & upstream, "an executed instrumented test command must lead to the full gate")
        for job_id, step in steps(jobs):
            if str(step.get("uses", "")).startswith("actions/checkout@"):
                self.assertIn(step.get("with", {}).get("ref"), (None, "${{ github.sha }}"), job_id)

    def test_ci_route_classifies_real_diff_records_and_keeps_android_off_for_docs(self):
        workflow = self.workflow("ci.yml")
        jobs = workflow["jobs"]
        route_job = jobs["checks"]
        source = next(step["run"] for step in route_job["steps"] if step.get("id") == "scope")
        regular = b":100644 100644 1234567 abcdef0 M"
        removed = b":100644 000000 1234567 0000000 D"
        added = b":000000 100644 0000000 abcdef0 A"
        code = b"app/src/main/Example.kt"
        doc = b"docs/example.md"
        statuses = [
            ("documentation", [(regular, doc)], "light", False),
            ("code", [(regular, code)], "full", False),
            ("doc and code", [(regular, doc), (regular, code)], "full", False),
            ("binary or config", [(regular, b"docs/example.yml")], "full", False),
            ("documentation deleted", [(removed, doc)], "light", False),
            ("code renamed into docs", [(removed, code), (added, doc)], "full", False),
            ("symlink in docs", [(b":000000 120000 0000000 abcdef0 A", doc)], "full", False),
            ("first push", [(regular, doc)], "full", True),
            ("missing before", [(regular, doc)], "full", False),
        ]
        for name, records, expected, created in statuses:
            with self.subTest(change=name):
                raw = b"".join(metadata + b"\x00" + path + b"\x00" for metadata, path in records)

                def git_result(args, **_):
                    if args[1] == "diff":
                        return subprocess.CompletedProcess(args, 0, stdout=raw)
                    if args[1] == "rev-parse":
                        revision = OTHER_SHA if args[-1].startswith(OTHER_SHA) else SHA
                        if name == "missing before" and revision == OTHER_SHA:
                            raise subprocess.CalledProcessError(128, args)
                        return subprocess.CompletedProcess(args, 0, stdout=revision.encode() + b"\n")
                    self.fail(f"Unexpected route subprocess: {args[1]}")

                outputs = run_router(source, "push", {"before": OTHER_SHA, "created": created}, git_result)
                self.assertEqual(outputs["route"], expected)
                context = scenario("push")
                update_gate(context, "checks", outputs=outputs)
                self.assertTrue(active(route_job, context))
                for job, step in steps(jobs):
                    uses = str(step.get("uses", ""))
                    if uses.startswith(("android-actions/setup-android@", "reactivecircus/android-emulator-runner@")):
                        self.assertEqual(active(jobs[job], context), expected == "full")

    def test_ci_pr_uses_both_merge_deltas_and_manual_or_reusable_requires_device(self):
        route_job = self.workflow("ci.yml")["jobs"]["checks"]
        source = next(step["run"] for step in route_job["steps"] if step.get("id") == "scope")
        target, head, ancestor = "b" * 40, "c" * 40, "d" * 40
        payload = {"pull_request": {"base": {"sha": target}, "head": {"sha": head}}}
        fixture = scenario("pull_request", "refs/pull/17/merge")
        for merge_path, valid_parents, expected in (
            (b"docs/second.md", True, "light"), (b"app/src/main/Example.kt", True, "full"),
            (b"docs/second.md", False, "full"),
        ):
            with self.subTest(merge_path=merge_path, valid_parents=valid_parents):
                compared = []

                def git_result(args, **_):
                    operations = {
                        "rev-parse": (args[-1].split("^", 1)[0] if args[-1] != "HEAD" else SHA).encode(),
                        "merge-base": ancestor.encode(),
                        "rev-list": (f"{SHA} {target} {head}" if valid_parents else f"{SHA} {head} {target}").encode(),
                    }
                    if args[1] == "diff":
                        pair = tuple(args[-3:-1])
                        compared.append(pair)
                        path = b"docs/first.md" if pair == (ancestor, head) else merge_path
                        return subprocess.CompletedProcess(args, 0, stdout=b":100644 100644 1234567 abcdef0 M\x00" + path + b"\x00")
                    return subprocess.CompletedProcess(args, 0, stdout=operations[args[1]] + b"\n")

                outputs = run_router(source, "pull_request", payload, git_result, ref=fixture["github"]["ref"])
                self.assertEqual(outputs["route"], expected)
                self.assertEqual(compared, [(ancestor, head), (target, SHA)] if valid_parents else [])
        for event, workflow in (("workflow_dispatch", "ci.yml"), ("schedule", "nightly.yml"), ("workflow_dispatch", "release.yml")):
            with self.subTest(event=event, workflow=workflow):
                def predecessor(args, **_):
                    self.assertEqual(args[1], "rev-parse")
                    result = target if args[-1] == "HEAD^1" else SHA
                    return subprocess.CompletedProcess(args, 0, stdout=result.encode() + b"\n")

                outputs = run_router(source, event, {}, predecessor, workflow)
                self.assertEqual((outputs["route"], outputs["device"], outputs["base"]), ("full", "true", target))

    def test_ci_required_gate_fails_or_emits_provenance_from_actual_shell(self):
        job = self.workflow("ci.yml")["jobs"]["gate"]
        step = next(step for step in job["steps"] if step.get("id") == "result")
        self.assertEqual(step.get("shell"), "bash")
        git_bash = Path(r"C:/Program Files/Git/bin/bash.exe")
        bash = str(git_bash) if sys.platform == "win32" and git_bash.is_file() else "bash"
        cases = (
            ("full", "success", "success", 0, OUTPUTS),
            ("full", "success", "failure", 1, {}),
            ("full", "success", "cancelled", 1, {}),
            ("full", "success", "skipped", 1, {}),
            ("full", "failure", "success", 1, {}),
            ("light", "success", "skipped", 0, {}),
            ("light", "failure", "skipped", 1, {}),
            ("", "success", "success", 1, {}),
        )
        for route, check_result, build_result, expected, outputs in cases:
            with self.subTest(route=route, checks=check_result, build=build_result), tempfile.TemporaryDirectory() as directory:
                context = scenario("workflow_dispatch")
                update_gate(context, "checks", result=check_result, outputs={"route": route, "base": OTHER_SHA})
                update_gate(context, "build", result=build_result)
                script = Path(directory) / "gate.sh"
                script.write_text(step["run"], encoding="utf-8", newline="\n")
                output = Path(directory) / "output"
                env = {**os.environ, **{key: render(value, context) for key, value in step["env"].items()},
                       "GITHUB_SHA": SHA, "GITHUB_OUTPUT": output.as_posix(),
                       "GITHUB_STEP_SUMMARY": (Path(directory) / "summary").as_posix()}
                result = subprocess.run([bash, "--noprofile", "--norc", "-eo", "pipefail", script.as_posix()],
                                        cwd=directory, env=env, capture_output=True, text=True, timeout=15)
                self.assertEqual(result.returncode, expected, result.stderr)
                observed = output.read_text(encoding="utf-8").splitlines() if output.exists() else []
                self.assertEqual(dict(line.split("=", 1) for line in observed), outputs)

    def test_ci_uploads_use_validated_trusted_artifacts(self):
        jobs = self.workflow("ci.yml")["jobs"]
        uploads = [(job, step) for job, step in steps(jobs) if str(step.get("uses", "")).startswith(ARTIFACT)]
        self.assertTrue(uploads)
        debug = []
        anonymous = []
        for job, step in uploads:
            options = step["with"]
            paths = str(options["path"]).splitlines()
            with self.subTest(job=job, artifact=options.get("name")):
                self.assertFalse(any(re.search(r"(?:keystore|\.jks\b|\.properties\b|\*\*/|\.git/)", path, re.I) for path in paths))
                if any(re.search(r"\.apk\b|debug.apks?\b", path, re.I) for path in paths):
                    debug.append((job, step))
                if any(re.search(r"\b(?:debt|summary|receipt|anonymous)\b", path, re.I) for path in paths):
                    anonymous.append((job, step))
        self.assertTrue(debug, "CI must retain validated Debug APKs")
        self.assertTrue(anonymous, "CI must retain an explicit anonymous report")
        debt_uploads = [(job, step) for job, step in anonymous if "debt.json" in step["with"]["path"]]
        self.assertTrue(debt_uploads, "CI must retain only the safe debt result after failure")
        for job, step in debt_uploads:
            self.assertTrue(all(path.endswith(("/debt.json", "/debt.md"))
                                for path in step["with"]["path"].splitlines()))
            context = scenario("push")
            context["env"] = {key: render(value, context) for key, value in jobs[job].get("env", {}).items()}
            context["steps"] = {"debt": {"outcome": "failure", "outputs": {"has-summary": "true"}}}
            self.assertTrue(active(step, context, "failure"))
            self.assertFalse(active(step, context, "cancelled"))
        for job, step in debug:
            name = step["with"]["name"]
            self.assertIn("github.sha", name)
            self.assertIn("github.run_id", name)
            self.assertIn("github.run_attempt", name)
            self.assertEqual(step["with"]["retention-days"], 3)
            for context, status, allowed in ((scenario("pull_request", "refs/pull/17/merge"), "success", False),
                                             (scenario("push", "refs/heads/ci/quality-97"), "success", False),
                                             (scenario("push"), "failure", False),
                                             (scenario("push"), "cancelled", False),
                                             (scenario("push"), "success", True),
                                             (scenario("schedule"), "success", True)):
                for parent in as_list(jobs[job].get("needs")):
                    update_gate(context, parent, outputs={**OUTPUTS, "route": "full"})
                context["env"] = {key: render(value, context) for key, value in jobs[job].get("env", {}).items()}
                with self.subTest(job=job, event=context["github"]["event_name"], status=status):
                    self.assertEqual(active(jobs[job], context, status) and active(step, context, status), allowed)

    def test_ci_static_contract_is_wired_into_workflow(self):
        jobs = self.workflow("ci.yml")["jobs"]
        locations = []
        for job_id, job in jobs.items():
            lines = [(index, line) for index, step in enumerate(job.get("steps", [])) for line in commands(step)]
            setup_indices = [index for index, line in lines if re.search(r"\bpip\s+install\b.*\bPyYAML==6\.0\.3\b", line, re.I)]
            checks = [index for index, line in lines if re.search(
                r"^python3?\s+-m\s+unittest\s+discover\b.*\btest_ci_workflows\*\.py\b", line
            )]
            if checks and setup_indices and min(setup_indices) <= min(checks):
                locations.append(job_id)
        self.assertTrue(locations, "CI must install pinned YAML support and execute both workflow test files")

    def test_nightly_native_schedule_and_receipt_wiring(self):
        workflow = self.workflow("nightly.yml")
        self.assertEqual(events(workflow), {"schedule", "workflow_dispatch"})
        self.assertEqual(workflow["on"]["schedule"], [{"cron": "23 19 * * *"}])
        jobs = workflow["jobs"]
        calls = [job for job, config in jobs.items() if config.get("uses") == REUSABLE]
        self.assertEqual(len(calls), 1, "nightly must call the full gate exactly once")
        verify = calls[0]
        plans = [job for job, step in steps(jobs) if self.nightly_command(step, "plan")]
        self.assertEqual(len(plans), 1)
        plan = plans[0]
        self.assertIn(plan, as_list(jobs[verify].get("needs")))
        for event in ("schedule", "workflow_dispatch"):
            self.assertTrue(active(jobs[plan], scenario(event)))
            self.assertFalse(active(jobs[plan], scenario(event, "refs/heads/ci/quality-97")))
            mirror = scenario(event)
            mirror["github"]["repository"] = "contributor/Mulin"
            self.assertFalse(active(jobs[plan], mirror))
            for changes, should_run in (("true", True), ("false", False), ("", False)):
                with self.subTest(event=event, changes=changes):
                    context = scenario(event)
                    update_gate(context, plan, outputs={"run_checks": changes})
                    self.assertEqual(active(jobs[verify], context), should_run)
                    self.assertFalse(active(jobs[verify], context, "failure"))
        finalizers = [(job, step) for job, step in steps(jobs) if self.nightly_command(step, "finalize")]
        self.assertEqual(len(finalizers), 1)
        report, step = finalizers[0]
        self.assertTrue({verify, plan} <= set(as_list(jobs[report].get("needs"))))
        run = step["run"]
        for flag, suffix in (("--result", "result"), ("--gate", "outputs.gate-passed"), ("--checked-sha", "outputs.checked-sha")):
            with self.subTest(flag=flag):
                match = re.search(re.escape(flag) + r"\s+['\"]?\$\{?(\w+)\}?", run)
                self.assertIsNotNone(match)
                self.assertEqual(step["env"][match[1]], "${{ needs." + verify + "." + suffix + " }}")
        failed = scenario("schedule")
        failed["steps"] = {step["id"]: {"outcome": "failure"}}
        update_gate(failed, plan)
        update_gate(failed, verify, result="failure", outputs={})
        self.assertTrue(active(jobs[report], failed, "failure"))
        report_uploads = [item for item in jobs[report]["steps"] if str(item.get("uses", "")).startswith(ARTIFACT)]
        self.assertTrue(any(active(item, failed, "failure") for item in report_uploads))
        self.assertFalse(any(active(item, failed, "cancelled") for item in report_uploads))

    @staticmethod
    def nightly_command(step, verb):
        return "ci/script/ci_nightly.py" in set(entrypoints(step.get("run", ""))) and any(
            re.search(r"\bci/script/ci_nightly\.py\s+" + verb + r"\b", line) for line in commands(step)
        )

    def test_release_secrets_wait_for_same_sha_full_gate(self):
        workflow = self.workflow("release.yml")
        self.assertEqual(events(workflow), {"workflow_dispatch"})
        inputs = workflow["on"]["workflow_dispatch"]["inputs"]
        for name in ("tag", "commit", "confirmation"):
            self.assertEqual(inputs[name]["type"], "string")
            self.assertIs(inputs[name]["required"], True)
        jobs = workflow["jobs"]
        calls = [job for job, config in jobs.items() if config.get("uses") == REUSABLE]
        self.assertEqual(len(calls), 1, "release must call the full gate exactly once")
        verify = calls[0]
        validations = [job for job, step in steps(jobs) if "ci/script/ci_release_guard.py" in set(entrypoints(step.get("run", "")))
                       and not jobs[job].get("environment")]
        self.assertEqual(len(validations), 1, "the environment must be verified before full gating")
        preflight = validations[0]
        self.assertIn(preflight, as_list(jobs[verify].get("needs")))
        context = scenario("workflow_dispatch")
        context["vars"] = {"RELEASE_SIGNING_ENABLED": "true"}
        self.assertTrue(active(jobs[preflight], context))
        for key, invalid in (("actor", "contributor"), ("triggering_actor", "contributor"),
                             ("repository", "contributor/Mulin"), ("ref", "refs/heads/ci/quality-97"), ("run_attempt", "2")):
            with self.subTest(invalid=key):
                candidate = {**context, "github": {**context["github"], key: invalid}}
                self.assertFalse(active(jobs[preflight], candidate))
        self.assertFalse(active(jobs[preflight], {**context, "vars": {}}))
        guarded = {job for job, step in steps(jobs) if exposes_secret(step)}
        self.assertEqual(len(guarded), 1, "signing secrets must be isolated to one job")
        for job in guarded:
            with self.subTest(job=job):
                protected = jobs[job]
                environment = protected.get("environment")
                self.assertEqual(environment.get("name") if isinstance(environment, dict) else environment, "release-signing")
                prior = set(as_list(protected.get("needs")))
                self.assertTrue({preflight, verify} <= prior)
                failures = release_gate_failures(protected, "workflow_dispatch", verify, prior=prior)
                self.assertEqual(failures, [], "\n".join(failures))
                forbidden_actions = ("actions/download-artifact@", ARTIFACT)
                self.assertFalse(any(str(step.get("uses", "")).startswith(forbidden_actions) for step in protected["steps"]))
                checks = [index for index, step in enumerate(protected["steps"]) if any(
                    re.match(r"python3? ci/script/ci_release_guard\.py --gate(?:\s|$)", line) for line in commands(step)
                )]
                secret_steps = [index for index, step in enumerate(protected["steps"]) if exposes_secret(step)]
                self.assertEqual(len(checks), 1)
                self.assertLess(checks[0], min(secret_steps))
                self.assertIn("ci/script/ci_release_package.py", set(entrypoints(protected["steps"][secret_steps[0]]["run"])))
                self.assertIn("ci/script/ci_release_draft.py", set(entrypoints(protected["steps"][-1]["run"])))
                update_gate(context, preflight, result="failure", outputs={})
                update_gate(context, verify)
                self.assertFalse(active(protected, context, "failure"))
        for job, config in jobs.items():
            if config.get("permissions", {}).get("contents") == "write":
                self.assertIn(job, guarded, "contents write must remain in the environment-gated draft job")


if __name__ == "__main__":
    unittest.main()
