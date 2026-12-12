"""shield_cloud_build.py: its checks in-process, and its flows in a throwaway tree with a bare origin,
over the fake gh in fake_gh.py, the fake modal in fake_modal.py and a fake keytool. Every value is planted;
nothing reaches GitHub or Modal."""

import hashlib
import importlib.util
import io
import json
import os
import shutil
import subprocess
import sys
import tarfile
import tempfile
import time
import unittest
import zipfile
from pathlib import Path

# A `git rebase --exec` or a hook exports these, and the fixture's git would then work on that repository.
for variable in ("GIT_DIR", "GIT_WORK_TREE", "GIT_INDEX_FILE", "GIT_COMMON_DIR", "GIT_OBJECT_DIRECTORY",
                 "GIT_ALTERNATE_OBJECT_DIRECTORIES", "GIT_PREFIX", "GIT_NAMESPACE"):
    os.environ.pop(variable, None)

SCRIPTS = Path(__file__).resolve().parents[1]
ROOT = SCRIPTS.parent
FAKE_GH = Path(__file__).with_name("fake_gh.py")
FAKE_MODAL = Path(__file__).with_name("fake_modal.py")
BUILD_REPO = "tinof/NuvioTV-Builds"
SECRET, VOLUME = "nuvio-shield-build", "nuvio-shield-builds"
CERT = "c22ec9" + "4a" * 29
ABIS = ("arm64-v8a", "armeabi-v7a", "x86", "x86_64")
LIBS = ("libavcodec.a", "libavutil.a", "libswresample.a")
INPUTS = {"variant": "Debug", "suffix": ".shield", "debuggable": False, "version_code": "1580",
          "version_name": "1.1.0-nt.10.shield"}


def load(name, path):
    spec = importlib.util.spec_from_file_location(name, path)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def git(*args, cwd):
    return subprocess.run(["git", *args], cwd=cwd, check=True, capture_output=True, text=True).stdout.strip()


def keytool_form(cert):
    return ":".join(cert[i:i + 2] for i in range(0, len(cert), 2)).upper()


def sha256(data):
    return hashlib.sha256(data).hexdigest()


def make_asset(path):
    """A tar laid out as shield_cloud_setup.py packs it, and the pin fields of it."""
    members = {"headers/libavcodec/avcodec.h": b"/* avcodec */\n", "headers/libavutil/avconfig.h": b"/* gen */\n"}
    for abi in ABIS:
        for lib in LIBS:
            members[f"static-libs/{abi}/{lib}"] = f"{abi} {lib}".encode()
    buffer = io.BytesIO()
    with tarfile.open(fileobj=buffer, mode="w", format=tarfile.GNU_FORMAT) as tar:
        for member, data in sorted(members.items()):
            info = tarfile.TarInfo(member)
            info.size = len(data)
            tar.addfile(info, io.BytesIO(data))
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_bytes(buffer.getvalue())
    libs = {f"arm64-v8a/{lib}": sha256(members[f"static-libs/arm64-v8a/{lib}"]) for lib in LIBS}
    return {"tag": "ffmpeg-n7.0.2-1", "asset": "nuvio-ffmpeg.tar", "sha256": sha256(buffer.getvalue()), "libs": libs}


class PureTest(unittest.TestCase):
    """The parsing and matching rules, in-process. Only pure functions of the module are called."""

    @classmethod
    def setUpClass(cls):
        cls.m = load("shield_cloud_build", SCRIPTS / "shield_cloud_build.py")

    def test_the_run_id_comes_from_the_build_repos_run_url(self):
        printed = ("✓ Created workflow_dispatch event for shield-build.yml at main\n"
                   f"https://github.com/{BUILD_REPO}/actions/runs/45804590918\n")
        self.assertEqual(45804590918, self.m.parse_run_id(printed))
        self.assertIsNone(self.m.parse_run_id("https://github.com/tinof/NuvioTV-Fork/actions/runs/123\n"))
        self.assertIsNone(self.m.parse_run_id("To see runs for this workflow, try: gh run list\n"))
        self.assertIsNone(self.m.parse_run_id(""))

    def runs(self, *titles, event="workflow_dispatch"):
        return [{"databaseId": i + 1, "event": event, "displayTitle": t} for i, t in enumerate(titles)]

    def test_a_run_matches_by_its_exact_title(self):
        title = f"Shield Debug {'e' * 40} debug-20261126-142000-a1b2c3"
        other = f"Shield Debug {'e' * 40} debug-20261126-142000-ffffff"
        self.assertEqual(2, self.m.match_run(self.runs(other, title), title)["databaseId"])
        self.assertIsNone(self.m.match_run(self.runs(other), title))
        self.assertIsNone(self.m.match_run([], title))
        self.assertIsNone(self.m.match_run(self.runs(title, event="push"), title))
        self.assertIsNone(self.m.match_run(self.runs(title + "0", title[:-1]), title), "a longer or shorter nonce")
        with self.assertRaises(self.m.CloudError):
            self.m.match_run(self.runs(title, title), title)

    def test_certificates_compare_in_one_form(self):
        self.assertEqual(CERT, self.m.normalise_cert(keytool_form(CERT)))
        self.assertEqual(CERT, self.m.normalise_cert(CERT.upper()))
        self.assertEqual(CERT, self.m.normalise_cert(" " + keytool_form(CERT) + "\n"))
        for bad in ("", None, CERT[:-2], CERT + "00", "zz" * 32):
            with self.subTest(bad=bad), self.assertRaises(self.m.CloudError):
                self.m.normalise_cert(bad)

    def test_a_malformed_pin_is_refused(self):
        good = {"tag": "ffmpeg-n7.0.2-1", "asset": "nuvio-ffmpeg.tar", "sha256": "ab" * 32,
                "libs": {"arm64-v8a/libavcodec.a": "cd" * 32}}
        self.assertEqual(good, self.m.read_pin(json.dumps({**good, "size": 1, "members": 2})))
        for change in ({"tag": "latest"}, {"asset": "../x"}, {"sha256": "AB" * 32}, {"libs": {}},
                       {"libs": {"../libavcodec.a": "cd" * 32}}, {"libs": {"arm64-v8a/libavcodec.a": "short"}}):
            with self.subTest(change=change), self.assertRaises(self.m.CloudError):
                self.m.read_pin(json.dumps({**good, **change}))
        for text in ("", "[]", "{}"):
            with self.subTest(text=text), self.assertRaises(self.m.CloudError):
                self.m.read_pin(text)

    def test_the_property_keys_follow_the_setup_scripts_rule(self):
        setup = load("shield_cloud_setup", SCRIPTS / "shield_cloud_setup.py")
        planted = load("setup_test_values", Path(__file__).with_name("test_shield_cloud_setup.py"))
        properties = planted.PROPERTIES + "EMPTY_VALUE=\n"
        filtered = setup.property_values(setup.filter_properties(properties))
        self.assertEqual({k for k, v in filtered.items() if v}, self.m.property_keys(properties))
        self.assertIn("NUVIO_SUPABASE_URL", self.m.property_keys(properties))
        self.assertNotIn("NUVIO_RELEASE_KEY_PASSWORD", self.m.property_keys(properties))

    def test_the_app_id_comes_from_the_dashboard_url_the_client_prints(self):
        printed = ("✓ Initialized. View run at \nhttps://modal.com/apps/tinof/main/ap-v5Yw87keD3CR7VAJIAjcWr\n"
                   "✓ Created objects.\n")
        self.assertEqual("ap-v5Yw87keD3CR7VAJIAjcWr", self.m.parse_app_id(printed))
        self.assertIsNone(self.m.parse_app_id("Building image im-cQxWQZ5SEqr82KXRlEn3ws\n"))
        self.assertIsNone(self.m.parse_app_id(""))
        self.assertEqual("https://modal.com/apps/tinof/main/ap-x1", self.m.modal_url("ap-x1"))

    def test_the_modal_names_are_the_setup_scripts_and_the_apps(self):
        setup = load("shield_cloud_setup", SCRIPTS / "shield_cloud_setup.py")
        self.assertEqual((setup.MODAL_PROFILE, setup.MODAL_SECRET, setup.MODAL_VOLUME),
                         (self.m.MODAL_PROFILE, self.m.MODAL_SECRET, self.m.MODAL_VOLUME))
        app = load("modal_app_helpers", Path(__file__).with_name("test_modal_build.py")).load_app()
        self.assertEqual((app.SECRET, app.VOLUME, app.SELF), (self.m.MODAL_SECRET, self.m.MODAL_VOLUME, self.m.MODAL_APP_FILE))
        self.assertEqual("build", app.build.__name__)


