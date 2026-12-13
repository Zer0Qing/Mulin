#!/usr/bin/env python3
"""Parse workflow structure and reject unsafe mutations before Android setup."""

from __future__ import annotations

import re
import tempfile
import unittest
from pathlib import Path

import yaml


class WorkflowLoader(yaml.SafeLoader):
    pass


# YAML 1.1 treats the event key as a boolean; Actions uses a string key.
WorkflowLoader.yaml_implicit_resolvers = {
    key: [(tag, pattern) for tag, pattern in values if tag != "tag:yaml.org,2002:bool"]
    for key, values in yaml.SafeLoader.yaml_implicit_resolvers.items()
}
WorkflowLoader.add_implicit_resolver(
    "tag:yaml.org,2002:bool", re.compile(r"^(?:true|false)$", re.IGNORECASE), list("tTfF")
)


def unique_mapping(loader, node, deep=False):
    result = {}
    for key_node, value_node in node.value:
        key = loader.construct_object(key_node, deep=deep)
        if key in result:
            raise ValueError(f"duplicate YAML key: {key}")
        result[key] = loader.construct_object(value_node, deep=deep)
    return result


WorkflowLoader.add_constructor(yaml.resolver.BaseResolver.DEFAULT_MAPPING_TAG, unique_mapping)


def load_workflow(path: Path) -> dict:
    result = yaml.load(path.read_text(encoding="utf-8"), Loader=WorkflowLoader)
    if not isinstance(result, dict) or not isinstance(result.get("jobs"), dict):
        raise ValueError("workflow must contain a jobs mapping")
    return result


def as_list(value):
    return value if isinstance(value, list) else ([] if value is None else [value])


def events(workflow):
    value = workflow.get("on", {})
    return set(value) if isinstance(value, (dict, list)) else {value}


def ancestors(jobs, job_id):
    result = set()

    def visit(name, active):
        if name in active:
            raise ValueError("cyclic needs")
        if name not in jobs:
            raise ValueError(f"unknown dependency: {name}")
        for parent in as_list(jobs[name].get("needs")):
            result.add(parent)
            visit(parent, active | {name})

    visit(job_id, set())
    return result


def permission_errors(value, where, release):
    if value is None:
        return []
    if not isinstance(value, dict):
        return [f"{where}: permissions must be an explicit mapping"]
    errors = []
    for scope, level in value.items():
        if level not in {"read", "none", "write"}:
            errors.append(f"{where}: unknown permission level")
        if level == "write" and not (release and scope == "contents"):
            errors.append(f"{where}: unexpected write permission {scope}")
    return errors


ENTRYPOINT = re.compile(
    r"(?:^|&&\s*|\|\|\s*|;\s*)\s*(?:&\s*)?(?:"
    r"(?:python3?|py\s+-3)\s+(?:-[Bu]\s+)*['\"]?(?:\./)?(ci/[\w./-]+\.py)\b|"
    r"(?:pwsh\s+(?:-File\s+)?)?['\"]?\./(ci/[\w./-]+\.ps1|gradlew)(?=[\s'\"]|$))",
    re.IGNORECASE,
)
UNTRUSTED_SHELL = re.compile(
    r"\$\{\{[^}]*(?:\binputs\b|\bgithub\.(?:head_ref|base_ref|ref(?:_name)?)\b|"
    r"\bgithub\.event\b(?!\.(?:before|after)\s*\}\}))[^}]*\}\}",
    re.IGNORECASE,
)
SECRET = re.compile(r"\$\{\{[^}]*\bsecrets\b[^}]*\}\}", re.IGNORECASE)
BUILTIN_TOKEN = re.compile(r"\$\{\{\s*secrets\.GITHUB_TOKEN\s*\}\}", re.IGNORECASE)


def exposes_secret(value):
    if isinstance(value, dict):
        return any(exposes_secret(child) for child in value.values())
    if isinstance(value, list):
        return any(exposes_secret(child) for child in value)
    return isinstance(value, str) and bool(SECRET.search(BUILTIN_TOKEN.sub("", value)))


