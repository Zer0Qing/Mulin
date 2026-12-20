"""Offline tests of the plan, failure propagation, occurrence evidence and fresh JUnit results."""
from contextlib import redirect_stdout
from datetime import datetime, timezone, timedelta
import io
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "script"))
import check_component_convergence as components
import check_localizations as locales
import gate_delta
import pr_check
import run_ci_checks as ci
import run_gates
from summarize_unit_test_evidence import current_units


def options(lane="affected", **extra):
    return SimpleNamespace(lane=lane, changed_scopes="", rerun_tasks=False, offline=True,
                           gates=False, source="worktree", worktree_base="HEAD", **extra)


def selection(*paths, lane="affected"):
    metadata = {"base": "HEAD", "scopes": sorted(pr_check.scopes_for(paths))}
    return ci.plan(options(lane), metadata, paths, [])


class RoutingTest(unittest.TestCase):
    def test_docs_resources_and_embedded_inputs(self):
        self.assertNotIn("gradle", selection("docs/readme.md"))
        for path in ("app/src/main/res/values-en/strings.xml", "app/src/main/res/values/strings_settings.xml"):
            planned = selection(path)
            self.assertTrue({"check_localizations", "check_string_resource_args",
                             "check_strings_domain_hygiene"} <= planned.keys())
            self.assertIn("assembleDebug", planned["gradle"])
        self.assertIn("assembleDebug", selection("app/src/main/assets/devdocs/intro.md")["gradle"])
        for path in ("compute-node/server.mjs", "app/src/main/assets/compute-node/server.mjs"):
            planned = selection(path, "README.md")
            self.assertIn("test_compute_node_asset_parity", planned)
            self.assertIn("compute-node", planned)
            self.assertIn("assembleDebug", planned["gradle"])
        self.assertIn("toolpkg", selection("app/src/main/resources/io/zer0/muse/toolpkg/host.js"))
        self.assertIn("card_script_contract_test", selection("app/src/main/java/ui/markdown/card/CardScript.kt"))

    def test_consumers_unknown_and_full(self):
        planned = selection("common/src/main/java/Settings.kt")
        self.assertEqual(len(ci.UNITS), 9)
        self.assertTrue(set(ci.UNITS) <= set(planned["gradle"]))
        for plan in (selection("README.md", "unclassified.xyz"), selection(lane="all")):
            self.assertTrue(set(ci.UNITS + ci.STATIC + ["assembleDebug"]) <= set(plan["gradle"]))
            self.assertIn("test_check_runtime_manifests", plan)
            self.assertIn("test_summarize_unit_test_evidence", plan)
            self.assertIn("test_resolve_release_version", plan)
            self.assertTrue(set(ci.files("ci/test/test_*.py")) <= {cmd[1] for cmd in plan.values()})

    def test_workflow_requires_individual_guards(self):
        self.assertIn("spanish_audit", ci.GUARDS)
        with patch.dict(os.environ, GITHUB_BASE_REF="main"):
            for path in ("docs/readme.md", "app/src/main/res/xml/settings.xml", "unknown"):
                cmd = selection(path, lane="workflow")
                for gate in (*ci.GUARDS, "horizontal_inset", "migration_coverage"):
                    count = sum(c[1] == f"ci/script/check_{gate}.py" for c in cmd.values())
                    self.assertEqual(count, int(gate != "migration_coverage" or not path.startswith("docs/")))
                self.assertEqual("gradle" in cmd, not path.startswith("docs/"))
        workflow = (ci.ROOT / ".github/workflows/ci.yml").read_text(encoding="utf-8")
        self.assertEqual(workflow.count("-Lane workflow -Source Commit"), 1)
        for name in (*ci.GUARDS, "horizontal_inset", "migration_coverage"):
            self.assertNotIn(f"ci/script/check_{name}.py", workflow)

    def test_each_guard_failure_preserved_and_others_run(self):
        names = ["check_" + n for n in (*ci.GUARDS, "horizontal_inset", "migration_coverage")]
        metadata = dict(head="test", scopes=["script"], index_differs_from_disk=0)
        with tempfile.TemporaryDirectory() as tmp, redirect_stdout(io.StringIO()), \
             patch.object(ci, "route", return_value=(metadata, [], [])):
            for failing in names:
                cmds = {n: [sys.executable, "-c", f"raise SystemExit({int(n == failing)})"] for n in names}
                with patch.object(ci, "plan", return_value=cmds):
                    self.assertEqual(ci.run(options(plan=False, log_dir=Path(tmp)/failing,
                                                    compare=None, no_report=True)), 1)
                report = next((Path(tmp)/failing).glob("*/result.json"))
                checks = json.loads(report.read_text(encoding="utf-8"))["checks"]
                self.assertEqual({name: item["exit"] for name, item in checks.items()},
                                 {name: int(name == failing) for name in names})

    def test_interrupt_marks_remaining_commands_not_run(self):
        metadata = dict(head="test", scopes=["script"], index_differs_from_disk=0)
        with tempfile.TemporaryDirectory() as tmp, redirect_stdout(io.StringIO()), \
             patch.object(ci, "route", return_value=(metadata, [], [])), \
             patch.object(ci, "plan", return_value={"first": ["test"], "second": ["test2"]}), \
             patch.object(ci, "run_command", side_effect=KeyboardInterrupt):
            with self.assertRaises(KeyboardInterrupt):
                ci.run(options(plan=False, log_dir=Path(tmp), compare=None, no_report=True))
            result = json.loads(next(Path(tmp).glob("*/result.json")).read_text())
            self.assertEqual(result["exit"], 130)
            self.assertEqual(result["checks"]["first"]["status"], "INTERRUPTED")
            self.assertEqual(result["checks"]["second"]["status"], "NOT-RUN")

    def test_commit_requires_clean_checkout_and_cannot_hide_unknown(self):
        args = options()
        args.source = "commit"
        args.changed_scopes = "docs"
        clean = pr_check.WorktreeSnapshot("base", "fp", ())
        with patch.object(ci, "git", return_value="head"), patch.object(pr_check, "capture_worktree") as tree:
            tree.return_value = pr_check.WorktreeSnapshot("base", "fp", (), ("a.kt",))
            with self.assertRaises(ValueError):
                ci.route(args)
            tree.return_value = clean
            with patch.object(pr_check, "get_changed_files", return_value=["unknown.bin"]):
                route, paths, discipline = ci.route(args)
                self.assertEqual(set(route["scopes"]), {"other", "docs"})
                self.assertIn("--diff", discipline)
                self.assertIn("detekt", ci.plan(args, route, paths, discipline)["gradle"])

    def test_worktree_staged_only_moved_deleted_cancelled_and_untracked(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            def git(*args):
                return pr_check.worktree_git(root, *args)
            git("init", "--quiet", "--template=")
            for name in ("old.kt", "staged.kt", "cancel.kt"):
                (root / name).write_bytes(b"old")
            git("add", "--", ".")
            tree = git("write-tree").decode().strip()
            # Give the synthetic index an actual HEAD so staging a deletion is observable.
            base = git("-c", "user.name=Fixture", "-c", "user.email=fixture@example.invalid",
                       "commit-tree", tree, "-m", "fixture").decode().strip()
            git("update-ref", "HEAD", base)
            (root / "old.kt").rename(root / "new name.md")
            (root / "staged.kt").write_bytes(b"stage")
            (root / "cancel.kt").write_bytes(b"stage")
            git("add", "--", ".")
            (root / "cancel.kt").write_bytes(b"old")
            (root / "new name.md").write_bytes(b"actual")
            (root / "new.db").write_bytes(b"synthetic")
            snap = pr_check.capture_worktree(root, base)
            self.assertEqual(set(snap.paths()), {"old.kt", "staged.kt", "new name.md", "new.db", "cancel.kt"})
            self.assertIn("old.kt", snap.staged)
            self.assertIn("cancel.kt", snap.unstaged)
            self.assertEqual(next(c.kind for c in snap.changes if c.path=="new.db"), "forbidden")
            git("add", "--", "cancel.kt")
            self.assertNotEqual(snap.fingerprint, pr_check.capture_worktree(root, base).fingerprint)


class EvidenceTest(unittest.TestCase):
    def test_locale_compaction_includes_changed_keys_strict_and_errors(self):
        lines = ["  values-fr: 0 [MISSING 2 keys (WARN)]\n", "    MISSING: edited\n",
                 "    MISSING: hidden\n", "  values-en: 0 [MISSING 1 keys (FAIL)]\n",
                 "    MISSING: strict\n", "    TYPE MISMATCH: arg\n"]
        output = "".join(locales.compact(lines, {"edited"}))
        for key in ("edited", "strict", "TYPE MISMATCH", "MISSING 2"):
            self.assertIn(key, output)
        self.assertNotIn("hidden", output)

    def test_placeholder_order_type_and_literal_percent(self):
        self.assertEqual(locales.format_arguments("%1$d / %2$s"),
                         locales.format_arguments("%2$s %% %1$d %n"))
        self.assertNotEqual(locales.format_arguments("%1$d"), locales.format_arguments("%1$s"))
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            for directory, value in [("values", "%1$d"), ("values-en", "%1$d"), ("values-fr", "%1$s")]:
                target = root / directory / "strings.xml"
                target.parent.mkdir()
                target.write_text(f'<resources><string name="quantity">{value}</string></resources>')
            with redirect_stdout(io.StringIO()) as output:
                self.assertEqual(locales.check_locale(root, strict_locales={"en"}), 1)
            self.assertIn("FORMAT MISMATCH values-fr quantity", output.getvalue())

    def test_db_extensions_fail_and_build_directory_is_ignored(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root/"build").mkdir()
            (root/"build/sample.db").touch()
            def run():
                return subprocess.run([sys.executable, str(ci.ROOT/"ci/script/check_repo_hygiene.py"),
                                       "--path", tmp], capture_output=True)
            self.assertEqual(run().returncode, 0)
            for name in ("demo.db", "demo.db-wal", "demo.db-shm", "upper.DB"):
                (root/name).touch()
            check = run()
            self.assertEqual(check.returncode, 1)
            self.assertIn(b"4 errors", check.stdout)

    def test_fresh_xml_cache_corruption_skip_and_interruption(self):
        now = datetime.now(timezone.utc)
        task = ci.UNITS[0]
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            directory = root / "app/build/test-results/testDebugUnitTest"
            directory.mkdir(parents=True)
            report = directory / "TEST-A.xml"

            def read(state=""):
                return current_units(root, [task], f"> Task {task}{state}\n", now,
                                     now + timedelta(seconds=2))["app"]
            self.assertEqual(read()["issues"][0]["code"], "missing_xml")
            report.write_text("<bad>")
            self.assertEqual(read()["issues"][0]["code"], "malformed_xml")
            for state in ("UP-TO-DATE", "FROM-CACHE", "SKIPPED", "NO-SOURCE"):
                self.assertEqual(read(" " + state), {"task": state})
            xml = ('<testsuite tests="1" failures="0" errors="0" skipped="1" timestamp="{}">'
                   '<testcase classname="A" name="t"><skipped/></testcase></testsuite>')
            report.write_text(xml.format((now - timedelta(days=1)).isoformat()))
            self.assertEqual(read()["issues"][0]["code"], "suite_outside_run_window")
            report.write_text(xml.format(now.isoformat()))
            self.assertEqual(read()["counts"]["skipped"], 1)
            self.assertEqual(current_units(root, [task], "", now, now)["app"], {"task":"NOT-RUN"})
            self.assertEqual(read(" FAILED")["task"], "FAILED")

    def test_matching_counts_do_not_waive_replacements_or_moves(self):
        row = ["a.kt", 1, "copy", "Row", "key1", "context"]
        other = ["b.kt", 1, *row[2:]]
        replacement = row[:4] + ["key2", "different"]
        self.assertEqual(gate_delta.compare([row], [replacement])["counts"], {"added":1, "removed":1})
        self.assertEqual(gate_delta.compare([row]*2, [row, other])["counts"], {"move_or_context":1})
        self.assertEqual(gate_delta.compare([row], [row, row])["counts"], {"added":1})
        self.assertFalse(gate_delta.compare([row], [["a.kt", 42, *row[2:]]])["changes"])
        with tempfile.TemporaryDirectory() as tmp:
            source = Path(tmp)/"file.kt"
            source.write_text("import androidx.compose.material3.Button\nButton()\nButton()\n")
            scan = components.scan_file(source, source.name)
            self.assertEqual(scan.occurrences, 1)
            self.assertEqual([rule for _,rule in scan.hits].count("call:Button"), 2)

    def test_recorded_ui_comparison_needs_complete_previous_evidence(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            gate = "check_ui_copy_budget"
            script = ci.ROOT / f"ci/script/{gate}.py"
            baseline = root / "baseline.txt"
            baseline.write_text("B.kt: 3\n")
            previous = root / "old"
            previous.mkdir()
            def scan(directory, name, value, before=None):
                file = root / name
                file.write_text(f"fun Screen() {{\n    subtitle = R.string.{value}\n}}")
                log = directory / f"{gate}.log"
                log.write_text("synthetic gate")
                with patch.dict(os.environ, MULIN_FINDINGS=str(log.with_suffix(".findings.json"))):
                    gate_delta.capture(str(script), root, baseline, {name: [(2, "")]})
                return gate_delta.finish(log, 1, before, False)

            self.assertIn("UNKNOWN", scan(previous, "A.kt", "old"))
            self.assertIn("UNKNOWN", scan(root, "A.kt", "edited", previous))
            receipt = {"status": "FAILED", "fingerprint": "test", "checks": {gate: {"exit": 1}}}
            (previous/"result.json").write_text(json.dumps(receipt))
            self.assertIn("added", scan(root, "A.kt", "edited", previous))
            self.assertIn("move_or_context", scan(root, "B.kt", "old", previous))
            (previous/f"{gate}.log").write_text("altered")
            self.assertIn("UNKNOWN", scan(root, "A.kt", "old", previous))

    def test_crash_is_not_historical_red(self):
        with tempfile.TemporaryDirectory() as tmp:
            log = Path(tmp)/"check_touch_target.log"
            code, status, reason = run_gates.run_command([sys.executable, "-c", "raise RuntimeError()"], log)
            self.assertEqual((code, status), (1, "error"))
            self.assertIn("UNKNOWN", reason)


if __name__ == "__main__":
    unittest.main()
