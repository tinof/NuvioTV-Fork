"""Fold the fork's stack into one commit per group of fold.json, tree-identical to the old tip (ROADMAP U1.18).

Run from the repository root as `python3 -I <this file> <command> ...`.

Commands:
  build --base R --tip R [--date YYYY-MM-DD]
      Prints the folded tip. Writes git objects only: no ref, no index and no working tree changes.
  check --base R --old R --new R
      The gate report: the trees match; every folded commit is owned by exactly its group's protected feature, or by
      none; every line a protected feature's commits added before the fold, and the old tip still has, is owned by
      that feature after it, upstream text, or a listed exemption.
Both take --fold-json FILE and --sync-json FILE (default: the skill's fold.json and sync.json).

How a changed line finds its group: a path rule; else the `git blame` commit's group, a deleted base line going to
the commit that removed it (`git blame --reverse` names the last commit that still had it) and a line blame cannot
place going to the file's dominant group. A protected feature's anchor path keeps every line in that feature's
groups (anchor_home when the commit's group is another). Then a repair pass gives a feature back a line that its
own groups' commits added when blame left the feature no copy of it. Binaries and links move whole, a mode change
and an empty file go with the commit that made them. Folded commit k's tree is the base plus every change of
groups 1..k, so only the last tree is sure to build, and it must equal the tip's.

Exit codes: 0 ok, 1 the fold cannot be built or a check failed, 2 usage or git error.
"""
import argparse
import bisect
import collections
import datetime
import json
import os
import re
import subprocess
import sys
import tempfile
import textwrap
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))  # python3 -I leaves the script's directory off sys.path.
from sync import added_lines, load_config
from sync_tools import FAIL, OK, USAGE, commits_with_files, feature_of, protected_path

FOLD_JSON = Path(__file__).resolve().parents[1] / "fold.json"
SYNC_JSON = Path(__file__).resolve().parents[1] / "sync.json"
ZERO = "0" * 40
REGULAR = ("100644", "100755")
# The settings that shape hunks, blame and commit objects are pinned, so a re-run on any host gives the same SHAs.
PINS = ("-c", "diff.algorithm=myers", "-c", "diff.indentHeuristic=true", "-c", "diff.interHunkContext=0",
        "-c", "diff.renames=false", "-c", "diff.noprefix=false", "-c", "diff.mnemonicPrefix=false",
        "-c", "blame.ignoreRevsFile=", "-c", "blame.markIgnoredLines=false", "-c", "blame.markUnblamableLines=false",
        "-c", "i18n.commitEncoding=UTF-8", "-c", "core.quotePath=true", "-c", "log.showSignature=false",
        "-c", "color.ui=never")
SUBJECT = re.compile(r"^[a-z]+(\([\w./-]+\))?!?: \S")
BUILT_BY = "Built-By: claude"
HUNK = re.compile(rb"^@@ -(\d+)(?:,(\d+))? \+(\d+)(?:,(\d+))? @@", re.M)
BLAME = re.compile(rb"^([0-9a-f]{40}) \d+ (\d+) (\d+)$", re.M)
LOG_FORMAT = "%x1e%H%x1f%P%x1f%ad%x1f%cd%x1f%(trailers:key=Roadmap-Step,valueonly,separator=%x1d)%x1f%s%x1f"


class FoldError(Exception):
    """The fold cannot be built, or its config is wrong. The message names the commit, group or path."""


# ---------------------------------------------------------------- pure helpers (unit-tested)

def split_lines(data):
    """Blob bytes -> lines as git counts them: split at \\n only, each line keeps its \\n, a last line may lack it."""
    parts = data.split(b"\n")
    return [p + b"\n" for p in parts[:-1]] + ([parts[-1]] if parts[-1] else [])


def hunks(diff):
    """`git diff -U0` bytes -> [(old start, old count, new start, new count)]."""
    return [(int(m[1]), int(m[2] or 1), int(m[3]), int(m[4] or 1)) for m in HUNK.finditer(diff)]


def assemble(base_lines, tip_lines, hunk_list, keep_deleted, take_added):
    """The file between base and tip: unchanged base lines, the deleted base lines [keep_deleted](n) keeps and the
    added tip lines [take_added](n) takes (1-based line numbers). Only the last line may lack a newline."""
    out, at = [], 0
    for old_start, old_count, new_start, new_count in hunk_list:
        start = old_start - 1 if old_count else old_start
        first = new_start - 1 if new_count else new_start
        out += base_lines[at:start]
        out += [base_lines[j] for j in range(start, start + old_count) if keep_deleted(j + 1)]
        out += [tip_lines[j] for j in range(first, first + new_count) if take_added(j + 1)]
        at = start + old_count
    out += base_lines[at:]
    return b"".join(l if l.endswith(b"\n") or i == len(out) - 1 else l + b"\n" for i, l in enumerate(out))


