import importlib.util
from pathlib import Path
import unittest


SIGNER = Path(__file__).resolve().parents[2] / "sign.py"
spec = importlib.util.spec_from_file_location("market_signer", SIGNER)
signer = importlib.util.module_from_spec(spec)
spec.loader.exec_module(signer)


class ManifestRuntimeTest(unittest.TestCase):
    def setUp(self):
        self.sample = {
            "id": "signed-test",
            "name": "Signed test",
            "signature": {
                "publisherId": "example",
                "publicKey": "fixture",
                "signature": "fixture",
            },
        }

    def signature_input(self, raw):
        manifest = signer.normalize_manifest(raw, with_signature=True)
        return signer.signature_input(signer.build_parts(manifest, "main.js", b"entry", {}, True))

    def test_default_js_keeps_legacy_signature_input(self):
        manifest = signer.normalize_manifest({**self.sample, "runtime": "js"}, with_signature=True)
        self.assertNotIn("runtime", manifest)
        self.assertEqual(self.signature_input(self.sample), self.signature_input({**self.sample, "runtime": "js"}))

    def test_node_and_python_are_signed_after_entry(self):
        for runtime, entry in (("node", "main.js"), ("python", "main.py")):
            with self.subTest(runtime=runtime):
                raw = {**self.sample, "runtime": runtime, "entry": entry}
                manifest = signer.normalize_manifest(raw, with_signature=True)
                packed = signer.build_parts(manifest, entry, b"entry", {}, True)
                self.assertIn(f'"entry":"{entry}","runtime":"{runtime}","kind":'.encode(), packed[0][1])
                downgraded = signer.normalize_manifest({**raw, "runtime": "js"}, with_signature=True)
                self.assertNotEqual(
                    signer.signature_input(packed),
                    signer.signature_input(signer.build_parts(downgraded, entry, b"entry", {}, True)),
                )


if __name__ == "__main__":
    unittest.main()