def command_lines(run):
    return [line.strip() for line in str(run).splitlines() if line.strip() and not line.lstrip().startswith("#")]


def entrypoints(run):
    for line in command_lines(run):
        for match in ENTRYPOINT.finditer(line):
            yield match.group(1) or match.group(2)


def inside_repo(root, path):
    return (root / path).resolve().is_relative_to(root.resolve())


def validate_workflow(workflow: dict, root: Path, filename: str) -> list[str]:
    errors = []
    release = filename == "release.yml"
    if "pull_request_target" in events(workflow):
        errors.append("pull_request_target executes with a privileged trust context")
    if "permissions" not in workflow:
        errors.append("workflow requires explicit default permissions")
    if exposes_secret(workflow.get("env")):
        errors.append("workflow environment must not reference repository secrets")
    triggers = workflow.get("on")
    if isinstance(triggers, dict) and (triggers.get("workflow_call") or {}).get("secrets"):
        errors.append("reusable workflow must not declare secrets")
    errors += permission_errors(workflow.get("permissions"), "workflow", False)
    jobs = workflow.get("jobs", {})
    if not jobs:
        errors.append("workflow has no jobs")
    for name, job in jobs.items():
        try:
            parents = ancestors(jobs, name)
        except ValueError as exc:
            errors.append(f"{name}: {exc}")
            parents = set()
        errors += permission_errors(job.get("permissions"), name, release)
        if job.get("continue-on-error") not in (None, False):
            errors.append(f"{name}: failure cannot be ignored")
        if job.get("secrets"):
            errors.append(f"{name}: reusable workflow must not receive secrets")
        if exposes_secret(job.get("env")):
            errors.append(f"{name}: secrets must be scoped to a protected release step")
        if "self-hosted" in as_list(job.get("runs-on")):
            errors.append(f"{name}: self-hosted runner is outside the CI trust boundary")
        if job.get("environment") and not release:
            errors.append(f"{name}: only release may access an environment")
        if "uses" in job:
            target = job["uses"]
            if target.startswith("./") and (not inside_repo(root, target[2:]) or not (root / target[2:]).is_file()):
                errors.append(f"{name}: missing reusable workflow {target}")
        for step in job.get("steps", []):
            label = f"{name}/{step.get('id', step.get('name', 'step'))}"
            if step.get("continue-on-error") not in (None, False):
                errors.append(f"{label}: failure cannot be ignored")
            uses = str(step.get("uses", ""))
            options = step.get("with", {})
            if uses.startswith("./"):
                action = root / uses[2:]
                if not inside_repo(root, uses[2:]) or not any((action / file).is_file() for file in ("action.yml", "action.yaml")):
                    errors.append(f"{label}: missing local action {uses}")
            if uses.startswith("actions/checkout@") and options.get("persist-credentials") is not False:
                errors.append(f"{label}: checkout must disable persisted credentials")
            run = str(step.get("run", options.get("script", "")))
            if UNTRUSTED_SHELL.search(run):
                errors.append(f"{label}: untrusted event data interpolated into shell")
            workdir = step.get("working-directory", job.get("defaults", {}).get("run", {}).get(
                "working-directory", workflow.get("defaults", {}).get("run", {}).get("working-directory", ".")
            ))
            for path in entrypoints(run):
                resolved = Path(workdir) / path
                if not inside_repo(root, resolved) or not (root / resolved).is_file():
                    errors.append(f"{label}: missing repository entrypoint {path}")
            if exposes_secret(step):
                if not release or not job.get("environment"):
                    errors.append(f"{label}: signing requires a protected release job")
                if not parents:
                    errors.append(f"{label}: signing requires prior validation dependencies")
            if uses.startswith("actions/upload-artifact@"):
                retention = options.get("retention-days")
                if type(retention) is not int or not 1 <= retention <= 7:
                    errors.append(f"{label}: artifact requires explicit retention of 1..7 days")
                if not options.get("path"):
                    errors.append(f"{label}: artifact requires a path")
    return errors


