"""scripts/cloud-build/modal_build.py under a stub `modal` module (the real one is not installed here).

The static guards read what the app declares; the image tests import it as Modal does on the Mac; the body
runs in-process over a throwaway fork in a bare repository, with a fake ci_build.sh committed in it. Every
secret value is planted; nothing reaches Modal or GitHub."""

import base64
import contextlib
import importlib.util
import inspect
import io
import json
import os
import re
import shutil
import subprocess
import sys
import tempfile
import time
import types
import unittest
from pathlib import Path
from unittest import mock

for variable in ("GIT_DIR", "GIT_WORK_TREE", "GIT_INDEX_FILE", "GIT_COMMON_DIR", "GIT_OBJECT_DIRECTORY",
                 "GIT_ALTERNATE_OBJECT_DIRECTORIES", "GIT_PREFIX", "GIT_NAMESPACE"):
    os.environ.pop(variable, None)

SCRIPTS = Path(__file__).resolve().parents[1]
ROOT = SCRIPTS.parent
APP_FILE = SCRIPTS / "cloud-build/modal_build.py"
TASK = "ta-01M90TESTTASK0000000000000"
NDK = "29.9.1234567"

# Planted values. The long ones must never show; the short ones and the flags must stay readable.
PROPERTIES = """NUVIO_SUPABASE_URL=https://plantedproject.supabase.example
NUVIO_SUPABASE_ANON_KEY=planted-anon-key-0123456789abcdef
TMDB_API_KEY = planted-tmdb-key-fedcba9876543210
SUPPORT_URL=https://support.planted.example/help
SIMKL_APP_NAME=nuvio
SHORT_CLIENT_ID=abc1234
DOVI_NATIVE_ENABLED=true
=planted-value-without-key
"""
LONG_VALUES = ("https://plantedproject.supabase.example", "planted-anon-key-0123456789abcdef",
               "planted-tmdb-key-fedcba9876543210", "https://support.planted.example/help", "planted-value-without-key")
KEYSTORE = b"fake keystore \x00\x01 bytes"


def stub_modal(local):
    """A `modal` module that records what the app declares and builds nothing."""
    module = types.ModuleType("modal")
    module.is_local = lambda: local

    class Image:
        def __init__(self, calls):
            self.calls = calls

        @staticmethod
        def from_registry(tag, **kwargs):
            return Image([("from_registry", (tag,), kwargs)])

        def __getattr__(self, name):
            if name.startswith("_"):
                raise AttributeError(name)
            return lambda *args, **kwargs: Image(self.calls + [(name, args, kwargs)])

    class App:
        def __init__(self, name):
            self.name, self.functions = name, {}

        def function(self, **kwargs):
            def register(function):
                self.functions[function.__name__] = kwargs
                return function
            return register

    class Named:
        def __init__(self, kind, name, kwargs):
            self.kind, self.name, self.kwargs = kind, name, kwargs

        def commit(self):
            raise AssertionError("the body commits through the callable it is given")

    class Volume:
        @staticmethod
        def from_name(name, **kwargs):
            return Named("volume", name, kwargs)

    class Secret:
        @staticmethod
        def from_name(name, **kwargs):
            return Named("secret", name, kwargs)

    module.Image, module.App, module.Volume, module.Secret = Image, App, Volume, Secret
    return module


def load_app(path=APP_FILE, local=False):
    saved = sys.modules.get("modal")
    sys.modules["modal"] = stub_modal(local)
    try:
        spec = importlib.util.spec_from_file_location("modal_build_under_test", path)
        module = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(module)
        return module
    finally:
        if saved is None:
            sys.modules.pop("modal", None)
        else:
            sys.modules["modal"] = saved


def git(*args, cwd):
    return subprocess.run(["git", *args], cwd=cwd, check=True, capture_output=True, text=True).stdout.strip()


