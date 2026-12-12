"""The Modal build function of the Shield APK, in the private Modal workspace (scripts/cloud-build/README.md).

    modal run --detach --name shield-<request> scripts/cloud-build/modal_build.py::build \\
        --commit <sha> --request <id> --variant Debug --suffix .shield --debuggable false \\
        --code 1580 --name 1.1.0-nt.10.shield

`scripts/shield_cloud_build.py build --host modal` starts it so, from a clean HEAD that is on origin. Like
shield-build.yml it is a thin shim: one container (8 CPUs, 24 GiB, region eu, 40 minutes, no retries)
fetches the public fork at the commit without a token, checks that this file is that commit's, decodes the
Modal Secret nuvio-shield-build (LOCAL_PROPERTIES_BASE64, DEBUG_KEYSTORE_BASE64) to 0600 files and runs the
commit's ci_build.sh in an environment that holds neither secret nor any Modal credential.

The APK carries the DTS-HD writer, so it stays in the private workspace until the Mac downloads it: the APK,
its rpu stamp and build-info.json go to out/<request>/ of the Volume nuvio-shield-builds. status.json there,
written last, is the only truth about a run; build.log lies beside it when the build failed. Outputs older
than a day are pruned. Every value of 8 characters or more of the decoded local.properties, whatever its
key, and both base64 values are masked (***) in all output of the function, in build.log and in
status.json, from the first line on.

The image pre-warms the toolchains that the build files of the Mac's checkout name, read when Modal imports
this file on the Mac (the driver builds a clean HEAD, so they are the commit's). ci_build.sh stays the
authority and installs whatever is missing. Modal uploads this one file: the image adds no local file, and
this directory has no __init__.py.
"""

import base64
import json
import os
import re
import shutil
import subprocess
import tempfile
import time
from datetime import datetime, timezone
from pathlib import Path

import modal

APP = "nuvio-shield-build"
SECRET = "nuvio-shield-build"
VOLUME = "nuvio-shield-builds"
VOLUME_ROOT = Path("/vol")
FORK = "https://github.com/tinof/NuvioTV-Fork.git"
SELF = "scripts/cloud-build/modal_build.py"
RECIPE = "scripts/cloud-build/ci_build.sh"
STAMP = "libnuvio_rpu.so.stamp"
CPUS = 8
MEMORY_MIB = 24 * 1024
# The limits cap the bill at the request, and a memory overrun is an OOM kill, not a slower build.
TIMEOUT_S = 40 * 60
KEEP_S = 24 * 3600
TAIL_LINES = 80
MASK_MIN = 8

# The image, pinned: the JDK image's tag, and the cmdline-tools archive and rustup-init by sha256.
JDK_IMAGE = "eclipse-temurin:17.0.21.1_2-jdk-noble"
PYTHON = "3.12"
# perl: build_rpu_builder.sh calls shasum. build-essential: Cargo's host linker.
APT = ("git", "curl", "unzip", "perl", "build-essential", "zstd")
ANDROID_HOME = "/opt/android-sdk"
CMDLINE_TOOLS = ("https://dl.google.com/android/repository/commandlinetools-linux-17093898_latest.zip",
                 "c71a5ad028f8cd0ed744b0876beb0007f93d082a7ba3e215685bb2b6420da9d3")
RUSTUP_INIT = ("https://static.rust-lang.org/rustup/archive/1.29.3/x86_64-unknown-linux-gnu/rustup-init",
               "b1c8cb14e30889e7e2999e6b69e62d9e9b9ffc0f4df8180564d306d9680e6c55")
SDK_PACKAGES = ("platforms;android-36", "build-tools;35.0.0")
# ci_build.sh puts $HOME/.local/cargo-ndk/bin on PATH and installs cargo-ndk there when it is missing.
CARGO_NDK_ROOT = "/root/.local/cargo-ndk"

