#!/usr/bin/env python3
"""Build with the established certificate and verify every archived APK."""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import re
import shutil
import signal
import struct
import subprocess
import sys
import tempfile
import zipfile
from pathlib import Path, PurePosixPath

from ci_release_guard import Candidate, git, preflight, require
from generate_release_manifest import sha256_of
from validate_release_apks import EXPECTED_SIGNING_CERT_SHA256, verify_apk
from validate_release_manifest import validate_manifest
from validate_release_signing import SECRET_NAMES, decode_keystore, keytool_path

ABIS = {"arm64-v8a": {"arm64-v8a"}, "armeabi-v7a": {"armeabi-v7a"},
        "universal": {"arm64-v8a", "armeabi-v7a", "x86_64"}}
DB = Path("app/src/main/java/io/zer0/muse/data/session/MuseDb.kt")
PROVIDER = "assets/a11y/accessibility-provider.apk"
RUNTIME_LIBRARIES = {"libmuse_proot.so", "libmuse_proot_loader.so", "libtalloc.so", "libandroid-shmem.so"}
ELF_ABIS = {"arm64-v8a": (2, 183, 16384), "armeabi-v7a": (1, 40, 4096), "x86_64": (2, 62, 16384)}
CHECKS = ["full-gate", "offline-instrumentation", "lintVitalRelease", "signatures", "provider",
          "package-version-abi", "zipalign-16k", "elf-16k", "runtime", "manifest"]


def run(*args: str) -> None:
    subprocess.run(args, check=True)


def sdk_tool(name: str) -> Path:
    tool = Path(os.environ["ANDROID_HOME"]) / "build-tools" / "36.0.0" / name
    require(tool.is_file(), f"Android SDK tool missing: {name}")
    return tool


def verify_elf(data: bytes, abi: str) -> None:
    elf_class, machine, page_size = ELF_ABIS[abi]
    require(len(data) >= 64 and data[:4] == b"\x7fELF" and data[4:7] == bytes((elf_class, 1, 1)),
            "native library has an invalid ELF header or class")
    elf_type, elf_machine, elf_version = struct.unpack_from("<HHI", data, 16)
    require(elf_type in (2, 3) and elf_machine == machine and elf_version == 1, "native library ELF machine/type mismatch")
    if elf_class == 2:
        offset, = struct.unpack_from("<Q", data, 32)
        size, count = struct.unpack_from("<HH", data, 54)
        fmt = "<IIQQQQQQ"
    else:
        offset, = struct.unpack_from("<I", data, 28)
        size, count = struct.unpack_from("<HH", data, 42)
        fmt = "<IIIIIIII"
    require(offset >= (64 if elf_class == 2 else 52) and size == struct.calcsize(fmt) and count > 0 and
            offset + size * count <= len(data), "invalid ELF program headers")
    loads = 0
    for index in range(count):
        entry = struct.unpack_from(fmt, data, offset + index * size)
        if entry[0] != 1:
            continue
        loads += 1
        if elf_class == 2:
            _, _, file_offset, address, _, file_size, memory_size, alignment = entry
        else:
            _, file_offset, address, _, file_size, memory_size, _, alignment = entry
        require(file_offset + file_size <= len(data) and file_size <= memory_size, "invalid ELF PT_LOAD range")
        require(alignment >= page_size and alignment & (alignment - 1) == 0 and
                file_offset % alignment == address % alignment, "ELF PT_LOAD is not aligned for its ABI")
    require(loads > 0, "ELF has no loadable segments")


def runtime_hashes() -> dict[str, str]:
    return {f"lib/{abi}/{name}": sha256_of(Path(f"app/src/main/jniLibs/{abi}/{name}"))
            for abi in ("arm64-v8a", "x86_64") for name in sorted(RUNTIME_LIBRARIES)}


def inspect_zip(apk: Path, expected_abis: set[str], runtime: dict[str, str]) -> bytes | None:
    with zipfile.ZipFile(apk) as archive:
        entries = archive.namelist()
        require(len(entries) == len(set(entries)), "duplicate APK archive entry")
        require(all(not name.startswith("/") and ".." not in PurePosixPath(name).parts and "\\" not in name
                    for name in entries), "unsafe APK archive entry")
        require(archive.testzip() is None, "corrupt APK archive")
        abis = set()
        found_runtime = set()
        for name in entries:
            if name.startswith("lib/") and name.endswith(".so"):
                parts = PurePosixPath(name).parts
                require(len(parts) == 3 and parts[1] in expected_abis, "invalid or unexpected native library ABI")
                abis.add(parts[1])
                library = archive.read(name)
                try:
                    verify_elf(library, parts[1])
                except ValueError as error:
                    raise ValueError(f"{name}: {error}") from error
                if parts[2] in RUNTIME_LIBRARIES:
                    require(name in runtime and hashlib.sha256(library).hexdigest() == runtime[name],
                            f"runtime library digest mismatch: {name}")
                    found_runtime.add(name)
        require(abis == expected_abis, "APK ABI set does not match the distribution contract")
        require(found_runtime == {name for name in runtime if name.split("/")[1] in expected_abis},
                "packaged runtime libraries are incomplete")
        if expected_abis:
            for abi in ("arm64-v8a", "x86_64"):
                asset = f"assets/runtime/manifest-{abi}.json"
                require(asset in entries and archive.read(asset) == Path("app/src/main", asset).read_bytes(),
                        "bundled runtime manifest differs from tagged source")
        return archive.read(PROVIDER) if PROVIDER in entries else None


