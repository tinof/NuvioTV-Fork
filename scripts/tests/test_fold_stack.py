import contextlib
import importlib.util
import io
import json
import os
import subprocess
import tempfile
import unittest
from pathlib import Path

# A `git rebase --exec` or a hook exports these, and every fixture's git then works on that repository. It once left
# core.bare=true, a test identity and stray refs on the shared one. Keep this above all code that can run git.
for variable in ("GIT_DIR", "GIT_WORK_TREE", "GIT_INDEX_FILE", "GIT_COMMON_DIR", "GIT_OBJECT_DIRECTORY",
                 "GIT_ALTERNATE_OBJECT_DIRECTORIES", "GIT_PREFIX", "GIT_NAMESPACE"):
    os.environ.pop(variable, None)

ROOT = Path(__file__).resolve().parents[2]
SKILL = ROOT / ".claude/skills/upstream-sync"
spec = importlib.util.spec_from_file_location("upstream_sync_fold", SKILL / "scripts" / "fold.py")
fold = importlib.util.module_from_spec(spec)
spec.loader.exec_module(fold)

FEATURES = [
    {"key": "feat-a", "subjects": r"FeatA|\bFA\d", "anchors": ["^a/anchor/"], "binaries": ["libs/a.bin"]},
    {"key": "feat-b", "subjects": r"FeatB", "anchors": ["^b/anchor/"], "binaries": []},
]


def group(key, subject, protects=None):
    return {"key": key, "protects": protects, "subject": subject, "body": f"Why {key} exists."}


class FoldRepo(unittest.TestCase):
    """A fixture repository: a base commit tagged B, fork commits on top, and a fold.json built per test."""

    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.tmp = Path(tmp.name)
        self.dir = self.tmp / "repo"
        self.dir.mkdir()
        cwd = os.getcwd()
        os.chdir(self.dir)
        self.addCleanup(os.chdir, cwd)
        for args in (("init", "-q", "-b", "main"), ("config", "user.email", "t@example.com"),
                     ("config", "user.name", "t"), ("config", "maintenance.auto", "false"),
                     ("config", "commit.gpgsign", "false")):
            self.git(*args)
        self.rows, self.tick = {}, 0

    def git(self, *args, data=None):
        r = subprocess.run(["git", *args], cwd=self.dir, capture_output=True, input=data)
        if r.returncode:
            raise AssertionError(f"git {args}: {r.stderr.decode()}")
        return r.stdout.decode(errors="replace").strip()

    def commit(self, subject, files=None, group=None, body="", executable=()):
        """files: {path: str or bytes, or None to delete}; [executable] paths get mode 755. Returns the SHA."""
        for path, content in (files or {}).items():
            target = self.dir / path
            if content is None:
                target.unlink()
                continue
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_bytes(content if isinstance(content, bytes) else content.encode())
        for path in executable:
            (self.dir / path).chmod(0o755)
        self.git("add", "-A")
        self.tick += 1
        stamp = f"{1_700_000_000 + self.tick * 60} +0000"
        args = ["-c", "core.hooksPath=/dev/null", "commit", "-q", "--allow-empty", "-m", subject]
        if body:
            args += ["-m", body]
        r = subprocess.run(["git", *args], cwd=self.dir, capture_output=True,
                           env={**os.environ, "GIT_AUTHOR_DATE": stamp, "GIT_COMMITTER_DATE": stamp})
        self.assertEqual(0, r.returncode, r.stderr)
        sha = self.git("rev-parse", "HEAD")
        if group:
            self.rows[sha] = group
        return sha

    def base(self, files):
        self.commit("base", files)
        self.git("tag", "B")

    def write_config(self, groups, rules=(), homes=(), exemptions=(), rows=None, features=FEATURES):
        cfg = {"tag": "fold/{date}/old-perf", "identity": {"name": "Fold Test", "email": "fold@example.com"},
               "groups": groups, "path_rules": [{"pattern": p, "group": g} for p, g in rules],
               "anchor_home": [{"pattern": p, "group": g} for p, g in homes], "exemptions": list(exemptions),
               "prefold_commits": self.rows if rows is None else rows}
        (self.tmp / "fold.json").write_text(json.dumps(cfg))
        (self.tmp / "sync.json").write_text(json.dumps({"protected_features": features}))

    def run_fold(self, *argv):
        out, err = io.StringIO(), io.StringIO()
        with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
            code = fold.main([*argv, "--fold-json", str(self.tmp / "fold.json"),
                              "--sync-json", str(self.tmp / "sync.json")])
        return code, out.getvalue(), err.getvalue()

    def build(self, tip="HEAD", date="2026-12-03"):
        return self.run_fold("build", "--base", "B", "--tip", tip, "--date", date)

    def built(self, tip="HEAD"):
        code, out, err = self.build(tip)
        self.assertEqual(0, code, err)
        return out.strip()

    def check(self, new, old="HEAD"):
        code, out, err = self.run_fold("check", "--base", "B", "--old", old, "--new", new)
        return code, out + err

    def chain(self, head):
        return self.git("rev-list", "--reverse", f"B..{head}").split()

    def blob(self, rev, path):
        r = subprocess.run(["git", "cat-file", "blob", f"{rev}:{path}"], cwd=self.dir, capture_output=True)
        return r.stdout if r.returncode == 0 else None

    def mode(self, rev, path):
        line = self.git("ls-tree", rev, "--", path)
        return line.split()[0] if line else None

    def added(self, sha, path):
        return [l[1:] for l in self.git("show", "-U0", "--format=", sha, "--", path).splitlines()
                if l.startswith("+") and not l.startswith("+++")]

    def assertSameTree(self, a, b):
        self.assertEqual(self.git("rev-parse", f"{a}^{{tree}}"), self.git("rev-parse", f"{b}^{{tree}}"))