def compose(group, members, date, tag):
    """The folded commit's message: subject, body, the fold line, the members' distinct Roadmap-Step trailers and
    Built-By. Members are dicts with a "steps" list, oldest first."""
    body = "\n\n".join(textwrap.fill(" ".join(p.split()), 72, break_long_words=False, break_on_hyphens=False)
                       for p in group["body"].split("\n\n") if p.strip())
    n = len(members)
    steps = list(dict.fromkeys(s for m in members for s in m["steps"]))
    fold_line = f"Folds {n} commit{'' if n == 1 else 's'}; old history: tag `{tag.format(date=date)}`."
    trailers = [f"Roadmap-Step: {s}" for s in steps] + [BUILT_BY]
    return "\n".join([group["subject"], "", body, "", fold_line, "", *trailers]) + "\n"


def lint(entries, features):
    """[{key, protects, message}] -> problems. A subject is unique, at most 72 characters and conventional; an
    unprotected one matches no feature's subjects pattern, a protected one matches its own feature's and no other's."""
    problems, seen = [], set()
    for e in entries:
        lines = e["message"].rstrip("\n").split("\n")
        subject, key = lines[0], e["key"]
        if len(subject) > 72:
            problems.append(f"{key}: subject has {len(subject)} characters, more than 72")
        if not SUBJECT.match(subject):
            problems.append(f"{key}: subject '{subject}' is not `type(scope): text`")
        if subject in seen:
            problems.append(f"{key}: duplicate subject '{subject}'")
        seen.add(subject)
        if len(lines) > 1 and lines[1]:
            problems.append(f"{key}: no blank line after the subject")
        problems += [f"{key}: line over 72 characters: '{l[:40]}...'" for l in lines[1:] if len(l) > 72]
        if any(re.match(r"(?i)co-authored-by:", l) for l in lines):
            problems.append(f"{key}: has a Co-Authored-By trailer")
        if lines[-1] != BUILT_BY:
            problems.append(f"{key}: does not end with '{BUILT_BY}'")
        hits = [f["key"] for f in features if f.get("subjects") and re.search(f["subjects"], subject)]
        if not e["protects"] and hits:
            problems.append(f"{key}: unprotected subject matches the subjects pattern of {', '.join(hits)}")
        if e["protects"] and hits != [e["protects"]]:
            problems.append(f"{key}: a {e['protects']} subject must match that feature's subjects pattern and no "
                            f"other (matches: {', '.join(hits) or 'none'})")
    return problems


def exemption_kind(exemptions, feature, sha, path, other_owns=False):
    """The kind of the first exemption that covers a line [sha] added to [path] for [feature], or None.
    [other_owns]: after the fold a group of another protected feature owns the line."""
    for e in exemptions:
        if feature not in e.get("features", [feature]):
            continue
        if e.get("owned_by_other_feature") and not other_owns:
            continue
        if e.get("commits") and not any(sha.startswith(c) for c in e["commits"]):
            continue
        if e.get("paths") and not any(re.search(p, path) for p in e["paths"]):
            continue
        return e["kind"]
    return None


def validate(cfg, features):
    """Raises FoldError on a fold.json that cannot work; returns {group key: protected feature or None}."""
    keys = [g["key"] for g in cfg["groups"]]
    names = {f["key"] for f in features}
    problems = [f"duplicate group key {k}" for k, n in collections.Counter(keys).items() if n > 1]
    protects = {g["key"]: g.get("protects") for g in cfg["groups"]}
    problems += [f"group {k} protects unknown feature {p}" for k, p in protects.items() if p and p not in names]
    for section in ("path_rules", "anchor_home"):
        problems += [f"{section}: unknown group {r['group']}" for r in cfg.get(section, [])
                     if r["group"] not in protects]
    problems += [f"anchor_home: group {r['group']} protects no feature" for r in cfg.get("anchor_home", [])
                 if not protects.get(r["group"])]
    problems += [f"prefold_commits: {s} is not a full SHA" for s in cfg.get("prefold_commits", {})
                 if not re.fullmatch(r"[0-9a-f]{40}", s)]
    problems += [f"prefold_commits: {s[:9]} names unknown group {g}" for s, g in cfg.get("prefold_commits", {}).items()
                 if g not in protects]
    for e in cfg.get("exemptions", []):
        if not e.get("kind") or not (e.get("commits") or e.get("paths") or e.get("owned_by_other_feature")):
            problems.append(f"exemption {e.get('kind')}: needs a kind and commits, paths or owned_by_other_feature")
        problems += [f"exemption {e.get('kind')}: unknown feature {f}" for f in e.get("features", []) if f not in names]
    if not (cfg.get("identity", {}).get("name") and cfg.get("identity", {}).get("email")):
        problems.append("identity needs a name and an email")
    if "{date}" not in cfg.get("tag", ""):
        problems.append("tag needs a {date} placeholder")
    if problems:
        raise FoldError("fold.json: " + "; ".join(problems))
    return protects


