# Cloud builds of the Shield APK

The Shield APK (`fullRelease`, `fullDebug` or `fullBenchmark`, arm64-v8a) builds in the cloud, so the Mac no longer runs
Gradle. By default it builds on Modal, in the owner's private workspace (profile `tinof`). With `--github`
it builds on a GitHub-hosted runner of the private repo `tinof/NuvioTV-Builds`, the fallback when Modal
fails. Neither host holds code: each fetches this public fork at one commit and runs that commit's
`ci_build.sh`.

Hard rule: the APK carries the DTS-HD writer (`dcaxll`), so no such binary may reach this public repo,
its artifacts, releases or logs. On GitHub the job runs only when the repository is
`tinof/NuvioTV-Builds` and private, and the artifact lives one day. On Modal the outputs stay on the
private Volume `nuvio-shield-builds` until the Mac downloads them, and outputs older than a day are
pruned. The FFmpeg asset holds plain FFmpeg 9.1 libraries that
`scripts/build_ffmpeg_libs.sh` built (the writer compiles from
`ffmpeg-decoder-downmix/src/main/jni` of the checked-out commit).

## Files

- `modal_build.py`: the Modal app and its build function. It fetches the commit without a token, decodes
  the Modal Secret `nuvio-shield-build` to 0600 files and runs the commit's `ci_build.sh`. It writes the
  APK, the stamp and `build-info.json` to `out/<request>/` on the Volume, and `status.json` last.
- `shield-build.yml`: the build repo's workflow. This copy is the source; it sits outside
  `.github/workflows`, so it never runs here. `scripts/shield_cloud_setup.py workflow` pushes the
  committed version (`HEAD:scripts/cloud-build/shield-build.yml`) to the build repo.
- `ci_build.sh`: the build recipe. It strips the Mac's paths from the `local.properties` secret, masks
  the credentials, downloads and checks the pinned FFmpeg asset, installs the NDK and CMake the build
  files name, builds `libnuvio_rpu.so` with `scripts/build_rpu_builder.sh`, runs Gradle with the
  arguments of `scripts/shield_build_install.sh`, then `sync.py protected-apk --stamp` and
  `scripts/verify_native_apk.py`. It stages the APK, the rpu stamp and `build-info.json`.
- `ffmpeg-asset.json`: the pin of the FFmpeg asset (release tag, asset name, sha256, arm64-v8a library
  hashes). `scripts/shield_cloud_setup.py ffmpeg` writes it; commit it. Without it every build stops
  with a message that names that command.

## Setup

Once, from the Mac, in this order. Each step is idempotent: a second run writes nothing.

```sh
python3 -I scripts/shield_cloud_setup.py repo      # create it private; read-only token, SHA-pinned GitHub actions, 1-day retention
python3 -I scripts/shield_cloud_setup.py secrets   # LOCAL_PROPERTIES_BASE64 (filtered) and DEBUG_KEYSTORE_BASE64, on stdin
python3 -I scripts/shield_cloud_setup.py ffmpeg    # pack, deps check, release ffmpeg-n<version>-<n>, write ffmpeg-asset.json
git add scripts/cloud-build/ffmpeg-asset.json && git commit -m "fork: pin the FFmpeg asset of the cloud build"
python3 -I scripts/shield_cloud_setup.py workflow  # push HEAD's shield-build.yml
python3 -I scripts/shield_cloud_setup.py modal-secret   # the Modal Secret nuvio-shield-build, same keys as secrets
python3 -I scripts/shield_cloud_setup.py modal-ffmpeg   # the Volume nuvio-shield-builds and HEAD's FFmpeg asset on it
python3 -I scripts/shield_cloud_setup.py check     # read-only; exit 1 on any drift, GitHub's and Modal's apart
```

gh needs the `repo` and `workflow` scopes (`gh auth refresh -s workflow`). Every gh call names the
build repo, and every write first checks that it is private. modal is the CLI (`pipx install modal`)
with the profile `tinof` active; every modal call checks that first. Run `secrets` and `modal-secret`
again after a change to `local.properties` or the keystore, `workflow` after a committed change to
`shield-build.yml`.

## From the Mac

`scripts/shield_build_install.sh` builds on Modal by default, `--github` on the build repo's runner.
`--local` builds this tree on the Mac with Gradle, as before. There is no automatic fallback: a Modal
failure names `--github`.

```sh
scripts/shield_build_install.sh --release --install               # the production build for daily use, on Modal
scripts/shield_build_install.sh --install                         # debug .shield of HEAD on Modal, then adb install
scripts/shield_build_install.sh --github --install                # the same debug build on GitHub
scripts/shield_build_install.sh --benchmark                       # the benchmark build, no install
scripts/shield_build_install.sh --debuggable --suffix .shielddbg  # a debuggable build beside .shield
```

The tree must be clean, untracked files included, and HEAD must be on an origin branch. Otherwise the
script stops and names `--local`. `scripts/shield_cloud_build.py` does the cloud part:

