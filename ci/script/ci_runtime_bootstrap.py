#!/usr/bin/env python3
"""Restore the eight pinned Android runtime libraries without building a rootfs."""

from __future__ import annotations

import argparse
from contextlib import contextmanager
import hashlib
from http.client import HTTPException
import json
import os
from pathlib import Path
import re
import shutil
import stat
import subprocess
import sys
import tempfile
from urllib.error import HTTPError
from urllib.request import urlopen
import zipfile


APK_URL = "https://github.com/Zer0Qing/Mulin/releases/download/v2.8.0/Muse_v2.8.0_universal.apk"
APK_NAME = "Muse_v2.8.0_universal.apk"
APK_SHA256 = "32d1f4a7456cac52456792ca84847c7e961d1bd984d1de95f43faa56e38cc91d"
APK_SIZE = 116610309
CERT_SHA256 = "e82f4ecde8304b7d78b530336a48e41a42b80c0ebac8af2d2c10448277644ebf"
MEMBERS = {
    "arm64-v8a/libmuse_proot.so": (264137, "e0a481d5672968a193d354f5783fd6b58bf05cb03743c2b4c0ba17fe61298770"),
    "arm64-v8a/libmuse_proot_loader.so": (18136, "1da54355333cca3fb6ee10e3b82a24df24fb230c99241ce83809bf9e240609b5"),
    "arm64-v8a/libtalloc.so": (67545, "a4d7c364aa09ca22d3b06ffe22ba06a239c522d88ee898caa4e0ecd95ef2aa34"),
    "arm64-v8a/libandroid-shmem.so": (14432, "84475798e07c8174dbbfaec70a827fdb02f19ffa69a589380c13e7507fd0e731"),
    "x86_64/libmuse_proot.so": (280513, "9516827ebae5e7735adf5a4e08bd4a8d91ff4bf99842a12d5cc03ebeee081e1b"),
    "x86_64/libmuse_proot_loader.so": (18368, "a836b0569c84b1661333d16bacf6b396ff08fea816a5c936a82e08ddeeca8341"),
    "x86_64/libtalloc.so": (34777, "bbdd3fd6d9d1828ffed02a3f5fabdf56e2d3376e7bc7e8178e5e7cd2b84178d5"),
    "x86_64/libandroid-shmem.so": (14368, "092926060298acd3778e6239033d7aef1280dcb59aebe021a3719612e6a3465f"),
}
JNI_ROOT = Path("app/src/main/jniLibs")


class BootstrapError(ValueError):
    """Report a failed stage without including tool or network output."""


@contextmanager
def stage(name: str):
    try:
        yield
    except BootstrapError:
        raise
    except HTTPError as error:
        status = f": HTTP {error.code}" if type(error.code) is int and 100 <= error.code <= 599 else ""
        raise BootstrapError(name + status) from None
    except (TimeoutError, subprocess.TimeoutExpired):
        raise BootstrapError(name + ": timed out") from None
    except (OSError, ValueError, HTTPException, zipfile.BadZipFile, subprocess.SubprocessError):
        raise BootstrapError(name) from None


def sha256(path: Path) -> str:
    with path.open("rb") as source:
        return hashlib.file_digest(source, "sha256").hexdigest()


def verify_apk_digest(apk: Path) -> None:
    if not apk.is_file() or apk.stat().st_size != APK_SIZE or sha256(apk) != APK_SHA256:
        raise ValueError("Pinned APK size or SHA-256 mismatch")


def acquire_apk(cache: Path) -> Path:
    cache.mkdir(parents=True, exist_ok=True)
    cached = cache / APK_NAME
    if cached.exists():
        with stage("cached APK integrity"):
            verify_apk_digest(cached)
        return cached
    with tempfile.TemporaryDirectory(prefix="runtime-download-", dir=cache) as temporary:
        candidate = Path(temporary) / APK_NAME
        with stage("public APK download"):
            with urlopen(APK_URL, timeout=60) as response, candidate.open("wb") as destination:
                total = 0
                while block := response.read(1024 * 1024):
                    total += len(block)
                    if total > APK_SIZE:
                        raise BootstrapError("public APK download exceeds pinned size")
                    destination.write(block)
        with stage("downloaded APK integrity"):
            verify_apk_digest(candidate)
        os.replace(candidate, cached)
    return cached


def signer_command(explicit: Path | None) -> list[str]:
    candidates = [explicit] if explicit else []
    if explicit is None:
        for variable in ("ANDROID_HOME", "ANDROID_SDK_ROOT"):
            sdk = os.environ.get(variable)
            if sdk:
                tools = Path(sdk) / "build-tools"
                if tools.is_dir():
                    for version in sorted(tools.iterdir(), reverse=True):
                        candidates.extend((version / "lib/apksigner.jar", version / "apksigner"))
        found = shutil.which("apksigner")
        if found:
            candidates.append(Path(found))
    for candidate in candidates:
        if candidate is None or not candidate.is_file():
            continue
        if candidate.suffix.lower() == ".bat":
            candidate = candidate.parent / "lib/apksigner.jar"
            if not candidate.is_file():
                raise FileNotFoundError("apksigner JAR missing beside Windows launcher")
        if candidate.suffix.lower() == ".jar":
            java = shutil.which("java")
            if not java:
                raise FileNotFoundError("JDK java is required for apksigner JAR")
            return [java, "-Duser.language=en", "-Duser.country=US", "-Dfile.encoding=UTF-8", "-jar", str(candidate)]
        return [str(candidate)]
    raise FileNotFoundError("Install Android SDK build-tools or provide --apksigner")


