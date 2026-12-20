"""Exercise the real router, XML producers and boundary cases without a Gradle or device dependency."""
from datetime import datetime, timedelta, timezone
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
import check_touch_target
import gate_delta
import pr_check
import run_ci_checks as ci
from summarize_unit_test_evidence import current_units


class ReviewPaths(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.args = SimpleNamespace(lane="lanes", source="worktree", changed_scopes="", worktree_base="HEAD",
                                    offline=True, gates=False, rerun_tasks=False, full=False)

    def put(self, name, text):
        path = self.root / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(text, encoding="utf-8")
        return path

    def git(self, *args):
        return pr_check.worktree_git(self.root, *args).decode().strip()

    def snapshot(self, parent=None):
        self.git("add", "--", ".")
        tree = self.git("write-tree")
        parents = ["-p", parent] if parent else []
        commit = self.git("-c", "user.name=Fixture", "-c", "user.email=fixture@example.invalid",
                          "commit-tree", tree, *parents, "-m", "fixture")
        self.git("update-ref", "HEAD", commit)
        return commit

    def planned(self):
        with patch.object(pr_check, "PROJECT_ROOT", self.root), patch.object(ci, "ROOT", self.root):
            route, paths, discipline = ci.route(self.args)
        return route, ci.plan(self.args, route, paths, discipline)

    def test_head_index_disk_and_custom_base(self):
        self.git("init", "--quiet", "--template=")
        self.put("README.md", "first")
        base = self.snapshot()
        self.put("README.md", "next")
        self.snapshot(base)
        self.args.worktree_base = "HEAD^"
        route, cmds = self.planned()
        self.assertEqual((route["staged"], route["unstaged"], route["base_changes"]), (0, 0, 1))
        self.assertEqual(set(cmds), {"check_repo_hygiene", "check_hardcoded_cjk", "check_engineering_discipline"})
        self.git("rm", "--cached", "README.md")
        self.put("README.md", "rebuilt")
        route, _ = self.planned()
        self.assertEqual((route["staged"], route["unstaged"], route["untracked"]), (1, 0, 1))
        self.assertEqual(route["index_differs_from_disk"], 1)

    def test_document_and_toolpkg_moves(self):
        self.git("init", "--quiet", "--template=")
        source = self.put("app/src/main/java/io/zer0/muse/tools/script/ToolPkgNodeGuest.kt", "old")
        self.snapshot()
        self.put("ci/README.md", "help")
        self.put("compute-node/ACP.md", "help")
        self.assertEqual(len(self.planned()[1]), 3)
        self.args.full = True
        self.assertIn("compute-node", self.planned()[1])
        self.args.full = False
        source.write_text("guest")
        self.assertIn("toolpkg", self.planned()[1])
        source.rename(self.root / "README.md")
        self.git("add", "--", ".")
        self.assertEqual(list(self.planned()[1]).count("toolpkg"), 1)
        self.assertNotIn("toolpkg", ci.plan(self.args, {"base":"HEAD", "scopes":["android_jvm"]}, ["A.kt"], []))
        self.assertIn("compute-node", ci.plan(self.args, {"base":"HEAD", "scopes":["compute_node"]},
                                               ["compute-node/server.mjs"], []))

    def test_same_ref_falls_back_to_parent_for_the_actual_workflow_plan(self):
        self.git("init", "--quiet", "--template=")
        self.put("README.md", "first")
        base = self.snapshot()
        self.put("README.md", "second")
        head = self.snapshot(base)
        self.git("update-ref", "refs/remotes/origin/main", head)
        self.args.source, self.args.lane = "commit", "workflow"
        with patch.dict(os.environ, GITHUB_BASE_REF="main", GITHUB_REF_TYPE="branch"):
            route, plan = self.planned()
            self.assertEqual(route["base"], base)
            self.assertNotIn("gradle", plan)
            for guard in (*ci.GUARDS, "horizontal_inset"):
                self.assertIn("check_" + guard, plan)
        with patch.dict(os.environ, GITHUB_BASE_REF="", GITHUB_REF_TYPE="branch"):
            self.assertIn("assembleDebug", self.planned()[1]["gradle"])

    def test_losing_a_single_mandatory_file_is_not_a_smaller_suite(self):
        for path in ci.REQUIRED_TESTS | ci.EXTRA_TESTS:
            self.put(path, "")
        self.put("ci/test/test_new.py", "")
        with patch.object(ci, "ROOT", self.root):
            self.assertIn("ci/test/test_new.py", ci.self_tests())
            path = self.root / "ci/test/test_compute_node_asset_parity.py"
            path.rename(path.with_suffix(".moved"))
            for lane in ("ci-scripts", "all"):
                self.args.lane = lane
                with self.assertRaisesRegex(ValueError, "test_compute_node_asset_parity"):
                    ci.plan(self.args, {"scopes":["script"], "base":"HEAD"}, [], [])

    def test_miniphone_and_mixed_resources_execute_the_selected_checker(self):
        self.git("init", "--quiet", "--template=")
        self.put("README.md", "first")
        self.snapshot()
        mini = "miniphone/src/main/res"
        template = '<resources><string name="mp_forum_like_count">%1$d</string></resources>'
        self.put(mini + "/values/strings_forum.xml", template)
        path = self.put(mini + "/values-en/strings_forum.xml", template.replace("$d", "$f"))
        self.args.lane = "affected"
        _, cmds = self.planned()
        self.assertIn("assembleDebug", cmds["gradle"])
        self.assertNotIn("check_strings_domain_hygiene", cmds)
        self.assertIn("check_string_resource_args-miniphone-main", cmds)

        def run(name):
            cmd = cmds[name].copy()
            cmd[1] = str(ci.ROOT / cmd[1])
            return subprocess.run(cmd, cwd=self.root, capture_output=True, text=True, encoding="utf-8",
                                  env={**os.environ, "PYTHONIOENCODING":"utf-8"})
        fail = run("check_localizations-miniphone-main")
        self.assertEqual(fail.returncode, 1)
        self.assertIn("FORMAT MISMATCH values-en mp_forum_like_count", fail.stdout)
        self.put("app/src/main/res/values/strings.xml", template)
        _, cmds = self.planned()
        self.assertIn("check_localizations", cmds)
        self.assertIn("check_strings_domain_hygiene", cmds)
        self.assertEqual(run("check_localizations-miniphone-main").returncode, 1)
        path.write_text(template)
        self.assertEqual(run("check_localizations-miniphone-main").returncode, 0)

    def test_kotlin_arguments_follow_source_sets_without_expanding_translations(self):
        self.git("init", "--quiet", "--template=")
        checker = "ci/script/check_string_resource_args.py"
        self.put(checker, (ci.ROOT / checker).read_text(encoding="utf-8"))
        mini = "miniphone/src/main/res"
        app = "app/src/main/res"
        other = "accessibility/src/debug/res"
        xml = '<resources><string name="count">%1$d</string></resources>'
        for res in (app, mini, other, "miniphone/src/test/res", "miniphone/src/androidTest/res"):
            self.put(res + "/values/strings.xml", xml)
        self.snapshot()
        self.args.lane = "affected"

        def selected(expected, translations):
            with patch.object(ci, "ROOT", self.root):
                _, cmds = self.planned()
            checks = [cmd for cmd in cmds.values() if cmd[1] == checker]
            self.assertCountEqual([cmd[2:] for cmd in checks], [[], *[["--res-dir", r] for r in expected]])
            self.assertCountEqual([k for k in cmds if k.startswith("check_localizations")], translations)
            return checks

        self.put("common/src/main/java/Plain.kt", "")
        self.put("miniphone/src/test/java/Test.kt", "")
        self.put("miniphone/src/androidTest/kotlin/Test.kt", "")
        selected([], [])
        self.snapshot()
        source = self.put("miniphone/src/main/java/Screen.kt", 'stringResource(R.string.count, "%1$d")')
        checks = selected([mini], [])
        command = next(cmd for cmd in checks if mini in cmd)
        self.assertEqual(subprocess.run(command, cwd=self.root, capture_output=True).returncode, 1)
        self.put(app + "/values/strings.xml", xml + "\n<!-- changed -->")
        selected([mini], ["check_localizations"])
        self.put("accessibility/src/debug/kotlin/Screen.kt", "")
        self.put("miniphone/src/main/kotlin/Other.kt", "")
        self.put(mini + "/values-en/strings.xml", xml)
        selected([mini, other], ["check_localizations", "check_localizations-miniphone-main"])
        source.write_text("stringResource(R.string.count, 1)", encoding="utf-8")
        self.assertEqual(subprocess.run(command, cwd=self.root, capture_output=True).returncode, 0)

    def test_plural_uses_matching_quantity_then_other(self):
        res = "app/src/main/res/"
        def xml(items):
            return '<resources><plurals name="groupchat_selected_members">' + "".join(
                f'<item quantity="{q}">{text}</item>' for q, text in items.items()
            ) + '</plurals></resources>'
        self.put(res + "values/strings_tools.xml", xml({"other":"%1$d"}))
        for one, other, expected in [("%1$d","%1$d",0), ("one","%1$d",0),
                                     ("%1$f","%1$d",1), ("%1$d","%1$f",1)]:
            with self.subTest(one=one, other=other):
                self.put(res + "values-en/strings_tools.xml", xml({"one":one,"other":other}))
                result = subprocess.run([sys.executable, str(ci.ROOT / "ci/script/check_localizations.py"),
                                         "--res-dir", res], cwd=self.root, capture_output=True)
                self.assertEqual(result.returncode, expected)
                if expected:
                    self.assertIn(b"FORMAT MISMATCH values-en groupchat_selected_members quantity=", result.stdout)

    def test_touch_target_sixth_line_changes_evidence(self):
        def collect(size):
            file = self.put("Sample.kt", "IconButton(\nonClick = click,\nenabled = true,\ncolors = colors,\n"
                            f"interactionSource = source,\nmodifier = Modifier.size({size}.dp),\n)")
            destination = self.root / "findings.json"
            baseline = self.put("allowance", "Sample.kt: 1")
            hits = check_touch_target.scan_file(file)
            self.assertEqual(len(hits), 1)
            with patch.dict(os.environ, MULIN_FINDINGS=str(destination)):
                gate_delta.capture(check_touch_target.__file__, self.root, baseline, {file.name:hits})
            return json.loads(destination.read_text(encoding="utf-8"))["matches"]
        diff = gate_delta.compare(collect(40), collect(24))
        self.assertEqual(diff["counts"], {"added":1, "removed":1})

    def test_virtual_display_aggregates_do_not_own_reports(self):
        module = "virtual-display-server"
        aggregate = f":{module}:test"
        producer = f":{module}:testDebugUnitTest"
        start = datetime.now(timezone.utc)
        directory = f"{module}/build/test-results/testDebugUnitTest/"
        reports = []
        for index, n in enumerate((9, 3, 2)):
            cases = "".join(f'<testcase classname="A{index}" name="method{i}"/>' for i in range(n))
            reports.append(self.put(directory + f"TEST-A{index}.xml",
                f'<testsuite tests="{n}" failures="0" errors="0" skipped="0" timestamp="{start.isoformat()}">'
                f'{cases}</testsuite>'))
        def read(child="", parent="", required=()):
            output = f"> Task {aggregate}{parent}\n"
            if child is not None:
                output = f"> Task {producer}{child}\n" + output
            return current_units(self.root, [aggregate], output, start, start+timedelta(seconds=2),
                                 {module:list(required)})[module]
        self.assertEqual(read(required=["A1", "A0#method8"])["counts"]["tests"], 14)
        self.assertEqual(read(" FAILED")["task"], "FAILED")
        self.assertIn("issues", read(parent=" FAILED"))
        self.assertIn("issues", read(None))
        self.assertNotIn("counts", read(" FROM-CACHE"))
        self.assertNotIn("counts", read(" UP-TO-DATE"))
        self.assertIn("issues", read(" UP-TO-DATE", required=["A1"]))
        self.assertEqual(read(required=["A0#absent"])["issues"][0]["code"], "missing_target_method")
        reports[-1].unlink()
        self.assertEqual(read(required=["A2"])["issues"][0]["code"], "missing_target_class")
        reports[0].write_text(reports[0].read_text().replace(start.isoformat(), "2020-01-01T00:00:00Z"))
        self.assertEqual(read()["issues"][0]["code"], "suite_outside_run_window")


if __name__ == "__main__":
    unittest.main()
