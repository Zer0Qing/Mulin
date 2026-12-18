#!/usr/bin/env python3
"""Verify every release APK with Android's apksigner before publication.

This check validates the APK signing block without reading or printing keystore
credentials. It is intentionally independent from Gradle signing configuration
so a release cannot pass merely because an APK was produced.
"""

from __future__ import annotations

import argparse
import glob
import os
import re
import shutil
import subprocess
import sys
from collections import Counter
from pathlib import Path
from zipfile import BadZipFile, ZipFile

EXPECTED_SIGNING_CERT_SHA256 = "e82f4ecde8304b7d78b530336a48e41a42b80c0ebac8af2d2c10448277644ebf"
CERTIFICATE_SHA256_RE = re.compile(
    r"Signer #\d+ certificate SHA-256 digest:\s*([0-9a-fA-F]{64})",
)
APK_LAYOUTS = {
    "arm64-v8a": {"arm64-v8a"},
    "armeabi-v7a": {"armeabi-v7a"},
    "x86_64": {"x86_64"},
    "universal": {"arm64-v8a", "armeabi-v7a", "x86_64"},
}
# Dependencies can contribute x86 libraries to a universal APK even though
# there is no x86 split or x86 runtime.
UNIVERSAL_OPTIONAL_ABIS = {"x86"}
REQUIRED_ASSETS = (
    "assets/a11y/accessibility-provider.apk",
    "assets/vd/vd-server.jar",
    "assets/devdocs/user_guide.md",
    "assets/devdocs/user_guide_en.md",
)
PROOT_LIBRARIES = (
    "libmuse_proot.so", "libmuse_proot_loader.so", "libtalloc.so", "libandroid-shmem.so",
)
EMBEDDED_RUNTIME_LIBRARY = re.compile(
    r"(?:libmuse_node|libicu(?:data|i18n|uc)|libmuse_python|libpython[^/]*|[^/]+_python|[^/]+\.cpython-[^/]+)\.so",
)


def resolve_apksigner(explicit: Path | None = None) -> Path:
    """Find apksigner from an explicit path, Android SDK, or PATH."""
    candidates: list[Path] = []
    if explicit is not None:
        candidates.append(explicit)
    for root_name in ("ANDROID_HOME", "ANDROID_SDK_ROOT"):
        root = os.environ.get(root_name)
        if not root:
            continue
        build_tools = Path(root) / "build-tools"
        if build_tools.is_dir():
            for version_dir in sorted(build_tools.iterdir(), reverse=True):
                if version_dir.is_dir():
                    candidates.append(version_dir / "apksigner")
                    candidates.append(version_dir / "apksigner.bat")
    for command in ("apksigner", "apksigner.bat"):
        found = shutil.which(command)
        if found:
            candidates.append(Path(found))
    for candidate in candidates:
        if candidate.is_file():
            return candidate
    raise FileNotFoundError("apksigner not found; install/configure Android SDK build-tools")


def verify_apk(apk: Path, apksigner: Path) -> None:
    """Verify APK structure and require the established release signing certificate."""
    command = [str(apksigner), "verify", "--verbose", "--print-certs", str(apk)]
    if apksigner.suffix.lower() == ".bat":
        command = ["cmd", "/c", *command]
    result = subprocess.run(command, capture_output=True, text=True)
    if result.returncode != 0:
        detail = (result.stderr or result.stdout).strip().splitlines()
        safe_detail = detail[-1] if detail else "apksigner returned a non-zero exit code"
        raise RuntimeError(f"APK 签名校验失败: {apk.name}: {safe_detail}")
    output = f"{result.stdout}\n{result.stderr}"
    fingerprints = [value.lower() for value in CERTIFICATE_SHA256_RE.findall(output)]
    if not fingerprints:
        raise RuntimeError(f"APK 未返回签名证书 SHA-256: {apk.name}")
    if any(value != EXPECTED_SIGNING_CERT_SHA256 for value in fingerprints):
        raise RuntimeError(f"APK 签名证书与发布证书不一致: {apk.name}")