- It reuses a verified download of HEAD with the same inputs and host, attaches to a recorded run of it,
  or starts a new one. `--rebuild` skips the download and a finished run, not a running one.
- It records each request in `.local/cloud-builds/<request_id>.json` before the start. On GitHub the run
  is the one whose title carries the request id. On Modal it is the app `shield-<request_id>`, started
  detached; its output is logged to `.local/cloud-builds/<request_id>.modal.log` and streamed while the
  script waits. `status.json` on the Volume decides the outcome, and the app is stopped once it is there.
- It waits up to `NUVIO_CLOUD_WAIT_MIN` minutes (default 100). Exit 75 means the run is still going. It
  is never cancelled: the same command attaches to it. A run that does not succeed exits 1.
- It checks the download against `build-info.json`: commit, request id, inputs, the run (GitHub: its id
  and the build repo; Modal: the host and a task id), the APK's size and sha256, HEAD's FFmpeg pin and the
  stamp. The APK's certificate must be that of the Mac's CI debug keystore. Then it deletes the remote
  copy (the artifact, or `out/<request_id>/` on the Volume) and keeps the 3 newest downloads.
- It unpacks the pinned FFmpeg asset once into `.local/cloud-ffmpeg/<tag>/`, so that `sync.py
  protected-apk` hashes the libraries the cloud linked. A Modal build takes the asset from the Volume
  and needs no gh.

The rest is the local build's tail: protected-apk with the downloaded stamp, the package and certificate,
the row in `.local/shield-builds.tsv` and, with `--install`, the install over adb (with `--release` also the
profile compile on the Shield). A cloud row has a
sixth column `cloud:<run id>`; a Modal run id is the app id (`ap-…`). apksigner and keytool need a Java runtime of any version (`JAVA17_HOME`,
`JAVA_HOME` or `/usr/libexec/java_home`). `--allow-empty-config` needs `--local`, and
`--debuggable` with `--release` or `--benchmark` exits 2.

## A build by hand

The commit must be pushed to `origin`; both hosts fetch it anonymously from GitHub. On Modal:

```sh
modal run --detach --name shield-<request> scripts/cloud-build/modal_build.py::build \
    --commit <sha> --request <id> --variant Debug --suffix .shield --debuggable false \
    --code 1580 --name 1.1.0-nt.10.shield
```

The outputs land in `out/<request>/` of the Volume `nuvio-shield-builds`. On GitHub:

```sh
commit="$(git rev-parse HEAD)"
id="manual-$(date +%Y%m%d%H%M%S)"
gh workflow run shield-build.yml -R tinof/NuvioTV-Builds --ref main -f commit="$commit" -f request_id="$id" -f variant=Debug
gh run list -R tinof/NuvioTV-Builds -w shield-build.yml -L 3   # the run title names "$id"
gh run watch <run-id> -R tinof/NuvioTV-Builds
gh run download <run-id> -R tinof/NuvioTV-Builds -n "shield-apk-$id" -D ".local/cloud-builds/$id"
```

Other inputs: `-f variant=Release` or `Benchmark`; `-f debuggable=true -f suffix=.shielddbg` (Debug only);
`-f version_code=… -f version_name=…`. The defaults are those of `scripts/shield_build_install.sh`.
`build-info.json` names the commit, the request id, the inputs, the APK's sha256, package and
certificate, the FFmpeg asset, the property key names (never values), the toolchain, the minutes and
the Gradle JVM's peak heap from its GC log (`gradle_heap`, also in the job summary).

## Limits

- Modal: one container with 8 CPUs and 24 GiB without swap, region `eu`, timeout 40 minutes, no retries.
  Gradle gets a 12 GB G1 heap with 8 workers (16 GB and 4 workers for the release and benchmark builds). A
  debug build took 17 to 20 minutes in the first two runs (2026-12-04), Gradle about 1000 to 1200 s of that;
  the first release build took 16 (2026-12-12).
- GitHub runner: 2 vCPU, 8 GB RAM, about 14 GB free disk. Gradle gets a 5500 MB G1 heap (6 GB and one worker for the
  release and benchmark builds; the release build has not run there) with the Kotlin compiler in process, exits on out-of-memory, and the runner 6 GB of extra
  swap; the workflow frees disk when less than 20 GB is free. Timeout 45 minutes. Since the sync of 2026-12-02
  the app's Kotlin compile holds about 3.9 GB: watch `gradle_heap` after each upstream sync.
- On GitHub, caches hold downloads only: Gradle dependencies (setup-java), Cargo crates keyed on `Cargo.lock`, and
  cargo-ndk. No build output is cached.
- The FFmpeg asset goes stale when the FFmpeg tag, the configure flags in
  `ffmpeg-decoder-downmix/src/main/jni/build_ffmpeg.sh` or the NDK change. Rebuild the libraries on the
  Mac, run `scripts/shield_cloud_setup.py ffmpeg` again (a new sha gets a new tag), commit the pin, and
  run `modal-ffmpeg` so the Volume holds the new asset: without it every Modal build stops in preflight.
