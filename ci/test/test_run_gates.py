import subprocess
import sys
import unittest
import tempfile
from pathlib import Path
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "script"))
import run_gates
from pr_check import WorktreeSnapshot


class RunGatesTest(unittest.TestCase):
    def test_exit_code_two_is_an_error_even_if_previously_recorded(self):
        gate = Path("check_example.py")
        completed = subprocess.CompletedProcess([], 2, "", "dependency unavailable")
        with patch.object(run_gates.subprocess, "run", return_value=completed):
            self.assertEqual(run_gates.run_gate(gate), ("error", "exit 2: dependency unavailable"))
            with (
                patch.object(run_gates, "capture_worktree", return_value=WorktreeSnapshot("base", "fp", ())),
                patch.object(run_gates, "discover", return_value=[gate]),
                patch.object(run_gates, "load_baseline", return_value={gate.name: "error"}),
                tempfile.TemporaryDirectory() as tmp,
                patch.object(sys, "argv", ["run_gates.py", "--log-dir", tmp]),
            ):
                self.assertEqual(run_gates.main(), 1)

    def test_historical_red_stays_failed_even_without_all(self):
        gate = Path("check_known.py")
        with (
            tempfile.TemporaryDirectory() as tmp,
            patch.object(run_gates, "capture_worktree", return_value=WorktreeSnapshot("base", "fp", ())),
            patch.object(run_gates, "discover", return_value=[gate]),
            patch.object(run_gates, "load_baseline", return_value={gate.name: "red"}),
            patch.object(run_gates, "run_command", return_value=(1, "red", "known failure")),
            patch.object(sys, "argv", ["run_gates.py", "--log-dir", tmp]),
        ):
            self.assertEqual(run_gates.main(), 1)

    def test_contextual_gate_reports_skip_without_launching(self):
        with patch.object(run_gates.subprocess, "run") as launch:
            status, _ = run_gates.run_gate(Path("check_release_body_bilingual.py"))
            self.assertEqual(status, "skip")
            launch.assert_not_called()


if __name__ == "__main__":
    unittest.main()
