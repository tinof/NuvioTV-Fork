import os
import re
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).parents[2]
SCRIPT = ROOT / "scripts" / "shield_build_current.sh"
CONTRACT = ROOT / ".claude" / "workflow.md"
APK = "a" * 64
OTHER_APK = "b" * 64


class ShieldBuildCurrentTest(unittest.TestCase):
    """A throwaway repository with one built commit, and a build log fixture that names it."""

    def setUp(self):
        self.repo = Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.repo)
        self.env = {
            **os.environ,
            "GIT_CONFIG_GLOBAL": os.devnull,
            "GIT_CONFIG_NOSYSTEM": "1",
            **{f"GIT_{who}_{what}": "t@example.invalid" for who in ("AUTHOR", "COMMITTER") for what in ("NAME", "EMAIL")},
        }
        self.git("init", "-q")
        self.write(".gitignore", "/.local/\n")
        self.built = self.commit("app/src/main/java/Player.kt", "fun play() = 1\n")
        self.log_row(self.built)

    def git(self, *args):
        return subprocess.run(
            ["git", *args], cwd=self.repo, env=self.env, check=True, capture_output=True, text=True
        ).stdout.strip()

    def write(self, path, text):
        target = self.repo / path
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text(text)

    def commit(self, path, text):
        self.write(path, text)
        self.git("add", "-A")
        self.git("commit", "-q", "-m", path)
        return self.git("rev-parse", "HEAD")

    def log_row(self, commit, apk=APK):
        log = self.repo / ".local" / "shield-builds.tsv"
        log.parent.mkdir(exist_ok=True)
        with log.open("a") as handle:
            handle.write(f"2026-12-22T10:00:00Z\t{commit}\tcom.nuvio.tv.test.shield\t{apk}\tc22ec9\n")

    def run_script(self, *args):
        return subprocess.run([SCRIPT, *args], cwd=self.repo, env=self.env, capture_output=True, text=True)

    def assert_current(self, detail, *args):
        result = self.run_script(*(args or (APK,)))
        self.assertEqual((0, detail), (result.returncode, result.stdout.strip()), result.stderr)

    def assert_new_build_needed(self, *args):
        result = self.run_script(*(args or (APK,)))
        self.assertEqual((1, "new build needed"), (result.returncode, result.stdout.strip()), result.stderr)

    def docs_only(self):
        return f"installed APK is a build of {self.built[:9]}; only docs changed since"

    def test_a_build_of_head_is_current(self):
        self.assert_current("installed APK is a build of HEAD")

    def test_docs_commits_after_the_build_keep_it_current(self):
        self.commit("ROADMAP.md", "closed\n")
        self.commit("docs/readme/banner.svg", "<svg/>\n")
        self.commit("native/rpu_builder/README.md", "how to build\n")
        self.commit("docs/größe.txt", "a path git quotes by default\n")
        self.assert_current(self.docs_only())

    def test_a_docs_path_that_git_always_quotes_is_still_docs(self):
        self.commit('docs/a"b\\c.txt', "note\n")
        self.assert_current(self.docs_only())

    def test_one_code_commit_after_the_build_needs_a_new_one(self):
        self.commit("ROADMAP.md", "closed\n")
        self.commit("app/src/main/java/Player.kt", "fun play() = 2\n")
        self.commit("ROADMAP.md", "closed again\n")
        self.assert_new_build_needed()

    def test_markdown_inside_the_apk_counts_as_code(self):
        self.commit("app/src/main/assets/licenses/NOTICE.md", "licence\n")
        self.assert_new_build_needed()

    def test_markdown_in_an_extra_asset_folder_of_the_app_counts_as_code(self):
        gradle = (ROOT / "app" / "build.gradle.kts").read_text()
        folders = re.findall(r'assets\.srcDirs?\((?:rootProject\.file\()?"([^"]+)"', gradle)
        self.assertIn("native/usenet/licenses", folders)
        self.assertEqual(len(re.findall(r"assets\.srcDir", gradle)), len(folders), "an asset folder this test cannot read")
        for folder in folders:
            with self.subTest(folder):
                self.commit(f"{folder}/NOTICE.md", "licence\n")
                (self.repo / ".local" / "shield-builds.tsv").unlink()
                self.log_row(self.git("rev-parse", "HEAD~1"))
                self.assert_new_build_needed()

    def test_a_source_file_moved_into_docs_counts_as_code(self):
        (self.repo / "docs").mkdir()
        self.git("mv", "app/src/main/java/Player.kt", "docs/Player.kt")
        self.git("commit", "-q", "-m", "move")
        self.assert_new_build_needed()

    def test_a_rebased_build_commit_is_compared_by_its_tree(self):
        self.git("commit", "-q", "--amend", "-m", "the same tree, a new SHA")
        self.assertNotEqual(self.built, self.git("rev-parse", "HEAD"))
        self.assert_current(self.docs_only())

    def test_a_dirty_tree_or_an_unknown_commit_never_counts(self):
        (self.repo / ".local" / "shield-builds.tsv").unlink()
        self.log_row(f"{self.built} (dirty tree)")
        self.log_row("0" * 40)
        self.assert_new_build_needed()

    def test_a_later_row_of_the_same_apk_can_match(self):
        head = self.commit("app/src/main/java/Player.kt", "fun play() = 2\n")
        self.assert_new_build_needed()
        self.log_row(head)
        self.assert_current("installed APK is a build of HEAD")

    def test_an_apk_that_is_not_in_the_log_needs_a_new_build(self):
        self.assert_new_build_needed(OTHER_APK)
        self.assert_new_build_needed("")
        self.assert_new_build_needed(APK, "no-such-log.tsv")

    @unittest.skipUnless(shutil.which("rg"), "the probe reads the Shield's address with rg")
    def test_the_contract_probe_asks_about_the_installed_apk(self):
        probe = re.search(r"^- `new-build: ([^`]+)`", CONTRACT.read_text(), re.M).group(1)
        self.write("docs/nvidia-shield.md", "adb connect 10.99.88.77:5555\n")
        (self.repo / "scripts").mkdir()
        shutil.copy(SCRIPT, self.repo / "scripts")
        self.git("add", "-A")
        self.git("commit", "-q", "-m", "setup")
        self.log_row(self.git("rev-parse", "HEAD"), OTHER_APK)
        stubs = Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, stubs)
        for name, body in {
            "gtimeout": 'shift; exec "$@"',
            "adb": f'[ "$1" = connect ] || echo "{OTHER_APK}  /data/app/base.apk"',
        }.items():
            (stubs / name).write_text(f"#!/bin/sh\n{body}\n")
            (stubs / name).chmod(0o755)
        self.env["PATH"] = f"{stubs}:{self.env['PATH']}"

        def run_probe():
            return subprocess.run(["bash", "-c", probe], cwd=self.repo, env=self.env, capture_output=True, text=True)

        self.commit("ROADMAP.md", "closed\n")
        passed = run_probe()
        self.assertEqual(0, passed.returncode, passed.stderr)
        self.assertIn("only docs changed since", passed.stdout)
        self.commit("app/src/main/java/Player.kt", "fun play() = 2\n")
        failed = run_probe()
        self.assertEqual((1, "new build needed"), (failed.returncode, failed.stdout.strip()))


if __name__ == "__main__":
    unittest.main()