class VerifyTest(unittest.TestCase):
    """verify() on artifacts made by the same generator as the fake gh's downloads."""

    @classmethod
    def setUpClass(cls):
        cls.m = load("shield_cloud_build", SCRIPTS / "shield_cloud_build.py")
        cls.fake = load("fake_gh", FAKE_GH)

    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.tmp = Path(tmp.name)
        apk = self.tmp / "fixture.apk"
        apk.write_bytes(b"PK\x03\x04 a fake APK")
        self.pin = {"tag": "ffmpeg-n7.0.2-1", "asset": "nuvio-ffmpeg.tar", "sha256": "ab" * 32,
                    "libs": {"arm64-v8a/libavcodec.a": "cd" * 32, "arm64-v8a/libavutil.a": "ef" * 32}}
        self.commit, self.request_id, self.run_id = "e" * 40, "debug-20261126-142000-a1b2c3", 45800000001
        self.state = {"commit": self.commit, "request_id": self.request_id, "inputs": dict(INPUTS)}
        self.template = {"apk": str(apk), "cert": CERT, "ffmpeg_asset": self.pin,
                         "stamp": {"tree": "d" * 40, "dirty": False, "sha256": "1" * 64, "packaged_sha256": "2" * 64}}

    def problems(self, head=None, **change):
        run = {"databaseId": self.run_id,
               "inputs": {"commit": self.commit, "request_id": self.request_id, "variant": "Debug", "suffix": ".shield",
                          "debuggable": "false", "version_code": "1580", "version_name": "1.1.0-nt.10.shield"}}
        directory = Path(tempfile.mkdtemp(dir=self.tmp))
        for name, data in self.fake.artifact_files(run, {**self.template, **change}).items():
            (directory / name).write_bytes(data)
        return self.m.verify(directory, self.state, self.pin, self.run_id, head or self.commit, CERT)

    def test_the_requested_build_verifies(self):
        self.assertEqual([], self.problems())

    def test_each_mismatch_is_named(self):
        apk = "app-full-arm64-v8a-debug.apk"
        cases = {
            "commit": ({"info_overrides": {"commit": "f" * 40}}, "build-info commit"),
            "request id": ({"info_overrides": {"request_id": "debug-20261126-142000-ffffff"}}, "build-info request_id"),
            "debuggable": ({"info_overrides": {"inputs.debuggable": True}}, "build-info inputs"),
            "suffix": ({"info_overrides": {"inputs.suffix": ".shielddbg"}}, "build-info inputs"),
            "version code as a number": ({"info_overrides": {"inputs.version_code": 1580}}, "build-info inputs"),
            "version name": ({"info_overrides": {"inputs.version_name": "1.1.0-nt.11"}}, "build-info inputs"),
            "variant": ({"info_overrides": {"inputs.variant": "Benchmark"}}, "build-info inputs"),
            "run id": ({"info_overrides": {"run.id": "45800000002"}}, "build-info run.id"),
            "run repository": ({"info_overrides": {"run.repository": "someone/NuvioTV-Builds"}}, "build-info run.repository"),
            "schema": ({"info_overrides": {"schema": 2}}, "build-info schema"),
            "apk name": ({"info_overrides": {"apk.name": "../../app.apk"}}, "build-info apk.name"),
            "apk bytes": ({"apk_extra": "changed after the hash"}, "the APK's sha256"),
            "apk size": ({"info_overrides": {"apk.size": 1}}, "the APK's size"),
            "apk missing": ({"omit": [apk]}, f"the download has no {apk}"),
            "build-info missing": ({"omit": ["build-info.json"]}, "no readable build-info.json"),
            "stamp": ({"stamp_file": {"tree": "0" * 40, "dirty": False}}, "the downloaded libnuvio_rpu.so.stamp"),
            "stamp missing": ({"omit": ["libnuvio_rpu.so.stamp"]}, "no readable libnuvio_rpu.so.stamp"),
            "asset tag": ({"info_overrides": {"ffmpeg_asset.tag": "ffmpeg-n7.0.2-2"}}, "ffmpeg_asset.tag"),
            "asset sha": ({"info_overrides": {"ffmpeg_asset.sha256": "00" * 32}}, "ffmpeg_asset.sha256"),
            "asset name": ({"info_overrides": {"ffmpeg_asset.asset": "other.tar"}}, "ffmpeg_asset.asset"),
            "library hashes": ({"info_overrides": {"ffmpeg_asset.libs": {"arm64-v8a/libavcodec.a": "cd" * 32}}},
                               "ffmpeg_asset.libs"),
            "certificate": ({"cert": "0" * 64}, "the APK is signed with " + "0" * 64),
            "malformed certificate": ({"cert": "not-a-fingerprint"}, "build-info cert_sha256"),
            "package": ({"package": "com.nuvio.tv.test.shielddbg"}, "does not carry the suffix .shield"),
        }
        for label, (change, needle) in cases.items():
            with self.subTest(label):
                problems = self.problems(**change)
                self.assertTrue(any(needle in p for p in problems), problems)

    def test_a_moved_head_is_named(self):
        self.assertIn(f"HEAD is {'f' * 12} now; the build is of {'e' * 12}", self.problems(head="f" * 40))

    MODAL_RUN = {"run": {"host": "modal", "id": "ta-01M90CA1DC5FP60A0VADKTED3R", "repository": "", "attempt": ""}}

    def test_a_modal_build_verifies_against_the_modal_rules(self):
        self.state["host"] = "modal"
        self.assertEqual([], self.problems(info_overrides=self.MODAL_RUN))
        for change, needle in (({"run.host": "github"}, "build-info run.host"), ({"run.id": ""}, "not a Modal task id"),
                               ({"run.id": None}, "not a Modal task id"), ({"commit": "f" * 40}, "build-info commit")):
            with self.subTest(change):
                problems = self.problems(info_overrides={**self.MODAL_RUN, **change})
                self.assertTrue(any(needle in p for p in problems), problems)

    def test_a_modal_build_never_passes_for_a_github_run_nor_the_reverse(self):
        github = self.problems(info_overrides=self.MODAL_RUN)
        for needle in ("build-info run.host", "build-info run.id", "build-info run.repository"):
            self.assertTrue(any(needle in p for p in github), github)
        self.state["host"] = "modal"
        self.assertTrue(any("build-info run.host" in p for p in self.problems()), "a GitHub download on Modal")