class PartitionTest(FoldRepo):
    def test_two_features_interleaved_at_one_argument_tail(self):
        self.base({"call.kt": "call(\n    a,\n)\n"})
        self.commit("feat(a): FeatA passes b", {"call.kt": "call(\n    a,\n    b,\n)\n"}, "ga")
        self.commit("feat(b): FeatB passes c", {"call.kt": "call(\n    a,\n    b,\n    c,\n)\n"}, "gb")
        self.commit("feat(a): FeatA passes d", {"call.kt": "call(\n    a,\n    b,\n    c,\n    d,\n)\n"}, "ga")
        self.write_config([group("ga", "feat(a): FeatA arguments", "feat-a"),
                           group("gb", "feat(b): FeatB argument", "feat-b")])
        head = self.built()
        first, second = self.chain(head)
        self.assertEqual(b"call(\n    a,\n    b,\n    d,\n)\n", self.blob(first, "call.kt"))
        self.assertEqual(b"call(\n    a,\n    b,\n    c,\n    d,\n)\n", self.blob(second, "call.kt"))
        self.assertSameTree(head, "HEAD")
        code, report = self.check(head)
        self.assertEqual(0, code, report)
        self.assertIn("- feat-a: 1 folded commits (ga)", report)
        self.assertIn("- feat-b: 1 folded commits (gb)", report)

    def test_no_final_newline_binary_pure_deletion_and_a_revert_pair(self):
        self.base({"noeol.txt": "x", "tail.txt": "a\n", "del.txt": "1\n2\n3\n4\n", "bin.dat": b"\x00\x01"})
        self.commit("fix: one", {"noeol.txt": "x\ny", "g2.txt": "g2\n"}, "g2")
        self.commit("fix: two", {"noeol.txt": "x\ny\nz\n", "tail.txt": "a\nb", "bin.dat": b"\x00\x02\x03"}, "g1")
        self.commit("fix: drop 2", {"del.txt": "1\n3\n4\n"}, "g1")
        added = self.commit("fix: temp", {"del.txt": "1\n3\n4\ntemp\n"}, "g2")
        self.git("-c", "core.hooksPath=/dev/null", "revert", "--no-edit", added)
        self.rows[self.git("rev-parse", "HEAD")] = "g2"
        self.write_config([group("g1", "fix: one"), group("g2", "fix: two")])
        head = self.built()
        first, second = self.chain(head)
        # Group 2 owns the base's unterminated "x", group 1 the lines after it: the line gets its newline.
        self.assertEqual(b"x\ny\nz\n", self.blob(first, "noeol.txt"))
        self.assertEqual(b"a\nb", self.blob(first, "tail.txt"))
        self.assertEqual(b"\x00\x02\x03", self.blob(first, "bin.dat"))
        self.assertEqual(b"1\n3\n4\n", self.blob(first, "del.txt"))
        self.assertIsNone(self.blob(first, "g2.txt"))
        for path in ("noeol.txt", "tail.txt", "del.txt", "bin.dat", "g2.txt"):
            self.assertEqual(self.blob("HEAD", path), self.blob(second, path), path)
        self.assertSameTree(head, "HEAD")

    def test_deleted_base_lines_go_to_the_commit_that_removed_them(self):
        self.base({"f.txt": "1\n2\n3\n4\n5\n6\n", "other.txt": "o\n"})
        self.commit("fix: the first commit on f drops 2", {"f.txt": "1\n3\n4\n5\n6\n"}, "g2")
        self.commit("fix: other file", {"other.txt": "o2\n"}, "g1")
        self.commit("fix: an unrelated change to f", {"f.txt": "1\n3\n4\n5\nsix\n"}, "g1")
        self.commit("fix: drop 4", {"f.txt": "1\n3\n5\nsix\n"}, "g3")
        self.write_config([group("g1", "fix: one"), group("g2", "fix: two"), group("g3", "fix: three")])
        head = self.built()
        one, two, three = self.chain(head)
        self.assertEqual(b"1\n2\n3\n4\n5\nsix\n", self.blob(one, "f.txt"))
        self.assertEqual(b"1\n3\n4\n5\nsix\n", self.blob(two, "f.txt"))
        self.assertEqual(b"1\n3\n5\nsix\n", self.blob(three, "f.txt"))

    def test_modes_a_deleted_file_and_an_empty_file(self):
        self.base({"run.sh": "echo\n", "gone.txt": "bye\n", "keep.txt": "k\n"})
        self.commit("fix: run.sh is executable", {}, "g1", executable=["run.sh"])
        self.commit("fix: drop gone.txt", {"gone.txt": None}, "g2")
        self.commit("fix: an empty marker", {"empty.txt": ""}, "g2")
        self.commit("feat: a tool", {"tool.sh": "#!/bin/sh\n"}, "g1", executable=["tool.sh"])
        self.write_config([group("g1", "fix: one"), group("g2", "fix: two")])
        head = self.built()
        one, two = self.chain(head)
        self.assertEqual("100755", self.mode(one, "run.sh"))
        self.assertEqual("100755", self.mode(one, "tool.sh"))
        self.assertEqual(b"bye\n", self.blob(one, "gone.txt"))
        self.assertIsNone(self.mode(one, "empty.txt"))
        self.assertIsNone(self.mode(two, "gone.txt"))
        self.assertEqual(b"", self.blob(two, "empty.txt"))
        self.assertSameTree(head, "HEAD")

    def test_a_mode_change_to_a_file_added_in_the_range_goes_with_its_commit(self):
        self.base({"keep.txt": "k\n"})
        self.commit("feat: a tool", {"tool.sh": "#!/bin/sh\n"}, "g1")
        self.commit("fix: tool.sh is executable", {}, "g2", executable=["tool.sh"])
        self.write_config([group("g1", "fix: one"), group("g2", "fix: two")])
        head = self.built()
        one, two = self.chain(head)
        self.assertEqual("100644", self.mode(one, "tool.sh"))
        self.assertEqual("100755", self.mode(two, "tool.sh"))
        self.assertSameTree(head, "HEAD")

    def test_two_runs_give_the_same_sha_and_touch_no_ref_index_or_file(self):
        self.base({"f.txt": "1\n"})
        self.commit("fix: two", {"f.txt": "1\n2\n"}, "g1")
        self.write_config([group("g1", "fix: one")])
        refs, status = self.git("for-each-ref"), self.git("status", "--porcelain")
        index = (self.dir / ".git/index").read_bytes()
        self.assertEqual(self.built(), self.built())
        self.assertEqual(refs, self.git("for-each-ref"))
        self.assertEqual(status, self.git("status", "--porcelain"))
        self.assertEqual(index, (self.dir / ".git/index").read_bytes())

    def test_the_build_lints_before_it_writes(self):
        self.base({"f.txt": "1\n"})
        self.commit("fix: two", {"f.txt": "1\n2\n"}, "g1")
        self.write_config([group("g1", "fix(audio): FA1 numbers")])
        code, _, err = self.build()
        self.assertEqual(fold.FAIL, code)
        self.assertIn("unprotected subject matches the subjects pattern of feat-a", err)

    def test_messages_carry_the_fold_line_trailers_and_identity(self):
        self.base({"f.txt": "1\n"})
        self.commit("fix: two", {"f.txt": "1\n2\n"}, "g1", body="Roadmap-Step: Q1.1\nCo-Authored-By: Someone <s@x>")
        self.commit("fix: three", {"f.txt": "1\n2\n3\n"}, "g1", body="Roadmap-Step: Q1.2\nRoadmap-Step: Q1.1")
        self.write_config([group("g1", "fix: numbers")])
        head = self.built()
        message = self.git("log", "-1", "--format=%B", head)
        self.assertEqual("fix: numbers\n\nWhy g1 exists.\n\nFolds 2 commits; old history: tag "
                         "`fold/2026-12-03/old-perf`.\n\nRoadmap-Step: Q1.1\nRoadmap-Step: Q1.2\nBuilt-By: claude",
                         message)
        self.assertEqual("Fold Test <fold@example.com> Fold Test <fold@example.com>",
                         self.git("log", "-1", "--format=%an <%ae> %cn <%ce>", head))
        self.assertEqual(self.git("log", "-1", "--format=%ad %cd", "HEAD"),
                         self.git("log", "-1", "--format=%ad %cd", head))


