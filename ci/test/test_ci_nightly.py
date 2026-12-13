"""Synthetic regressions for nightly provenance and exit semantics."""

import io
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import Mock, patch
import urllib.request
import zipfile

SCRIPT = Path(__file__).resolve().parents[1] / "script" / "ci_nightly.py"
sys.path.insert(0, str(SCRIPT.parent))
import ci_nightly as nightly
import ci_nightly_debt as debt

SHA = "a" * 40
SCOPE = "c" * 64


def sample_debt():
    return {"schema_version": 1, "gate": {"status": "pass", "exit_code": 0, "scope_sha256": SCOPE},
            "counts": {"current": 4, "previous": 5, "introduced": 0, "persistent": 4,
                       "resolved": 1, "unknown": 0},
            "by_rule": {"detekt:LongMethod": 1, "ktlint:standard:max-line-length": 3},
            "by_module": {"app": 3, "memory": 1},
            "overlap": {"located_lines": 3, "multiple_findings_lines": 1,
                        "cross_scanner_lines": 1, "additional_findings_on_shared_lines": 1}}


class NightlyTests(unittest.TestCase):
    def setUp(self):
        self.context = {"repository": nightly.REPOSITORY, "sha": SHA,
                        "ref": "refs/heads/main", "event": "schedule",
                        "workflow_ref": f"{nightly.REPOSITORY}/{nightly.WORKFLOW}@refs/heads/main",
                        "run_id": 20, "run_number": 10, "run_attempt": 1}
        self.run = {"id": 19, "run_number": 9, "run_attempt": 1, "status": "completed",
                    "conclusion": "success", "head_sha": SHA,
                    "head_branch": "main", "event": "schedule",
                    "path": nightly.WORKFLOW,
                    "repository": {"full_name": nightly.REPOSITORY},
                    "head_repository": {"full_name": nightly.REPOSITORY}}
        self.receipt = {**self.context, "schema_version": 1, "run_id": 19, "run_number": 9,
                        "executed": True, "verified": True, "reusable_result": "success",
                        "reusable_gate": "true", "checked_sha": SHA, "debug_artifact": 50,
                        "debt": sample_debt()}

    def test_only_complete_matching_previous_run_skips(self):
        self.assertFalse(nightly.decide(self.context, self.run, self.receipt)["run_checks"])

    def test_invalid_or_partial_history_runs_full(self):
        cases = [("conclusion", "failure"), ("conclusion", "cancelled"),
                 ("status", "in_progress"), ("head_sha", "b" * 40),
                 ("head_branch", "ci/quality-97"), ("path", ".github/workflows/other.yml"),
                 ("event", "pull_request"), ("repository", {}), ("head_repository", {}),
                 ("run_attempt", 2)]
        for key, value in cases:
            with self.subTest(key=key, value=value):
                run = {**self.run, key: value}
                self.assertTrue(nightly.decide(self.context, run, self.receipt)["run_checks"])
        for key, value in [("executed", False), ("verified", False), ("reusable_gate", "false"),
                           ("run_id", 18), ("sha", "b" * 40), ("schema_version", 2),
                           ("executed", "true"), ("repository", "fork/Mulin"),
                           ("ref", "refs/tags/main"), ("run_number", 8),
                           ("debug_artifact", None), ("checked_sha", "b" * 40)]:
            with self.subTest(receipt_field=key):
                self.assertTrue(nightly.decide(self.context, self.run,
                                               {**self.receipt, key: value})["run_checks"])
        self.assertTrue(nightly.decide(self.context, None, None)["run_checks"])

    def test_manual_always_runs(self):
        for override in ({"event": "workflow_dispatch"}, {"run_attempt": 2}):
            context = {**self.context, **override}
            self.assertTrue(nightly.decide(context, self.run, self.receipt)["run_checks"])

    def test_untrusted_source_cannot_build(self):
        for key, value in [("repository", "fork/Mulin"), ("ref", "refs/heads/ci/quality-97"),
                           ("ref", "refs/tags/main"), ("workflow_ref", "other/workflow.yml"),
                           ("event", "pull_request_target"), ("sha", "main")]:
            plan = nightly.decide({**self.context, key: value}, self.run, self.receipt)
            self.assertEqual(plan["reason"], "untrusted_source")
            self.assertFalse(plan["run_checks"])

    def test_gate_output_reconciliation(self):
        self.assertTrue(nightly.reusable_passed("success", "true", SHA, SHA))
        for result in ["failure", "cancelled", "skipped", ""]:
            self.assertFalse(nightly.reusable_passed(result, "true", SHA, SHA))
        self.assertFalse(nightly.reusable_passed("success", "", SHA, SHA))
        self.assertFalse(nightly.reusable_passed("success", "true", "b" * 40, SHA))

    def test_latest_run_is_not_older_success_filtered(self):
        api = Mock()
        failed = {**self.run, "id": 18, "conclusion": "failure"}
        old = {**self.run, "run_number": 8}
        current = {**self.run, "id": 20, "run_number": 10}
        api.get.return_value = {"workflow_runs": [old, failed, current]}
        with tempfile.TemporaryDirectory() as folder, patch.dict(os.environ, self.environment()), \
                patch.object(nightly, "ActionsAPI", return_value=api):
            output = Path(folder) / "plan.json"
            self.assertEqual(nightly.main(["plan", "--output", str(output)]), 0)
            self.assertTrue(json.loads(output.read_text(encoding="utf-8"))["run_checks"])
        api.artifacts.assert_not_called()

    def test_attempt_bound_receipt_and_immutable_artifact(self):
        api = Mock()
        api.artifacts.return_value = [{"name": "nightly-state-19-1", "expired": False, "id": 42}]
        api.read_json.return_value = self.receipt
        self.assertEqual(nightly.history_receipt(api, self.run), self.receipt)
        self.assertIsNone(nightly.history_receipt(api, {**self.run, "run_attempt": 2}))
        api.artifacts.return_value[0]["expired"] = True
        self.assertIsNone(nightly.history_receipt(api, self.run))

    def test_schedule_consumes_only_latest_attempt_receipt(self):
        api = Mock()
        api.get.return_value = {"workflow_runs": [self.run]}
        api.artifacts.return_value = [{"name": "nightly-state-19-1", "expired": False, "id": 42}]
        api.read_json.return_value = self.receipt
        with tempfile.TemporaryDirectory() as folder, patch.dict(os.environ, self.environment()), \
                patch.object(nightly, "ActionsAPI", return_value=api):
            root = Path(folder)
            output = root / "plan.json"
            github_output = root / "github-output"
            cmd = ["plan", "--output", str(output), "--github-output", str(github_output)]
            self.assertEqual(nightly.main(cmd), 0)
            self.assertFalse(json.loads(output.read_text(encoding="utf-8"))["run_checks"])
            self.assertEqual(github_output.read_text(encoding="utf-8"), "run_checks=false\nplan_attempt=1\n")
            api.read_json.side_effect = ValueError("fixture corrupt receipt")
            self.assertEqual(nightly.main(cmd), 0)
            self.assertTrue(json.loads(output.read_text(encoding="utf-8"))["run_checks"])

    def test_current_artifacts_ignore_stale_attempt_and_require_exact_names(self):
        api = Mock()
        api.read_json.return_value = sample_debt()
        api.artifacts.return_value = [
            {"name": f"debt-summary-{SHA}-20-2", "expired": False, "id": 40},
            {"name": f"debug-apk-{SHA}-20-2", "expired": False, "id": 41},
            {"name": f"debt-summary-{SHA}-20-1", "expired": False, "id": 42},
            {"name": f"debug-apk-{SHA}-20-1", "expired": True, "id": 43},
        ]
        self.assertEqual(nightly.current_artifacts(api, self.context), (debt.metrics(sample_debt()), None))
        api.read_json.assert_called_once_with(42, "debt.json", {"debt.json"})

    def test_previous_debt_ignores_reused_and_untrusted_runs(self):
        api = Mock()
        reuse = {**self.run, "id": 22, "run_number": 9}
        fork = {**self.run, "id": 21, "run_number": 8, "head_repository": {"full_name": "fork/Mulin"}}
        full = {**self.run, "run_number": 7, "conclusion": "failure"}
        api.get.return_value = {"workflow_runs": [reuse, fork, full]}
        api.artifacts.side_effect = [
            [{"name": "nightly-state-22-1", "expired": False, "id": 30}],
            [{"name": "nightly-state-19-1", "expired": False, "id": 31}],
        ]
        api.read_json.side_effect = [
            {**self.receipt, "run_id": 22, "executed": False},
            {**self.receipt, "run_number": 7, "verified": False},
        ]
        previous, url = nightly.previous_debt(api, self.context)
        self.assertEqual(previous, debt.metrics(sample_debt()))
        self.assertEqual(url, nightly.run_url(19))
        self.assertEqual([call.args[0] for call in api.artifacts.call_args_list], [22, 19])

    def test_artifact_reader_rejects_extra_members(self):
        payload = io.BytesIO()
        with zipfile.ZipFile(payload, "w") as archive:
            archive.writestr("debt.json", json.dumps(sample_debt()))
            archive.writestr("local.properties", "fixture-only")
        api = nightly.ActionsAPI("fixture-token")
        with patch.object(api, "get", return_value=payload.getvalue()), self.assertRaises(ValueError):
            api.read_json(42, "debt.json", {"debt.json"})

    def test_download_redirect_strips_token(self):
        req = urllib.request.Request("https://api.github.com/file", headers={"Authorization": "secret"})
        redirected = nightly.SafeRedirect().redirect_request(
            req, None, 302, "redirect", {}, "https://artifact.example/file")
        self.assertIsNone(redirected.get_header("Authorization"))
        with self.assertRaises(ValueError):
            nightly.SafeRedirect().redirect_request(req, None, 302, "redirect", {}, "http://example/file")

    def environment(self):
        return {"GITHUB_REPOSITORY": nightly.REPOSITORY, "GITHUB_SHA": SHA,
                "GITHUB_REF": "refs/heads/main", "GITHUB_EVENT_NAME": "schedule",
                "GITHUB_WORKFLOW_REF": self.context["workflow_ref"], "GITHUB_RUN_NUMBER": "10",
                "GITHUB_RUN_ID": "20", "GITHUB_RUN_ATTEMPT": "1", "GH_TOKEN": "fixture-token"}

    def write_plan(self, path, plan):
        nightly.write_json(path, {**plan, "context": self.context})

    def test_finalize_exit_codes_and_skip_receipt_cannot_chain(self):
        with tempfile.TemporaryDirectory() as folder, patch.dict(os.environ, self.environment()), \
                patch.object(nightly, "current_artifacts", return_value=(debt.metrics(sample_debt()), 60)), \
                patch.object(nightly, "previous_debt", return_value=(None, None)):
            root = Path(folder)
            plan = root / "plan.json"
            full = nightly.decide(self.context, None, None)
            self.write_plan(plan, full)
            for result, gate, sha, expected in [
                ("success", "true", SHA, 0), ("failure", "true", SHA, 1),
                ("cancelled", "", "", 1), ("skipped", "", "", 1),
                ("success", "true", "b" * 40, 1), ("success", "", SHA, 1),
            ]:
                code = nightly.main(["finalize", "--plan", str(plan), "--result", result,
                                     "--gate", gate, "--checked-sha", sha,
                                     "--output-dir", str(root / "state")])
                self.assertEqual(code, expected)
            self.write_plan(plan, nightly.decide(self.context, self.run, self.receipt))
            code = nightly.main(["finalize", "--plan", str(plan), "--result", "skipped",
                                 "--output-dir", str(root / "state")])
            self.assertEqual(code, 0)
            receipt = json.loads((root / "state/receipt.json").read_text())
            self.assertFalse(receipt["executed"])
            self.assertFalse(receipt["verified"])
            self.assertTrue(nightly.decide(self.context, self.run, receipt)["run_checks"])
            self.assertIn("本轮未执行验证", (root / "state/summary.md").read_text(encoding="utf-8"))
            self.assertEqual(nightly.main(["finalize", "--plan", str(plan), "--result", "failure",
                                           "--output-dir", str(root / "state")]), 1)

    def test_missing_debt_or_debug_never_yields_pass(self):
        with tempfile.TemporaryDirectory() as folder, patch.dict(os.environ, self.environment()), \
                patch.object(nightly, "previous_debt", return_value=(None, None)):
            root = Path(folder)
            plan = root / "plan.json"
            self.write_plan(plan, nightly.decide(self.context, None, None))
            for current in [(None, 60), (debt.metrics(sample_debt()), None)]:
                with patch.object(nightly, "current_artifacts", return_value=current):
                    self.assertEqual(nightly.main(["finalize", "--plan", str(plan), "--result", "success",
                                                   "--gate", "true", "--checked-sha", SHA,
                                                   "--output-dir", str(root / "state")]), 1)
                    state = json.loads((root / "state/receipt.json").read_text(encoding="utf-8"))
                    self.assertFalse(state["verified"])

    def test_partial_retry_uses_original_plan_and_current_attempt_artifacts(self):
        with tempfile.TemporaryDirectory() as folder, \
                patch.dict(os.environ, {**self.environment(), "GITHUB_RUN_ATTEMPT": "2"}), \
                patch.object(nightly, "current_artifacts", return_value=(debt.metrics(sample_debt()), 60)) as lookup, \
                patch.object(nightly, "previous_debt", return_value=(None, None)):
            root = Path(folder)
            plan = root / "plan.json"
            self.write_plan(plan, nightly.decide(self.context, None, None))
            command = ["finalize", "--plan", str(plan), "--result", "success", "--gate", "true",
                       "--checked-sha", SHA, "--output-dir", str(root / "state")]
            self.assertEqual(nightly.main(command), 0)
            self.assertEqual(lookup.call_args.args[1]["run_attempt"], 2)
            state = json.loads((root / "state/receipt.json").read_text(encoding="utf-8"))
            self.assertEqual(state["run_attempt"], 2)
            self.write_plan(plan, nightly.decide(self.context, self.run, self.receipt))
            self.assertEqual(nightly.main(command), 1)

    def test_debt_projection_and_scoped_delta(self):
        report = sample_debt()
        report["raw_context"] = "never copy this source fixture"
        current = debt.metrics(report)
        self.assertNotIn("raw_context", current)
        lines = debt.summary(current, current, "https://example.invalid/run")
        self.assertIn("**+0**", "\n".join(lines))
        self.assertIn("规则排名", "\n".join(lines))
        self.assertIn("模块排名", "\n".join(lines))
        self.assertIn("重复报告位置 1", "\n".join(lines))
        different = {**current, "gate": {**current["gate"], "scope_sha256": "b" * 64}}
        self.assertIn("较上次夜测的变化未验证。", debt.summary(current, different, None))
        with self.assertRaises(ValueError):
            debt.metrics({**current, "by_module": {"../../unsafe.md": 4}})
        with self.assertRaises(ValueError):
            debt.metrics({**current, "gate": {**current["gate"], "exit_code": 2}})

    def test_empty_evidence_is_not_zero_debt(self):
        report = sample_debt()
        report.update(gate={"status": "unknown", "exit_code": 2}, by_rule={}, by_module={},
                      counts=dict.fromkeys(debt.COUNTS), overlap=None)
        current = debt.metrics(report)
        self.assertNotIn("本轮扫描记录 0 条。", debt.summary(current, None, None))
        self.assertIn("债务门禁 **未验证**。", debt.summary(current, None, None))

    def test_cli_invalid_evidence_returns_two(self):
        with tempfile.TemporaryDirectory() as folder:
            proc = subprocess.run([sys.executable, str(SCRIPT), "finalize", "--plan",
                                   str(Path(folder) / "missing.json"), "--result", "success",
                                   "--output-dir", folder], env={**os.environ, **self.environment()},
                                  capture_output=True, text=True)
            self.assertEqual(proc.returncode, 2)
            self.assertNotIn(folder, proc.stderr)

    def test_source_or_plan_sha_mismatch_returns_two(self):
        with tempfile.TemporaryDirectory() as folder, patch.dict(os.environ, self.environment()):
            root = Path(folder)
            plan = root / "plan.json"
            full = nightly.decide(self.context, None, None)
            nightly.write_json(plan, {**full, "context": {**self.context, "sha": "b" * 40}})
            command = ["finalize", "--plan", str(plan), "--result", "success", "--gate", "true",
                       "--checked-sha", SHA, "--output-dir", str(root / "state")]
            self.assertEqual(nightly.main(command), 2)
            self.assertFalse((root / "state/receipt.json").exists())

    def test_plan_rejects_branch_and_does_not_query_actions(self):
        with tempfile.TemporaryDirectory() as folder, \
                patch.dict(os.environ, {**self.environment(), "GITHUB_REF": "refs/heads/ci/quality-97"}), \
                patch.object(nightly, "ActionsAPI") as api:
            self.assertEqual(nightly.main(["plan", "--output", str(Path(folder) / "plan.json")]), 1)
            api.assert_not_called()


if __name__ == "__main__":
    unittest.main()