def check_badging(apk: Path, package: str, version: str, code: int) -> None:
    output = subprocess.check_output([str(sdk_tool("aapt")), "dump", "badging", str(apk)], text=True)
    match = re.search(r"^package: name='([^']+)' versionCode='([^']+)' versionName='([^']+)'", output, re.MULTILINE)
    require(match is not None and match.groups() == (package, str(code), version), "APK package or version mismatch")


def verify_apks(directory: Path, tag: str, code: int, runtime: dict[str, str]) -> list[Path]:
    apks = []
    provider_hash = None
    apksigner = sdk_tool("apksigner")
    for abi, expected in ABIS.items():
        apk = directory / f"Muse_{tag}_{abi}.apk"
        require(apk.is_file() and not apk.is_symlink(), "missing archived distribution APK")
        verify_apk(apk, apksigner)
        check_badging(apk, "io.zer0.muse", tag[1:], code)
        run(str(sdk_tool("zipalign")), "-c", "-P", "16", "4", str(apk))
        provider = inspect_zip(apk, expected, runtime)
        require(provider is not None, "embedded release Provider missing")
        digest = hashlib.sha256(provider).hexdigest()
        require(provider_hash is None or provider_hash == digest, "Provider differs across APKs")
        if provider_hash is None:
            with tempfile.TemporaryDirectory() as temporary:
                nested = Path(temporary) / "provider.apk"
                nested.write_bytes(provider)
                verify_apk(nested, apksigner)
                check_badging(nested, "io.zer0.muse.a11y", "1.0.0", 1)
                run(str(sdk_tool("zipalign")), "-c", "-P", "16", "4", str(nested))
                require(inspect_zip(nested, set(), {}) is None, "unexpected nested Provider")
            provider_hash = digest
        apks.append(apk)
    return apks


def property_value(value: str) -> str:
    require(bool(value) and not any(ch in value for ch in "\r\n\x00"), "invalid signing property")
    units = value.encode("utf-16-be")
    return "".join(escape_unit(unit) for (unit,) in struct.iter_unpack(">H", units))


def escape_unit(unit: int) -> str:
    character = chr(unit)
    if character in "\\ :=#!":
        return "\\" + character
    return character if 33 <= unit <= 126 else f"\\u{unit:04x}"


def build(candidate: Candidate, directory: Path, secrets: dict[str, str]) -> None:
    tag, commit, code = candidate.tag, candidate.commit, candidate.version_code
    require(not directory.exists() and not directory.is_symlink(), "release archive already exists; overwrite refused")
    properties = Path("keystore.properties")
    require(not properties.exists() and not properties.is_symlink(), "pre-existing signing configuration refused")
    require(all(secrets.values()), "environment signing credentials are missing")
    runtime = runtime_hashes()
    with tempfile.TemporaryDirectory(prefix="release-key-", dir=os.environ.get("RUNNER_TEMP")) as temporary:
        keystore = Path(temporary) / "release.jks"
        keystore.write_bytes(decode_keystore(secrets["KEYSTORE_BASE64"]))
        keystore.chmod(0o600)
        try:
            certificate = subprocess.check_output(
                [keytool_path(), "-exportcert", "-keystore", str(keystore), "-storepass:env", "KEYSTORE_PASSWORD",
                 "-alias", secrets["KEY_ALIAS"]], stderr=subprocess.DEVNULL,
                env={**os.environ, "KEYSTORE_PASSWORD": secrets["KEYSTORE_PASSWORD"]},
            )
            require(hashlib.sha256(certificate).hexdigest() == EXPECTED_SIGNING_CERT_SHA256,
                    "keystore certificate differs from the established release certificate")
            values = {"storeFile": str(keystore.resolve()), "storePassword": secrets["KEYSTORE_PASSWORD"],
                      "keyAlias": secrets["KEY_ALIAS"], "keyPassword": secrets["KEY_PASSWORD"]}
            with properties.open("x", encoding="ascii") as stream:
                properties.chmod(0o600)
                stream.write("".join(key + "=" + property_value(value) + "\n" for key, value in values.items()))
            step_files = {"GITHUB_ENV", "GITHUB_OUTPUT", "GITHUB_PATH", "GITHUB_STEP_SUMMARY"}
            build_env = {key: value for key, value in os.environ.items() if key not in step_files}
            subprocess.run(["bash", "gradlew", ":app:assembleRelease", ":app:lintVitalRelease", "--no-daemon",
                            "--no-build-cache", "--no-configuration-cache", "--no-scan", "--rerun-tasks",
                            f"-PversionName={tag[1:]}", f"-PversionCode={code}"], check=True, env=build_env)
        finally:
            properties.unlink(missing_ok=True)

    directory.mkdir(parents=True)
    for abi in ABIS:
        shutil.copyfile(f"app/build/outputs/apk/release/app-{abi}-release.apk", directory / f"Muse_{tag}_{abi}.apk")
    apks = verify_apks(directory, tag, code, runtime)
    apk_args = [arg for apk in apks for arg in ("--apk", str(apk))]
    run(sys.executable, "ci/script/generate_release_manifest.py", "--version-name", tag[1:], "--version-code", str(code),
        *apk_args, "--db-file", str(DB), "--release-notes", f"releases/{tag}/release_body.md",
        "--commit-sha", commit, "--source-ref", tag, "--out", str(directory / "manifest.json"))
    require(not validate_manifest(directory / "manifest.json", apks, DB, tag, commit), "invalid manifest")
    shutil.copyfile(f"releases/{tag}/release_body.md", directory / "release_body.md")
    receipt = {**receipt_metadata(candidate), "runtimeLibraries": runtime}
    (directory / "build-receipt.json").write_text(json.dumps(receipt, indent=2) + "\n", encoding="utf-8")
    files = sorted(directory.iterdir())
    (directory / "SHA256SUMS.txt").write_text("".join(f"{sha256_of(path)}  {path.name}\n" for path in files), encoding="ascii")