TOKEN = re.compile(
    r"\s*(?:(?P<string>'(?:[^']|'')*')|(?P<op>\&\&|\|\||==|!=|[!(),])|"
    r"(?P<word>[A-Za-z_][A-Za-z0-9_.*-]*)|(?P<number>\d+))"
)


def evaluate_condition(expression, context, status="success", *, implicit_success=True):
    """Evaluate the condition subset used by these workflows."""
    return bool(evaluate_expression(expression, context, status, implicit_success=implicit_success))


def evaluate_expression(expression, context, status="success", *, implicit_success=False):
    """Evaluate constants, property reads and basic expressions without executing code."""
    if isinstance(expression, bool):
        return expression and (not implicit_success or status == "success")
    text = str(expression).strip()
    if text.startswith("${{") and text.endswith("}}"):
        text = text[3:-2].strip()
    tokens = []
    position = 0
    while position < len(text):
        match = TOKEN.match(text, position)
        if not match:
            raise ValueError("unsupported condition syntax")
        tokens.append((match.lastgroup, match.group(match.lastgroup)))
        position = match.end()
    index = 0
    status_function = False

    def take(value=None):
        nonlocal index
        if index >= len(tokens) or (value is not None and tokens[index][1] != value):
            raise ValueError("invalid condition")
        item = tokens[index]
        index += 1
        return item

    def lookup(path):
        def descend(value, parts):
            if not parts:
                return value
            if parts[0] == "*":
                if not isinstance(value, dict):
                    return []
                return [descend(child, parts[1:]) for child in value.values()]
            if not isinstance(value, dict):
                return ""
            properties = {key.casefold(): child for key, child in value.items()}
            return descend(properties.get(parts[0].casefold(), ""), parts[1:])
        return descend(context, path.split("."))

    def atom():
        nonlocal status_function
        if index < len(tokens) and tokens[index][1] == "!":
            take("!")
            return not bool(atom())
        if index < len(tokens) and tokens[index][1] == "(":
            take("(")
            value = binary(0)
            take(")")
            return value
        kind, value = take()
        if kind == "string":
            return value[1:-1].replace("''", "'")
        if kind == "number":
            return int(value)
        if kind != "word":
            raise ValueError("expected a value")
        if index < len(tokens) and tokens[index][1] == "(":
            value = value.casefold()
            take("(")
            args = []
            while index < len(tokens) and tokens[index][1] != ")":
                if args:
                    take(",")
                args.append(binary(0))
            take(")")
            if value in {"always", "success", "failure", "cancelled"} and not args:
                status_function = True
                return value == "always" or value == status
            if value == "contains" and len(args) == 2:
                if isinstance(args[0], list):
                    return any(equal(item, args[1]) for item in args[0])
                return str(args[1]).casefold() in str(args[0]).casefold()
            if value in {"startswith", "endswith"} and len(args) == 2:
                haystack, needle = (str(arg).casefold() for arg in args)
                return haystack.startswith(needle) if value == "startswith" else haystack.endswith(needle)
            if value == "format" and args:
                return args[0].format(*args[1:])
            raise ValueError(f"unsupported function: {value}")
        value = value.casefold()
        if value in {"true", "false", "null"}:
            return {"true": True, "false": False, "null": None}[value]
        return lookup(value)

    precedence = {"||": 1, "&&": 2, "==": 3, "!=": 3}

    def equal(left, right):
        if isinstance(left, str) and isinstance(right, str):
            return left.casefold() == right.casefold()
        if type(left) is type(right):
            return left == right
        try:
            return float(left or 0) == float(right or 0)
        except (TypeError, ValueError):
            return False

    def binary(minimum):
        left = atom()
        while index < len(tokens) and precedence.get(tokens[index][1], -1) >= minimum:
            operator = take()[1]
            right = binary(precedence[operator] + 1)
            if operator == "&&":
                left = left and right
            elif operator == "||":
                left = left or right
            elif operator == "==":
                left = equal(left, right)
            else:
                left = not equal(left, right)
        return left

    result = binary(0)
    if index != len(tokens):
        raise ValueError("unconsumed condition tokens")
    return result if status_function or not implicit_success or status == "success" else False