def verify_apk_layout(apk: Path, abi: str) -> dict:
    """Read ZIP metadata for the known Android package layout."""
    required_abis = APK_LAYOUTS[abi]
    optional_abis = UNIVERSAL_OPTIONAL_ABIS if abi == "universal" else set()
    with ZipFile(apk) as archive:
        members = [entry for entry in archive.infolist() if not entry.is_dir()]
    names = Counter(entry.filename for entry in members)
    members_by_name = {entry.filename: entry for entry in members}
    problems = [f"重复条目 {name}" for name, count in names.items() if count > 1]
    native_sizes: dict[str, int] = {}
    nonempty_abis = set()
    asset_size = 0
    for entry in members:
        if entry.filename.startswith("assets/"):
            asset_size += entry.compress_size
        parts = entry.filename.split("/")
        if len(parts) != 3 or parts[0] != "lib" or not parts[2].endswith(".so"):
            continue
        _, native_abi, library = parts
        native_sizes[native_abi] = native_sizes.get(native_abi, 0) + entry.compress_size
        if entry.file_size:
            nonempty_abis.add(native_abi)
        if EMBEDDED_RUNTIME_LIBRARY.fullmatch(library):
            problems.append(f"包内运行时库 {entry.filename}")
    actual_abis = native_sizes.keys()
    if missing := required_abis - nonempty_abis:
        problems.append(f"缺少 ABI {', '.join(sorted(missing))}")
    if unexpected := actual_abis - required_abis - optional_abis:
        problems.append(f"不符合 {abi} 的 ABI {', '.join(sorted(unexpected))}")

    required_names = list(REQUIRED_ASSETS)
    for native_abi in sorted(required_abis & {"arm64-v8a", "x86_64"}):
        required_names.extend(f"lib/{native_abi}/{library}" for library in PROOT_LIBRARIES)
    for name in required_names:
        if name not in members_by_name or members_by_name[name].file_size == 0:
            problems.append(f"缺少非空条目 {name}")
    if problems:
        raise RuntimeError(f"{apk.name} ({abi}): " + "; ".join(problems))

    return {
        "apk": apk.stat().st_size,
        "assets": asset_size,
        "native": dict(sorted(native_sizes.items())),
    }


def report_apk_layout(apk: Path, abi: str) -> None:
    sizes = verify_apk_layout(apk, abi)
    native = ", ".join(f"{name}={size}" for name, size in sizes["native"].items())
    print(f"[布局校验] PASS: {apk.name} ({abi}) APK={sizes['apk']} assets={sizes['assets']} native: {native} bytes")


def expand_apks(patterns: list[str]) -> list[Path]:
    """Expand file/glob arguments and return unique regular APK files."""
    files: list[Path] = []
    seen: set[Path] = set()
    for pattern in patterns:
        matches = [Path(item) for item in sorted(glob.glob(pattern))]
        if not matches and Path(pattern).is_file():
            matches = [Path(pattern)]
        for path in matches:
            resolved = path.resolve()
            if resolved in seen:
                continue
            seen.add(resolved)
            if path.is_file() and path.suffix.lower() == ".apk":
                files.append(path)
    return files


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--apk", action="append", required=True, help="APK 文件或 glob，可重复传入")
    parser.add_argument("--apksigner", type=Path, help="可选的 apksigner 路径")
    parser.add_argument("--payload-only", action="store_true", help="仅检查单个 APK 的包内布局")
    parser.add_argument("--abi", choices=APK_LAYOUTS, help="指定布局检查使用的 ABI 或 universal")
    args = parser.parse_args()
    if args.payload_only != (args.abi is not None):
        parser.error("--payload-only 和 --abi 必须一起提供")
    if args.payload_only and args.apksigner is not None:
        parser.error("--payload-only 不运行 apksigner")
    apks = expand_apks(args.apk)
    if not apks:
        print("FATAL: 没有匹配到任何 APK", file=sys.stderr)
        return 1
    if args.payload_only:
        if len(apks) != 1:
            parser.error("布局检查需要恰好一个 APK")
        try:
            report_apk_layout(apks[0], args.abi)
        except (BadZipFile, OSError, RuntimeError) as error:
            print(f"release APK layout preflight failed: {error}", file=sys.stderr)
            return 1
        return 0
    try:
        apksigner = resolve_apksigner(args.apksigner)
        for apk in apks:
            verify_apk(apk, apksigner)
            print(f"[签名校验] PASS: {apk.name}")
    except (FileNotFoundError, OSError, RuntimeError) as error:
        print(f"release APK signing preflight failed: {error}", file=sys.stderr)
        return 1
    print(f"release APK signing preflight PASS: {len(apks)} APK(s)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