class CloudTree:
    """A throwaway tree whose origin is a bare repo, with the fake gh, modal and keytool on PATH."""

    HOST = "github"  # passed as --host; None passes no flag

    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.tmp = Path(tmp.name)
        self.tree = self.tmp / "tree"
        for path in ("scripts/shield_cloud_build.py", "scripts/cloud-build/shield-build.yml",
                     "scripts/cloud-build/modal_build.py"):
            (self.tree / path).parent.mkdir(parents=True, exist_ok=True)
            shutil.copy2(ROOT / path, self.tree / path)
        self.write("native/rpu_builder/src/lib.rs", "v1\n")
        self.write(".gitignore", ".local/\nlocal.properties\n__pycache__/\n")
        self.asset = self.tmp / "releases/nuvio-ffmpeg.tar"
        self.pin = make_asset(self.asset)
        self.write("scripts/cloud-build/ffmpeg-asset.json",
                   json.dumps({**self.pin, "ffmpeg": "n7.0.2", "members": 14, "size": self.asset.stat().st_size},
                              indent=2, sort_keys=True) + "\n")
        git("init", "-q", "-b", "main", cwd=self.tree)
        git("config", "user.email", "t@example.com", cwd=self.tree)
        git("config", "user.name", "t", cwd=self.tree)
        git("add", "-A", cwd=self.tree)
        git("commit", "-q", "-m", "c", cwd=self.tree)
        self.origin = self.tmp / "origin.git"
        git("init", "-q", "--bare", str(self.origin), cwd=self.tmp)
        git("remote", "add", "origin", str(self.origin), cwd=self.tree)
        git("push", "-q", "origin", "main", cwd=self.tree)
        self.home = self.tmp / "home"
        self.keystore = self.home / ".config/nuvio/nuvio-debug.keystore"
        self.keystore.parent.mkdir(parents=True)
        self.keystore.write_bytes(b"fake keystore")
        self.bin = self.tmp / "bin"
        self.bin.mkdir()
        self.tool("gh", f'exec "{sys.executable}" "{FAKE_GH}" "$@"\n')
        self.tool("modal", f'exec "{sys.executable}" "{FAKE_MODAL}" "$@"\n')
        self.tool("keytool", 'store=""\nwhile [ $# -gt 0 ]; do [ "$1" = -keystore ] && store="$2"; shift; done\n'
                             '[ -f "$store" ] || { echo "keytool error: no keystore" >&2; exit 1; }\n'
                             'printf "Alias name: androiddebugkey\\nCertificate fingerprints:\\n\\t SHA1: AA:BB\\n'
                             '\\t SHA256: %s\\n" "$FAKE_KEYTOOL_SHA256"\n')
        self.apk = self.tmp / "fixture.apk"
        self.apk.write_bytes(b"PK\x03\x04 a fake APK")
        self.stamp = {"tree": "d" * 40, "dirty": False, "sha256": "1" * 64, "packaged_sha256": "2" * 64}
        self.fake_state, self.log = self.tmp / "gh-state.json", self.tmp / "gh-log.jsonl"
        self.states = self.tree / ".local/cloud-builds"
        self.fake_state.write_text(json.dumps({
            "repo": {"visibility": "PRIVATE", "empty": False, "default_branch": "main"},
            "settings": {}, "secrets": {}, "releases": {},
            "contents": {".github/workflows/shield-build.yml": {"sha": self.blob()}},
            "release_files": {self.pin["tag"]: {self.pin["asset"]: str(self.asset)}},
            "artifact": {"apk": str(self.apk), "stamp": self.stamp, "cert": CERT, "ffmpeg_asset": self.pin,
                         "property_keys": []},
            "state_dir": str(self.states),
        }))
        # The Modal workspace after modal-secret and modal-ffmpeg.
        (self.tmp / "modal").mkdir()
        self.modal_state, self.modal_log = self.tmp / "modal/state.json", self.tmp / "modal/log.jsonl"
        self.volume = self.tmp / "modal/modal-volumes" / VOLUME
        (self.volume / "ffmpeg" / self.pin["tag"]).mkdir(parents=True)
        shutil.copy2(self.asset, self.volume / "ffmpeg" / self.pin["tag"] / self.pin["asset"])
        self.modal_state.write_text(json.dumps({
            "secrets": {SECRET: {"values": {}, "created_at": "2026-12-04 12:00:00+02:00"}},
            "volumes": {VOLUME: {"created_at": "2026-12-04 12:00:00+02:00"}},
            "artifact": {"apk": str(self.apk), "stamp": self.stamp, "cert": CERT, "ffmpeg_asset": self.pin,
                         "property_keys": []},
            "state_dir": str(self.states),
        }))
        (self.tmp / "tmpdir").mkdir()
        self.env = {"PATH": f"{self.bin}:/usr/bin:/bin", "HOME": str(self.home), "LANG": "C",
                    "TMPDIR": str(self.tmp / "tmpdir"), "FAKE_GH_STATE": str(self.fake_state),
                    "FAKE_GH_LOG": str(self.log), "FAKE_MODAL_STATE": str(self.modal_state),
                    "FAKE_MODAL_LOG": str(self.modal_log), "FAKE_KEYTOOL_SHA256": keytool_form(CERT),
                    "NUVIO_CLOUD_POLL_SECONDS": "0", "NUVIO_CLOUD_WAIT_MIN": "5"}

    # --- helpers ---

    def write(self, path, text):
        (self.tree / path).parent.mkdir(parents=True, exist_ok=True)
        (self.tree / path).write_text(text)

    def tool(self, name, body):
        (self.bin / name).write_text("#!/bin/sh\n" + body)
        (self.bin / name).chmod(0o755)

    def blob(self):
        return git("rev-parse", "HEAD:scripts/cloud-build/shield-build.yml", cwd=self.tree)

    def head(self):
        return git("rev-parse", "HEAD", cwd=self.tree)

    def commit_and_push(self, message="next"):
        git("add", "-A", cwd=self.tree)
        git("commit", "-q", "--allow-empty", "-m", message, cwd=self.tree)
        git("push", "-q", "origin", "main", cwd=self.tree)

    def build(self, *extra, variant="Debug", suffix=".shield", code="1580", name="1.1.0-nt.10.shield", host="class",
              **env):
        host = self.HOST if host == "class" else host
        argv = [sys.executable, "-I", str(self.tree / "scripts/shield_cloud_build.py"), "build", "--variant", variant,
                "--suffix", suffix, "--version-code", code, "--version-name", name, *extra]
        argv += ["--host", host] if host else []
        merged = {k: v for k, v in {**self.env, **env}.items() if v is not None}
        return subprocess.run(argv, cwd=self.tmp, env=merged, stdin=subprocess.DEVNULL, capture_output=True, text=True,
                              timeout=120)

    def ok(self, *extra, **env):
        result = self.build(*extra, **env)
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        return result

    def fails(self, code, message, *extra, **env):
        result = self.build(*extra, **env)
        self.assertEqual(code, result.returncode, result.stdout + result.stderr)
        self.assertIn(message, result.stderr)
        self.assertEqual("", result.stdout)
        return result

    def output(self, result):
        return dict(line.split("=", 1) for line in result.stdout.splitlines())

    def calls(self):
        return [json.loads(line)["argv"] for line in self.log.read_text().splitlines()] if self.log.exists() else []

    def commands(self, *prefix):
        return [c for c in self.calls() if c[:len(prefix)] == list(prefix)]

    def entries(self):
        """The gh log: {"argv", "stdin", "write"} per call."""
        return [json.loads(line) for line in self.log.read_text().splitlines()] if self.log.exists() else []

    def fake(self):
        return json.loads(self.fake_state.read_text())

    def edit_fake(self, change):
        state = self.fake()
        change(state)
        self.fake_state.write_text(json.dumps(state))

    def complete_after(self, views):
        """Every recorded run completes after this many more `run view` calls."""
        self.edit_fake(lambda s: [r.update(done_after=r.get("views", 0) + views) for r in s["runs"].values()])

    def recorded(self):
        return {p.stem: json.loads(p.read_text()) for p in self.states.glob("*.json")}

    def downloads(self):
        return sorted(p.name for p in self.states.iterdir() if p.is_dir()) if self.states.exists() else []

    # --- the fake modal ---

    def modal_entries(self):
        return [json.loads(line) for line in self.modal_log.read_text().splitlines()] if self.modal_log.exists() else []

    def modal_calls(self, *prefix):
        return [c["argv"] for c in self.modal_entries() if c["argv"][:len(prefix)] == list(prefix)]

    def modal_fake(self):
        return json.loads(self.modal_state.read_text())

    def edit_modal(self, change):
        state = self.modal_fake()
        change(state)
        self.modal_state.write_text(json.dumps(state))

    def modal_complete_after(self, reads):
        """Every app's function ends after this many more reads of its status.json."""
        self.edit_modal(lambda s: [a.update(done_after=a.get("polls", 0) + reads) for a in s.get("apps", {}).values()])