class MapTest(FoldRepo):
    def setUp(self):
        super().setUp()
        self.base({"app/Main.kt": "main\n", "ROADMAP.md": "# Roadmap\n"})
        self.commit("feat: app", {"app/Main.kt": "main\nmore\n"}, "app")
        self.commit("fork: roadmap", {"ROADMAP.md": "# Roadmap\n- step\n"}, "roadmap")
        self.groups = [group("app", "feat: the app"), group("tools", "fork: the tools"),
                       group("roadmap", "fork: roadmap")]
        self.rules = [(r"^ROADMAP\.md$", "roadmap"), (r"^tools/skill/", "tools"), (r"^tests/test_fold\.py$", "tools")]

    def write_config(self, groups, rules=(), **kw):
        keys = {g["key"] for g in groups}
        super().write_config(groups, [r for r in rules if r[1] in keys], **kw)

    def test_an_unmapped_code_commit_fails_and_names_itself(self):
        sha = self.commit("feat: more app", {"app/Main.kt": "main\nmore\nagain\n"})
        self.write_config(self.groups[:1] + self.groups[2:], self.rules)
        code, _, err = self.build()
        self.assertEqual(fold.FAIL, code)
        self.assertIn(sha[:9], err)
        self.assertIn("app/Main.kt", err)

    def test_an_unknown_sha_fails_and_names_itself(self):
        self.write_config(self.groups[:1] + self.groups[2:], self.rules, rows={**self.rows, "f" * 40: "app"})
        code, _, err = self.build()
        self.assertEqual(fold.FAIL, code)
        self.assertIn("fffffffff", err)

    def test_an_empty_group_fails_and_names_itself(self):
        sha = self.commit("feat: tools", {"tools/skill/x.py": "x\n"}, "tools")
        self.git("-c", "core.hooksPath=/dev/null", "revert", "--no-edit", sha)
        self.rows[self.git("rev-parse", "HEAD")] = "tools"
        self.write_config(self.groups, self.rules)
        code, _, err = self.build()
        self.assertEqual(fold.FAIL, code)
        self.assertIn("group tools is empty", err)

    def test_a_group_without_a_commit_fails(self):
        self.write_config(self.groups, self.rules)
        code, _, err = self.build()
        self.assertEqual(fold.FAIL, code)
        self.assertIn("tools fold no commit", err)

    def test_a_new_roadmap_only_commit_needs_no_row(self):
        self.commit("fork: roadmap closes Q1.1", {"ROADMAP.md": "# Roadmap\n- step done\n"}, body="Roadmap-Step: Q1.1")
        self.write_config(self.groups[:1] + self.groups[2:], self.rules)
        head = self.built()
        message = self.git("log", "-1", "--format=%B", head)
        self.assertIn("Folds 2 commits", message)
        self.assertIn("Roadmap-Step: Q1.1", message)
        self.assertSameTree(head, "HEAD")

    def test_an_unmapped_tooling_commit_builds_and_an_unmapped_app_commit_fails(self):
        self.commit("feat: the tools", {"tools/skill/x.py": "x\n"}, "tools")
        self.commit("fork: fold tool and its test", {"tools/skill/fold.py": "f\n", "tests/test_fold.py": "t\n"})
        self.write_config(self.groups, self.rules)
        head = self.built()
        self.assertIn("Folds 2 commits", self.git("log", "-1", "--format=%B", f"{head}~1"))
        sha = self.commit("feat: app and tools", {"tools/skill/y.py": "y\n", "app/Main.kt": "main\n"})
        code, _, err = self.build()
        self.assertEqual(fold.FAIL, code)
        self.assertIn(sha[:9], err)


