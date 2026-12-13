#!/usr/bin/env python3
"""Fail closed before release work can receive signing credentials."""

from __future__ import annotations

import argparse
import json
import os
import re
import subprocess
import sys
import urllib.error
import urllib.request
from dataclasses import dataclass
from pathlib import Path

from check_release_body_bilingual import check as check_body
from resolve_release_version import resolve

REPOSITORY = "Zer0Qing/Mulin"
ENVIRONMENT = "release-signing"
MAINTAINER = "zer0qing"
TAG = re.compile(r"v(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)", re.ASCII)
SHA = re.compile(r"[0-9a-f]{40}", re.ASCII)
ID = re.compile(r"[1-9][0-9]*")


@dataclass(frozen=True)
class Candidate:
    tag: str
    commit: str
    tag_object: str
    version_code: int


def require(condition: bool, message: str) -> None:
    if not condition:
        raise ValueError(message)


class RefuseRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        raise urllib.error.HTTPError(req.full_url, code, "unexpected redirect", headers, fp)


def api(method: str, path: str, data: dict | None = None) -> object:
    payload = json.dumps(data).encode() if data is not None else None
    request = urllib.request.Request(
        "https://api.github.com" + path, data=payload, method=method,
        headers={"Authorization": "Bearer " + os.environ["GH_TOKEN"],
                 "Accept": "application/vnd.github+json", "X-GitHub-Api-Version": "2022-11-28",
                 "Content-Type": "application/json"},
    )
    try:
        with urllib.request.build_opener(RefuseRedirect()).open(request, timeout=30) as response:
            raw = response.read()
            return json.loads(raw) if raw else None
    except urllib.error.HTTPError as error:
        raise RuntimeError(f"GitHub API refused release operation: HTTP {error.code}") from None


def git(*args: str) -> str:
    return subprocess.check_output(["git", *args], text=True, encoding="utf-8").strip()


def validate_event(env: dict[str, str], event: dict) -> tuple[str, str]:
    require(env.get("GITHUB_REPOSITORY") == REPOSITORY, "unexpected repository")
    require(env.get("RELEASE_SIGNING_ENABLED") == "true", "signing is disabled")
    require(env.get("GITHUB_EVENT_NAME") == "workflow_dispatch" and env.get("GITHUB_REF") == "refs/heads/main",
            "release must be manually requested from main")
    require(env.get("GITHUB_REF_PROTECTED") == "true", "main must be protected")
    for field in ("GITHUB_ACTOR", "GITHUB_TRIGGERING_ACTOR"):
        require(env.get(field, "").lower() == MAINTAINER, "only the maintainer may request release")
    require(env.get("GITHUB_RUN_ATTEMPT") == "1" and ID.fullmatch(env.get("GITHUB_RUN_ID", "")) is not None,
            "a new dispatch and approval are required for each attempt")
    commit = env.get("GITHUB_SHA", "")
    require(SHA.fullmatch(commit) is not None, "full immutable commit required")
    require(isinstance(event, dict) and isinstance(event.get("inputs"), dict), "missing release inputs")
    inputs = event["inputs"]
    tag = inputs.get("tag", "")
    require(inputs.get("commit") == commit, "manual commit must equal the workflow and tested SHA")
    require(inputs.get("confirmation") == "CREATE SIGNED DRAFT", "explicit signed draft confirmation required")
    require(isinstance(tag, str) and len(tag) <= 64 and TAG.fullmatch(tag) is not None, "invalid stable version tag")
    require(env.get("GITHUB_WORKFLOW_REF") == f"{REPOSITORY}/.github/workflows/release.yml@refs/heads/main",
            "unexpected workflow source")
    require(env.get("GITHUB_WORKFLOW_SHA") == commit, "workflow source must equal the candidate SHA")
    return tag, commit


def validate_environment(environment: dict, rules: list[dict]) -> int:
    require(environment.get("name") == ENVIRONMENT, "unexpected signing environment")
    environment_id = environment.get("id")
    require(type(environment_id) is int and environment_id > 0, "missing signing environment identity")
    require(environment.get("can_admins_bypass") is not True, "environment admin bypass is enabled")
    reviewers = [rule for rule in environment.get("protection_rules", []) if rule.get("type") == "required_reviewers"]
    require(len(reviewers) == 1, "required environment approval is missing")
    people = reviewers[0].get("reviewers", [])
    require(len(people) == 1 and people[0].get("type") == "User" and
            people[0].get("reviewer", {}).get("login", "").lower() == MAINTAINER,
            "environment approval must be restricted to the maintainer")
    require(reviewers[0].get("prevent_self_review") is False, "the sole maintainer must be eligible to approve")
    policy = environment.get("deployment_branch_policy") or {}
    require(policy.get("custom_branch_policies") is True and policy.get("protected_branches") is False,
            "explicit main-only deployment policy required")
    require(len(rules) == 1 and rules[0].get("type") == "branch" and rules[0].get("name") == "main",
            "signing environment must admit only the main branch")
    return environment_id