class WorkflowMutationTests(unittest.TestCase):
    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        self.addCleanup(self.directory.cleanup)
        self.root = Path(self.directory.name)
        (self.root / "ci/script").mkdir(parents=True)
        (self.root / "ci/script/check.py").write_text("raise SystemExit(0)\n", encoding="utf-8")
        self.workflow = yaml.load("""
name: Synthetic
on: [pull_request, workflow_dispatch]
permissions: {contents: read}
jobs:
  checks:
    runs-on: ubuntu-latest
    steps:
      - uses: actions/checkout@v7
        with: {persist-credentials: false}
      - run: python ci/script/check.py
  report:
    needs: checks
    runs-on: ubuntu-latest
    steps:
      - uses: actions/upload-artifact@v7
        if: always()
        with: {path: build/anonymous.json, retention-days: 3}
""", Loader=WorkflowLoader)

    def errors(self, name="ci.yml"):
        return validate_workflow(self.workflow, self.root, name)

    def test_valid_fixture(self):
        self.assertEqual(self.errors(), [])

    def test_event_key_remains_string(self):
        self.assertIn("pull_request", events(self.workflow))

    def test_duplicate_keys_rejected(self):
        with self.assertRaisesRegex(ValueError, "duplicate"):
            yaml.load("permissions: {}\npermissions: write-all\n", Loader=WorkflowLoader)

    def test_privileged_pr_trigger_rejected(self):
        self.workflow["on"] = ["pull_request_target"]
        self.assertTrue(any("privileged" in e for e in self.errors()))

    def test_write_all_rejected(self):
        self.workflow["permissions"] = "write-all"
        self.assertTrue(self.errors())

    def test_unexpected_job_write_rejected(self):
        self.workflow["jobs"]["checks"]["permissions"] = {"actions": "write"}
        self.assertTrue(self.errors())

    def test_missing_permissions_rejected(self):
        del self.workflow["permissions"]
        self.assertTrue(self.errors())

    def test_cycle_rejected(self):
        self.workflow["jobs"]["checks"]["needs"] = "report"
        self.assertTrue(any("cyclic" in e for e in self.errors()))

    def test_missing_dependency_rejected(self):
        self.workflow["jobs"]["report"]["needs"] = "absent"
        self.assertTrue(any("unknown dependency" in e for e in self.errors()))

    def test_transitive_dependency(self):
        self.workflow["jobs"]["final"] = {"needs": "report", "steps": []}
        self.assertEqual(ancestors(self.workflow["jobs"], "final"), {"report", "checks"})

    def test_persisted_checkout_token_rejected(self):
        del self.workflow["jobs"]["checks"]["steps"][0]["with"]
        self.assertTrue(self.errors())

    def test_missing_script_rejected(self):
        (self.root / "ci/script/check.py").unlink()
        self.assertTrue(any("missing repository entrypoint" in e for e in self.errors()))

    def test_script_in_comment_does_not_create_execution_evidence(self):
        self.workflow["jobs"]["checks"]["steps"][1]["run"] = "# python ci/script/missing.py\necho ok"
        self.assertEqual(self.errors(), [])

    def test_untrusted_shell_interpolation_rejected(self):
        self.workflow["jobs"]["checks"]["steps"][1]["run"] = "echo '${{ github.event.pull_request.title }}'"
        self.assertTrue(any("untrusted event" in e for e in self.errors()))

    def test_safe_env_binding_allowed(self):
        step = self.workflow["jobs"]["checks"]["steps"][1]
        step["env"] = {"TITLE": "${{ github.event.pull_request.title }}"}
        self.assertEqual(self.errors(), [])

    def test_failure_ignored_at_step_rejected(self):
        self.workflow["jobs"]["checks"]["steps"][1]["continue-on-error"] = True
        self.assertTrue(self.errors())

    def test_failure_ignored_at_job_rejected(self):
        self.workflow["jobs"]["checks"]["continue-on-error"] = "${{ true }}"
        self.assertTrue(self.errors())

    def test_inherited_secrets_rejected(self):
        self.workflow["jobs"]["checks"]["secrets"] = "inherit"
        self.assertTrue(self.errors())

    def test_signing_outside_release_rejected(self):
        self.workflow["jobs"]["checks"]["steps"][1]["env"] = {"KEY": "${{ secrets.KEYSTORE_BASE64 }}"}
        self.assertTrue(self.errors())

    def test_signing_without_environment_rejected(self):
        self.workflow["jobs"]["report"]["steps"] = [{"env": {"KEY": "${{ secrets.KEYSTORE_BASE64 }}"}}]
        self.assertTrue(self.errors("release.yml"))

    def test_signing_without_dependency_rejected(self):
        job = self.workflow["jobs"]["checks"]
        job["environment"] = "release"
        job["steps"][1]["env"] = {"KEY": "${{ secrets.KEYSTORE_BASE64 }}"}
        self.assertTrue(self.errors("release.yml"))

    def test_retention_missing_or_long_rejected(self):
        for value in (None, 0, 8, "${{ inputs.retention }}"):
            with self.subTest(value=value):
                self.workflow["jobs"]["report"]["steps"][0]["with"]["retention-days"] = value
                self.assertTrue(self.errors())


