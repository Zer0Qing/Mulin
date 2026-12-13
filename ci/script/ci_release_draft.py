#!/usr/bin/env python3
"""Create and verify a new release draft without replacing prior releases or assets."""

from __future__ import annotations

import argparse
import json
import os
import signal
import struct
import subprocess
import sys
import urllib.error
import urllib.parse
import urllib.request
import zipfile
from pathlib import Path

from ci_release_guard import Candidate, REPOSITORY, RefuseRedirect, api, check_source, preflight, require
from ci_release_package import verify_archive
from generate_release_manifest import sha256_of

RELEASES = f"/repos/{REPOSITORY}/releases"


def upload(release_id: int, path: Path) -> None:
    url = f"https://uploads.github.com/repos/{REPOSITORY}/releases/{release_id}/assets?"
    url += urllib.parse.urlencode({"name": path.name})
    headers = {
        "Authorization": "Bearer " + os.environ["GH_TOKEN"], "Content-Type": "application/octet-stream",
        "Accept": "application/vnd.github+json", "X-GitHub-Api-Version": "2022-11-28",
        "Content-Length": str(path.stat().st_size),
    }
    try:
        with path.open("rb") as stream:
            request = urllib.request.Request(url, data=stream, method="POST", headers=headers)
            with urllib.request.build_opener(RefuseRedirect()).open(request, timeout=180) as response:
                asset = json.load(response)
    except urllib.error.HTTPError as error:
        raise RuntimeError(f"asset upload refused: HTTP {error.code}") from None
    require(isinstance(asset, dict) and asset.get("name") == path.name and asset.get("size") == path.stat().st_size and
            asset.get("state") == "uploaded" and asset.get("digest") == "sha256:" + sha256_of(path),
            "remote uploaded asset digest mismatch")


def matching_draft(release: object, release_id: int, candidate: Candidate, body: str, title: str) -> bool:
    return (isinstance(release, dict) and release.get("id") == release_id and release.get("draft") is True and
            release.get("prerelease") is False and "published_at" in release and release["published_at"] is None and
            release.get("tag_name") == candidate.tag and release.get("target_commitish") == candidate.commit and
            release.get("name") == title and release.get("body") == body)


def validate_remote(release: dict, files: list[Path]) -> None:
    assets = release.get("assets", [])
    require(len(assets) == len(files) and {asset.get("name") for asset in assets} == {path.name for path in files},
            "remote draft asset set incomplete")
    by_name = {asset["name"]: asset for asset in assets}
    for path in files:
        asset = by_name[path.name]
        require(asset.get("size") == path.stat().st_size and asset.get("state") == "uploaded" and
                asset.get("digest") == "sha256:" + sha256_of(path), "remote draft asset integrity mismatch")


def releases_for_tag(tag: str) -> list[dict]:
    # The tag lookup covers published releases. The authenticated list also exposes drafts.
    matches = []
    for page in range(1, 101):
        releases = api("GET", f"{RELEASES}?per_page=100&page={page}")
        require(isinstance(releases, list) and all(isinstance(release, dict) for release in releases),
                "could not confirm existing drafts")
        matches.extend(release for release in releases if release.get("tag_name") == tag)
        if len(releases) < 100:
            return matches
    raise ValueError("could not exhaust release listings")


def create_draft(directory: Path, candidate: Candidate) -> None:
    tag, commit = candidate.tag, candidate.commit
    files = verify_archive(directory, candidate)
    body = (directory / "release_body.md").read_text(encoding="utf-8")
    title = f"Muse {tag}"
    staging_title = f"[INCOMPLETE — DO NOT PUBLISH] {title}"
    require(not releases_for_tag(tag), "a release already exists for this tag; overwrite refused")
    check_source(tag, commit, candidate.tag_object)
    try:
        created = api("POST", RELEASES, {"tag_name": tag, "target_commitish": commit, "name": staging_title,
                                         "body": body, "draft": True, "prerelease": False,
                                         "make_latest": "false", "generate_release_notes": False})
        require(isinstance(created, dict) and type(created.get("id")) is int and created["id"] > 0,
                "draft creation response invalid")
    except (OSError, ValueError, RuntimeError) as error:
        raise RuntimeError("draft creation could not be confirmed; inspect existing drafts before redispatch") from error
    release_id = created["id"]
    endpoint = f"{RELEASES}/{release_id}"
    attempted = set()
    try:
        require(matching_draft(created, release_id, candidate, body, staging_title) and created.get("assets") == [],
                "new release is not the expected empty draft")
        for path in files:
            attempted.add(path.name)
            upload(release_id, path)
        remote = api("GET", endpoint)
        require(matching_draft(remote, release_id, candidate, body, staging_title), "remote draft fields differ from the request")
        validate_remote(remote, files)
        require([release.get("id") for release in releases_for_tag(tag)] == [release_id], "competing release detected")
        check_source(tag, commit, candidate.tag_object)
        completed = api("PATCH", endpoint, {"name": title, "draft": True})
        require(matching_draft(completed, release_id, candidate, body, title), "finished release was not confirmed as a draft")
        validate_remote(completed, files)
    except BaseException:
        # Roll back only the new draft while its identity and content still agree with this run.
        try:
            remote = api("GET", endpoint)
            require(matching_draft(remote, release_id, candidate, body, staging_title) and isinstance(remote.get("assets"), list) and
                    all(asset.get("name") in attempted for asset in remote["assets"]), "new draft changed externally")
            api("DELETE", endpoint)
        except (OSError, ValueError, RuntimeError) as error:
            raise RuntimeError(f"rollback of draft {release_id} could not be confirmed; inspect it before redispatch") from error
        raise
    print(f"Complete draft {tag} created and verified; public publication requires separate confirmation.")


def terminate(_signum: int, _frame: object) -> None:
    raise InterruptedError("draft creation cancelled")


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--directory", type=Path, default=Path("build/ci-release"))
    args = parser.parse_args()
    signal.signal(signal.SIGTERM, terminate)
    try:
        candidate = preflight(True)
        create_draft(args.directory, candidate)
    except KeyboardInterrupt:
        print("Release draft cancelled.", file=sys.stderr)
        return 1
    except (OSError, ValueError, RuntimeError, subprocess.CalledProcessError, zipfile.BadZipFile, struct.error) as error:
        print(f"Release draft blocked: {error}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