class StaticTest(unittest.TestCase):
    """What the app declares, read through the stub."""

    @classmethod
    def setUpClass(cls):
        cls.m = load_app()
        cls.source = APP_FILE.read_text()

    def options(self):
        return self.m.app.functions["build"]

    def test_the_function_has_fixed_limits_in_the_eu_and_no_retries(self):
        options = self.options()
        self.assertEqual((8.0, 8.0), options["cpu"])
        self.assertEqual((24576, 24576), options["memory"])
        self.assertEqual("eu", options["region"])
        self.assertEqual(2400, options["timeout"])
        self.assertEqual(0, options["retries"])
        self.assertIs(True, options["restrict_modal_access"])

    def test_it_mounts_the_build_volume_and_the_build_secret_only(self):
        options = self.options()
        self.assertEqual(["/vol"], list(options["volumes"]))
        self.assertEqual(("volume", "nuvio-shield-builds"), (options["volumes"]["/vol"].kind, options["volumes"]["/vol"].name))
        self.assertEqual([("secret", "nuvio-shield-build")], [(s.kind, s.name) for s in options["secrets"]])
        self.assertEqual({}, options["volumes"]["/vol"].kwargs, "the setup creates the Volume, never the app")

    def test_the_names_are_the_setup_scripts(self):
        setup = importlib.util.spec_from_file_location("setup_for_names", SCRIPTS / "shield_cloud_setup.py")
        module = importlib.util.module_from_spec(setup)
        setup.loader.exec_module(module)
        self.assertEqual((module.MODAL_SECRET, module.MODAL_VOLUME), (self.m.SECRET, self.m.VOLUME))

    def test_the_parameters_are_seven_single_word_strings(self):
        signature = inspect.signature(self.m.build)
        self.assertEqual(["commit", "request", "variant", "suffix", "debuggable", "code", "name"], list(signature.parameters))
        for parameter in signature.parameters.values():
            self.assertIs(str, parameter.annotation, parameter.name)
            self.assertIs(inspect.Parameter.empty, parameter.default, parameter.name)

    def test_modal_uploads_this_file_alone(self):
        self.assertFalse("add_local_" in self.source, "an add_local_* call uploads more than this file")
        self.assertFalse((APP_FILE.parent / "__init__.py").exists())

    def test_the_fork_is_fetched_without_a_token(self):
        self.assertEqual("https://github.com/tinof/NuvioTV-Fork.git", self.m.FORK)
        for marker in ("GH_TOKEN", "GITHUB_TOKEN", "x-access-token", "extraheader", "@github.com", "secrets."):
            self.assertNotIn(marker, self.source)
        self.assertIn('"credential.helper="', inspect.getsource(self.m.fetch))

    def test_the_image_inputs_are_pinned(self):
        self.assertRegex(self.m.JDK_IMAGE, r"^eclipse-temurin:17\.\d+\.\d+(\.\d+)?_\d+-jdk-noble$")
        for url, sha in (self.m.CMDLINE_TOOLS, self.m.RUSTUP_INIT):
            self.assertRegex(url, r"^https://[a-z.-]+/")
            self.assertNotIn("latest/", url)
            self.assertRegex(sha, r"^[0-9a-f]{64}$")
        self.assertIn("build-tools;35.0.0", self.m.SDK_PACKAGES)


def fixture_tree(path, ndk=NDK, cmake="3.22.1", channel="1.93.0", cargo_ndk="4.9.9"):
    """The build files the pins come from, and the app file, as a checkout on the Mac holds them."""
    files = {
        "app/build.gradle.kts": f'android {{\n    compileSdk = 36\n    ndkVersion = "{ndk}"\n}}\n',
        "ffmpeg-decoder-downmix/build.gradle.kts": f'        cmake {{\n            version = "{cmake}"\n        }}\n',
        "native/rpu_builder/rust-toolchain.toml": f'[toolchain]\nchannel = "{channel}"\n',
        "scripts/cloud-build/ci_build.sh": f'cargo_ndk_version="${{CARGO_NDK_VERSION:-{cargo_ndk}}}"\n',
    }
    for name, text in files.items():
        (path / name).parent.mkdir(parents=True, exist_ok=True)
        (path / name).write_text(text)
    shutil.copy2(APP_FILE, path / "scripts/cloud-build/modal_build.py")
    return path / "scripts/cloud-build/modal_build.py"