# Read as ci_build.sh reads them (its sed lines for the NDK, CMake and the Rust channel, and its default
# cargo-ndk version); a test holds the two together. The second pattern is the shape a pin must have.
PINS = {
    "ndk": ("app/build.gradle.kts", r'^ *ndkVersion *= *"([^"]*)"', r"[0-9.]+"),
    "cmake": ("ffmpeg-decoder-downmix/build.gradle.kts", r'^ *version *= *"([0-9.]*)"', r"[0-9.]+"),
    "rust": ("native/rpu_builder/rust-toolchain.toml", r'^channel *= *"([^"]*)"', r"[0-9A-Za-z.-]+"),
    "cargo_ndk": ("scripts/cloud-build/ci_build.sh", r"CARGO_NDK_VERSION:-([0-9.]+)", r"[0-9.]+"),
}

# The container's variables that ci_build.sh gets; it gets no other. So no secret, no Modal credential.
PASSED = ("PATH", "HOME", "LANG", "LC_ALL", "TZ", "TMPDIR", "JAVA_HOME", "ANDROID_HOME", "RUSTUP_HOME", "CARGO_HOME")
SECRET_FILES = (("LOCAL_PROPERTIES_BASE64", "cloud-local.properties"), ("DEBUG_KEYSTORE_BASE64", "nuvio-debug.keystore"))
RE_COMMIT = re.compile(r"[0-9a-f]{40}")
RE_REQUEST = re.compile(r"[a-z0-9-]{8,40}")
RE_TASK = re.compile(r"[A-Za-z0-9_-]{1,64}")
RE_PROPERTY = re.compile(r"\s*([^=:\s]+)\s*[=:]?\s*(.*?)\s*$")


# --- the image, defined on the Mac ----------------------------------------------------------------------

def read_pins(root):
    """{ndk, cmake, rust, cargo_ndk} from the build files under root."""
    pins = {}
    for key, (path, pattern, shape) in PINS.items():
        found = re.search(pattern, (Path(root) / path).read_text(), re.M)
        value = found.group(1) if found else ""
        if not re.fullmatch(shape, value):
            raise RuntimeError(f"{path} names no usable {key} pin ({value!r})")
        pins[key] = value
    return pins


def build_image(pins):
    tools = f"{ANDROID_HOME}/cmdline-tools"
    (tools_url, tools_sha), (rustup_url, rustup_sha) = CMDLINE_TOOLS, RUSTUP_INIT
    return (
        modal.Image.from_registry(JDK_IMAGE, add_python=PYTHON)
        .apt_install(*APT)
        .env({"ANDROID_HOME": ANDROID_HOME, "RUSTUP_HOME": "/root/.rustup", "CARGO_HOME": "/root/.cargo"})
        # Image.env quotes its values, so $PATH, which keeps the JDK image's own entries, goes here.
        .dockerfile_commands(f"ENV PATH=/root/.cargo/bin:{tools}/latest/bin:$PATH")
        .run_commands(
            f"curl -fsSL --retry 3 -o /tmp/cmdline-tools.zip {tools_url}",
            f"echo '{tools_sha}  /tmp/cmdline-tools.zip' | sha256sum -c -",
            f"mkdir -p {tools} && unzip -q /tmp/cmdline-tools.zip -d /tmp/cmdline-tools"
            f" && mv /tmp/cmdline-tools/cmdline-tools {tools}/latest && rm -rf /tmp/cmdline-tools /tmp/cmdline-tools.zip",
            # yes ends on SIGPIPE when sdkmanager closes the pipe; the pipeline's status is sdkmanager's.
            "yes | sdkmanager --licenses > /dev/null",
            "sdkmanager --install " + " ".join(f"'{p}'" for p in SDK_PACKAGES),
        )
        # One layer per pin group, so a new NDK or Rust channel does not download the rest again.
        .run_commands(f"sdkmanager --install 'ndk;{pins['ndk']}' 'cmake;{pins['cmake']}'")
        .run_commands(
            f"curl -fsSL --retry 3 -o /tmp/rustup-init {rustup_url}",
            f"echo '{rustup_sha}  /tmp/rustup-init' | sha256sum -c -",
            "chmod +x /tmp/rustup-init && /tmp/rustup-init -y --no-modify-path --profile minimal --default-toolchain none"
            " && rm /tmp/rustup-init",
        )
        .run_commands(
            f"rustup toolchain install {pins['rust']} --profile minimal --target aarch64-linux-android --no-self-update",
            # ci_build.sh runs `cargo ndk --version` outside the crate, where no rust-toolchain.toml picks one.
            f"rustup default {pins['rust']}",
            f"cargo install cargo-ndk --version {pins['cargo_ndk']} --locked --root {CARGO_NDK_ROOT}",
        )
    )


