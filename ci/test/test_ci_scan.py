import contextlib
import importlib.util
import io
import json
import subprocess
import sys
import tempfile
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path
from unittest.mock import patch


SCRIPT = Path(__file__).resolve().parents[1] / "script" / "ci_scan.py"
SPEC = importlib.util.spec_from_file_location("ci_scan", SCRIPT)
ci_scan = importlib.util.module_from_spec(SPEC)
sys.modules[SPEC.name] = ci_scan
SPEC.loader.exec_module(ci_scan)


class ScannerTest(unittest.TestCase):
    source = "app/src/main/kotlin/A File.kt"
    secondary = "library/vendor/kotlin/B.kt"

    def setUp(self):
        temp = tempfile.TemporaryDirectory(prefix="mulin-ci-scan-test-")
        self.addCleanup(temp.cleanup)
        self.workspace = Path(temp.name).resolve()
        self.current = self.workspace / "current-tree"
        self.previous = self.workspace / "previous-tree"
        self.out = self.workspace / "output"
        for root in (self.current, self.previous):
            self.make_source(root)
        self.jar = self.workspace / "synthetic.jar"
        self.jar.write_bytes(b"synthetic test classpath")
        self.findings = {"detekt": True, "ktlint": True}
        self.invocations = []

    @staticmethod
    def write(root, relative, value):
        path = root / relative
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(value)

    def make_source(self, root):
        files = {
            "settings.gradle.kts": b'include(\n ":app", /* comment */ ":library", ":empty",\n)\n// include(":disabled")\n',
            "app/build.gradle.kts": b"",
            "library/build.gradle.kts": b"",
            "empty/build.gradle.kts": b"",
            "gradle/libs.versions.toml": b'[versions]\ndetekt = "1.23.8"\nktlint = "12.1.1"\n',
            "detekt.yml": b"build:\n  maxIssues: 0\n",
            ".editorconfig": b"root = true\n[*.kt]\nindent_size = 4\n",
            "app/src/.editorconfig": b"[*.kt]\nindent_size = 2\n",
            "app/detekt-baseline.xml": b"baseline must stay untouched",
            self.source: b"fun a() = Unit\n",
            self.secondary: b"fun b() = Unit\n",
            "app/build/generated/Generated.kt": b"generated output",
        }
        for relative, data in files.items():
            self.write(root, relative, data)
        for relative in ci_scan.WRAPPER_FILES:
            self.write(root, relative, b"synthetic test wrapper")

    def fake_process(self, command, cwd, env, *, input_text=None):
        scanner = next(scanner for scanner, entry in ci_scan.MAIN_CLASSES.items() if entry in command)
        self.invocations.append((scanner, cwd))
        self.assertFalse((cwd / "app/detekt-baseline.xml").exists())
        self.assertFalse((cwd / "app/build/generated/Generated.kt").exists())
        self.assertFalse((cwd / "local.properties").exists())
        self.assertEqual((cwd / "app/src/.editorconfig").read_bytes(), b"[*.kt]\nindent_size = 2\n")
        self.assertFalse(any("--baseline" in option for option in command))
        raw = cwd.parent / f"{scanner}.xml"
        report = ET.Element("checkstyle", version="8.0")
        count = 0
        if self.findings[scanner]:
            name = str(cwd / self.source) if scanner == "detekt" else self.source
            file = ET.SubElement(report, "file", name=name)
            rule = "detekt.MagicNumber" if scanner == "detekt" else "standard:indent"
            ET.SubElement(file, "error", line="1", column="1", severity="error", source=rule, message="finding")
            count = 1
        raw.write_bytes(ET.tostring(report))
        if scanner == "detekt":
            output = "Project Statistics:\n\t- number of kt files: 2\n"
            returncode = count * 2
        else:
            self.assertEqual(command[-1], ".")
            self.assertIsNone(input_text)
            self.assertEqual(sorted(path.relative_to(cwd).as_posix() for path in cwd.rglob("*.kt")),
                             [self.source, self.secondary])
            output = f"DEBUG Finished processing in 10ms / 2 file(s) scanned / {count} error(s) found"
            returncode = count
        return subprocess.CompletedProcess(command, returncode, stdout=output)

    def run_main(self, *extra, use_previous=True, process=None, resolve=None):
        args = ["--root", str(self.current), "--out", str(self.out), *extra]
        if use_previous:
            args += ["--base-root", str(self.previous)]
        classpaths = {scanner: [self.jar] for scanner in ci_scan.SCANNERS}
        with (
            patch.object(ci_scan, "resolve_scanners", return_value=classpaths, side_effect=resolve),
            patch.object(ci_scan, "run_process", side_effect=process or self.fake_process),
            contextlib.redirect_stdout(io.StringIO()),
            contextlib.redirect_stderr(io.StringIO()),
        ):
            return ci_scan.main(args)

    def manifest(self, label):
        return json.loads((self.out / f"{label}.json").read_bytes())

    def test_plan_covers_all_modules_without_running_scanners(self):
        self.assertEqual(self.run_main("--plan"), 0)
        self.assertEqual(self.invocations, [])
        self.assertFalse((self.out / "current.json").exists())
        data = self.manifest("scan-plan")["current"]
        self.assertEqual(data["modules"], [
            {"module": "app", "source_file_count": 1},
            {"module": "empty", "source_file_count": 0},
            {"module": "library", "source_file_count": 1},
        ])
        self.assertEqual(len(data["expected_reports"]), 4)

    def test_both_snapshots_have_verified_partitioned_evidence(self):
        self.write(self.current, "local.properties", b"local-only test value")
        self.write(self.current, self.source, b"fun a() = 42\n")
        self.assertEqual(self.run_main("--offline"), 1)
        current, previous = (self.manifest(label) for label in ("current", "previous"))
        self.assertEqual(len({path for _, path in self.invocations}), 2)
        self.assertFalse(any(path.exists() for _, path in self.invocations))
        for label, manifest, root in (("current", current, self.current), ("previous", previous, self.previous)):
            self.assertEqual(manifest["status"], "completed")
            self.assertEqual(len(manifest["reports"]), 4)
            for receipt in manifest["reports"]:
                path = self.source if receipt["module"] == "app" else self.secondary
                report = (self.out / receipt["path"]).read_bytes()
                self.assertTrue(receipt["path"].startswith(f"{label}/"))
                self.assertEqual(receipt["sha256"], ci_scan.sha256(report))
                self.assertEqual(receipt["source_files"], {path: ci_scan.sha256((root / path).read_bytes())})
                names = [entry.attrib["name"] for entry in ET.fromstring(report)]
                expected = [path] if receipt["module"] == "app" else []
                self.assertEqual(names, expected)
                self.assertEqual(receipt["exit_code"], int(bool(expected)))
        self.assertEqual(
            [item["config_sha256"] for item in current["reports"]],
            [item["config_sha256"] for item in previous["reports"]],
        )
        self.assertEqual((self.current / "app/detekt-baseline.xml").read_bytes(), b"baseline must stay untouched")

    def test_clean_reports_and_missing_history_are_distinguished(self):
        self.findings = dict.fromkeys(ci_scan.SCANNERS, False)
        self.assertEqual(self.run_main(), 0)
        self.assertEqual(self.run_main(use_previous=False), 2)
        self.assertEqual(self.manifest("current")["status"], "completed")
        self.assertEqual(self.manifest("previous")["status"], "missing")
        self.assertEqual(self.manifest("previous")["reports"], [])

    def test_identical_tools_reuse_resolution_but_scan_both_snapshots(self):
        resolutions = []

        def resolve(snapshot, project, _offline, _env):
            resolutions.append((snapshot.root, project))
            return {scanner: [self.jar] for scanner in ci_scan.SCANNERS}

        self.assertEqual(self.run_main(resolve=resolve), 1)
        self.assertEqual(len(resolutions), 1)
        self.assertEqual(len(self.invocations), 4)
        self.assertNotIn(self.current, resolutions[0][1].parents)
        self.assertNotIn(self.previous, resolutions[0][1].parents)

    def test_changed_rule_configuration_has_different_digest(self):
        self.write(self.previous, "detekt.yml", b"build:\n  maxIssues: 0\nstyle:\n  active: true\n")
        self.assertEqual(self.run_main(), 1)
        current, previous = (self.manifest(label)["reports"] for label in ("current", "previous"))
        for left, right in zip(current, previous):
            self.assertEqual(left["scanner"], right["scanner"])
            if left["scanner"] == "detekt":
                self.assertNotEqual(left["config_sha256"], right["config_sha256"])
            else:
                self.assertEqual(left["config_sha256"], right["config_sha256"])

    def test_resolution_failure_under_retained_output_is_not_comparable(self):
        self.assertEqual(self.run_main(), 1)

        def resolve(*_args):
            raise ci_scan.ScanError("gradle_resolution_failed")

        self.assertEqual(self.run_main(resolve=resolve), 2)
        self.assertEqual(self.manifest("current")["diagnostic"], "gradle_resolution_failed")
        self.assertEqual({r["status"] for r in self.manifest("current")["reports"]}, {"failed"})
        self.assertEqual(len(self.invocations), 4)

    def test_concurrent_output_owner_keeps_its_manifest(self):
        self.write(self.out, "current.json", b"running owner")
        (self.out / ".ci-scan-running").mkdir()
        self.assertEqual(self.run_main(), 2)
        self.assertEqual((self.out / "current.json").read_bytes(), b"running owner")
        self.assertEqual(self.invocations, [])

    def test_unexpected_exit_with_valid_xml_fails_closed(self):
        def process(command, cwd, env, **kwargs):
            result = self.fake_process(command, cwd, env, **kwargs)
            if ci_scan.MAIN_CLASSES["detekt"] in command:
                result.returncode = 1
            return result

        self.assertEqual(self.run_main(process=process), 2)
        result = self.manifest("current")
        self.assertEqual(result["scanners"]["detekt"]["diagnostic"], "scanner_execution_failed")
        self.assertEqual(result["scanners"]["ktlint"]["status"], "completed")
        self.assertEqual(sum(r["status"] == "failed" for r in result["reports"]), 2)

    def test_missing_report_and_incomplete_coverage_fail_closed(self):
        def process(command, cwd, env, **kwargs):
            result = self.fake_process(command, cwd, env, **kwargs)
            if ci_scan.MAIN_CLASSES["detekt"] in command:
                (cwd.parent / "detekt.xml").unlink()
            else:
                result.stdout = result.stdout.replace("2 file(s)", "1 file(s)")
            return result

        self.assertEqual(self.run_main(process=process), 2)
        scanners = self.manifest("current")["scanners"]
        self.assertEqual(scanners["detekt"]["diagnostic"], "missing_checkstyle")
        self.assertEqual(scanners["ktlint"]["diagnostic"], "incomplete_scanner_evidence")

    def test_ktlint_parse_error_cannot_count_as_lint_debt(self):
        def process(command, cwd, env, **kwargs):
            result = self.fake_process(command, cwd, env, **kwargs)
            if ci_scan.MAIN_CLASSES["ktlint"] in command:
                report = cwd.parent / "ktlint.xml"
                report.write_bytes(report.read_bytes().replace(b"standard:indent", b""))
            return result

        self.assertEqual(self.run_main(process=process), 2)
        self.assertEqual(self.manifest("current")["scanners"]["ktlint"]["diagnostic"], "scanner_reported_diagnostic")

    def test_undeclared_source_module_fails_closed(self):
        self.write(self.current, "disabled/src/Found.kt", b"fun x() = Unit")
        self.assertEqual(self.run_main("--plan"), 2)
        self.assertEqual(self.manifest("scan-plan")["current"]["diagnostic"], "kotlin_outside_enabled_modules")

    def test_dynamic_settings_are_rejected(self):
        for settings in ('if (property("module") == "x") { include(":app") }', 'include(moduleName)',
                         'if (someCondition)\ninclude(":app")',
                         'include(":app"); project(":app").projectDir = file("another")'):
            with self.subTest(settings=settings), self.assertRaises(ci_scan.ScanError):
                ci_scan.enabled_modules(settings)

    def test_unsafe_and_duplicate_xml_paths_are_rejected(self):
        report = self.workspace / "test.xml"
        for entries in (("../app/src/main/kotlin/A File.kt",), (self.source, self.source)):
            with self.subTest(entries=entries), self.assertRaises(ci_scan.ScanError):
                tree = ET.Element("checkstyle")
                for name in entries:
                    ET.SubElement(tree, "file", name=name)
                report.write_bytes(ET.tostring(tree))
                ci_scan.parse_reports(report, self.current, {self.source: "app"}, "detekt")


if __name__ == "__main__":
    unittest.main()