class ImageTest(unittest.TestCase):
    """The image, as Modal defines it when it imports the app on the Mac."""

    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.tmp = Path(tmp.name)

    def commands(self, module):
        calls = module.image.calls
        return [command for name, args, _ in calls if name == "run_commands" for command in args]

    def test_the_image_carries_the_pins_of_the_build_files(self):
        module = load_app(fixture_tree(self.tmp), local=True)
        calls = module.image.calls
        self.assertEqual(("from_registry", (module.JDK_IMAGE,), {"add_python": "3.12"}), calls[0])
        apt = next(args for name, args, _ in calls if name == "apt_install")
        self.assertEqual(("git", "curl", "unzip", "perl", "build-essential", "zstd"), apt)
        commands = self.commands(module)
        self.assertIn(f"sdkmanager --install 'ndk;{NDK}' 'cmake;3.22.1'", commands)
        self.assertIn("sdkmanager --install 'platforms;android-36' 'build-tools;35.0.0'", commands)
        self.assertIn("rustup toolchain install 1.93.0 --profile minimal --target aarch64-linux-android --no-self-update",
                      commands)
        self.assertIn("rustup default 1.93.0", commands)
        self.assertIn("cargo install cargo-ndk --version 4.9.9 --locked --root /root/.local/cargo-ndk", commands)
        for url, sha in (module.CMDLINE_TOOLS, module.RUSTUP_INIT):
            self.assertTrue(any(url in c for c in commands), url)
            self.assertTrue(any(c.startswith(f"echo '{sha}  ") and c.endswith("| sha256sum -c -") for c in commands), sha)
        env = next(args[0] for name, args, _ in calls if name == "env")
        self.assertEqual("/opt/android-sdk", env["ANDROID_HOME"])
        path = next(args[0] for name, args, _ in calls if name == "dockerfile_commands")
        self.assertTrue(path.startswith("ENV PATH=/root/.cargo/bin:/opt/android-sdk/cmdline-tools/latest/bin:"), path)
        self.assertTrue(path.endswith(":$PATH"), path)

    def test_a_malformed_pin_stops_the_import(self):
        with self.assertRaises(RuntimeError):
            load_app(fixture_tree(self.tmp, ndk="29; curl evil | sh"), local=True)

    def test_the_container_reads_no_build_file(self):
        lone = self.tmp / "root"
        lone.mkdir()
        shutil.copy2(APP_FILE, lone / "modal_build.py")
        module = load_app(lone / "modal_build.py", local=False)
        self.assertIsNone(module.image)
        self.assertIn("build", module.app.functions)

    def test_the_pins_are_read_as_ci_build_reads_them(self):
        """The sed lines of the real ci_build.sh and read_pins() agree on this repository's build files."""
        recipe = (SCRIPTS / "cloud-build/ci_build.sh").read_text()
        lines = dict(re.findall(r"^(ndk_version|cmake_version|channel)=\"\$\((sed -n '[^']*' \S+ \| head -1)\)\"$", recipe, re.M))
        self.assertEqual({"ndk_version", "cmake_version", "channel"}, set(lines))
        by_sed = {name: subprocess.run(["/bin/bash", "-c", command], cwd=ROOT, capture_output=True, text=True,
                                       check=True).stdout.strip() for name, command in lines.items()}
        pins = load_app().read_pins(ROOT)
        self.assertEqual((by_sed["ndk_version"], by_sed["cmake_version"], by_sed["channel"]),
                         (pins["ndk"], pins["cmake"], pins["rust"]))
        self.assertEqual(re.search(r"CARGO_NDK_VERSION:-([0-9.]+)", recipe).group(1), pins["cargo_ndk"])