def receipt_metadata(candidate: Candidate) -> dict:
    return {"sourceCommit": candidate.commit, "sourceRef": candidate.tag, "sourceTagObject": candidate.tag_object,
            "sourceTree": git("rev-parse", "HEAD^{tree}"), "versionCode": candidate.version_code,
            "runId": os.environ["GITHUB_RUN_ID"], "runAttempt": os.environ["GITHUB_RUN_ATTEMPT"], "checks": CHECKS}


def verify_archive(directory: Path, candidate: Candidate) -> list[Path]:
    tag, commit, code = candidate.tag, candidate.commit, candidate.version_code
    names = {f"Muse_{tag}_{abi}.apk" for abi in ABIS} | {"manifest.json", "release_body.md", "build-receipt.json", "SHA256SUMS.txt"}
    require(directory.is_dir() and not directory.is_symlink() and
            {path.name for path in directory.iterdir()} == names, "archive file set mismatch")
    require(all(path.is_file() and not path.is_symlink() for path in directory.iterdir()), "unsafe release archive")
    checksums = (directory / "SHA256SUMS.txt").read_text(encoding="ascii")
    expected = "".join(f"{sha256_of(directory / name)}  {name}\n" for name in sorted(names - {"SHA256SUMS.txt"}))
    require(checksums == expected, "archive checksums mismatch")
    receipt = json.loads((directory / "build-receipt.json").read_text(encoding="utf-8"))
    require(isinstance(receipt, dict) and all(receipt.get(key) == value for key, value in receipt_metadata(candidate).items()),
            "archive source/run mismatch")
    runtime = receipt.get("runtimeLibraries")
    expected_paths = {f"lib/{abi}/{name}" for abi in ("arm64-v8a", "x86_64") for name in RUNTIME_LIBRARIES}
    require(isinstance(runtime, dict) and set(runtime) == expected_paths and
            all(isinstance(digest, str) and re.fullmatch("[0-9a-f]{64}", digest) for digest in runtime.values()),
            "runtime library receipt is incomplete")
    apks = verify_apks(directory, tag, code, runtime)
    manifest = json.loads((directory / "manifest.json").read_text(encoding="utf-8"))
    require(isinstance(manifest, dict) and manifest.get("versionCode") == code and
            isinstance(manifest.get("apkArtifacts"), list) and manifest.get("apkFile") == apks[0].name and
            manifest.get("releaseNotesRef") == f"releases/{tag}/release_body.md", "manifest contract mismatch")
    require(not validate_manifest(directory / "manifest.json", apks, DB, tag, commit), "archive manifest invalid")
    require((directory / "release_body.md").read_bytes() == Path(f"releases/{tag}/release_body.md").read_bytes(),
            "archive notes differ from the committed notes")
    return sorted(directory.iterdir())


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--directory", type=Path, default=Path("build/ci-release"))
    args = parser.parse_args()
    signal.signal(signal.SIGTERM, terminate)
    try:
        os.umask(0o077)
        secrets = {name: os.environ.pop(name, "") for name in SECRET_NAMES}
        candidate = preflight(True)
        os.environ.pop("GH_TOKEN", None)
        build(candidate, args.directory, secrets)
        verify_archive(args.directory, candidate)
    except subprocess.CalledProcessError as error:
        print(f"Release package command failed with exit {error.returncode}.", file=sys.stderr)
        return 1
    except (OSError, ValueError, RuntimeError, zipfile.BadZipFile, struct.error) as error:
        print(f"Release package blocked: {error}", file=sys.stderr)
        return 1
    print("Complete signed release archive verified.")
    return 0


def terminate(_signum: int, _frame: object) -> None:
    raise InterruptedError("release signing cancelled")


if __name__ == "__main__":
    raise SystemExit(main())
