"""A fake `modal` CLI with one Modal workspace behind it, for the shield_cloud_setup.py and
shield_cloud_build.py tests.

The state is JSON at $FAKE_MODAL_STATE and persists between calls. Every call is appended to
$FAKE_MODAL_LOG as {"argv": [...], "write": bool}. A Volume is a directory beside the state file
(modal-volumes/<name>/), so get, put, ls and rm work on real files. Calls run one at a time under a lock:
the driver's `modal run` client runs beside its other calls.

Shapes and texts follow the source of the installed CLI (modal 1.5.4) and the spike of 2026-12-04:
- `volume get VOL <path> <dir>` writes <dir>/<path relative to the path's parent>, "-" prints the file and
  then "✓ Finished downloading files to local!", an existing output path exits 2 without --force, and a
  missing path exits 1 with "No such file or directory".
- `volume put` refuses an existing remote file (exit 2, "already exists") without -f/--force.
- `volume rm` of a missing path exits 1 with "No such file or directory.".
- `volume ls VOL <path> --json` rows: filename, type, created_modified, size (humanized).
- `app list --json` rows: app_id, description (the --name), state, tasks (a string), created_at, stopped_at.
- `app stop` without -y aborts; an app already stopped exits 1.
- `secret list --json` rows: name, created_at, created_by, last_used_at; `create --force` keeps created_at.

Hooks in the state:
- profile (default "tinof"): what `modal profile current` prints.
- run_fails: `modal run` exits 1 before it creates an app.
- run_url ("printed" or "none"): whether the client prints the app's dashboard URL.
- run_polls (default 2): the reads of a request's status.json until its function ends.
- build_ok (default true); no_status: the app stops without a status.json (an image build that failed, a
  client killed during it, a timeout); lingers (default true): after its function the app stays
  "ephemeral (detached)" until `app stop`, as a detached app without its client does for minutes.
- artifact: the template of fake_gh.artifact_files; the run block of build-info.json is Modal's.
- move_head: a checkout that gets an empty commit when a function ends.
- state_dir: the driver's .local/cloud-builds; `run` records whether the request's state file existed.
"""

import fcntl
import json
import os
import shutil
import subprocess
import sys
from pathlib import Path, PurePosixPath

sys.path.insert(0, str(Path(__file__).resolve().parent))
import fake_gh  # noqa: E402  (artifact_files, the generator of the GitHub fake's downloads)

APP_VOLUME = "nuvio-shield-builds"
NO_SUCH = "╭─ Error ─────────────────────────╮\n│ No such file or directory{} │\n╰─────────────────────────────────╯"
WRITES = {("secret", "create"), ("volume", "create"), ("volume", "put"), ("volume", "rm"), ("app", "stop")}


def load():
    path = Path(os.environ["FAKE_MODAL_STATE"])
    return json.loads(path.read_text()) if path.exists() else {}


def save(state):
    path = Path(os.environ["FAKE_MODAL_STATE"])
    tmp = path.with_name(f"{path.name}.{os.getpid()}")
    tmp.write_text(json.dumps(state, indent=2, sort_keys=True))
    tmp.replace(path)


def tick(state):
    state["clock"] = state.get("clock", 0) + 1
    return f"2026-12-04 13:{state['clock'] // 60:02d}:{state['clock'] % 60:02d}+02:00"


def fail(message, code=1):
    print(message, file=sys.stderr)
    save_and_exit(code)


def save_and_exit(code):
    if STATE is not None:
        save(STATE)
    sys.exit(code)


def volume_dir(state, name):
    if name not in state.get("volumes", {}):
        fail(f"Volume '{name}' not found in environment 'main'")
    return Path(os.environ["FAKE_MODAL_STATE"]).parent / "modal-volumes" / name


def split(args, flags=(), options=()):
    """(positional, {flag or option: value})."""
    positional, named, i = [], {}, 0
    while i < len(args):
        if args[i] in flags:
            named[args[i]] = True
            i += 1
        elif args[i] in options:
            named[args[i]] = args[i + 1]
            i += 2
        elif args[i].startswith("-") and args[i] != "-":
            fail(f"fake modal: unknown option {args[i]}", 2)
        else:
            positional.append(args[i])
            i += 1
    return positional, named


