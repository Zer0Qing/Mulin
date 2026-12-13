import sys
import tempfile
import unittest
from pathlib import Path

SCRIPT_DIR = Path(__file__).resolve().parent
sys.path.insert(0, str(SCRIPT_DIR))

from resolve_release_version import resolve


class ReleaseVersionBaselineTest(unittest.TestCase):
    def test_version_and_code_come_from_gradle_defaults(self):
        with tempfile.TemporaryDirectory() as temporary:
            gradle_file = Path(temporary) / "build.gradle.kts"
            gradle_file.write_text(
                'versionCode = project.findProperty("versionCode")\n'
                '    ?: 262\n'
                'versionName = project.findProperty("versionName")\n'
                '    ?: "2.6.2"\n',
                encoding="utf-8",
            )
            self.assertEqual(("2.6.2", 262), resolve("v2.6.2", gradle_file))
            with self.assertRaisesRegex(ValueError, "does not match Gradle default"):
                resolve("v2.6.3", gradle_file)


if __name__ == "__main__":
    unittest.main()