# ---------------------------------------------------------------- git

def git(*args, data=None, **env):
    """git with the pinned settings and literal pathspecs -> stdout bytes. A failure raises RuntimeError."""
    r = subprocess.run(["git", *PINS, *args], input=data, capture_output=True,
                       env={**os.environ, "GIT_LITERAL_PATHSPECS": "1", **env})
    if r.returncode:
        raise RuntimeError(f"git {' '.join(args[:4])}: {r.stderr.decode(errors='replace').strip()[:300]}")
    return r.stdout


def text(data):
    return data.decode("utf-8", "surrogateescape")


def rev(ref):
    return text(git("rev-parse", "--verify", "--end-of-options", f"{ref}^{{commit}}")).strip()


def read_blobs(shas):
    """{sha: bytes} for blob SHAs, in one `git cat-file --batch`."""
    shas = [s for s in dict.fromkeys(shas) if s != ZERO]
    data, out, at = git("cat-file", "--batch", data="".join(s + "\n" for s in shas).encode()), {}, 0
    for s in shas:
        end = data.index(b"\n", at)
        size = int(data[at:end].split()[2])
        out[s] = data[end + 1:end + 1 + size]
        at = end + 2 + size
    return out


def range_commits(base, tip):
    """[{sha, subject, adate, cdate, steps, changes, files}] for base..tip, oldest first; a merge raises."""
    data = git("log", "--reverse", "--topo-order", "--no-renames", "--raw", "-z", "--no-abbrev", "--date=raw",
               f"--format={LOG_FORMAT}", f"{base}..{tip}")
    commits = []
    for chunk in data.split(b"\x1e")[1:]:
        sha, parents, adate, cdate, steps, subject, rest = (text(x) for x in chunk.split(b"\x1f", 6))
        if len(parents.split()) != 1:
            raise FoldError(f"{sha[:9]} '{subject}' is a merge: the fold needs a linear range")
        tokens, changes = [t.lstrip("\n") for t in rest.split("\0")], []
        for i, t in enumerate(tokens):
            if t.startswith(":"):
                old_mode, new_mode, _, _, status = t[1:].split()
                changes.append((old_mode, new_mode, status[0], tokens[i + 1]))
        commits.append({"sha": sha, "subject": subject, "adate": adate, "cdate": cdate,
                        "steps": [s.strip() for s in steps.split("\x1d") if s.strip()],
                        "changes": changes, "files": [c[3] for c in changes]})
    return commits


class Texts:
    """Stripped line sets of a file at a revision, read the way `sync.py verify` reads them."""

    def __init__(self):
        self.cache, self.shows = {}, {}

    def lines(self, ref, path):
        if (ref, path) not in self.cache:
            r = subprocess.run(["git", *PINS, "show", f"{ref}:{path}"], capture_output=True)
            self.cache[(ref, path)] = {l.strip() for l in text(r.stdout).splitlines()} if r.returncode == 0 else set()
        return self.cache[(ref, path)]

    def added(self, sha):
        # Pinned like every other read here: a user's diff.noprefix or color.ui would hide every added line.
        if sha not in self.shows:
            self.shows[sha] = added_lines(text(git("show", "-U0", "--no-renames", "--no-ext-diff", "--no-textconv",
                                                    "--no-color", "--format=", sha)))
        return self.shows[sha]


# ---------------------------------------------------------------- build