app = modal.App(APP)
volume = modal.Volume.from_name(VOLUME)
secret = modal.Secret.from_name(SECRET)
# The container imports this file again, without the checkout around it: is_local() is false there, so the
# pins are read on the Mac only, and the body needs none of them.
image = build_image(read_pins(Path(__file__).resolve().parents[2])) if modal.is_local() else None


# --- the body ----------------------------------------------------------------------------------------------

class BuildError(Exception):
    def __init__(self, message, code=1):
        super().__init__(message)
        self.code = code


def masks_of(environ):
    """The values no output may show: both base64 values, and every value of the decoded local.properties of
    MASK_MIN characters or more, whatever its key. That covers ci_build.sh's credential rule without copying
    it; a shorter value such as "nuvio" or "true" would hide the package name and every flag."""
    masks = [environ[key] for key, _ in SECRET_FILES if environ.get(key)]
    try:
        text = base64.b64decode(environ.get("LOCAL_PROPERTIES_BASE64", ""), validate=True).decode("utf-8", "replace")
    except ValueError:
        text = ""
    for line in text.splitlines():
        found = RE_PROPERTY.match(line)
        candidates = [found.group(2)] if found else []
        if "=" in line:
            candidates.append(line.split("=", 1)[1].strip())
        masks += [value for value in candidates if len(value) >= MASK_MIN]
    return masks


class Log:
    """The function's output: each line is masked before it is printed or kept."""

    def __init__(self, masks):
        self.masks = sorted(set(masks), key=len, reverse=True)
        self.lines = []

    def mask(self, text):
        for value in self.masks:
            text = text.replace(value, "***")
        return text

    def __call__(self, text=""):
        for line in self.mask(str(text)).splitlines() or [""]:
            self.lines.append(line)
            print(line, flush=True)


def resources(log):
    """What the container got: CPUs, the cgroup limits, memory and disk, for the record of the first builds."""
    def output(*argv):
        try:
            result = subprocess.run(argv, stdin=subprocess.DEVNULL, capture_output=True, text=True, timeout=30)
        except (OSError, subprocess.TimeoutExpired) as error:
            return f"({argv[0]}: {error})"
        return (result.stdout + result.stderr).strip()

    limits = []
    for name in ("cpu.max", "memory.max", "cpu/cpu.cfs_quota_us", "cpu/cpu.cfs_period_us", "memory/memory.limit_in_bytes"):
        try:
            limits.append(f"{name} {Path('/sys/fs/cgroup', name).read_text().strip()}")
        except OSError:
            pass
    log(f"== nproc {output('nproc')}; cgroup {', '.join(limits) or 'none readable'}")
    log(output("free", "-m"))
    log(output("df", "-h", "/", "/tmp"))


def prune(out_root, now, log):
    """Outputs that no download took within a day go."""
    for path in sorted(out_root.iterdir()) if out_root.is_dir() else []:
        if not path.is_dir():
            continue
        newest = max([path.stat().st_mtime] + [p.stat().st_mtime for p in path.iterdir()])
        if now - newest > KEEP_S:
            shutil.rmtree(path, ignore_errors=True)
            log(f"== pruned out/{path.name}")


def git(args, cwd, env):
    result = subprocess.run(["git", *args], cwd=cwd, env=env, stdin=subprocess.DEVNULL, capture_output=True, text=True)
    if result.returncode:
        said = "; ".join(line.strip() for line in result.stderr.splitlines() if line.strip())
        raise BuildError(f"git {' '.join(args[:4])} failed: {said}")
    return result.stdout.strip()