class CloudBuildTest(CloudTree, unittest.TestCase):
    """The script as shield_build_install.sh runs it."""

    # --- a build ---

    def test_a_build_dispatches_waits_downloads_and_verifies(self):
        result = self.ok()
        out = self.output(result)
        (request_id, state), = self.recorded().items()
        self.assertRegex(request_id, r"^debug-\d{8}-\d{6}-[0-9a-f]{6}$")
        self.assertEqual("verified", state["status"])
        self.assertEqual(self.head(), out["commit"])
        self.assertEqual(f".local/cloud-builds/{request_id}/app-full-arm64-v8a-debug.apk", out["apk"])
        self.assertEqual(f".local/cloud-builds/{request_id}/libnuvio_rpu.so.stamp", out["stamp"])
        self.assertEqual(".local/cloud-ffmpeg/ffmpeg-n7.0.2-1", out["ffmpeg"])
        self.assertEqual(str(state["run_id"]), out["run_id"])
        self.assertEqual(f"https://github.com/{BUILD_REPO}/actions/runs/{out['run_id']}", out["run_url"])
        self.assertEqual(self.apk.read_bytes(), (self.tree / out["apk"]).read_bytes())
        dispatch, = self.commands("workflow", "run")
        fields = dict(dispatch[i + 1].split("=", 1) for i, a in enumerate(dispatch) if a == "-f")
        self.assertEqual({"commit": self.head(), "request_id": request_id, "variant": "Debug", "suffix": ".shield",
                          "debuggable": "false", "version_code": "1580", "version_name": "1.1.0-nt.10.shield"}, fields)
        self.assertEqual(["shield-build.yml", "-R", BUILD_REPO, "--ref", "main"], dispatch[2:7])
        self.assertEqual([], self.commands("run", "cancel"))
        self.assertEqual([[str(state["run_id"]), "-R", BUILD_REPO, "-n", f"shield-apk-{request_id}"]],
                         [c[2:7] for c in self.commands("run", "download")])

    def test_the_state_is_written_before_the_dispatch(self):
        self.ok()
        run, = self.fake()["runs"].values()
        self.assertTrue(run["state_file_existed"])

    def test_the_verified_artifact_is_deleted_from_the_build_repo(self):
        self.ok()
        run, = self.fake()["runs"].values()
        self.assertTrue(run["artifacts"][0]["deleted"])

    def test_a_failed_artifact_delete_only_warns(self):
        self.edit_fake(lambda s: s.update(artifact_delete_fails=True))
        result = self.ok()
        self.assertIn("warning: could not delete the artifact", result.stderr)

    def test_every_gh_call_names_the_build_repo_and_every_write_follows_a_private_check(self):
        self.ok()
        calls = self.entries()
        self.assertGreater(len(calls), 8)
        for call in calls:
            self.assertTrue(any(a == BUILD_REPO or a.startswith(f"repos/{BUILD_REPO}/") for a in call["argv"]), call)
        writes = [i for i, c in enumerate(calls) if c["write"]]
        self.assertEqual(2, len(writes))  # the dispatch and the artifact delete
        for i in writes:
            self.assertEqual(["repo", "view", BUILD_REPO], calls[i - 1]["argv"][:3], calls[i]["argv"])

    def test_the_run_is_found_without_a_printed_url(self):
        for hook in ("none", "other"):
            with self.subTest(hook):
                shutil.rmtree(self.states, ignore_errors=True)
                self.edit_fake(lambda s: s.update(dispatch_url=hook, runs={}))
                out = self.output(self.ok())
                self.assertEqual([out["run_id"]], list(self.fake()["runs"]))

    def test_a_benchmark_build_downloads_the_benchmark_apk(self):
        out = self.output(self.ok(variant="Benchmark"))
        self.assertTrue(out["apk"].endswith("/app-full-arm64-v8a-benchmark.apk"), out)

    # --- the end of a run ---

    def test_a_run_that_does_not_succeed_exits_1_and_the_next_one_dispatches_again(self):
        for conclusion in ("failure", "cancelled", "timed_out", "skipped", "startup_failure"):
            with self.subTest(conclusion):
                self.edit_fake(lambda s: s.update(run_conclusion=conclusion))
                result = self.fails(1, f"the cloud build ended {conclusion}")
                self.assertIn("--log-failed", result.stderr)
                self.assertEqual([], self.downloads())
                self.assertEqual([], self.commands("run", "download"))
        self.assertEqual({"failed"}, {s["status"] for s in self.recorded().values()})
        self.edit_fake(lambda s: s.update(run_conclusion="success"))
        self.ok()
        self.assertEqual(6, len(self.commands("workflow", "run")))

    def test_the_wait_budget_ends_with_75_and_the_run_is_never_cancelled(self):
        self.edit_fake(lambda s: s.update(run_views=1000))
        result = self.fails(75, "Run the same command again to attach to it", NUVIO_CLOUD_WAIT_MIN="0")
        self.assertIn("keeps going", result.stderr)
        self.assertEqual([["workflow", "run"]], [c["argv"][:2] for c in self.entries() if c["write"]])
        self.assertEqual([], self.commands("run", "cancel"))
        (state,) = self.recorded().values()
        self.assertEqual("dispatched", state["status"])
        self.assertIsNotNone(state["run_id"])

    def test_a_rerun_attaches_to_the_recorded_run(self):
        self.edit_fake(lambda s: s.update(run_views=1000))
        self.fails(75, "still in_progress", NUVIO_CLOUD_WAIT_MIN="0")
        self.complete_after(2)
        result = self.ok()
        self.assertIn("attaching to run", result.stderr)
        self.assertEqual(1, len(self.commands("workflow", "run")))
        self.assertEqual("verified", next(iter(self.recorded().values()))["status"])

    def test_a_rerun_attaches_to_a_run_it_had_not_found_yet(self):
        self.edit_fake(lambda s: s.update(run_views=1000))
        self.fails(75, "still in_progress", NUVIO_CLOUD_WAIT_MIN="0")
        request_id, state = next(iter(self.recorded().items()))
        state.update(status="dispatching", run_id=None, run_url=None)  # killed before it recorded the run
        (self.states / f"{request_id}.json").write_text(json.dumps(state))
        self.complete_after(2)
        self.ok()
        self.assertEqual(1, len(self.commands("workflow", "run")))

    def test_a_request_without_a_run_is_abandoned(self):
        state = {"schema": 1, "request_id": "debug-20261126-000000-000000", "commit": self.head(), "inputs": INPUTS,
                 "created": "2026-11-26T00:00:00+00:00", "status": "dispatching", "run_id": None, "run_url": None}
        self.states.mkdir(parents=True)
        (self.states / "debug-20261126-000000-000000.json").write_text(json.dumps(state))
        self.ok()
        self.assertEqual(1, len(self.commands("workflow", "run")))
        self.assertEqual("abandoned", self.recorded()["debug-20261126-000000-000000"]["status"])

    def finished_run(self, expired=False):
        """A run that succeeded after the script that dispatched it stopped waiting."""
        self.edit_fake(lambda s: s.update(run_views=1000))
        self.fails(75, "still in_progress", NUVIO_CLOUD_WAIT_MIN="0")
        self.edit_fake(lambda s: [s.update(run_views=2)] + [r.update(done_after=0) for r in s["runs"].values()])
        run_id = next(iter(self.fake()["runs"]))
        subprocess.run(["gh", "run", "view", run_id, "-R", BUILD_REPO, "--json", "status"], env=self.env,
                       stdin=subprocess.DEVNULL, capture_output=True, check=True, timeout=60)
        if expired:
            self.edit_fake(lambda s: s["runs"][run_id]["artifacts"][0].update(expired=True))
        return run_id

    def test_a_finished_run_with_its_artifact_is_downloaded(self):
        run_id = self.finished_run()
        result = self.ok()
        self.assertIn("attaching to the finished run", result.stderr)
        self.assertEqual(run_id, self.output(result)["run_id"])
        self.assertEqual(1, len(self.commands("workflow", "run")))

    def test_a_finished_run_without_its_artifact_is_built_again(self):
        run_id = self.finished_run(expired=True)
        self.assertNotEqual(run_id, self.output(self.ok())["run_id"])
        self.assertEqual(2, len(self.commands("workflow", "run")))
        self.assertIn("expired", {s["status"] for s in self.recorded().values()})

    def test_rebuild_does_not_attach_to_a_finished_run(self):
        run_id = self.finished_run()
        self.assertNotEqual(run_id, self.output(self.ok("--rebuild"))["run_id"])
        self.assertEqual(2, len(self.commands("workflow", "run")))

    def test_rebuild_still_attaches_to_a_running_one(self):
        self.edit_fake(lambda s: s.update(run_views=1000))
        self.fails(75, "still in_progress", NUVIO_CLOUD_WAIT_MIN="0")
        self.complete_after(2)
        result = self.ok("--rebuild")
        self.assertIn("attaching to run", result.stderr)
        self.assertEqual(1, len(self.commands("workflow", "run")))

    def test_a_successful_run_without_an_artifact_exits_1(self):
        self.edit_fake(lambda s: s.update(no_artifact=True))
        self.fails(1, "has no artifact shield-apk-")
        self.edit_fake(lambda s: s.update(no_artifact=False))
        self.ok()
        self.assertEqual(2, len(self.commands("workflow", "run")))

    def test_a_failed_dispatch_exits_1(self):
        self.edit_fake(lambda s: s.update(dispatch_fails=True))
        self.fails(1, "gh workflow run failed")
        self.assertEqual("failed", next(iter(self.recorded().values()))["status"])

    def test_head_moved_during_the_build_stops_before_the_download(self):
        before = self.head()
        self.edit_fake(lambda s: s.update(move_head=str(self.tree)))
        self.fails(1, f"during the build of {before[:12]}")
        self.assertNotEqual(before, self.head())
        self.assertEqual([], self.commands("run", "download"))
        self.assertEqual([], self.downloads())

    # --- reuse ---

    def test_a_verified_download_is_reused(self):
        first = self.output(self.ok())
        self.log.unlink()
        result = self.ok()
        self.assertEqual(first, self.output(result))
        self.assertIn("reusing the verified download", result.stderr)
        self.assertEqual([], [c["argv"] for c in self.entries() if c["write"]])
        self.assertEqual([], self.commands("run", "download"))
        self.assertEqual([], self.commands("release", "download"))

    def test_rebuild_and_other_inputs_dispatch_again(self):
        self.ok()
        self.ok("--rebuild")
        self.ok(suffix=".shielddbg")
        self.ok("--debuggable", suffix=".shielddbg")
        self.ok(code="1590")
        self.assertEqual(5, len(self.commands("workflow", "run")))
        self.assertEqual(3, len(self.downloads()))  # the 3 newest stay

    def test_a_download_that_no_longer_verifies_is_built_again(self):
        out = self.output(self.ok())
        (self.tree / out["apk"]).write_bytes(b"changed")
        result = self.ok()
        self.assertIn("no longer verifies", result.stderr)
        self.assertEqual(2, len(self.commands("workflow", "run")))

    def test_a_new_commit_builds_again(self):
        self.ok()
        self.write("native/rpu_builder/src/lib.rs", "v2\n")
        self.commit_and_push()
        self.ok()
        self.assertEqual(2, len(self.commands("workflow", "run")))

    # --- verification and the local copies ---

    def test_a_download_that_does_not_verify_is_not_kept(self):
        self.edit_fake(lambda s: s["artifact"].update(info_overrides={"commit": "f" * 40}))
        result = self.fails(1, "is not the requested build")
        self.assertIn("build-info commit", result.stderr)
        self.assertEqual([], [p.name for p in self.states.iterdir() if p.is_dir()])
        self.assertEqual("failed", next(iter(self.recorded().values()))["status"])
        run, = self.fake()["runs"].values()
        self.assertFalse(run["artifacts"][0].get("deleted"))

    def test_an_apk_signed_with_another_key_is_not_kept(self):
        self.edit_fake(lambda s: s["artifact"].update(cert="0" * 64))
        self.fails(1, "the Mac's CI debug keystore has " + CERT)

    def test_only_the_three_newest_downloads_stay(self):
        self.states.mkdir(parents=True)
        for age, name in enumerate(("debug-20261120-000000-aaaaaa", "debug-20261121-000000-bbbbbb",
                                    "debug-20261122-000000-cccccc")):
            (self.states / name).mkdir()
            (self.states / f"{name}.json").write_text("{}")
            stamp = time.time() - 3600 * (10 - age)
            os.utime(self.states / name, (stamp, stamp))
        (self.states / "notes").mkdir()
        (self.states / ".partial-fresh").mkdir()
        old_partial = self.states / ".partial-old"
        old_partial.mkdir()
        os.utime(old_partial, (time.time() - 7 * 3600,) * 2)
        self.ok()
        left = self.downloads()
        self.assertNotIn("debug-20261120-000000-aaaaaa", left)
        self.assertFalse((self.states / "debug-20261120-000000-aaaaaa.json").exists())
        self.assertIn("debug-20261121-000000-bbbbbb", left)
        self.assertIn("debug-20261122-000000-cccccc", left)
        self.assertIn("notes", left)
        self.assertIn(".partial-fresh", left)
        self.assertNotIn(".partial-old", left)
        self.assertEqual(3, len([n for n in left if n.startswith("debug-")]))

    def test_the_ffmpeg_asset_is_unpacked_once_and_checked(self):
        out = self.output(self.ok())
        asset = self.tree / out["ffmpeg"]
        self.assertEqual("arm64-v8a libavcodec.a", (asset / "static-libs/arm64-v8a/libavcodec.a").read_text())
        self.assertTrue((asset / "headers/libavcodec/avcodec.h").is_file())
        self.ok("--rebuild")
        self.assertEqual(1, len(self.commands("release", "download")))
        (asset / "static-libs/arm64-v8a/libavutil.a").write_text("changed")
        self.ok()
        self.assertEqual(2, len(self.commands("release", "download")))
        self.assertEqual("arm64-v8a libavutil.a", (asset / "static-libs/arm64-v8a/libavutil.a").read_text())

    def test_an_ffmpeg_asset_with_another_sha_stops(self):
        self.asset.write_bytes(b"another asset")
        self.fails(1, f"the pin says {self.pin['sha256']}")
        self.assertFalse((self.tree / ".local/cloud-ffmpeg/ffmpeg-n7.0.2-1").exists())

    def test_property_key_drift_and_stale_mac_libraries_only_warn(self):
        libs = self.tmp / "mac-libs/arm64-v8a"
        libs.mkdir(parents=True)
        for lib in LIBS:
            (libs / lib).write_text(f"arm64-v8a {lib}")
        (libs / "libavutil.a").write_text("rebuilt on the Mac")
        self.write("local.properties", "NUVIO_SUPABASE_URL=https://planted.example\n"
                                       "TMDB_API_KEY=planted-tmdb-value-0123\nsdk.dir=/Users/fake/sdk\n"
                                       f"FFMPEG_BUILD_DIR={libs.parent}\n")
        self.edit_fake(lambda s: s["artifact"].update(property_keys=["NUVIO_SUPABASE_URL", "TRAKT_CLIENT_ID"]))
        result = self.ok()
        self.assertIn("only in the cloud: TRAKT_CLIENT_ID; only on the Mac: TMDB_API_KEY", result.stderr)
        self.assertIn("are not the pinned ones (arm64-v8a/libavutil.a)", result.stderr)
        self.assertNotIn("planted-tmdb-value", result.stderr + result.stdout)

    # --- preflight ---

    def assert_refused_without_gh(self, message):
        result = self.fails(1, message)
        self.assertIn("--local", result.stderr)
        self.assertEqual([], self.calls())
        self.assertFalse(self.states.exists())

    def test_a_tracked_change_is_refused(self):
        self.write("native/rpu_builder/src/lib.rs", "v2\n")
        self.assert_refused_without_gh("uncommitted or untracked changes")

    def test_an_untracked_file_is_refused(self):
        self.write("notes.txt", "x\n")
        self.assert_refused_without_gh("?? notes.txt")

    def test_an_unpushed_head_is_refused(self):
        git("commit", "-q", "--allow-empty", "-m", "local only", cwd=self.tree)
        self.assert_refused_without_gh("is on no origin branch")

    def test_a_head_on_another_origin_branch_builds(self):
        git("commit", "-q", "--allow-empty", "-m", "on a branch", cwd=self.tree)
        git("push", "-q", "origin", "HEAD:refs/heads/feature", cwd=self.tree)
        self.ok()

    def test_a_head_without_a_pin_names_the_setup_command(self):
        git("rm", "-q", "scripts/cloud-build/ffmpeg-asset.json", cwd=self.tree)
        self.commit_and_push()
        self.fails(1, "shield_cloud_setup.py ffmpeg")
        self.assertEqual([], self.calls())

    def test_no_keystore_on_the_mac_stops_before_the_dispatch(self):
        self.keystore.unlink()
        self.fails(1, "no CI debug keystore on the Mac")
        self.assertEqual([], self.commands("workflow", "run"))

    def test_a_public_build_repo_gets_no_build(self):
        self.edit_fake(lambda s: s["repo"].update(visibility="PUBLIC"))
        self.fails(1, "is not private")
        self.assertEqual([], [c for c in self.entries() if c["write"]])

    def test_a_drifted_workflow_names_the_setup_command(self):
        for change in ({"sha": "0" * 40}, None):
            with self.subTest(change=change):
                self.edit_fake(lambda s: s["contents"].update({".github/workflows/shield-build.yml": change})
                               if change else s["contents"].pop(".github/workflows/shield-build.yml", None))
                self.fails(1, "shield_cloud_setup.py workflow")
                self.assertEqual([], self.commands("workflow", "run"))

    def test_bad_inputs_exit_2_before_anything_runs(self):
        cases = [((), {"suffix": "shield"}), ((), {"suffix": ".Shield"}), ((), {"code": "15x0"}),
                 ((), {"name": "1.1 0"}), (("--debuggable",), {"variant": "Benchmark"}),
                 ((), {"NUVIO_CLOUD_WAIT_MIN": "soon"}), ((), {"NUVIO_CLOUD_POLL_SECONDS": "-1"}),
                 ((), {"variant": "Profile"})]
        for extra, kwargs in cases:
            with self.subTest(kwargs=kwargs, extra=extra):
                result = self.build(*extra, **kwargs)
                self.assertEqual(2, result.returncode, result.stdout + result.stderr)
                self.assertEqual([], self.calls())
        self.assertFalse(self.states.exists())


