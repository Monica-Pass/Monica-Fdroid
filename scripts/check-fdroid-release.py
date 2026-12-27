#!/usr/bin/env python3
"""Validate F-Droid release metadata and optionally the assembled universal APK."""

import argparse
import os
from pathlib import Path
import re
import subprocess
import xml.etree.ElementTree as ET
from zipfile import ZipFile


ROOT = Path(__file__).resolve().parents[1]
GRADLE_PATH = "app/build.gradle"
VERSION_NAME = r"^\s*versionName\s+[\"']([0-9]+\.[0-9]+\.[0-9]+)[\"']\s*$"
VERSION_CODE = r"^\s*versionCode\s+([0-9]+)\s*$"


def fail(message):
    raise SystemExit(f"F-Droid release check failed: {message}")


def git(*args, allow_missing=False):
    result = subprocess.run(
        ["git", *args], cwd=ROOT, text=True, encoding="utf-8", capture_output=True
    )
    if result.returncode:
        if allow_missing:
            return None
        fail(result.stderr.strip())
    return result.stdout.strip()


def literal(pattern, source, label):
    matches = re.findall(pattern, source, re.MULTILINE)
    if len(matches) != 1:
        fail(f"{label} must appear exactly once as a static literal in {GRADLE_PATH}.")
    return matches[0]