class ProtectedTest(FoldRepo):
    """feat-a's anchor is a/anchor/; pa protects it, u protects nothing, pb protects feat-b."""

    GROUPS = [group("u", "refactor: shared code"), group("pa", "feat(a): FeatA", "feat-a"),
              group("pb", "feat(b): FeatB", "feat-b")]
    HOMES = [("^a/anchor/", "pa"), ("^b/anchor/", "pb")]

    def setUp(self):
        super().setUp()
        self.base({"shared.kt": "fun f() {\n}\nfun g() {\n}\n", "a/anchor/A.kt": "a\n", "b/anchor/B.kt": "b\n"})

    def test_a_protected_line_reindented_by_another_group_stays_in_the_protected_commit(self):
        self.commit("feat(a): FeatA calls", {"a/anchor/A.kt": "a\na2\n",
                                             "shared.kt": "fun f() {\n    doThing(alpha)\n}\nfun g() {\n}\n"}, "pa")
        self.commit("refactor: wrap", {"shared.kt": "fun f() {\n    run {\n        doThing(alpha)\n    }\n}\n"
                                                    "fun g() {\n}\n"}, "u")
        self.commit("feat(b): FeatB", {"b/anchor/B.kt": "b\nb2\n"}, "pb")
        self.write_config(self.GROUPS, homes=self.HOMES)
        code, out, err = self.build()
        self.assertEqual(0, code, err)
        u, pa, _ = self.chain(out.strip())
        self.assertNotIn("doThing(alpha)", self.blob(u, "shared.kt").decode())
        self.assertIn("        doThing(alpha)", self.added(pa, "shared.kt"))
        self.assertIn("repair: 1 line(s) of feat-a from u to pa", err)
        code, report = self.check(out.strip())
        self.assertEqual(0, code, report)

    def test_an_unprotected_group_never_touches_an_anchor_path(self):
        self.commit("feat(a): FeatA", {"a/anchor/A.kt": "a\na2\n"}, "pa")
        self.commit("refactor: rename in A", {"a/anchor/A.kt": "a\na2\na3\n", "shared.kt": "fun f() {\n}\n"}, "u")
        self.commit("feat(b): FeatB", {"b/anchor/B.kt": "b\nb2\n"}, "pb")
        self.write_config(self.GROUPS, homes=self.HOMES)
        head = self.built()
        u, pa, _ = self.chain(head)
        self.assertEqual(["shared.kt"], self.git("show", "--name-only", "--format=", u).split())
        self.assertIn("a3", self.added(pa, "a/anchor/A.kt"))
        self.write_config(self.GROUPS, homes=self.HOMES[1:])
        code, _, err = self.build()
        self.assertEqual(fold.FAIL, code)
        self.assertIn("a/anchor/A.kt is an anchor path of feat-a", err)

    def test_check_fails_on_an_unexempted_coverage_loss(self):
        self.commit("feat(a): FeatA", {"a/anchor/A.kt": "a\na2\n"}, "pa")
        mixed = self.commit("fix: mixed", {"a/anchor/A.kt": "a\na2\na3\n",
                                           "shared.kt": "fun f() {\n    mixedCall()\n}\nfun g() {\n}\n"}, "u")
        self.commit("feat(b): FeatB", {"b/anchor/B.kt": "b\nb2\n"}, "pb")
        self.write_config(self.GROUPS, homes=self.HOMES)
        head = self.built()
        code, report = self.check(head)
        self.assertEqual(fold.FAIL, code)
        self.assertIn("1 unexplained", report)
        self.assertIn("shared.kt `mixedCall()`", report)
        other = {"kind": "other-feature", "features": ["feat-a"], "owned_by_other_feature": True}
        self.write_config(self.GROUPS, homes=self.HOMES, exemptions=[other])
        code, report = self.check(head)
        self.assertEqual(fold.FAIL, code, "no other feature owns mixedCall(), so other-feature does not cover it")
        self.write_config(self.GROUPS, homes=self.HOMES,
                          exemptions=[{"kind": "mixed-commit", "features": ["feat-a"], "commits": [mixed]}])
        code, report = self.check(head)
        self.assertEqual(0, code, report)
        self.assertIn("- mixed-commit: 1 lines (feat-a 1)", report)

    def test_check_reads_added_lines_whatever_the_users_diff_settings_are(self):
        self.commit("feat(a): FeatA", {"a/anchor/A.kt": "a\na2\n"}, "pa")
        self.commit("fix: mixed", {"a/anchor/A.kt": "a\na2\na3\n",
                                   "shared.kt": "fun f() {\n    mixedCall()\n}\nfun g() {\n}\n"}, "u")
        self.commit("feat(b): FeatB", {"b/anchor/B.kt": "b\nb2\n"}, "pb")
        self.write_config(self.GROUPS, homes=self.HOMES)
        head = self.built()
        for key, value in (("diff.noprefix", "true"), ("color.ui", "always")):
            self.git("config", key, value)
        code, report = self.check(head)
        self.assertEqual(fold.FAIL, code, report)
        self.assertIn("1 unexplained", report)
        self.assertEqual(head, self.built(), "the build gives the same SHA under these settings")

    def test_check_refuses_a_merge_on_top_and_a_base_the_fold_does_not_descend_from(self):
        self.commit("feat(a): FeatA", {"a/anchor/A.kt": "a\na2\n"}, "pa")
        self.commit("refactor: shared", {"shared.kt": "fun f() {\n    call()\n}\nfun g() {\n}\n"}, "u")
        self.commit("feat(b): FeatB", {"b/anchor/B.kt": "b\nb2\n"}, "pb")
        self.write_config(self.GROUPS, homes=self.HOMES)
        head = self.built()
        self.assertEqual(0, self.check(head)[0])
        tree = self.git("rev-parse", f"{head}^{{tree}}")
        merge = self.git("commit-tree", tree, "-p", head, "-p", "B", "-m", "merge")
        code, report = self.check(merge)
        self.assertEqual(fold.FAIL, code, report)
        self.assertIn("is a merge", report)
        side = self.git("commit-tree", self.git("rev-parse", "B^{tree}"), "-p", "B", "-m", "side")
        code, out, err = self.run_fold("check", "--base", side, "--old", "HEAD", "--new", head)
        self.assertEqual(fold.FAIL, code, out)
        self.assertIn("is not an ancestor", err)

    def test_the_same_line_added_by_an_unprotected_and_a_protected_group_and_by_both_features(self):
        self.commit("refactor: f returns", {"shared.kt": "fun f() {\n    return result\n}\nfun g() {\n}\n"}, "u")
        g = "fun f() {\n    return result\n}\nfun g() {\n    return result\n    configure(shared)\n}\n"
        self.commit("feat(a): FeatA g returns", {"a/anchor/A.kt": "a\na2\n", "shared.kt": g}, "pa")
        self.commit("feat(b): FeatB h", {"b/anchor/B.kt": "b\nb2\n",
                                         "shared.kt": "fun h() {\n    configure(shared)\n} // h\n" + g}, "pb")
        self.write_config(self.GROUPS, homes=self.HOMES)
        code, out, err = self.build()
        self.assertEqual(0, code, err)
        self.assertNotIn("repair:", err)
        u, pa, pb = self.chain(out.strip())
        self.assertEqual(["    return result"], self.added(u, "shared.kt"))
        self.assertEqual(["    return result", "    configure(shared)"], self.added(pa, "shared.kt"))
        self.assertEqual(["fun h() {", "    configure(shared)", "} // h"], self.added(pb, "shared.kt"))
        code, report = self.check(out.strip())
        self.assertEqual(0, code, report)

    def test_a_single_line_both_features_need_is_reported_not_guessed(self):
        self.commit("feat(a): FeatA call", {"a/anchor/A.kt": "a\na2\n",
                                            "shared.kt": "fun f() {\n    sharedCall()\n}\nfun g() {\n}\n"}, "pa")
        self.commit("feat(b): FeatB wraps the call", {"b/anchor/B.kt": "b\nb2\n", "shared.kt":
                    "fun f() {\n    run {\n        sharedCall()\n    }\n}\nfun g() {\n}\n"}, "pb")
        self.commit("refactor: g", {"shared.kt": "fun f() {\n    run {\n        sharedCall()\n    }\n}\n"
                                                 "fun g() {\n    x()\n}\n"}, "u")
        self.write_config(self.GROUPS, homes=self.HOMES)
        code, out, err = self.build()
        self.assertEqual(0, code, err)
        self.assertIn("feat-a: `sharedCall()` in shared.kt is the only copy that feat-b also needs; it stays with pb",
                      err)
        _, pa, pb = self.chain(out.strip())
        self.assertIn("        sharedCall()", self.added(pb, "shared.kt"))
        code, report = self.check(out.strip())
        self.assertEqual(fold.FAIL, code)
        self.assertIn("feat-a: shared.kt `sharedCall()`", report)

    def test_a_commit_matching_two_features_counts_for_both_and_its_lines_stay_with_their_path(self):
        self.commit("feat(a): FeatA", {"a/anchor/A.kt": "a\na2\n"}, "pa")
        self.commit("feat(b): FeatB", {"b/anchor/B.kt": "b\nb2\n"}, "pb")
        self.commit("refactor: f", {"shared.kt": "fun f() {\n    x()\n}\nfun g() {\n}\n"}, "u")
        self.commit("docs: FeatA and FeatB notes", {"b/anchor/B.kt": "b\nb2\nshared note\n",
                                                    "a/anchor/A.kt": "a\na2\nother note\n"}, "pa")
        self.write_config(self.GROUPS, homes=self.HOMES)
        head = self.built()
        code, report = self.check(head)
        self.assertEqual(fold.FAIL, code)
        self.assertIn("feat-a: before 2 commits", report)
        self.assertIn("feat-b: before 2 commits", report)
        self.assertIn("feat-a: b/anchor/B.kt `shared note`", report)
        self.write_config(self.GROUPS, homes=self.HOMES,
                          exemptions=[{"kind": "other-feature", "features": ["feat-a", "feat-b"],
                                       "owned_by_other_feature": True}])
        code, report = self.check(head)
        self.assertEqual(0, code, report)
        self.assertIn("- other-feature: 2 lines (feat-a 1, feat-b 1)", report)

    def test_check_rejects_a_folded_commit_owned_by_a_second_feature(self):
        self.commit("feat(a): FeatA", {"a/anchor/A.kt": "a\na2\n", "b/anchor/B.kt": "b\nb2\n"}, "pa")
        groups = [group("pa", "feat(a): FeatA", "feat-a")]
        self.write_config(groups)
        message = "feat(a): FeatA\n\nWhy pa exists.\n\nBuilt-By: claude\n"
        new = self.git("commit-tree", self.git("rev-parse", "HEAD^{tree}"), "-p", "B", data=message.encode())
        code, report = self.check(new)
        self.assertEqual(fold.FAIL, code)
        self.assertIn("pa is owned by feat-a, feat-b, declared feat-a", report)
        self.assertIn("pa touches 1 anchor path(s) of another feature, e.g. b/anchor/B.kt", report)

    def test_a_protected_binary_rides_with_its_feature(self):
        self.commit("feat(a): FeatA library", {"libs/a.bin": b"\x00lib"}, "pa")
        self.commit("chore: refresh the library", {"libs/a.bin": b"\x00lib2", "shared.kt": "fun f() {\n}\n"}, "u")
        self.commit("feat(b): FeatB", {"b/anchor/B.kt": "b\nb2\n"}, "pb")
        self.write_config(self.GROUPS, homes=self.HOMES + [(r"^libs/a\.bin$", "pa")])
        head = self.built()
        u, pa, _ = self.chain(head)
        self.assertIsNone(self.blob(u, "libs/a.bin"))
        self.assertEqual(b"\x00lib2", self.blob(pa, "libs/a.bin"))