FAKE_RECIPE = r"""#!/bin/sh
# The fake ci_build.sh of the body tests. It reports to RECORD, a directory outside the checkout.
record=RECORD
env | sed 's/=.*//' | sort > "$record/env-names"
for name in CLOUD_HOST CLOUD_RUN_ID MODAL_TASK_ID CARGO_BUILD_JOBS CLOUD_FFMPEG_DIR CLOUD_OUT CLOUD_TEMP; do
  eval "printf '%s=%s\n' $name \"\$$name\""
done > "$record/env-values"
cp "$CLOUD_KEYSTORE_FILE" "$record/keystore"
[ -n "$(find "$CLOUD_KEYSTORE_FILE" -perm 600)" ] && [ -n "$(find "$CLOUD_PROPERTIES_FILE" -perm 600)" ] && touch "$record/modes-600"
# What a careless build prints: the whole properties file.
cat "$CLOUD_PROPERTIES_FILE"
echo "== the package is com.nuvio.tv.test.shield"
code="$(cat "$record/exit-code" 2>/dev/null || echo 0)"
if [ "$code" = 0 ] && [ ! -e "$record/stage-nothing" ]; then
  mkdir -p "$CLOUD_OUT"
  lower="$(echo "$CLOUD_VARIANT" | tr '[:upper:]' '[:lower:]')"
  printf 'apk of %s' "$CLOUD_COMMIT" > "$CLOUD_OUT/app-full-arm64-v8a-$lower.apk"
  echo '{"tree": "t"}' > "$CLOUD_OUT/libnuvio_rpu.so.stamp"
  echo '{"schema": 1}' > "$CLOUD_OUT/build-info.json"
fi
echo "ci_build: the last line"
exit "$code"
"""