def check_protection() -> int:
    base = f"/repos/{REPOSITORY}/environments/{ENVIRONMENT}"
    environment = api("GET", base)
    policies = api("GET", base + "/deployment-branch-policies?per_page=100")
    require(isinstance(environment, dict) and isinstance(policies, dict), "unreadable environment protection")
    rules = policies.get("branch_policies", [])
    require(policies.get("total_count") == len(rules), "incomplete environment policy response")
    return validate_environment(environment, rules)


def check_source(tag: str, commit: str, expected_tag_object: str | None = None) -> str:
    require(TAG.fullmatch(tag) is not None and SHA.fullmatch(commit) is not None, "invalid source coordinates")
    require(git("rev-parse", "HEAD") == commit, "checkout SHA mismatch")
    branch = api("GET", f"/repos/{REPOSITORY}/branches/main")
    require(isinstance(branch, dict) and branch.get("protected") is True and
            branch.get("commit", {}).get("sha") == commit, "candidate must be current protected main HEAD")
    tag_ref = f"refs/tags/{tag}"
    remote = git("ls-remote", f"https://github.com/{REPOSITORY}.git", "refs/heads/main", tag_ref, tag_ref + "^{}")
    refs = dict(line.split("\t", 1)[::-1] for line in remote.splitlines())
    tag_object = refs.get(tag_ref, "")
    require(refs.get("refs/heads/main") == commit and SHA.fullmatch(tag_object) is not None and
            refs.get(tag_ref + "^{}", tag_object) == commit, "main or remote tag moved, or tag is missing")
    require(expected_tag_object is None or expected_tag_object == tag_object, "remote tag object changed")
    return tag_object


def check_gate(env: dict[str, str], commit: str) -> None:
    require(env.get("GATE_RESULT") == "success" and env.get("GATE_PASSED") == "true" and
            env.get("GATE_SHA") == commit, "same-SHA full gates and offline instrumentation must succeed")
    require(SHA.fullmatch(env.get("PREFLIGHT_TAG_OBJECT", "")) is not None, "preflight tag identity is missing")


def check_approval(reviews: object, environment_id: int, tag: str, commit: str) -> None:
    require(isinstance(reviews, list) and all(isinstance(review, dict) for review in reviews),
            "invalid environment approval history")
    matching = [review for review in reviews if any(
        entry.get("id") == environment_id and entry.get("name") == ENVIRONMENT for entry in review.get("environments", [])
    )]
    require(len(matching) == 1 and matching[0].get("state") == "approved" and
            matching[0].get("user", {}).get("login", "").lower() == MAINTAINER and
            matching[0].get("comment") == f"SIGN {tag} {commit}",
            "maintainer environment approval must explicitly name the tag and commit")


def preflight(with_gate: bool) -> Candidate:
    event = json.loads(Path(os.environ["GITHUB_EVENT_PATH"]).read_text(encoding="utf-8"))
    tag, commit = validate_event(dict(os.environ), event)
    if with_gate:
        check_gate(dict(os.environ), commit)
    tag_object = check_source(tag, commit, os.environ["PREFLIGHT_TAG_OBJECT"] if with_gate else None)
    environment_id = check_protection()
    if with_gate:
        reviews = api("GET", f"/repos/{REPOSITORY}/actions/runs/{os.environ['GITHUB_RUN_ID']}/approvals")
        check_approval(reviews, environment_id, tag, commit)
    version, code = resolve(tag, Path("app/build.gradle.kts"))
    notes = Path("releases") / tag / "release_body.md"
    require(notes.is_file() and not notes.is_symlink() and not check_body(notes),
            "release_body must contain reviewed bilingual notes")
    headings = {f"# {name} {tag} (English)" for name in ("Mulin", "Muse")}
    require(not headings.isdisjoint(notes.read_text(encoding="utf-8").splitlines()),
            "release_body English heading must match the tag")
    require(f"v{version}" == tag and 0 < code <= 2_100_000_000, "invalid Android release version")
    return Candidate(tag, commit, tag_object, code)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--gate", action="store_true")
    args = parser.parse_args()
    try:
        candidate = preflight(args.gate)
        output = os.environ.get("GITHUB_OUTPUT")
        if output:
            with Path(output).open("a", encoding="utf-8") as stream:
                stream.write(f"tag-object={candidate.tag_object}\n")
        print("Release source, version and protected environment verified.")
    except (OSError, ValueError, RuntimeError, subprocess.CalledProcessError) as error:
        print(f"Release blocked: {error}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
