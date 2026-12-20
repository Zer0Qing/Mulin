import sys
import tempfile
import unittest
from pathlib import Path

SCRIPT_DIR = Path(__file__).resolve().parent
sys.path.insert(0, str(SCRIPT_DIR))

from resolve_release_version import resolve


class ReleaseVersionBaselineTest(unittest.TestCase):
    def test_literal_defaults_and_mismatched_tag(self):
        # Fixed contract fixture, independent of the current release line.
        with tempfile.TemporaryDirectory() as tmp:
            gradle = Path(tmp) / "build.gradle.kts"
            gradle.write_text(
                'versionCode = injectedCode\n    ?: 262\nversionName = injectedName\n    ?: "2.6.2"\n',
                encoding="utf-8",
            )
            self.assertEqual(("2.6.2", 262), resolve("v2.6.2", gradle))
            with self.assertRaisesRegex(ValueError, "does not match"):
                resolve("v2.6.3", gradle)


if __name__ == "__main__":
    unittest.main()
