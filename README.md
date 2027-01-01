<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset=".github/branding/nuvio-arc-logo-on-dark.png">
    <img src=".github/branding/nuvio-arc-logo-on-light.png" alt="Nuvio Arc" width="440">
  </picture>
</p>

## What this is

This is a personal branch of Nuvio Arc, an Android TV media player, tuned for the NVIDIA SHIELD TV Pro 2019.
It is set up for one Shield that feeds an LG OLED C9 and a Sony HT-A9. On top of the Shield tuning it
adds two features:

- live Dolby Vision conversion of HLG and HDR10, with measured scene metadata;
- a transcode of AAC and FLAC to DTS-HD Master Audio.

| | |
|---|---|
| Lineage | [NuvioTV](https://github.com/NuvioMedia/NuvioTV) -> [Nuvio Arc](https://github.com/ysosrs123/NuvioTV-Fork) by ysosrs123 -> this fork, [tinof/NuvioTV-Fork](https://github.com/tinof/NuvioTV-Fork), maintained by tinof |
| Branch | `perf/shield-pass` (the default branch), a performance pass rebased on upstream; `main` mirrors upstream at its base (`git log --oneline main..perf/shield-pass`) |
| Target device | SHIELD TV Pro 2019: Tegra X1+, codename `mdarcy`, Android 11 (API 30), SHIELD Experience 9.2.4 |
| Other devices | Keep their behaviour. The risky changes apply only on Nvidia, gated by `DeviceProfile`. Some plain fixes apply everywhere. |

This is a personal build, not an official release. Issues are turned off and there is no support channel.
Please do not report problems from this build to NuvioTV or to Nuvio Arc: they did not make these changes.

## What this fork adds

### Dolby Vision from HLG and HDR10

The Shield's display reports only Dolby Vision and HDR10, with no HLG. The fork converts HLG to Dolby
Vision Profile 8.4 and HDR10 to Profile 8.1 during playback. The TV then runs its own Dolby Vision tone
mapping. The player writes one RPU (the Dolby Vision metadata block) into every access unit (AU, one
coded frame) as it reads the file.

The per-shot brightness in those RPUs comes from a playback manifest. A manifest is a JSON file made
ahead of time on a GPU at Modal.com ([How the scene metadata is made](#how-the-scene-metadata-is-made-byok)).

| Input | With a manifest | Without one |
|---|---|---|
| HLG | Profile 8.4, per-shot L1 from the manifest | Profile 8.4 with a static RPU |
| HDR10 | Profile 8.1, per-shot L1, and the look in newer manifests | Stays native HDR10 |
| HDR10+ | Profile 8.1 from its own HDR10+ metadata, no lookup | The same |

How the player finds and checks a manifest:

- It identifies the file by its `lookup_key`: the file size plus the SHA-256 of its first and last MiB.
- It fetches `<lookup_key>.dvmanifest.json` from the manifest folder. In the logged device runs, a
  manifest that exists took 458 to 733 ms to fetch.
- It checks each AU against the manifest as it reads it: the pts, the size, and a CRC over each IRAP
  (keyframe) AU.
- Any mismatch drops the manifest for the rest of that playback, and the player writes the static RPU
  instead.

The settings are in Playback settings:

| Setting | Default | What it does |
|---|---|---|
| Convert HLG and HDR10+ to Dolby Vision | Off | Turns the conversion on |
| Scene metadata from a manifest folder | Off | Looks up a manifest for each title |
| Manifest folder | The maintainer's folder | Where the player looks; point it at your own server |
| HDR10 from a manifest | On | Plays HDR10 as 8.1 when the folder has its manifest |

"HDR10 from a manifest" counts only when "Scene metadata from a manifest folder" is on. It has been on
by default since 2026-12-02, after the owner judged 8.1 from a manifest better than native HDR10 on
the C9.

Debug switches for testing override the settings:

```sh
adb shell setprop debug.nuvio.dv_convert 0                # 0 turns the conversion off; 1 or no value changes nothing
adb shell setprop debug.nuvio.dv_manifest_url <folder>    # an HTTP or file:// folder
adb shell setprop debug.nuvio.dv_manifest_hdr10 <0|1>     # wins over "HDR10 from a manifest"
adb shell setprop debug.nuvio.dv_manifest_wait_ms <ms>    # how long track init waits; 3 s by default
adb shell setprop debug.nuvio.dv_manifest_look off        # L1 only from every manifest, for an A/B
adb shell setprop debug.nuvio.dv_manifest_live 1          # plays from a manifest that is still being made; off by default
```

Limits:

- **Matroska only.** The conversion covers MKV files. MP4 and TS play natively.
- **Nvidia with a Dolby Vision decoder and display.** ClearKey playback plays natively
  (`DV_CONVERT: off (ClearKey)`).
- **An HDR10 start waits for the lookup**, up to `debug.nuvio.dv_manifest_wait_ms` (3 s by default).
  With the CM v4.0 upgrade on, so does the start of a Profile 8.1 or converted Profile 7 MKV.
- **If the picture looks wrong**, turn the conversion off.

Results on the Shield and the C9:

- **HLG, 2026-11-10.** A full-length HLG WEB-DL episode played as 8.4 with every AU from the manifest.
  That was 21151 AUs on the first run and 14707 on a resume, with 0 from the fallback. Seeks and the
  resume kept the manifest. There were 2 single dropped frames, only while scrubbing fast.
- **HDR10, 2026-12-02.** A Modal job made the 8.1 manifest of one 24.2 GB HDR10 remux in 11 minutes.
  Playback took 1600 AUs from the manifest and 0 from the fallback, with 0 dropped frames across a seek.
  The comparison of the dumped RPUs with mkvdovi's is still open for this title.
- **Byte parity, on test fixtures.** Every AU's RPU built from a manifest equals mkvdovi's byte for byte.
  The fixtures are `app/src/test/resources/dv_manifest/hdr10_81` and `hdr10_81_look`, run by `cargo test`
  in `native/rpu_builder`.

The design, with every rule and limit, is in
[docs/dv-conversion/DESIGN.md](docs/dv-conversion/DESIGN.md), section 2.8.

### The look for HDR10

The owner called the plain conversion of one HDR10 episode "a bit too dark" on the C9. Three scenes of
that episode were then compared blind in five versions on the C9. The owner picked one look as "clearly"
best. [hdr-analyze](https://github.com/tinof/hdr-analyze) writes it as `mkvdovi --look auto`; its
`docs/LOOK.md` describes the comparison.

- HDR10 manifests made from hdr-analyze `cacc0af` on carry each shot's look: L3 offsets, L8 trims at the
  100- and 600-nit targets, and L2 saturation trims.
- The player writes them into every RPU, as `mkvdovi --look auto` does (the `hdr10_81_look` fixture
  above).
- Manifests made before the look, and every HLG manifest, play with L1 only.
- Dolby Vision MKV titles with CM v2.9 metadata take the look too: a labelled Profile 8.1 track
  (compatibility ID 1), or a Profile 7 track that converts to 8.1. When the CM v4.0 upgrade rewrites
  their RPUs, each AU matched to a manifest shot gets that shot's look on top of its own L1 and trims.
  This needs a manifest of the title's HDR10 base layer. RPUs carried in BlockAdditional elements, and
  every other track, keep the plain upgrade.
- The log line of an accepted manifest names the look it selected, for example `look auto selected`.
  A `first output: graded` line follows when the player first supplies an RPU that carries it.

On 2026-12-08 the first HDR10 episode with the look played as Dolby Vision on the Shield. The owner judged
it "very good" and skipped the A/B with `debug.nuvio.dv_manifest_look off`.

### Dolby Vision metadata (CM v4.0)

The Content Mapping (CM) version comes from a manifest's RPU settings. The fork's static RPUs use CM
v4.0, which is also mkvdovi's default. In hdr-analyze's tests on the C9, the TV read L8 and L3 instead of
L2 when L254 was present.

What each level carries in an RPU the player writes from a manifest:

| Level | What it carries | Where it comes from |
|---|---|---|
| L1 | Per-shot minimum, average and maximum brightness (12-bit PQ) | The manifest's measured shots |
| L2 | CM v2.9 display trims | Neutral; the look's saturation at 100 and 600 nits |
| L3 | Per-shot offsets on L1 minimum, average and maximum | The look; neutral without one |
| L5 | Letterbox and pillarbox crop offsets | The manifest |
| L6 | Mastering display, MaxCLL and MaxFALL | The manifest |
| L8 | CM v4.0 target-display trims at 100 and 600 nits | The look only |
| L9 | Source colour primaries | The manifest |
| L11 | Content type | The manifest |
| L254 | CM v4.0 marker | Every CM v4.0 RPU |

HLG without a manifest gets a static L1. An HDR10 track with a manifest gets a static 8.1 RPU before
its first checked keyframe and after a rejection. That RPU takes L6 and L9 from the container and the
stream's static SEI. An HDR10+ track gets its L1 from its own HDR10+ metadata.

### AAC and FLAC to DTS-HD Master Audio

The per-profile setting "Transcode AAC and FLAC to DTS" is off by default. It is for a DTS upmixer such
as the HT-A9's Neural:X.

- Mono, stereo and 5.1 AAC and FLAC go to the receiver as DTS-HD Master Audio (DTS core + lossless XLL)
  when the output lists DTS-HD.
- Otherwise mono and stereo go out as the DTS core (1.5 Mbps), and 5.1 stays PCM. The output is always
  48 kHz.
- Force AC-3 and a downmix below 5.1 take priority for 5.1 tracks.
- FLAC above 48 kHz is resampled to 48 kHz. In DTS-HD MA, mono plays the same signal on left and right.
- It needs an output that accepts DTS. Bluetooth and speeds other than 1x stay PCM.

The DTS-HD writer, `dcaxll`, is LGPL code by tinof (see [Licence](#licence)). The design is in
[docs/aac-to-dts/DESIGN.md](docs/aac-to-dts/DESIGN.md).

## How the scene metadata is made (BYOK)

Nothing here is shared: you bring your own keys and accounts (BYOK). The manifests come from
`mkvdovi manifest` of [hdr-analyze](https://github.com/tinof/hdr-analyze). The maintainer runs it on a
Modal GPU. The jobs come from a Stremio subtitles add-on that also queues and serves the manifests.

A release goes to a Modal GPU, the manifest goes to a folder, and the Shield reads it while it plays:

```mermaid
flowchart LR
    A["Release (MKV)"]:::source --> B["Modal GPU: mkvdovi manifest"]:::work
    B --> C["Manifest folder"]:::work
    C --> D["Shield player: checks each AU"]:::work
    D --> E["One RPU per AU"]:::work
    E --> F["TV: Dolby Vision"]:::result
    classDef source fill:#fed7aa,stroke:#c2410c,color:#1f2937
    classDef work fill:#ddd6fe,stroke:#6d28d9,color:#1f2937
    classDef result fill:#a7f3d0,stroke:#047857,color:#1f2937
```

1. The add-on's dashboard queues a job for a played release. A play can also queue the next episode
   early.
2. A Modal app (`hlg-manifest`) claims the job on a GPU in Europe: a T4, else an L4, else an A10.
3. The job downloads the release and checks that it is HLG or plain HDR10. Then it runs
   `mkvdovi manifest --hwaccel cuda`, built from hdr-analyze's source at a pinned commit in the Modal image.
4. It uploads the manifest. The add-on stores it and serves it at `/dv/<lookup_key>.dvmanifest.json`,
   the folder the player reads.

Measured run times on Modal, one job each:

- 2026-12-02: a 24.2 GB HDR10 remux took 11 minutes.
- 2026-12-08: a 6.3 GB HDR10 WEB-DL episode, with the look, took 4.7 minutes.

To run the same chain you need:

- your own Modal account, with the Modal secrets `tailscale-auth` (`TAILSCALE_AUTHKEY`) and `hlg-worker`
  (`DV_WORKER_TOKEN`);
- a Modal proxy token (`DV_MODAL_KEY`, `DV_MODAL_SECRET`) for the wake endpoint (`DV_MODAL_WAKE_URL`);
- your own add-on deployment and tailnet;
- your own manifest folder, set in the player's "Manifest folder" setting.

The Modal GPU time is billed to your own account.

You can also skip Modal. Run `mkvdovi manifest` from hdr-analyze on your own machine and serve the folder
over HTTP. The player needs only `<lookup_key>.dvmanifest.json` files in a folder.

## What is different on the Shield

Every change below is a default, not a lock. Each Nvidia default can be reverted, by a `debug.nuvio.*` switch or
by its setting, and a saved user setting wins over the default where one exists. The full table, with the switch names, the
revert values and what to look at on the device, is in [docs/shield-todo.md](docs/shield-todo.md).

| Area | Change on Nvidia |
|---|---|
| Audio passthrough | The TrueHD and DTS-HD passthrough buffer caps are doubled. The surround decision uses the stereo, 5.1 and 7.1 probe union and the HDMI channel count. |
| Frame-rate matching | Starts in "On start" mode when nothing is saved, so the TV keeps the film's refresh rate after Stop. 25 and 30 fps titles take the exact refresh rate before the doubled one. The settle wait after a switch has a 0.6 s floor instead of 2 s, before start and on a track switch; it then waits for the HDMI audio link, as upstream does. Stabilize detection reads the display off the main thread. In "On start/stop" mode, the switch back after Stop waits 750 ms, until the video surface is gone. |
| Video decoding | Video codec queueing is async (Media3 does this by itself only from API 31). |
| HDR and Dolby Vision display | Dolby Vision plays untunnelled. Hardware DV decoders are tried first on DV displays. HDR10 metadata injection on DV strip is on. HDR video plays at Fit instead of a view-scaled aspect mode, so it can stay on an overlay plane. Dolby Vision Profile 7 is handled separately and is still in progress. |
| mpv | Decodes with direct MediaCodec (`mediacodec,mediacodec-copy`) and tone maps with `bt.2446a`, no peak detection. |
| Seek thumbnails and memory | Thumbnails start on for `mdarcy` when no mode was chosen. The low-RAM tier comes from device RAM when the buffers are off-heap. |
| UI | Opaque black window background outside playback. The device assessment has Shield notes (the system "Match frame rate", resolution matching and AI upscaling, Dolby audio processing). |
| Logs and diagnostics | The `NuvioCodecs` decoder inventory (secure decoders included), an optional render trace, and quieter network and thumbnail logs. |

Changes for every device in this branch include:
- Controller buttons in the player get default jobs: L1/R1 seek, X play/pause, Y subtitles. You can rebind them
  on the remote-buttons page.
- Native libraries are unpacked at install, as upstream's built-in Usenet engine needs. A build with
  `-ParcBuiltInUsenet=false` loads them straight from the APK.
- `libnuviothumb` is tuned for Cortex-A57 on arm64.
- Pre-blurred Cinematic glass on boxes without live blur (Android 11).
- Localhost streams report the real HTTP status, so expired links (404/410) and 416 retries are handled
  (a base commit of the fork).
- New and changed strings are translated in every locale.

What the device report of 2026-10-14 (results in [docs/shield-todo.md](docs/shield-todo.md), Round 3) found the
Shield cannot do:
- No decoder declares tunneled playback on SHIELD Experience 9.2.4. The tunneling defaults stay in the code
  but do nothing on this firmware.
- The display reports only two HDR types: Dolby Vision and HDR10 (no HLG, no HDR10+).
- There is no AV1 decoder.
- Thermal thresholds are not readable without root, so the HUD shows no Shield throttle limit.

## Build and install

This repository publishes no APK. The APK carries the DTS-HD writer (`dcaxll`), and no such binary may
reach the public repository. You build your own, with your own build host, keystore and
`local.properties`.

| | Upstream's Nuvio Arc | This branch's build |
|---|---|---|
| Package | `com.nuvio.tv.test` | `com.nuvio.tv.test.shield` |
| Launcher label | Nuvio Arc | Nuvio Arc (mdarcy ed.); debug builds: Nuvio Arc Debug |
| Settings and logins | its own | its own |

Upstream sets the label "Nuvio Arc" itself for 37 languages, German and Greek among them. Those keep it;
English, Finnish and the rest show this branch's label.

This build installs beside upstream's app and does not touch it. It does not check for updates: upstream's
releases would install as a second app.

### Build with the script

`scripts/shield_build_install.sh` builds the APK and, with `--install`, installs it on the Shield over
adb. `--release` gives the build for daily use: minified by R8, and compiled on the Shield with its
baseline profile. Without it you get a debug build, which updates the same app.

```sh
scripts/shield_build_install.sh --release --install  # the production build, on Modal (the default)
scripts/shield_build_install.sh --install            # a debug build
scripts/shield_build_install.sh --github --install   # build on a private build repository's GitHub runner
scripts/shield_build_install.sh --local --install    # build this tree on the Mac with JDK 17
```

- **Modal** builds with `scripts/cloud-build/modal_build.py` and the Modal Secret `nuvio-shield-build`.
- **`--github`** builds on a private build repository's runner, for when Modal fails or is down.
- **`--local`** builds with Gradle. It is the way to build a dirty tree or a commit that is not on origin.
  What it needs is under [Local Gradle build](#local-gradle-build).
- A cloud build needs a clean tree, untracked files included, and HEAD on an origin branch. A debug build
  takes about 20 minutes on Modal and 30 on GitHub.
- `NUVIO_CLOUD_WAIT_MIN` (default 100) bounds the wait. Exit 75 means the wait ended while the run was
  still going. Nothing is cancelled, so run the same command again to attach to it.
- `--install` installs on `$ANDROID_SERIAL` (required) with `install -r`, then compares the on-device
  SHA-256. With `--release` the Shield then compiles it with its baseline profile; the script fails
  if that does not work.

**Signing.** The builds are signed with a fixed debug key, so each new build updates the previous one in
place and keeps its data. The cloud signs with the CI debug key, which must be the same key as the local
one. The installed `.shield` package is signed with the CI key. Installing a build with another key over
it fails, so the script refuses that up front. It never uninstalls and never clears app data.

| Flag | What it does |
|---|---|
| `--suffix` | applicationId suffix (default `.shield`) |
| `--release` | Builds `:app:assembleFullRelease`, the production build, with the same signing key |
| `--benchmark` | Builds `:app:assembleFullBenchmark` (release-like, for UI timings) |
| `--debuggable` | Passes `-Pdebuggable=true`; debug builds only; use a separate suffix such as `.shielddbg` |
| `--rebuild` | Cloud: starts a new build even when a verified download or finished run of HEAD exists |
| `--allow-empty-config` | With `--local`: builds without `NUVIO_SUPABASE_URL` (compile check only) |

### One-time setup

The cloud setup is in [scripts/cloud-build/README.md](scripts/cloud-build/README.md), section "Setup".
It runs `scripts/shield_cloud_setup.py` steps in a fixed order. The first three are:

```sh
python3 -I scripts/shield_cloud_setup.py repo
python3 -I scripts/shield_cloud_setup.py secrets
python3 -I scripts/shield_cloud_setup.py ffmpeg
```

The Modal steps `modal-secret` and `modal-ffmpeg` come later in that order, and `check` comes last.

The setup and build scripts name the maintainer's private build repository and Modal profile as
constants, and refuse any other. To use your own accounts, change those constants first.

`secrets` sets the build repository's secrets, and `modal-secret` puts the same keys into the Modal Secret
`nuvio-shield-build` (names only; never commit the values):

| Secret | Content |
|---|---|
| `LOCAL_PROPERTIES_BASE64` | `local.properties`, base64-encoded |
| `DEBUG_KEYSTORE_BASE64` | A debug keystore, base64-encoded |

- `local.properties` holds `NUVIO_SUPABASE_URL` and `NUVIO_SUPABASE_ANON_KEY` plus the TMDB, Trakt,
  Simkl, MDBList, IntroDB and IMDb keys. The build reads the `NUVIO_`-prefixed Supabase names.
- [local.example.properties](local.example.properties) lists every key.
- Without `NUVIO_SUPABASE_URL` a build stops on purpose, because account login (QR / short code) would
  not work. Only `--local --allow-empty-config` builds without it.
- The keystore has alias `androiddebugkey` and store password `android`. Gradle gets it as
  `NUVIO_DEBUG_STORE_FILE`.
- The build masks the credentials and records only the property key names, never the values.

### Local Gradle build

With a filled-in `local.properties`, `./gradlew :app:assembleFullDebug -PnuvioAppIdSuffix=.shield`
builds a debug APK. `-PnuvioAppIdSuffix=.name` installs a local build next to the main app.

The DTS-HD writer needs the local FFmpeg module. Set `USE_LOCAL_FFMPEG_DECODER=true`, with
`FFMPEG_SOURCE_DIR` and `FFMPEG_BUILD_DIR`, in `local.properties`
([ffmpeg-decoder-downmix/README.md](ffmpeg-decoder-downmix/README.md)). The prebuilt AAR in `app/libs`
has no DTS-HD writer.

Gradle does not build `libnuvio_rpu.so`, the library that writes the RPUs.
`scripts/build_rpu_builder.sh` builds it with cargo-ndk, and `--local` runs it first when cargo-ndk is
installed.

- **A direct Gradle build** without the FFmpeg module has no DTS-HD transcode. Without the RPU library,
  its Dolby Vision conversion stays off.
- **`--local`** checks the APK for both protected features before the install. When the DTS-HD writer
  or the RPU library is missing, it stops there.

A direct Gradle build also differs from the script's build in version and signing:

- Without `-ParcVersionCode`, the versionCode falls back to 1568, below the script's 1580. Android
  refuses it as a downgrade over a script build.
- Pass `-ParcVersionCode=1580 -ParcVersionName=1.1.0-nt.10.shield`, the script's defaults
  (`NUVIO_VERSION_CODE` overrides the script's code).
- Gradle reads `NUVIO_DEBUG_STORE_FILE` from the environment, not from `local.properties`. Without it,
  AGP signs with its default debug key.
- Such an APK cannot update a `.shield` app signed with the shared key. Set the variable, or give the
  build another suffix.

The `Checks` workflow runs the unit tests on pull requests into `perf/shield-pass`. It builds no APK.

## Testing on the Shield

Set a switch, clear it and list what is set:

```sh
adb shell setprop debug.nuvio.<name> <0|1>
adb shell setprop debug.nuvio.<name> ""
adb shell getprop | grep debug.nuvio
```

Restart playback after a change, or restart the app for the switches marked *app* in
[docs/shield-todo.md](docs/shield-todo.md).

Log tags and lines worth filtering:

| Tag or line | What it shows |
|---|---|
| `NuvioCodecs` | Every video decoder once per app start: hardware or software, tunneled, secure, DV profiles |
| `FrameRateUtils` | Display mode switches: `Switching display mode`, `Display mode switch stabilized at`, `Restoring display mode after`, `AFR: waited … for the switch-back` |
| `PlayerViewModel` | `Track AFR settle complete:`, `Preflight AFR settle complete`, `BACK_BUFFER_RESOLVED: … lowRam=` |
| `TTFF_STAGE` | `PLAYBACK_TUNNELING: requested=… applied=…` and the other start-up stages |
| `ThumbMem` | Seek-thumbnail memory decisions (`strongBox=`, heap) |
| `NuvioNet` | `NET_CONN` lines, only for slow headers or time to first byte (1 s or more) and errors (HTTP 400 or higher, failed, canceled). `adb shell setprop log.tag.NuvioNet D` shows every line. |
| `ThumbWorker` | Per-thumbnail lines, only for decodes of 500 ms or more. `adb shell setprop log.tag.ThumbWorker D` shows every line. |
| `NuvioRender` | `RENDER_TRACE: pts= releaseInMs=` every 240th video frame, with `debug.nuvio.render_trace 1` |
| `DvShotList` | `DV_MANIFEST:` lines: the manifest lookup, its acceptance and selected look (`look auto selected`), the first output of each kind and the final counts |
| `DvCmV40Look` | `DV_MANIFEST: manifest <key> accepted for the Profile 8.1 track, …`, and refusals and drops for Dolby Vision tracks |
| `DvCmV40Upgrade` | `DV_CM40:` lines; `closed:` adds RPUs with the look and those whose L1 average plus lift passes the L1 maximum |

[docs/shield-todo.md](docs/shield-todo.md) has the device checklist for each round, the items that are still
open and a quick reference of `adb` and `dumpsys` commands.

## Features from Nuvio Arc

Everything else comes from Nuvio Arc: seek thumbnails, media-server libraries (Jellyfin, Emby, Silo), watch
party, the calendar, remote buttons, the surround engine with per-format passthrough, Dolby Vision conversion,
source ranking, the device assessment, the speed test and the stats overlay. The
[Nuvio Arc README](https://github.com/ysosrs123/NuvioTV-Fork#readme) describes them, with screenshots.
Nuvio Arc's own converter turns Dolby Vision Profile 7 into 8.1. The conversion of HLG, HDR10 and HDR10+
described above is this fork's work. Nuvio Arc is built on Nuvio; you can support the Nuvio team at
[nuvio.tv/support](https://nuvio.tv/support).

---

## Licence

This is a modified version of [NuvioTV](https://github.com/NuvioMedia/NuvioTV), changed by ysosrs123
from July 2026 onwards. Every change is in this repository's history on top of the official release
it builds on (currently 1.1.0). tinof changed it further from October 2026 onwards, for the
`perf/shield-pass` branch; those changes are in the same history (`git log main..perf/shield-pass`). It is
licensed under the [GNU General Public License v3.0](./LICENSE), the same as NuvioTV. All upstream copyright
notices, licence headers and author attributions are kept. Full credit to the NuvioTV maintainers and
contributors, and to ysosrs123 for Nuvio Arc.

Parts from other projects keep their own licences:
- TrueHD MAT packing and the downmix path: ported from Kodi (GPL-2.0-or-later), see
  `ffmpeg-decoder-downmix/NOTICE.md`.
- Audio passthrough engine: official pull request 3107 by halibiram, with ram130. Media servers:
  official pull request 3728 by tapframe.
- dcaxll writer (LGPL-2.1-or-later) by tinof: the DCA core + XLL writer behind the DTS-HD MA
  transcode, copied from the owner's `dts-hdma` repository, see
  `ffmpeg-decoder-downmix/src/main/jni/dcaxll/PROVENANCE.md`.
- FFmpeg (LGPL-2.1-or-later): audio decoder built from FFmpeg 9.1, recipe in
  `scripts/build_ffmpeg_libs.sh`. The AAR in `app/libs` holds FFmpeg 7.0.2 (recipe in
  `.github/workflows/build-ffmpeg-decoder.yml`). Headers only under `app/src/main/cpp/third_party/`.
- dav1d by VideoLAN and the dav1d authors (BSD-2-Clause) for software AV1 decoding, with
  cpu_features by Google (Apache-2.0).
- libdovi by quietvoid (MIT). Matroska extractor files from AndroidX Media3 (Apache-2.0), changed.
- Release group lists from TRaSH Guides (MIT).
- Fonts Atkinson Hyperlegible Next, Source Sans 3, and the subtitle fonts Roboto, Montserrat, Noto Sans
  and Asap Condensed (SIL Open Font License 1.1, texts in `app/src/main/assets/licenses/`).
- Watch party avatars: made with DiceBear and Twemoji, under CC BY 4.0, CC0 1.0 and the Bottts terms.
  They are credited in the app under Settings > About > Licenses & attribution and are not covered by the GPL.
- Calendar episode times come from TVmaze's schedule service and TheTVDB (metadata provided by TheTVDB),
  credited in the app under Settings > About > Licenses & attribution.
- Other service logos and names belong to their owners and only show which service the app connects to.
- Prebuilt libraries that come unchanged from the official app are covered by the official project's
  sources and notices.

This fork is not affiliated with or endorsed by the NuvioTV project, by Nuvio Arc or by any of the services
named. It uses the TMDB API and Trakt but is not endorsed or certified by TMDB or Trakt.