def humanize(size):
    for unit in ("B", "KiB", "MiB", "GiB"):
        if size < 1024 or unit == "GiB":
            return f"{size:.0f} {unit}" if unit == "B" else f"{size:.1f} {unit}"
        size /= 1024


# --- the build function ---------------------------------------------------------------------------------

def finish(state, app):
    """The function ends: its outputs and status.json land in out/<request>/, as modal_build.py writes them."""
    app["done"] = True
    inputs, request = app["inputs"], app["inputs"]["request"]
    if state.get("no_status"):
        app.update(state="stopped", tasks="0", stopped_at=tick(state))
        return
    out = volume_dir(state, APP_VOLUME) / "out" / request
    out.mkdir(parents=True, exist_ok=True)
    status = {"schema": 1, "request_id": request, "commit": inputs["commit"], "task_id": app["task_id"],
              "seconds": 612, "finished": "2026-12-04T11:30:00+00:00"}
    if state.get("build_ok", True):
        run = {"databaseId": 0, "inputs": {"commit": inputs["commit"], "request_id": request, "variant": inputs["variant"],
                                           "suffix": inputs["suffix"], "debuggable": inputs["debuggable"],
                                           "version_code": inputs["code"], "version_name": inputs["name"]}}
        template = dict(state["artifact"])
        template["info_overrides"] = {"run": {"host": "modal", "id": app["task_id"], "repository": "", "attempt": ""},
                                      **state["artifact"].get("info_overrides", {})}
        files = fake_gh.artifact_files(run, template)
        for name, data in files.items():
            (out / name).write_bytes(data)
        status.update(ok=True, exit_code=0, files=sorted(files), tail=["== built in the fake"])
    else:
        (out / "build.log").write_text("e: compileFullDebugKotlin failed\n")
        status.update(ok=False, exit_code=1, files=[],
                      tail=["e: compileFullDebugKotlin failed", "ci_build: Gradle failed with exit 1"])
    (out / "status.json").write_text(json.dumps(status, indent=2))
    lingers = state.get("lingers", True)
    app.update(state="ephemeral (detached)" if lingers else "stopped", tasks="1" if lingers else "0",
               stopped_at=None if lingers else tick(state))
    if state.get("move_head"):
        subprocess.run(["git", "-C", state["move_head"], "commit", "-q", "--allow-empty", "-m", "moved"], check=True)


def poll(state, remote):
    """A read of out/<request>/status.json is one tick of that request's function."""
    parts = PurePosixPath(remote.strip("/")).parts
    if len(parts) != 3 or parts[0] != "out" or parts[2] != "status.json":
        return
    for app in state.get("apps", {}).values():
        if app["inputs"].get("request") == parts[1] and not app.get("done"):
            app["polls"] = app.get("polls", 0) + 1
            app["tasks"] = "1"
            if app["polls"] >= app["done_after"]:
                finish(state, app)


def cmd_run(state, args):
    i, name, detach = 0, None, False
    while i < len(args) and args[i].startswith("-"):
        if args[i] in ("-d", "--detach"):
            detach, i = True, i + 1
        elif args[i] in ("-n", "--name"):
            name, i = args[i + 1], i + 2
        else:
            fail(f"fake modal: run option {args[i]}", 2)
    ref, options = args[i], args[i + 1:]
    file_part, _, function = ref.partition("::")
    inputs = {key[2:]: value for key, value in zip(options[0::2], options[1::2])}
    if state.get("run_fails"):
        fail("╭─ Error ─╮\n│ Token missing. Could not authenticate client. │\n╰─────────╯")
    if not Path(file_part).is_file() or function != "build":
        fail(f"fake modal: no function {ref} here")
    if set(inputs) != {"commit", "request", "variant", "suffix", "debuggable", "code", "name"}:
        fail(f"fake modal: the function takes no options {sorted(inputs)}", 2)
    apps = state.setdefault("apps", {})
    app_id = f"ap-Fake{len(apps) + 1:04d}Spk1BuildAppX"
    state_dir = state.get("state_dir")
    apps[app_id] = {"app_id": app_id, "description": name or ref, "state": "ephemeral (detached)" if detach else "ephemeral",
                    "tasks": "0", "created_at": tick(state), "stopped_at": None, "inputs": inputs, "polls": 0,
                    "done_after": state.get("run_polls", 2), "task_id": f"ta-01FAKE{len(apps) + 1:04d}TASK", "detach": detach,
                    "state_file_existed": bool(state_dir) and (Path(state_dir) / f"{inputs['request']}.json").exists()}
    print("✓ Initialized. View run at ")
    if state.get("run_url", "printed") == "printed":
        print(f"https://modal.com/apps/tinof/main/{app_id}")
    print("✓ Created objects.")
    print(f"== Modal build of {inputs['commit']} for request {inputs['request']} (the fake's log line)")