class LintTest(unittest.TestCase):
    def message(self, subject, extra=""):
        return f"{subject}\n\nWhy.\n\nFolds 2 commits; old history: tag `fold/2026-12-03/old-perf`.\n{extra}" \
               f"\nBuilt-By: claude\n"

    def lint(self, *entries):
        return fold.lint([{"key": k, "protects": p, "message": m} for k, p, m in entries], FEATURES)

    def test_a_clean_set_passes(self):
        self.assertEqual([], self.lint(("u", None, self.message("fix(ui): a thing")),
                                       ("pa", "feat-a", self.message("feat(a): FeatA thing"))))

    def test_co_authored_by_is_rejected(self):
        problems = self.lint(("u", None, self.message("fix: a", "Co-Authored-By: Claude <noreply@x>\n")))
        self.assertTrue(any("Co-Authored-By" in p for p in problems), problems)

    def test_a_long_or_duplicate_subject_is_rejected(self):
        problems = self.lint(("u", None, self.message("fix: " + "x" * 70)))
        self.assertTrue(any("more than 72" in p for p in problems), problems)
        problems = self.lint(("u", None, self.message("fix: a")), ("v", None, self.message("fix: a")))
        self.assertTrue(any("duplicate subject" in p for p in problems), problems)

    def test_an_unprotected_subject_that_matches_a_protected_pattern_is_rejected(self):
        problems = self.lint(("u", None, self.message("fix(audio): FA1 tweaks")))
        self.assertTrue(any("matches the subjects pattern of feat-a" in p for p in problems), problems)

    def test_a_protected_subject_must_match_its_own_feature_only(self):
        problems = self.lint(("pa", "feat-a", self.message("feat(a): plain")))
        self.assertTrue(any("must match that feature's subjects pattern" in p for p in problems), problems)
        problems = self.lint(("pa", "feat-a", self.message("feat(a): FeatA and FeatB")))
        self.assertTrue(any("matches: feat-a, feat-b" in p for p in problems), problems)

    def test_a_subject_without_a_conventional_type_is_rejected(self):
        problems = self.lint(("u", None, self.message("Fix the thing")))
        self.assertTrue(any("is not `type(scope): text`" in p for p in problems), problems)

    def test_split_lines_counts_like_git(self):
        self.assertEqual([b"a\r\n", b"b\rc\n", b"d"], fold.split_lines(b"a\r\nb\rc\nd"))
        self.assertEqual([], fold.split_lines(b""))


class CommittedMapTest(unittest.TestCase):
    """The committed fold.json loads against the committed sync.json, and every group's message lints."""

    def test_the_committed_map_is_valid_and_its_messages_lint(self):
        cfg = json.loads((SKILL / "fold.json").read_text())
        features = json.loads((SKILL / "sync.json").read_text())["protected_features"]
        fold.validate(cfg, features)
        entries = [{"key": g["key"], "protects": g.get("protects"),
                    "message": fold.compose(g, [{"steps": ["X1.1"]}], "2026-12-03", cfg["tag"])}
                   for g in cfg["groups"]]
        self.assertEqual([], fold.lint(entries, features))


if __name__ == "__main__":
    unittest.main()
