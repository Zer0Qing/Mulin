#!/usr/bin/env python3
"""Keep the three APK bootstrap assets in sync with the compute-node source."""

from itertools import zip_longest
from pathlib import Path
import tempfile
import unittest


SOURCE_DIR = Path("compute-node")
ASSET_DIR = Path("app/src/main/assets/compute-node")
FILES = ("bootstrap.sh", "server.mjs", "document-index.py", "collaboration-room.mjs")

# The APK and standalone bootstrap currently render different branding at these three sites.
BOOTSTRAP_EXCEPTIONS = (
    (
        (b"usage() {", b"  cat <<'USAGE'"),
        b"Muse compute node bootstrap",
        b"  Mulin compute node bootstrap",
        b"",
    ),
    (
        (b'  cat > "$temporary" <<EOF', b"[Unit]"),
        b"Description=Muse Compute Node",
        b"Description=Mulin Compute Node",
        b"After=network-online.target",
    ),
    (
        (b'  cat > "$unit_path" <<EOF', b"[Unit]"),
        b"Description=Muse Compute Node",
        b"Description=Mulin Compute Node",
        b"After=network-online.target",
    ),
)


def first_difference(name: str, source: bytes, asset: bytes) -> int | None:
    source_lines = source.replace(b"\r\n", b"\n").split(b"\n")
    asset_lines = asset.replace(b"\r\n", b"\n").split(b"\n")
    exceptions = list(BOOTSTRAP_EXCEPTIONS) if name == "bootstrap.sh" else []
    for index, (source_line, asset_line) in enumerate(zip_longest(source_lines, asset_lines)):
        if source_line == asset_line:
            continue
        if index >= 2 and index + 1 < min(len(source_lines), len(asset_lines)):
            before = tuple(source_lines[index - 2:index])
            after = source_lines[index + 1]
            exception = (before, source_line, asset_line, after)
            if exception in exceptions and (
                tuple(asset_lines[index - 2:index]) == before and asset_lines[index + 1] == after
            ):
                exceptions.remove(exception)
                continue
        return index + 1
    return None


def find_asset_mismatches(root: Path) -> list[str]:
    errors = []
    for name in FILES:
        source = SOURCE_DIR / name
        asset = ASSET_DIR / name
        missing = [path for path in (source, asset) if not (root / path).is_file()]
        if missing:
            errors.extend(f"Missing compute-node file: {path.as_posix()}" for path in missing)
            continue
        line = first_difference(name, (root / source).read_bytes(), (root / asset).read_bytes())
        if line is not None:
            errors.append(f"{source.as_posix()} and {asset.as_posix()} differ at line {line}")
    return errors


class ComputeNodeAssetParityTest(unittest.TestCase):
    def test_collaboration_room_module_is_distributed(self):
        root = Path(__file__).resolve().parents[2]
        for path in (SOURCE_DIR, ASSET_DIR):
            bootstrap = (root / path / "bootstrap.sh").read_text(encoding="utf-8")
            self.assertIn('source_room="$SCRIPT_DIR/collaboration-room.mjs"', bootstrap)
            self.assertIn('"$MUSE_DIR/bin/collaboration-room.mjs"', bootstrap)
            server = (root / path / "server.mjs").read_text(encoding="utf-8")
            self.assertIn("import('./collaboration-room.mjs')", server)

    def test_current_compute_node_assets(self):
        errors = find_asset_mismatches(Path(__file__).resolve().parents[2])
        self.assertEqual(errors, [], "\n".join(errors))

    def test_newlines_and_known_branding_are_allowed(self):
        for before, source_line, asset_line, after in BOOTSTRAP_EXCEPTIONS:
            with self.subTest(before=before):
                source = b"\n".join((*before, source_line, after, b""))
                asset = b"\r\n".join((*before, asset_line, after, b""))
                self.assertIsNone(first_difference("bootstrap.sh", source, asset))
                self.assertIsNone(first_difference("bootstrap.sh", source, source))

    def test_new_branding_context_or_duplicate_is_rejected(self):
        before, source_line, asset_line, after = BOOTSTRAP_EXCEPTIONS[0]
        self.assertEqual(first_difference("bootstrap.sh", source_line, asset_line), 1)
        source = b"\n".join((*before, source_line, after, b""))
        asset = b"\n".join((*before, asset_line, after, b""))
        self.assertEqual(first_difference("bootstrap.sh", source + source, asset + asset), 7)
        self.assertEqual(first_difference("server.mjs", source, asset), 3)

    def test_changed_content_and_missing_copy_report_paths(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            (root / SOURCE_DIR).mkdir(parents=True)
            (root / ASSET_DIR).mkdir(parents=True)
            for name in FILES:
                (root / SOURCE_DIR / name).write_bytes(b"original\n")
                (root / ASSET_DIR / name).write_bytes(b"original\r\n")
            self.assertEqual(find_asset_mismatches(root), [])

            (root / ASSET_DIR / "server.mjs").write_bytes(b"changed\n")
            (root / SOURCE_DIR / "document-index.py").unlink()
            mismatches = find_asset_mismatches(root)
            self.assertEqual(len(mismatches), 2)
            self.assertIn("app/src/main/assets/compute-node/server.mjs differ at line 1", mismatches[0])
            self.assertEqual(mismatches[1], "Missing compute-node file: compute-node/document-index.py")


if __name__ == "__main__":
    unittest.main()