# --- volumes ----------------------------------------------------------------------------------------------

def cmd_volume(state, verb, args):
    if verb == "list":
        _, named = split(args, flags=("--json",))
        rows = [{"name": n, "created_at": v["created_at"], "created_by": "tinof"} for n, v in sorted(state.get("volumes", {}).items())]
        print(json.dumps(rows, indent=2))
        return
    if verb == "create":
        (name,), _ = split(args)
        if name in state.setdefault("volumes", {}):
            fail(f"Volume '{name}' already exists")
        state["volumes"][name] = {"created_at": tick(state)}
        volume_dir(state, name).mkdir(parents=True)
        print(f"Created Volume '{name}' in environment 'main'.")
        return
    if verb == "ls":
        positional, named = split(args, flags=("--json",))
        root = volume_dir(state, positional[0])
        path = positional[1] if len(positional) > 1 else "/"
        target = root / path.strip("/")
        if not target.exists():
            fail(NO_SUCH.format(""))
        entries = [target] if target.is_file() else sorted(target.iterdir())
        rows = [{"filename": e.relative_to(root).as_posix(), "type": "dir" if e.is_dir() else "file",
                 "created_modified": "2026-12-04 13:00 EET", "size": humanize(e.stat().st_size if e.is_file() else 0)}
                for e in entries]
        print(json.dumps(rows, indent=2) if named.get("--json") else "\n".join(r["filename"] for r in rows))
        return
    if verb == "get":
        positional, named = split(args, flags=("--force",))
        root = volume_dir(state, positional[0])
        remote = positional[1].strip("/")
        destination = positional[2] if len(positional) > 2 else "."
        poll(state, remote)
        source = root / remote
        if not source.exists():
            fail(NO_SUCH.format(""))
        if destination == "-":
            sys.stdout.flush()
            sys.stdout.buffer.write(source.read_bytes())
            sys.stdout.buffer.flush()
            print("✓ Finished downloading files to local!")
            return
        start = root / PurePosixPath(remote).parent
        target = Path(destination)
        for entry in [source] if source.is_file() else sorted(source.rglob("*")):
            output = target / entry.relative_to(start) if target.is_dir() else target
            if output.exists():
                if not named.get("--force"):
                    fail(f"Usage: modal volume get ...\nError: Output path '{output}' already exists. Use --force to "
                         "overwrite the output directory", 2)
                shutil.rmtree(output) if output.is_dir() else output.unlink()
            if entry.is_dir():
                output.mkdir(parents=True, exist_ok=True)
            else:
                output.parent.mkdir(parents=True, exist_ok=True)
                shutil.copyfile(entry, output)
        print("✓ Finished downloading files to local!")
        return
    if verb == "put":
        positional, named = split(args, flags=("-f", "--force"))
        root = volume_dir(state, positional[0])
        local = Path(positional[1])
        remote = positional[2] if len(positional) > 2 else "/"
        if remote.endswith("/"):
            remote += local.name
        target = root / remote.strip("/")
        if target.exists() and not (named.get("-f") or named.get("--force")):
            fail(f"Usage: modal volume put [OPTIONS] VOLUME_NAME LOCAL_PATH [REMOTE_PATH]\n\nError: /{remote.strip('/')}: "
                 "already exists", 2)
        target.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(local, target)
        print(f"✓ Uploaded file '{local}' to '{remote}'")
        return
    if verb == "rm":
        positional, named = split(args, flags=("-r", "--recursive"))
        root = volume_dir(state, positional[0])
        target = root / positional[1].strip("/")
        if not target.exists():
            fail(NO_SUCH.format("."))
        if target.is_dir():
            if not (named.get("-r") or named.get("--recursive")):
                fail(f"{positional[1]} is a directory; use -r")
            shutil.rmtree(target)
        else:
            target.unlink()
        print(f"✓ {positional[1]} was deleted successfully!")
        return
    fail(f"fake modal: no command volume {verb}", 2)