def verify_apk(directory, app_id, version, code):
    apks = list(directory.glob("*.apk"))
    if len(apks) != 1:
        fail(f"Expected exactly one universal APK in {directory}, found {len(apks)}.")
    apk = apks[0]
    badging = subprocess.check_output(["aapt2", "dump", "badging", apk], encoding="utf-8")
    package = next((line for line in badging.splitlines() if line.startswith("package:")), "")
    fields = dict(re.findall(r"(\w+)='([^']*)'", package))
    for key, expected in {"name": app_id, "versionName": version, "versionCode": str(code)}.items():
        if fields.get(key) != expected:
            fail(f"APK {key} must be {expected}, found {fields.get(key)!r}.")

    with ZipFile(apk) as archive:
        libraries = {entry.filename for entry in archive.infolist()
                     if entry.filename.startswith("lib/") and entry.filename.endswith(".so") and entry.file_size}
        abis = {name.split("/")[1] for name in libraries}
        if abis != {"arm64-v8a", "armeabi-v7a", "x86_64"}:
            fail(f"Unexpected universal APK architectures: {sorted(abis)}.")
        for abi in abis:
            for library in ("libmonica_rust_jni.so", "libmdbx_ffi.so"):
                path = f"lib/{abi}/{library}"
                if path not in libraries:
                    fail(f"Missing or empty {path} in {apk.name}.")
        damaged = archive.testzip()
        if damaged:
            fail(f"Corrupt APK entry: {damaged}.")
    return f"Universal APK verified: `{apk.name}` ({', '.join(sorted(abis))})."


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--tag", help="Validate this proposed tag without creating it.")
    parser.add_argument("--apk-dir", type=Path, help="Verify release output using aapt2 on PATH.")
    args = parser.parse_args()
    source = (ROOT / GRADLE_PATH).read_text(encoding="utf-8")
    version = literal(VERSION_NAME, source, "versionName")
    code = int(literal(VERSION_CODE, source, "versionCode"))
    app_id = literal(r"^\s*applicationId\s+[\"']([^\"']+)[\"']\s*$", source, "applicationId")
    if app_id != "takagi.ru.monica.fdroid" or not 0 < code <= 2100000000:
        fail("Expected the F-Droid application ID and a valid positive Android versionCode.")

    expected_tag = f"v{version}"
    requested_tag = args.tag or os.environ.get("EXPECTED_TAG")
    if os.environ.get("GITHUB_REF_TYPE") == "tag":
        actual_tag = os.environ["GITHUB_REF_NAME"]
        if requested_tag and requested_tag != actual_tag:
            fail("The requested tag differs from the tag that triggered this workflow.")
        requested_tag = actual_tag
    if requested_tag and requested_tag != expected_tag:
        fail(f"Use {expected_tag}; the source declares versionName {version}.")

    for field, value in {
        "BASE_VERSION_NAME": version,
        "FULL_VERSION_NAME": version,
        "BUILD_DETAIL_TAG": str(code),
    }.items():
        pattern = rf"^\s*buildConfigField\s+'String',\s*'{field}',\s*'\"([^\"]+)\"'\s*$"
        if literal(pattern, source, field) != value:
            fail(f"{field} must match {value}.")
    filename_version = literal(
        r"^\s*def versionNameTag = sanitizeTag\('([^']+)', '0\.0\.0'\)\s*$",
        source, "APK filename version",
    )
    if filename_version != version:
        fail("The APK filename version must match versionName.")

    release_check = bool(requested_tag)
    notes_path = ROOT / "Monica F-Droid发行说明.md"
    notes = notes_path.read_text(encoding="utf-8") if notes_path.is_file() else ""
    version_heading = f"# Monica for Android (F-Droid) {version}"
    codename_path = ROOT / "app/src/main/res/values/strings_version_codename.xml"
    codename = ""
    if codename_path.is_file():
        node = ET.parse(codename_path).find("string[@name='version_info_codename']")
        if node is not None:
            codename = (node.text or "").strip()
    headings = (version_heading, f"{version_heading} · {codename}")
    if not any(heading in notes.splitlines() for heading in headings):
        fail("Update the root F-Droid release notes to match versionName.")
    finalized = notes.startswith(tuple(heading + "\n" for heading in headings)) and not re.search(
        r"未发布|\bunreleased\b", notes.split("\n## ", 1)[0], re.IGNORECASE
    )
    if release_check and not finalized:
        fail("Finalize the unreleased notes under the new version heading before tagging.")

    changelog_root = ROOT / "fastlane/metadata/android"
    changelogs = list(changelog_root.glob(f"*/changelogs/{code}.txt"))
    if changelog_root / f"en-US/changelogs/{code}.txt" not in changelogs:
        fail(f"Add the English F-Droid summary to en-US/changelogs/{code}.txt.")
    for path in changelogs:
        body = path.read_text(encoding="utf-8")
        if not body.strip() or len(body) > 500:
            fail(f"{path.relative_to(ROOT)} must contain 1–500 characters.")

    if git("rev-parse", "--is-shallow-repository") != "false":
        fail("Fetch full history and tags before checking release version ordering.")
    current_commit = git("rev-parse", "HEAD")
    published_version = False
    for tag in git("tag", "--list").splitlines():
        if tag == expected_tag:
            if git("rev-parse", f"refs/tags/{tag}^{{commit}}") != current_commit:
                if release_check:
                    fail(f"{tag} already identifies another commit; prepare a new version instead.")
                published_version = True
                tagged_source = git("show", f"refs/tags/{tag}:{GRADLE_PATH}")
                if int(literal(VERSION_CODE, tagged_source, "published versionCode")) != code:
                    fail("A new versionCode also requires a new versionName.")
            continue
        tagged_source = git("show", f"refs/tags/{tag}:{GRADLE_PATH}", allow_missing=True)
        if not tagged_source:
            continue
        tagged_codes = re.findall(VERSION_CODE, tagged_source, re.MULTILINE)
        if tagged_codes and code <= max(map(int, tagged_codes)):
            fail(f"versionCode {code} must exceed the code in the existing tag {tag}.")

    status = (
        f"Development metadata checked: `{expected_tag}` is already published; "
        "prepare a new version and finalize release notes before the next tag."
        if published_version else f"Metadata checked: `{expected_tag}` / `{app_id}`, versionCode `{code}`."
    )
    if args.apk_dir:
        status = verify_apk(args.apk_dir, app_id, version, code)
    elif os.environ.get("GITHUB_OUTPUT"):
        with open(os.environ["GITHUB_OUTPUT"], "a", encoding="utf-8") as output:
            output.write(f"finalized={str(finalized).lower()}\n")
    summary = status + "\n"
    print(summary)
    if os.environ.get("GITHUB_STEP_SUMMARY"):
        with open(os.environ["GITHUB_STEP_SUMMARY"], "a", encoding="utf-8") as output:
            output.write(summary)


if __name__ == "__main__":
    main()