class Path_:
    """One changed path: where each changed line, the mode and the file itself go."""

    def __init__(self, path, status, modes, shas, whole):
        self.path, self.status, self.whole = path, status, whole
        self.base_mode, self.tip_mode = modes
        self.base_sha, self.tip_sha = shas
        self.add, self.dele = {}, {}  # line number -> group (tip lines, base lines)
        self.mode_group = self.empty_group = self.whole_group = self.rule = None
        self.pre_mode = None  # an added path's mode before the range's last mode change to it
        self.hunks, self.base_lines, self.tip_lines, self.base, self.tip = [], [], [], b"", b""

    def groups(self):
        return {g for g in (*self.add.values(), *self.dele.values(), self.mode_group, self.empty_group,
                            self.whole_group) if g}

    def state(self, k, order):
        """(mode, sha or None, data or None) at folded commit k, or None where the path is absent."""
        if self.whole:
            mine = order[self.whole_group] <= k
            mode, sha = (self.tip_mode, self.tip_sha) if mine else (self.base_mode, self.base_sha)
            return None if sha == ZERO else (mode, sha, None)
        if self.status == "A":
            first = min((order[g] for g in self.add.values()), default=order.get(self.empty_group, k))
            if first > k:
                return None
        if self.status == "D":
            last = max((order[g] for g in self.dele.values()), default=order.get(self.empty_group, k))
            if last <= k:
                return None
        flips = self.status != "A" or self.pre_mode
        moved = not flips or (self.mode_group and order[self.mode_group] <= k)
        mode = self.tip_mode if moved else (self.pre_mode or self.base_mode)
        data = assemble(self.base_lines, self.tip_lines, self.hunks,
                        lambda n: order[self.dele[n]] > k, lambda n: order[self.add[n]] <= k)
        known = {d: s for d, s in ((self.base, self.base_sha), (self.tip, self.tip_sha)) if s != ZERO}
        return mode, known.get(data), data