def fetch(checkout, commit, fork, env):
    """The fork at the commit, as shield-build.yml fetches it: public, so no credential helper and no token."""
    checkout.mkdir(parents=True)
    git(["init", "-q", "."], checkout, env)
    git(["-c", "credential.helper=", "fetch", "-q", "--depth", "1", "--no-tags", fork, commit], checkout, env)
    git(["-c", "advice.detachedHead=false", "checkout", "-q", "--detach", "FETCH_HEAD"], checkout, env)
    head = git(["rev-parse", "HEAD"], checkout, env)
    if head != commit:
        raise BuildError(f"fetched {head}, not {commit}")


def check_self(checkout, self_path, env):
    """This file must be the commit's: the image and these steps are then the ones the commit describes."""
    mine = git(["hash-object", str(self_path)], checkout, env)
    theirs = git(["rev-parse", f"HEAD:{SELF}"], checkout, env)
    if mine != theirs:
        raise BuildError(f"this app file (blob {mine[:12]}) is not {SELF} of the commit (blob {theirs[:12]}); "
                         "start the build from a clean checkout of that commit")


def decode_secrets(directory, environ):
    """{key: file} of the two decoded secrets, each 0600, outside the checkout."""
    files = {}
    for key, name in SECRET_FILES:
        try:
            data = base64.b64decode(environ.get(key, ""), validate=True)
        except ValueError:
            data = b""
        if not data:
            raise BuildError(f"the Modal Secret {SECRET} has no usable {key}; on the Mac run "
                             "`python3 -I scripts/shield_cloud_setup.py modal-secret`")
        path = directory / name
        with os.fdopen(os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600), "wb") as handle:
            handle.write(data)
        files[key] = path
    return files


def recipe_env(environ, params, temp, out, ffmpeg, properties, keystore):
    """The whole environment of ci_build.sh: PASSED from the container, then the build's own variables."""
    task = environ.get("MODAL_TASK_ID", "")
    if not RE_TASK.fullmatch(task):
        raise BuildError(f"MODAL_TASK_ID is {task!r}, not a Modal task id", code=2)
    env = {key: environ[key] for key in PASSED if environ.get(key)}
    env.update({
        "CLOUD_HOST": "modal", "MODAL_TASK_ID": task, "CLOUD_RUN_ID": task, "CARGO_BUILD_JOBS": str(CPUS),
        "GIT_TERMINAL_PROMPT": "0",
        "CLOUD_COMMIT": params["commit"], "CLOUD_REQUEST_ID": params["request"], "CLOUD_VARIANT": params["variant"],
        "CLOUD_SUFFIX": params["suffix"], "CLOUD_DEBUGGABLE": params["debuggable"], "CLOUD_VERSION_CODE": params["code"],
        "CLOUD_VERSION_NAME": params["name"], "CLOUD_PROPERTIES_FILE": str(properties),
        "CLOUD_KEYSTORE_FILE": str(keystore), "CLOUD_OUT": str(out), "CLOUD_TEMP": str(temp),
        "CLOUD_FFMPEG_DIR": str(ffmpeg),
    })
    return env


def recipe(checkout, env, log):
    """Run the commit's ci_build.sh; its output passes through the log, masked."""
    with subprocess.Popen([str(checkout / RECIPE)], cwd=checkout, env=env, stdin=subprocess.DEVNULL,
                          stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, errors="replace") as process:
        for line in process.stdout:
            log(line.rstrip("\n"))
    return process.returncode


def outputs(variant):
    return (f"app-full-arm64-v8a-{variant.lower()}.apk", STAMP, "build-info.json")


def write_json(path, data):
    tmp = path.with_name(f".{path.name}.tmp")
    tmp.write_text(json.dumps(data, indent=2, sort_keys=True) + "\n")
    os.replace(tmp, path)