# --- secrets, apps, profile -------------------------------------------------------------------------------

def cmd_secret(state, verb, args):
    secrets = state.setdefault("secrets", {})
    if verb == "list":
        rows = [{"name": n, "created_at": s["created_at"], "created_by": "tinof", "last_used_at": "-"}
                for n, s in sorted(secrets.items())]
        print(json.dumps(rows, indent=2))
        return
    if verb == "create":
        positional, named = split(args, flags=("--force",), options=("--from-json", "--from-dotenv"))
        name, values = positional[0], positional[1:]
        if values or "--from-dotenv" in named:
            fail("fake modal: a secret value in argv or a dotenv file")
        path = Path(named["--from-json"])
        data = json.loads(path.read_text())
        if name in secrets and not named.get("--force"):
            fail(f"Secret '{name}' already exists")
        secrets[name] = {"values": data, "created_at": secrets.get(name, {}).get("created_at") or tick(state),
                         "from_json_mode": oct(path.stat().st_mode & 0o777), "writes": secrets.get(name, {}).get("writes", 0) + 1}
        print(f"Created a new secret '{name}' with the keys {', '.join(repr(k) for k in data)}")
        return
    fail(f"fake modal: no command secret {verb}", 2)


def cmd_app(state, verb, args):
    apps = state.setdefault("apps", {})
    if verb == "list":
        keys = ("app_id", "description", "state", "tasks", "created_at", "stopped_at")
        rows = [{k: a[k] for k in keys} for a in sorted(apps.values(), key=lambda a: a["created_at"], reverse=True)]
        print(json.dumps(rows, indent=2))
        return
    if verb == "stop":
        positional, named = split(args, flags=("-y", "--yes"))
        if not (named.get("-y") or named.get("--yes")):
            print(f"Are you sure you want to stop App '{positional[0]}'? [y/N]: ")
            fail("Aborted.")
        app = apps.get(positional[0]) or next((a for a in apps.values() if a["description"] == positional[0]), None)
        if app is None:
            fail(f"Could not find App with ID or name '{positional[0]}'")
        if app["state"] == "stopped":
            fail("App is already stopped.")
        app.update(state="stopped", tasks="0", stopped_at=tick(state))
        print(f"Stopped App '{positional[0]}'.")
        return
    fail(f"fake modal: no command app {verb}", 2)


STATE = None


def main():
    global STATE
    args = sys.argv[1:]
    lock = open(f"{os.environ['FAKE_MODAL_STATE']}.lock", "a")
    fcntl.flock(lock, fcntl.LOCK_EX)  # released when the process ends
    is_write = args[:1] == ["run"] or tuple(args[:2]) in WRITES
    with open(os.environ["FAKE_MODAL_LOG"], "a") as log:
        log.write(json.dumps({"argv": args, "write": is_write}) + "\n")
    STATE = load()
    if args[:2] == ["profile", "current"]:
        print(STATE.get("profile", "tinof"))
    elif args[:1] == ["run"]:
        cmd_run(STATE, args[1:])
    elif args[:1] == ["volume"]:
        cmd_volume(STATE, args[1], args[2:])
    elif args[:1] == ["secret"]:
        cmd_secret(STATE, args[1], args[2:])
    elif args[:1] == ["app"]:
        cmd_app(STATE, args[1], args[2:])
    else:
        fail(f"fake modal: no command {' '.join(args[:2])}", 2)
    save(STATE)


if __name__ == "__main__":
    main()
