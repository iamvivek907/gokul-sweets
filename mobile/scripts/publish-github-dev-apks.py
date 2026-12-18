#!/usr/bin/env python3
"""Publish a complete, signed DEV release to the public repository, never replacing a published APK."""
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys

REPO = "iamvivek907/gokul-sweets"
TAG = re.compile(r"^gokul-android-dev-([1-9][0-9]*)-([a-f0-9]{40})$")
HEX = re.compile(r"^[a-f0-9]{64}$")
ROLES = ("staff", "rider")


def run(*args):
    return subprocess.check_output(args, text=True).strip()


def names(role):
    return f"app-{role}-dev.apk"


def inspect_apks(directory, tools, commit):
    """Read both real APKs and verify their identities, version and single signing certificate."""
    apps = {}
    versions = set()
    signers = set()
    for role in ROLES:
        apk = directory / names(role)
        badging = run(str(tools / "aapt"), "dump", "badging", str(apk))
        match = re.search(r"name='([^']+)' versionCode='(\d+)' versionName='([^']+)'", badging)
        if not match or match[1] != f"in.gokulsweets.{role}.dev":
            raise ValueError("Unexpected APK package")
        version = int(match[2])
        if not 1 <= version <= 2_100_000_000:
            raise ValueError("Invalid Android versionCode")
        verified = run(str(tools / "apksigner"), "verify", "--print-certs", str(apk))
        certs = re.findall(r"Signer #\d+ certificate SHA-256 digest:\s*([a-fA-F0-9]{64})", verified)
        if len(certs) != 1:
            raise ValueError("Exactly one verified signing certificate is required")
        signers.add(certs[0].lower())
        versions.add((version, match[3]))
        with apk.open("rb") as stream:
            sha256 = hashlib.file_digest(stream, "sha256").hexdigest()
        apps[role] = {"sha256": sha256, "bytes": apk.stat().st_size}
    if len(versions) != 1 or len(signers) != 1:
        raise ValueError("Both apps must share a build number, version and release signing certificate")
    build, version = versions.pop()
    if not re.fullmatch(r"[0-9A-Za-z.-]{1,32}", version):
        raise ValueError("Invalid version label")
    return {"build": build, "version": version, "commit": commit, "signerSha256": signers.pop(), "apps": apps}


def read_release_identity(release):
    """Validate the retained release history independently of downloadable APK availability."""
    tag = TAG.fullmatch(release.get("tag_name", ""))
    if not tag or not release.get("prerelease"):
        raise ValueError("Invalid Android release tag")
    metadata = json.loads(release.get("body") or "")
    if (not isinstance(metadata, dict)
            or type(metadata.get("build")) is not int
            or metadata["build"] != int(tag[1])
            or not 1 <= metadata["build"] <= 2_100_000_000
            or metadata.get("commit") != tag[2]
            or not isinstance(metadata.get("signerSha256"), str)
            or not HEX.fullmatch(metadata["signerSha256"])):
        raise ValueError("Android release metadata does not match its tag")
    # Even withdrawn builds retain their original validated signer and version history.
    return metadata


def read_release(release):
    """Verify both uploaded assets before publishing or confirming the same published release."""
    metadata = read_release_identity(release)
    assets = release.get("assets", [])
    for role in ROLES:
        candidates = [a for a in assets if a.get("name") == names(role)]
        expected = metadata["apps"][role]
        if len(candidates) != 1 or not HEX.fullmatch(expected.get("sha256", "")):
            raise ValueError("Missing or ambiguous APK asset")
        asset = candidates[0]
        if asset.get("state") != "uploaded" or asset.get("size") != expected.get("bytes") or asset.get("digest") != "sha256:" + expected["sha256"]:
            raise ValueError("Uploaded APK failed integrity verification")
    return metadata


def plan(releases, current):
    """Check the monotonic release number and signing certificate before any publication."""
    tag = f"gokul-android-dev-{current['build']}-{current['commit']}"
    matching = [r for r in releases if TAG.fullmatch(r.get("tag_name", ""))]
    released = [r for r in matching if not r.get("draft")]
    drafts = [r for r in matching if r.get("draft") and r.get("tag_name") == tag]
    for r in released:
        old = read_release_identity(r)
        if old["signerSha256"] != current["signerSha256"]:
            raise ValueError("Signing key changed: restore the original DEV keystore before publishing")
        if old["build"] > current["build"] or old["build"] == current["build"] and old["commit"] != current["commit"]:
            raise ValueError("Refusing a downgrade or a different commit with the same versionCode")
    published = [r for r in released if r["tag_name"] == tag]
    if published:
        if len(published) != 1:
            raise ValueError("Ambiguous published Android release")
        # A retry must never pretend that a withdrawn or incomplete same-build release
        # is still downloadable. A new workflow run can publish a higher build instead.
        read_release(published[0])
        return "published", tag
    if drafts:
        if len(drafts) != 1 or json.loads(drafts[0]["body"]) != current:
            raise ValueError("A conflicting draft exists; inspect or remove only that unpublished draft")
        return "draft", tag
    return "new", tag


