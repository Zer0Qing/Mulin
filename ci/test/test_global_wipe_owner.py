import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "script"))
from check_global_wipe_owner import scan_source


class GlobalWipeOwnerTest(unittest.TestCase):
    def test_scans_multiline_production_calls(self):
        code = "WebStorage.getInstance()\n    .deleteAllData();\nmanager.clearApplicationUserData();"
        self.assertEqual(scan_source(code), [(1, "webstorage_delete_all_data"), (3, "application_clear_all")])

    def test_ignores_documentation_and_string_examples(self):
        self.assertEqual(scan_source('''// removeAllCookies(null)
val sample = """WebStorage.getInstance().deleteAllData()"""
val example = "manager.clearApplicationUserData()"
'''), [])


if __name__ == "__main__":
    unittest.main()