def verify_signature(apk: Path, explicit: Path | None) -> None:
    with stage("apksigner setup"):
        command = signer_command(explicit)
    with stage("apksigner execution"):
        result = subprocess.run(
            [*command, "verify", "--verbose", "--print-certs", str(apk)],
            capture_output=True, encoding="utf-8", errors="replace", timeout=120, check=False,
        )
    fingerprints = re.findall(
        r"Signer #\d+ certificate SHA-256 digest:\s*([0-9a-fA-F]{64})",
        result.stdout + "\n" + result.stderr,
    )
    if result.returncode != 0:
        raise BootstrapError("APK signature verification")
    if len(fingerprints) != 1 or fingerprints[0].lower() != CERT_SHA256:
        raise BootstrapError("APK certificate fingerprint")


def verify_elf(data: bytes, member: str) -> None:
    machine = 183 if member.startswith("arm64-v8a/") else 62
    if len(data) < 20 or data[:6] != b"\x7fELF\x02\x01" or int.from_bytes(data[18:20], "little") != machine:
        raise ValueError(f"Invalid ELF architecture: {member}")


def read_members(apk: Path) -> dict[str, bytes]:
    result = {}
    with zipfile.ZipFile(apk) as archive:
        names = archive.namelist()
        for member, (size, digest) in MEMBERS.items():
            name = "lib/" + member
            if names.count(name) != 1:
                raise ValueError(f"Missing or duplicate APK member: {member}")
            info = archive.getinfo(name)
            mode = info.external_attr >> 16
            if info.file_size != size or stat.S_ISLNK(mode) or info.is_dir():
                raise ValueError(f"Invalid APK member size or type: {member}")
            with archive.open(info) as source:
                data = source.read(size + 1)
            if len(data) != size or hashlib.sha256(data).hexdigest() != digest:
                raise ValueError(f"Pinned APK member hash mismatch: {member}")
            verify_elf(data, member)
            result[member] = data
    return result


def target_path(repo: Path, member: str) -> Path:
    target = repo / JNI_ROOT / member
    for path in (target, *target.parents):
        if path == repo:
            break
        if path.is_symlink() or path.is_junction():
            raise ValueError("Runtime destination must not use symlinks or junctions")
    if not target.resolve().is_relative_to(repo):
        raise ValueError("Runtime destination escapes repository")
    return target


def check_existing(repo: Path, require_all: bool) -> None:
    for member, (size, digest) in MEMBERS.items():
        target = target_path(repo, member)
        if not target.exists() and not require_all:
            continue
        if not target.is_file() or target.stat().st_size != size or sha256(target) != digest:
            raise ValueError(f"Missing or mismatched runtime library: {member}")


def restore(repo: Path, apk: Path, apksigner: Path | None) -> None:
    with stage("APK integrity"):
        verify_apk_digest(apk)
    with stage("APK signature verification"):
        verify_signature(apk, apksigner)
    with stage("APK library validation"):
        data = read_members(apk)
    check_existing(repo, require_all=False)
    # Validate the full set before any write so a later bad member cannot leave partial inputs.
    for member, content in data.items():
        target = target_path(repo, member)
        if target.exists():
            continue
        target.parent.mkdir(parents=True, exist_ok=True)
        # Publish only complete files and preserve any file created by a concurrent run.
        with tempfile.TemporaryDirectory(prefix="runtime-library-", dir=target.parent) as temporary:
            candidate = Path(temporary) / target.name
            candidate.write_bytes(content)
            try:
                os.link(candidate, target)
            except FileExistsError:
                continue  # The final verification checks every concurrently installed file.
    check_existing(repo, require_all=True)


def receipt() -> dict:
    return {
        "schema_version": 1,
        "source": APK_URL,
        "apk_sha256": APK_SHA256,
        "certificate_sha256": CERT_SHA256,
        "libraries": {
            (JNI_ROOT / member).as_posix(): {"size_bytes": size, "sha256": digest}
            for member, (size, digest) in MEMBERS.items()
        },
    }


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--repo", required=True, type=Path)
    parser.add_argument("--apk", type=Path, help="Offline copy of the exact pinned public APK")
    parser.add_argument("--cache-dir", type=Path)
    parser.add_argument("--apksigner", type=Path)
    parser.add_argument("--report", type=Path)
    parser.add_argument("--check", action="store_true", help="Only verify installed library bytes")
    args = parser.parse_args()
    try:
        with stage("Android checkout"):
            repo = args.repo.resolve()
            if not (repo / "app/build.gradle.kts").is_file():
                raise ValueError("--repo must be an Android repository root")
        with stage("runtime library destination"):
            if args.check:
                check_existing(repo, require_all=True)
            else:
                with stage("APK cache"):
                    apk = args.apk.resolve() if args.apk else acquire_apk(args.cache_dir or repo / "build/ci-runtime-cache")
                restore(repo, apk, args.apksigner)
        report = args.report or repo / "build/reports/ci-runtime-bootstrap.json"
        with stage("runtime receipt"):
            report.parent.mkdir(parents=True, exist_ok=True)
            report.write_text(json.dumps(receipt(), indent=2) + "\n", encoding="utf-8")
    except BootstrapError as error:
        print(f"Runtime bootstrap failed: {error}.", file=sys.stderr)
        return 1
    print("Runtime libraries verified: 8 pinned files across arm64-v8a and x86_64")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