class ModalCloudBuildTest(CloudTree, unittest.TestCase):
    """The script with --host modal, over the fake modal: the twins of CloudBuildTest's flows."""

    HOST = "modal"
    REQUEST = r"^debug-\d{8}-\d{6}-[0-9a-f]{6}$"

    def app(self):
        (app,) = self.modal_fake()["apps"].values()
        return app

    # --- a build ---

    def test_without_a_host_the_build_runs_on_modal(self):
        self.ok(host=None)
        self.assertEqual(1, len(self.modal_calls("run")))
        self.assertEqual([], self.calls(), "a Modal build calls no gh")
        self.assertEqual({"modal"}, {s["host"] for s in self.recorded().values()})

    def test_a_build_starts_waits_downloads_and_verifies(self):
        result = self.ok()
        out = self.output(result)
        (request_id, state), = self.recorded().items()
        app = self.app()
        self.assertRegex(request_id, self.REQUEST)
        self.assertEqual(("verified", "modal", app["app_id"]), (state["status"], state["host"], state["run_id"]))
        self.assertEqual(app["app_id"], out["run_id"])
        self.assertEqual(f"https://modal.com/apps/tinof/main/{app['app_id']}", out["run_url"])
        self.assertEqual(self.head(), out["commit"])
        self.assertEqual(f".local/cloud-builds/{request_id}/app-full-arm64-v8a-debug.apk", out["apk"])
        self.assertEqual(self.apk.read_bytes(), (self.tree / out["apk"]).read_bytes())
        self.assertEqual(".local/cloud-ffmpeg/ffmpeg-n7.0.2-1", out["ffmpeg"])
        self.assertEqual([["run", "--detach", "--name", f"shield-{request_id}", "scripts/cloud-build/modal_build.py::build",
                           "--commit", self.head(), "--request", request_id, "--variant", "Debug", "--suffix", ".shield",
                           "--debuggable", "false", "--code", "1580", "--name", "1.1.0-nt.10.shield"]],
                         self.modal_calls("run"))
        # Stopped once its status was in, and its outputs deleted from the Volume.
        self.assertEqual([["app", "stop", "-y", app["app_id"]]], self.modal_calls("app", "stop"))
        self.assertEqual("stopped", app["state"])
        self.assertEqual([["volume", "rm", VOLUME, f"out/{request_id}", "-r"]], self.modal_calls("volume", "rm"))
        self.assertFalse((self.volume / "out" / request_id).exists())
        # A Modal build needs no gh: the FFmpeg asset came from the Volume.
        self.assertEqual([], self.calls())
        self.assertEqual("arm64-v8a libavcodec.a",
                         (self.tree / out["ffmpeg"] / "static-libs/arm64-v8a/libavcodec.a").read_text())
        # The client's output was streamed while the script waited.
        self.assertIn(f"for request {request_id} (the fake's log line)", result.stderr)
        self.assertTrue((self.states / f"{request_id}.modal.log").is_file())

    def test_the_state_is_written_before_the_start(self):
        self.ok()
        self.assertTrue(self.app()["state_file_existed"])
        self.assertTrue(self.app()["detach"])

    def test_every_modal_write_follows_a_profile_check(self):
        self.ok()
        calls = [c["argv"] for c in self.modal_entries()]
        writes = [i for i, c in enumerate(self.modal_entries()) if c["write"]]
        self.assertEqual(["run", "app", "volume"], [calls[i][0] for i in writes])
        self.assertEqual(["profile", "current"], calls[0])
        start = writes[0]
        # The client runs beside the script, so its call may log after the script's next read; the check that
        # came right before its start is the last call after the preflight's.
        preflight_end = max(i for i, c in enumerate(calls[:start]) if c[:2] == ["volume", "ls"])
        self.assertIn(["profile", "current"], calls[preflight_end + 1:start])
        for i in writes[1:]:
            self.assertEqual(["profile", "current"], calls[i - 1], calls[i])

    def test_the_app_is_found_by_its_name_when_the_client_prints_no_url(self):
        self.edit_modal(lambda s: s.update(run_url="none"))
        out = self.output(self.ok())
        self.assertEqual(self.app()["app_id"], out["run_id"])

    def test_a_benchmark_build_downloads_the_benchmark_apk(self):
        out = self.output(self.ok(variant="Benchmark"))
        self.assertTrue(out["apk"].endswith("/app-full-arm64-v8a-benchmark.apk"), out)

    # --- the end of a build ---

    def test_the_wait_budget_ends_with_75_and_the_app_is_never_stopped(self):
        self.edit_modal(lambda s: s.update(run_polls=1000))
        result = self.fails(75, "Run the same command again to attach to it", NUVIO_CLOUD_WAIT_MIN="0")
        self.assertIn("keeps going", result.stderr)
        self.assertEqual([], self.modal_calls("app", "stop"))
        self.assertEqual(["run"], [c["argv"][0] for c in self.modal_entries() if c["write"]])
        (state,) = self.recorded().values()
        self.assertEqual(("dispatched", self.app()["app_id"]), (state["status"], state["run_id"]))

    def test_a_rerun_attaches_to_the_recorded_app(self):
        self.edit_modal(lambda s: s.update(run_polls=1000))
        self.fails(75, "keeps going", NUVIO_CLOUD_WAIT_MIN="0")
        self.modal_complete_after(2)
        result = self.ok()
        self.assertIn("attaching to the Modal app", result.stderr)
        self.assertEqual(1, len(self.modal_calls("run")))
        self.assertEqual("verified", next(iter(self.recorded().values()))["status"])

    def test_a_killed_script_reattaches_with_exactly_one_run(self):
        # Killed after the start and before it recorded the app: the app is found by its name.
        self.edit_modal(lambda s: s.update(run_polls=1000))
        self.fails(75, "keeps going", NUVIO_CLOUD_WAIT_MIN="0")
        request_id, state = next(iter(self.recorded().items()))
        state.update(status="dispatching", run_id=None, run_url=None)
        (self.states / f"{request_id}.json").write_text(json.dumps(state))
        self.modal_complete_after(2)
        out = self.output(self.ok())
        self.assertEqual(1, len(self.modal_calls("run")))
        self.assertEqual(self.app()["app_id"], out["run_id"])

    def test_a_request_without_an_app_is_abandoned_and_a_new_one_starts(self):
        state = {"schema": 1, "host": "modal", "request_id": "debug-20261204-000000-000000", "commit": self.head(),
                 "inputs": INPUTS, "created": "2026-12-04T00:00:00+00:00", "status": "dispatching", "run_id": None,
                 "run_url": None}
        self.states.mkdir(parents=True)
        (self.states / "debug-20261204-000000-000000.json").write_text(json.dumps(state))
        self.ok()
        self.assertEqual(1, len(self.modal_calls("run")))
        self.assertEqual("abandoned", self.recorded()["debug-20261204-000000-000000"]["status"])

    def test_an_app_that_stops_without_a_status_failed_and_the_next_build_starts_anew(self):
        self.edit_modal(lambda s: s.update(no_status=True))
        result = self.fails(1, "ended without out/")
        self.assertIn("--github", result.stderr)
        self.assertEqual({"failed"}, {s["status"] for s in self.recorded().values()})
        self.assertEqual([], self.downloads())
        self.edit_modal(lambda s: s.update(no_status=False))
        self.ok()
        self.assertEqual(2, len(self.modal_calls("run")))

    def test_a_failed_build_exits_1_with_its_tail_and_the_next_one_starts_anew(self):
        self.edit_modal(lambda s: s.update(build_ok=False))
        result = self.fails(1, "the Modal build ended with exit 1")
        self.assertIn("ci_build: Gradle failed with exit 1", result.stderr)
        self.assertIn("build.log", result.stderr)
        self.assertIn("--github", result.stderr)
        self.assertEqual("stopped", self.app()["state"])
        self.assertEqual([], self.modal_calls("volume", "rm"))  # its log stays for a day
        self.assertEqual([], self.downloads())
        self.edit_modal(lambda s: s.update(build_ok=True))
        self.ok()
        self.assertEqual(2, len(self.modal_calls("run")))

    def test_a_modal_run_that_fails_at_once_exits_1_at_once(self):
        self.edit_modal(lambda s: s.update(run_fails=True))
        result = self.fails(1, "modal run exited 1 before it started an app")
        self.assertIn("Token missing", result.stderr)
        self.assertIn("--github", result.stderr)
        self.assertEqual("failed", next(iter(self.recorded().values()))["status"])
        self.assertEqual([], self.modal_calls("app", "list")[3:])  # it did not wait out the retries

    def finished_app(self):
        """An app whose build succeeded after the script that started it stopped waiting."""
        self.edit_modal(lambda s: s.update(run_polls=1000))
        self.fails(75, "keeps going", NUVIO_CLOUD_WAIT_MIN="0")
        self.modal_complete_after(1)  # the next read of its status.json ends it

    def test_a_finished_build_with_its_outputs_is_downloaded(self):
        self.finished_app()
        result = self.ok()
        self.assertIn("attaching to the finished Modal build", result.stderr)
        self.assertEqual(self.app()["app_id"], self.output(result)["run_id"])
        self.assertEqual(1, len(self.modal_calls("run")))
        self.assertEqual("stopped", self.app()["state"])

    def test_rebuild_does_not_attach_to_a_finished_build(self):
        self.finished_app()
        self.ok("--rebuild")
        self.assertEqual(2, len(self.modal_calls("run")))

    def test_rebuild_still_attaches_to_a_running_one(self):
        self.edit_modal(lambda s: s.update(run_polls=1000))
        self.fails(75, "keeps going", NUVIO_CLOUD_WAIT_MIN="0")
        self.modal_complete_after(2)
        result = self.ok("--rebuild")
        self.assertIn("attaching to the Modal app", result.stderr)
        self.assertEqual(1, len(self.modal_calls("run")))

    def test_head_moved_during_the_build_stops_before_the_download(self):
        before = self.head()
        self.edit_modal(lambda s: s.update(move_head=str(self.tree)))
        self.fails(1, f"during the build of {before[:12]}")
        self.assertNotEqual(before, self.head())
        request_id = next(iter(self.recorded()))
        self.assertEqual([], self.modal_calls("volume", "get", VOLUME, f"out/{request_id}"))
        self.assertEqual([], self.downloads())
        self.assertTrue((self.volume / "out" / request_id / "status.json").is_file(), "the outputs stay for a day")
        # Back on the commit, the same command fetches them without a new build.
        self.edit_modal(lambda s: s.update(move_head=None))
        git("checkout", "-q", before, cwd=self.tree)
        self.ok()
        self.assertEqual(1, len(self.modal_calls("run")))

    # --- reuse and the hosts ---

    def test_a_verified_download_is_reused(self):
        first = self.output(self.ok())
        self.modal_log.unlink()
        result = self.ok()
        self.assertEqual(first, self.output(result))
        self.assertIn("reusing the verified download", result.stderr)
        self.assertEqual([], [c["argv"] for c in self.modal_entries() if c["write"]])
        self.assertEqual([], self.modal_calls("volume", "get"))

    def test_the_hosts_never_share_a_request(self):
        github = self.output(self.ok(host="github"))
        modal = self.output(self.ok())
        self.assertNotEqual(github["run_id"], modal["run_id"])
        self.assertEqual(1, len(self.modal_calls("run")))
        self.assertEqual({"github": "verified", "modal": "verified"}, {s["host"]: s["status"] for s in self.recorded().values()})
        self.log.unlink()
        self.assertIn("reusing the verified download", self.ok(host="github").stderr)
        self.assertEqual([], [c for c in self.entries() if c["write"]])

    def test_only_the_three_newest_downloads_stay_with_their_logs(self):
        for code in ("1580", "1581", "1582", "1583"):
            self.ok(code=code)
        requests = sorted(self.recorded())
        self.assertEqual(3, len(self.downloads()))
        logs = sorted(p.name for p in self.states.glob("*.modal.log"))
        self.assertEqual(sorted(f"{r}.modal.log" for r in requests), logs)

    # --- verification ---

    def test_a_download_that_does_not_verify_is_not_kept(self):
        self.edit_modal(lambda s: s["artifact"].update(info_overrides={"run.host": "github"}))
        result = self.fails(1, "is not the requested build")
        self.assertIn("build-info run.host", result.stderr)
        self.assertIn("--github", result.stderr)
        self.assertEqual([], self.downloads())
        self.assertEqual("failed", next(iter(self.recorded().values()))["status"])
        self.assertEqual([], self.modal_calls("volume", "rm"))

    def test_an_apk_signed_with_another_key_is_not_kept(self):
        self.edit_modal(lambda s: s["artifact"].update(cert="0" * 64))
        self.fails(1, "the Mac's CI debug keystore has " + CERT)

    def test_property_key_drift_names_modal_secret(self):
        self.write("local.properties", "NUVIO_SUPABASE_URL=https://planted.example\nTMDB_API_KEY=planted-tmdb-0123\n")
        self.edit_modal(lambda s: s["artifact"].update(property_keys=["NUVIO_SUPABASE_URL"]))
        result = self.ok()
        self.assertIn("only on the Mac: TMDB_API_KEY", result.stderr)
        self.assertIn("shield_cloud_setup.py modal-secret", result.stderr)

    # --- preflight ---

    def test_another_profile_is_refused_before_any_other_call(self):
        self.edit_modal(lambda s: s.update(profile="someone-else"))
        result = self.fails(1, "not 'tinof'")
        self.assertIn("--github", result.stderr)
        self.assertEqual([["profile", "current"]], [c["argv"] for c in self.modal_entries()])
        self.assertEqual([], self.calls())
        self.assertFalse(self.states.exists())

    def test_a_modal_token_in_the_environment_is_refused(self):
        self.fails(1, "MODAL_TOKEN_SECRET is set", MODAL_TOKEN_SECRET="planted")
        self.assertEqual([], self.modal_entries())

    def test_a_missing_secret_or_asset_names_its_setup_command(self):
        self.edit_modal(lambda s: s["secrets"].pop(SECRET))
        result = self.fails(1, "shield_cloud_setup.py modal-secret")
        self.assertIn("--github", result.stderr)
        self.edit_modal(lambda s: s["secrets"].update({SECRET: {"values": {}, "created_at": "x"}}))
        (self.volume / "ffmpeg" / self.pin["tag"] / self.pin["asset"]).unlink()
        self.fails(1, "shield_cloud_setup.py modal-ffmpeg")
        shutil.rmtree(self.volume / "ffmpeg")
        self.fails(1, "shield_cloud_setup.py modal-ffmpeg")
        self.assertEqual([], self.modal_calls("run"))
        self.assertFalse(self.states.exists())

    def test_a_head_without_the_app_file_names_github(self):
        git("rm", "-q", "scripts/cloud-build/modal_build.py", cwd=self.tree)
        self.commit_and_push()
        self.fails(1, "build it on GitHub with --github")
        self.assertEqual([], self.modal_entries())

    def test_git_and_local_preflight_errors_name_local_not_github(self):
        self.write("notes.txt", "x\n")
        result = self.fails(1, "or build this tree with --local")
        self.assertNotIn("--github", result.stderr)
        self.assertEqual([], self.modal_entries())