def run(params, root, commit_volume, self_path, environ, fork=FORK):
    """The function's body: build into root/out/<request>/ and return what status.json says.

    root is the Volume's mount, commit_volume its commit, self_path this file as the container runs it."""
    request = params.get("request", "")
    if not RE_REQUEST.fullmatch(request):
        raise SystemExit(f"modal_build: --request must match {RE_REQUEST.pattern}, was {request!r}")
    log = Log(masks_of(environ))
    out = root / "out" / request
    commit, variant = params.get("commit", ""), params.get("variant", "")
    started, code, staged = time.monotonic(), 1, []
    work = Path(tempfile.mkdtemp(prefix="shield-build-"))
    try:
        try:
            if not RE_COMMIT.fullmatch(commit):
                raise BuildError(f"--commit must be a full 40-hex SHA, was {commit!r}", code=2)
            if variant not in ("Debug", "Benchmark", "Release"):
                raise BuildError(f"--variant must be Debug, Benchmark or Release, was {variant!r}", code=2)
            log(f"== Modal build of {commit} for request {request}, task {environ.get('MODAL_TASK_ID', '?')}")
            resources(log)
            prune(root / "out", time.time(), log)
            # A container started again after a preemption begins afresh: no file of the earlier try stays.
            shutil.rmtree(out, ignore_errors=True)
            out.mkdir(parents=True)
            commit_volume()
            base = {key: environ[key] for key in PASSED if environ.get(key)}
            base["GIT_TERMINAL_PROMPT"] = "0"
            checkout = work / "fork"
            log(f"== fetching {fork} at {commit}")
            fetch(checkout, commit, fork, base)
            check_self(checkout, self_path, base)
            secrets_dir = work / "secrets"
            secrets_dir.mkdir(mode=0o700)
            files = decode_secrets(secrets_dir, environ)
            (work / "temp").mkdir()
            env = recipe_env(environ, params, work / "temp", work / "out", root / "ffmpeg",
                             files["LOCAL_PROPERTIES_BASE64"], files["DEBUG_KEYSTORE_BASE64"])
            log(f"== {RECIPE} of {commit[:12]} on {CPUS} CPUs")
            code = recipe(checkout, env, log)
            if code:
                raise BuildError(f"{RECIPE} exited {code}", code=code)
            missing = [name for name in outputs(variant) if not (work / "out" / name).is_file()]
            if missing:
                raise BuildError(f"{RECIPE} staged no {', '.join(missing)}")
            for name in outputs(variant):
                shutil.copy2(work / "out" / name, out / name)
            staged = list(outputs(variant))
        except BuildError as error:
            code = error.code
            log(f"modal_build: {error}")
        except Exception as error:  # every end gets a status.json
            code = 1
            log(f"modal_build: {type(error).__name__}: {error}")
        out.mkdir(parents=True, exist_ok=True)
        if code:  # a failed build leaves no APK behind, only its log
            staged = []
            for path in out.iterdir():
                if path.name not in ("build.log", "status.json") and path.is_file():
                    path.unlink()
            (out / "build.log").write_text("\n".join(log.lines) + "\n")
        status = {"schema": 1, "ok": code == 0, "exit_code": code, "request_id": request,
                  "commit": commit, "task_id": environ.get("MODAL_TASK_ID", ""),
                  "seconds": round(time.monotonic() - started),
                  "finished": datetime.now(timezone.utc).isoformat(timespec="seconds"),
                  "files": staged, "tail": log.lines[-TAIL_LINES:]}
        write_json(out / "status.json", status)  # last: the Mac reads the outputs only once it is there
        commit_volume()
        return status
    finally:
        shutil.rmtree(work, ignore_errors=True)


@app.function(image=image, cpu=(float(CPUS), float(CPUS)), memory=(MEMORY_MIB, MEMORY_MIB), region="eu",
              timeout=TIMEOUT_S, retries=0, secrets=[secret], volumes={str(VOLUME_ROOT): volume},
              restrict_modal_access=True)
def build(commit: str, request: str, variant: str, suffix: str, debuggable: str, code: str, name: str):
    """Build the commit's APK into out/<request>/ of the Volume; status.json there tells how it went."""
    params = {"commit": commit, "request": request, "variant": variant, "suffix": suffix, "debuggable": debuggable,
              "code": code, "name": name}
    status = run(params, VOLUME_ROOT, volume.commit, Path(__file__), os.environ)
    if not status["ok"]:
        raise SystemExit(status["exit_code"] if status["exit_code"] > 0 else 1)