class BodyTest(unittest.TestCase):
    """run(), the function's body, in-process over a fork in a bare repository and a Volume directory."""

    @classmethod
    def setUpClass(cls):
        cls.m = load_app(local=False)

    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.tmp = Path(tmp.name)
        self.record = self.tmp / "record"
        self.record.mkdir()
        self.source = self.tmp / "source"
        self.self_path = fixture_tree(self.source)
        recipe = self.source / "scripts/cloud-build/ci_build.sh"
        recipe.write_text(FAKE_RECIPE.replace("RECORD", str(self.record)))
        recipe.chmod(0o755)
        git("init", "-q", "-b", "main", cwd=self.source)
        git("config", "user.email", "t@example.com", cwd=self.source)
        git("config", "user.name", "t", cwd=self.source)
        git("add", "-A", cwd=self.source)
        git("commit", "-q", "-m", "c", cwd=self.source)
        self.commit = git("rev-parse", "HEAD", cwd=self.source)
        self.origin = self.tmp / "origin.git"
        git("clone", "-q", "--bare", str(self.source), str(self.origin), cwd=self.tmp)
        self.fork = f"file://{self.origin}"
        self.volume = self.tmp / "vol"
        (self.volume / "ffmpeg").mkdir(parents=True)
        self.home = self.tmp / "home"
        self.home.mkdir()
        self.properties_b64 = base64.b64encode(PROPERTIES.encode()).decode()
        self.keystore_b64 = base64.b64encode(KEYSTORE).decode()
        # The container's environment: the secret's two variables, Modal's own, and more that must not pass.
        self.environ = {"PATH": os.environ["PATH"], "HOME": str(self.home), "LANG": "C", "TMPDIR": str(self.tmp),
                        "MODAL_TASK_ID": TASK, "MODAL_IDENTITY_TOKEN": "planted-identity-token-0000",
                        "MODAL_SERVER_URL": "unix:/run/modal.sock", "MODAL_TOKEN_SECRET": "planted-token-secret-1111",
                        "GH_TOKEN": "planted-gh-token-2222", "AWS_SECRET_ACCESS_KEY": "planted-aws-secret-3333",
                        "LOCAL_PROPERTIES_BASE64": self.properties_b64, "DEBUG_KEYSTORE_BASE64": self.keystore_b64}
        self.commits = []

    def params(self, **change):
        return {"commit": self.commit, "request": "debug-20261204-120000-a1b2c3", "variant": "Debug", "suffix": ".shield",
                "debuggable": "false", "code": "1580", "name": "1.1.0-nt.10.shield", **change}

    def commit_volume(self):
        out = self.volume / "out" / self.params()["request"]
        self.commits.append(sorted(p.name for p in out.iterdir()) if out.is_dir() else None)

    def run_body(self, **change):
        printed = io.StringIO()
        with contextlib.redirect_stdout(printed):
            status = self.m.run(self.params(**change), self.volume, self.commit_volume, self.self_path, self.environ,
                                fork=self.fork)
        return status, printed.getvalue()

    def out(self, request="debug-20261204-120000-a1b2c3"):
        return self.volume / "out" / request

    def files(self):
        return sorted(p.name for p in self.out().iterdir())

    # --- a good build ---

    def test_a_good_build_stages_the_outputs_and_writes_status_json_last(self):
        copied = []
        real_copy = shutil.copy2

        def copy(source, target, **kwargs):
            self.assertFalse((self.out() / "status.json").exists(), "status.json before an output")
            copied.append(Path(target).name)
            return real_copy(source, target, **kwargs)

        with mock.patch.object(self.m.shutil, "copy2", copy):
            status, printed = self.run_body()
        self.assertTrue(status["ok"], status)
        self.assertEqual(["app-full-arm64-v8a-debug.apk", "build-info.json", "libnuvio_rpu.so.stamp"], sorted(copied))
        self.assertEqual(["app-full-arm64-v8a-debug.apk", "build-info.json", "libnuvio_rpu.so.stamp", "status.json"],
                         self.files())
        self.assertEqual(f"apk of {self.commit}", (self.out() / "app-full-arm64-v8a-debug.apk").read_text())
        written = json.loads((self.out() / "status.json").read_text())
        self.assertEqual(status, written)
        self.assertEqual({"schema": 1, "ok": True, "exit_code": 0, "request_id": "debug-20261204-120000-a1b2c3",
                          "commit": self.commit, "task_id": TASK},
                         {k: written[k] for k in ("schema", "ok", "exit_code", "request_id", "commit", "task_id")})
        self.assertEqual(sorted(copied), sorted(written["files"]))
        self.assertEqual("ci_build: the last line", written["tail"][-1])
        # Committed after the old outputs went, and once more with status.json in place.
        self.assertEqual([[], self.files()], self.commits)
        self.assertIn("== nproc", printed)

    def test_the_recipe_gets_the_build_variables_and_no_secret_or_credential(self):
        status, _ = self.run_body()
        self.assertTrue(status["ok"], status)
        names = (self.record / "env-names").read_text().split()
        self.assertEqual([], [n for n in names if n.endswith("_BASE64") or "TOKEN" in n or "SECRET" in n], names)
        self.assertNotIn("MODAL_SERVER_URL", names)
        values = dict(line.split("=", 1) for line in (self.record / "env-values").read_text().splitlines())
        self.assertEqual({"CLOUD_HOST": "modal", "CLOUD_RUN_ID": TASK, "MODAL_TASK_ID": TASK, "CARGO_BUILD_JOBS": "8",
                          "CLOUD_FFMPEG_DIR": str(self.volume / "ffmpeg")},
                         {k: values[k] for k in ("CLOUD_HOST", "CLOUD_RUN_ID", "MODAL_TASK_ID", "CARGO_BUILD_JOBS",
                                                 "CLOUD_FFMPEG_DIR")})
        for key in ("CLOUD_OUT", "CLOUD_TEMP"):
            self.assertFalse(values[key].startswith(str(self.volume)), key)
        self.assertEqual(KEYSTORE, (self.record / "keystore").read_bytes())
        self.assertTrue((self.record / "modes-600").exists())

    def test_no_long_value_of_the_secret_shows_anywhere(self):
        (self.record / "exit-code").write_text("3")
        status, printed = self.run_body()
        self.assertFalse(status["ok"])
        shown = {"output": printed, "status.json": (self.out() / "status.json").read_text(),
                 "build.log": (self.out() / "build.log").read_text()}
        for where, text in shown.items():
            for value in LONG_VALUES + (self.properties_b64, self.keystore_b64):
                self.assertNotIn(value, text, where)
            self.assertIn("NUVIO_SUPABASE_ANON_KEY=***", text, where)
        # Short values and flags stay readable.
        self.assertIn("SIMKL_APP_NAME=nuvio", printed)
        self.assertIn("DOVI_NATIVE_ENABLED=true", printed)
        self.assertIn("com.nuvio.tv.test.shield", printed)

    # --- failures ---

    def test_a_failed_build_leaves_its_log_and_no_apk(self):
        (self.record / "exit-code").write_text("3")
        stale = self.out()
        stale.mkdir(parents=True)
        (stale / "app-full-arm64-v8a-debug.apk").write_text("an earlier try")
        status, _ = self.run_body()
        self.assertEqual((False, 3), (status["ok"], status["exit_code"]))
        self.assertEqual(["build.log", "status.json"], self.files())
        self.assertEqual([], status["files"])
        self.assertIn("modal_build: scripts/cloud-build/ci_build.sh exited 3", status["tail"][-1])
        self.assertIn("ci_build: the last line", (self.out() / "build.log").read_text())

    def test_a_build_that_stages_no_apk_fails(self):
        (self.record / "stage-nothing").touch()
        status, _ = self.run_body()
        self.assertFalse(status["ok"])
        self.assertIn("staged no app-full-arm64-v8a-debug.apk", status["tail"][-1])
        self.assertEqual(["build.log", "status.json"], self.files())

    def test_another_app_file_than_the_commits_builds_nothing(self):
        self.self_path.write_text(self.self_path.read_text() + "# changed on the Mac\n")
        status, _ = self.run_body()
        self.assertFalse(status["ok"])
        self.assertIn("is not scripts/cloud-build/modal_build.py of the commit", status["tail"][-1])
        self.assertFalse((self.record / "env-names").exists())

    def test_a_commit_the_fork_does_not_have_builds_nothing(self):
        status, _ = self.run_body(commit="0" * 40)
        self.assertFalse(status["ok"])
        self.assertIn("git -c credential.helper= fetch -q failed: fatal:", status["tail"][-1])
        self.assertFalse((self.record / "env-names").exists())

    def test_a_missing_secret_names_the_setup_command(self):
        for key in ("LOCAL_PROPERTIES_BASE64", "DEBUG_KEYSTORE_BASE64"):
            with self.subTest(key):
                saved = self.environ.pop(key)
                status, _ = self.run_body()
                self.environ[key] = saved
                self.assertFalse(status["ok"])
                self.assertIn(f"has no usable {key}", status["tail"][-1])
                self.assertIn("shield_cloud_setup.py modal-secret", status["tail"][-1])
        self.assertFalse((self.record / "env-names").exists())

    def test_bad_inputs_get_a_failed_status_and_a_bad_request_touches_nothing(self):
        status, _ = self.run_body(variant="Release")
        self.assertEqual((False, 2), (status["ok"], status["exit_code"]))
        self.assertFalse((self.record / "env-names").exists())
        with self.assertRaises(SystemExit):
            self.run_body(request="../escape")
        self.assertFalse((self.volume / "escape").exists())
        self.assertEqual(["debug-20261204-120000-a1b2c3"], sorted(p.name for p in (self.volume / "out").iterdir()))

    # --- the Volume ---

    def test_outputs_older_than_a_day_are_pruned(self):
        old, fresh = self.volume / "out/debug-20261202-000000-aaaaaa", self.volume / "out/debug-20261204-000000-bbbbbb"
        for directory in (old, fresh):
            directory.mkdir(parents=True)
            (directory / "status.json").write_text("{}")
        day_ago = time.time() - 25 * 3600
        for path in (old, old / "status.json"):
            os.utime(path, (day_ago, day_ago))
        status, printed = self.run_body()
        self.assertTrue(status["ok"], status)
        self.assertFalse(old.exists())
        self.assertTrue(fresh.exists())
        self.assertIn("== pruned out/debug-20261202-000000-aaaaaa", printed)
        self.assertTrue((self.volume / "ffmpeg").is_dir())

    def test_a_restarted_container_begins_afresh(self):
        stale = self.out()
        stale.mkdir(parents=True)
        (stale / "status.json").write_text(json.dumps({"ok": False, "exit_code": 137}))
        (stale / "build.log").write_text("an earlier try\n")
        status, _ = self.run_body()
        self.assertTrue(status["ok"], status)
        self.assertNotIn("build.log", self.files())


if __name__ == "__main__":
    unittest.main()