def releases():
    # Paginate to check all earlier DEV releases, not just the newest page.
    return [item for page in json.loads(run("gh", "api", "--paginate", "--slurp", f"repos/{REPO}/releases?per_page=100")) for item in page]


def release_by_id(release_id, tag, *args):
    """Read or update the known release without re-discovering a draft in the paginated list."""
    if type(release_id) is not int or release_id <= 0:
        raise ValueError(f"GitHub did not return a release ID for {tag}")
    release = json.loads(run("gh", "api", f"repos/{REPO}/releases/{release_id}", *args))
    if release.get("id") != release_id or release.get("tag_name") != tag:
        raise ValueError(f"GitHub returned an unexpected release for {tag}")
    return release


def create_draft(tag, current):
    """Use the release ID returned by GitHub to continue even if the listing lags."""
    return json.loads(run(
        "gh", "api", f"repos/{REPO}/releases", "--method", "POST",
        "-f", f"tag_name={tag}", "-f", f"target_commitish={current['commit']}",
        "-f", f"name=Gokul DEV Android · {current['version']} · build {current['build']}",
        "-f", f"body={json.dumps(current, indent=2)}",
        "-F", "draft=true", "-F", "prerelease=true", "-f", "make_latest=false",
    ))


def main():
    verify_only = "--verify-only" in sys.argv[2:]
    if not verify_only and (os.environ.get("GITHUB_REPOSITORY") != REPO
                            or os.environ.get("GITHUB_REF") != "refs/heads/dev"
                            or os.environ.get("GITHUB_EVENT_NAME") == "pull_request"):
        raise ValueError("Publishing is restricted to the Gokul DEV branch")
    commit = os.environ["GITHUB_SHA"]
    if not re.fullmatch(r"[a-f0-9]{40}", commit):
        raise ValueError("Invalid source commit")
    directory = Path(sys.argv[1])
    tools = Path(os.environ["ANDROID_HOME"]) / "build-tools/35.0.0"
    current = inspect_apks(directory, tools, commit)
    if verify_only:
        print(f"Verified both signed APK packages, shared certificate and versionCode {current['build']}.")
        return
    history = releases()
    action, tag = plan(history, current)
    if action == "published":
        print(f"{tag} already published and verified; no assets overwritten.")
        return
    if action == "new":
        draft = create_draft(tag, current)
    else:
        draft = next(r for r in history if r.get("draft") and r["tag_name"] == tag)
    release_id = draft.get("id")
    draft = release_by_id(release_id, tag)
    # Retry only missing assets. Never delete or clobber an existing asset (even a draft).
    if not draft.get("draft") or not draft.get("prerelease") or json.loads(draft.get("body") or "") != current:
        raise ValueError(f"GitHub release {tag} is not the expected unpublished draft")
    for role in ROLES:
        assets = [a for a in draft.get("assets", []) if a.get("name") == names(role)]
        if not assets:
            run("gh", "api", f"https://uploads.github.com/repos/{REPO}/releases/{release_id}/assets?name={names(role)}",
                "--method", "POST", "-H", "Content-Type: application/octet-stream",
                "--input", str(directory / names(role)))
            continue
        expected = current["apps"][role]
        if len(assets) != 1 or assets[0].get("state") != "uploaded" or assets[0].get("size") != expected["bytes"] or assets[0].get("digest") != "sha256:" + expected["sha256"]:
            raise ValueError("A conflicting draft asset exists; inspect the unpublished release")
    draft = release_by_id(release_id, tag)
    if not draft.get("draft") or read_release(draft) != current:
        raise ValueError("Unexpected release state or incomplete upload")
    published = release_by_id(release_id, tag, "--method", "PATCH",
                              "-F", "draft=false", "-F", "prerelease=true", "-f", "make_latest=false")
    if published.get("draft") or read_release(published) != current:
        raise ValueError("Release was not verified as publicly published")
    print(f"Published both signed APKs: https://github.com/{REPO}/releases/tag/{tag}")


if __name__ == "__main__":
    try:
        main()
    except (ValueError, KeyError, StopIteration, subprocess.CalledProcessError) as error:
        detail = str(error) or "GitHub did not return the expected release."
        raise SystemExit(f"Android DEV publication failed: {detail}") from error