class ConditionBehaviorTests(unittest.TestCase):
    GATE = ("${{ always() && !cancelled() && needs.verify.result == 'success' && "
            "needs.verify.outputs.gate-passed == 'true' && "
            "needs.verify.outputs.checked-sha == github.sha }}")

    def setUp(self):
        self.context = {"github": {"sha": "a" * 40}, "needs": {"verify": {
            "result": "success", "outputs": {"gate-passed": "true", "checked-sha": "a" * 40}}}}

    def test_complete_evidence_passes(self):
        self.assertTrue(evaluate_condition(self.GATE, self.context))

    def test_failure_skip_and_cancel_block(self):
        for result in ("failure", "skipped", "cancelled", ""):
            with self.subTest(result=result):
                self.context["needs"]["verify"]["result"] = result
                self.assertFalse(evaluate_condition(self.GATE, self.context))

    def test_sha_mismatch_blocks(self):
        self.context["needs"]["verify"]["outputs"]["checked-sha"] = "b" * 40
        self.assertFalse(evaluate_condition(self.GATE, self.context))

    def test_missing_outputs_block(self):
        self.context["needs"]["verify"]["outputs"] = {}
        self.assertFalse(evaluate_condition(self.GATE, self.context))

    def test_cancelled_context_blocks(self):
        self.assertFalse(evaluate_condition(self.GATE, self.context, "cancelled"))

    def test_operator_precedence(self):
        self.assertFalse(evaluate_condition("false || true && false", {}))
        self.assertTrue(evaluate_condition("(false || true) && true", {}))

    def test_wildcard_failure(self):
        self.assertTrue(evaluate_condition("contains(needs.*.result, 'success')", self.context))

    def test_unknown_syntax_rejected(self):
        for value in ("fromJSON('[]')", "github.sha > 0", "true arbitrary", "'broken"):
            with self.subTest(value=value), self.assertRaises(ValueError):
                evaluate_condition(value, {})

    def test_expression_is_not_executed(self):
        with self.assertRaises(ValueError):
            evaluate_condition("__import__('os').system('echo unsafe')", {})


if __name__ == "__main__":
    unittest.main()