class Fold:
    def __init__(self, cfg, features, base, tip):
        self.cfg, self.features = cfg, features
        self.protects = validate(cfg, features)
        self.groups = cfg["groups"]
        self.order = {g["key"]: i for i, g in enumerate(self.groups)}
        self.base, self.tip = rev(base), rev(tip)
        if subprocess.run(["git", "merge-base", "--is-ancestor", self.base, self.tip], capture_output=True).returncode:
            raise FoldError(f"{base} is not an ancestor of {tip}")
        self.commits = range_commits(self.base, self.tip)
        self.pos = {c["sha"]: i for i, c in enumerate(self.commits)}
        self.touched = collections.defaultdict(list)
        for i, c in enumerate(self.commits):
            for p in dict.fromkeys(c["files"]):
                self.touched[p].append(i)
        self.texts = Texts()
        self.moved, self.homed, self.ruled = collections.Counter(), collections.Counter(), collections.Counter()
        self.reported, self.fallbacks = [], 0
        self.assign_members()

    def rule(self, path):
        return next((r["group"] for r in self.cfg.get("path_rules", []) if re.search(r["pattern"], path)), None)

    def assign_members(self):
        table = self.cfg.get("prefold_commits", {})
        stale = [s for s in table if s not in self.pos]
        if stale:
            raise FoldError(f"prefold_commits names {len(stale)} commit(s) not in base..tip: "
                            f"{', '.join(s[:9] for s in stale[:5])}")
        problems = []
        for c in self.commits:
            if c["sha"] in table:
                c["group"] = table[c["sha"]]
                continue
            rules = [self.rule(p) for p in c["files"]]
            if not rules or None in rules:
                where = next((p for p, r in zip(c["files"], rules) if r is None), "no file")
                problems.append(f"{c['sha'][:9]} '{c['subject']}' has no prefold_commits row and touches {where}, "
                                f"which no path rule covers")
                continue
            count = collections.Counter(rules)
            c["group"] = max(count, key=lambda g: (count[g], -self.order[g]))
            c["by_rule"] = True
        if problems:
            raise FoldError("unmapped commits:\n  " + "\n  ".join(problems))
        self.group_of = {c["sha"]: c["group"] for c in self.commits}
        self.members = {g["key"]: [c for c in self.commits if c["group"] == g["key"]] for g in self.groups}
        empty = [k for k, m in self.members.items() if not m]
        if empty:
            raise FoldError(f"group(s) {', '.join(empty)} fold no commit: map at least one commit to each")

    def home(self, path, group):
        """[group], or the anchor_home group when [path] is an anchor path of a feature [group] does not protect."""
        feature = protected_path(path, self.features)
        if feature is None or self.protects[group] == feature:
            return group
        target = next((r["group"] for r in self.cfg.get("anchor_home", []) if re.search(r["pattern"], path)), None)
        if target is None or self.protects[target] != feature:
            raise FoldError(f"{path} is an anchor path of {feature}; group {group} has a change to it and no "
                            f"anchor_home entry for {feature} covers the path")
        self.homed[(group, target)] += 1
        return target

    def last(self, path, pick=lambda change: True):
        """The group of the last commit that changed [path] in a way [pick] accepts (else of the last one at all)."""
        hits = [i for i in self.touched[path] if any(pick(c) for c in self.commits[i]["changes"] if c[3] == path)]
        return self.commits[(hits or self.touched[path])[-1]]["group"]

    def blame(self, path, reverse=False):
        args = ["blame", "--incremental", *(["--reverse"] if reverse else []), f"{self.base}..{self.tip}", "--", path]
        owners = {}
        for m in BLAME.finditer(git(*args)):
            for n in range(int(m[2]), int(m[2]) + int(m[3])):
                owners[n] = text(m[1])
        return owners

    def deleter(self, path, sha):
        """The commit that removed a base line: the first commit on [path] after the last one that still had it."""
        if sha is None:
            return None
        path_commits = self.touched[path]
        at = bisect.bisect_right(path_commits, self.pos.get(sha, -1))
        return self.commits[path_commits[at]]["sha"] if at < len(path_commits) else None

    def place(self):
        raw = git("diff", "--raw", "-z", "--no-renames", "--no-abbrev", self.base, self.tip).split(b"\0")
        numstat = git("diff", "--numstat", "-z", "--no-renames", self.base, self.tip).split(b"\0")
        binary = {text(t.split(b"\t", 2)[2]) for t in numstat if t.startswith(b"-\t-\t")}
        self.paths = {}
        for meta, name in zip(raw[0::2], raw[1::2]):
            old_mode, new_mode, old_sha, new_sha, status = text(meta)[1:].split()
            path = text(name)
            whole = (path in binary or status[0] == "T"
                     or any(m not in REGULAR for m in (old_mode, new_mode) if m != "000000"))
            self.paths[path] = Path_(path, status[0], (old_mode, new_mode), (old_sha, new_sha), whole)
        contents = read_blobs([s for p in self.paths.values() if not p.whole for s in (p.base_sha, p.tip_sha)])
        for p in self.paths.values():
            self.place_path(p, contents)
        self.repair()

    def place_path(self, p, contents):
        rule = p.rule = self.rule(p.path)
        if rule:
            feature = protected_path(p.path, self.features)
            if feature and self.protects[rule] != feature:
                raise FoldError(f"path rule sends {p.path}, an anchor path of {feature}, to group {rule}")
        if p.whole:
            p.whole_group = self.home(p.path, rule or self.last(p.path))
            return
        p.base, p.tip = contents.get(p.base_sha, b""), contents.get(p.tip_sha, b"")
        p.base_lines, p.tip_lines = split_lines(p.base), split_lines(p.tip)
        p.hunks = hunks(git("diff", "-U0", "--no-ext-diff", "--no-textconv", "--no-color", self.base, self.tip,
                            "--", p.path))
        added = [n for _, _, s, c in p.hunks for n in range(s, s + c) if c]
        deleted = [n for s, c, _, _ in p.hunks for n in range(s, s + c) if c]
        if p.status == "M" and p.base_mode != p.tip_mode:
            p.mode_group = rule or self.last(p.path, lambda c: c[0] != c[1] and "000000" not in (c[0], c[1]))
        if p.status == "A":
            # A file the range adds and a later commit only re-modes: the mode change stays with that commit.
            changes = [(i, c) for i in self.touched[p.path] for c in self.commits[i]["changes"] if c[3] == p.path]
            born = max((n for n, (_, c) in enumerate(changes) if c[2] == "A"), default=-1)
            flips = [(i, c) for i, c in changes[born + 1:] if c[0] != c[1] and c[0] in REGULAR and c[1] == p.tip_mode]
            if flips:
                at, change = flips[-1]
                p.pre_mode, p.mode_group = change[0], rule or self.commits[at]["group"]
        if p.status == "A" and not added:
            p.empty_group = rule or self.last(p.path, lambda c: c[2] == "A")
        if p.status == "D" and not deleted:
            p.empty_group = rule or self.last(p.path, lambda c: c[2] == "D")
        if rule:
            p.add, p.dele = dict.fromkeys(added, rule), dict.fromkeys(deleted, rule)
        else:
            blamed = self.blame(p.path) if added else {}
            p.add = {n: self.group_of.get(blamed.get(n)) for n in added}
            gone = self.blame(p.path, reverse=True) if deleted else {}
            p.dele = {n: self.group_of.get(self.deleter(p.path, gone.get(n))) for n in deleted}
            known = collections.Counter(g for g in (*p.add.values(), *p.dele.values()) if g)
            fallback = max(known, key=lambda g: (known[g], -self.order[g])) if known else self.last(p.path)
            self.fallbacks += sum(1 for g in (*p.add.values(), *p.dele.values()) if not g)
            p.add = {n: g or fallback for n, g in p.add.items()}
            p.dele = {n: g or fallback for n, g in p.dele.items()}
        p.add = {n: self.home(p.path, g) for n, g in p.add.items()}
        p.dele = {n: self.home(p.path, g) for n, g in p.dele.items()}
        p.mode_group = p.mode_group and self.home(p.path, p.mode_group)
        p.empty_group = p.empty_group and self.home(p.path, p.empty_group)
        p.by_text = collections.defaultdict(list)
        for n in added:
            p.by_text[text(p.tip_lines[n - 1]).strip()].append(n)

    def repair(self):
        """Gives a feature back each line its own groups' commits added that blame left in no group of it."""
        need, full = {}, {}
        for f in self.features:
            key, need[f["key"]], full[f["key"]] = f["key"], {}, set()
            for c in self.commits:
                if not feature_of(c["files"], [f], c["subject"]):
                    continue
                for path, lines in self.texts.added(c["sha"]).items():
                    for line in lines:
                        if line in self.texts.lines(self.tip, path):
                            full[key].add((path, line))
                            if self.protects[c["group"]] == key:
                                need[key][(path, line)] = c["group"]

        def copies(p, line, key):
            return [n for n in p.by_text.get(line, []) if self.protects[p.add[n]] == key]

        for key in need:
            for (path, line), target in sorted(need[key].items()):
                p = self.paths.get(path)
                if p is None or p.whole or copies(p, line, key) or line in self.texts.lines(self.base, path):
                    continue
                slots = p.by_text.get(line, [])
                if not slots:
                    continue
                if p.rule:  # A path rule wins by design; check counts such lines against the exemptions.
                    self.ruled[(key, p.rule)] += 1
                    continue
                if protected_path(path, self.features):
                    self.reported.append(f"{key}: `{line[:60]}` in {path}, an anchor path of another feature, "
                                         f"stays with {p.add[slots[0]]}")
                    continue
                free = [n for n in slots if not self.protects[p.add[n]]
                        or (path, line) not in full[self.protects[p.add[n]]]
                        or len(copies(p, line, self.protects[p.add[n]])) > 1]
                if not free:
                    holder = p.add[slots[0]]
                    self.reported.append(f"{key}: `{line[:60]}` in {path} is the only copy that "
                                         f"{self.protects[holder]} also needs; it stays with {holder}")
                    continue
                self.moved[(key, p.add[free[0]], target)] += 1
                p.add[free[0]] = target

    def write(self, date):
        ident = self.cfg["identity"]
        tag = self.cfg["tag"]
        messages = [compose(g, self.members[g["key"]], date, tag) for g in self.groups]
        problems = lint([{"key": g["key"], "protects": g.get("protects"), "message": m}
                         for g, m in zip(self.groups, messages)], self.features)
        if problems:
            raise FoldError("message lint:\n  " + "\n  ".join(problems))
        by_group = collections.defaultdict(list)
        for p in sorted(self.paths.values(), key=lambda p: p.path):
            for g in p.groups():
                by_group[g].append(p)
        parent, tree = self.base, text(git("rev-parse", f"{self.base}^{{tree}}")).strip()
        self.stats = []
        with tempfile.TemporaryDirectory(prefix="fold-") as tmp:
            index = {"GIT_INDEX_FILE": os.path.join(tmp, "index")}
            git("read-tree", tree, **index)
            current = {}
            for k, g in enumerate(self.groups):
                states = {p.path: p.state(k, self.order) for p in by_group[g["key"]]}
                fresh = [(path, s[2]) for path, s in states.items() if s and s[1] is None]
                for i, (path, data) in enumerate(fresh):
                    Path(tmp, f"b{i}").write_bytes(data)
                names = "".join(os.path.join(tmp, f"b{i}") + "\n" for i in range(len(fresh)))
                shas = text(git("hash-object", "-w", "--no-filters", "--stdin-paths", data=names.encode())).split()
                written = dict(zip((path for path, _ in fresh), shas))
                entries = []
                for path, s in states.items():
                    entry = None if s is None else (s[0], s[1] or written[path])
                    if current.get(path, "unset") != entry:
                        current[path] = entry
                        line = f"0 {ZERO}\t{path}" if entry is None else f"{entry[0]} {entry[1]}\t{path}"
                        entries.append(line.encode("utf-8", "surrogateescape") + b"\0")
                git("update-index", "-z", "--index-info", data=b"".join(entries), **index)
                new_tree = text(git("write-tree", **index)).strip()
                if new_tree == tree:
                    raise FoldError(f"group {g['key']} is empty: its commits change nothing the tip still has")
                newest = self.members[g["key"]][-1]
                env = {"GIT_AUTHOR_NAME": ident["name"], "GIT_AUTHOR_EMAIL": ident["email"],
                       "GIT_AUTHOR_DATE": newest["adate"], "GIT_COMMITTER_NAME": ident["name"],
                       "GIT_COMMITTER_EMAIL": ident["email"], "GIT_COMMITTER_DATE": newest["cdate"]}
                parent = text(git("commit-tree", "--no-gpg-sign", new_tree, "-p", parent, "-F", "-",
                                  data=messages[k].encode(), **env)).strip()
                tree = new_tree
                lines = sum(1 for p in by_group[g["key"]] for d in (p.add, p.dele) for v in d.values() if v == g["key"])
                self.stats.append((g["key"], len(self.members[g["key"]]), lines, len(by_group[g["key"]])))
        want = text(git("rev-parse", f"{self.tip}^{{tree}}")).strip()
        if tree != want:
            diff = text(git("diff", "--stat", tree, want)).strip().splitlines()
            raise FoldError(f"the folded tree {tree[:12]} differs from the tip's {want[:12]}: "
                            f"{diff[-1] if diff else ''}")
        return parent

    def summary(self):
        by_rule = sum(1 for c in self.commits if c.get("by_rule"))
        out = [f"fold: {len(self.groups)} commits from {len(self.commits)} ({len(self.commits) - by_rule} mapped, "
               f"{by_rule} by path rule)"]
        out += [f"  {i + 1:2d} {key:20s} {n:3d} commits {lines:6d} lines {paths:4d} paths"
                for i, (key, n, lines, paths) in enumerate(self.stats)]
        out += [f"blame: {self.fallbacks} changed line(s) without a fork commit took their file's dominant group"]
        out += [f"anchor_home: {n} change(s) from {a} to {b}" for (a, b), n in sorted(self.homed.items())]
        out += [f"repair: {n} line(s) of {f} from {a} to {b}" for (f, a, b), n in sorted(self.moved.items())]
        out += [f"path rule: {n} line(s) of {f} stay with {g}" for (f, g), n in sorted(self.ruled.items())]
        out += [f"reported: {r}" for r in self.reported]
        return "\n".join(out)


