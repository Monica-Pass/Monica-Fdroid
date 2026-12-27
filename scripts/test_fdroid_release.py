"""Exercise branch checks and strict release gates without changing real tags."""
import contextlib
import importlib.util
import io
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
from zipfile import ZipFile

spec = importlib.util.spec_from_file_location("release_check", Path(__file__).with_name("check-fdroid-release.py"))
check = importlib.util.module_from_spec(spec)
spec.loader.exec_module(check)


class ReleaseCheckTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        source = (check.ROOT / check.GRADLE_PATH).read_text(encoding="utf-8")
        self.version = check.literal(check.VERSION_NAME, source, "version")
        self.code = check.literal(check.VERSION_CODE, source, "code")
        self.tag = "v" + self.version
        self.source = source
        (self.root / "app").mkdir()
        codename = self.root / "app/src/main/res/values/strings_version_codename.xml"
        codename.parent.mkdir(parents=True)
        codename.write_text('<resources><string name="version_info_codename">Hanekawa Tsubasa（羽川翼）</string></resources>', encoding="utf-8")
        (self.root / check.GRADLE_PATH).write_text(source, encoding="utf-8")
        self.notes = self.root / "Monica F-Droid发行说明.md"
        self.heading = f"# Monica for Android (F-Droid) {self.version}\n"
        self.notes.write_text("# 未发布\n\nPending changes\n\n" + self.heading, encoding="utf-8")
        changelog = self.root / f"fastlane/metadata/android/en-US/changelogs/{self.code}.txt"
        changelog.parent.mkdir(parents=True)
        changelog.write_text("Published changes", encoding="utf-8")
        self.tags = [self.tag]

    def git(self, *args, **kwargs):
        if args == ("rev-parse", "--is-shallow-repository"):
            return "false"
        if args == ("rev-parse", "HEAD"):
            return "development-commit"
        if args == ("tag", "--list"):
            return "\n".join(self.tags)
        if args[0] == "rev-parse":
            return "published-commit"
        if args[0] == "show":
            return self.source
        raise AssertionError(args)

    def run_check(self, args=(), env=None):
        output = io.StringIO()
        with patch.object(check, "ROOT", self.root), patch.object(check, "git", self.git), \
             patch("sys.argv", ["check"] + list(args)), patch.dict(os.environ, env or {}, clear=True), \
             contextlib.redirect_stdout(output):
            check.main()
        return output.getvalue()

    def test_branch_with_empty_workflow_input_accepts_unreleased_notes(self):
        self.assertIn("already published", self.run_check(env={"EXPECTED_TAG": ""}))

    def test_proposed_tag_rejects_unreleased_notes(self):
        with self.assertRaisesRegex(SystemExit, "Finalize the unreleased"):
            self.run_check(["--tag", self.tag])

    def test_current_status_line_blocks_tag_even_when_heading_is_final(self):
        self.tags = []
        self.notes.write_text(self.heading + "\n状态 / Status: 未发布 / Unreleased\n\n## 中文\n", encoding="utf-8")
        self.assertIn("Metadata checked", self.run_check())
        with self.assertRaisesRegex(SystemExit, "Finalize the unreleased"):
            self.run_check(["--tag", self.tag])

    def test_universal_apk_must_match_metadata_and_include_both_libraries_per_abi(self):
        self.tags = []
        release = self.root / "release"
        release.mkdir()
        apk = release / "monica.apk"
        args = ["--apk-dir", str(release)]
        package = f"package: name='takagi.ru.monica.fdroid' versionCode='{self.code}' versionName='{self.version}'"
        with ZipFile(apk, "w") as archive:
            for abi in ("arm64-v8a", "armeabi-v7a", "x86_64"):
                archive.writestr(f"lib/{abi}/libmonica_rust_jni.so", b"test")
                if abi != "x86_64":
                    archive.writestr(f"lib/{abi}/libmdbx_ffi.so", b"test")
        with patch.object(check.subprocess, "check_output", return_value=package) as badging:
            with self.assertRaisesRegex(SystemExit, "lib/x86_64/libmdbx_ffi.so"):
                self.run_check(args)
            with ZipFile(apk, "a") as archive:
                archive.writestr("lib/x86_64/libmdbx_ffi.so", b"test")
            self.assertIn("Universal APK verified", self.run_check(args))
            badging.return_value = package.replace(self.version, "0.0.0")
            with self.assertRaisesRegex(SystemExit, "versionName"):
                self.run_check(args)
            (release / "split.apk").touch()
            with self.assertRaisesRegex(SystemExit, "exactly one"):
                self.run_check(args)

    def test_tag_event_still_rejects_reusing_a_published_tag(self):
        self.notes.write_text(self.heading, encoding="utf-8")
        with self.assertRaisesRegex(SystemExit, "already identifies another commit"):
            self.run_check(env={"EXPECTED_TAG": "", "GITHUB_REF_TYPE": "tag", "GITHUB_REF_NAME": self.tag})

    def test_fresh_proposed_tag_passes_with_codenamed_final_notes(self):
        self.tags = []
        self.notes.write_text(self.heading.rstrip() + " · Hanekawa Tsubasa（羽川翼）\n", encoding="utf-8")
        self.assertIn("Metadata checked", self.run_check(["--tag", self.tag]))

    def test_branch_still_rejects_mismatched_version_heading(self):
        self.notes.write_text("# A different version\n", encoding="utf-8")
        with self.assertRaisesRegex(SystemExit, "match versionName"):
            self.run_check()

    def test_branch_still_rejects_nonincreasing_version_code(self):
        self.tags = ["v0.0.1"]
        with self.assertRaisesRegex(SystemExit, "must exceed"):
            self.run_check()


if __name__ == "__main__":
    unittest.main()