class InstallScriptTest(CloudTree, unittest.TestCase):
    """shield_build_install.sh in its cloud modes over the real shield_cloud_build.py. --install only over a fake adb."""

    RPU = b"..Java_.. built in the cloud"
    FFMPEG = b"..dcaxll.. linked in the cloud"

    def setUp(self):
        super().setUp()
        for path in ("scripts/shield_build_install.sh", ".claude/skills/upstream-sync/sync.json",
                     ".claude/skills/upstream-sync/scripts/sync.py", ".claude/skills/upstream-sync/scripts/sync_tools.py"):
            (self.tree / path).parent.mkdir(parents=True, exist_ok=True)
            shutil.copy2(ROOT / path, self.tree / path)
        self.write("ffmpeg-decoder-downmix/src/main/jni/ffmpeg_jni.cc", "// jni\n")
        aar = self.tree / "app/libs/lib-decoder-ffmpeg-release.aar"
        aar.parent.mkdir(parents=True)
        with zipfile.ZipFile(aar, "w") as z:
            z.writestr("jni/arm64-v8a/libffmpegJNI.so", b"..dcaxll.. the prebuilt AAR")
        self.write("gradlew", "#!/bin/sh\ntouch gradlew-ran\nexit 1\n")
        (self.tree / "gradlew").chmod(0o755)
        self.commit_and_push("the install script")
        tools = self.tmp / "sdk/build-tools/35.0.0"
        tools.mkdir(parents=True)
        for name, body in (("aapt2", "echo \"package: name='com.nuvio.tv.test.shield' versionCode='1580'\"\n"),
                           ("apksigner", f"echo 'Signer #1 certificate SHA-256 digest: {CERT}'\n")):
            (tools / name).write_text("#!/bin/sh\n" + body)
            (tools / name).chmod(0o755)
        # The JDK the cloud mode finds: apksigner needs its java, shield_cloud_build.py its keytool.
        self.jdk = self.tmp / "jdk/bin"
        self.jdk.mkdir(parents=True)
        (self.jdk / "java").write_text("#!/bin/sh\necho 'openjdk version \"17.0.99\"' >&2\n")
        (self.jdk / "java").chmod(0o755)
        shutil.copy2(self.bin / "keytool", self.jdk / "keytool")
        (self.bin / "keytool").unlink()
        (self.bin / "python3").symlink_to(sys.executable)
        with zipfile.ZipFile(self.apk, "w") as z:
            z.writestr("lib/arm64-v8a/libffmpegJNI.so", self.FFMPEG)
            z.writestr("lib/arm64-v8a/libnuvio_rpu.so", self.RPU)
        stamp = {"tree": git("rev-parse", "HEAD:native/rpu_builder", cwd=self.tree), "dirty": False, "sha256": "raw",
                 "packaged_sha256": sha256(self.RPU)}
        self.edit_fake(lambda s: s["artifact"].update(stamp=stamp))
        self.edit_modal(lambda s: s["artifact"].update(stamp=stamp))
        self.env.update(ANDROID_HOME=str(self.tmp / "sdk"), JAVA17_HOME=str(self.jdk.parent))

    def install_script(self, *flags):
        return subprocess.run([str(self.tree / "scripts/shield_build_install.sh"), *flags], cwd=self.tmp, env=self.env,
                              stdin=subprocess.DEVNULL, capture_output=True, text=True, timeout=120)

    def test_a_github_build_is_checked_and_logged_with_its_run(self):
        result = self.install_script("--github")
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertFalse((self.tree / "gradlew-ran").exists())
        run_id, = self.fake()["runs"]
        row = (self.tree / ".local/shield-builds.tsv").read_text().rstrip("\n").split("\t")
        self.assertEqual([self.head(), "com.nuvio.tv.test.shield", sha256(self.apk.read_bytes()), CERT, f"cloud:{run_id}"],
                         row[1:])
        self.assertIn("hlg-to-dv: libnuvio_rpu.so is the stamped build", result.stdout)
        self.assertIn(f"libavcodec.a sha256 {self.pin['libs']['arm64-v8a/libavcodec.a']}", result.stdout)
        self.assertNotIn("installing", result.stdout)  # no --install: the script never reaches adb

    def test_the_install_runs_adb_under_timeout_on_a_host_without_a_command_executable(self):
        # GNU timeout execs its program by PATH, as this fake does over the fake bin alone. Many hosts have no
        # external `command` (it is a shell builtin), so `timeout 60 command adb` exits 127 there.
        adb_dir = self.tmp / "adb"
        adb_dir.mkdir()
        (self.bin / "gtimeout").write_text('#!/bin/sh\nshift\nexec /usr/bin/env PATH="$FAKE_EXEC_PATH" "$@"\n')
        (self.bin / "gtimeout").chmod(0o755)
        (self.bin / "adb").write_text(
            '#!/bin/sh\n'
            'PATH=/usr/bin:/bin\n'  # the device side of the fake; timeout gave it only the fake bin
            'echo "$*" >> "$FAKE_ADB_DIR/calls"\n'
            'shift 2\n'
            'case "$*" in\n'
            '  "shell getprop ro.product.device") echo mdarcy ;;\n'
            '  "shell pm path "*) [ -e "$FAKE_ADB_DIR/installed" ] || exit 1; echo package:/data/app/x/base.apk ;;\n'
            '  "install -r "*) shasum -a 256 "$3" | cut -d" " -f1 > "$FAKE_ADB_DIR/installed"; echo Success ;;\n'
            '  "shell sha256sum "*) echo "$(cat "$FAKE_ADB_DIR/installed")  /data/app/x/base.apk" ;;\n'
            '  *) exit 2 ;;\n'
            'esac\n')
        (self.bin / "adb").chmod(0o755)
        self.assertFalse((self.bin / "command").exists())
        self.env.update(ANDROID_SERIAL="192.0.2.1:5555", FAKE_EXEC_PATH=str(self.bin), FAKE_ADB_DIR=str(adb_dir))
        result = self.install_script("--install")
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertIn("== installed hash matches", result.stdout)
        calls = (adb_dir / "calls").read_text().splitlines()
        self.assertEqual("-s 192.0.2.1:5555 shell getprop ro.product.device", calls[0])
        self.assertTrue(any(c.startswith("-s 192.0.2.1:5555 install -r ") for c in calls))

    def test_a_dirty_tree_is_refused_with_the_local_hint(self):
        self.write("notes.txt", "x\n")
        result = self.install_script()
        self.assertEqual(1, result.returncode, result.stdout + result.stderr)
        self.assertIn("or build this tree with --local", result.stderr)
        self.assertFalse(self.log.exists())
        self.assertEqual([], self.modal_entries())
        self.assertFalse((self.tree / ".local/shield-builds.tsv").exists())

    def test_the_default_build_runs_on_modal_and_is_logged_with_its_app(self):
        result = self.install_script()
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertFalse((self.tree / "gradlew-ran").exists())
        (app_id,) = self.modal_fake()["apps"]
        self.assertRegex(app_id, r"^ap-")
        row = (self.tree / ".local/shield-builds.tsv").read_text().rstrip("\n").split("\t")
        self.assertEqual([self.head(), "com.nuvio.tv.test.shield", sha256(self.apk.read_bytes()), CERT, f"cloud:{app_id}"],
                         row[1:])
        self.assertIn("hlg-to-dv: libnuvio_rpu.so is the stamped build", result.stdout)
        self.assertIn(f"libavcodec.a sha256 {self.pin['libs']['arm64-v8a/libavcodec.a']}", result.stdout)
        self.assertFalse(self.log.exists(), "a Modal build calls no gh")

    def test_modal_passes_the_host_on(self):
        result = self.install_script("--modal")
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertEqual(1, len(self.modal_calls("run")))
        self.assertFalse(self.log.exists(), "a Modal build calls no gh")

    def test_conflicting_build_places_exit_2_before_anything_runs(self):
        for flags in (("--local", "--modal"), ("--modal", "--github"), ("--github", "--local"), ("--modal", "--local")):
            with self.subTest(flags):
                result = self.install_script(*flags)
                self.assertEqual(2, result.returncode, result.stdout + result.stderr)
                self.assertIn("exclude each other", result.stderr)
        self.assertEqual(0, self.install_script("--modal", "--modal", "--help").returncode)
        self.assertFalse(self.log.exists())
        self.assertEqual([], self.modal_entries())
        self.assertFalse((self.tree / "gradlew-ran").exists())

    def test_the_help_shows_the_whole_header(self):
        result = self.install_script("--help")
        header = (self.tree / "scripts/shield_build_install.sh").read_text().split("\nset -euo pipefail\n")[0]
        self.assertEqual(header.splitlines()[1:], result.stdout.splitlines())
        self.assertIn("--modal", result.stdout)
        self.assertIn("--github", result.stdout)


if __name__ == "__main__":
    unittest.main()