def cmd_build(a, cfg, features):
    if not re.fullmatch(r"\d{4}-\d{2}-\d{2}", a.date):
        raise FoldError(f"--date {a.date} is not YYYY-MM-DD")
    fold = Fold(cfg, features, a.base, a.tip)
    fold.place()
    head = fold.write(a.date)
    print(fold.summary(), file=sys.stderr)
    print(head)
    return OK


# ---------------------------------------------------------------- check

def cmd_check(a, cfg, features):
    validate(cfg, features)
    base, old, new = rev(a.base), rev(a.old), rev(a.new)
    for name, tip in ((a.old, old), (a.new, new)):
        # The lists below skip merges and stop at the base, so a merge or a foreign base would pass unseen.
        if subprocess.run(["git", "merge-base", "--is-ancestor", base, tip], capture_output=True).returncode:
            raise FoldError(f"{a.base} is not an ancestor of {name}")
        range_commits(base, tip)
    fails, texts = [], Texts()
    trees = [text(git("rev-parse", f"{r}^{{tree}}")).strip() for r in (old, new)]
    if trees[0] != trees[1]:
        fails.append(f"the trees differ: {old[:9]} has {trees[0][:12]}, {new[:9]} has {trees[1][:12]}")
    by_subject = {g["subject"]: g for g in cfg["groups"]}
    folded = commits_with_files(f"{base}..{new}")
    log = text(git("log", "--format=%x1e%H%x1f%B", f"{base}..{new}"))
    bodies = dict(l.split("\x1f", 1) for l in log.split("\x1e")[1:])
    owned, seen, entries = {f["key"]: [] for f in features}, [], []
    for c in folded:
        g = by_subject.get(c["subject"])
        if g is None:
            fails.append(f"{c['sha'][:9]} '{c['subject']}' is no group of fold.json")
            continue
        seen.append(g["key"])
        owners = [f["key"] for f in features if feature_of(c["files"], [f], c["subject"])]
        want = [g["protects"]] if g.get("protects") else []
        if owners != want:
            fails.append(f"{g['key']} is owned by {', '.join(owners) or 'no feature'}, declared "
                         f"{', '.join(want) or 'no feature'}")
        for key in owners:
            owned[key].append(c)
        stray = sorted({p for p in c["files"] if protected_path(p, features) not in (None, g.get("protects"))})
        if stray:
            fails.append(f"{g['key']} touches {len(stray)} anchor path(s) of another feature, e.g. {stray[0]}")
        entries.append({"key": g["key"], "protects": g.get("protects"),
                        "message": bodies[c["sha"]].rstrip("\n") + "\n"})
    fails += lint(entries, features)
    keys = [g["key"] for g in cfg["groups"]]
    if seen != keys:
        fails.append(f"the folded commits are not fold.json's groups in order: "
                     f"missing {sorted(set(keys) - set(seen))}, "
                     f"repeated {sorted(k for k, n in collections.Counter(seen).items() if n > 1)}")
    report = [f"## Fold check {old} -> {new}", "", f"tree: {'identical' if trees[0] == trees[1] else 'DIFFERENT'}",
              f"folded commits: {len(folded)} for {len(keys)} groups", "", "### Ownership", ""]
    for key, cs in owned.items():
        report.append(f"- {key}: {len(cs)} folded commits ({', '.join(by_subject[c['subject']]['key'] for c in cs)})")
    report += [f"- no feature: {len(folded) - sum(map(len, owned.values()))} folded commits", "", "### Coverage", ""]
    old_commits = commits_with_files(f"{base}..{old}")
    kinds, unexplained = collections.defaultdict(collections.Counter), []
    post = {key: {(path, l) for c in cs for path, ls in texts.added(c["sha"]).items() for l in ls}
            for key, cs in owned.items()}
    for f in features:
        key = f["key"]
        after = sum(1 for c in owned[key] for path, ls in texts.added(c["sha"]).items() for l in ls
                    if l in texts.lines(new, path))
        mine = [c for c in old_commits if feature_of(c["files"], [f], c["subject"])]
        n = collections.Counter()
        for c in mine:
            for path, ls in texts.added(c["sha"]).items():
                for l in ls:
                    if l not in texts.lines(old, path):
                        continue
                    n["checked"] += 1
                    other = any((path, l) in lines for k, lines in post.items() if k != key)
                    if (path, l) in post[key]:
                        n["owned"] += 1
                    elif l in texts.lines(base, path):
                        n["upstream"] += 1
                    elif (kind := exemption_kind(cfg.get("exemptions", []), key, c["sha"], path, other)):
                        n["exempt"] += 1
                        kinds[kind][key] += 1
                    else:
                        n["unexplained"] += 1
                        unexplained.append(f"{key}: {path} `{l[:80]}` ({c['sha'][:9]} '{c['subject'][:50]}')")
        report.append(f"- {key}: before {len(mine)} commits, {n['checked']} lines checked: {n['owned']} still owned, "
                      f"{n['upstream']} upstream text, {n['exempt']} exempt, {n['unexplained']} unexplained; "
                      f"after {len(owned[key])} commits, {after} lines checked")
    report += ["", "### Exemptions", ""]
    report += [f"- {kind}: {sum(c.values())} lines ({', '.join(f'{k} {v}' for k, v in sorted(c.items()))})"
               for kind, c in sorted(kinds.items())] or ["- none used"]
    if unexplained:
        fails.append(f"{len(unexplained)} protected line(s) lose their feature without an exemption, e.g.:")
        fails += [f"  {u}" for u in unexplained[:20]]
    report += ["", "### Result", ""] + ([f"- FAIL: {f}" for f in fails] or ["- all checks pass"])
    print("\n".join(report))
    return FAIL if fails else OK


def main(argv):
    p = argparse.ArgumentParser(prog="fold.py", description=__doc__.split("\n")[0])
    sub = p.add_subparsers(dest="cmd", required=True)
    s = sub.add_parser("build")
    s.add_argument("--base", required=True)
    s.add_argument("--tip", required=True)
    s.add_argument("--date", default=datetime.date.today().isoformat(), help="the tag's date (default: today)")
    s = sub.add_parser("check")
    for name in ("--base", "--old", "--new"):
        s.add_argument(name, required=True)
    for s in sub.choices.values():
        s.add_argument("--fold-json", default=str(FOLD_JSON))
        s.add_argument("--sync-json", default=str(SYNC_JSON))
    a = p.parse_args(argv)
    try:
        cfg = json.loads(Path(a.fold_json).read_text())
        features = load_config(a.sync_json).get("protected_features", [])
        return {"build": cmd_build, "check": cmd_check}[a.cmd](a, cfg, features)
    except FoldError as e:
        print(f"fold.py {a.cmd}: {e}", file=sys.stderr)
        return FAIL
    except (RuntimeError, OSError, ValueError, KeyError) as e:
        print(f"fold.py {a.cmd}: {type(e).__name__}: {e}", file=sys.stderr)
        return USAGE


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
