# Roadmap log

History for [`ROADMAP.md`](../ROADMAP.md): the full text of each progress-log step, the measurements and the
finding IDs the roadmap items cite. `ROADMAP.md` keeps the current status, the open work and a one-line log;
the detail is here, newest first.

Finding IDs: `A-M*`, `A-C*`, `B*`, `C*`, `D*` come from the first assessment; `W*`, `A1`–`A7`, `P-*`, `H*`
from the second. Line numbers are as of commit 8db45982c.

From 2026-10-16, roadmap steps carry stable IDs (`<item>.<n>`, for example `R2.1`), and entries from then
on name the step ID and the PR.

## 2027-01-01: R2.4 "On start" is the Nvidia default, and S4.1 the UI rate (PR #149)

- [R2.4][device][owner][new-build] Hot-Stop test: loop HDR titles whose rate differs from the UI mode (start,
  play 60–120 s, Stop), rotating arms A/B/C = `afr_restore_delay_ms` 0 / 750 / 3000 (each with
  `afr_restore_skip 0` set explicitly) and D = `afr_restore_skip 1`. Every arm runs with Frame Rate Matching
  "On - start and stop": under "start only" the player never switches back (`AfrUiModeRestore.onClose`), so
  arms A–C would test no delay. The M2 snapshot restores the profile's mode afterwards. A Stop is "hot" when `NvTsecHdcpReadCaps
  failed` appears in the 30 s before it. Record hot and cold Stops and hangs per arm. Gate: the per-arm table
  is in the log; "start only" (R2.3) is there either way; a delay arm becomes the default only with at least 5 hot
  Stops and no hang on it, and otherwise the fault is documented with no fix claimed. Needs: M2.1.
- [S4.1][device][owner] UI refresh rate A/B: the M1 Home journeys at the current UI rate and at 50/60 Hz.
  Gate: numbers in the log; owner decides. Needs: M1.2.

- **Decided 2027-01-01 (owner), S4.1:** the UI stays at 23.976 Hz. Films at that rate start and stop without a mode
  switch. The 50/60 Hz journeys were not run, so there are no numbers.
- **Decided 2027-01-01 (owner), R2.4:** the hot-Stop session is skipped, and Frame Rate Matching "On start" (`START`)
  replaces "On start/stop" as the Nvidia default. Only skipping the switch-back removes the mode set at Stop
  (H4), and a clean run of 30 Stops could not tell the delay from no delay (H5). The cost: after a 25 fps
  title, the TV stays at 25 Hz until something asks for another rate.
- **Change:** `defaultFrameRateMatchingMode` returns `START` on Nvidia. A saved mode and the old on/off switch
  still win, and other boxes stay on `OFF`. A film that took another resolution still switches back.
- **Evidence:** `FrameRateMatchingDefaultTest` and the app unit tests in CI on PR #149.
- **Not covered:** nothing ran on the Shield, and no per-arm table exists, so no delay is claimed as a fix for
  incident 01. The device assessment still suggests "On start/stop" when matching is off, also on Nvidia.
- **Resolution:** both steps closed by the owner's decision.

## 2026-12-29: Kodi Tegra's Vulkan path as the reference for DV1.2 (PR #148)

The owner asked what `bb-qq/kodi-tegra` (at `e09353ad28`), a Kodi fork for the Shield with a 10-bit Vulkan
video path, offers this fork, and asked for the useful findings in the roadmap without its upscaling.

- **Useful:** its code takes the decoder's 10-bit output through an `ImageReader` into Vulkan and reads the
  raw planes, the open question of G-A. Its reader uses `YUV_420_888`; G-A named only PRIVATE.
- **Changed:** DV1.2 names the reference and what the probe logs. DV5.11 follows the import rules and keeps
  the reader's images few. DV5.3 works on integer code values. `DESIGN.md` 2.9 holds the rules and what not
  to copy, section 3 the GPU figure and the load signal. The G-A rows allow both reader formats.
- **No change to playback:** 4K HDR and Dolby Vision already go from the decoder to a hardware overlay
  (resource check of 2026-10-26), so its direct 10-bit output adds nothing there. Its 4K HDR path would
  replace converted Dolby Vision with HDR10, as Dolby Vision bypasses it.
- **Not checked:** nothing ran on the Shield. The timings are its author's, and the range error is
  calculated. G-A stays not run, and no step closed.

## 2027-01-02: U1.5 sync onto upstream 1.2.0-arc.10.2 (PR #150)

- [U1.5][desk] Rebased `perf/shield-pass` from `9ea40b62f` onto `b09202cd6` (tag 1.2.0-arc.10.2, no official merge):
  18 upstream commits behind, 162 fork commits, all replayed; the new tip is `d46df54dd`. Tags:
  `sync/2027-01-02/old-{perf,main,base}`. Published on 2027-01-02 with one atomic leased push: `main` `e216dcd2f` →
  `b09202cd6`, `perf/shield-pass` `9ea40b62f` → `d46df54dd`. Upstream had not moved, and drift issue #147 closed.

**Classify (tier `fanout`, 6 analysts and a critic):** 7 files conflicted in the trial merge, and 28 fork commits
touched files upstream changed: 0 drops, 0 protected asks, 4 keep-resolve, 2 keep-adapt, 22 keep-clean. The claims
behind the two adapts were checked by hand. The critic settled seven points where groups disagreed.

**Dry-run (U1.12):** 6 predicted stops, 6 real. The rebase ran in one subagent, 4 minutes, without a compile.

**Decisions (owner rule, no owner question before the publish):**

1. Upstream `6d853062e` rebuilt the track frame-rate switch. The fork keeps its 0.6 s settle floor, its sound hold and
   its delayed switch-back (`afr_settle_ms`, `afr_quiesce_av`, `afr_restore_delay_ms`). Upstream's sound watch is left
   out of the fork path, so `debug.arc.afr.sound` has no effect.
2. Upstream's new PCM-only screen check is taken as upstream has it: it reads the plain probe, not the fork's union,
   which would make it fire more often and could turn the DTS transcode into PCM.
3. The sync test's FLAC clip gets no exemption from the FLAC to DTS-HD MA transcode. That changes a protected feature
   and waits for the owner.

**Edits outside conflict markers, inside the owning commits**

- `223f4df2b` (frame-rate switches): `settleOrCorrect` takes the fork's anchor and floor;
  `PlayerDisplayModeExitEffect.kt` decides through `AfrUiModeRestore.onClose` and keeps the delay; a second switch
  for a corrected rate reuses the first quiesce; `switchToSourceStream` ends a quiesce before its second generation
  bump; the lossless default reads the fork's quiesce as well.
- `0a802722e` (playback defaults): `SyncTestScreen.kt` passes the applied tunnelling state.
- `4d23170ae` (audio defaults): `keepTriedAudioDelay()` detects the route with the fork's HDMI pin.

**Evidence**

- `verify` without waivers passes: 153 identical, 9 changed, 0 dropped, 0 new. The AAC to DTS transcode lost 0 of
  7,052 protected lines (25 commits), HLG to Dolby Vision 0 of 24,092 (46 commits).
- `judgement`: 13 differing paths, all declared.
- Independent review (Opus, medium): no defect. Two notes: no unit test covers the re-entry guard or the new quiesce
  end, and upstream's early-switch "still settling" test uses 2 s.
- `Checks`: run 53269095805 on `d46df54dd`, second attempt, is green: 18,710 tests, 0 failures, 15 skipped. The
  baseline has upstream's known `testHttpError404` failure. The first attempt failed on upstream's
  `ParallelRangeChunkLeaseTest` (`every chunk freed exactly once expected:<24> but was:<23>`), which this log already
  lists as an upstream test that fails now and then; the fork changes neither it nor its code.
- A Modal debug APK of `d46df54dd` (app `ap-Dxg0KbJiV9uK4W3NvhM5tA`, 22 minutes) passes `protected-apk`. It was not
  installed.

**Open, for the owner**

- Shield check: a 24p title should log `Track AFR settle complete` with the 600 ms floor, and a Stop under
  "On start/stop" should log `Restoring display mode after 750ms`.
- Shield check: the first TrueHD title and the first transcoded title must not log `SURROUND_SCREEN_PCM_ONLY`.
- Decide decision 3.
- Step 6.5 of the sync skill still says `--local`. After the candidate is pushed, the Modal build works and is the
  script's default. A `--local` build also failed here: two native tasks fail under the Gradle configuration cache
  in a fresh worktree, and `local.properties` names an FFmpeg folder that is gone from the Mac.

**Resolution:** U1.5 stays open as the recurring sync step; this sync is published.

## 2026-12-27: U1.5 sync onto upstream 1.2.0-arc.10.1 (PR #145)

- [U1.5][desk] Rebased `perf/shield-pass` from `25f2e77b8` onto `e216dcd2f` (tag 1.2.0-arc.10.1, which merges official
  NuvioTV 1.2.0-beta.10): 504 upstream commits behind (84 first-parent), 156 fork commits. 155 were replayed and one was
  dropped; the new tip is `bf2de8a9a`. Tags: `sync/2026-12-27/old-{perf,main,base}`. Published on 2026-12-27 with one
  atomic leased push: `main` `0a1a57708` → `e216dcd2f`, `perf/shield-pass` `25f2e77b8` → `bf2de8a9a`. Upstream had not
  moved, and drift issue #134 closed.

**Scope.** The owner first asked for no new features except sound. A replay test showed that the 6 sound batches alone
conflict in 5 files, and all fixes without the features in 152, because the fixes build on the features. The owner then
chose the full sync.

**Classify (tier `fanout`, 9 analysts and a critic):** 49 files conflicted in the trial merge, and 51 fork commits touched
files upstream changed. The evidence behind the drop, the partial drops and the main adapts was checked by hand. The
critic found what no conflict would show: two new upstream tests that fork code fails, and two groups that
disagreed on where to exempt the DTS-HD MA transcode.

**Dry-run (U1.12):** 26 predicted stops, 21 real. The rebase ran in one subagent, 21 minutes with its compile and tests.

**Owner's decisions (2026-12-27):**

1. Full sync, features included.
2. Drop `e881f2b3b` (Trakt and Simkl history at start-up; upstream has it in 9a17e5ac6), and the parts upstream now covers
   of the commits for racing CI tests, the audio thread test and the Dolby Vision Profile 7 dialog.
3. The manifest settings page takes upstream's lighter Card: two import lines of a protected commit.
4. The Dolby Vision rows stay visible above "More options". The AAC to DTS row sits inside it, on the Sound page.

**Silent breaks fixed inside the owning commits**

- Upstream's new "DTS-HD as its DTS core" route would have taken the AAC and FLAC transcode to DTS-HD MA, whose buffers hold
  several units. `IecPassthroughAudioSink` exempts it, with two new tests.
- Upstream's decoder crop took the saved aspect mode and so skipped the fork's HDR Fit lock. It gets the applied mode.
- Upstream's new Trakt tests need a client id that is not blank. `Checks` now sets a placeholder; without it every later
  pull request would have failed 12 tests.

**Evidence**

- `verify` without waivers: the AAC to DTS transcode lost 0 of 7,010 protected lines, HLG to Dolby Vision 2 of 24,023, the
  imports of decision 3. It passes with 14 path waivers: 8 files where upstream's version replaces the fork's, and 6
  fork files changed on purpose.
- `judgement`: every differing path is declared.
- Independent review (Opus, medium): no blocker, two notes (Q6.24, Q6.25).
- `Checks`: run 52103834448 on `bf2de8a9a` is green, 18,253 tests, 0 failures, 15 skipped. The first candidate failed run
  52100920869: a merged variable had taken over a name that upstream's `StillBackdropTest` looks for in the source.
- A local release APK of `bf2de8a9a` builds, passes upstream's new library check and `protected-apk --stamp`. It was not
  installed. Modal refused the build (workspace spend limit), and the 8 GB GitHub runner hit its 45 minute limit.

**Open, for the owner:** nothing has run on the Shield. First checks: an E-AC-3 Atmos title on the HT-A9 with a pause and a
seek (Q1.7), AAC to DTS-HD MA (Q6.11), an HLG title with Dolby Vision conversion, and Crop on an SDR title.
`scripts/shield_measure.py`'s `settings` journey needs new keys, as the settings menu changed (M1.6).

**Resolution:** U1.5 stays open, as it repeats at every sync.

## 2026-12-23: DV4.21 Live client and edge wait (PR #144)

- [DV4.21][desk] Live client and edge wait behind `debug.nuvio.dv_manifest_live`, off at first: version 1 first, then the live manifest; it waits for the next chunk only with at least 15 s buffered and falls back at once otherwise. Gate: JVM tests for a slow
  edge, a low buffer, a seek past the edge and during a wait, a lost network, a stopped job, a new extractor, and a replay that finds version 1.

**Gate evidence (2026-12-23, PR #144).** `Checks` on the PR compiles the app and runs every unit test. `LiveManifestPlaybackTest` and `LiveManifestFeedTest` hold the gate's cases: a slow edge, a low and a draining buffer, a seek past the edge and one during a wait, a lost network and a busy server, a stopped job, a new extractor, and a replay that finds version 1. 52 injected faults were each noticed. The switch stays off until DV4.22 has passed on the Shield.

## 2026-12-22: DV4.20 Native reader for live manifests (PR #143)

- [DV4.20][desk] Native reader for live manifests: the `dovi_rpu_builder` pin moves to hdr-analyze P15.6, and append, "not there yet", skip and complete reach JNI and `PlaybackManifestSession`. Gate: fixture
  tests where joined chunks give version 1's RPUs, a test that appends while frames are read and the session closes, version 1 tests unchanged.

- **Change:** `libnuvio_rpu.so` moves to hdr-analyze 149f3e5 and reads a live manifest (`native/rpu_builder/src/live.rs`): one handle for the manifest and its matcher. `PlaybackManifestSession.openLive` and `append` take the header and the chunks. `next` answers `Pending` for an AU no chunk covers yet. Until DV4.21 the callers skip it and use their fallback.
- **Evidence:** `cargo test` 77 passed, `cargo test --features jvm-tests` 94 passed. `live_tests.rs` cuts the fixtures into chunks and gets version 1's verdict and RPU for every AU, with and without a look, across shot borders and seeks. The crates' code that writes RPUs and the fixtures did not change between the pins. `PlaybackManifestLiveSessionTest` appends, reads and closes from three threads. The app's unit tests ran in the PR's `Checks`.
- **Review:** CodeRabbit and Codex: LGTM.
- **Not checked:** nothing ran on the Shield (DV4.22).

## 2026-12-22: DV8.9 The look's lift stops at its target (PR #142)

- [DV8.9][desk] The look's lift on a CM v2.9 RPU stops at the look's average target (owner, 2026-12-22).
  Retail CM v2.9 streams store most dark shots' L1 average as the 819 floor, above the measured mean the
  lift was sized on, so L1 plus L3 landed past the target. Gate: `cargo test` and `cargo test --features
  jvm-tests` with an RPU at the floor (red before), one at the mean, one below it and one above the target.

- **Why:** a review of the CM v2.9 upgrade on 2026-12-22 found that DV8.5 added the whole lift to the stream's average. In three retail CM v2.9 cuts, 100%, 86% and 70% of the frames store the average as exactly 819. On one film's stored manifest, 44% of the frames have a measured mean below 819; with the stream at the floor, the median dark shot landed at 1120 against a target of 901.
- **Change:** `ShotLook` carries the lift with its target, and `cm_upgrade.rs` writes the smaller of the lift and what the RPU's own L1 average still lacks of the target. No shot gets more than before. The owner's rule of 2026-12-09 ("lift on colorist L1") changes with it; L1 and the trims stay.
- **Evidence:** `cargo test` 66 passed, `cargo test --features jvm-tests` 82 passed. `the_lift_stops_at_the_looks_target_and_never_grows` covers an average at the floor (82 instead of 301), at the mean, below it and past the target. CI on PR #142.
- **Review:** CodeRabbit: LGTM. The Neon extra pass was skipped (about 30 lines of arithmetic, each branch tested).
- **Not checked:** the picture on the C9 (DV8.7). The averages of the film whose manifest was used were assumed at the floor, not read.

## 2026-12-22: M2.2 The build check ignores docs-only commits (PR #140)

- [M2.2][desk] The `new-build` probe in `.claude/workflow.md` accepts an installed build when only Markdown and
  `docs/` changed since its commit. Today every roadmap edit marks the build as outdated and blocks the
  `new-build` steps. Gate: run against a build log fixture, the probe passes with only docs commits after the build
  and fails with one code commit after it.
  - **Resolution:** the probe hands the installed APK's hash to `scripts/shield_build_current.sh`, which compares the
    tree of the logged commit with HEAD, so a build made before a rebase merge still counts. Markdown in an asset
    folder of the app (`assets/`, `native/usenet/licenses/`) is in the APK and counts as code, and so does a source
    file moved into `docs/`.
  - **Evidence:** `scripts/tests/test_shield_build_current.py` (12 tests) runs the script and the probe line of the
    contract against a build log fixture; the gate's two cases are
    `test_the_contract_probe_asks_about_the_installed_apk`. On the Shield the probe says "new build needed": the
    installed build predates Q6.7. A pass on the Shield was not seen yet.
  - The review added the Usenet notice (Codex) and paths that git always quotes (CodeRabbit).

## 2026-12-22: Q5.3, Q5.4, Q5.5 and Q5.7 dropped (owner)

- [Q5.3][desk] Proactive pressure.
  - Sample MemAvailable at a bounded cadence of its own (for example every 2 s while playing), not only in
    the 10 s `BUFFER:` block.
  - Raise LOW when `availMb − thresholdMb` falls below `SYSTEM_MARGIN_MB` + a margin, not only on
    `lowMemory`.
  - Add a `debug.nuvio.*` switch for the margin.
  - Gate: unit tests, including a pressure burst shorter than 10 s.
  - Needs: Q5.2.
- [Q5.4][desk] Nvidia default: an automatic budget of about 300 MB on 3 GB `mdarcy` (`BufferSizing.kt:17`).
  - Since the sync of 2026-10-31 a sized-down budget grows back towards 500 MB on `mdarcy` (c5b872833,
    `BufferMemoryKeeper.tendGrowth`), and `spareMb` lost the 32 MB arena reserve. This step and Q5.5 must cover
    that path, and the Q5.2 baseline needs a build with it. Line references here predate that sync.
  - Count the parallel chunk window inside the budget (`BufferSizing.kt:81`). Since the sync of 2026-10-26,
    `spareMb` keeps a 28 MB margin (47d1c5834) instead of 100 + 40 MB, so measure the baseline again first. Since
    the sync of 2026-12-02 the margin is 164 MB when swap is used up at a film's start on boxes of up to 3.2 GB
    (`BufferSizing.sizingMarginMb`), which the Shield with full swap is.
  - Gate it by `DeviceProfile`, with a revert switch and a row in `docs/shield-todo.md`.
  - Gate: unit test.
  - Needs: Q5.2.
- [Q5.5][desk] Hysteresis.
  - Ease a level only when the room covers the added amount plus a margin, and hold 3–5 min after a
    critical event (`BufferMemoryKeeper.kt:138-141`, `:248`).
  - Keep trimming idle memory while pressure lasts, at most every 30 s, and log only trims that free
    memory (`:133`).
  - Gate: unit tests, including allocations that go idle after a level change.
  - Needs: Q5.2.
- [Q5.7][device][new-build] The Q5.2 run on a build of HEAD plus Q5.3–Q5.5, with everything else the same.
  - Gate: in one 30-minute run, no more skips and direct-reclaim windows than the Q5.2 baseline (1 skip,
    0 windows), no rebuffers, and buffer ahead never under 8 s (owner, 2026-12-21: no worse than the
    baseline, since a baseline of 0 windows cannot be beaten).
  - Needs: Q5.2, Q5.3, Q5.4, Q5.5.
- **Decided 2026-12-22 (owner):** drop the three buffer changes and their check run; not taken: a re-read against the
  current buffer code first. The Q5.2 run of 2026-12-21 showed 1 one-frame skip and no direct reclaim in 30 minutes,
  against 12 stutter events in 5 minutes in October.
- The stutter priority ended with them (owner). Q5.6 moved to the frame pacing and decode-path priority. T3, which
  waited for Q5.7, stays parked (owner).
- **Context of the Q5 item until this day:**
- **Status:** Open. Q5.8 and the Q5.2 baseline are done, the baseline nearly clean ([log](docs/ROADMAP_LOG.md));
  Q5.1's gate is pending, and Q5.3–Q5.7 are open, Q5.3–Q5.5 and Q5.7 waiting for the owner.
- In 5 minutes of a 4K HDR title with DTS-HD passthrough over Wi-Fi, SurfaceFlinger showed 12 stutter
  events: 10 app-side skips of 1–7 frames and 2 late presents.
  - 11 of the 12 fell in windows of heavy page-cache refaulting, and the worst coincided with the only
    direct-reclaim burst.
  - This is a correlation; it is not yet shown to be the cause.
- The player holds a 500 MB buffer on 3 GB boxes (`BufferSizing.kt:17`).
- Pressure handling reacts only to the system `lowMemory` flag (`BufferMemoryKeeper.kt:126`), sampled only
  in the 10 s `BUFFER:` log block (`PlayerRuntimeControllerPlaybackEvents.kt:397-408`).
- The restore steps let the buffer grow back into reclaim (`BufferMemoryKeeper.kt:138-141`).
- **Decided 2026-11-17 (owner):** Q5.8 comes first, and the Q5.2 baseline runs on the build that has its
  fix. Q5.3 to Q5.5 wait for that baseline (`Needs: Q5.2`) and are re-read against the current
  `BufferMemoryKeeper` before they are built: it already has margin checks, capped growth and a 60 s hold.
- **Decided 2026-12-21 (owner):** Q5.2 closes on one 30-minute run instead of three, and Q5.7 runs once
  against it. No in-app session logging. The fixed title, its segment and the build are noted in the local
  session folder `~/shield-snapshots/20261219-1756-q5-2-baseline/q5-2-title.txt`.
- **Resolution:** closed by the owner's decision in the steering session of 2026-12-22. No code changes.

## 2026-12-22: Q5.1 Frame-gap script closed on the Q5.2 run (owner)

- [Q5.1][desk][device] Commit `scripts/shield_frame_gaps.py` with a `.gitignore` exception, as in M2.1.
  - It takes `--serial`, wraps every adb call in a timeout and is read-only.
  - It resolves the PID and the SurfaceView layer from the package, and drops SurfaceFlinger frames from
    before the capture started.
  - It reports coverage gaps.
  - It reports app-side skips against late presents, next to vmstat, GC and SIGKILL exits. A kill is named
    lmkd only when an lmkd line confirms it.
  - Gate: a dry run on the Shield shows both event classes with no coverage gap. The Q5.2 run of 2026-12-21
    showed app-side skips only, so it does not close this gate. Landed: PR #89; gate pending.
- **Decided 2026-12-22 (owner):** close it on the Q5.2 run. The script captured 30 minutes with no coverage gap and
  reported app-side skips; late presents did not occur, so that half of the gate stays unproven.
- **Resolution:** the script is in the repo (PR #89) and measured the Q5.2 baseline.

## 2026-12-22: S3.1 Stop phases timed and the memory snapshot off the main thread (upstream)

- [S3.1][desk] Take the `MEM_FINAL` snapshot off the main thread, and time snapshot, stop, surface clear and
  release separately (`PlayerMemoryReporter.kt:80-83`). Stop and surface clearing already run before release
  (`PlayerRuntimeControllerLifecycle.kt:90-94`); do not reorder them. Gate: phase times logged.
- **Covered by upstream:** `PlayerMemoryReporter.stopSampling` reads the memory map on its own background-priority
  thread, 3 s after the player closes. `PlayerTeardownTiming` writes one `PLAYER_TEARDOWN` line with the time of
  pause, stop, surface detach and release. When the screen is left, upstream skips the surface detach
  (`PlayerTeardownOrder.beforeRelease`).
- **Evidence:** read in the code of `perf/shield-pass` on 2026-12-22. Not measured on the Shield; that is S3.2.
- **Resolution:** closed as covered by upstream, by the owner's choice in the steering session of 2026-12-22.

## 2026-12-22: Q6.2 Plain DTS listening check dropped (owner)

- [Q6.2][device][owner][new-build] Toggle on; play AAC 2.0 at 48 kHz and at 44.1 kHz, a mono title and an
  HE-AACv2 title. Gate: logcat `DTS transcode:` line, `dumpsys media.audio_flinger` shows a DIRECT DTS
  output at 48 kHz, the HUD shows "DTS transcode", and the HT-A9 shows DTS with Neural:X.
  48 kHz AAC 2.0 confirmed 2026-10-21; 44.1 kHz, mono and HE-AACv2 pending. Needs: Q6.1.
- **Decided 2026-12-22 (owner):** drop it. The HT-A9 lists DTS-HD, so these titles go out as DTS-HD MA, which Q6.11
  checks with the same sources; Q6.12 checks the fallback to the DTS core.
- **Resolution:** closed by the owner's decision. 48 kHz AAC 2.0 as DTS was confirmed on 2026-10-21; 44.1 kHz, mono and
  HE-AACv2 as plain DTS were not checked.

## 2026-12-21: Q6.7 Denied-codec AC-3 asks the full sink check (PR #138)

- [Q6.7][desk] The denied-codec AC-3 decision asks `getSinkFormatSupport`, as the DTS one does, so speed,
  the passthrough policy and the PCM latch apply to it (today `sinkSupportsFormat` bypasses them, DESIGN
  §3). Gate: unit test with a sink whose policy denies AC-3.
  - **Resolution:** `FfmpegAudioRenderer.shouldTranscodeToAc3` asks both sink questions through the new
    helper `Ac3TranscodeDecision`: `getSinkFormatSupport` must say `SINK_FORMAT_SUPPORTED_DIRECTLY`, and
    `sinkSupportsFormat` must say yes.
  - **Decided 2026-12-21 (agent, recommended; owner may override):** keep `sinkSupportsFormat` beside
    `getSinkFormatSupport`; not taken: `getSinkFormatSupport` alone. The app's sink claims AC-3 for denied
    formats (`forceAc3Support`), but `supportsFormatInternal` re-checks the AC-3 output with
    `sinkSupportsFormat`, so the new question alone could pick the transcode and then decline the track.
  - **Evidence:** `Ac3TranscodeDecisionTest` (9 tests) in the FFmpeg module, and `FfmpegForkRoutingTest`
    (8 tests) with the local module linked. Its `deniedCodecStaysOffAc3WhenTheSinkPolicyDeniesIt` fails on
    the old single-question code, and `deniedCodecStaysOffAc3WhenOnlyTheSinkClaimsIt` fails with
    `getSinkFormatSupport` alone. Both skip in CI, which links the prebuilt AAR.
  - **Open:** `app/libs/lib-decoder-ffmpeg-release.aar` is not rebuilt, so builds on it keep the old check.
    Not checked on the Shield.

## 2026-12-21: Q1.6 Detect E-AC3 JOC (Atmos) and show it on the HUD (PR #137)

- [Q1.6][desk] Optional: detect E-AC3 JOC (Atmos) from the first syncframe and show it on the HUD (A6). Gate:
  unit test on a JOC syncframe.
  - **Covered by upstream** since the sync of 2026-11-10 (upstream commit fbd97b2d1). The Matroska
    extractor reads the first E-AC3 sample (`MatroskaExtractor.refineEac3Track`), and `Eac3Surround.refineFormat`
    turns the track into `audio/eac3-joc` when the base frame or its matching dependent frame carries JOC.
    The HUD's audio row then reads "E-AC3 JOC" (`PlayerViewModel.audioCodecLabel`, `PlayerViewModel.kt:1027`).
  - **Evidence:** `Eac3SurroundTest`, 6 tests, 0 failures on the branch of PR #137, among them
    `recognizesJocInMatroskaSamplesWithoutAnExtensionFrame` (two E-AC3 JOC syncframes) and
    `keepsOrdinaryDdpAndRejectsMissingOrMalformedAudioHeaders`.
  - **Decided 2026-12-21 (agent, recommended; owner may override):** close Q1.6 on upstream's detection and
    keep its HUD label "E-AC3 JOC"; not taken: a fork rewording to "Atmos" in upstream's `PlayerViewModel`.
    Q1.7 checks on the Shield that the HUD shows it.

- **Evidence:** `Eac3SurroundTest` (6 tests) and `AudioSourceLabelTest` (2 tests), 0 failures, run locally on the
  branch; the `Checks` workflow green on PR #137.
- **Review:** CodeRabbit found that Q1.7 still asked for the word "Atmos"; Q1.7's gate now names the
  "E-AC3 JOC" label.
- **Resolution:** closed as covered by upstream; no fork code. Q1.7 checks the label on the Shield.

## 2026-12-21: Q1.4 Passthrough buffer scale 1 against 2 over seeks (PR #136)

- [Q1.4][device] `hbr_buffer_scale` 1 against 2 over 10 seeks: time from `SEEK_READY` to the first advance of
  the AudioTrack playback head (logcat), and underruns. Gate: numbers in the log; the ×2 cap kept or dropped.
  - **Measured 2026-12-21** on the release build of `perf/shield-pass` (the Q2.7 roadmap close), Shield →
    HT-A9 → C9, one DTS-HD MA 7.1 title, forward seeks of 10 s every 10 s. Session folder
    `~/shield-snapshots/20261221-1234-q1-4-hbr-buffer-scale/`; the restore ended clean (drift 0) after both runs.
  - The switch acts on the platform passthrough route only, so both runs had `debug.nuvio.hbr_iec=0`. The
    packer, the default since PR #42, sizes its own track and never reads the scale. The scale is read when a
    title starts, not at each seek, so each size got its own start.
  - The app logs no line for the first advance of the playback head. The run used `SEEK_READY`, the audio
    HAL's output start, the app's `audio_underrun` events and AudioFlinger's "pause because of UNDERRUN".

    | Scale | Track buffer | Seeks | Seek to first frame, median (range) | App underrun events | AudioFlinger pauses per seek | HAL underruns | `restartIfDisabled` | Owner |
    |---|---|---|---|---|---|---|---|---|
    | 1 | 122,880 bytes | 20 | 135 ms (73–193) | about 5 a second | 1.9 | 0 | 0 | stutter and sound out of sync at the start |
    | 2 | 245,760 bytes | 8 | 127 ms (88–161) | 0 | 37 | 8, one at almost every seek | 1, at the start | sound out of sync |

  - The first two of the ten seeks at scale 2 fell on the restart of the title and are left out. Click to
    playing was 5.3 s at scale 1 and 5.7 s at scale 2.
  - Reading: the seek time does not differ. Neither size plays DTS-HD MA cleanly on the platform route, as on
    2026-11-03 (Q1.2). TrueHD was not measured.
- **Decided 2026-12-21 (owner):** the ×2 cap stays. One title with one run per size does not show the plain
  caps as better, and the packer route never reads the scale.
- **Evidence:** per-seek tables in `q1-4/result.txt` (scale 1) and `q1-4-scale2/result.txt` (scale 2) of the
  session folder, one `dumpsys media.audio_flinger` per scale (track buffer 122,880 and 245,760 bytes) and the
  scrubbed logcats. Full unit gate green on the branch.
- **Method:** a first run changed the switch between seeks. Media3 sizes the track when the sink is configured,
  so all 20 seeks ran with the plain buffer, and they are the scale 1 row. The comment at
  `passthroughBufferCapBytes` said "at each track open"; this PR corrects it and the row in
  `docs/shield-todo.md`.
- **Review:** CodeRabbit, no finding.
- **Resolution:** closed on the numbers above and the owner's decision to keep the ×2 cap.

## 2026-12-21: Q5.2 Stutter baseline on one 30-minute run (PR #135)

- [Q5.2][device][new-build] Baseline on a build (`scripts/shield_build_install.sh`) of unchanged HEAD with the same build type, package and
  settings that Q5.7 will use.
  - Take it once the device state has settled (at least 1 day of uptime).
  - Use one fixed 4K HDR, DTS-HD, Wi-Fi title from the same start position, and one 30-minute run (owner,
    2026-12-21; three runs before).
  - Keep the title, segment, settings and device state frozen until Q5.7.
  - Not a Dolby Vision remux until Q5.8 is fixed: that title filled the Java heap within 2 minutes.
  - Gate: skips, direct-reclaim windows and SIGKILL exits per run in the log, from
    `scripts/shield_frame_gaps.py`. The first run that shows both event classes with no coverage gap also
    closes the Q5.1 gate.
  - Needs: Q5.1 (code).
- **Decided 2026-12-21 (owner):** one 30-minute run instead of three; Q5.7 runs once against it, with a gate
  of no more skips and direct-reclaim windows than this run. No in-app session logging.
- **Build:** release build of `perf/shield-pass` (the Q2.7 roadmap close, after the 2026-12-17 sync), built in
  the cloud and installed on 2026-12-19; the installed hash matched the build log. Uptime 2 days 13 h.
- **Title:** a 4K HDR10 HEVC UHD remux (plain HEVC decoder, no Dolby Vision) with DTS-HD MA 5.1 IEC
  passthrough, over Wi-Fi. The player resumed it at 1:01:07; the capture ran 30 minutes from about 1:02:30.
  The title and segment for Q5.7 are noted in the local session folder.
- **Result** (`shield_frame_gaps.py capture --seconds 1800`): 43159 frames, 0 coverage gaps.
  - 1 app-side skip of 1 frame (83 ms gap), with MemAvailable 988 MB and no reclaim in its window.
  - 0 late presents, 0 stalls.
  - 0 direct-reclaim windows: `allocstall` 0, `pgscan_direct` 0; kswapd scanned 49558 pages.
  - `workingset_refault` 14422, `pswpout` 2553 pages, `pswpin` 17.
  - MemAvailable 975–1035 MB, SwapFree about 57 MB. 0 SIGKILL exits.
  - Capture in `~/shield-snapshots/20261219-1756-q5-2-baseline/frame-gaps/113701/`.
- **Reading:** the October run had 12 stutter events in 5 minutes on this kind of title; this build shows
  almost none. The owner list asks whether Q5.3–Q5.5 and Q5.7 still run.
- **Q5.1:** the run showed app-side skips only, no late presents, so it does not close the Q5.1 gate.
- **Review:** CodeRabbit found that Q5.7's gate of "below the baseline" could not pass with 0 reclaim
  windows; fixed with the owner's no-worse-than-baseline wording.
- **Resolution:** closed on the one run, by the owner's rule above.

## 2026-12-19: Q2.7 What the pre-start AFR settle hold delays (PR #133)

- [Q2.7][desk] The preflight "AFR settle complete" line logs 0.6–1.2 s after `PLAYBACK_STARTED`, so the hold may
  not hold the start. Read `startPlaybackThroughAfrGates` and say what the hold delays. Gate: the answer in the
  log, with a unit test if the hold is not applied. Answer for the code since the sync of 2026-11-14.
- **Answer:** the hold is applied. It delays `play()`, not the opening of the stream or the decoder. It runs
  while the player prepares, so it costs time only when the first frame arrives before the hold ends.
- **Code:**
  - `beginAfrSettleHold` sets `afrSettleHolding` before `prepare()` when the preflight changed the display mode.
    For ExoPlayer that needs a frame rate cached from an earlier play; a first play switches on the track-AFR
    path, which has its own gate.
  - All four READY starts go through `startPlaybackThroughAfrGates`, which returns while the flag is set. The
    start in the first-frame callback checks the same flag.
  - When the hold ends, it starts playback itself if the first frame (tunnelled: READY) is already there.
    Otherwise the first frame starts it.
  - On Nvidia the 600 ms count from the stabilized switch (`afrSettleAnchorElapsed`), then until the HDMI audio
    link is up, at most 3 s more.
  - Not gated: a play by the user or a watch party, the resume after a scrub, the 12 s first-frame watchdog, and
    the retry 1.5 s after a load error. The last two can meet a running hold only when the saved "Delay after
    refresh rate change" is long or the HDMI audio link stays down.
- **Evidence:** three starts with a switch to 25 Hz in the Shield logs of 2026-12-02 and 2026-12-03, all debug
  builds. Times count from the stabilized switch:

  | Start | Hold ends | First frame | Playing |
  |---|---|---|---|
  | 2026-12-02 14:29 | 642 ms | 1080 ms | 1659 ms |
  | 2026-12-02 14:31 | 647 ms | 4349 ms | 6108 ms |
  | 2026-12-03 12:31 | 644 ms | 4139 ms | 5544 ms |

  The hold added nothing to these starts: it ended 0.4 to 3.7 s before the first frame. No start in the table
  had its first frame inside the hold, so that case rests on the code alone.
- **The old symptom:** on 2026-11-03 the line came 0.6–1.2 s after `PLAYBACK_STARTED`. In the three
  starts above it comes before the first frame.
- **Not changed:** no code and no test, because the hold is applied.
- **Resolution:** closed on the reading above; CI and the review are in PR #133.

## 2026-12-19: DV4.16 What a manifest wrote, in the player log (PR #132)

- [DV4.16][desk] In `DvManifestLook.kt`, `PlaybackManifestSession.kt` and
  `ShotListDvRpuSource.kt`, distinguish lookup, acceptance, selected look and actual RPU
  output. Reuse the release counters. Include a short manifest digest, profile, composer,
  look name, switch state and fallback reason without URLs or per-frame logging.
  Gate: JVM tests for graded, disabled, absent, rejected, render failure and seek/reset paths.
  Acceptance alone never reports a written grade. Verify the first output and final counts.
  Preserve measured L1 with the switch off and existing static fallback on invalid HLG input.

- **Result:** the `DV_MANIFEST:` lines (tag `DvShotList`) keep four facts apart. A missing manifest says so, with
  the profile and what the track keeps. The accepted line names the *selected* look, a 12-character SHA-256 digest
  of the manifest, the profile, the composer and the switch state. One `first output:` line per kind (graded,
  measured L1, look unknown, fallback) follows when that RPU goes to the injector. The release line keeps
  `<n> AUs from the manifest, <m> from the fallback` and adds the split of both, with the drop's reason.
- **For DV4.17:** the first-output lines appear once per track, not again after a seek; the counts run over seeks.
  Compare the digest with `shasum -a 256` of the served file. "Graded" means that the manifest's render call gave
  the shot with a known look, so a neutral look counts as graded too; the RPU dump stays the proof of the bytes.
- **Evidence:** new cases in `ShotListDvRpuSourceTest`, `PlaybackManifestSessionTest` and `DvManifestLookTest` for
  graded, switch off, no look, no manifest, refused, rejected mid-stream, render failure, unreadable look name, seek
  and Profile 8.1. The existing assertions on RPU bytes pass unchanged. `:app:testFullDebugUnitTest`: 15,502 tests,
  0 failures. Not run on the Shield.
- **Review:** CodeRabbit: LGTM.

## 2026-12-19: DV4.15 Graded HLG manifests in host tests (PR #131)

- [DV4.15][desk] Exercise the pinned reader and renderer in
  `native/rpu_builder/src/manifest_fixture_tests.rs` with synthetic v1 CM v4.0 Profile 8.4
  manifests for `PRESET` and `BT2100`. Cover absent look, L3 only and L8 with compatibility L2.
  Gate: host `cargo test` in `native/rpu_builder` compares decoded per-shot blocks and scene
  refresh against explicit expectations, including black, a cut and a reordered picture.
  Confirm the measured baseline and existing HDR10 fixtures. Record any reader restriction
  and coordinate a compatible fixture with hdr-analyze before changing the pin.

- **Result:** the pinned reader (`cacc0af`) and the renderer need no change. A look on an 8.4 manifest parses and
  renders with both composers, so the pin stays.
- **Reader restriction, for hdr-analyze's 8.4 looks (WS4.11, WS4.13):** every shot carries the same blocks. A shot
  without a grade, such as black, needs neutral values; a null or a missing entry is refused with code 8. An L3 that
  is neutral writes the measured RPU byte for byte, because every CM v4.0 RPU already carries a neutral L3. A
  neutral L8 does change the RPU, because the measured one has none.
- **Evidence:** four `hlg_*` tests in `manifest_fixture_tests.rs` on an 8-AU clip of three shots: black first, a
  cut, and a shot whose first decoded picture is not its first shown one. They compare L1, L2, L3, L8, the scene
  refresh and the composer's curves with values written by hand. With the look off, every RPU equals the static
  8.4 builder's for the shot's L1. The HDR10 fixtures pass unchanged. Native `cargo test` 65, with the JNI tests
  81; `:app:testFullDebugUnitTest` passed.
- **Not covered:** hdr-analyze writes no 8.4 look yet, so these manifests are synthetic; the comparison with its own
  output is DV4.18, the TV check DV4.17.
- **Review:** CodeRabbit: LGTM.

## 2026-12-17: U1.5 sync onto upstream 1.2.0-arc.6.1 (PR #129)

- [U1.5][desk] Rebased `perf/shield-pass` from `7be4ad9f6` onto `0a1a57708` (tag 1.2.0-arc.6.1, which merges
  official NuvioTV 1.2.0-beta.6): 429 upstream commits behind (35 first-parent), 105 fork commits. All 105 were
  replayed, none dropped, and one fix for an upstream bug was added (`e881f2b3b`, the new tip). Tags:
  `sync/2026-12-17/old-{perf,main,base}`. Published on 2026-12-17 with one atomic leased push: `main` `5a207a796` →
  `0a1a57708`, `perf/shield-pass` `7be4ad9f6` → `e881f2b3b`. Upstream had not moved, and drift issue #115 closed.

**Classify (tier `fanout`, 9 analysts and a critic):** 73 files conflicted in the trial merge, 41 of them
`strings.xml`. 37 fork commits touched files upstream changed. Verdicts: 0 drops, 0 protected asks, 19 keep-resolve,
1 adapt (`7d8d3fb20`), 1 partial (`4b131cc52`), 16 keep-clean. The evidence of the adapt and the partial was checked by
hand. Two analyst notes were wrong and are not in `shield-todo.md`: the mpv decoding default did not change at
upstream's tip, and interlaced sources do not get the field rate on Nvidia (decision 4).

**Dry-run (U1.12):** 21 predicted stops, 20 real; `a9b71dce3` was predicted and applied clean. The rebase ran in one
subagent, interrupted once at commit 7 by a usage limit and resumed there.

**Owner's decisions (2026-12-17):**

1. Aspect button: upstream's Fit/Fill button shows during tunnelled ExoPlayer playback. The fork used to hide it.
2. Liquid Glass: the pre-blurred glass stays for Frosted Glass only.
3. `AbiSelector`: the fork's 64-bit update rule for Nvidia retired. Upstream moves every box over 2,560 MB to the
   64-bit APK; a 2 GB Shield is no longer covered.
4. Publish with the 20 changed HLG to Dolby Vision lines and the extra fix below.

- **Decided 2026-12-17 (agent, by the owner rule):** interlaced 25 and 29.97 sources keep the exact rate under
  `afr_exact_first`, because its row in `shield-todo.md` already accepts the lost field rate (not taken: upstream's
  field rate).
- **Decided 2026-12-17 (agent, recommended; owner may override):** upstream's new profile-wall warmer reads the
  heap-only `lowHeap` instead of the RAM tier.
- **Decided 2026-12-17 (agent, recommended; owner may override):** the manifest folder dialog uses upstream's shared
  button and field styles, as its twin dialog now does. Upstream's new `ArcLookCoverageTest` refuses colours
  painted by hand.

**Upstream bug fixed (`e881f2b3b`):** `SimklSyncRepository` and `TraktSyncRepository` load the profile's history twice
at start-up, and a load that ended in the middle of the collector's reset was wiped while its profile still counted as
loaded. A 5 ms pause in that window reproduces the CI failure for Simkl, and the fixed code passes with the same
pause. Trakt has the same code; it was not seen failing.

**Evidence**

- `verify`: 79 commits identical, 26 changed, 0 dropped, 1 new. DTS-HD MA lost 0 of 6,976 protected lines. HLG to Dolby
  Vision shows 20 of 21,607 as lost, so `verify` ends with exit 1, and the owner approved them: 4 signatures and calls
  in `DolbyVisionExtractorsFactory.kt` carry upstream's `cuesOutOfReach`, 2 lines of `zeroRpuLevel5Nal` run under
  upstream's lock, and 14 are the dialog styling. A path waiver also hides a path's protected lines, so these counts
  come from runs without a waiver on the files concerned.
- `judgement`: all 90 differing paths declared.
- Independent review (Opus, medium): no blocker, one finding, fixed. Upstream's new letterbox check ignored the
  fork's HDR Fit lock, so the controls could cover the picture of a letterboxed HDR film.
- `Checks`: run 50109644163 on `e881f2b3b` is green, with no new failure against upstream. Three earlier candidates
  failed: run 50094155967 on two new upstream inventory tests that did not know fork code, and on a race in
  `TraktLibraryServiceDiskCacheTest`; run 50099101598 on a race in `PlayerSettingsDiagnosticsIsolationTest`; run
  50104963180 on the Simkl bug above. Both test races are fixed in the fork's commit for upstream's racing tests.
- A local debug APK of `e881f2b3b` builds, and `protected-apk --stamp` passes. It was not installed on the Shield.

**Open, for the owner:** a look on the Shield with the next build: HLG to Dolby Vision, the DTS-HD MA transcode, and
Stop and Back (the 750 ms before the switch-back now start after upstream's held player release).

**Resolution:** U1.5 stays open, as it repeats at every sync.

## 2026-12-13: Q6.22 FFmpeg 9.1 in the decoder module (PR #127)

- [Q6.22][desk] Move the linked FFmpeg from n7.0.2 to the newest release that keeps the DTS transcode bit-exact and
  encodes the 5.1 core's LFE right (owner, 2026-12-12): new static libraries, a new pinned asset, the host test
  against the same version. First check what the Dolby Vision code takes from FFmpeg. Gate: the host test passes with
  the LFE judged like the other channels, the cloud build links the new asset, then a device check of a DTS
  transcode and a Dolby Vision title.

- **Why:** the owner asked for the newest FFmpeg that works with the DTS and Dolby Vision work.
- **Change:** `scripts/build_ffmpeg_libs.sh` builds the libraries from the signed 9.1 release; the cloud build links
  the new pinned asset `ffmpeg-n9.1-1`. `ffmpeg_jni.cc` is unchanged. FFmpeg 9.1 fixes the LFE of the 5.1 core itself,
  so no patch is carried. No Dolby Vision code links FFmpeg.
- **Evidence:** DESIGN.md §12. Host test 407 checks, the LFE now at 13.8 dB SNR (n7.0.2: 3 dB); decode comparison of both
  versions; app unit tests and `scripts/tests`.
- **Device, 2026-12-12/13:** the owner reports that a DTS transcode and a Dolby Vision title play perfectly. They ran on
  the production build (`--release`, db4fe5588), which contains this branch. The app ran six hours in one process with
  no crash. The log had rotated past the DTS title, so its `transcode:` line was not captured.
- **Review:** CodeRabbit raised one finding: a relative output folder of the build script was deleted with a success
  message (fixed, `test_relative_out_dir_is_the_callers`). The Neon extra pass was skipped.

## 2026-12-12: Q6.20 5.1 AAC and FLAC as 5.1 DTS-HD MA (PR #126)

- [Q6.20][desk] AAC and FLAC with 5.1 channels go out as 5.1 DTS-HD MA when the output lists DTS-HD, else they stay
  PCM and never take the lossy DTS core (owner, 2026-12-12). Force AC-3, the Dolby Digital path for stereo-only
  soundbars and a downmix below 5.1 keep their tracks; mono and stereo output stays byte-identical; with the AAR in
  `app/libs` nothing changes. Gate: unit tests (`AacToDtsRoutingTest`, `IecDtsHdTranscodeSplitTest`,
  `DtsTranscodeTargetsTest`, `DtsTranscodeSourceTest`) and the host test with its 5.1 cases (XLL bit-exact).

- **Why:** dts-hdma learned 5.1 (`f3cc38a`), but the app sent 5.1 tracks out as PCM and the JNI would have
  downmixed them.
- **Change:** DESIGN.md §11. The renderer passes 6 channels to the JNI, whose encoder, XLL stage and sink format
  follow that count; the format's 6 channels open the 8-channel HDMI carrier. `AacToDtsRouting.surroundAllowed`
  holds the settings that have priority, and the sink and the renderer get the same answer.
- **Evidence:** host test 407 checks (FFmpeg n7.0.2, ASan and UBSan): 5.1 AAC at 48 and 44.1 kHz with reset and
  seeks, 5.1 FLAC at 16 and 24 bits with side and back surrounds bit for bit at 48 kHz, largest unit 9300 B
  (bound 11951). The 27 mono and stereo streams hash as before. `:app:testFullDebugUnitTest` 13,084 tests with
  the local module; the `Checks` workflow ran on PR #126 with the AAR.
- **Device, 2026-12-12** (APK of 166721ce1, Modal): the owner reports a 48 kHz 5.1 title plays flawlessly. Own IEC
  engine, 192 kHz, 8 channels, 0 underruns; the decoder thread takes 32 to 34 % of one core. Snapshot:
  `~/shield-snapshots/20261212-1512-q6-20-51-install/`.
- **Found:** FFmpeg n7.0.2's dcaenc builds the 5.1 core's LFE from the right surround. Only a receiver that plays
  the core hears it. FFmpeg 9.1 fixes it (Q6.22).
- **Review:** CodeRabbit raised one finding, on a buffer figure in DESIGN.md that did not name its route (fixed).
  The Neon extra pass said LGTM, with a note that on the own IEC route the sink does not ask the platform for a
  channel count; a refused 8-channel track falls back in `configure`, as for a real DTS-HD track.
- **Not covered:** 5.1 FLAC, the channel test file, seeks and the end of a title on the device (Q6.21).

## 2026-12-10: DV8.8 The player badges the Dolby Vision CM version (PR #125)

- [DV8.8] The player shows the CM version the TV gets for a Dolby Vision picture (owner, 2026-12-09): a
  gold badge after the DV badge, with the built-in badges and with an imported pack ("CM 2.9", "CM 4.0",
  "CM 2.9 → 4.0", filled "CM 2.9 → 4.0 LOOK"), and the same at the end of the stats HUD's DV row. It
  follows what the upgrade did, not its settings. The desk side is the add-on's H1.29 design. Gate:
  `DvCmStatusTest`, `PlayerBadgeCmTest` and a report test each in `DvCmV40UpgradeTest` and `DvCmV40LookTest`.

- **Why:** the owner could not tell from the player whether a title played its own CM v2.9, the CM v4.0 upgrade made on the box, or the manifest's look; only logcat said so.
- **Change:** `DvCmV40Upgrade` tells the playback stats session once per extractor that an RPU became CM v4.0, and once that one took the look; `DvCmStatus` combines that with the source's CM version from the first RPU read before any rewrite. `PlayerMediaInfo` carries it while a Dolby Vision picture plays, `withCmBadge` puts a gold label badge after the DV badge (built-in or pack, else last), and the HUD's DV row ends with the same words.
- **Evidence:** the full JVM suite 13,076 tests, 0 failures; `DvCmStatusTest` 2, `PlayerBadgeCmTest` 4, a new report test each in `DvCmV40UpgradeTest` and `DvCmV40LookTest`; CI on PR #125.
- **Review:** CodeRabbit: LGTM. The Neon extra pass was skipped (small change; weekly pool kept for advice).
- **Not checked:** the badge on the Shield's screen; it shows on the next APK.

## 2026-12-09: DV8.6 CM v2.9 titles take their manifest's look (PR #124)

- [DV8.6][desk] A labelled Profile 8.1 or converted Profile 7 Matroska track fetches, checks and matches
  its playback manifest, and the two in-band upgrade sites take each AU's shot; the BlockAdditional path
  and every other track stay on plain DV8. The setprop `debug.nuvio.dv_manifest_look=off` also turns it
  off. Gate: the plan's JVM tests (both in-band sites, Tracks before Info, seek reset, rejection and
  `applyLook = false` give plain DV8, converted HDR10/HLG, Profile 5 and 8.4 open no second session, the
  overshoot count in `DV_CM40: closed:`), `ProtectedDvExtractorTest` and `ShotListDvRpuSourceTest` green.

- **Why:** DV8.5 (PR #123) gave the library the call; nothing in playback used it.
- **Change:** `DvCmV40Look.kt` opens one manifest session per labelled Profile 8.1 (compatibility ID 1) or converted Profile 7 track once its TimestampScale is known (also when Tracks precede Info), checks source and track, and matches each AU; the two in-band upgrade sites pass the AU's shot to `DvCmV40Upgrade`, the BlockAdditional path keeps the plain upgrade, and a rejection or failure drops to plain DV8. The fetch now also fires when the CM v4.0 upgrade is on. `DV_CM40: closed:` counts RPUs with the look, overshoots and shot starts without a stream scene refresh.
- **Evidence:** the full JVM suite 13,068 tests, 0 failures; `DvCmV40LookTest` 19, six new `MatroskaRpuInjectionTest` cases; `ProtectedDvExtractorTest` and `ShotListDvRpuSourceTest` green; nine mutations each caught; CI on PR #124.
- **Review:** CodeRabbit and the Neon extra pass: LGTM.
- **Decided 2026-12-09 (agent, routine):** DV8.7 no longer needs H1.29. `releases.may_carry_hlg` already makes a never-requested release with a DV tag eligible, so the desk offers its job; H1.29 only renames the button and re-offers old Dolby Vision answers, and it runs on the Oracle host (`[design]`).

## 2026-12-09: DV8.5 The library writes a manifest's look into CM v2.9 RPUs (PR #123)

- [DV8.5][desk] `libnuvio_rpu.so` writes a manifest shot's look into an upgraded CM v2.9 RPU (owner,
  2026-12-09; plan `docs/dv-conversion/CM29_LOOK_PLAN.md`). The stream's L1 is written back as read; L3
  average is the look's mid-tone lift `avg_target(m) − m`, derived from the manifest's `shots.avg` and
  `look` L3 (minimum and maximum neutral, no cap); the look's L8 deltas go on top of the DV8 copy of the
  100-nit L2, the 600-nit L8 comes from the look; a matching stream L2 gets the look's saturation delta.
  A 22nd JNI export returns the RPU and a flag for L1 average plus lift above L1 maximum. Gate:
  `cargo test` and `cargo test --features jvm-tests` cases of the plan (no look is byte-identical to
  today; the lift on four shot kinds; same L3 within a shot, L1 kept; switches; CM v4.0 kept), Kotlin
  tests of `DoviRpuBuilder` and `PlaybackManifestSession`, and `verify_native_apk.py` knows the export.

- **Why:** the owner asked on 2026-12-09 for CM v2.9 titles to get the hdr-analyze look during the CM v4.0 upgrade, keeping the colorist's L1 and adding only the look's mid-tone lift and trims (plan `docs/dv-conversion/CM29_LOOK_PLAN.md`).
- **Change:** `nativeUpgradeCmV40Look` (the 22nd export) upgrades an RPU with a manifest shot's look: L3 average `avg_target(m) − m` from `shots.avg` and the look's L3, minimum and maximum neutral; the look's six L8 deltas on the DV8 copy of the 100-nit L2; the 600-nit L8 as carried; a matching stream L2 gets the saturation delta; an out array returns a flag when L1 average plus lift passes L1 maximum. `DoviRpuBuilder` and `PlaybackManifestSession` can call it; `verify_native_apk.py` refuses a library without it.
- **Evidence:**
  - without a look the output equals the old upgrade on 48 RPUs (6 inputs, 2 L9 choices, 4 switch settings), pinned as one fingerprint;
  - the `hdr10_81_look` fixture gives shot 0 a lift of 248 and shot 1 none;
  - native `cargo test` 61 and `cargo test --features jvm-tests` 77; the full JVM suite 13,043 tests, 0 failures; CI on PR #123.
- **Review:** CodeRabbit: one finding, the plan's L8 arithmetic disagreed with its file list (fixed in the plan). Neon extra pass: LGTM.

## 2026-12-08: DV4.14 The look a manifest carries (PR #119)

- [DV4.14][desk] Apply the look a manifest carries (hdr-analyze WS4.8, PR #186: per-shot L3, L8 and
  L2 in an optional `look` key of version 1). Move the `dovi_rpu_builder` pin to that merge, render each
  injected AU with its shot's trims, and add the hidden setprop `debug.nuvio.dv_manifest_look=off` that
  falls back to L1 only (owner, 2026-12-08: A/B switch; old manifests stay as they are). Gate: on a
  look fixture every AU's RPU equals `mkvdovi --look auto`'s; static 8.4, static 8.1, HDR10+ and HLG
  manifest RPUs are byte-identical across the pin move; a manifest without `look` renders as before;
  the APK carries the new JNI export. Needs: DV4.10.

- **Why:** hdr-analyze gives HDR10 file conversions a graded look by default (its WS4.3), which the owner picked blind on the C9. Its WS4.8 (PR #186) put the look into the playback manifest, and the add-on's Modal worker writes it since its H1.27 (PRs #185, #186).
- **Change:** the `dovi_rpu_builder` pin moved from `eb727a0` to `cacc0af`. The builder made from a manifest renders each shot with its trims (`nativeRenderManifestShot`), and the log names the look (`nativeManifestLookName`). `debug.nuvio.dv_manifest_look=off` writes L1 only. The new pin also accepts `l1_policy rpu-bin` manifests (routine choice: they rebuild their RPUs byte for byte, and the add-on makes none).
- **Evidence:**
  - every AU of the `hdr10_81_look` fixture equals `mkvdovi --look auto`'s RPU;
  - 349 protected-feature outputs (static 8.4 and 8.1, HDR10+, HLG and 8.1 manifests, the CM v4.0 upgrade) are byte-identical on both pins;
  - a manifest without a look renders as `nativeRenderShot` did;
  - native `cargo test` 46 and JVM tests 61; CI unit tests on PR #119;
  - the Modal APK of `5c8998a` carries both exports and reports `dovi_rpu_builder cacc0af`.
- **Device, 2026-12-08:** Mrs. Davis S01E02 (HDR10, a new add-on job) played with `DV_MANIFEST: manifest 80a7b6240f53 accepted for the track, 3840x2160, look auto applied`. The C9 showed Dolby Vision, and the owner judged it "very good"; the owner skipped the A/B with the switch.
- **Review:** CodeRabbit and the Neon extra pass: LGTM.

## 2026-12-08: Q6.17 FLAC takes the DTS transcode; dcaxll 7516511 (PR #118)

- [Q6.17][desk] FLAC 1.0 and 2.0 take the transcode too (owner, 2026-12-08), offered only when the linked
  FFmpeg renderer accepts FLAC; the dcaxll copy moves to dts-hdma `7516511` with its defaults. Gate: unit tests
  (`AacToDtsRoutingTest`, `DtsTranscodeSourceTest`) and the host test with its FLAC cases (DTS-HD MA bit-exact
  to 16- and 24-bit 48 kHz FLAC).

- **Why:** the owner played a series with a FLAC 2.0 track on the Shield; the setting skipped it, so the
  HT-A9 got PCM and no Neural:X. The owner's dts-hdma repository had a newer writer (adaptive LPC and a
  segment search, both opt-in).
- **Change:** `DtsTranscodeTargets.isSource` (module) and `AacToDtsRouting.isEligibleSource` (app) accept
  mono and stereo FLAC. The app offers FLAC only when `FfmpegRendererDtsHd.transcodesFlac` says the linked
  renderer's own rule takes it; the AAR in `app/libs` takes AAC only. The setting reads "Transcode AAC and
  FLAC to DTS"; its key is unchanged. `dcaxll_enc.{c,h}` are copied from `7516511`; `dtshd_stage.c` keeps
  the defaults, so adaptive prediction and the segment search stay off (Q6.19).
- **Evidence:** the host test (`ffmpeg-decoder-downmix/src/test/native`, host FFmpeg n7.0.2 with the FLAC
  decoder) passes, and its 21 AAC output streams hash the same before and after the writer update. FLAC
  cases: 16-bit 44.1 kHz with 4096-sample blocks, 24-bit 48 kHz with 32768-sample blocks (the output
  buffer grew 34 times; largest unit 4500 B, bound 5447) and 16-bit mono 48 kHz, on both targets. At
  48 kHz the XLL decodes to the FLAC PCM bit for bit. `:app:testFullDebugUnitTest` (13,031 tests) and
  the module's unit tests pass; the `Checks` workflow ran on PR #118.
- **Review:** CodeRabbit raised seven findings. One was fixed: the host driver took a FLAC packet file
  with sample rate 0 (crash) or 0 samples per packet (red test `packet file with ... 0 is refused`). Three
  test-strength findings got stricter checks that pass on the code (plain core units, core alignment and
  SNR, full length at 44.1 kHz). Two on the writer's segment search and hybrid code are unreachable here:
  `dtshd_stage.c` uses `dcaxll_config_default`, which turns both off. One on an I/O error after a whole
  packet record is caught by the full-length checks. The Neon extra pass said LGTM.
- **Not covered:** nothing ran on the Shield or the HT-A9 (Q6.18). FLAC above 48 kHz is resampled to
  48 kHz instead of playing at its own rate as PCM.

## 2026-12-07: DV8.3 Review fixes of the CM v4.0 upgrade (PR #117)

- [DV8.3][desk] Four fixes from the review of DV8.1 on 2026-12-07, and the counts. (a) An RPU the stream
  delivers passes `DoviRpuGuard` before `libnuvio_rpu.so` reads it, as before libdovi: the `dolby_vision`
  crate reads the whole RPU before it compares the checksum and sizes two allocations from counts in it.
  (b) An RPU NAL whose header is not `7C 01` (a layer or temporal id) is upgraded too and keeps its
  header. (c) L9 is decided at track init from the container's mastering display, then the hvcC's SEI,
  before the first access unit delivered, so a resumed playback and one from the start agree. (d) A
  BlockAdditional RPU kept as read is no longer sent to the library: the extractor never appends it to
  its sample, so the work was lost; the log entry of DV8.1 is corrected. (e) `DV_CM40` logs the RPUs
  upgraded, kept, refused by the check and failed in the library when the player closes. Gate: unit
  tests for each of (a) to (e) in `DvCmV40UpgradeTest`, with the guard's shared RPU cases for (a).

- **Why:** a review of DV8.1 by Gemini 4 Carbon on 2026-12-07 raised five findings as P1. Each was read
  against the code: all five paths exist as described, and none was reproduced as a crash. The fifth (an unlabelled Profile 5 track never takes the transform path) is DV8.4.
- **Change:** `DvCmV40Upgrade.upgrade` refuses bytes that are not a type 62 NAL or exceed
  `DoviRpuGuard.MAX_RPU_BYTES`, runs `DoviRpuGuard.check`, and reads a NAL whose header is not `7C 01`
  through a copy with that header, then puts the NAL's own header back. The extractor's new hooks
  `onHevcMasteringDisplay` and `onDolbyVisionTrack` give the upgrade each HEVC track's MasteringMetadata
  and hvcC SEI at track init and name the track before its samples; the first access unit delivered
  decides L9 only for a track that states neither. The BlockAdditional hook of a track that is not
  converted is upstream's again (the L5 rewrite alone). `onRelease` logs
  `DV_CM40: closed: N RPUs upgraded, N kept (...), N refused by the RPU check, N failed in the library`.
- **Evidence:** `DvCmV40UpgradeTest` (33 tests) and `MatroskaDvMasteringDisplayTest` (5) on the Mac, and
  the `Checks` workflow on PR #117. For (a): `without another check, the RPU guard decides what the
  library reads` with the shared cases `p8-no-cmv40`, `block-count-huge` and `pivots-1000`. For (b): `an
  RPU NAL with a layer or temporal id is read with the plain header and keeps its own`. For (c): `a
  resumed playback gets the L9 of a playback from the start` and the extractor tests with a container
  and an hvcC mastering display. For (d): `a BlockAdditional RPU kept as read is not sent to the
  library`. For (e): `closing logs how many RPUs were upgraded, kept, refused and failed`.
- **Review:** CodeRabbit raised one finding, fixed: with two video tracks in one file the first track's
  mastering display decided L9 for both (`each track of a file gets the L9 of its own mastering
  display`, red before the fix). The Neon extra pass did not run: the Gemini five-hour limit read 29%.
- **Not covered:** nothing ran on the Shield, and no damaged RPU was shown to end the process there.
  The Rust library is unchanged, so it still reads what it is given; the check sits in Kotlin, in front
  of its one caller. A title whose mastering display is only in the SEI of its first frame, with none
  in the container or the hvcC, still gets the safe default after a resume.

## 2026-12-07: DV8.1 CM v4.0 metadata for CM v2.9 Dolby Vision titles (PR #116)

- [DV8.1][desk] RPUs with only CM v2.9 metadata gain the CM v4.0 extension during playback, in Matroska:
  L254, a neutral L3, L9, L11 "cinema" and optionally an L8 (`native/rpu_builder/src/cm_upgrade.rs`,
  `DvCmV40Upgrade.kt`). On by default, device-local, with one switch per level the stream can fill: L9
  from the mastering display SEI (on), L8 saturation trims from the 100-nit L2 (on), L8 brightness trims
  from it (off). Kept as read: RPUs with CM v4.0, unconverted Profile 7, MP4, TS and AV1. Gate: Rust
  tests on built RPUs (every CM v2.9 block kept, the levels added, the codes) and through JNI; unit tests
  for the L9 choice, the transformer's in-band, BlockAdditional and L5-rewrite paths, and the settings.

- **Why (owner, 2026-12-06):** two releases of one title with bit-identical video looked different on the
  C9: one carries CM v4.0 metadata (L3, L8, L9, L11, L254), the other only CM v2.9. A CM v2.9 stream
  cannot give back the lost L3 and L8, so the upgraded title is not expected to equal the CM v4.0 release.
- **Change:** `libnuvio_rpu.so` gains `nativeUpgradeCmV40` (`cm_upgrade.rs`): the `dolby_vision` crate's
  `CmV40DmData::default_safe`, L9 replaced when the stream names its primaries, and an L8 for 100 nits
  copied from the L2 for 100 nits by group. `DvCmV40Upgrade.kt` decides L9 once per stream from the
  mastering display SEI of the first access unit; `DolbyVisionMatroskaTransformer` applies it to in-band
  and BlockAdditional RPUs kept as read, after the L5 rewrite, and to RPUs just converted from Profile 7.
  The settings are device-local; the playback video page has the switch and one row per level.
- **Measured on the compared title (1,103 frames, 4 shots):** the L2 for 100 nits and the real L8 for 100
  nits have the same chroma weight and saturation gain in every shot (1843 / 1843), and different slope,
  offset and power (for example L2 1373 / 2036 / 1162 against L8 2017 / 2079 / 1929). The real L3 offsets
  are not neutral (average offsets 1507, 1513, 2048 and 1974; minimum offsets such as 2116 and 2061). Hence the defaults: saturation copy on,
  brightness copy off, L3 neutral.
- **Evidence:** `cargo test --features jvm-tests` in `native/rpu_builder`: 56 passed, with clippy and
  rustfmt clean (not run in CI). All 1,103 RPUs of the CM v2.9 release through `upgrade_cm_v40`:
  `dovi_tool info --summary` reads them as DM version 2 (CM v4.0), Profile 7, with the L2 trims, L5 and
  L6 kept and, with the saturation bit, "L8 trims: 100 nits". The app's unit tests in CI on PR #116,
  among them `DvCmV40UpgradeTest` and `DeviceLocalPlayerPreferencesTest`.
- **Review:** CodeRabbit raised one finding, fixed: two rows toggled before the first write reached the
  screen put the first choice back (`twoDvCmV40ChoicesMadeFromOneShownStateBothStay`, red in CI before
  the fix). The Neon extra pass said LGTM and noted that a stale `libnuvio_rpu.so` without the new
  export would throw on every RPU.
- **Not covered:** MP4, TS, AV1 and unconverted Profile 7. Nothing ran on the Shield; DV8.2 is the device
  step.
- **Correction (2026-12-07, DV8.3):** a BlockAdditional RPU kept as read was not covered either. The hook
  upgraded it, but the extractor appends a BlockAdditional RPU to its sample only when it converts it, so
  the result was dropped; the unit test read the hook's return value only. DV8.3 takes that upgrade out.
  BlockAdditional RPUs converted from Profile 7 were and are upgraded.

## 2026-12-05: U1.23 Build the Shield APK on Modal by default (PR #114)

- [U1.23][device] Build the Shield APK on Modal by default (8 cores, 24 GiB, region `eu`, the secrets in a
  Modal Secret) and keep the GitHub build repo as `--github`. Plan approved by the owner on 2026-12-03. The
  spike, the recipe's host mode, the Modal app and setup, and the driver (`--modal`) landed in PR #113; the
  Secret and the Volume are set up, and two Modal builds passed verification, one after a re-attach (log).
  Open: the default flip and its doc lines on their own branch (plan B4); the download cache only if
  measured worth it. Gate: a `--modal` build installs on
  the Shield, and the default command installs.

- **Change (plan B4):** `scripts/shield_cloud_build.py` defaults `--host` to `modal`, and
  `scripts/shield_build_install.sh` builds on Modal without a flag; `--github` keeps the build repo.
  Records written before states carried a host still read as GitHub builds. The cloud-build README
  gained the Modal setup, flow and limits; the contract, the roadmap and the native READMEs name both hosts.
- **Evidence:** the script suites (220 tests) and `ShieldBuildScriptTest` (26) pass. Device session
  `~/shield-snapshots/20261205-1055-u1-23-modal-default`: `--modal` built 838af41e7 as Modal app
  `ap-3j4gvDQl1LxNJi9vmcmsHf` (Gradle 15 min, total 16 min) and verified it; `--modal --install` and the
  flagless `--install` installed it (hash c4f34a4a… on the Shield), the second through the Modal state of
  the same HEAD, and the `new-build` probe passed. Restore: no drift; the display mode differed only
  because the snapshot was taken during playback.
- **Resolution:** Modal is the default build host. B5 (a download cache) stays deferred until builds show
  download time or JitPack failures worth it.

## 2026-12-04: U1.23 Modal builder, first part landed (PR #113)

The step stays open for the default flip and the Shield installs. Plan:
`~/.claude/plans/modal-apk-builder-2026-12-03.md` (B0 to B3 here, B4 open, B5 deferred).

- **Spike (B0):** a throwaway app, Volume and Secret, deleted after; findings in
  `~/shield-snapshots/2026-12-04-modal-build-spike/FINDINGS.md`. `cpu=8` gives 8 CPUs, not 16, and the JVM sees
  no memory limit (cgroup v1), so the heap is set explicitly. A client killed during the image build leaves an
  app that never runs its function and stops by itself; a detached app lingers about 3 min after its function,
  so the driver stops it. `modal volume get … -` appends a line to stdout.
- **Setup:** `shield_cloud_setup.py modal-secret` wrote the Secret `nuvio-shield-build` (owner's go,
  2026-12-04); `modal-ffmpeg` put the pinned FFmpeg tar on the Volume `nuvio-shield-builds`; a second run of
  each writes nothing, and `check` reports both hosts ready.
- **Build 1** (app `ap-hzQtQqYGo0lgZWfaaFChfn`): verified on the Mac; rpu 23 s, Gradle 1175 s, total 1209 s;
  heap peak 10026 MB used, 7630 MB after a GC, of 12 GB. The first image build added about 2 min.
- **Build 2** (app `ap-luK5OA385GhzcOx1w8egLe`): the driver was killed about 2 min in; the same command
  attached to the same app and verified it; Gradle 987 s, total 1016 s; 7938 MB after a GC. The plan raises the
  heap to 16 GB once that passes 8000 MB.
- **Review:** CodeRabbit F1 (a malformed pin hid the Modal checks of `check`) fixed with a test; F2 (Volume
  commits under `restrict_modal_access`) disputed by the two builds and the spike.

## 2026-12-04: U1.18 Fold the fork's stack into feature commits (PR #111)

- [U1.18][desk][owner] Fold the fork's stack once into about 30 to 50 commits by feature, with the old history
  under a tag, as its own tree-identical rewrite after the follow-up PRs of the sync of 2026-12-02 and before the
  next sync. Planned by `fable-planner` (history rewrite of the default branch, protected features). Gate:
  `git diff <pre-fold tip> <folded tip>` is empty, each protected feature's anchors still own their commits,
  `Checks` is green on the folded SHA, and the pre-fold tip is tagged and the tag pushed. The leased force-push
  of the default branch waits for the owner.

**What changed:** 453 fork commits on `upstream/main` (`5a207a796`) became 36 commits by feature. PR #111 added
the tool: `fold.py build` splits the fork's final diff by line into the groups of `fold.json` and fails unless
the last tree equals the tip's; `fold.py check` reports ownership. No rebase ran: a trial of a reordering rebase
had stopped at commit 105 of 448 and left 28 files different. Only the folded tip is sure to compile; the old
history is under the tag `fold/2026-12-04/old-perf`.

**Gate evidence (2026-12-04):**

- Tree: `git diff fold/2026-12-04/old-perf perf/shield-pass` was empty at the push (both trees `b1a94453b`).
- Ownership: `fold.py check` exit 0, 0 unexplained lines. aac-to-dts owns 3 folded commits (5,741 of 6,370
  checked lines still owned, 628 exempt), hlg-to-dv owns 10 (16,766 of 19,306 still owned, 2,505 exempt).
  `sync.py verify` on the folded range: 0 lines lost for both features.
- Exemptions, lines that left the protected-line check: 2,576 bookkeeping lines (roadmap, log, skill, docs),
  528 lines of mixed commits, 29 lines that the other feature protects.
- `Checks` run 47315519907 on the folded commit: green on the second attempt. The first failed on 2 of 12,990
  tests, both known as flaky: `PlayerLoadingSourcePreferencesTest` (D1.3) and `ServerResumeAfterAccountPullTest`.
- Tag `fold/2026-12-04/old-perf` pushed; the owner approved the leased force-push, and `main` did not move.
- After the push: `sync.py preflight` reported 0 behind, 36 ahead and no block, and the `Upstream drift` dry
  run 47321225685 was green.

**Effect on the next sync (prototype count, not yet measured in a sync):** commits that touch a file upstream
also has fall from 194 to 33, and those that touch `PlayerRuntimeControllerInitialization.kt` from 50 to 13.

**Review (PR #111):** CodeRabbit and a Gemini 4 Neon extra pass raised three P1 findings in `fold.py`, all
fixed with a test that failed first: the mode of a file added and later re-moded, unpinned git settings in the
ownership read, and a missing ancestry and merge check in `check`.

- **Decided 2026-12-04 (owner):** the fold splits the final diff by line, with no rebase, and keeps protected
  commits pure: the bookkeeping and mixed-commit lines leave the protected-line check as listed exemptions (not
  taken: moving them into the feature commits).
- **Decided 2026-12-04 (agent, recommended; owner may override):** a third exemption kind, `other-feature`
  (29 lines), for commits that touch both features' docs: such a line stays protected by the other feature (not
  taken: one folded commit owned by both features).

## 2026-12-03: U1.5 sync of 2026-12-02 onto upstream 1.2.0-arc.4 (PR #109)

- [U1.5][desk] Rebased `perf/shield-pass` from `cecc9f7a0` onto `5a207a796` (tag 1.2.0-arc.4, which merges
  official NuvioTV 1.2.0-beta.4 and official dev `9ce2f22b6`): 646 upstream commits behind (14 first-parent, two
  official merges), 433 fork commits, the largest sync so far. All 433 were replayed, none dropped, and two
  upstream test fixes were added (`910f39b57`, `8defc0c75`). The new tip is `e090321dc`. Tags:
  `sync/2026-12-02/old-{perf,main,base}`. Published on 2026-12-03 with one atomic leased push: `main` `90fd0be71` →
  `5a207a796`, `perf/shield-pass` `cecc9f7a0` → `e090321dc`. Upstream had not moved, and drift issue #105 closed.

**Classify (tier `fanout`, 9 analysts and a critic):** 22 files conflicted in the trial merge, among them
`PlayerRuntimeControllerInitialization.kt` (upstream changed it by 525 lines; 22 protected commits touch it),
`PlayerRuntimeControllerErrorRecovery.kt`, `DolbyVisionCodecFallback.kt`, `TrailerPlayerPool.kt`, the Matroska
transformer and extractors factory, and several locale files. 126 fork commits touched files upstream changed.
Verdicts: 0 drops, 0 protected asks, 21 keep-resolve, 5 adapts, 100 keep-clean; 307 commits touched nothing
upstream changed. The adapt evidence was checked by hand against `upstream/main`. Gemini 4 Neon (high) checked
the sync plan; it had no terminal, so each of its ten findings was checked in the main session and four were
taken over. A silent-break check (8 agents) found no break of either protected feature; its three low-confidence
DTS edge cases became Q6.14 to Q6.16.

**Dry-run (U1.12):** 32 predicted stops, 22 real: 21 predicted and one unpredicted (`9ff337c11`); 11 predicted
stops applied clean. 14 predicted stops were on protected commits. rerere pre-resolved nothing.

**Cost (U1.17):** the rebase ran in one fresh subagent for about 114 minutes, about 5 minutes per real stop. Wall
time of the other stages and tokens were not recorded.

**Owner's decisions:**

1. ClearKey: Dolby Vision conversion does not arm on ClearKey playback, because upstream now rewrites no sample
   there (895209966). Added after the gate in `37b3206ef`; PR #108 made it `DvConversionGate.disarmedByClearKey`.
2. Codec release: forced async or sync video queueing runs inside upstream's `LeavingScreenCodecAdapterFactory`
   (`a6edfd954`, `9ff337c11`), so it keeps upstream's background decoder release.
3. Dolby Vision decoder scan: one `StableScanCache` per secure and tunnelled pair (`669f2674a`), so the feature
   check still filters the cached scan.
4. Packaging: take upstream's `useLegacyPackaging = arcBuiltInUsenet` (native libraries unpack at install).
5. Switch-back after Stop: Nvidia adds upstream's decoder wait after its 750 ms, with a revert switch (PR #108).
6. IEC head-rate check: take upstream as it is, also for the DTS-HD MA transcode, and check on the device.
7. Trailers stay silent on Nvidia: no frame-rate hint, with a revert switch (PR #108).
8. The Shield check comes before the publish.

Also decided during the sync: unit tests and the APK build run on GitHub and local compiles are throttled; the
sync model changes U1.18 to U1.22; the Modal builder U1.23 (plan approved 2026-12-03).

Settled by repo rules, with no owner question: the other upstream defaults, listed in `docs/shield-todo.md`;
the DTS-HD MA label moved into upstream's `refreshAudioPathRow` (`14f0cdba0`) and the RPU dump recorder passed by
name (`b4158f622`), both with every protected line kept verbatim.

**Evidence**

- `verify` (`--allow-new 910f39b57,8defc0c75`, no waiver flag): 396 identical, 37 changed, 0 dropped, 2 new.
  Protected lines: aac-to-dts 50 commits, 6190 lines, 1 reported lost; hlg-to-dv 121 commits, 19110 lines, 0
  lost. The one line, `playerSettings.decoderPriority != 0` under `4c8edf532`, is upstream's own text (966b58186,
  in the old base), which upstream rewrote into `AudioInitPcmRule.forcedDolbyDigitalActive(...)`. The fork's line
  `playerSettings.decoderPriority != 0 &&` (`88aa47b65`) survives. `verify` exits 1 on it; the owner saw it at the
  publish question, and U1.21 fixes the attribution.
- `judgement`: 22 paths differ from the mechanical merge, all declared.
- Independent review: one Opus (high) reviewer accounted for every fork hunk in the 89 files both sides changed,
  the order of the fallbacks in `onPlayerError` and the constructor call sites: no P0 or P1, three P2 notes. A
  Gemini 4 Neon pass on the protected files: LGTM.
- CI: `Checks` run 46972714152 on `216c2d3a9` failed in the compare job on `AtmosSoundStuckTest`, which saw the
  closed line before the engine wrote its log line. `910f39b57` waits for both; an injected delay failed the old
  test (run 46977247590) and passed the new one. Run 46977319003 on `59398c2fc` failed on
  `ThumbnailCopyDebridTest`, whose `withContext` can return without suspending; `8defc0c75` repeats such a try, and
  forcing that path failed the old test at the same line (run 46981638766). Run 46981632961 on `e090321dc` is
  green: no new failures, both runs complete. Upstream tests that failed once in eight runs and are not fixed:
  `AddonManagerViewModelReorderTest`, `ParallelRangeChunkLeaseTest`, `ServerResumeAfterAccountPullTest`.
- APK: the cloud build of the follow-up branch (sync tip plus PR #108's first commits) passed `protected-apk` for
  `libffmpegJNI.so` and `libnuvio_rpu.so`. The first cloud build of it hit its 90-minute limit inside the Kotlin
  compile; PR #108 moved the build to G1 at 5500 MB (peak 5409 MB).
- Shield, 2026-12-03 (capture in `~/shield-snapshots/20261203-sync-device-check/`): an HDR10 title with a manifest
  played as Dolby Vision 8.1, 1202 AUs from the manifest and 0 from the fallback; the switch-back after Stop took
  the new decoder wait (`AFR_RESTORE: order=decoder_released_first`); `iec_head_rate … off=0`; no crash. The owner
  marked the other checks passed: HLG to Dolby Vision, stereo AAC to DTS-HD MA, TrueHD or DTS-HD passthrough,
  the Start/Stop switch-back, Home and trailers, and a 4K remux.

**Follow-ups:** PR #108 (the two Nvidia keeps, two tests, the cloud build's memory, the install step's timeout)
and this pull request (docs and roadmap).

**Open, for the owner**

- U1.18, the fold, before the next sync; its leased force-push of the default branch needs the owner.
- U1.23, the Modal builder; writing its Modal Secret needs the owner.
- Q6.14 to Q6.16, proposed; the owner ranks them.

**Resolution:** level with upstream 1.2.0-arc.4, with both protected features verified line by line, reviewed,
and checked on the Shield.

## 2026-11-29: DV4.13 A saved setting for HDR10 manifests (PR #106)

- [DV4.13][desk] A saved setting for HDR10 manifests, "HDR10 from a manifest" under the manifest folder, off by
  default, in place of `debug.nuvio.dv_manifest_hdr10`, which a Shield reboot clears (owner, 2026-11-29). Gate: unit
  tests that the setting round-trips per profile and stays on the device, that it turns HDR10 manifests on, and
  that a set switch wins over it both ways. Needs: DV4.10.

- **Owner decision (2026-11-29):** HDR10 converts from a measured manifest only. Static conversion of every
  HDR10 title (DV3.3) and both together were the options not taken.
- **Evidence:** `DvManifestSettingTest` (round-trip per profile), `DvManifestSyncPolicyTest` (not synced),
  `ShotListDvRpuSourceTest` (the setting turns HDR10 manifests on; a set switch wins both ways) and
  `ShotListManifestTest` (every file's fetch carries the setting). Full unit gate green, cold review on PR #106:
  coderabbit LGTM. Not run on the Shield (DV4.11).
- **Resolution:** the toggle sits under the manifest folder and counts only with its toggle. The switch
  `debug.nuvio.dv_manifest_hdr10` stays as the override. The subtitles add-on makes HDR10 manifests from its
  H1.24 on.

## 2026-11-28: Q2.1 Wait for an issued restore before planning a mode (PR #104)

- [Q2.1][desk] Before planning a mode, wait off the main thread, with a timeout, for an issued restore that
  the display has not reached yet, so a quick re-entry does not keep the UI rate (B1,
  `FrameRateUtils.kt:681`). Gate: unit test of the plan.

- **Change:** `AfrRestoreWait.kt` (new) holds the pure wait. `FrameRateUtils.matchFrameRateAndWait` calls it
  from its plan block once it owns the display: while a switch-back is issued, the window still asks for it
  and the display reports another mode, it polls the display on `Dispatchers.IO` (60 ms, two stable reads)
  until the display gets there, then plans. `wouldSwitchDisplayMode` reports a switch while one is pending,
  so track AFR holds and quiesces. A landed switch-back sets the switch stamps and `restoreLanded`, which the
  track and preflight callers count as a mode change for the settle hold. The track deadline grows by the
  remaining wait.
- **Owner decisions (2026-11-28):** timeout 4 s from the switch-back's issue; on timeout plan as before (no
  keep-branch re-pin, see b91144c7f); wait on every in-flight switch-back, not only when the plan keeps.
  The owner waived the Gemini plan check (agy quota exhausted).
- **Evidence:** `AfrRestoreWaitTest` (14 cases: pending truth table, timeout age, reached, flicker, timed out,
  past deadline, unreadable display, stood down, cancelled, conclude) and a `FrameRateKodiRulesTest` case for
  the B1 mechanism; `:app:testFullDebugUnitTest` 10,912 tests, 0 failures; CodeRabbit review LGTM; CI on PR #104.
- **Known limit:** a start whose wait times out still keeps the UI rate and logs `restore_wait timed_out`.
  Q2.4 checks the re-entry on the Shield; look for the `restore_wait` DISPLAY_MODE event and the
  `AFR: waited … for the switch-back` line.
- **Resolution:** B1 fixed in code; device confirmation is Q2.4.

## 2026-11-28: M1.3 Build the benchmark variant for the UI journeys (PR #103)

- [M1.3][desk] Build the `benchmark` variant of this branch for the UI journeys (`:app:assembleFullBenchmark`;
  minified, shrunk, with the baseline profile, signed with the debug key). It installs as its own app with the
  `.debug` suffix and needs one login. Gate: the APK installs on the Shield and passes the M1 dry run. Needs:
  M1.2.

- **Build:** `com.nuvio.tv.test.shield.debug`, version `1.1.0-nt.10.shield`, from 1c4c63cad in the private
  build repo (cloud run 46026060388, 2026-11-27). APK SHA-256 `f1bd3d8d…`, debug certificate `c22ec9…`, the same row in
  `.local/shield-builds.tsv`. The APK carries `assets/dexopt/baseline.prof`, and the Shield reports
  `status=speed-profile [reason=bg-dexopt]`. It is not debuggable, but `DetailEntryTrace` (gated on
  `Log.isLoggable`) logged all nine stages on it.
- **Evidence:** dry run in `~/shield-snapshots/20261128-1500-m1-3-dry-run-go/`. M2 snapshot first;
  `shield_restore.sh` verdict clean (drift 0, owner 0). The owner signed in once. No Watchdog or
  `flush_work`.
- **Cold start** (`start --force-cold`): 1605 ms (`am start -W` TotalTime, COLD). It ran before the
  sign-in, so it measured the sign-in screen, not Home.
- **UI** (`ui --journey all --shots --details-trace`, one repeat, exit 0). Each end check is at most
  0.01 % change from the start frame (limit 2 %).

  | Journey | Frames | Janky % | p50 ms | p90 ms | p99 ms | JANK lines |
  |---|---|---|---|---|---|---|
  | home-row | 486 | 0.0 | 8 | 11 | 17 | 0 |
  | rows-down | 180 | 0.0 | 8 | 11 | 18 | 0 |
  | sidebar | 138 | 10.14 | 10 | 20 | 32 | 0 |
  | details | 119 | 19.33 | 8 | 53 | 97 | 15 |
  | settings | 89 | 17.98 | 10 | 42 | 350 | 9 |

  The details journey logged all nine `NuvioDetails` stages; `controls_focus` came at 216 ms.
- **Not run:** playback. M1.4 measures playback on the debug build of this branch, not on this one.
- **For M1.4:** Home on a fresh sign-in kept changing for about 15 minutes. Account sync rebuilt and
  reordered the Continue watching row, and the row below it kept adding cards, once scrolled half off
  its start. Six runs were refused before one fitted: one while the TV had put the Shield into standby
  over HDMI-CEC, five on the end check. A still screen is not enough: two refusals came after 90 s
  without change, because the journeys moved the layout themselves (the row below re-aligned on its
  first visit, and its first card swapped after the return from details). Before M1.4 takes UI numbers,
  repeat throwaway `--journey all` passes until one exits 0, with focus on the first Continue watching
  card and the TV on the Shield's input. These numbers are a dry run, not the M1.4 baseline.
- **Resolution:** closed; the benchmark build of HEAD passed the M1 dry run on the Shield, and M1.4 can start.

## 2026-11-26: R2.3 Keep the content frame rate after playback (PR #102)

- [R2.3][desk] User setting "Keep the content frame rate after playback", backed by `afr_restore_skip`,
  default off. Gate: setting persists; switch still overrides.
  - **Decided 2026-11-26 (owner):** covered by upstream, no fork setting. Frame Rate Matching
    "On - start only" (`FrameRateMatchingMode.START`) switches at start and clears the original mode on
    close, so the TV keeps the content rate; it is saved per profile (`storedFrameRateMatchingMode`,
    `PlayerSettingsDataStore.kt:800`). `AfrUiModeRestoreTest` and `FrameRateMatchingDefaultTest` pin both.
    `afr_restore_skip=1` still wins over every delay under "start and stop" (`FrameRateUtilsAfrTest`); under
    "start only" the setprop `0` cannot force a switch-back, which R2.4 does not need.

- **Evidence:** `AfrUiModeRestoreTest` (`off and start clear the original mode on close`), `FrameRateMatchingDefaultTest`
  (`a saved mode wins over the device default`, START round-trips) and `FrameRateUtilsAfrTest`
  (`afr_restore_skip=1 wins over every delay`): 79 tests, 0 failures on PR #102.
- **Review:** CodeRabbit found that R2.4's delay arms would test nothing under "start only"; R2.4 now runs every
  arm in "On - start and stop".
- **Resolution:** closed as covered by upstream's `FrameRateMatchingMode.START`; no fork setting (owner).

## 2026-11-25: Q5.8 Dolby Vision remux heap fill no longer reproduces (PR #100)

- [Q5.8][device][new-build] Find what fills the Java heap on a Dolby Vision UHD remux with DTS-HD MA 5.1.
  - On 2026-11-17 (local build of 2026-11-16) the heap went from 214 to 512 MB in 50 s of playback, then an ANR
    and an OOM kill. An HDR10 remux with DTS-HD MA held 186–200 MB for 10 minutes (log).
  - First check whether the same title fills the heap with no capture running.
  - Use a `.shielddbg` debuggable build and a heap dump near the top (M2).
  - Gate: the retaining path named in the log, and the title plays 10 minutes on a fix build with the heap
    flat.

- **Decided 2026-11-25 (owner):** after a flat replay without the capture, replay once more with the
  capture as on 2026-11-17; a flat heap there closes Q5.8 as fixed by the newer build, and Q5.2 can start.
- **Build:** local build of `perf/shield-pass` at `cbc1992c6` (after the 2026-11-18 sync), installed on
  2026-11-22. The 2026-11-17 fill was on the local build of 2026-11-16.
- **Title:** the same Dolby Vision UHD hybrid remux with DTS-HD MA 5.1 as on 2026-11-17 (IEC passthrough
  `mode=DTS_HD`), started from 0:00 both times.
- **Run 1, no capture** (2026-11-25 00:58, passive `logcat` only): 661 s, Java heap 178–218 MB of 512 MB.
  No OutOfMemoryError, ANR or kill. Buffer ahead 6–12 s with a budget of 89–105 MB.
- **Run 2, with `shield_frame_gaps.py capture --seconds 600`** (13:53): heap 171–201 MB over 600 s, also
  through 50–97 s, where the 2026-11-17 run rose from 205 to 512 MB. 14393 frames, 0 app skips, 0 late
  presents, 0 stalls, 0 coverage gaps, no direct reclaim (`allocstall` 0), MemAvailable at least 579 MB,
  0 SIGKILL exits. Capture in `~/shield-snapshots/20261122-1225-q5-8-replay/frame-gaps/135318/`.
- **Likely fix, not proven:** the 2026-11-18 sync (PR #95) took upstream's rebuilt ExoPlayer and extractor
  AARs (the extractor changes how the peek buffer grows) and changes to `MemoryGovernor.kt` and
  `IecPassthroughAudioSink.kt`. No heap dump was taken, so the retaining path of 2026-11-17 is not named.
- **Not run:** the debuggable `.shielddbg` build and the heap dump. Run 2 shows no frame events, so it does
  not close the Q5.1 gate.
- **Resolution:** closed by the owner's rule above. If the fill comes back, a new Q5 step takes the heap
  dump.

## 2026-11-20: M1.5 UI journeys stop when they end off their start screen (PR #98)

- [M1.5][device] Check that each UI journey of `scripts/shield_measure.py` starts and ends on Home with
  focus on the first Continue watching card, also on a Home with one card and no other rows (a review
  finding on PR #44: RIGHT cannot move there, LEFT opens the sidebar, and the next journey measures the
  sidebar). The details journey has the same problem: on the owner's Home its DOWN lands on a
  collection row, CENTER opens `folder_detail`, and no NuvioDetails stage is logged (M1.2 log). Run
  `ui --shots` on such a Home. Gate: the shots show each journey's end, and the script
  restores focus or refuses a Home it cannot measure. Needs: M1.2.
- **Decided 2026-11-20 (agent, recommended; owner may override):** M1.5's script refuses a journey that ends off its start screen instead of steering focus back, and finds the end by comparing raw screencaps, since the app hides its screen from uiautomator under Projectivy; an app-side focus log was not taken, because M1.4 also measures the upstream app.

- **What the script does now:** `ui` takes a raw screencap before the first journey and one after each journey,
  and compares them on a grid of every 8th pixel. More than 2 % changed pixels is another screen: the run stops
  (refused, exit 1) and saves what it measured. It also refuses a screen that changes on its own, and, with
  `--details-trace`, a details journey that logged no NuvioDetails stage. `--shots` also saves the start screen.
- **Why pixels:** `uiautomator dump` shows an empty tree for this app. With only Projectivy's accessibility
  service on, the app clears its own description of the screen (`core/performance/LauncherOnlySemantics.kt`).
- **Calibration on the Shield:** two idle Home frames 5 s apart were identical. One RIGHT changed 32 % of the
  sampled pixels, one LEFT into the sidebar 38 %, one DOWN 64 %; each way back changed 0 %. A title's details
  page with its moving background changed 38 % between two idle frames, which the start check refuses.
- **Evidence:** `~/shield-snapshots/20261120-1322-m1-5-home-check/measure/`, on `com.nuvio.tv.test.shield` (the
  owner's Home: Continue watching, then Coming up). M2 snapshot first; `shield_restore.sh` verdict clean (drift 0,
  owner 0).

  | Journey | End change | Result |
  |---|---|---|
  | home-row | 78 % | refused: the row has fewer than 12 cards, so the 12 LEFTs end in the sidebar |
  | rows-down | 0.00 % | ends on the first Continue watching card |
  | sidebar | 0.00 % | ends on the first Continue watching card |
  | details | 0.01 % | ends on the first card; 9 NuvioDetails stages (the row below is a title row now) |
  | settings | 0.01 % | ends on the first card |

- **Tests:** `scripts/tests/test_shield_measure.py`, 37 tests, with a fake adb that serves raw frames: a Home
  whose LEFT opens the sidebar is refused, a journey that comes back passes, a moving screen is refused, and a
  box that drops off adb at a screencap is a device stop (a review finding, fixed in the PR).
- **Not tested:** a Home with one card and no other rows on the device; the unit test covers it. The start is
  not proven to be Home: a still screen of another kind passes the start check. Without the trace (a daily app,
  the upstream app) a details journey that opens a folder still passes.
- **For M1.4:** home-row needs a Continue watching row of at least 13 cards, or a journey that fits the row.
- **Resolution:** the gate is met by refusing: the shots show each journey's end, and a Home that does not fit
  a journey stops the run.

## 2026-11-19: U1.5 sync of 2026-11-18 onto upstream 1.2.0-arc.3 (PR #95)

- [U1.5][desk] Rebased `perf/shield-pass` from `ea6f4c003` onto `90fd0be71` (tag 1.2.0-arc.3, which merges
  official NuvioTV 1.2.0-beta.2): 94 upstream commits behind (16 first-parent, one official merge), 399 fork
  commits. 398 were replayed, one dropped (`c01f8e1a0`) and one added (`ce005afb1`). The new tip is `b39c3757e`.
  Tags: `sync/2026-11-18/old-{perf,main,base}`. Published on 2026-11-19 with one atomic leased push: `main`
  `343b27591` → `90fd0be71`, `perf/shield-pass` `ea6f4c003` → `b39c3757e`. Upstream had not moved, and drift
  issue #92 closed. The `due` check said `wait` (10.5 h quiet of 24 h); the sync ran on the owner's call.

**Classify (tier `fanout`, 9 analysts and a critic):** 12 files conflicted in the trial merge, among them
`PlayerSettingsDataStore.kt`, `FrameRateUtils.kt`, `MemoryGovernor.kt`, `IecPassthroughAudioSink.kt`,
`AmlDvFelVideoRenderer.kt`, the initialization, error-recovery and surround-resolve parts of the player
controller, `app/libs/README.md` and the Arabic strings. 98 fork commits touched files upstream changed.
Verdicts: 1 drop, 0 protected asks, 20 keep-resolve, 1 partial, 76 keep-clean; 301 commits touched nothing
upstream changed. The critic fixed two mistyped SHAs and flagged five contradictions between analysts, settled before the rebase. The claim
behind the drop was checked by hand against `upstream/main`.

**Dry-run (U1.12):** 26 predicted stops, 19 real; the other 7 applied clean. No stop came unpredicted. 6 of the
real stops were on protected commits: `efaacebdb`, `fa4dce357` and `42858b69d` (AAC to DTS), `497d6c736`,
`f6f811715` and `ce2fdcbc1` (HLG to Dolby Vision).

**Drops:** `c01f8e1a0` (mpv decodes with direct MediaCodec by default on Nvidia), with its test. Upstream's new
"Direct decoding" setting (baf30a024, Automatic) asks mpv for direct MediaCodec on every box. The owner approved
the retire; its `shield-todo` row is gone.

**Owner's decisions:**

1. Drop `c01f8e1a0`, as above.

Settled by repo rules, with no owner question:
- `6c4c7c587` no longer adds the README's "lib-extractor-release.aar (moov fix)" section. Upstream now ships and
  documents its own extractor AAR (5c1de6687), so the README names one extractor SHA.
- `17267f035`: upstream's new recovery route check drops the HDMI override on a PCM retry too.
- `23a769e79`: upstream's new Continue Watching scroll takes the fork's 110/250 ms focus debounce.
- The protected setting reads (`transcodeAacToDts`, `convertHdrToDolbyVision`) and the manifest folder reads keep
  their `prefs[...]` form next to upstream's new typed reads.
- Taken from upstream as written: DTS keep-alive while paused, 5.1 AAC to Dolby Digital over ARC, the 180 s
  download thread keep-alive, and the rebuilt exoplayer and extractor AARs, which the fork never changed.
- New commit `ce005afb1`: CI's upstream baseline runs on the candidate's 1 GB test heap. On 512 MB, upstream's
  suite ran out of heap and crawled into GitHub's 6 h limit. Both test steps now stop after 60 minutes.

**Evidence**

- `verify` (`--creation-factor 60`, `--allow-new ce005afb1`, `--allow-changed .github/workflows/checks.yml`): 368
  identical, 30 changed, 1 dropped, 1 new. At the default 100, range-diff paired the new CI commit with the
  dropped mpv commit. Protected lines: aac-to-dts 48 commits, 6142 lines, 0 lost; hlg-to-dv 117 commits,
  19004 lines, 0 lost.
- `judgement`: 15 paths differ from the mechanical merge, all declared.
- APK on `625d298ef`: `protected-apk` passes for `libffmpegJNI.so` and `libnuvio_rpu.so`. The library was rebuilt
  for tree `d510b0746`, because the stamped one predated DV4.10. The CI commit changes no APK input.
- Independent review: no findings. It compared each changed file's lines with upstream's own changes, and checked
  the rulings, the merge order in the player controller and the AARs.
- CI: `Checks` run 44369450465 on `625d298ef` had no baseline: upstream's run hit the 6 h limit after
  `OutOfMemoryError`s. Run 44509907502 on `b39c3757e` is green: no new failures, both runs complete. The only
  failures on both sides are upstream's two new `BufferMemoryKeeperTest` cases, which each hold 1000 MB of buffer
  and fail at 1 GB too. Not run on the Shield.

**Device checks (owner, 2026-11-19, build 1580 of `perf/shield-pass` on the Shield):**

- Pause and resume during a stereo AAC-to-DTS-HD MA transcode on the HT-A9 worked as expected. Upstream's DTS
  keep-alive sends silent DTS core bursts on that path.
- An HLG MKV played with Dolby Vision conversion as expected. Upstream's extractor AAR changes how the peek
  buffer grows, and the fork's protected Matroska scan reads through it.
- mpv was not checked: the owner plays only through ExoPlayer on the Shield.

**Resolution:** published; the fork is level with upstream 1.2.0-arc.3, and both protected features passed the
owner's device check.

## 2026-11-18: D1.5 `ContinueWithoutAccountTest` race with the session collector (PR #94)

- [D1.5][desk] `ContinueWithoutAccountTest` "with no sign-in on the box nothing is cleared" failed again on
  2026-11-16, in CI on PRs #81 and #84 and in a local full run (`ContinueWithoutAccountTest.kt:52`); it passes alone.
  The log of 2026-11-14 calls a second flake a reason for a base-layer test fix. Find the timing dependency
  and fix the test or its setup. Gate: the cause named in the log and the test green in repeated full runs.

- **Cause:** `AuthManager` collects `Auth.sessionStatus` on `Dispatchers.IO` from its constructor
  (`AuthManager.kt:112`), and the `Initializing` branch sets `AuthState.Loading` (`AuthManager.kt:207`). When
  that collector ran after `continueWithoutAccount()` had set `SignedOut`, the assertion read `Loading`:
  `expected:<SignedOut> but was:<Loading>`, in both tests of the class.
- **Evidence:** a forced interleaving (the test flow's collect delayed 200 ms, a 300 ms pause before the
  assert, scratch edits only) failed both tests with that message without the fix and passed both with it.
  On the fixed head, 10 focused runs with `--rerun` (2 tests each) and 3 full `:app:testFullDebugUnitTest
  --continue --rerun` runs (10436 tests each) had 0 failures; CI on PR #94. Cold review: gemini LGTM.
- **Resolution:** the fork-owned test helper `HandledSessionStatus` reports when the collector's `emit` of
  the first value has returned, and the test's `manager()` waits for it. `AuthManager` is unchanged; the
  upstream test file changes by four lines.

## 2026-11-18: DV4.10 HDR10 tracks take an 8.1 playback manifest (PR #93)

- [DV4.10][desk] The shot-list provider takes an 8.1 manifest for a PQ (HDR10) track. hdr-analyze's manifest
  already covers HDR10 → 8.1 (`docs/PLAYBACK_MANIFEST.md`, scope of version 1); the provider keeps such a
  track on its fallback today, because 8.1 needs a fallback RPU before the first validated IRAP and after
  a rejection (`ShotListDvRpuSource.kt:17-18`). That fallback is a static 8.1 RPU from the MaxCLL/MaxFALL
  heuristic DV3.3 describes; this step decides where the heuristic lives, and DV3.3 then only adds its
  opt-in. The step also settles what a PQ track without a manifest does: stay native HDR10, which needs
  the lookup answered before the formats are published, or follow DV3.3's opt-in. Gate: extractor unit
  tests with an 8.1 manifest fixture: every AU carries the manifest's RPU, equal to `mkvdovi`'s 8.1 output
  for the same source; a rejection hands over to the static RPU; a PQ track without a manifest keeps the
  Format the step decided. Needs: DV4.1.
- **Decided 2026-11-18 (agent, recommended; owner may override):** DV4.10's static 8.1 heuristic lives in
  the fork-owned `Static81DvRpuSource.kt`, not in hdr-analyze's `dovi_rpu_builder` (another repository).
- **Decided 2026-11-18 (agent, recommended; owner may override):** a PQ (HDR10) track without a manifest
  stays native HDR10, not DV3.3's static conversion.
- **Decided 2026-11-18 (agent, recommended; owner may override):** HDR10 manifests are opt-in by
  `debug.nuvio.dv_manifest_hdr10` 1, off by default, not "a manifest in the folder is the opt-in"; DV4.11
  decides the default.
- **Decided 2026-11-18 (agent, recommended; owner may override):** the static 8.1 L1 takes its maximum from
  MaxCLL (else the mastering peak, never below MaxFALL), its average from MaxFALL (else 1229), minimum 0,
  with `dovi_tool`'s clamp; not the average always at the floor.
- **Evidence:** `MatroskaRpuInjectionTest` (30) reads the committed mkvmerge fixture
  `app/src/test/resources/dv_manifest/hdr10_81/` (48 AUs, two shots, IRAPs at AUs 0 and 24, made by its
  `gen.sh`): every AU carries mkvdovi 0.8.0's 8.1 RPU; a rejection at AU 24 hands over to the static
  8.1 RPU; with no manifest the track keeps its native `video/hevc` Format. `cargo test` in
  `native/rpu_builder` runs every fixture AU through the pinned matcher and builder and finds each RPU
  byte-equal to mkvdovi's. Also `ShotListDvRpuSourceTest` (25), `Static81DvRpuSourceTest` (8),
  `PlaybackManifestSessionTest` (9); full unit gate green (10436 tests); `cargo test --features
  jvm-tests` 48 passed. Cold review on PR #93: gemini LGTM.
- **Resolution:** `Static81DvRpuSource` makes one static 8.1 RPU from MaxCLL, MaxFALL and the mastering
  peak; `ShotListDvRpuSource` takes an 8.1 manifest that passes the new `nativeManifestCheckProfile81`,
  opt-in by `debug.nuvio.dv_manifest_hdr10` 1. After a drop only the track that took the manifest keeps
  the static RPU. Known limits: with `debug.nuvio.dv_hdr10plus` 0 the static RPU uses container facts
  only; an HDR10+ track with its payload only in the first AU falls back to static 8.1; a PQ track
  whose SPS is only in its first AU stays native. An APK needs `scripts/build_rpu_builder.sh` first.

## 2026-11-17: R2.5 OFF restore waits for the player settings (PR #91)

- [R2.5][desk] Hold `PlayerScreen`'s OFF restore (`PlayerScreen.kt:715`, `LaunchedEffect(uiState.frameRateMatchingMode)`)
  until the player settings have loaded: the `PlayerUiState` default OFF (`PlayerUiState.kt:247`) restores the
  UI mode at once on every new player, before `PlayerRuntimeControllerInitialization.kt:623` sets the real
  mode. Found by the review of R2.2 (PR #75, F1). Files: `PlayerScreen.kt`, `PlayerUiState.kt`,
  `PlayerRuntimeControllerInitialization.kt`. Gate: unit test of the extracted decision.
- **Decided 2026-11-17 (agent, recommended; owner may override):** a player that closes before its settings
  load schedules the switch-back (`AfrUiModeRestore.onClose`), so a mode the last player left still goes back
  to the UI mode as it did before the hold; not taken: clearing the original mode, which would leave the TV at
  the last title's rate.

- **Evidence:** `AfrUiModeRestoreTest` (6 cases: unloaded OFF does not restore, loaded OFF restores, START and
  START_STOP keep the mode while open, START_STOP and an unloaded close schedule the switch-back, OFF and START
  clear on close); `:app:testFullDebugUnitTest` passed locally; CI on PR #91.
- **Review:** Tier 1, Gemini (gemini-4-hydrogen-high), LGTM.
- **Resolution:** `PlayerUiState.frameRateMatchingModeLoaded` turns true in the `initializePlayer` update that
  copies the setting in; `PlayerScreen`'s OFF effect and its close path ask the fork-owned `AfrUiModeRestore`.
  The wiring has no unit test; a quick Stop then Play on the Shield would show it.
- Seen in the full gate run of the same day: `HomeContinueWatchingOwnershipTest` "a restored in-progress card
  keeps its content language" failed once with a `CompletionHandlerException` and passed 3 of 3 runs alone.

## 2026-11-17: Q6.6 No `transcodeAacToDts` field in the issue report (owner)

- [Q6.6][owner] Decide whether the structured playback issue report gets a `transcodeAacToDts` field (the
  report server's schema is unknown; today only the raw events line carries `aacToDts=`). Gate: decision
  in the log.
- **Decided 2026-11-17 (owner):** no field. The raw events line already says whether the transcode ran,
  and the report goes to upstream's relay server, whose schema the fork does not control.
- **Resolution:** closed by the owner's decision in the steering session of 2026-11-17. No code changes.

## 2026-11-17: Q5.1 dry runs and a Java heap fill (PR #89)

- **Step:** [Q5.1][desk][device] Commit `scripts/shield_frame_gaps.py` with a `.gitignore` exception, as in
  M2.1. It takes `--serial`, wraps every adb call in a timeout and is read-only. It resolves the PID and the
  SurfaceView layer from the package, and drops SurfaceFlinger frames from before the capture started. It
  reports coverage gaps. It reports app-side skips against late presents, next to vmstat, GC and SIGKILL
  exits. A kill is named lmkd only when an lmkd line confirms it. Gate: a dry run on the Shield shows both
  event classes with no coverage gap.
- **State:** landed in PR #89; gate pending. It closes with the first Q5.2 run that shows both classes.
- **Clocks:** `/proc/uptime`, `/proc/timer_list` (`now at`) and `logcat -v monotonic` agreed within 0.1 s on
  a box up 3.8 days. The script still applies the measured offset.
- **Run 2:** HDR10 UHD remux, DTS-HD MA 5.1, 24p at 24 Hz, 600 s. 14388 frames, 0 events, 0 coverage gaps,
  no direct reclaim, MemAvailable 677–812 MB. Heap 186–200 MB throughout.
- **Run 1:** Dolby Vision UHD remux, DTS-HD MA 5.1, local build of `perf/shield-pass` from 2026-11-16.
  - The Java heap held 205–214 MB for the first 50 s, then rose about 10 MB a second to 512/512 MB at 97 s.
  - GC then freed nothing, audio underran, input timed out (ANR at about 30 s later), and
    `arc-main-watchdog` threw `OutOfMemoryError`. ActivityManager killed the app.
  - Replayed from its dumps: 11 app-side skips, 1 late present and 2 stalls in the 10 s before the freeze,
    each with 4–11 GC lines from the app. The capture was cut short, so it is not the gate.
  - The capture sends only shell reads; run 2 with the same capture kept a flat heap. The DV title was not
    replayed without a capture: Q5.8.
- **Script tests:** `scripts/tests` (`cd scripts && python3 -m unittest discover -s tests`) has the same 15
  failures on the base commit as on the branch, all in `ShieldBuildScriptTest`, `test_release_*` and
  neighbours, none in the new file.

## 2026-11-16: D1.1 Tunneled playback summary in pt, sr and zh (PR #86)

- [D1.1][desk][batch] Translate `audio_tunneled_sub` in pt, sr and zh (A-M4). Files: `strings.xml` in
  `app/src/main/res/values-pt`, `values-sr` and `values-zh`. Gate: string present in every locale.

- **Evidence:** every `values*` locale that has `audio_tunneled_sub_prefer_app` now has `audio_tunneled_sub`
  (41 files, `rg -c`); `:app:mergeFullDebugResources` and `:app:testFullDebugUnitTest` passed locally, and
  CI on PR #86 passed.
- **Review:** routed batch run; Tier 1, Gemini (gemini-4-hydrogen-high): LGTM. P2 note: `docs/shield-todo.md`
  still said the string was missing; the batch's docs PR fixed that line.
- **Resolution:** `values-pt` takes the `values-pt-rPT` text, `values-sr` the `values-b+sr+Latn` text in
  Cyrillic with the words `values-sr` already uses, and `values-zh` the `values-zh-rCN` text. These three
  base folders have no `player_aspect_*` keys, so their Fit/Fill words follow the sibling locales.

## 2026-11-16: M3.2 `STHRESH` logged only on API 31+ (PR #84)

- [M3.2][desk][batch] Log `STHRESH` only on API 31+ (A5). Files: `PlayerRuntimeControllerInitialization.kt`
  (the `STHRESH:` line). Gate: unit test.

- **Evidence:** `StartThresholdLogTest` (API 30 gives no line, API 31 and 34 give the line with the frame
  count, 0 and -1 frames give none); `:app:testFullDebugUnitTest` passed locally before and after the rebase
  onto PR #83, and CI on PR #84 passed on the rebased head. The first CI run failed only on
  `ContinueWithoutAccountTest` (D1.5).
- **Review:** routed batch run; Tier 1, Gemini (gemini-4-hydrogen-high): LGTM, no findings.
- **Resolution:** the new fork-owned `StartThresholdLog.kt` (`startThresholdLogLine(sdkInt, frames)`) returns
  the line only for API 31+ and a positive frame count; the call site logs it when it is not null. What is
  applied is unchanged.

## 2026-11-16: Q4.2 HDR Fit lock on the aspect toggle (PR #83)

- [Q4.2][desk][batch] HDR Fit lock: while HDR video is locked to Fit, show "Fit (HDR)" and do not cycle or save the
  aspect mode (`PlayerAspectScaleUtils.kt:34`). Gate: unit test.

- **Evidence:** `AspectModeToggleTest` (5 cases: locked on Nvidia, the zoom switch on, a non-Nvidia box, SDR,
  and the lock matching the surface fallback); `:app:testFullDebugUnitTest` passed locally, and CI on PR #83
  passed.
- **Review:** routed batch run; Tier 1, Gemini (gemini-4-hydrogen-high): LGTM. P2 note: the cycling branch
  recomputes `nextAspectMode` and the label instead of reusing the `aspectModeToggle` result.
- **Resolution:** `PlayerAspectScaleUtils.kt` gains `hdrFitLocked` (shared with `aspectModeAppliedToExoSurface`)
  and `aspectModeToggle`; the toggle handler in `PlayerRuntimeControllerPlaybackEvents.kt` shows "Fit (HDR)"
  (`player_aspect_fit_hdr`, default locale only) and returns without changing or saving the mode. The
  tunneled branch still comes first, and the mpv engine keeps its behaviour.

## 2026-11-16: DV7.5 leaves the batch lane

- The batch run of 2026-11-16 skipped DV7.5 as a hard step and removed its `[batch]` tag. Its reason order
  (setting, `DeviceProfile`, revert switch, profile, mode, abandon) has no match in the DV7 block of
  `PlayerRuntimeControllerInitialization.kt`. No DV7 revert switch exists, and the track's profile is not
  known at player setup. The abandon path runs later, in `DolbyVisionMatroskaTransformer`. The step needs a
  plan through `/ship:roadmap-next DV7.5`.

## 2026-11-16: Q1.1 Passthrough and MKV resync log lines name their cause (PR #81)

- [Q1.1][desk][batch] Log changes: "HBR DIRECT" instead of "HBR RAW … fallback" when IEC is off by design (A1); bytes
  skipped and the first cluster time in `MKV_RESYNC` (A2); the delta and time since the last seek on
  `UnexpectedDiscontinuityException` (A3). Files: `IecPassthroughAudioSink.kt`, `dvmkv/MatroskaExtractor.java`,
  `PlaybackOutputWatch.kt`. Gate: tests on the log helpers.

- **Evidence:** `IecForwardLinesTest`, `MatroskaResyncLogTest` and two new cases in `PlaybackOutputLinesTest`;
  `:app:testFullDebugUnitTest` passed locally before and after the rebase onto PR #80, and CI on PR #81 passed
  on the rebased head. The first CI run failed on two untouched tests, `ContinueWithoutAccountTest` and
  `ThumbnailCopyDebridTest` (D1.5, D1.4); one local full run after the rebase failed on
  `ContinueWithoutAccountTest` alone, which passed 3 of 3 runs on its own and in the next full run.
- **Review:** routed batch run; Tier 2 (`iec/IecPassthroughAudioSink.kt`) with one family left, run as Tier 1
  by Gemini (gemini-4-hydrogen-high): LGTM, no findings.
- **Resolution:** A1: `iec/IecForwardLines.kt` logs "HBR DIRECT" and the event `iec_hbr_direct` when the
  packer was never meant to run (`!hbrAllowed` or a format IEC does not carry); a real fallback keeps "HBR RAW"
  and `iec_hbr_raw_fallback`. A2: `dvmkv/MatroskaResyncLog.java` adds one line with the bytes skipped after
  upstream's `MKV_RESYNC`, and one with the landing Cluster's time once it is read; a seek clears it. A3:
  `PlaybackOutputLines.sinkError` ends the discontinuity line with `sinceSeekMs=N`, or `none` before the first
  seek, from `lastSeekWallMs` on the same `elapsedRealtime` clock. Upstream-owned files get wiring lines only.

## 2026-11-16: Q2.3 Two second track-AFR deadline margin on Nvidia (PR #80)

- [Q2.3][desk][batch] Keep the track-AFR deadline from running out during the settle wait (B5): on Nvidia, where
  the wait counts from the stabilized switch, raise the deadline's margin (`TRACK_AFR_MARGIN_MS`) from 1000 to
  2000 ms; other boxes keep 1000 ms. Files: `PlayerRuntimeControllerAfrTrack.kt` (`trackAfrDeadlineMs`),
  `TrackAfrSettleHoldTest.kt`, `FrameRateKodiRulesTest.kt` (its deadline assertions). Gate: unit test of the
  Nvidia and non-Nvidia deadlines.
  - **Decided 2026-11-15 (owner):** a 2 s margin on Nvidia (deadline 9.6 s at the 600 ms floor). Not taken:
    counting the 4 s switch wait twice (12.6 s), or closing Q2.3 as covered (4 + 0.6 + 3 = 7.6 s fits 8.6 s).

- **Evidence:** `TrackAfrSettleHoldTest` (off Nvidia 10.0 s and 8.6 s; on Nvidia 9.6 s at the 600 ms floor,
  11.0 s at the default floor, 19.0 s with a 10 s delay) and one Nvidia case in `FrameRateKodiRulesTest`; the
  four existing deadline assertions are unchanged. `:app:testFullDebugUnitTest` passed locally; CI on PR #80
  passed.
- **Review:** routed batch run; Tier 2 (`PlayerRuntimeControllerAfrTrack.kt`) with one family left, run as
  Tier 1 by Gemini (gemini-4-hydrogen-high): LGTM, no findings.
- **Resolution:** `trackAfrDeadlineMs` takes `nvidia: Boolean = DeviceProfile.isNvidia()` and adds 2000 ms on
  Nvidia, 1000 ms elsewhere; the timeout and the "exceeded absolute deadline" log read one shared value. The
  2 s margin also applies on Nvidia when `debug.nuvio.afr_settle_ms` is set, where the wait counts from the
  request; there it is more than needed, as the step text asks ("on Nvidia").

## 2026-11-16: U1.5 sync of 2026-11-16 onto upstream 1.2.0-arc.1 (PR #79)

- [U1.5][desk] Rebased `perf/shield-pass` from `1116a6401` onto `343b27591` (tag 1.2.0-arc.1, which merges
  official NuvioTV 1.2.0-beta.1): 111 upstream commits behind (12 first-parent, one official merge), 372 fork
  commits. 371 were replayed, one dropped (`7eb555891`) and none added. The new tip is `bc99c564d`. Tags:
  `sync/2026-11-16/old-{perf,main,base}`. Published on 2026-11-16 with one atomic leased push: `main`
  `5575b0be0` → `343b27591`, `perf/shield-pass` `1116a6401` → `bc99c564d`. Upstream had not moved, and drift
  issue #72 closed. The `due` check said `wait` (22 h quiet of 24 h); the sync ran on the owner's call.

**Classify (tier `fanout`, 8 analysts and a critic):** 17 files conflicted in the trial merge: the `strings.xml`
of 8 locales, `ImageDiskCacheSize.kt`, `DolbyVisionExtractorsFactory.kt`, `FrameRateUtils.kt`,
`MatroskaExtractor.java`, `ProfileSettingsSyncService.kt`, `ModernHomeRows.kt`, `NuvioMpvSurfaceView.kt`,
`PlaybackVideoSettings.kt` and the initialization part of the player controller. 99 fork commits touched files
upstream changed. Verdicts: 1 drop, 0 protected asks, 13 keep-resolve, 3 keep-adapt, 82 keep-clean; 273 commits
touched nothing upstream changed. The analysts' claims behind the drop and the three adapts were checked by hand
against `upstream/main`.

**Dry-run (U1.12):** 29 predicted stops, 15 real; the other 14 applied clean. No stop came unpredicted. 8 of the
real stops were on HLG-to-Dolby-Vision commits, most in `MatroskaExtractor.java`. Three of them
(`948409e98`, `4e61a58b0`, `8d31e57b6`) conflicted on indentation only, after `1ca8d302f`'s block moved inside
upstream's new `if (track.requiresDolbyVisionTransform)`. Two adapts applied without a conflict but would have
broken the build or a test, so the rebase stopped on them by plan (`edit` in the todo): `24e0687f3` and
`4e6339136`.

**Drops:** `7eb555891` (Nvidia keeps the 300 MB image disk cache). Upstream's 59f6cb471 gives every box 500 MB
with 4 GB or more free, the same condition as the fork's tier, so the fork line could never run and its test
would fail. The owner approved the retire; `debug.nuvio.image_cache_tier` is gone.

**Owner's decisions:**

1. Drop `7eb555891`, as above.
2. Keep the Nvidia exact-first gate (Q2.8) next to upstream's new "Allow 25 and 30 Hz" setting
   (`afr_allow_25_30_hz`, off, 91ed74d65). The line reads `!allowLowRates && prefersDoubleRate(frameRate) &&
   !AfrExactFirst.enabled()`. On Nvidia the setting reads off while 25p plays at 25 Hz; `afr_exact_first=0`
   hands the order to the setting.
3. `06a728e34` (protected) keeps both its Native FEL lines and upstream's `dv7ModeChoices`/`dv7ModeShown`
   filter in the Dolby Vision 7 dialog, so every protected line survives and the dialog behaves like upstream's.
4. No guard against upstream's new unlabelled-P5 relabel probe on converted tracks. Upstream's probe is taken
   as written; it matters only for an HLG or HDR10+ source that also carries a P5 RPU.

Settled by repo rules, with no owner question:
- `24e0687f3` no longer removes `buildStableAudioCapabilities`, because upstream's force-optical sink branch
  (85849706f) calls it again. Its message was amended.
- `06a728e34` replaces upstream's `profile5Decoder` lazy with `decoderProfileSupport().dvheStn`. The lazy no
  longer compiled against the fork's nullable query, and the fork's cache holds a failure for 30 s only.
- `4e6339136` gives upstream's new 503 Trakt test `credentialsConfigured = { true }`, as for the 400 test.
- Upstream's force-optical branch stays as written; it does not use the fork's HDMI-under-Bluetooth device.
- `DolbyVisionConversionConfig` takes upstream's `relabelUnlabelledP5` before the fork's `convertNonDolbyVision`.
- The local-only profile keys list upstream's `subtitle_font_id` before the fork's manifest keys.

**Setting decisions:** the two values this pass sets that upstream touched are the image disk cache (retired)
and the 25/30 fps order (kept, row `afr_exact_first` updated). The other upstream defaults apply on the Shield
with no switch and are listed in `docs/shield-todo.md` under "Upstream defaults taken with the sync of
2026-11-16". Among them: a playback download pool of 24 threads on a 64-bit process, a source fallback setting
(off), and a seamless-switch setting (off).

**Evidence**

- `verify` (`1116a6401` → `bc99c564d`): range-diff 341 identical, 30 changed, 1 dropped, 0 new. Protected lines:
  aac-to-dts 48 commits, 6145 lines, 0 lost; hlg-to-dv 111 commits, 17738 lines, 0 lost. Result: all checks pass.
- Waiver: `--allow-changed` on `docs/shield-todo.md`, which lost the row of the dropped `7eb555891`.
- `judgement`: 22 paths differ from the mechanical merge, all 22 declared.
- Compile before the push: `:app:compileFullDebugKotlin :app:compileFullDebugUnitTestKotlin` on the new tip,
  BUILD SUCCESSFUL. The rebaser also checked every old commit's added lines against the new tree; the only
  miss is the `FrameRateUtils.kt` line that decision 2 replaces.
- APK: a local build passed `protected-apk` for `libffmpegJNI.so` (with the DTS-HD MA writer) and
  `libnuvio_rpu.so` (the stamped build of `native/rpu_builder`). It was not installed.
- Independent review (Opus): no defect. In 75 of the 82 files both sides changed, the new tip's delta equals
  fork plus upstream exactly; the other 7 are the decided changes. One cosmetic note: the comment at
  `PlaybackVideoSettings.kt:484` ("A saved Native FEL stays listed") no longer holds under upstream's filter.
- CI: `Checks` run 43840949949 on `bc99c564d`, green on the first attempt: unit tests, the upstream baseline
  and the compare job. No device run is on record for this sync.

**Open, for the owner**

- Two stale comments for a later code PR: `PlaybackVideoSettings.kt:484` (above) and the KDoc of
  `DolbyVisionBaseLayerPolicy.decodesProfile5()`, which still says "Looked up once".
- A device check of the new tip: 25p HLG as Dolby Vision at 25 Hz, an HDR10+ and an HLG conversion, and a
  TrueHD or DTS-HD MA passthrough title.
- Whether "Allow 25 and 30 Hz" should default to on for Nvidia, so the settings row shows what the Shield does.

**Resolution:** published; drift issue #72 closed.

## 2026-11-15: R2.2 Any new player cancels a pending switch-back (PR #75)

- [R2.2][desk][batch] A pending restore is cancelled when any new player attaches, not only one that plans a mode
  (B2). Files: `FrameRateUtils.kt` (`restoreToken`), one wiring line in `PlayerRuntimeControllerInitialization.kt`,
  `FrameRateUtilsAfrTest.kt`. Gate: unit test.

- **Evidence:** `FrameRateUtilsAfrTest` "a new player cancels a pending switch-back even without planning a
  mode" and "a later switch-back supersedes an earlier pending one"; `:app:testFullDebugUnitTest` passed
  locally before and after the rebase, and CI on PR #75 passed on both heads.
- **Review:** routed batch run; Tier 2 (`FrameRateUtils.kt`) with one family left, run as Tier 1 by Gemini
  (gemini-4-hydrogen-high). F1 (P1, NEEDS-HUMAN): a new `PlayerScreen` composes with `frameRateMatchingMode`
  OFF, so its effect restores the display at once before the settings load (`PlayerScreen.kt:715`); it is on
  the base and outside the diff. The owner chose merge anyway; R2.5 is the follow-up.
- **Resolution:** `FrameRateUtils.cancelPendingRestore()` bumps the restore token, and `initializePlayer`
  calls it next to `dropTrackAfrQuiesce()`, so a delayed restore posted by the last player stands down. The
  wiring line has no unit test; a quick Stop then Play on the Shield would show it.
- **Owner decision, same day:** Q2.3 gets a 2 s track-AFR deadline margin on Nvidia; the other options were
  counting the switch wait twice or closing Q2.3 as covered.

## 2026-11-15: DV3.5 Frame 0 after a seek back with Tracks behind the Clusters (PR #74)

- [DV3.5][desk][batch] A file with Tracks behind the Clusters loses frame 0 on a seek back. Reading to the end parses Tracks
  a second time and builds new `Track` objects, so `dvFirstAuClusterPosition` is gone; a later seek to the first
  Cluster then gets no scene refresh on frame 0. Found by U1.14; with Tracks in front the same seek is right. Files:
  `dvmkv/MatroskaExtractor.java`, `MatroskaRpuInjectionTest.kt`. Gate: a real-extractor test of that seek, red first.

- **Evidence:** `MatroskaRpuInjectionTest` "behind the Clusters Tracks read again at the end keep frame 0 for a
  seek back" reads a Tracks-last file the way Media3 does, checks that the end-of-file Tracks read built a new
  `Track`, then seeks to Cluster 1 and back to Cluster 0. On the old code it failed on the refresh flags
  (all false); with the fix frame 0 carries the scene refresh. `:app:testFullDebugUnitTest` passed locally
  and in CI on PR #74 (the first CI run failed in the unrelated `PlayerLoadingSourcePreferencesTest`, which
  passed on a rerun; D1.3).
- **Review:** routed batch run, Tier 1, Gemini (gemini-4-hydrogen-high) LGTM.
- **Resolution:** the new `Track` takes `dvFirstAuClusterPosition` over from the `Track` it replaces
  (`Track.keepDvFrameZeroOf`, one wiring line at the `ID_TRACK_ENTRY` end). The second Tracks parse stays,
  because the DV2.10 retry in `seek()` relies on it.

## 2026-11-15: R3.2 and R3.3 dropped (owner)

- [R3.2][desk] Save watch progress on the mpv lifecycle pause (`PlayerRuntimeControllerMpv.kt:247-254`), so a
  CEC sleep keeps the resume point. Gate: unit or integration test.
- [R3.3][device][owner][new-build] CEC sleep: turn the TV off during playback with ExoPlayer and with mpv,
  kill the app, check the resume point. Gate: progress saved on both. Needs: R3.2.
- **Resolution:** dropped by the owner on 2026-11-15. The owner uses only ExoPlayer, so finding A-M7 (the mpv
  pause does not save progress) is not fork work. R3's gate no longer names the CEC check.

## 2026-11-15: Q2.8 Exact refresh rate first on Nvidia for 25 and 30 fps (PR #70)

- [Q2.8][desk] On Nvidia, pick the exact refresh rate before the doubled one for 25 and 29.97/30 fps, with a
  `debug.nuvio.*` revert switch (owner, 2026-11-14). Upstream prefers 50 and 60 Hz again (d14c13cbc), and 4K50
  Dolby Vision caused the HDMI hotplug storm of 2026-10-28 on this chain. Gate: unit test of the mode choice.

- **Evidence:** `AfrExactFirstTest` ("exact first sends 25 and 30 fps to their own rates", "upstream's order
  sends 25 and 30 fps to the doubled rates", "exact first falls back to the doubled rate when the display
  lacks the exact one", "the switch wins over the device"). Without the wiring line the first one fails
  (expected 25.0, was 50.0). Full unit gate green (10050 tests, 0 failures); an earlier full run had one
  failure in `HomeEnrichmentRetryTest`, a real-time debounce test in Home code, which passed 3 of 3 alone.
  Tier 2 review on PR #70: codex and gemini both LGTM. No run on the Shield.
- **Resolution:** `AfrExactFirst` decides the order, and `chooseBestCadence` asks it before taking the doubled
  rate. On Nvidia the exact rate goes first; `debug.nuvio.afr_exact_first` `0` gives upstream's order back and
  `1` turns exact-first on for any box. A display that offers the doubled rate as a seamless switch still takes
  it, as upstream's seamless rule decides after the cadence choice. Interlaced 25 and 29.97 sources lose the
  field rate on Nvidia. The `afr_exact_first` row in `docs/shield-todo.md` names what to check on the device.

## 2026-11-15: U1.5 sync of 2026-11-14 onto upstream 1.1.0-arc.4 (PR #69)

- [U1.5][desk] Rebased `perf/shield-pass` from `8f3056e6d` onto `5575b0be0` (1.1.0-arc.4 plus two issue-form
  commits): 24 upstream commits behind (all first-parent, no official merge), 362 fork commits. All 362 were
  replayed, none dropped and none added. The new tip is `1c23d37d2`. Tags: `sync/2026-11-14/old-{perf,main,base}`.
  Published on 2026-11-15 with one atomic leased push: `main` `96f0ca1bf` → `5575b0be0`, `perf/shield-pass`
  `8f3056e6d` → `1c23d37d2`. Upstream had not moved, and drift issue #49 closed.

**Classify (tier `fanout`, 8 analysts and a critic):** 15 files conflicted in the trial merge: the `strings.xml`
of 8 locales, `README.md`, `MainActivity.kt`, `FrameRateUtils.kt`, `PlaybackConnectionEvents.kt`,
`PlaybackVideoSettings.kt` and the AFR-track and initialization parts of the player controller. 107 fork commits
touched files upstream changed. Verdicts: 0 drops, 0 protected asks, 13 keep-resolve, 0 keep-adapt, 94 keep-clean;
255 commits touched nothing upstream changed. The retire question found no fork change that upstream now covers.

**Dry-run (U1.12):** 15 predicted stops, 13 real. 11 of the predicted stops came true and 4 applied clean. Two
stops were not predicted, `7bd7fde1c` and `e9420410f`; both re-conflict on lines an earlier resolution wrote.
The one protected stop, `18c4f5c6d` (AAC-to-DTS), keeps upstream's `PlaybackMemoryFacts.onAudioFormat` line and
the fork's `lastAudioInputMime` line.

**Owner's decisions:**

1. The Nvidia 0.6 s settle hold becomes the floor of upstream's new settle wait (`AfrSettle`, d14c13cbc), not a
   replacement for it. `AfrSettle` gains a `floorMs` parameter that defaults to upstream's 2 s. On Nvidia the wait
   is 0.6 s from the stabilized switch, then until the HDMI audio link is back, at most 3 s more. A longer saved
   "Delay after refresh rate change" wins. `debug.nuvio.afr_settle_ms` counts from the switch request, as
   upstream does, and `2000` gives upstream's wait exactly. The track-AFR deadline grows with the floor.
2. Upstream's doubled-rate order for 25 and 29.97/30 fps is taken in this sync. An Nvidia exact-first gate with
   a revert switch follows in its own PR (Q2.8), because 4K50 Dolby Vision caused the hotplug storm of
   2026-10-28. A build of this tip switches 25p to 50 Hz.
3. The pre-start hold runs through upstream's `afrSettleHolding` gate and counts from the stabilized switch, so
   most of it passes during prepare. Q2.7 answers what it still delays.

Settled by repo rules, with no owner question: the new setting's default (Auto) is upstream's. The fork's
quiesce block returns at once when upstream's `needsSwitch` says the display already shows the best mode. The
fork's off-main-thread stabilize poll uses upstream's `switchReported` test and starts upstream's refresh-rate
measurement. The NET_CONN line carries upstream's `start=` field inside the fork's logcat gate. The fork README
was kept whole. Five messages were amended for their resolutions (`c3503e699`, `785f08ada`, `625350d8a`,
`ee8f1551a`, `112e1345a`); each kept its author, date and trailers.

**Setting decisions:** the one value this pass sets that upstream touched is the settle hold; the `afr_settle_ms`
row in `docs/shield-todo.md` now describes the floor. The other upstream defaults apply on the Shield with no
switch and are listed there under "Upstream defaults taken with the sync of 2026-11-14". Among them: leaving the
app releases a player that holds 500 MB or more of buffer. Three older rows were corrected: the exact-first
order of 2026-10-26, the decoder release of 2026-10-31 and 2026-11-11, and "upstream keeps its own at 2 s". The
README's Nvidia table had two stale cells (System Passthrough on by default, a 1.2 s hold); both are fixed.

**Evidence**

- `verify` (`8f3056e6d` → `1c23d37d2`): range-diff 342 identical, 20 changed, 0 dropped, 0 new. Protected lines:
  aac-to-dts 48 commits, 6145 lines, 0 lost; hlg-to-dv 109 commits, 17700 lines, 0 lost. Result: all checks pass.
- Waiver: `--allow-changed` on `TrackAfrSettleHoldTest.kt`, which gained the floor and deadline tests.
- `judgement`: 17 paths differ from the mechanical merge, all 17 declared.
- Tests before the push: one local Gradle run of 6 AFR and NET_CONN test classes during the rebase (104 tests,
  0 failed).
- APK: a local build passed `protected-apk` for `libffmpegJNI.so` (with the DTS-HD MA writer) and
  `libnuvio_rpu.so` (the stamped build). It was not installed.
- Independent review: no blocking finding. A scripted check of the 77 files both sides changed found every fork
  line and every upstream line at the new tip, apart from the intended replacements. Two low notes: the Nvidia
  deadline margin (now in Q2.3), and the user delay on Nvidia also counts from the stabilized switch, about one
  switch time later than upstream.
- CI: `Checks` run 43601469603 on `1c23d37d2`. Attempt 1 failed the compare job on upstream's new
  `ContinueWithoutAccountTest` (2 tests, `expected:<SignedOut> but was:<Loading>`). The test and `AuthManager`
  equal upstream's; the collector on `Dispatchers.IO` can set `Loading` after the test's call returns. It passed
  3 of 3 locally. Attempt 2, a rerun of all jobs, was green: no new failures, both runs complete. No device run
  is on record for this sync.

**Open, for the owner**

- Q2.8, the Nvidia exact-first gate, in its own PR (done in PR #70). A build of the sync tip without it sends
  25p to 50 Hz on the Shield.
- Q2.3 now holds the Nvidia deadline margin; Q2.7 holds the pre-start anchor.
- The Q2.5 measurement (600 ms, three clean starts) predates the link wait. A device run of a 25 fps DTS-HD
  title shows what the wait adds on the HT-A9.
- `ContinueWithoutAccountTest` can fail on CI by timing. A rerun of all jobs is the remedy; a second flake is a
  reason for a base-layer test fix.

**Resolution:** the fork is on upstream 1.1.0-arc.4, level with `upstream/main`, and `main` mirrors `5575b0be0`.

## 2026-11-14: Roadmap review: goal, ranking, Vulkan capability list (PR #67)

The owner asked for a review of the roadmap against the goal "the best player for the Shield Pro and the
LG OLED C9", of the hdr-analyze integration, of Vulkan compute on the Shield, and of the sync strategy,
and accepted its recommendations the same day.

**Decisions (owner, 2026-11-14):**

- The north star names the chain Shield TV Pro 2019 → Sony HT-A9 → LG OLED C9 and includes the
  conversions. Until now the Scope excluded them and Appendix A was unranked, while both protected
  features are conversions.
- Priorities are re-ranked. Q5 (stutter under memory pressure) is first: the owner sees it in every 4K
  title, none of its 7 steps has closed since 2026-10-21, and the same memory limit blocks DV5. The
  conversion steps are ranked by step ID, because the parser does not read the `####` items of Appendix A.
- A PC running hdr-analyze is an accepted dependency. On the Shield only idle analysis (T2) stays
  scheduled; analysis during playback (T3) waits for Q5.7 through DV1.3.
- Upstream pull requests (U1.2 to U1.4) are deferred. Their text stays in the U1 item.

**New steps:** DV4.10 and DV4.11 (HDR10 → 8.1 from a manifest: hdr-analyze's manifest version 1 already
covers it, the fork's provider keeps a Profile 8.1 target on its fallback), DV4.12 (a manifest version for
hdr-analyze P14's per-shot curve), U1.17 (a cost figure in every sync's entry).

**Corrections:** "Current status" was dated 2026-10-15 (63 commits ahead of `main`). The open sync steps
U1.10 to U1.16 were indented under a context bullet, so `roadmap-ready.sh` did not read them; they now
start at column 0. U1.13 lost its `Needs: DV3.4`, which has been met since PR #37.

**Vulkan capability list.** Read-only, with nothing playing and no setting changed:
`adb shell pm list features` and `adb shell cmd gpu vkjson` on `mdarcy`, Android 11, SE 9.2.4
(`NVIDIA/mdarcy/mdarcy:11/RQ1A.210105.003/7825230_4387.0822`). The dump is in
`~/shield-snapshots/20261114-vkjson/vkjson.json`.

- Features: `android.hardware.vulkan.compute`, `android.hardware.vulkan.level=1`,
  `android.hardware.vulkan.version=4198400` (1.1.0).
- Device: "NVIDIA Tegra X1 (rev B) (nvgpu)", API 1.1.178, driver 495.00, conformance 1.1.3.6, 99 device
  extensions, one queue family with 16 queues (graphics, compute, transfer).
- Present: `VK_ANDROID_external_memory_android_hardware_buffer`, `VK_KHR_sampler_ycbcr_conversion`
  (`samplerYcbcrConversion` 1), `VK_EXT_queue_family_foreign`, `VK_KHR_external_memory_fd`,
  `VK_KHR_external_fence_fd`, `VK_KHR_external_semaphore_fd`, `VK_KHR_dedicated_allocation`,
  `VK_KHR_16bit_storage` (storage buffers yes, shader input and output no), `shaderInt64`, `shaderInt16`.
- Absent: `VK_KHR_timeline_semaphore`, `VK_KHR_shader_float16_int8`, `VK_EXT_external_memory_host`.
- Limits: compute shared memory 49152 bytes, 1536 invocations per work group (1536 × 1024 × 64), subgroup
  size 32.
- Formats: `G10X6_B10X6R10X6_2PLANE_420_UNORM_3PACK16` lists sampled image, linear filter, transfer,
  midpoint and cosited chroma (optimal tiling features `0x8fd001`): no storage image and no disjoint
  planes. `G8_B8R8_2PLANE_420_UNORM` adds disjoint planes (`0xcfd001`). `R16_UNORM` and `R32_UINT` are
  storage image formats.

Reading: the capability half of DV1.2 is answered, and CUDA stays unavailable. Unrun: an `ImageReader` on
`OMX.Nvidia` HEVC output, the import of its buffers, code-value parity with the desktop (G-A), and a second
4K decode (G-B). The resource check of 2026-10-26 still names memory, not the GPU, as the limit.

**Sync review.** The strategy stays (one rebased branch, `main` as mirror, CI on the candidate, the
protected-line check, one atomic publish); the study of 2026-10-31 rejected the alternatives on numbers.
Open points, now in U1: no cost figure since that study (U1.17); U1.13 not done in the three syncs since
DV3.4 merged (2026-11-03, 2026-11-04, 2026-11-12); and U1.12's gate only partly shown: those three entries
name `dry-run` and `judgement`, the first two also `due`, none names `official-preview`, `docs-entry` or
the subagent rebase. `sync.py due` on 2026-11-14: due, 24 behind, first-parent quiet 25.5 h.

**The "Current status" text of 2026-10-15 that this change replaced**, kept for its rules and numbers:

> The branch is 63 commits ahead of `main` and 0 behind, so it merges as a fast-forward. It adds 20 Nvidia
> defaults, each with a revert switch, and its unit tests pass in CI (run 38585630985).
>
> The device report of 2026-10-14 ran on a build from before round 3 (CI run 38561775458). That build is
> still the one installed on the Shield (APK hash checked on 2026-10-15), so every `new-build` step needs a
> fresh CI build of HEAD first. The report found two incidents:
>
> - **Incident 02 (regression from this branch):** with "True black bars" on, the letterbox bars show the
>   previous screen and old subtitle lines. The cause is the Nvidia `opaque_window` default (be0ce8ec9):
>   it creates the app's renderer opaque, so the transparent bars are never cleared (R1).
> - **Incident 01:** after Stop, the switch back to the UI refresh rate hung the NVIDIA composer HAL until a
>   power cycle. The 750 ms delay added in round 3 does not touch the condition seen before the hang
>   (HDCP read failures from the switch-in onwards), so it is not a proven fix (R2).
>
> The report also measured about 3 s from click to first frame, seeks of 81–4187 ms, a 500–750 ms freeze
> of the main thread at Stop, and an unpaced 4K seek-thumbnail sweep during playback (43 % CPU, 387 MB
> native heap). Home scrolled at 0.23 % janky frames; on the player route single frames took up to 1442 ms
> at start and 748 ms at Stop. The findings of the start, seek and memory lane (S1,
> S2) were not checked by a skeptic pass; their first step is a re-read.
>
> The owner reported moving the UI from 2160p 25 Hz to 24 Hz; on 2026-10-15 the Shield still read mode 21
> (2160p 25 Hz) as active and default. Whatever the UI rate, a title at that rate needs no HDMI mode switch,
> and every UI animation runs at it. Device steps that test switching use titles whose rate differs from
> the UI mode.
>
> **Upstream sync (2026-10-20).** The branch was rebased onto upstream 1.1.0-nt.7.3. Where upstream changed a
> setting this pass also sets, the fork's value stays: AV1 trailers need hardware on Nvidia, full swap still
> refuses thumbnail decodes on `mdarcy`, TrueHD stays on the platform sink (Q1.2 now covers upstream's
> keep-alive) and the fork's datasource AAR stays. Elsewhere upstream's new defaults apply on the Shield too,
> listed in [`docs/shield-todo.md`](docs/shield-todo.md). Device numbers above predate them, and the installed
> build predates the sync.
>
> **Appendix A (2026-10-24).** On the separate Dolby Vision track, DV2.1 to DV2.4, DV2.7 and DV2.8 are done
> and DV1.4 is closed. HLG titles can now play as Dolby Vision 8.4 with the setting on; DV3.2 (HLG → 8.4 on
> the Shield), DV1.8 and DV2.9 (the dump's device checks) are next. A.4 ends with how device builds are made.

## 2026-11-14: Q2.2 Keep the HDR and tunnel flags through the quiesce (PR #66)

- [Q2.2][desk] Do not update `isHdrVideo` and `tunnelingApplied` from the both-off selection during an
  audio-and-video quiesce (B4, `PlayerRuntimeControllerTracks.kt:174`). Gate: unit test.

- **Evidence:** `TrackSelectionFlagsTest` ("the both-off selection of an audio-and-video quiesce keeps hdr
  and tunnelling", "outside the quiesce a track change sets hdr and tunnelling"). Full unit gate green
  (9575 tests, 0 failures). Tier 2 review on PR #66: codex and gemini both LGTM.
- **Resolution:** `onTracksChanged` and `updateAvailableTracks` set the flags through
  `withTrackSelectionFlags`, which leaves them alone while the audio-and-video quiesce is in flight; for
  `isHdrVideo` only a selection without a selected video is held back. The test covers the helper, not
  the call-site condition. Gemini's P2 note: a both-off `onTracksChanged` that arrives after the quiesce
  ends (no display switch, or the absolute deadline) can still clear the flags briefly.

## 2026-11-13: R2.1 Skip the switch-back when the activity is gone (PR #65)

- [R2.1][desk] When the activity is finishing or destroyed, or the window is detached, return Skip plus
  `clearOriginalDisplayMode()` on Nvidia instead of restoring at once (`FrameRateUtils.kt:808`, `:840-844`),
  with a unit test for `displayModeRestorePlan`. Gate: test green.

- **Evidence:** `FrameRateUtilsAfrTest` ("a gone activity skips on nvidia and restores at once on other
  devices", "isActivityGone is true when finishing, destroyed, or decor is detached", and the skip-switch
  cases on non-Nvidia). Full unit gate green (9573 tests, 0 failures). Tier 2 review on PR #65: codex and
  claude both LGTM. Built by Gemini (agy).
- **Resolution:** `displayModeRestorePlan` returns Skip for a gone activity on Nvidia and Immediate
  elsewhere; the new `isActivityGone` adds a detached decor view to finishing and destroyed, so the
  delayed path no longer restores at once for a detached window. The log line names why it skipped.
  Whether a normal in-app Stop (activity alive) still hangs is left to the hot-Stop test (R2.4).

## 2026-11-12: U1.5 sync of 2026-11-11 onto upstream 1.1.0-arc.2 (PR #62)

- [U1.5][desk] Rebased `perf/shield-pass` from `1576c65e1` onto `96f0ca1bf` (1.1.0-arc.2, official NuvioTV 1.1.0):
  132 upstream commits behind (33 first-parent, among them "Merge official NuvioTV 1.1.0"), 346 fork commits. All 346
  were replayed and none dropped. The new tip is `fe3917d32`, with 351 fork commits: the 346 and 5 new ones. Tags:
  `sync/2026-11-11/old-{perf,main,base}`. Published on 2026-11-12 with one atomic leased push: `main`
  `d1d47c8ca` → `96f0ca1bf`, `perf/shield-pass` `1576c65e1` → `fe3917d32`. Upstream had moved on by 12 first-parent
  commits (to `ecaa2c379`, 1.1.0-arc.3); the next sync takes them.

**Classify (tier `fanout`, 9 analysts and a critic):** 54 files conflicted in the trial merge, among them the
protected `MatroskaExtractor.java`, `README.md` and the `strings.xml` of 38 locales. 108 fork commits touched files
upstream changed. Verdicts: 0 drops, 0 protected asks, 26 keep-resolve, 1 keep-adapt (`4f0e49b6f`), 81 keep-clean;
238 commits touched nothing upstream changed.

**Dry-run (U1.12):** 34 predicted stops, 26 real. 24 of the predicted stops came true, and 10 applied clean. Two
protected commits stopped unpredicted, `5276d2504` and `be0bb62fc`. Each conflict came only from a line this sync
added, and every fork line was kept.

**Owner's decisions:**

1. The AAC-to-DTS core transcode stays off upstream's new plain-DTS own-IEC path (5acc8e739). The transcode's
   sink format carries an id marker, and `tryDtsCoreIec` skips it (`61bc391c0`). Its buffers hold several core
   frames, which that path refuses, so every playback start fell back after an `iec_fallback_to_raw`.
2. The AAC-to-DTS-HD MA transcode is exempt from upstream's move to the 8-channel carrier, by its `Format.id`
   (`1282ea139`). It keeps the 2-channel carrier (period 2048) proven on the HT-A9.
3. Local Shield builds pass a version above the installed one (`51839059b`). Upstream's `app/build.gradle.kts` now
   falls back to 1568 / "1.1.0-nt.9.2" without `-ParcVersionCode` / `-ParcVersionName`. The fork-only
   `scripts/shield_build_install.sh` passes 1580 / "1.1.0-nt.10.shield"; `build.gradle.kts` follows upstream.
4. The old attribution trailers in earlier fork commits stay; no history rewrite for them. Five messages were
   amended for this sync's resolutions (`4f0e49b6f`, `27d752bd7`, `a54f30a56`, `bba3b6edf`, `7e632f0c3`). Each
   gained a "Sync 2026-11-11" paragraph and kept its author, date and trailers.
5. `IecDtsHdTranscodeSplitTest` configures the sink with `AacToDtsRouting.DTS_HD_OUTPUT_FORMAT`, the format the
   transcode really hands it (`b33377cb4`). This replaces "test unchanged" from decision 2: an id-less format
   cannot take the exemption, and 4 of 6 tests failed.

Settled by repo rules, with no owner question: the protected `7e632f0c3` uses its guidance's aliases, so every
protected line survives verbatim. The lossless default stays an every-box fork rule, with upstream's transcode
exception (fc879c6da) on top. `4f0e49b6f` was adapted: upstream's Hi10P route to mpv wins, the fork's duplicates
went, and `mpeg4` left `mpvHwdecCodecs` as in 8868e2efe. `27d752bd7` ports upstream's `friendlyVideoHdrType`
change into `VideoHdrLabel.kt`. A fifth new commit, `fe3917d32`, adds four fork rows to upstream's new settings
search index (b858c96aa), whose test failed without them.

**Setting decisions:** the one value this pass sets that upstream touched is the lossless default. It stays the
fork's every-box rule, with upstream's exception on top. Plain DTS on the own IEC track is a new upstream default;
the plan set no route for it, and `hbr_iec` now covers it. The settle holds needed nothing: upstream keeps its 2 s and the fork's
`afr_settle_ms` row stands. The other upstream defaults apply on the Shield with no switch. They are listed in
`docs/shield-todo.md` under "Upstream defaults taken with the sync of 2026-11-11". Four older rows there were
corrected: `hbr_iec`, `dts_hd_tv_passthrough`, the lossless default and the 2026-10-31 decoder release, now opt-in
(3412e2803).

**Evidence**

- `verify` (`1576c65e1` → `fe3917d32`): range-diff 310 identical, 36 changed, 0 dropped, 5 new. Protected lines:
  aac-to-dts 45 commits, 5565 lines, 0 lost; hlg-to-dv 107 commits, 17030 lines, 0 lost. Result: all checks pass.
- Waivers: `--allow-same` on `MpvHi10pFallback.kt` (the adapt takes upstream's file). `--allow-changed` on
  `AacToDtsRouting.kt`, `EncodedFrameCountingAudioSink.kt`, `VideoHdrLabel.kt`, `VideoHdrLabelTest.kt`,
  `IecDtsHdTranscodeSplitTest.kt`, `scripts/shield_build_install.sh` and `scripts/tests/test_upstream_sync.py`.
  `--allow-new` on the 5 new commits `61bc391c0`, `1282ea139`, `51839059b`, `b33377cb4` and `fe3917d32`.
- `judgement`: 65 paths differ from the mechanical merge, all 65 declared.
- Tests before the push: two local Gradle runs of the touched suites (426 tests, then 646 with 0 failed). The
  `ShieldBuildScript` pytest cases passed, 14 of 14. The first run's 4 failures led to decision 5.
- APK: a local build passed `protected-apk` for `libffmpegJNI.so` (with the DTS-HD MA writer) and
  `libnuvio_rpu.so`.
- Independent review: no high findings, two low follow-ups. The README had lost upstream's subtitle-font and
  TheTVDB credits; this PR restores them. The fork README has no badge row, so the licence badge stays out. The
  second follow-up is open below.
- CI: `Checks` run 43192825898 on `b33377cb4` failed the compare job. `SettingsSearchTest` was a new failure,
  fixed by `fe3917d32`. `ParallelRangeReopenAtStartTest` failed on timing; its code equals upstream's, and it passed
  locally and on a rerun. Run 43195893622 green on `fe3917d32`: no new failures, both runs complete. No device run
  is on record for this sync.

**Open, for the owner**

- Review follow-up, issue #61: `MatroskaExtractor`'s early audio scan counters (`trueHdSamplesToAnalyze`,
  `dtsTypeBlocksToRead`) are not reset when the DV2.10 retry runs the scan again.
- CI and release builds pass no version, so they get upstream's 1568 / "1.1.0-nt.9.2". Only the local script is
  fixed.

**Resolution:** the fork is on upstream 1.1.0-arc.2, and `main` mirrors `96f0ca1bf`. Upstream's 12 newer
first-parent commits wait for the next sync.

## 2026-11-10: DV4.9 A full-length HLG title through the real path

- [DV4.9][device][owner][new-build] A full-length HLG title through the real path: the dashboard button, the
  PC worker over the NzbDAV mount, the manifest served by the subtitles add-on, the URL
  `https://subs.m4ntic.tech/dv/` from DV4.8.
  Gate: the fetch lands inside the wait, every AU of a played stretch carries the manifest's L1, two seeks
  and a resume keep it (or log the fallback for AUs before the IRAP), no added dropped frames, the
  `ShotListDvRpuSource` count line in the log. Needs: DV4.8, subtitles add-on H1.4 (which needs hdr-analyze
  `mkvdovi manifest` on the PC: a v0.9.0 release or a build of main).

- **Path:** the owner pressed "Generate HLG dynamic metadata" on the subtitles add-on dashboard for a played
  HLG WEB-DL episode (8,057,515,478 bytes, 58 min, 4K25) streamed through AIOStreams. The release was on no
  mount, so it was fetched by hand from the job's stream URL to the PC; the add-on's H1.6 makes that step
  automatic. The PC worker ran `mkvdovi manifest` (CUDA) and uploaded the 903,768-byte manifest, lookup
  `87f60216ba1d…`, served at `https://subs.m4ntic.tech/dv/`.
- **Build:** the DV4.8 build (APK sha256 `7985cd4b…`, `1.1.0-nt.10`) on the Shield TV Pro 2019, toggle on
  with the default folder, setprop blank. Earlier that day the display reported HDR10 only
  (`mSupportedHdrTypes=[2]`), so `DV_CONVERT` was off and no manifest was fetched; the owner fixed the TV
  side and the next start logged `DV_CONVERT: on`.
- **Signalling:** the hvcC is 23 bytes with no parameter-set arrays; the container states transfer 18, the
  in-band SPS 14 and the alternative-transfer SEI 18. The extractor logged "HLG for 8.4 from the
  alternative transfer SEI (SPS from the first AU)" (DV2.10, DV2.11).
- **First run (19:54):** fetch 733 ms, "manifest 87f60216ba1d accepted for the track, 3840x2160"; played from
  the start, several seeks between 11:28 and 28:44 (each ready in 40–552 ms), then closed: "21151 AUs from
  the manifest, 0 from the fallback". `dropped=0` in every captured 10 s line; the lines from about 19:55 to
  20:05 rotated out of the ring buffer before the capture started.
- **Resume (20:09):** captured to a file from a cleared buffer. Resumed at 28:50, fetch 639 ms, accepted,
  then fast scrubbing towards the end and steady playback to the credits: "14707 AUs from the manifest, 0
  from the fallback". 2 single drops (`maxConsecDropped=1`), both between seeks around 55:44–57:16 with 1 s of buffer;
  0 in steady playback. The owner accepted these as not added by the manifest path.
- **Next episode:** autoplay moved to the next episode, which has no manifest: "no manifest for lookup
  5b460f9dce6f (HTTP 404)", and it played as 8.4 with the static fallback.
- **Not run:** the RPU dump (`debug.nuvio.rpu_dump` blank), so the injected L1 was not compared per AU with
  the manifest; DV4.5 showed that comparison byte for byte on the same code path.
- **Captures:** `~/shield-snapshots/20261110-dv49-s03e04/` on the Mac (not committed).

## 2026-11-08: DV4.8 A saved setting for the manifest folder (PR #58, PR #59)

- [DV4.8][desk] A saved setting for the manifest folder (owner, 2026-11-07): `debug.nuvio.dv_manifest_url`
  is lost at every Shield reboot. Add an on/off and an `http(s)://` folder URL to the player settings next to
  `convertHdrToDolbyVision` (`PlayerSettingsDataStore`, per profile), read by `ShotListManifest` at track init;
  the setprop stays as a debug override that wins when set. Gate: DataStore and settings-screen tests, red
  first; a reboot test on the Shield keeps the URL and the next HLG playback logs the manifest fetch. Needs:
  DV4.1.

- **Setting (PR #58):** Player settings → DV/HDR gains "Scene metadata from a manifest folder" and
  "Manifest folder" (`http(s)://`, no query or fragment), per profile and device-local (not synced),
  greyed unless the HLG/HDR10+ conversion is on. A non-blank `debug.nuvio.dv_manifest_url` still wins.
  Reviewed by Codex and Gemini.
- **Default folder (PR #59, owner 2026-11-08):** typing a URL on the Shield remote is slow and the owner
  is the only user, so the folder defaults to the subtitles add-on's `https://subs.m4ntic.tech/dv/`
  (`DvManifestFolder.DEFAULT_URL`); saving an empty folder restores it. The toggle still starts off.
  `DvManifestSettingTest` was red first (no default) and the 15 DV manifest unit tests pass.
- **Reboot gate:** local build of the PR #59 branch (APK sha256 `7985cd4b…`, cert `c22ec9…`) on the
  Shield TV Pro 2019. The owner turned the toggle on with the default folder; `adb reboot`, setprop
  blank after boot. The owner saw the toggle and folder kept, then played an HLG WEB-DL episode streamed
  through AIOStreams: `DvShotList` logged "manifest folder from the player setting" and then "no manifest
  for lookup 87f60216ba1d (HTTP 404)", so the playback used the static fallback. The add-on folder
  answers; it held no manifest for that release.
- **Not run:** a fetch that returns a manifest from the add-on (DV4.9).

## 2026-11-07: DV4.5 A local sidecar end to end, on the device (PR #55)

- [DV4.5][device][owner][new-build] A local sidecar end to end. Gate: every AU of the title carries the
  sidecar's L1 (debug log), no added dropped frames, the owner's G-E reading. Needs: DV4.1, DV1.8.

- **Build and chain:** local build of `a90ec160a` (APK sha256 `87fd2b91…`), Shield TV Pro 2019 → LG OLED
  C9, decoder `OMX.Nvidia.DOVI.decode`, "Convert HLG and HDR10+ to Dolby Vision" on. The title is DV1.8's
  D1 source: the plain 1-minute 4K25 HLG documentary cut of the hdr-analyze dev corpus (1526 pictures, not
  Dolby Vision), added to the owner's Jellyfin test library as "D1 HLG source" and played from there.
- **Manifest:** hdr-analyze main at `f318efe` (P15.5), `mkvdovi manifest` with the defaults (8.4
  bt2100, CM v4.0, accurate quality) on the Mac's CPU: 87 s, 14 shots over 1526 pictures, coverage
  `full`, `l1_policy` measured. Its `lookup_key` (`a083a508…`) was recomputed from the file on the
  Jellyfin host and matched. Served as `<lookup_key>.dvmanifest.json` from a plain HTTP folder on the
  Mac on the LAN (`debug.nuvio.dv_manifest_url`); `debug.nuvio.rpu_dump` 6000.
- **Run A, manifest on, from frame 0 to the end:** the fetch took 458 ms (17220 bytes), the manifest was
  accepted for the track, and `DvShotList` logged "1526 AUs from the manifest, 0 from the fallback". The
  dump (`rpu_dump_to_bin.py --order pts`, 1524 records; the last anchor's 2 B-frames fall after the
  gap) equals the RPUs of DV1.8's `mkvdovi` 8.4 file from the same source: `rpu_l1_compare.py` 0 L1 and
  0 other differences. Against the manifest's shots, avg and max are equal on every frame; min is 12 on
  every frame, because the builder clamps L1 min to at most 12 as `dovi_tool` does
  (`dovi_rpu_builder/src/static_l1.rs:21`), while the manifest stores the unclamped value.
- **Run B, manifest off (static 8.4), same file from frame 0:** every dumped RPU carries the static L1
  (0, 1283, 3079), as expected.
- **Dropped frames:** every 10 s `BUFFER:` line of both runs shows `dropped=0 maxConsecDropped=0
  skipped=0`, one `counterScope` per run.
- **G-E (owner, LG C9):** run A, with the manifest's per-shot L1, looked better than run B with static L1.
- **Not run:** seeks, a resume or a start inside a shot with the manifest, and a server on the owner's
  Oracle host.
- **Found on the way:** the Shield reaches the Oracle host only through its public reverse proxy, not
  its private or tailnet address, so serving manifests from Oracle needs a proxy route (DV4.3). Oracle's
  `mkvdovi` and `hdr-analyze` builds predate the `manifest` command. The Jellyfin test library held only
  the converted D1 and D2 files; the plain HLG source now sits beside them.
- **Session:** M2 snapshot and restore clean (`~/shield-snapshots/20261107-1409-dv4-5/`, local only:
  DRIFT 0, OWNER 0; the one INFO line is the installed APK, now the build above), with the logcat, the
  manifest, both rebuilt `RPU.bin` files and the reference.

## 2026-11-07: M3.3 Video frame counters on the BUFFER line (PR #54)

- [M3.3][desk] Log `droppedBufferCount`, `skippedOutputBufferCount` and `maxConsecutiveDroppedBufferCount`
  with the 10 s `BUFFER:` line.
  - `onDroppedVideoFrames` fires only after 50 drops (`PlayerRuntimeControllerInitialization.kt:3462`), so
    single drops never reach logcat today.
  - Gate: unit test.

- **Evidence:** `PlaybackDecoderCounterFieldsTest` (5: a single drop below the callback threshold, a
  replaced renderer, tunnelled output, modes without counters, no video). Full unit gate green (8550
  tests). Tier 1 review on PR #54: codex 1 P1 (tunnelled output left out the skipped count), FIXED with
  the test red first.
- **Resolution:** `PlaybackDecoderCounterFields` appends `dropped=`, `maxConsecDropped=`, `skipped=` and
  `counterScope=` for MediaCodec and tunnelled output, and `frameCounters=<mode>` for native or
  unsupported output. The counts are cumulative per renderer; `counterScope` changes when a new renderer
  starts them again from zero. This gives DV4.5 its "no added dropped frames" evidence in logcat.

## 2026-11-06: DV1.8 G-C, precise half, on the device (PR #53)

- [DV1.8][device][owner][new-build] G-C, precise half (DV1.4 closed on the owner's eye check): the
  `mkvdovi` files (8.4 bt2100 and canary, 8.1 from HDR10 and HDR10+, the L1 variants) played through
  Nuvio with the DV2.8 dump on, from the start, from a mid-file resume point and with seeks. Gate: the
  dumped RPUs validate with `dovi_tool info` and equal the files' RPUs; the owner's TV readings and the
  playback chain in the log; the G-C rows of the qualification matrix set. Needs: DV2.8.

- **Build and chain:** local build of `6009d0979` (APK sha256 `5459d21c…`, cargo-ndk `libnuvio_rpu.so`),
  Shield TV Pro 2019 → LG OLED C9. Files from the owner's Jellyfin on the Oracle host, opened in Nuvio's
  Jellyfin source. Decoder `OMX.Nvidia.DOVI.decode`; the display manager logged a Dolby Vision source.
  `debug.nuvio.rpu_dump` 6000, so each playback dumped every AU it queued.
- **Files made for this step:** `mkvdovi` 0.8.0 (binary sha256 `d2d1eb2f…`), `dovi_tool` 2.3.4, from 1-minute
  4K25 cuts of the hdr-analyze dev corpus: D1 = HLG documentary → 8.4 (`--hlg-composer bt2100`, 1526
  frames, CM v4.0, L9 BT.2020); D2 = HDR10+ Profile B series → 8.1 (`--hdr10plus-l1 hdr10plus`, 1552
  frames, L9 P3-D65). Reference RPUs from `ffmpeg -c:v copy -bsf hevc_mp4toannexb | dovi_tool extract-rpu`.
- **Method:** `rpu_dump_to_bin.py` rebuilt one `RPU.bin` per generation (start, each seek, each resume),
  and each record was matched to the reference frame with the same PTS. `dovi_tool extract-rpu` writes
  display order, so reference entry k belongs to the k-th smallest packet PTS (a decode-order mapping
  shows false differences on every B-frame).

| File | Sessions | AUs dumped | Equal to the file's RPU | Coverage | Owner on the TV |
|---|---|---|---|---|---|
| D1, 8.4 bt2100 from HLG | 2 | 2020 | 2020 | start from frame 0, 5 seeks, a second start | Dolby Vision, neutral colour |
| D2, 8.1 from HDR10+ | 4 | 2165 | 2165 | start from frame 0, 3 seeks, three more starts | Dolby Vision, all fine |
| Native Profile 8.1 web series, 3-minute cut | 1 | 2224 | 2224 | start from frame 0 (1671 AUs), 8 seeks, resume at 2:04 | Dolby Vision, all fine |

  All 24 rebuilt generations parse with `dovi_tool info`; no record was lost or failed its CRC.
- **Earlier readings counted toward the step** (hdr-analyze `docs/ROADMAP_LOG.md`, 2026-11-04, P14): an
  8.1 canary (chroma constants −1/16) turned the picture green on the C9 in Nuvio over Jellyfin, and the
  owner judged three dynamic-contrast strengths of one title. Those variants change the reshaping as
  well as L1/L3, and their RPUs were not dumped. DV1.4 (2026-10-23) is the eye check of the `mkvdovi`
  8.4 bt2100 and canary files.
- **Not run:** no `mkvdovi` file from plain HDR10, no variants that differ in L1 alone, and no 8.4 canary
  file (`mkvdovi` 0.8.0 offers only the `preset` and `bt2100` composers). The owner closed the step
  without them: every HDR10+ and HLG file tested so far played correctly.
- **Session:** M2 snapshot and restore clean (`~/shield-snapshots/20261106-1206-dv18/`, local only), with
  the logcat, the per-generation `RPU.bin` files and the references. adb first failed with "No route to
  host" while `nc` reached the port: macOS Local Network privacy blocked the terminal host app.

## 2026-11-06: DV4.1 Shot-list provider in the fork (PR #52)

- [DV4.1][desk] Shot-list provider in the fork: load a manifest from a file or URL, check identity
  incrementally as AUs are read, inject in the extractor. Gate: unit tests; a different encode of the
  same title is rejected. Needs: DV4.4, DV4.6, DV4.7, DV2.2, DV2.3; for HLG also DV2.4. The manifest is
  found by `lookup_key` (size plus SHA-256 of the first and last MiB, two range reads through the
  existing DataSource stack) on a configured HTTP folder (the owner's Oracle host). The 8.1 path needs a
  fallback RPU for AUs before the first validated IRAP and after a rejection, so it waits for DV3.3; HLG
  first. Tests can use hand-made manifests before P15.3 lands.

- **Evidence:** `ShotListManifestTest` (12: the `lookup_key` against digests computed with Python's
  hashlib, the two reads, a chunked server through `Content-Range`, a missing manifest, the wait, a
  stalled fetch that does not hold up the next file), `ShotListDvRpuSourceTest` (15: every check, a
  different encode refused at the source or track check and rejected by the matcher mid-stream, the
  drop kept across a second prepare) and three real-extractor cases in `MatroskaRpuInjectionTest`
  (the track identity, Tracks before Info, AUs with the manifest's RPUs until a rejection). Full unit
  gate green (8545 tests). Tier 2 review on PR #52: codex 4 P1 findings, all FIXED with tests red first;
  gemini LGTM.
- **Resolution:** opt-in by `debug.nuvio.dv_manifest_url` (an HTTP or `file://` folder) and
  `debug.nuvio.dv_manifest_wait_ms` (3 s). `ShotListManifests` reads the identity through the playback
  `DataSource` stack and fetches `<lookup_key>.dvmanifest.json` without the stream's headers;
  `ShotListDvRpuSource` checks source, track and composer, and `ShotListTrackRpus` feeds every AU to the
  matcher, falling back to the static 8.4 RPU with a provider switch. 8.1 waits for DV3.3; the
  single-video-track check is not made (DESIGN 2.8).

## 2026-11-06: DV4.4 The playback manifest in hdr-analyze (hdr-analyze PR #96)

- [DV4.4][desk] In hdr-analyze, the playback manifest of `DESIGN.md` 2.8 around the L1 payload, written
  by `mkvdovi` and accepted for imported `RPU.bin` files. Gate: tests with variable frame rate, a
  non-zero start, an open-GOP start, a different encode and a mismatched composer. Needs: DV2.1.
  Done when hdr-analyze P15.3 passes. The `RPU.bin` import (P15.4) is deferred (owner, 2026-11-05):
  the owner's flow makes measured manifests only.

- **Evidence:** hdr-analyze P15.3 merged as its PR #96 (2026-11-05). Its gate, logged in hdr-analyze
  `docs/ROADMAP_LOG.md`: VFR, a non-zero start and open GOP accepted; builder RPUs from the manifest
  equal mkvdovi's `--keep-source` output byte for byte for 8.4 bt2100 and 8.1; a different encode and a
  mismatched composer rejected; `extra.json` goldens and RPU baselines unchanged. Closed in the DV4.1 run
  of 2026-11-06, which found the fork's line still open.
- **Resolution:** the fork's `nuvio_rpu` pin (`eb727a0`, DV4.6) differs from hdr-analyze main only by
  three lines in `dovi_rpu_builder/src/lib.rs`, so it parses P15.3's manifests. hdr-analyze P15.5 (an
  FFmpeg-cut open-GOP file with negative leading timestamps is refused by the producer) is open there
  and does not block the player. P15.4 (`RPU.bin` import) stays deferred.

## 2026-11-06: DV4.7 Extractor inputs for the matcher (PR #51)

- [DV4.7][desk] Extractor inputs for the matcher: raw Matroska ticks (Cluster timecode + block timecode,
  not rounded µs), the block's lace count and a decode index per AU, passed to `TrackRpus.next`; and the
  rule for a rejection inside a shot (DESIGN 2.2, refresh on the lowest-pts AU queued after it). Gate:
  real-extractor tests, red first, including a rejection on a future reference followed by earlier
  B-pictures. Needs: DV4.6.

- **Evidence:** three `MatroskaRpuInjectionTest` cases through the vendored extractor, red before the
  change (ticks came out as rounded µs, the decode index stayed 0, B5 had no refresh): raw ticks at a
  TimestampScale of 11 111 ns with a negative block offset and a laced block; the decode index restarting
  at a seek; a rejection on P8 decoded before B6, B5 and B7, where B5 (first fallback picture on screen)
  carries the refresh. Two `ConvertedTrackInjectorTest` cases: a seek ends the window; a refused AU keeps
  its decode index. Full unit gate green (8515 tests). Tier 1 review on PR #51: codex LGTM.
- **Resolution:** `AuInput` carries the presentation time, ticks (Cluster plus signed block timestamp,
  one value for every frame of a laced block), lace count and decode index (per extractor generation,
  counted in `ConvertedTrackInjector`). `AuRpu.providerSwitch` marks the first fallback AU; the injector
  refreshes it and every later AU presented before all AUs written since, until a seek (DESIGN 2.2).
  The DV4.1 provider passes `ticks` as the matcher's pts and `laceCount > 1` as `laced`; the matcher
  keeps its own decode index (hdr-analyze `matcher.rs:150`).

## 2026-11-05: DV4.6 JNI bridge to hdr-analyze's playback manifest (PR #50)

- [DV4.6][desk] JNI bridge to hdr-analyze's `dovi_rpu_builder::manifest` (P15.2): bump the `nuvio_rpu`
  pin, expose parse, `check_source`, `check_track` and `AuMatcher::next` / `reset` with their stable codes.
  Gate: JVM tests through a fake native plus a device-free Rust test of the bridge; the APK still builds.
  Needs: hdr-analyze P15.2 merged.

- **Evidence:** `native/rpu_builder`: `cargo test` (31) and `cargo test --features jvm-tests` (43, a real JVM
  with `-Xcheck:jni`, every new `Java_*` export called on a manifest built in code); Kotlin
  `DoviRpuBuilderTest` (13) and `PlaybackManifestSessionTest` (8, through a fake native); full unit gate
  green (8510 tests); the arm64 `libnuvio_rpu.so` builds (665656 bytes, 17 `Java_*` exports, 16 KB
  aligned) and the APK assembles. Tier 2 cross-review on PR #50: codex and gemini, both LGTM.
- **Resolution:** the pin moved from `f55c779` to `eb727a0` with all 32 fixtures unchanged. Eight exports
  wrap `PlaybackManifest::parse`, `check_source` (plus the `lookup_key` comparison the crate leaves to the
  player), `check_track` (the Matroska time base reduced to lowest terms), `check_composer`, the
  manifest's `RpuBuilder` and `AuMatcher::new` / `next` / `reset`. Builders, manifests and matchers share
  one handle counter, so a wrong-kind handle is code 21; crate refusals are code 8 and the reject reasons
  1 to 6 come in the `long[9]` verdict. Calls and codes: `native/rpu_builder/README.md`.

## 2026-11-04: U1.5 sync onto upstream 1.1.0-nt.10 (PR #47)

- [U1.5][desk] Rebased `perf/shield-pass` from `17b2029e3` onto `d1d47c8ca`: 122 upstream commits behind (14
  first-parent, among them the merge of official 1.1.0-beta.10), 320 fork commits. The new tip is `3ec934aae`, with
  321 fork commits. Tags: `sync/2026-11-04/old-{perf,main,base}`. `sync.py due` said `wait` (the official merge was
  2.8 h old); the owner synced anyway.

**Classify (tier `fanout`, 9 analysts and a critic):** 3 files conflicted in the trial merge, one of them the protected
`MatroskaExtractor.java`; 83 fork commits touched files upstream changed. Verdicts: 0 drops, 0 protected asks,
3 keep-resolve, 0 keep-adapt, 80 keep-clean; 237 commits touched nothing upstream changed.

**Dry-run (U1.12):** 3 predicted stops, 3 real: `c0ff750d9` (`MetaRepositoryImpl.kt`: upstream's `flightKey` with the
fork's lazy start), `e034d8f03` (pt-BR strings: upstream's moved line first, then the Shield notes) and the protected
`42f4e5ac1` (`MatroskaExtractor.java`: upstream's alternative-transfer SEI block, then the fork's logging block).

**Owner's decisions:** none were needed. The one new commit, `3ec934aae`, is test-only. Upstream's SEI peek
(553548679) logs through Media3's `Log`, which calls `TextUtils.isEmpty`, a stub on the JVM. Nine HLG SEI tests failed
on a native track, so the two test classes now mock `TextUtils`, as the zlib case already did.

**Evidence**

- `verify`: 317 identical, 3 changed, 0 dropped, 1 new. Protected lines on `299f598ad` (before the test commit):
  aac-to-dts 45 commits, 5951 lines, 0 lost; hlg-to-dv 99 commits, 14750 lines, 0 lost. On `3ec934aae` with
  `--allow-new 3ec934aae` and `--allow-changed` on `MatroskaSampleSeiTest.kt` and `MatroskaSeiHlgScanTest.kt`:
  13958 hlg-to-dv lines, 0 lost. The waiver leaves the two test files out of the line check; the test commit only
  adds lines to them (23 added, 0 removed).
- `judgement`: 5 paths differ from the mechanical merge, all declared: the 3 resolutions and the 2 test files.
- APK: `protected-apk` passes for `libffmpegJNI.so` and `libnuvio_rpu.so` (tree `3e8e2e9cb`) on `299f598ad`; the
  test commit changes no APK input.
- Independent review: all 3 resolutions are correct, and no fork hunk in those files was lost, by comparing each
  commit's added and removed lines before and after the rebase. Upstream's peek runs only on a track the fork leaves
  native, so a converted track still publishes only Dolby Vision formats.
- CI: `Checks` run 41829298674 on `299f598ad` failed the compare job with the 9 new failures above. Run 41832356577
  green on `3ec934aae`: no new failures against upstream's baseline, both runs complete. Locally the `dvmkv` suite
  passed, 143 tests. Not run on the Shield.

**Open, for the owner**

- The fork's DV2.4 block (`42f4e5ac1`) and upstream's peek both read the first sample's alternative-transfer SEI.
  The fork's log could reuse upstream's peek. The fork's block is protected, so it stays as it is for now.
- On a native HEVC track with HLG only in a first-sample SEI, upstream now publishes the format again as HLG. The
  fork's decision at track init stays as it was. It is not checked on the TV.

**Resolution:** the fork is level with upstream 1.1.0-nt.10, and `main` mirrors `d1d47c8ca`.

## 2026-11-04: M1.2 `shield_measure.py` and its Shield dry run (PR #45)

- [M1.2][desk][device] Write `scripts/shield_measure.py`. It takes `--serial` and wraps every adb call in a
  timeout. It runs D-pad journeys with `input keyevent` (Home row, rows down, sidebar, details, settings) and
  reads `dumpsys gfxinfo <pkg> reset` / `framestats`, `am start -W` and a JankStats summary. For playback it
  reads click → `PLAYBACK_STARTED`, seek → first frame, drops, underruns and `restartIfDisabled`. On a daily
  app it never compiles, force-stops or clears: it measures a cold start only when the app is not running. No
  `dumpsys meminfo` during audio (it caused an underrun restart in the report). The details journey reads the
  `DetailEntryTrace` stages the app already logs (`viewmodel_setup` to `controls_focus`, tag `NuvioDetails`).
  Gate: dry run against the Shield. Needs: M2.1. Landed: PR #44; gate pending.

- **Evidence:** dry run of the merged script on `com.nuvio.tv.test.shield` (the installed local build of
  55f446193), in `~/shield-snapshots/20261104-1245-m1-2-dry-run-merged/`. The run on the night of 2026-11-03 used the
  head before the review fixes, so it did not count. M2 snapshot first; `shield_restore.sh` verdict clean
  (drift 0, owner 0). Every command exited 0, also a first playback run that measured nothing (CENTER
  opened the stream picker; its `missing` named the gap). No Watchdog or `flush_work`.
- **Cold start** (`start --force-cold`): 2406 ms (`am start -W` TotalTime, COLD).
- **UI** (`ui --journey all --shots --details-trace`, one repeat). Each shot shows Home with focus on the
  first Continue watching card.

  | Journey | Frames | Janky % | p50 ms | p90 ms | p99 ms | JANK lines |
  |---|---|---|---|---|---|---|
  | home-row | 377 | 2.39 | 10 | 21 | 61 | 8 |
  | rows-down | 134 | 0.75 | 9 | 21 | 32 | 1 |
  | sidebar | 84 | 11.9 | 14 | 48 | 150 | 8 |
  | details | 84 | 13.1 | 7 | 57 | 150 | 11 |
  | settings | 66 | 15.15 | 13 | 97 | 350 | 11 |

- **Details stages missing.** The details journey (DOWN, CENTER) lands on the second Home row, which on this
  Home is a collection: CENTER opens `folder_detail`, not a title's details, so `DetailEntryTrace.begin()`
  (`NuvioNavHost.kt:245`) never runs. The device logcat had no NuvioDetails line; a second details-only run
  gave the same. The script's `missing` reason names only "trace off" or "no DetailEntryTrace". This is a
  Home-layout fit problem for M1.5, like the one-card Home.
- **Playback** (`playback --seeks 3`): a 4K Dolby Vision, DD+ 5.1 episode, started from Continue watching
  and its stream picker. Click → `PLAYBACK_STARTED` 3537 ms (first frame → playing 613 ms, AFR track hold
  off). Seek → first frame 75, 66, 69 ms (median 69, all `via=first_frame`, none READY-only). Dropped frames 3;
  `restartIfDisabled` 0; freezes 0. IEC underruns null: DD+ does not use the packer.
- **Not covered:** a daily app (`com.nuvio.tv.test`), the upstream app, and repeats; those are M1.4.
- **Resolution:** the script landed in PR #44 and its gate is met here (PR #45). The details stages wait for
  M1.5, whose step now names the details journey.

## 2026-11-03: Q2.5 settle hold default (PR #43)

- [Q2.5][device][owner] Settle hold 600 against 1200 ms, three starts each of a TrueHD title whose rate
  differs from the UI mode. Gate: no AudioSink write errors, no `restartIfDisabled`, picture and sound locked;
  default decided.

- **Evidence:** the Q2.5 table in "Q1.2, Q1.3 and Q2.5 device session" below
  (`~/shield-snapshots/20261103-1131-q1-q2-session/`): a 25 fps DTS-HD MA title stood in for TrueHD; unit test
  `TrackAfrSettleHoldTest`; full unit gate green (8107 tests).
- **Resolution:** the owner chose 600 ms on Nvidia; other boxes keep 2 s and `debug.nuvio.afr_settle_ms` still
  overrides it.

## 2026-11-03: Q1.2 `hbr_iec` default (PR #42)

- [Q1.2][device][owner][new-build] `hbr_iec` 0 against 1 on a TrueHD Atmos title and a DTS-HD MA title
  (tunneling off), each with a seek and a pause: upstream 1.1.0-nt.7 keeps the TrueHD stream alive through
  them on the packer path only (3aeb1e180). Record the AVR indicator and whether it relocks, `HBR active
  payload=` against `HBR DIRECT`, `iec_keepalive_armed`, and `restartIfDisabled`. Gate: readings in the log; default decided. Needs: Q1.1.

- **Evidence:** the readings table and the AAC check in "Q1.2, Q1.3 and Q2.5 device session" below
  (`~/shield-snapshots/20261103-1131-q1-q2-session/`, `20261103-1303-q12-aac-check/`); unit test
  `SystemPassthroughDefaultTest`; full unit gate green (8107 tests).
- **Resolution:** the owner chose the packer. "System passthrough" reads as off when nothing is saved, as
  upstream has it; a saved choice and `debug.nuvio.hbr_iec` still win. Q1.1's log renames had not landed;
  `HBR RAW` stood in for `HBR DIRECT`.

## 2026-11-03: Q1.2, Q1.3 and Q2.5 device session

Chain: Shield (HEAD 36dcd7046 debug build, 1.1.0-nt.9.2) → Sony HT-A9 → LG OLED C9; UI at 3840x2160 23.976 Hz
(mode 21); ExoPlayer, tunnelling off. Snapshot and logcat: `~/shield-snapshots/20261103-1131-q1-q2-session/`;
the restore ended clean (drift 0).

- [Q1.3][device][owner] E-AC3 Atmos: play an E-AC3 JOC stream and record the AVR indicator. Gate: reading in
  the log.
  - **Done.** E-AC-3 passthrough, 6 ch, 48 kHz (`AUDIO_START … Passthrough (E-AC-3)`; the HAL logs "treat the
    format EAC3_JOC as EAC3"). The HT-A9 showed **Dolby Atmos**; the owner heard no fault. The HT-A9 shows the
    same "Dolby Atmos" for TrueHD Atmos, so its indicator cannot tell the two apart.
- [Q1.2] `hbr_iec` 0 against 1, each arm with one seek and at least one pause:

  | Title | `hbr_iec` | Path in logcat | HT-A9 | Seek ready | Pause | `restartIfDisabled` | Owner |
  |---|---|---|---|---|---|---|---|
  | TrueHD Atmos, 23.976 | 0 | `HBR RAW` (platform) | Dolby Atmos | 86 ms | 2, clean | 0 | fine |
  | TrueHD Atmos, 23.976 | 1 | `HBR active payload=IEC_BURST` | Dolby Atmos | 323 ms | 2, keep-alive filler up to 1487 bursts | 0 | fine |
  | DTS-HD MA, 25 fps | 1 | `HBR active payload=IEC_BURST` | DTS-HD MSTR | 94 ms | 2, clean | 0 | fine |
  | DTS-HD MA, 25 fps | 0 | `HBR RAW` (platform) | DTS-HD MSTR | 43 ms | stutter on resume | 3 (start, seek, resume) | stutter |

  - Packer: 0 underruns on every `iec_health` line. Keep-alive arms for TrueHD only; DTS-HD keeps about 1 s queued
    against about 0.25 s for TrueHD. On the platform path the DTS-HD audio ran on 224 ms after the pause, and the
    HAL reconfigured about 0.8 s after the resume.
  - **Decision (owner):** the packer becomes the default ("System passthrough" off unless saved), on
    `fix/Q1.2-packer-default`. It merges after an AAC title plays as DTS-HD MSTR on that build, because the
    protected AAC→DTS-HD MA transcode then takes the packer route (part of Q6.11).
  - **AAC check passed** on the `fix/Q1.2-packer-default` build (a61c9c99e), no debug switch set: an AAC title
    (Blue Lights) went out as `HBR active payload=IEC_BURST mime=audio/vnd.dts.hd` at 192 kHz, 2 ch IEC; the
    HT-A9 showed DTS-HD MA. 0 underruns, 0 `dtshdOverflows`, no `restartIfDisabled`, seek ready in 88 ms. The
    owner has played many AAC titles this way without fault. Snapshot: `20261103-1303-q12-aac-check`.
  - Q1.1's log renames did not land first; `HBR RAW` is the line Q1.1 renames to `HBR DIRECT`.
- [Q2.5] Settle hold 600 against 1200 ms, three starts each. No TrueHD title off 23.976 was at hand, so
  the 25 fps DTS-HD MA title (H.264 1080p) stood in, on the packer path. Each start switched 23.976 → 25 Hz;
  Android reported the mode settled in 846–965 ms.

  | Hold | Click to playing (ms) | AudioSink errors | `restartIfDisabled` | HT-A9 |
  |---|---|---|---|---|
  | 600 | 3453, 3524, 3378 | 0 | 0 | DTS-HD MSTR ×3 |
  | 1200 | 3694, 4216, 4554 | 0 | 0 | DTS-HD MSTR ×3 |

  - With both holds the LG C9 showed no picture for 2–4 s after the switch while sound played: the TV relocks
    HDMI after Android reports the mode settled. The owner does not count it as a fault.
  - **Decision (owner):** 600 ms on Nvidia, on `fix/Q2.5-settle-600`.
- Side findings, now Q2.6 and Q2.7: a 24.000 fps E-AC3 title stayed at mode 21 (23.976 Hz) after AFR asked for
  24 Hz; and the preflight "AFR settle complete" line logs after `PLAYBACK_STARTED`.

## 2026-11-03: U1.1 dropped, merge-into-main entry removed (owner)

- [U1.1][owner] Ask the upstream maintainer whether Shield work is wanted, and whether as one pull request per
  theme. Official NuvioTV (`NuvioMedia/NuvioTV`) merged 284 of its last 400 PRs and ysosrs merged 1 of 4, so
  try one small every-device fix on official first, though 18 of 20 candidates need porting there. Gate: the
  answer recorded in the log.
- **Resolution:** dropped by the owner on 2026-11-03 as not relevant. U1.3 no longer needs it.
- The "Merge into `main`" entry left the owner's list the same day. Since U1.7 (PR #25), `main` mirrors
  upstream at the last synced base and `perf/shield-pass` is the default branch, so there is nothing to merge.

## 2026-11-03: U1.5 sync onto upstream 1.1.0-nt.9.2 (PR #41)

- [U1.5][desk] Rebased `perf/shield-pass` from `105b247e4` onto `ccfd1d7b5`: 22 upstream commits behind, 304 fork
  commits. The new tip is `0941cd2b8`, with 304 fork commits. Tags: `sync/2026-11-03/old-{perf,main,base}`.
  `sync.py due` said `wait` (upstream quiet for 10 h); the owner synced anyway.

**Classify (tier `fanout`, 9 analysts and a critic):** 5 files conflicted in the trial merge, one of them the protected
`MatroskaExtractor.java`; 83 fork commits touched files upstream changed. Verdicts: 0 drops, 0 protected asks,
8 keep-resolve, 1 keep-adapt, 74 keep-clean; 221 commits touched nothing upstream changed.

**Dry-run (U1.12):** 9 predicted stops, 6 real. The protected `ff413586a`, `95422f7e4` and `71f5a813c` applied cleanly
once `ed475941c` placed upstream's `DolbyVisionBaseLayerColor` import after the fork's imports.

**Owner's decisions:** both went into the rebased commits.

- `770b9c65d` (was `d6b53c406`, owner rule, keep the fork's value): upstream's `MemoryGovernor.afterHardwareClose`
  (f28fb06c6) lifted a swap refusal without `swapRoom`. Its public overload now returns early when `swapRoomHardware`
  is off, with a fourth `SwapRoomEntryPointsTest` case. On `mdarcy` the lift is off by default; it needs a low-RAM box,
  so it never ran there after init.
- `729cfbb39` (was `f12a8792d`): `pausedAtFirstFrame` reads `pausedByUser`. Upstream's 23ed72cfc made
  `userPausedManually` true during a thumbnails hold too.

**Evidence**

- `verify`: 286 identical, 18 changed, 0 dropped, 0 new. Protected lines: aac-to-dts 45 commits, 5951 lines, 0 lost;
  hlg-to-dv 99 commits, 14750 lines, 0 lost. Waived: `--allow-changed` on `PlayerRuntimeControllerPlaybackStarted.kt`
  and `SwapRoomEntryPointsTest.kt`, the two owner decisions.
- `judgement`: 8 paths differ from the mechanical merge, all declared resolutions.
- APK: `protected-apk` passes for `libffmpegJNI.so` and `libnuvio_rpu.so`. The main checkout had no
  `libnuvio_rpu.so.stamp`, so the library was rebuilt in the worktree (tree `3e8e2e9cb`).
- Independent review: no fork hunk lost and no upstream change lost, by a per-file line-set comparison over the 64
  files both sides changed. Its one finding was a wrong "default unchanged" note on `d6b53c406`, corrected above.
- CI: `Checks` run 41541317062 green on `0941cd2b8`: no new failures against upstream's baseline, both runs complete.
  Not run on the Shield.

**Open, for the owner**

- Upstream's 7abbc5ee3 adds its own colour helper (`DolbyVisionBaseLayerColor`) for Dolby Vision played as its HDR10
  base layer. It does not overlap the fork's HDR10/HLG to Dolby Vision conversion, which runs only without a dvcC.
- Upstream's ccfd1d7b5 can defer the player open behind the thumbnails screen. By reading, it is safe with the
  track-AFR hold; it is not checked on the Shield.

**Resolution:** the fork is level with upstream 1.1.0-nt.9.2, and `main` mirrors `ccfd1d7b5`.

## 2026-11-02: M1.1 PLAYBACK_STARTED stage (PR #40)

- [M1.1][desk] Log a `PLAYBACK_STARTED` stage with the time since the click, next to the first frame, so the
  playback baseline measures what the viewer sees. Gate: unit test on the stage helper.

Resolution: `PlaybackStartedStage` logs `PLAYBACK_STARTED: clickToPlayingMs=… firstFrameToPlayingMs=…
afrTrackHeld=… pausedAtFirstFrame=… seq=…` to logcat tag `TTFF_STAGE` and the playback report buffer, once
per playback session, at the first ExoPlayer `isPlaying` after the first frame. The first frame alone hides
the track-AFR hold (1.8–2.7 s, S1). A later session on the same player (next episode) reports
`clickToPlayingMs=-1`, because the click clock does not re-arm. ExoPlayer only, by the owner's scope; mpv is
not wired. Evidence: `PlaybackStartedStageTest` (13 cases) and the full gate
`:app:testFullDebugUnitTest` (7797 tests, 0 failures). Review: Gemini (substitute for Codex, which was at
its usage limit), LGTM.

## 2026-11-02: U1.9 CI is the gate (PR #36)

- [U1.9][desk] CI is the gate: Checks runs on pushed sync candidates with an upstream baseline job and a
  compare job that fails on new or incomplete results; `shield_build_install.sh` runs `protected-apk` on every
  local build. Gate: a scratch candidate with an injected failure, and one with a crashed test run, fail.

Resolution: passed on three scratch candidates dispatched on 2026-10-31, before the rebase onto PRs #34 and #35
(the rebase did not change the compare code):

| Candidate | Run | Compare with upstream |
|---|---|---|
| `sync/ci-trial-clean` | 41249304077 | success |
| `sync/ci-trial-inject` | 41249306321 | failure: `new failure: com.nuvio.tv.CiTrialInjectedTest.injectedFailure` |
| `sync/ci-trial-crash` | 41249308132 | failure: the test JVM crashed, no JUnit XML, Gradle exited 1 with no failed test |

The same PR landed U1.12 (`sync.py` `dry-run`, `due`, `official-preview`, `judgement`, `docs-entry`, the test heap
hint, the rebase in one subagent; 289 script tests pass) and the U1.15 triage workflow. Both keep their lines with
the gate pending: U1.12 needs the next sync to use the tools, and U1.15 needs a passing blind test and a shadow run.

Review finding F1 (Codex, NEEDS-HUMAN): `compare_results` lets a candidate pass with up to 5 % of upstream's test
classes missing, recorded only as a note. With 99 of 100 classes the comparison returned no problem. The test
`test_one_upstream_class_absent_from_the_candidate_is_only_a_note` asserts that tolerance, so the owner decides.

## 2026-11-02: U1.14 Behavioural tests for fork attachments to upstream paths (PR #35)

- [U1.14][desk] Behavioural tests for how fork code attaches to upstream paths: the IEC route key on a live
  source switch, `swapRoom` through the public entry points, and Tracks-after-Clusters. Gate: each test fails
  when its case is reverted.

Resolution: passed. Each test went red when its case was reverted, and `:app:testFullDebugUnitTest` passed with
7,784 tests and 0 failures after the rebase onto PR #34.

- `SinkOutputRouteKeyTest`: the sink's route-key lambda moved out of `initializePlayer` into
  `sinkOutputRouteKey()`. A url captured at build failed two of the four tests: a pin for B after a switch from
  A to B gave the Bluetooth key, and a pin of the other stream gave the HDMI key.
- `SwapRoomEntryPointsTest`: `swapRoom` is now a required argument of the memory governor's rule functions, so a
  production call without it does not compile. Passing a literal `true` at `pressure()`, `allow()` and
  `swapAllows()` failed all three tests; dropping the argument failed `compileFullDebugKotlin`. Upstream's tests
  keep their old call shapes through test-source extensions and stay unchanged.
- `MatroskaRpuInjectionTest`: a reader that follows `RESULT_SEEK` as Media3 does, over a fixture with Tracks
  behind two Clusters. Three temporary extractor changes each turned it red: no detour, the Cluster position
  set after the detour check, and the detour clearing `readingFromStart`.

Not covered: the one `initializePlayer` call line, which no unit test reaches. The fixture exposed DV3.5, an
older frame 0 loss on a seek back; it is a separate step.

## 2026-11-01: DV3.4 HDR10+ static metadata from the stream's SEI (PR #37)

- [DV3.4][device][owner][new-build] HDR10+ static metadata from the stream's SEI. The DV3.1 title states no
  MasteringMetadata in the container, and S01E02's SEI has P3, 0.0001/1000 nits, MaxCLL 108, MaxFALL 53, so
  its RPUs carry the defaults (L6 0.005/1000 nits, MaxCLL 1000, MaxFALL 400, source range 62..3079, L9
  BT.2020). Read the mastering display (payloadType 137) and content light level (144) SEI of the hvcC or
  the first AU into `DvTrackFacts` for what the container does not state. Gate: for S01E02 the debug
  log and `rpu_l1_compare.py` show the SEI's values against a reference made with them, and the owner's A/B
  on the TV is in the log. Needs: DV3.1.

Resolution: passed on 2026-11-01 on build `38b3c09dd`, Shield to the owner's LG C9 (firmware 05.50.00).
The RPUs equal real `mkvdovi` on all 7231 compared frames, and the owner saw no large difference on the TV.
Commits after that build change only the roadmap and this log, so no rebuild was needed.

**Against real `mkvdovi`.** The reference comes from `mkvdovi --keep-source --verify`, built from
hdr-analyze `def6f03e6` (binary sha256 `af6f18f5…`), with `dovi_tool` 2.3.4, `hdr10plus_tool` 1.7.1,
MediaInfo 26.01 and `mkvmerge` 103.0. The log shows the HDR10+ path, CM v4.0 with L9 primaries 0, source
range 7..3079 on every frame and `Verification passed.` No mastering warning appears. Peak source histogram is
`mkvdovi`'s default. The first row below was repeated on the Mac with its own `dovi_tool`, with the same result.

| Compared with the `mkvdovi` RPU | Frames | L1 differences | Other differences | Flag differences |
|---|---|---|---|---|
| App, switch on | 7231 | **0** | **0** | 97 |
| App, switch off (control) | 7030 | 0 | 7030 | 90 |
| DV3.1 `dovi_tool` reference for S01E02 | 20055 | 0 | 20055 | 0 |

- The last row's other differences are the static fields, because that reference used the defaults. Its 0
  flag differences show `mkvdovi`'s scene starts equal `dovi_tool`'s.
- All 97 flag differences are extra flags in the app, 1 to 4 frames after a reference scene start, with L1
  unchanged. None of the 83 reference starts lacks a flag.
- MediaInfo reports Display P3, 0.0001/1000 nits, MaxCLL 108 and MaxFALL 53, each with source Stream.

**App, switch on against off.** Only L6 minimum, MaxCLL, MaxFALL, L9 and `source_min_pq` differ, plus the CRC,
on all 7030 common frames. L1 and the flags have 0 differences. Off equals the DV3.1 RPUs on 6115 frames.

| Field | On | Off |
|---|---|---|
| L6 max/min/MaxCLL/MaxFALL | 1000/1/108/53 | 1000/50/1000/400 |
| Source range | 7..3079 | 62..3079 |
| L9 primaries | 0 (P3) | 2 (BT.2020) |

**Owner A/B.** Sighted, three rounds in the order off, on, off, from 0:00 and then a seek to 01:06. The
`DV_INJECT` line confirms S1E2, the 8.1 conversion and the side for each. The first round's line had left the
256 KiB log buffer, so its start was repeated to record it. The owner: "I did not see large differences between
these two." The Dolby Vision picture mode was not recorded. A null shows no visible effect on this title and TV.
It cannot show the values are right; the comparison above does that.

**Owner observation, not part of the gate.** Around 04:10 to 04:25 the owner saw green seem to bleed into faces
and a building wall in an outdoor scene. The source shows the same tilt before any Dolby Vision step. In 11
sampled frames, in linear BT.2020, a white shirt sits 0.016 to 0.020 above D65 in `y`, and green is 1.40 to 1.43
times the mean of red and blue across the frame, against 1.05 to 1.23 in two other scenes. The scene's RPU has the
standard matrices and equals `mkvdovi`. This fits light from the grass or the grade; the file cannot show which.
Whether the TV's Dolby Vision mode strengthens it against HDR10 was not tested: the owner chose not to run
`debug.nuvio.dv_hdr10plus 0`.

**Limits of this evidence.**

- The reference comes from the first 1.5 GiB of S01E02, remuxed, 20055 frames. It covers every compared
  frame. No full file ran through `mkvdovi`, and Oracle holds no full copy.
- The comparison covers playback from 0:00. Post-seek RPUs were not compared with `dovi_tool`.
- The known differences from `mkvdovi` in `DESIGN.md` 2.4 still apply to other titles.
- The `DV_INJECT` files in the first Oracle bundle held tool help text. The values above come from the session
  logcats and the A/B rounds.

The session followed M2: snapshot `20261031-2029-dv34-sei`, both switches cleared. `shield_restore.sh` ended
with exit 3 on one item: `system/nv_ir_non_audio_device_connected` went from 1 to 0 during the session. The
session never wrote it, so it stays as the Shield set it. The logcat prune list was put back by hand, and
`adb logcat -p` read `~! ~1000/!` afterwards.

## 2026-10-31: sync cost study (U1.12 to U1.15)

The owner asked how to cut the upkeep of a sync. Five read-only measurements on scratch clones, two designers, a
judge who reproduced the numbers, and a Codex critique.

**Measured**

- The sync of 2026-10-31 took 136 min: 48.6 blocked on two owner answers, 10 of CI, about 77 of other machine work.
  New tokens were about 1.66M, 1.38M of them classify.
- 246 of 262 commits replayed to the exact real tree. Four syncs had 38 stops and 76 hunks. `merge-tree -X ours`
  finds all 38 stops in 2 to 7 s, with 16 false alarms.
- All 5 real issues of 2026-10-31 merged cleanly, so conflict-only analysis would miss them.
- The light path fired on 0 of 4 syncs. Measured cumulatively, 6 of 129 upstream steps qualify, none on 2026-10-31.
- rerere had 0 hits: 76 of 76 conflict texts were unique.
- The 2026-10-27 commit set gives 13 stops, 18 hunks and 130 lines whether synced once or twice. Codex notes that
  replay used resolved parents, so "no cost" is not fully proven.
- Fork size does not predict conflicts. `MatroskaExtractor.java` carries +697 lines and had 2 hunks in four syncs.
  Moving every 8+ line hunk of it and `PlayerRuntimeControllerInitialization.kt` into hooks saved 0 regions.
- Real fork code in upstream files is about 3,700 added lines in 89 files. No fork commit is patch-equivalent to
  upstream (264 of 264 by `git cherry`). Overlap shows up in behaviour, as in the 2026-10-31 adapts.
- Replaying the fork onto official beta.9 gives 68 stops and 244 hunks, against 8 and 12 on ysosrs. The fork depends
  on ysosrs's 213-commit layer.

**Decisions**

- Syncs follow settled batches, at least weekly (the owner's floor).
- Before a new fork feature, check official and upstream. When upstream covers a fork change, prefer dropping the
  fork's version, except for the protected features.
- U1.10 is held. The stack cleanup waits for the next sync's rebase.

**Rejected on the numbers:** squash, theme regrouping, merge instead of rebase, patch queues, large Init and Matroska
seams, a fork Gradle module, retuned light rules, tracking official directly.

**Open:** the 30 to 45 min sync target is an estimate until a pilot sync measures it.

**Blind eval of classify by exception (2026-11-01):** fail, 4 of 5 known adapts. It missed the Video Effect rebuild
during the A/V quiesce, and the critic did not catch it. It found 7 further adapts, and one critic contradiction stopped a
fix that would lose a protected line. Cost 1,085,378 tokens and 29.9 min against 1,382,704 and 25.1 min, far from the
study's estimate of 0.5M and 12 min. Per-commit classify stays the default.

## 2026-10-31: U1.5 sync onto upstream 1.1.0-nt.9 (PR #33)

- [U1.5][desk] Rebased `perf/shield-pass` from `2b51aba36` onto `d9039df69`: 271 upstream commits behind, 262 fork
  commits. The new tip is `1ef760ac3`, with 263 fork commits. Tags: `sync/2026-10-31/old-{perf,main,base}`.

**Classify (tier `fanout`, 9 analysts and a critic):** 7 files conflicted in the trial merge, 81 fork commits touched
files upstream changed. Verdicts: 0 drops, 0 protected asks, 11 keep-resolve, 5 keep-adapt, 65 keep-clean; 181 commits
touched nothing upstream changed.

**Owner's decisions:** all five adapts went into their own commits.

- `9b616ffbc`: the IEC sink gets the route corrected by the idle-Bluetooth HDMI pin, or upstream's route gate refuses
  the packer on that path. It matters with `hbr_iec=1` or System passthrough off.
- `2f14acf40` (protected): `tunnelingRequested` also skips a USB-audio playback. One line added, none lost.
- `13b982274`: upstream's Video Effect rebuild check waits for the A/V quiesce.
- `ad6d7d8e8`: upstream's `noteJoined` tests `isCompleted`, because a lazy lookup that has not started is not active.
- `9e0478852` (owner rule, keep the fork's value): `swapRoom` is a separate argument, so `mdarcy` keeps refusing and
  other small boxes keep upstream's room.

**New commit:** `4dcf97401` gives the unit test JVM 1 GB of heap (`--allow-new`).

- The first gate failed with `OutOfMemoryError` in `AutoSpeedupDataSourceTest`, which passes alone. A second run failed
  a concurrency assertion in `SpeedTestDownloadsMatchPlaybackTest` instead.
- GC logs of the same run on both trees: live heap after a full GC reaches 488 of 512 MB on plain upstream and 503 MB
  on the fork, with the same step at about 96 s, beside the `ParallelRange*` tests. No main file of those tests differs
  from upstream, so the retention is upstream's. It was not traced to a single test.

**Evidence**

- `verify`: 241 identical, 21 changed, 0 dropped, 1 new. Protected lines: aac-to-dts 45 commits, 5970 lines, 0 lost;
  hlg-to-dv 92 commits, 13279 lines, 0 lost. Waived: `--allow-same` on `PlayerRuntimeControllerTrackSelection.kt`
  (upstream's `player.isTunnelingEnabled` replaces the fork's one line), `--allow-changed` on `AudioShieldPassTest.kt`.
- Gate on `1ef760ac3`: 919 classes, 7726 tests, no failures. The baseline on plain upstream fails only the known
  `testHttpError404`. APK: `protected-apk` passes for `libffmpegJNI.so` and `libnuvio_rpu.so`.
- Independent review of the changed hunks: no fork hunk lost, by a line-set comparison and a three-way merge of the old
  tip with the new base. It found one defect: the route lambda compared the pin with the url captured at build, which
  misses a source switch on a live player. It now reads a `@Volatile currentStreamUrl`. No unit test reaches that
  lambda.
- CI: `Checks` run 41207331028 green on `1ef760ac3`. Not run on the Shield.

**Open, for the owner**

- Should growth stay off on `mdarcy` until Q5.7 reports? Upstream's growth went in as a default.
- `BatchRangeReader` can hold 48 MB on a 384 MB heap, and the strong entry check keeps only 64 MB free. No reading yet.
- In a Tracks-after-Clusters file the early scan starts after Tracks, so a track signalled only in SEI (HLG, HDR10+)
  stays native. That is the safe failure, and it was found by reading the code only.
- The `audio_tunneled_sub` text says "Fit or Fill", but upstream's aspect labels have no Fill. `values-bg` also uses
  older labels than upstream's. Its reworded sentences had no native-speaker check.
- 80 fork commits carry a `Co-Authored-By` trailer from before the attribution rule. The rebase left them as they are.

**Resolution:** the fork is level with upstream 1.1.0-nt.9, and `main` mirrors `d9039df69`.

## 2026-10-31: DV3.1 HDR10+ → 8.1 provider, device gate (PR #30)

- [DV3.1][device][owner][new-build] HDR10+ → 8.1 provider. Gate: an HDR10+ title plays as Dolby Vision
  on the owner's TV; the debug log shows an RPU in every AU and L1 equal to `dovi_tool` for the same
  frames. First write into `DESIGN.md` 2.4 the HDR10+ rules of hdr-analyze `docs/RPU_BUILDER.md`: the
  scene rule runs in presentation order while the extractor reads in decode order; an AU without a
  payload reuses the previous payload in decode order; non-HDR10+ T.35 messages are skipped. Needs:
  DV2.7, DV2.8.

Resolution: passed on 2026-10-30 on build `36e0e192a`, Shield to the owner's LG C9, one 4K 23.976 fps
HDR10+ web series in Matroska. L1 equals `dovi_tool` on all 6115 compared frames.

**Dolby Vision on the TV.** The owner read Dolby Vision on the TV while playing S01E03 of the series. For
the compared playback, S01E02, the log shows the same path: `HDR10+ SEI scan, track 1: 1 HDR10+ SEI in the
first AU`, `DV_INJECT track 1: HDR10+ 8.1`, `Dolby Vision 8.1 as dvhe.08.06`, the decoder
`OMX.Nvidia.DOVI.decode`.

**An RPU in every AU.** `debug.nuvio.rpu_dump` 100000 from 0:00, 255 s of playback, then seeks. The dump's
`au` counter counts every AU the renderer queues, and with N above the AUs played every AU with an RPU
leaves a record. AU ordinals have no gap: 0..6116 in the playback from the start and in each of the five
generations after the seeks. `rpu_dump_to_bin.py --strict` reports 0 problems. `dovi_tool info` 2.3.4 reads
6115 frames of Profile 8, CM v4.0. The dump's last two AUs are left out: playback stopped before their
B-frames were queued.

**L1 equal to `dovi_tool`.** The reference ran on the owner's Oracle host, which has the file:
`hdr10plus_tool extract` (1.7.1, not the 1.7.2 of the handoff; a re-extraction is identical),
`dovi_tool generate --hdr10plus-json` 2.3.4 with the app's params, `rpu_l1_compare.py`:

| Reference | Frames | L1 differences | Other differences | `scene_refresh_flag` differences |
|---|---|---|---|---|
| S01E02, the episode played | 6115 | **0** | 0 | 88 |
| S01E03 | 6115 | 4918 | 0 | 189 |
| S01E04 | 6115 | 4723 | 0 | 175 |

- The run first failed on S01E03. The handoff named that file from the log of an earlier playback, and the
  owner had moved on: `PLAYER_START_REQUEST` shows S1E3 at 11:17:12, S1E4 at 11:17:43 and S1E2 at 11:18:51
  (`startPositionMs=0`), one second before the dumped generation. The durations differ too (3472800 ms
  and 3296608 ms). An offset search matches 100 % only at offset 0 on S01E02. The other episodes agree on
  the shared 9.7 s opening and then diverge, first at frame 232; the best offset match on S01E03 is
  27.8 %. Next time, name the file from the dumped playback's own `PLAYER_START_REQUEST`.
- All 88 flag differences are extra flags in the app, 1 to 4 frames after a reference scene start, with L1
  unchanged. None of the 73 reference starts lacks a flag. A simulation of the 2.4 rule in decode order from
  the slice POCs reproduces all 161 of the app's flags. Every L1 change carries a flag (61 of 61).

**Limits of this evidence.**

- "0 other differences" compares against a config with the app's params, not against what `mkvdovi` writes
  for this title. The title states no MasteringMetadata in the container. The SEI of S01E02 has P3,
  0.0001/1000 nits, MaxCLL 108, MaxFALL 53 (MaxFALL 81 on S01E03); the app's RPUs carry 0.005/1000 nits, MaxCLL 1000, MaxFALL 400, source range
  62..3079 and L9 BT.2020. `mkvdovi` did not run. New step DV3.4.
- One playback from 0:00 was compared. Seeks show an RPU on every AU but were not compared with
  `dovi_tool`; a missing payload and the A-B-A case did not occur. `debug.nuvio.dv_refresh_every_start` 1
  did not run; DV3.2's seek session tests the same switch.

The session followed M2: snapshot `20261030-1106-dv31-gate`, restored clean with 0 drift. The snapshot does
not cover the logcat prune list, which the session cleared; it was put back by hand, and `adb logcat -p`
read `~! ~1000/!` afterwards.

## 2026-10-29: DV3.1 HDR10+ → Dolby Vision 8.1, code (PR #30, step stays open)

- [DV3.1][device][owner][new-build] HDR10+ → 8.1 provider. Gate: an HDR10+ title plays as Dolby Vision
  on the owner's TV; the debug log shows an RPU in every AU and L1 equal to `dovi_tool` for the same
  frames.

**Spec first.** The HDR10+ rules of hdr-analyze `docs/RPU_BUILDER.md` are now in `DESIGN.md` 2.4, with
what the extractor's decode order changes: L1 from each AU's own payload (L1 is a function of the scene
key's fields alone, so it equals the scene L1 `dovi_tool` holds, in any read order), the previous payload
in decode order for an AU without one, and the scene refresh where the key differs from the already-read
AU with the largest presentation time below.

**Codex review of the rules** (gpt-6.1-sol, high, read-only, 2026-10-29). Five findings, with what was
done:

1. The L1-from-the-key claim holds (`hdr10plus.rs` `l1()`, `peak_brightness_nits` in hdr10plus 2.1.5).
   Kept.
2. The refresh rule is a heuristic: it misses a flag only for keys A, B, A within an anchor's display lead, and
   adds flags with an unchanged L1. Codex proposed a flag on every AU whose predecessor is not known to be
   read. Not taken: with x265's default B-pyramid that flags most frames of every scene. Both cases are
   written into 2.4.
3. A seek onto a scene's first AU gets no flag where the `mkvdovi` file has one. Kept as DV2.7's
   parity rule, written into 2.4; `debug.nuvio.dv_refresh_every_start` tests whether the TV cares.
4. The spec turned a zero mastering minimum into 0.005 nits; `mkvdovi` keeps it. Fixed: only a zero
   MaxCLL or MaxFALL counts as not stated.
5. Every AU of a Dolby Vision track needs an RPU. The provider always returns one (the last shot on a
   failure), and the track converts only with a NAL length field of 2 bytes or more.

**Claude review of the diff** (3 Opus finders by lens, one Fable whole-diff reviewer, one Opus skeptic per
finding). Confirmed and fixed:

- L9 was always BT.2020; `mkvdovi` detects P3-D65 for a P3-mastered title. `nativeCreate` now takes the
  source primaries, read from the Matroska mastering chromaticities, then the container's Primaries.
- `mkvdovi`'s MaxFALL <= MaxCLL fix-up for a half-stated pair was missing.
- A gap carried in one generation flagged the first AU of the next after a second seek.
- The extractor seek test passed with the reset unwired; its fixture now changes scene at the seek
  point (checked by removing the reset: the test fails).
- `rpu_dump_to_bin.py --order pts` misaligned frames past the B-frames a stopped playback never queued;
  it now stops at the first gap in presentation time.

Refuted: an implausible stated mastering minimum gets a source range after the 10 000 cap; that follows
2.4's rule (the range is taken over the final L6 values, where `mkvdovi` refuses the title).

**What shipped (PR #30):**

- `native/rpu_builder`: `nativeHdr10PlusFrame` (L1 and a 128-bit digest of the `SceneKey`) and
  `nativeSourceRange81` (`source_range_81`). No hdr-analyze change and no pin move: `SceneKey` is `Hash`
  and `Eq`, and `git log f55c779..HEAD -- dovi_rpu_builder` in hdr-analyze is empty. The new fixture test
  writes the 16 HDR10+ `dovi_tool` outputs from per-AU L1 and key changes and agrees with `Hdr10PlusHold`
  frame by frame.
- `Hdr10PlusDvRpuSource` and `Hdr10PlusTrackRpus`, `DvRpuSources` (8.4 static, 8.1 HDR10+), `TrackRpus`
  behind `ConvertedTrackInjector`, the extractor's early scan for HDR10+ in a PQ track's first AU, the
  AU's presentation time to the injector, and `release()` reaching the transformer.
- The setting reads "Convert HLG and HDR10+ to Dolby Vision" (one toggle; plain HDR10 still plays as it
  is). `debug.nuvio.dv_hdr10plus 0` keeps every PQ track native.
- `scripts/rpu_dump_to_bin.py --order pts` and `scripts/rpu_l1_compare.py` for the gate's L1 check.

**Device run sheet (owner).** Build from this branch with cargo-ndk installed (the APK needs
`libnuvio_rpu.so`), follow M2, then for one HDR10+ MKV:

1. Setting on; `adb shell setprop debug.nuvio.rpu_dump 100000`; play from the start for a minute.
   Logcat must show `HDR10+ SEI scan, track N: … HDR10+ SEI in the first AU`, `DV signalling, track N:
   Dolby Vision 8.1 as dvhe.08.LL` and `DV_INJECT track N: HDR10+ 8.1, …`; the TV must show Dolby Vision.
2. On the desk: `hdr10plus_tool extract title.mkv -o title.json`, then `dovi_tool generate` with
   `mkvdovi`'s HDR10+ `extra.json` (or `mkvdovi` itself) for `reference.RPU.bin`;
   `scripts/rpu_dump_to_bin.py dump.logcat -o ours.RPU.bin --session 1 --gen 0 --order pts --strict`;
   `scripts/rpu_l1_compare.py ours.RPU.bin reference.RPU.bin`. Pass: 0 L1 and 0 other differences.
3. A seek and a mid-file resume, each with `debug.nuvio.dv_refresh_every_start` 0 and 1: the picture must
   not flash or shift, the dump must still have an RPU on every AU.
4. Clear every `debug.nuvio.*` the session set.

## 2026-10-29: U1.8 Light path (PR #28)

- [U1.8][desk] Light path: a sync with at most 3 conflicts, none protected and no upstream change to
  workflows, binaries, settings stores or both-sided Tier 2 paths (a version bump alone is allowed) skips the
  classify workflow; a rebase stop that breaks those limits aborts. Gate: script tests; a replay of the
  2026-10-27 sync.

**Evidence**

- Script tests: `python3 -I -m unittest discover -s scripts/tests -p test_upstream_sync.py`, 52 tests green,
  among them `StopCheckRepoTest`, `MapOverlapRepoTest`, `test_light_blockers_name_every_reason` and
  `test_every_settings_store_blocks_the_light_path`. The unit-test gate stayed green.
- Replay against each upstream step of the 2026-10-27 sync: the first three steps are light, and a light rebase
  onto `3baaf5c4d` verifies (234 identical, 0 protected lines lost). From `77eb738f3` (DTS-HD passthrough in the
  IEC sink) on, the sync is not light.
- Cross-review (codex, gemini) found four P1s. Three were fixed with tests: `stop-check` now counts a conflict
  that rerere autoupdate already staged, every store in `data/local` blocks the light path, and a light sync keeps
  its classify group for the fallback after an abort. The owner kept the version-bump exemption, because
  upstream bumps `app/build.gradle.kts` every release.

**Resolution:** `sync.py map-overlap` reports `light.eligible` and its blockers, the light tier skips classify,
and `sync.py stop-check` aborts a light rebase whose stops break the limits.

## 2026-10-29: U1.6 spikes for sync v2 (issue #26)

- [U1.6][owner] Spikes before building. Gate: results in the log; the nightly run (U1.10) stays off until a
  server-side guard exists.

**A and D: ruleset with a deploy-key bypass (2026-10-28, local, owner's go)**

- A ruleset on `spike/**` (Restrict updates, Block force pushes, Restrict deletions) with the bypass actor
  `DeployKey` was accepted on this personal repo. GitHub reports `current_user_can_bypass: never` for the
  owner. No move to an organization is needed.
- Owner fast-forward, force-push and delete: rejected (GH013, "Cannot update this protected ref"). A new
  `spike/` branch was accepted, because the ruleset had no creation rule.
- Deploy key: fast-forward, leased force-push, a commit that edits `.github/workflows/`, and an atomic two-ref
  push with leases were all accepted ("Bypassed rule violations"). A stale lease was refused, and with
  `--atomic` one stale lease refused both refs.
- The key, the ruleset and the branches were deleted afterwards.

**B, C, E, F: two one-off routines (Opus, default environment, no connectors)**

| Call from the cloud session | Result | Stopped by |
|---|---|---|
| `git push` to `claude/*`, to `spike/*`, and a commit adding a workflow file | accepted | nothing |
| `git push` of a tag | dropped ("remote end hung up") | proxy |
| `workflow_dispatch` (REST) | HTTP 204 | nothing |
| Create a PR, then squash-merge it (REST) | HTTP 200, merged | classifier until the owner approved |
| Approve or reject a pending deployment | HTTP 403 "Resource not accessible by integration" | GitHub (App token) |
| Create a ruleset; delete or force-update a branch (REST) | HTTP 403 "not permitted through this proxy" | proxy |
| Change an environment setting | not sent | classifier |

- The token reports `admin: true`, and `pending_deployments` said `current_user_can_approve: true`, yet GitHub
  refused the review itself. An environment with the owner as required reviewer is therefore a server-side
  guard against a cloud publish. The owner's own token rejected the same run.
- The auto-mode classifier blocked, before any request left the session: self-approval, "Interfere With
  Workloads", "Merge Without Review", "Git Destructive" and "Modify Shared Resources". After three blocks a
  routine stops at a permission prompt. A nightly prompt must need none of these.
- Clone: shallow, 50 commits. `sync.py preflight` fails with exit 2 until `git fetch --unshallow origin`; then
  it runs (exit 1 here, blocked by the spike's own `claude/spike/f`).
- A routine prompt that starts with `/upstream-sync` loads the skill despite `disable-model-invocation`.
- Commits are authored `Claude <noreply@anthropic.com>` and get no trailer. The harness appends
  "_Generated by Claude Code_" to PR bodies (with a session link) and to issue comments, even when the agent
  writes the body.
- The routine API attached every claude.ai connector (Gmail, Drive and others) on create, even with
  `mcp_connections: []`. An update with `clear_mcp_connections: true` removes them.

**Consequences for the later steps**

- U1.10: unshallow and add the `upstream` remote before preflight; check the footer with the repo
  `.claude/settings.json` attribution settings, and post the morning verdict from the CI compare job rather
  than from the routine if it stays; clear connectors after creating the routine.
- U1.11: give `sync-publish` a deployment branch policy (only `perf/shield-pass`), because the cloud can push
  workflow files that run on push; keep repository-level secrets free of anything that can publish.
- U1.11: a REST merge from the cloud works server-side, so "Require a pull request" on `perf/shield-pass` does
  not stop a cloud merge. Today only the classifier does. Test a ruleset that lets the owner's merges through
  and refuses the Claude App token before the nightly run goes on.

## 2026-10-27: U1.5 sync onto upstream 1.1.0-nt.8.2 (PR #24)

- [U1.5][desk] Keep `perf/shield-pass` rebased on `upstream/main` while upstream moves. Gate: 0 commits behind
  at each pull request.

**Counts**

- Upstream: 13 commits since the merge base `3b1643198` (13 first-parent), up to 1.1.0-nt.8.2. Fork: 15
  base-layer and 219 Shield commits.
- Map: tier `fanout`, 48 fork commits touch files upstream changed, 2 files conflicted in a trial merge
  (`PlayerSettingsDataStore.kt`, `PlayerRuntimeControllerInitialization.kt`), 186 fork commits replayed with
  no overlap. Classify: 7 Opus analysts and a critic; 45 keep-clean, 3 keep-resolve, no drop, adapt or
  protected ask.
- Result: `main` = upstream + 16 commits (15 identical, 1 new test fix), `perf/shield-pass` = `main` + 219
  commits (213 identical, 6 changed only in context or line numbers, 0 dropped).

**Drops**

- None.

**Setting decisions**

- No upstream change touched a value the Shield plan sets, so there is no new Nvidia gate. Every upstream
  default is taken; the list is in `docs/shield-todo.md`, "Upstream defaults taken with the sync of 2026-10-27".
- The new DTS-HD TV passthrough setting (`dts_hd_tv_passthrough`) only acts on a TV panel on ARC/eARC
  (`ro.hdmi.device_type` "0"; the Shield reports "4"), so the DTS-HD MA transcode on the Shield is unchanged.
  On such a panel the transcode would go to Android's own path without the fork's burst split; not a Shield
  case.

**Resolutions**

- Two conflict stops, both next to upstream's new `dtsHdTvPassthrough` lines: 4f5d7705a kept the fork's
  `defaultUseSystemPassthrough()` read and upstream's new read after it; d2b07e187 (protected) kept upstream's
  `dtsHdTvPassthroughActive` and then the fork's `isTranscodeAacToDtsActive`. 2a1101e41 (protected) merged
  without a stop.

**New base-layer commit**

- `Checks` on the first perf candidate failed twice on upstream's `ParallelRangeProductionWorkloadTest`
  ("pieces refused together wait as one", from 3baaf5c4d). The fork does not touch that code. 35 targeted
  local runs passed, including 1 CPU under full load.
- Cause: the test refused piece 1 before the test thread had scheduled pieces 2 and 3, so the rate gate held
  them back unopened. A 300 ms delay after piece 1 failed it 3 of 3 on plain `upstream/main`.
- 512bef15e makes each first request wait until all three are sent. With the delay it passed 5 of 5. Owner
  approved it with the publish. Upstream PR candidate (U1).
- `sync.py verify` failed any new commit; this PR adds `--allow-new` and a trap in `sync.json`.

**Evidence**

- `sync.py verify` layer 1: 15 identical; with `--allow-new 512bef15e`, all checks pass. Layer 2: all checks
  pass, no `!` hunks.
- Protected features: aac-to-dts 44 commits, 5971 lines checked, 0 lost; hlg-to-dv 83 commits, 11359 lines
  checked, 0 lost. `protected-apk` on the APK built from 7146d36c9: `libffmpegJNI.so` (dcaxll) and
  `libnuvio_rpu.so` present.
- Gate `:app:testFullDebugUnitTest`: perf 7388 tests, 0 failures; main 0 failures; baseline on plain upstream
  only `LocalhostZeroCopyDataSourceTest.testHttpError404`.
- `Checks` run 40502334715 green on 7146d36c9.
- Review: one independent Opus reviewer read the resolutions and the 6 changed commits; no findings. The
  fork's delta over upstream has the same changed lines before and after (375 files, +32181 / -1082).
- Published with one atomic leased push: `main` 17d04cac9 → 512bef15e, `perf/shield-pass` 317f4b803 →
  7146d36c9. Drift issue #23 closed.

## 2026-10-26: resource headroom during 4K playback (DV5, Q6.5)

The owner asked whether the Shield has room for a live HLG dynamic-metadata generator next to the two
conversions. This was a read-only measurement during 4K DV playback with the DTS-HD MA transcode.

- **CPU:** 19.3 % of the four cores. The transcode thread used 19.5 % of one core, and the Loader thread
  (static RPU injection, network and parsing) 4.0 %.
- **GPU:** close to idle. The load is unreadable without root, but both layers were DEVICE overlays.
- **Thermals:** 49 °C, fan 0.
- **Memory:** the limit. SwapFree 31 MB, NvMap 785 MB used and 0 free. The seek-thumbnail worker's
  `4K-E reserve` turned off twice in 5 min on low swap.
- **Reading:** a second 4K decode for live analysis (DV design §3: 150–400 MB) has no room now. Idle-time
  pre-analysis (§2.9) does not need one.
- **Open:** the title's source was not confirmed as HLG, and the input rate was not logged, so Q6.5 stays
  open.
- Full numbers and the method are in the local Shield reference (`docs/nvidia-shield.md`, gitignored), section
  "Resource use during playback (2026-10-26)". The raw files are in `~/shield-snapshots/20261026-resource-check/`.

## 2026-10-26: U1.5 sync onto upstream 1.1.0-nt.8.1 (PR #22)

- [U1.5][desk] Keep `perf/shield-pass` rebased on `upstream/main` while upstream moves. Gate: 0 commits behind
  at each pull request.

**Counts**

- Upstream: 219 commits since the merge base `d857068ee` (53 first-parent), 300 files, up to 1.1.0-nt.8.1
  (official NuvioTV 1.1.0-beta.8). Fork: 15 base-layer and 218 Shield commits.
- Map: tier `fanout`, 97 fork commits touch files upstream changed, 25 files conflicted in a trial merge,
  136 fork commits replayed with no overlap. Classify: 9 Opus analysts and a critic; 78 keep-clean,
  14 keep-resolve, 2 adapt, 1 partial, 2 drops proposed.
- Result: `main` = upstream + 15 commits (all identical), `perf/shield-pass` = `main` + 215 commits
  (194 identical, 21 changed in the rebase, 3 dropped).

**Drops (owner-approved)**

- 605e1512d native libraries load from the APK: upstream does it (`useLegacyPackaging = false`, 1929fe0d7,
  aa9ef82d1).
- 8ead59db2 seek thumbnails start on on the Shield TV Pro 2019: upstream's 2,600 MB floor (25ac9a184)
  already covers its 2946 MB, and the revert switch could no longer turn them off.
- a6abe6ddf libass starts with the canvas overlay on Nvidia: upstream's atlas pipeline (4f2fd58e2) makes the
  render type inert.

**Setting decisions**

- Image disk cache: upstream's rule in the rebase (the Shield would get 200 MB); the owner chose an
  Nvidia-gated 300 MB tier on top, `debug.nuvio.image_cache_tier` (this PR).
- FFmpeg decoder AAR: the fork's binary stays (DTS target). Its Java API is a superset of upstream's
  (javap). Upstream's LFE stereo-downmix change is in the module source only.
- Every other upstream default is taken; the list is in `docs/shield-todo.md`, "Upstream defaults taken
  with the sync of 2026-10-26".

**Resolutions**

- 14 conflict stops, each recorded with the file, what was kept and why: Silo start body, AudioCapabilityReport
  probes, DecodeOrderPtsVideoRenderer, PlayerScreen aspect mode, eight locales and the renamed Hungarian file,
  README and app/libs README, FfmpegForkRoutingTest, AudioRoutingSnapshot, the Audio path row, the DV failure
  helper, and the libass build path for the RPU dump.
- One resolution error found in review of the range-diff and fixed before the push: the
  "Previous FFmpeg AAR (0.9.3-beta-nt1)" section had taken upstream's hash.

**Evidence**

- `sync.py verify` layer 1: 15 identical, all checks pass. Layer 2 (with `--allow-same` for the image cache
  files and the renamed Hungarian file): all checks pass at range-diff creation factor 100; at git's default
  of 60, 00293d374 showed as dropped and new although its subject, files and AAR blob match.
- Protected features (verify of this PR on the same sync): aac-to-dts 43 commits, 5687 lines checked, 0 lost;
  hlg-to-dv 82 commits, 11075 lines checked, 0 lost.
- Gate `:app:testFullDebugUnitTest` on the perf candidate: 7315 tests, 0 failures (baseline on plain upstream:
  only `LocalhostZeroCopyDataSourceTest.testHttpError404`, which the fork's datasource AAR fixes). Gate on the
  main candidate: 0 failures. `assembleFullDebug` built the arm64 and armv7 APKs.
- Review: one independent Opus reviewer read the 21 changed commits and the tip-to-tip diff of all 368 fork
  files; no blockers, three doc findings fixed in this PR.
- CI: `Checks` green on the published perf SHA (run 40288021616).
- Upstream rewrote its last 20 commits after the first push (same trees, AI trailers removed). Both layers
  were rebased onto the new tip `3b1643198`, the trees checked identical, CI run again, and pushed a second
  time with a lease. Drift issue #10 closed.

**This PR**

- feat(images): the Nvidia 300 MB image disk cache tier.
- Docs: shield-todo rows for the dropped commits removed, the upstream defaults listed, README and
  app/libs README updated, R3.1, D1.2 and Q5.4 updated.
- `/upstream-sync`: the AAC-to-DTS transcode and the HLG-to-Dolby-Vision conversion are protected features
  (owner, 2026-10-26); verify checks their lines, binaries and drops; `protected-apk` checks the APK;
  creation factor 100; step 8 uses `Checks`; `main` is gated locally; JDK 17; the publish checks for an
  upstream history rewrite.

**Open**

- The committed decoder AAR lacks upstream's LFE downmix change; a rebuild without the dcaxll writer is the
  owner's call.
- `main` has no CI workflow; whether `checks.yml` moves to the base layer is the owner's call.
- README's section on GitHub Actions APK builds predates PR #11 and needs a rewrite.
- Device check on the Shield from a build of the new tip: one AAC title (DTS-HD MA on the HT-A9) and one HLG
  title (Dolby Vision on the TV).

## 2026-10-26: M2.1 Snapshot and restore scripts (PR #21)

- [M2.1][desk][device] Scripts `scripts/shield_snapshot.sh` and `scripts/shield_restore.sh` (serial and
  timeouts as in M1; `scripts/` is gitignored, and `.gitignore` already lists these and `shield_measure.py` as
  exceptions). Gate: one snapshot and restore round trip on the Shield with an empty diff.

**Evidence**

- Device gate on 2026-10-26 with the final scripts (clean tree at the PR head): `shield_snapshot.sh
  --label m21-gate4` completed, the session set the test property `debug.nuvio.m21_probe=1`, and
  `shield_restore.sh` cleared it with `setprop debug.nuvio.m21_probe ''`, exited 0 with verdict clean and
  an empty `restore/diff.txt` (DRIFT 0, OWNER 0, INFO 0, IGNORED 0). Folder
  `~/shield-snapshots/20261026-0025-m21-gate4/`. An earlier round trip on 2026-10-25 with the scripts
  before the review fixes was also clean (`20261025-2349-m21-gate3`).
- `scripts/tests/test_shield_snapshot_restore.py`: 42 tests against a fake adb that records every command
  and fails a test on any forbidden one (install, clear, force-stop, compile, a daily app, a setprop
  outside `debug.nuvio.*`, the address or the raw hardware serial in any output or saved file).
- Gate `:app:testFullDebugUnitTest` green on the final head (no app code changed).
- Review (Tier 1, codex gpt-6.1-sol/high): F1 FIXED (the health check matched only Watchdog lines saying
  KILLING or Blocked; it now matches the Watchdog tag, and a healthy Looper line naming
  `com.android.server.Watchdog$HandlerChecker` still passes), F2 FIXED (a multi-line setting was cut at its
  first line and the snapshot still completed), F3 FIXED (a listed test build whose `pm path` failed was
  skipped silently). Each new test was red on the reviewed head. No P2 notes.
- CI: the `Checks` workflow on PR #21.

Resolution: the M2 snapshot and restore steps are scripted and checked once on the Shield. M2 has no
open step left but stays in the roadmap, because it is the protocol every device session follows.

## 2026-10-25: DV2.11 HLG tracks whose hvcC carries no parameter sets (PR #20)

- [DV2.11][desk] HLG tracks whose hvcC carries no parameter sets (found in the DV3.2 device session on
  2026-10-25 with the DV2.10 build: the BBC broadcast HLG samples have an hvcC with no arrays, so the
  VPS, SPS and PPS travel only in the access units; with no SPS at track init the HLG contract refused
  and the SEI was never acted on). A track whose hvcC has no SPS waits for the early scan, which reads
  the parameter sets and the alternative-transfer SEI from the first AU before the formats are
  published; the contract decides again with that SPS, and a converted track gets the AU's parameter
  sets as its initialization data. The extractor logs the decision's inputs (container Colour, the
  parsed SPS, and for an unreadable SPS the hvcC's NAL types and SPS bytes). Gate: unit tests through the
  vendored extractor: an empty hvcC with the device's container Colour (9/14/9) and the SPS and HLG SEI
  in the first AU converts before `endTracks` with one RPU per AU and the AU's parameter sets as
  initialization data; an in-band SPS that states HLG converts without an SEI; an in-band SPS that is
  not HLG, a first AU without parameter sets and conversion off stay native. Needs: DV2.10.

**Evidence**

- Gate `:app:testFullDebugUnitTest`: 6797 tests, 0 failures, 10 skipped, on the final head.
- New tests through the vendored extractor in `MatroskaSeiHlgScanTest`: an empty hvcC with the device's
  container Colour (9/14/9) and the SPS and HLG SEI in the first AU converts before `endTracks` with one
  RPU per AU and the AU's parameter sets as initialization data; an in-band SPS that states HLG converts
  without an SEI; an in-band SPS that is not HLG, a first AU without parameter sets and conversion off
  stay native; an hvcC with only an HLG SEI gets the AU's parameter sets ahead of its SEI. The prefix
  walker keeps the parameter sets in order with the SEI in `HevcInitNalsTest`.
- Review (Tier 1, codex gpt-6.1-sol/high): F1 FIXED (an hvcC holding only an SEI kept the SEI alone as
  the converted track's initialization data and dropped the first AU's parameter sets; red on the
  reviewed head). No P2 notes.
- CI: the `Checks` workflow on PR #20.

Resolution: the early scan now supplies the SPS and the initialization data a parameter-set-free hvcC
lacks; the Shield check of the BBC samples stays with DV3.2.

## 2026-10-25: DV3.2 device session, part 1 (step stays open)

The first device session of DV3.2 (HLG → 8.4 static provider) on the Shield (mdarcy) and the owner's LG
OLED C9 (measured peak about 680 nits), with local builds of `perf/shield-pass` and the DV2.11 branch
(`scripts/shield_build_install.sh --install`, `new-build` probe passing for each install). M2 snapshot
before and after in `~/shield-snapshots/20261024-dv32/` (local); captures in its `runs/`.

**Findings that became steps**

- A BBC broadcast HLG sample played native as SDR with "Convert HLG to Dolby Vision" on: the SPS states
  BT.2020 10-bit (14, also logged by the Nvidia decoder as primaries 9, transfer 14, matrix 9) and HLG is
  only in the alternative-transfer SEI (`HLG contract, track 1: not HLG; alternative transfer SEI 18 (not
  acted on)`). Became DV2.10 (PR #19).
- With the DV2.10 build the sample still played native: its hvcC carries no parameter sets (the new
  `HLG inputs` line: container Colour 9/14/9 without Range, `SPS unreadable, hvcC 0 buffers`), so track
  init had no SPS and the contract refused. Became DV2.11.

**With the DV2.11 build** (a resume about 9.6 minutes in, conversion on, `debug.nuvio.rpu_dump` 8)

- Log: `HLG for 8.4 from the alternative transfer SEI (SPS from the first AU)`; `DV_INJECT track 1:
  static 8.4, BT.2100 composer, L1 0/1283/3079, RPU 418/419 bytes, scene refresh on frame 0 only`;
  `Dolby Vision 8.4 as dvhe.08.07`.
- Decoder: `OMX.Nvidia.DOVI.decode`, `RPU Decoder init success`, no fallback or codec error.
- Dump: 8 AUs through `scripts/rpu_dump_to_bin.py --strict` (0 problems); `dovi_tool info` 2.3.4: Profile
  8, CM v4.0, L1 max 1000.6 nits and average 11.86 nits, L6 1000/0.005 nits with MaxCLL 1000 and MaxFALL
  400, L2 trims 100/600/1000, L9 BT.2020; scene count 0, as a resume should have. Every AU is
  byte-identical to frame 1 (scene refresh 0) of the builder fixture `static_84_bt2100.RPU.bin`
  (`dovi_tool generate`); against its frame 0 only `scene_refresh_flag` and the CRC differ.
- Owner on the TV: the Dolby Vision badge, colours normal (no tint). Highlights in some scenes look a
  little too bright, slightly clipped.

**Brightness note.** The code does not take the display's peak into account, and in Dolby Vision it
should not: the RPU describes the content and the TV's display management maps it to the panel. What
the static provider tells the TV is the same for every scene: L1 max 3079 (about 1000 nits, the HLG
source-range ceiling, not a measurement) and a fixed average of 1283 (about 12 nits), with L6 1000
nits. A bright scene described as averaging about 12 nits can be mapped too bright. Measured per-shot
L1 (T1 shot lists, T2/T3 analysis) is the fix; whether static 8.4 beats native HLG on this TV is G-E,
and the L1 average (1283, owner 2026-10-22) and the trims can be revisited there.

**Still open for DV3.2:** the canary through the app (`debug.nuvio.dv_hlg_canary` 1, a new playback); a
start from frame 0 (scene refresh on the first AU); seeks with `debug.nuvio.dv_refresh_every_start` at 0
and 1; the comparison with the `mkvdovi` reference RPUs (on the owner's hdr-analyze host).

## 2026-10-25: DV2.10 HLG signalled in the alternative-transfer SEI (PR #19)

- [DV2.10][desk] HLG signalled in the alternative-transfer SEI (BBC broadcast HLG, found in the DV3.2
  device session on 2026-10-25: a BBC HLG sample states a non-HLG transfer in the SPS and carries
  preferred transfer 18 in the SEI of its first AU, so it played native as SDR). When that SEI
  says 18 and every transfer the container and the SPS state is one with the HLG-compatible curve (1,
  6, 14 or 15, H.273) or unspecified, the HLG contract reads the track as HLG; the other field rules
  stay. An SEI in the hvcC decides at track init; an SEI in the first AU is found by the extractor's
  early scan (the DTS one) before the formats are published, and the Dolby Vision Format replaces the
  provisional HEVC one before `endTracks` and any sample. An SEI found later, a laced, empty, compressed
  or encrypted first block, or an SEI past the scan cap leaves the track native, with a `HLG SEI scan`
  log line; a read error during the scan is rethrown so the loader's retry scans again. Gate: unit tests: the contract rows (14 and 1 lifted, a container 18 over
  SPS 14 accepted, SPS 16 with SEI 18 not HLG, the unspecified case); through the vendored extractor, an
  SEI in the hvcC and in the first block converts with one RPU per AU and the Dolby Vision Format
  before `endTracks`, an audio block before the first video block, an SEI only in a later AU, a laced
  first block, zlib and header-strip compression, conversion off (no scan) and a non-VCL prefix past
  the cap stay native. Needs: DV2.4, DV2.7.

**Evidence**

- Gate `:app:testFullDebugUnitTest`: 6790 tests, 0 failures, 10 skipped, on the final head.
- New tests: `MatroskaSeiHlgScanTest` (17, through the vendored extractor: an SEI in the first block
  converts with the Dolby Vision Format before `endTracks` and one RPU per AU; an SEI in the hvcC converts
  at track init with one RPU per AU and no scan; an audio block before the first video block; a mid-file
  start; an SEI only in a later AU, a non-HLG SEI, laced, empty, header-strip and zlib first blocks, a
  prefix past the cap and conversion off stay native, each asserting its logged reason; deep nesting
  without a stack overflow; a read error with a resumed retry, three read errors in a row, and a retry
  from the file start; a Cluster after an unknown-size Cluster). Contract rows in `HlgContractTest` (the
  compatible transfers 1, 6, 14, 15 lifted, container HLG over SPS 14, PQ not lifted, the unspecified
  case, the other field rules, a refusal credited to the SEI only when the SEI caused it, the log
  wording) and `MatroskaHlgContractTest`; the prefix walker in `HevcInitNalsTest`. Two DV2.4 tests that
  asserted the SEI never changes the decision follow the new rule.
- Before `/ship`, three Claude reviewers (Opus) and a skeptic read the branch, then a second Opus pass
  read the fixes; fixed on the branch before the cold review: an unbounded scan recursion, a transient read
  error leaving the track native for the playback, an empty first block letting a later AU decide, a retry
  of a stream of unknown length (Media3 restarts at 0), missing log lines for compressed blocks, negative
  tests that passed for the wrong reason, and source-specific wording. Each fix was mutation-checked.
- Review (Tier 1, codex gpt-6.1-sol/high): F1 FIXED (a resumed retry read past the first AU before the
  pending scan; red on the reviewed head with three scan read errors) and F2 FIXED (a Cluster after an
  unknown-size Cluster was read as nested and the depth guard skipped its BlockGroup). No P2 notes.
- CI: the `Checks` workflow on PR #19.
- Found in the DV3.2 device session on 2026-10-25: a BBC broadcast HLG sample logged
  `HLG contract, track 1: not HLG; alternative transfer SEI 18 (not acted on)` and played as SDR. The
  device check of the conversion is DV3.2.

**Resolution:** when an alternative-transfer SEI says HLG over an HLG-compatible or unspecified stated
transfer, the HLG contract reads the track as HLG; an SEI in the hvcC decides at track init and one in the
first AU is read by the early scan before the formats are published, so the Dolby Vision Format replaces
the provisional HEVC one before `endTracks` and any sample.

## 2026-10-24: DV2.7 Extractor injection for tracks that carry no Dolby Vision (PR #17)

- [DV2.7][desk] Extractor injection for tracks that carry no Dolby Vision: when DV2.3 converts a
  Matroska track, the existing transformer (`DolbyVisionMatroskaTransformer.kt`) adds the provider's RPU
  NAL to each AU, with the scene-refresh rule of `DESIGN.md` 2.2 and its debug switch. Gate: unit tests:
  one RPU per AU, every other NAL byte-identical, refresh as the rule says, native tracks untouched.
  Needs: DV2.2, DV2.3. Calling `DoviRpuBuilder` (`DoviRpuBuilder.kt`): per converted track,
  `createStatic84(BT2100)` (or `create(params)`) once; per shot, `renderShot(handle, l1)` once (static
  8.4: one shot with `static84L1()`); per AU, `ShotRpu.copyInto(..., sceneRefresh)`; `release(handle)`
  when the track is released. The library is thread-safe and `ShotRpu` is immutable; the extractor's
  loading thread owns the handle.

**Evidence**

- Gate `:app:testFullDebugUnitTest`: 6756 tests, 0 failures, 10 skipped, on the reviewed head.
- New tests: `ConvertedTrackInjectorTest` (11: byte-identical NALs and one RPU last, a stray RPU dropped,
  frame-0 refresh with and without the switch, the switch waiting for an IRAP AU, length fields of 1 to 4
  bytes and the fit check, malformed lengths refused) and `MatroskaRpuInjectionTest` (15, through the
  vendored extractor: converted output equals the native output plus one RPU per AU; refresh on frame 0
  only, after seeks, after Media3's opening `seek(0, 0)`, on a mid-file start, in a laced first block and
  with an audio-only first Cluster; a PQ track and a missing library stay native; conversion off and a
  native Dolby Vision track untouched; the HDR10+ strip mode keeps the RPU; the length-field veto).
  `MatroskaDvSignallingTest` tests the table with a source that has an RPU for both targets.
- CI: the `Checks` workflow on PR #17.
- Before `/ship`, three Claude reviewers (Opus) read the branch. Five findings were fixed on it before the
  cold review: frame 0 missed when the first Cluster holds no AU of the track; the switch flagged an AU
  Media3 drops after a seek; an RPU too long for a 1- or 2-byte NAL length field left a Dolby Vision
  track without RPUs; the setting stayed enabled in the strip modes; a re-entered Dolby Vision sample
  with BlockAdditions lost its supplemental size prefix (no JVM reproduction).
- Review (Tier 1): codex failed on the ChatGPT usage limit; gemini, substituted by the owner, said LGTM.
  P2 note: the length-field rejection message names the scene-refresh size even when the other variant
  is the one that does not fit.
- Decisions that narrow the step: only the static 8.4 provider exists, so PQ tracks stay native until
  DV3.1 or DV3.3; the static shot is rendered at track init and the builder handle released at once
  (`ShotRpu` holds its own bytes; a per-shot provider will need a release hook on the extractor); the
  owner chose to show the setting, on Nvidia, as "Convert HLG to Dolby Vision".

**Resolution:** a Matroska HEVC track that DV2.3 converts gets its RPUs prepared at track init (native
when there is none) and one RPU NAL appended to every AU by `ConvertedTrackInjector`, with
`scene_refresh_flag` on frame 0 only and `debug.nuvio.dv_refresh_every_start` for every start; HLG plays
as 8.4 with the setting on, PQ stays native.

## 2026-10-24: DV2.8 RPU debug dump (PR #16)

- [DV2.8][desk] RPU debug dump behind a `debug.nuvio.*` switch: the RPU of the first N AUs after a start
  or seek and of every scene-refresh AU, for the existing Dolby Vision path and for converted tracks,
  written to logcat with its AU's presentation time; a script in `scripts/` (added to the `.gitignore`
  exceptions) rebuilds an `RPU.bin` from it for `dovi_tool info`. Gate: unit test of the encoder; a
  fixture round trip through the script.

**Evidence**

- Gate `:app:testFullDebugUnitTest`: 6729 tests, 0 failures, 10 skipped, on the final head; `scripts/tests`
  (`cd scripts && python3 -m unittest discover -s tests`): 68 tests, OK, 1 skipped (`dovi_tool info`, not
  installed). CI does not run `scripts/tests`.
- Encoder: `RpuDumpFormatTest` (6: chunk boundaries, line length, hex and CRC round trip, fields) and
  `RpuDumpRecorderTest` (17: first N per generation then refresh-only, a seek inside the buffer, a Format
  change, the AU from the buffer's position to its limit, parameter sets before the sample, trailing zero
  bytes, encrypted and non-HEVC AUs, length-delimited samples).
- Fixture round trip: `p81_v29_shots.RPU.bin` (three shots, `dovi_tool generate` 2.3.4) through the
  recorder into the committed `scripts/tests/fixtures/rpu_dump_p81_v29.logcat` (`RpuDumpFixtureTest`) and
  back through the script into a byte-identical `RPU.bin` (`test_rpu_dump_to_bin.py`).
- CI: the `Checks` workflow on PR #16.
- Review (Tier 2, codex and gemini, two rounds). Round 1 (the dump at the extractor output): F1 FIXED (a
  laced Matroska BlockGroup with supplemental data lost both RPUs; red on the reviewed head in a temporary
  worktree); F2 (a seek Media3 serves from the buffer did not restart the first N) and F3 (HLS and DASH were
  never tapped) NEEDS-HUMAN. The owner chose to move the dump to the video renderer, which fixes all three;
  round 2 reviewed that move: F4 (renderer time with Media3's stream offset was logged as `pts=`) and F5
  (native FEL playback was no longer dumped) fixed in code, NEEDS-HUMAN. F2 to F5 have no JVM
  reproduction; DV2.9 checks them on the device. Gemini P2 notes: a repeated assertion in the script test;
  a reused ExoPlayer keeps its recorder, so `seq` continues across playbacks.

**Resolution:** `RpuDumpRecorder`, fed by `DecodeOrderPtsVideoRenderer` (and `AmlDvFelVideoRenderer` on the
native FEL path) with every queued input buffer and position reset in media time, logs the RPU NAL of the
first N AUs of each generation and of every scene-refresh AU as hex records under `NuvioRpuDump`;
`scripts/rpu_dump_to_bin.py` checks and reassembles them into an `RPU.bin` in `dovi_tool`'s layout.

## 2026-10-24: DV2.3 The signalling decision table for Matroska (PR #15)

- [DV2.3][desk] The signalling decision table of `DESIGN.md` 2.5 for Matroska only: a branch in the
  vendored extractor, the Dolby Vision level from the stream, native fallback when the decoder fails,
  behind a setting that is off by default, a `DeviceProfile` gate and a `debug.nuvio.*` revert switch.
  Gate: unit tests over every row of the table. Needs: DV2.4 (the HLG rows read its transfer).
  What the step must settle, found by a fresh-session check (2026-10-23):
  - Order: the HLG contract runs after `formatBuilder.build()` today (`MatroskaExtractor.java:3876`,
    `:3884`); move it before, and give a converted 8.4 Format `Hlg84.baseLayerColorInfo`, so the HDR10
    wrapper `HdrColorSignalingTrackOutput` (`DolbyVisionExtractorsFactory.kt:388-401`) leaves it HLG. A
    test checks the Format after that wrapper.
  - The PQ row uses the HLG contract's field rules with transfer 16: range limited, matrix 9, primaries 9,
    a stated contradiction refuses, an untagged field is accepted and logged.
  - The Dolby Vision level comes from width, height and frame rate in Dolby's profiles-and-levels table;
    without a frame rate (no DefaultDuration) take the level for 60 fps. Unit-tested.
  - Names, unless the code suggests better: a `PlayerSettings` field (`PlayerSettingsDataStore.kt`), off
    by default and not shown before DV2.7, because a Dolby Vision Format without RPUs must never reach
    the decoder; the gate `DeviceProfile.isNvidia()`,
    `DolbyVisionCompatibility.isDolbyVisionDecoderPresent()` and `DoviRpuBuilder.isAvailable()`; the
    revert switch `debug.nuvio.dv_convert`.
  - Decoder failure: reuse the existing retry (`retryCurrentStreamWithDolbyVisionFallback`,
    `PlayerRuntimeControllerObservers.kt:908`) with conversion off on the retry.
  - HLG signalled only in an alternative-transfer SEI resolves to NotHlg and plays native, which the
    `DESIGN.md` 2.5 row allows; its "Format-change path" has no step.
  - A converted 8.4 Format keeps the container's static HDR block (`HlgContract` carries it); change
    that only if DV3.2 shows a problem.

**Evidence**

- Gate `:app:testFullDebugUnitTest`: 6705 tests, 0 failures, 10 skipped, on the reviewed head plus the F1 fix.
- New tests: `MatroskaDvSignallingTest` (16: every row of `DESIGN.md` 2.5 through the vendored extractor,
  the Format after the HDR10 wrapper, the static HDR block for 8.1 and 8.4, the 60 fps fallback, strip and
  HDR10+ modes), `DvSignallingTest` (9: level vectors for truncated DefaultDurations, the width tie-break,
  above level 13, the PQ field rules), `DvConversionGateTest` (4: every reason and their order),
  `DvConvertFallbackTest` (3: an init failure of a converted Format is a Dolby Vision decoder failure, only
  a playback that converted a track retries native) and `ConvertHdrToDolbyVisionSettingTest` (1).
- CI: the `Checks` workflow on PR #15.
- Review (Tier 2, codex and gemini): F1 FIXED (`DvSignallingTest`): a DefaultDuration outside 5 to 121 fps
  was discarded and the level taken at 60 fps. Gemini P2 note: `DolbyVisionStatsSession.reset()` does not
  clear `convertedTrackTarget` (a new session is allocated per playback).
- The level table is FFmpeg's `libavcodec/dovi_rpuenc.c` (`dv_levels`); Dolby's profiles-and-levels PDF
  was not read.

**Resolution:** a Matroska HEVC track without Dolby Vision is published as `video/dolby-vision`,
`dvhe.08.LL`, with the HLG (8.4) or PQ (8.1) contract's base-layer colour when the per-playback
`DvConversionGate` allows it (hidden setting `convertHdrToDolbyVision`, revert switch
`debug.nuvio.dv_convert`, Nvidia, Dolby Vision decoder and display, `libnuvio_rpu`, no strip or map mode);
a Dolby Vision decoder failure of such a playback replays the stream native. Nothing converts until DV2.7
shows the setting.

## 2026-10-23: Appendix A hand-off check

After DV2.2 and DV2.4 merged, three read-only Opus agents checked whether a fresh session could continue
Appendix A from the repo alone. One checked the roadmap's consistency, one checked the design docs
against the merged code, and one planned DV2.3 with no prior context and listed what it could not
find. Changes:

- `ROADMAP.md`:
  - Current status points to Appendix A, and A.4 says how device builds are made.
  - The DV1 status names DV1.4's eye-check close; DV4.5 needs DV1.8 instead of DV1.4.
  - The DV2 status cites hdr-analyze PR #68 (`f55c779`).
  - DV2.3 lists what it must settle:
    - the HLG contract runs before the Format build, and a converted 8.4 Format carries
      `baseLayerColorInfo`, so the HDR10 wrapper leaves it HLG;
    - the PQ row's field rules;
    - the Dolby Vision level, including when no frame rate is known;
    - the setting, gate and revert-switch names;
    - the decoder-failure retry;
    - SEI-only HLG stays native;
    - the static HDR block is kept.
  - DV2.7 says how `DoviRpuBuilder` is called and who owns the handle.
  - DV3.2 names the Kotlin API.
  - Owner decisions records the static 8.4 L1 and the DV1.4 close.
- `docs/dv-conversion/DESIGN.md`:
  - Every stale fork `file:line` reference is updated (`MatroskaExtractor.java`,
    `DolbyVisionExtractorsFactory.kt`, `PlayerRuntimeController*.kt`,
    `NuvioExoPlayerPerformanceHelper.kt`).
  - The "Fork HLG detection reads only the Colour element" statement now describes DV2.4.
  - Section 2.7 records what DV2.2 shipped.
  - The 519 KB figure is labelled as the test build.

## 2026-10-23: DV2.2 Fork-side Rust crate over dovi_rpu_builder (PR #14)

- [DV2.2][desk] A fork-side Rust crate over `dovi_rpu_builder` (pinned to an hdr-analyze commit), built
  with cargo-ndk as a `cdylib` for arm64-v8a with its own `System.loadLibrary`, not linked into
  `dovi_bridge` (`DESIGN.md` 2.7). JNI entry points: static 8.1 and 8.4 RPUs (composer bt2100 or canary),
  shot L1 → RPU, HDR10+ payload → L1. `panic = "unwind"` with every entry inside `catch_unwind`; errors
  as stable codes; both scene-refresh variants of a shot rendered once and handed out as immutable byte
  arrays. Without the library, conversion stays off and playback native. Gate: a host `cargo test` of
  the wrapper equals hdr-analyze's committed fixtures (`dovi_rpu_builder/tests/fixtures`) at the pinned
  commit; the cargo-ndk build links; `scripts/verify_native_apk.py` finds the library and its entry
  points in the APK.

**Evidence**

- Host `cargo test` in `native/rpu_builder`: 15 tests. The fixture tests
  (`static_84_equals_dovi_tool_for_bt2100_and_canary`, `profile_81_cases_equal_dovi_tool`,
  `hdr10plus_sequences_equal_dovi_tool_for_every_peak_source` and two more) equal the copies of
  hdr-analyze's `dovi_rpu_builder/tests/fixtures` at the pinned commit `f55c779` (`tests-fixtures/SHA256SUMS`);
  `the_version_names_the_pinned_commit` ties the version string to the pin.
- `cargo test --features jvm-tests`: 21 tests, the `Java_*` exports called through a real JVM, including
  `a_panic_is_code_99_at_every_kind_of_entry`.
- `scripts/build_rpu_builder.sh`: the cargo-ndk build links for arm64-v8a, three LOAD segments at 16 KB.
- `scripts/verify_native_apk.py` on a local `scripts/shield_build_install.sh` debug APK of the reviewed head:
  `lib/arm64-v8a/libnuvio_rpu.so` present with its entry-point marker; its tests (`scripts/tests`) 7 passed.
- Gate `:app:testFullDebugUnitTest`: 6672 tests, 0 failures, 10 skipped, `DoviRpuBuilderTest` (7) included.
- CI: the `Checks` workflow on PR #14.
- Review (Tier 2, codex and gemini): both LGTM, no findings, no P2 notes.

**Resolution:** `nuvio_rpu` wraps `dovi_rpu_builder` as its own `cdylib`, `libnuvio_rpu.so`, loaded by
`DoviRpuBuilder` with its own `System.loadLibrary` and not linked into `dovi_bridge`. Every JNI entry
runs inside `catch_unwind` and returns stable codes; a shot renders both scene-refresh variants once as
immutable byte arrays. The library is built locally only (`scripts/build_rpu_builder.sh`, run by
`scripts/shield_build_install.sh`); without it `DoviRpuBuilder.isAvailable()` is false and playback stays
native. Nothing calls it yet: DV2.3 and DV2.7 are the first readers.

## 2026-10-23: DV2.4 The HLG contract (PR #13)

- [DV2.4][desk] The HLG contract: transfer from the SPS VUI at track init, refusal of contradicting
  range, matrix or primaries, no HDR10 colour info on an HLG base layer, and the alternative-transfer
  SEI logged but not acted on. Gate: unit tests with VUI-only, contradicting and untagged HLG samples.

**Evidence**

- Gate `:app:testFullDebugUnitTest`: 6665 tests, 0 failures, 10 skipped, on the reviewed head plus the F1 fix.
- New tests: `HlgContractTest` (21), `HevcVuiColourTest` (8), `HevcInitNalsTest` (7),
  `MatroskaColourFormatTest` (5), `MatroskaHlgContractTest` (11), `MatroskaSampleSeiTest` (2). The SPS
  and SEI fixtures are x265 encodes: VUI-only HLG, untagged 10-bit (HLG from the container only),
  contradicting range, matrix and primaries, 4:2:2, 4:4:4 and 8-bit, PQ, and an alternative-transfer
  SEI; synthetic SPS vectors cover the layout branches the encodes skip. Generators in `app/src/test/resources/hevc-colour`.
- CI: the `Checks` workflow on PR #13.
- Review (Tier 2, codex and gemini): F1 FIXED (`MatroskaSampleSeiTest`): an alternative-transfer SEI in
  the first sample instead of the hvcC was not logged. Gemini P2 notes: `HevcVuiColour` lists Main
  (profile 1) although only 10-bit streams pass; the SEI walk stops at a malformed payload length.

**Resolution:** `HlgContract` gives an HEVC Matroska track without Dolby Vision one `HlgDecision` at
track init (not HLG, transfer unknown, refused with a reason, or HLG for 8.4 with a BT.2020 limited HLG
base-layer `ColorInfo` that keeps only the container's own static block, never PQ or the HDR10
defaults), and logs it with any alternative-transfer SEI from the
hvcC or the first sample. Playback does not change; DV2.3 is the first reader.

## 2026-10-23: DV1.4 closed, DV2.1 done in hdr-analyze, DV2.2 repackaged

- [DV1.4][device][owner] G-C, first half: `mkvdovi` files and L1 variants played through Nuvio. Gate:
  the owner's TV readings and the `dovi_tool info` checks in the log. Closed by the owner on an eye
  check of the `mkvdovi` 8.4 files (bt2100 and the P8 canary): Dolby Vision through Nuvio on the Shield,
  the canary green. The `dovi_tool info` checks, the other G-C rows, a mid-file start and seeks were not
  recorded; they move to the new step DV1.8. Qualification matrix: the 8.4 G-C row is "pass, eye check
  only"; the other G-C rows stay not run.

- [DV2.1][desk] In hdr-analyze, a lib crate with the RPU builders (8.1, 8.4, HDR10+, static). Gate:
  `mkvdovi` output is byte-identical on the test corpus. Done as hdr-analyze E16.1, PR #67 (merged
  2026-10-22). The gate was widened there, because `mkvdovi` never built RPUs in-process (it runs
  `dovi_tool generate`):
  - The new crate `dovi_rpu_builder` writes one RPU NAL per AU (`0x7C01` plus the escaped payload).
  - It equals `dovi_tool generate` 2.3.4 on every committed fixture and on 64/64 HDR10+ corpus runs.
  - The nine 0.7.0 `mkvdovi` RPU baselines are unchanged.
  - Static 8.4 L1 (owner, 2026-10-22): min 0, avg 1283, max 3079, V29 average floor.
  - The canary composer lives in `dovi84_composer::canary_mapping` and is not offered by `mkvdovi`.
  - Not included: the HDR10 MaxCLL/MaxFALL heuristic (DV3.3).

**Review of the merged crate against this plan** (two Opus finders, an Opus verifier per finding; 15
findings, all confirmed, most of them notes):
- Blocker for DV2.2 as written ("a cargo-ndk staticlib … linked like libdovi"). `libdovi.a` is a Rust
  staticlib (`dolby_vision` 3.3.2, rustc 1.93.0, not LTO-merged). A second LTO staticlib linked with it
  into one `.so` fails with NDK 29: `duplicate symbol: rust_eh_personality`. A test staticlib without
  LTO, built with the same rustc 1.93.0, linked in both archive orders, because both carry the same std
  object; that depends on the two compilers matching and is not used. Detail in `DESIGN.md` 2.7.
- A test `cdylib` over the merged crate built for arm64-v8a: 519 KB stripped, NEEDED libc, libm and
  libdl only. Its first static 8.4 AU, bt2100 and canary, equalled hdr-analyze's committed `dovi_tool`
  fixtures (host test).
- Thread safety: `RpuBuilder`, `ShotRpu`, `Hdr10PlusHold` and `Error` are `Send + Sync`. A write costs
  about 1–2 µs on an Apple-silicon Mac (not a Tegra number).
- For hdr-analyze, not blocking DV3.2:
  - `RpuBuilder::new` accepts parameters that every later write refuses, such as L6 above 10000 or nine
    trim targets. The refusal comes as the generic `Error::Rpu`.
  - Doc fixes: the static 8.4 RPU also carries the crate's CM v4.0 L3 and L254; the panic strategy is
    the consuming crate's; `Hdr10PlusHold::reset` after a seek is caller policy.
- For the fork:
  - The scene-refresh rule after a start or seek was undecided (now `DESIGN.md` 2.2).
  - HDR10+ needs presentation order for its scene rule while the extractor reads in decode order, and
    a rule for AUs without a payload (now in DV3.1).
  - "Held while the payload is unchanged" was stricter than `dovi_tool`'s scene key (A.3 and
    `DESIGN.md` 1 reworded).
  - JNI entries need their own `catch_unwind`.

**Steps changed or added**

- [DV2.2][desk] Reworded: a fork-side Rust crate over `dovi_rpu_builder` (pinned to an hdr-analyze
  commit), built with cargo-ndk as a `cdylib` for arm64-v8a with its own `System.loadLibrary`, not
  linked into `dovi_bridge`. JNI entry points: static 8.1 and 8.4 RPUs (composer bt2100 or canary), shot
  L1 → RPU, HDR10+ payload → L1. `panic = "unwind"` with every entry inside `catch_unwind`; errors as
  stable codes; both scene-refresh variants of a shot rendered once. Without the library, conversion stays
  off. Gate: a host `cargo test` of the wrapper equals hdr-analyze's committed fixtures at the pinned
  commit; the cargo-ndk build links; `scripts/verify_native_apk.py` finds the library and its entry
  points. Deferred: one combined staticlib replacing `libdovi.a`.
- [DV2.3][desk] Now Matroska only, and Needs: DV2.4.
- [DV2.7][desk] New: extractor injection for tracks that carry no Dolby Vision, through the existing
  transformer, with the scene-refresh rule of `DESIGN.md` 2.2. Gate: unit tests: one RPU per AU, every
  other NAL byte-identical, refresh as the rule says, native tracks untouched. Needs: DV2.2, DV2.3.
- [DV2.8][desk] New: RPU debug dump behind a `debug.nuvio.*` switch for the existing and the converted
  paths, plus a script that rebuilds an `RPU.bin` for `dovi_tool info`. Gate: unit test of the encoder;
  a fixture round trip through the script.
- [DV1.8][device][owner][new-build] New: G-C, precise half, with the DV2.8 dump, from the start, from a
  mid-file resume point and with seeks. Gate: dumped RPUs validate with `dovi_tool info` and equal the
  files' RPUs; the owner's readings; the G-C rows set. Needs: DV2.8.
- [DV3.1] Needs now DV2.7, DV2.8 (DV1.4 closed); the HDR10+ order and gap rules go into `DESIGN.md` 2.4
  first.
- [DV3.2] Names `static_84_params` and `STATIC_84_L1`; gate adds the DV2.8 dump check and a mid-file
  start and seeks with both settings of the scene-refresh switch. Needs: DV2.4, DV2.7, DV2.8.
- [DV3.3] Notes that the heuristic is not in `dovi_rpu_builder`. Needs: DV2.7.

## 2026-10-22: Q6.1, Q6.10 Decoder AAR and the DTS-HD MA transcode target (PR #12)

- [Q6.1][desk] Decoder AAR with the DTS target in `app/libs`. Done 2026-10-21 (CI run 39594133508, AAR
  `a1152a6d…`, 6569 tests). No later AAR is committed: binaries are local only since 2026-10-22, and an
  AAR with the DTS-HD MA writer stays off GitHub. The step leaves the roadmap when the branch ships.

- [Q6.10][desk] DTS-HD MA transcode target: the `dcaxll` writer in the JNI, target choice (DTS-HD MA only
  when the output lists DTS-HD, on both routes), step-down HD → core → PCM, frame counting and IEC bursts
  for core+ExSS units, core alignment, the seek discard by output time, the priming-trim clock fix, labels.
  Gate: host native test (`ffmpeg-decoder-downmix/src/test/native`, bit-exact XLL decode), module and app
  unit tests. Done on the branch 2026-10-22.

**Evidence**

- Gate `:app:testFullDebugUnitTest`: 6611 tests, 0 failures, 10 skipped, on the reviewed head plus the F1 fix.
- Host native test `ffmpeg-decoder-downmix/src/test/native` against FFmpeg n7.0.2 with ASan and UBSan: all
  checks pass, among them a bit-exact XLL decode of the PCM the core encoder saw, core/XLL alignment, dual
  mono, end of stream, reset and the seek discard.
- Device, 2026-10-22: the HT-A9 shows DTS-HD MA for a 48 kHz AAC 2.0 title; log
  `DTS-HD MA transcode: 48000 Hz 2 ch -> 48000 Hz 2 ch (stereo)`; AudioFlinger DIRECT
  `AUDIO_FORMAT_DTS_HD`, 2 channels; the decoder thread about 20 % of one core.
- CI: the `Checks` workflow on PR #12.
- Review (Tier 2, codex and gemini): F1 FIXED (`PlaybackSpeedAwareAudioSinkAacToDtsSpeedTest`), F2
  NEEDS-HUMAN, now Q6.13.

**Resolution:** the DTS-HD MA target is on `perf/shield-pass`; DTS-HD MA needs a local-module build because
binaries are built locally only since PR #11. The device steps Q6.2–Q6.5, Q6.11–Q6.13 stay open.

## 2026-10-21: Q6 Transcode AAC to DTS (branch `feat/Q6-aac-dts`)

The owner asked whether AAC tracks could be transcoded to DTS during playback with FFmpeg's `dca` encoder,
for their Sony HT-A9 (Neural:X). The detail is in
[`docs/aac-to-dts/DESIGN.md`](aac-to-dts/DESIGN.md); this entry records the session.

**Feasibility**

- A workflow (dca source, sink path, Codex design opinion, skeptic) found it feasible.
- The fork's FFmpeg renderer already re-encoded to AC-3 for Force AC-3.
- `dca` needs packed S32, the experimental flag and 512-sample frames.
- Media3's `DecoderAudioRenderer` reports one access unit per buffer, so DTS frame counting had to be fixed.
- On the owner's HDMI route, AAC already reaches the AVR as lossless PCM. The owner chose DTS for the AVR's
  processing.

**Owner decisions**

- AAC with 1–2 channels only.
- Tuned swresample instead of libsoxr.
- An all-device toggle, default off.

**Plan review**

- Codex reviewed the plan in two rounds through the `ExitPlanMode` hook and raised 6 concerns: the
  end-of-stream flush, output timestamps, the priming trim and its timestamps, PREFER re-creation in both
  directions, and the end-of-stream loss bound.
- All were handled within the plan.

**Built**

- 17 commits on `feat/Q6-aac-dts` (see DESIGN §4).
- Two CI AARs from the module:
  - `d8e211b4…`, run 39589348150, the module as it was;
  - `a1152a6d…`, run 39594133508, with the DTS target.
- The resampler was measured on a host n7.0.2 build: `filter_size` 144, `cutoff` 0.875, `kaiser_beta` 13
  give images ≤ −130 dB and ripple 0.0033 dB at 4.1× the default CPU (soxr: 3.4×).

**Code review**

- 4 Opus finders, each with an Opus verifier.
- 10 findings confirmed. 9 were fixed and the tenth was the planned AAR step (DESIGN §6). The most serious:
  - a refused transcode would have been learned as a DTS denial, because `player.audioFormat` is null at
    error time;
  - the DTS decision bypassed the speed and policy checks through `sinkSupportsFormat`.

**Gate**

- `:app:testFullDebugUnitTest` against the shipped AAR: 6569 tests, 0 failures.

**Device** (M2 snapshot `~/shield-snapshots/20261021-aacdts/`)

- *Blue Lights* S1E1 (AAC 2.0, 48 kHz) on the `.shield` debug build.
- Logcat: `DTS transcode: 48000 Hz 2 ch -> 48000 Hz 2 ch, 1509000 bit/s, frame 512 samples`.
- AudioFlinger: a DIRECT output with processing format `AUDIO_FORMAT_DTS` at 48 kHz.
- After the start: no underruns, sink errors or discontinuities.
- Owner: "converted properly to DTS 2.0. Play perfectly on my Sony HT-A9."
- Q6.2–Q6.5 are still open.

## 2026-10-21: live playback capture (Q5, M3.3 added)

The owner reported occasional dropped frames during playback. This was a read-only capture while the owner
watched.

**Session**

- **App and title:** `com.nuvio.tv.test` 1.1.0-nt.7.3 (installed 2026-10-20, `speed-profile`). A 4K HDR title
  at 23.976 fps on display mode 6 (2160p 23.976 Hz), DTS-HD passthrough through the fork's IEC sink, over
  Wi-Fi.
- **Shield:** up 6.7 days. Load average about 3. zram swap 524 of 524 MB used, as at the 2026-10-14
  baseline.
- **Method:** `dumpsys SurfaceFlinger --latency` on the video layer every ~8.8 s, which keeps about 511
  frames per dump, plus `logcat -v monotonic` and `/proc/vmstat` every 2.5 s. 296 s of memory samples.
- **Event classes:**
  - A gap in desired present means the app never queued the frame: an app-side skip.
  - A gap only in actual present means a late compositor present.

**Results**

- **Events:** 12. 10 app-side skips (7, 1, 3, 1, 1, 3, 1, 2, 4 and 1 frames) and 2 late presents
  (3 frames and 1 frame).
  - The owner's report at about uptime 583323 s matches the 4-frame skip at 583316.9 s.
  - The events fall at −4.4 s to +3.8 s from the sampling ticks, so they are not an observer effect.
- **Memory:**
  - 11 of the 12 events fell in 2.5 s windows with 40–80k `workingset_refault`. The 2-frame skip at
    583311.0 s had only 7.5k.
  - The 7-frame skip at 583200.9 s fell in the capture's only direct-reclaim window
    (`pgscan_direct` 791), next to a Nuvio "NativeAlloc concurrent copying GC" of 1.097 s total.
  - Totals over 296 s: `workingset_refault` 939,858; `pgscan_kswapd` 1,323,002; `pgscan_direct` 1,051;
    `pgmajfault` 5,761; `pswpin` 66 and `pswpout` 297. MemAvailable ranged from 343 to 590 MB.
  - 80 SIGKILL process exits (Zygote "exited due to signal 9"). Whether lmkd or ActivityManager sent them
    was not established.
  - Respawn loops: GservicesProvider started 20 times and TvProvider 14 times. Nuvio is not the
    TvProvider caller: `TvRecommendationManager.kt:155` defers Watch Next while playing.
  - Resident memory: Nuvio RSS 772–798 MB, of which `allocHeldMb` 489 is the media buffer. NvMap
    812 MB, unattributed without root.
- **Buffer manager:** on `onTrimMemory` 15 the cap went from 500 to 175 MB and buffered-ahead fell from
  52 s to 8 s. It eased to 300 MB about 60 s later. RSS went 770 → 422 → 586 MB in 2 min.
- **Ruled out:**
  - Frame rate (matched).
  - Composition (video on a DEVICE overlay).
  - Thermals (49 °C, fan 0).
  - Wi-Fi (5 GHz, −51 dBm, Rx 650 Mbps, buffer never under 8 s).
  - Audio: AudioFlinger DIRECT track with 0 underruns and 0 delayed writes; corrected timestamp jitter
    std 0.07 ms. IEC `stalls` counts writes into a full track (`IecPassthroughAudioSink.kt:748-750`),
    which is backpressure.
- **Limits:** this is a correlation with memory pressure, not a proven cause.
  - The scratch analyzer hard-coded the PID.
  - It kept about 21 s of SurfaceFlinger history from before the capture started (frame span 321 s
    against 296 s of samples).
  - `NuvioExoEvent dropped_video_frames` cannot show single drops, because of the 50-drop notify
    threshold.

**Same day: reboot control and debloat start**

- **Collector fixes:** the scratch collector now resolves the PID and the layer at capture time, and drops
  frames from before the capture. Re-run on the first capture, it still finds the same 12 events.
- **Control run** (reboot only, capture from about 10 min after boot, 600 s, same build):
  - 5 events: 4 single-frame app-side skips and 1 late present.
  - All 5 fell between 1153 and 1164 s of uptime, while the system pushed memory into swap: SwapFree
    went from 314 to 229 MB, with 2.6–12k `pswpout` and 44–64k `workingset_refault` per 2.5 s.
  - 6 SIGKILL exits; MemAvailable 244–384 MB.
  - Nuvio held `allocHeldMb` 452 with RSS 780–826 MB.
- **Reading:** a reboot lowers the rate (0.5 per min against 2.4 per min at 6.7 days up) and the severity
  (1 frame against 7). The box is back in reclaim within about 15 min of 4K playback, so a reboot is no
  fix.
- **Debloat, in progress:** 7 packages were disabled, from the ATV Optimizer catalog
  (`bryanroscoe/shield_optimizer`): `tvrecommendations`, `nvgamecast`, `katniss`, `mediashell`,
  `tv.remote.service`, `play.games` and `com.lb.app_manager`.
  - MemAvailable went from about 384 to 450 MB at once, during playback.
  - Not yet done: the reboot, the SMB toggle and the after-run.
  - The device record and the undo commands are in the local Shield reference.
  - Q5.2 waits until the debloated state has settled.

**Steps added**

- Q5.1 to Q5.7 (`ROADMAP.md`, item Q5): a frame-gap script; a controlled baseline; proactive pressure
  sampled at its own cadence; an Nvidia 3 GB budget of about 300 MB; hysteresis; the search for the
  large-object churn; and the comparison run.
- M3.3: log the decoder drop and skip counters with the `BUFFER:` line.

## 2026-10-20: U1.5 made repeatable (PR #9)

Upstream ships several times a week, so the sync of the same day became a procedure with its own checks.

- Branches: `main` is now `upstream/main` + the fork's base layer (the 14 CI, test and fix commits and the
  drift watcher); `perf/shield-pass` is `main` + the Shield work. Both moved in one atomic leased push. The old
  `main` (the base layer on the pre-sync upstream) was 285 commits behind. The new `main` passes the unit gate
  on its own (6361 tests, 0 failures) and CI `PR Full Debug Build`.
- Drift watcher: `.github/workflows/upstream-drift.yml` on `main`, daily and on dispatch, keeps one issue
  labelled `upstream-drift` current. The issue shows the commit counts for both layers, the Tier 2 paths
  upstream changed (read from this contract), the trial-merge conflicts and upstream's first-parent log; it
  closes when the fork is level. Upstream `#N` references are qualified with upstream's repo name and
  `@names` defused so the issue neither links to this fork's issues nor pings anyone. Issues were enabled for
  it; upstream's four issue workflows are disabled in the fork.
- `/upstream-sync` (`.claude/skills/upstream-sync/`): preflight, map, classify, rebase, verify, CI on pushed
  candidates, publish, follow-ups. `sync.py` and `both.py` carry the checks done by hand on 2026-10-20, with
  28 unit tests in `scripts/tests/test_upstream_sync.py`. Replayed against that sync (local tags
  `sync/2026-10-20/*`), verify gives, per layer, 13 identical and 1 changed for `main` and 67 identical, 14
  changed and the 2 expected drops for `perf/shield-pass` (80, 15 and 2 for the whole stack); map gives the
  same 52 overlapping commits and 18 trial conflicts. An independent review found 8 gaps that sync did not
  hit (upstream renames and deletions, drops decided for the other layer, a failed analyst group, local
  branches left behind after the push); all are fixed and tested. The named workflow
  `upstream-sync-classify` reached the sync's verdict on the datasource AAR in a one-analyst run.
- Cleanup: merged local branches and the 12 copies of ysosrs123 branches on origin were deleted.

## 2026-10-20: U1.5 upstream sync onto 1.1.0-nt.7.3 (follow-ups: PR #6)

Step: [U1.5][desk] Keep `perf/shield-pass` rebased on `upstream/main` while upstream moves. Gate: 0 commits
behind at each pull request. (The step stays open: it recurs.)

- Upstream had 285 new commits (51 first-parent, with the merge of official NuvioTV 1.1.0-beta.7). Nine Opus
  analysts, one per area, classified every fork commit against them before the rebase, and a critic checked
  coverage. The rebase was done by hand: 80 of the 95 commits re-applied with identical patches, 15 needed
  a conflict fix or new context, and `be0ce8ec9` with its revert `5b03ca095` was dropped as a net-zero pair
  (rationale in the R1.1 entry).
- Evidence: `:app:testFullDebugUnitTest` green (6549 tests, 0 failures; plain upstream/main: 6361 tests, 1
  failure, `testHttpError404`); CI `PR Full Debug Build` run 39407560065 green; an independent review of the
  resolutions found no defects. Force-pushed with a lease on the old tip.
- Resolutions that keep the fork's intent on upstream's new code:
  - The datasource AAR stays the fork's (`692cae00…`). Upstream's ba710a269 rebuild (`44c07852…`) still reports
    localhost 404/410 as 400.
  - `MemoryBudget`: upstream's chunk ceiling and the trailer pool take the heap-only `lowHeap`; the fork's RAM
    tier stays for the other users.
  - Trailers use upstream's decoder check with `hdrDisplay = false`; the lossless default also skips tracks that
    upstream flags as commentary or audio description; the "DV decoder" Stats row sits beside upstream's
    slimmer DV rows; the pre-blurred glass hooks into upstream's prepared hero, whose fade stays 280 ms.
- Owner decision on the settings upstream changed: keep the fork's where this pass has one, take upstream's
  elsewhere. Kept, as new Nvidia rows in `docs/shield-todo.md`: AV1 trailers need hardware (`trailer_av1_hw`),
  full swap still refuses thumbnail decodes on `mdarcy` (`thumb_swap_room`, against 4f7c16200). Kept and
  noted: TrueHD on the platform sink (Q1.2 now tests upstream's keep-alive, 3aeb1e180, on the packer path).
  Taken from upstream: Automatic speed-up on, higher parallel-download limits, the TV channel sync at boot,
  DV detail rows only for native FEL.
- The datasource patch workflow now checks against the original AAR from git history; its old guard could
  not pass against any rebuilt AAR.

## 2026-10-19: Appendix A, DV7 Profile 7 input

The owner asked whether AetherEngine's Profile 7 FEL playback (an engine for Apple platforms that
composes the base layer, the enhancement layer and the RPU on the GPU, then attaches a per-frame Profile
8.1 RPU that tvOS applies) can be used in this fork, together with hdr-analyze's FEL plan. Two parallel
Opus agents checked the platform facts on the web and mapped AetherEngine's design onto this fork's code;
their file:line references and the DoViBaker and libplacebo siting quotes were re-checked by hand.

- The composition does not carry over to the Shield: Android surfaces take only static HDR metadata, no
  app API carries a Dolby Vision RPU, `OMX.Nvidia.DOVI.decode` ignores the enhancement layer, and a
  re-encode is ruled out (`docs/dv-conversion/DESIGN.md` 5.2).
- libdovi can abort the app: the `dolby_vision` 3.3.2 crate calls `unimplemented!` on polynomial pieces
  with linear interpolation, its cargo-c build sets `-Cpanic=abort`, and its C API has no
  `catch_unwind`. The bridge checks no CRC. Today a failed RPU is dropped, and the mode-2 → mode-1
  fallback exists only on the BlockAdditional path (`DESIGN.md` 5.1).
- New item DV7 (DV7.1–DV7.8): the libdovi guard, the RPU failure probe and handling, the fallback on
  every path, one route log line, an 8.1 canary and a pulse clip from hdr-analyze, and an RPU-only FEL
  provider that waits for hdr-analyze's FEL reference reconstruction. G-C gains the two clips.
- AetherEngine lessons for existing steps went into `DESIGN.md` 2.3 (generation change inside the
  critical section), 2.6 (an absent curve is the identity), 2.9 (completion callbacks and image lifetime)
  and 3 (a pure pixel-rate gate for the second decode).
- In hdr-analyze, `docs/FEL_PLAN.md` gained AetherEngine and DoViBaker as prior art and a table of
  enhancement-layer siting, and its roadmap gained WS6.7 (the clip DV7.6 names) and E15.1 (the same
  parser guard as DV7.1) (tinof/hdr-analyze PR #65).
- Codex (gpt-6.1-sol, high) reviewed the draft: 7 major and 4 minor points, all re-checked and applied.
  The main ones: the bundled C API cannot clear a scene-refresh flag, so DV7.3 needs DV2.2's writer;
  mode 1 keeps Profile 7 syntax and is not FEL_PLAN candidate b; the pulse test needs a fixed-pixel
  clip; DV7.8 follows FEL_PLAN's gates exactly (`docs/dv-conversion/codex-dv7-review.md`).

## 2026-10-18: R1.3 and D1.2 deferred

The owner deferred R1.3 (True black bars with ASS subtitles on the canvas overlay and Overlay OpenGL, on a
build with R1.1): ASS subtitles are not in use, so the check is not a priority. D1.2 (the libass
"recommended" label) waited on R1.3 and is deferred with it. R1 counts as done for the merge into `main`.
Both stay in `ROADMAP.md` as Deferred bullets, to be restored as steps when ASS subtitles come into use.

## 2026-10-18: R1.2 Confirm the mechanism on the current APK (closed unrun)

Step: [R1.2][device] On the current APK, confirm the mechanism: `setprop debug.nuvio.opaque_window 0`,
restart the app, play a 2.40:1 title with True black bars on. Gate: bars black with `0`, stale with the
default.

- Resolution: closed without meeting its gate. The default arm did not reproduce incident 02 (session in
  the R1.1 entry below), so the `0` arm was not run; R1.1 then reverted the default this step tested, so
  it cannot run again. R1.3 checks the bars, with ASS subtitles, on the new build.

## 2026-10-18: R1.1 Revert be0ce8ec9 and remove the `opaque_window` row (PR #4)

Step: [R1.1][desk] Revert be0ce8ec9 (it applies cleanly) and remove the `opaque_window` row from the
defaults table. Gate: unit tests green.

- Evidence: `:app:testFullDebugUnitTest` green on the PR head (5658 tests, 0 failures, JDK 17); CI
  `PR Full Debug Build` on PR #4. Cross-review Tier 2, Codex and Gemini: LGTM.
- Resolution: MainActivity sets a transparent window background in `onCreate` again, and
  `LetterboxRenderPolicy` loses `opaqueWindowOutsidePlayback` and `opaqueWindowNow`. The True black bars
  code (`LetterboxRenderPolicy`, the `transparent_letterbox` preference, the player) matches
  `upstream/main`.
- R1.2 device session before the revert was installed (installed APK sha256 `c7c3b0a99f58bc30…`, True
  black bars on, `opaque_window` unset): Blade Runner 2049 (2.39:1, DV remux, 2160p25 → 2160p23.976),
  started by deep link and through Home → Continue watching, with Finnish PGS subtitles selected and the
  player controls shown and hidden. Bars pure black in every screenshot (max pixel 0–1), window format
  TRANSPARENT, app layer `isOpaque=0`, no HDCP read failures. Incident 02 did not reproduce, so the
  `opaque_window 0` arm was not run and W1 stays unconfirmed. Not covered: ASS subtitles, which R1.3 tests.
  The owner closed R1.1 on the grounds that the revert restores upstream's behaviour; it does not claim
  to fix incident 02.

## 2026-10-16: Appendix A, on-device Dolby Vision conversion

The owner asked whether the fork can convert HDR10+, HDR10 and HLG to Dolby Vision during playback,
with hdr-analyze's code and the Shield's GPU. The plan is a separate track in `ROADMAP.md` Appendix A,
items DV1–DV6, outside the Priorities list.

- HDR10+ → 8.1 needs no pixels: L1 is arithmetic on each AU's HDR10+ SEI. CUDA is not available to
  Shield apps; measured L1 for HDR10 and HLG would use Vulkan compute, first while nothing plays (one
  decoder), then during playback on a second decoder, behind device gates for the pixel path (G-A), a
  concurrent 4K decode (G-B), Dolby Vision from synthesized signalling (G-C) and a thermal run (G-F).
- The evidence, the architecture, the budget and the risks moved to `docs/dv-conversion/DESIGN.md`, so
  the appendix keeps only the goal, tiers, gates and steps.
- Codex pass 0 (gpt-6-astra, medium; it saw no draft) contributed the injector with interchangeable L1
  providers, the late replacement at renderer input, the watermark, and the evidence that Profile 8.4
  plays through a Shield TV Pro into an LG C9 (hdr-analyze `docs/ROADMAP_LOG.md:237-262`).
- A Claude citation check of the draft found four errors, all fixed: Media3 passes the dvcC to the
  decoder for MP4; dovi_tool takes HDR10+ L1 from each scene's first frame; the two gpuinfo reports are
  1.0.61 and 1.0.56; the CUDA evidence is one forum thread. It also showed that holding back a track's
  Format can deadlock preparation (`MatroskaExtractor.java:1411-1414`). Details in
  `docs/dv-conversion/claude-factcheck-r1.md`.
- Codex's critique of draft 2 (gpt-6-astra, medium) raised 21 points, three of them blockers: a shot's
  provider and L1 must be committed and frozen before its first AU is queued; an AU needs more identity
  than its presentation time, with a new analysis generation at every seek, flush and release; and HLG
  needs the full 8.4 colour contract and composer-domain measurement from the first measured tier. The
  plan now adds a playback manifest, a signalling decision table, probes separate from qualification
  (`docs/dv-conversion/QUALIFICATION.md`), idle-time analysis on one decoder before playback-time
  analysis, and split steps. The disposition of each point is in `docs/dv-conversion/codex-r1-review.md`.
- Codex's re-check of those changes found 12 points resolved and 9 partly resolved; its replacement texts
  were applied (`docs/dv-conversion/codex-r2-recheck.md`). Codex accepted keeping HDR10+ in T0.

## 2026-10-16: upstream plan and toolchain

The Shield work is meant to reach `ysosrs123/NuvioTV-Fork` as pull requests later. Three principles were
added: upstreamable by default (Nvidia-gated, revertible, tested; fork-only commits marked `fork:`), stay
on upstream's toolchain (JDK 17, Gradle 8.13, AGP 8.13.2, Kotlin 2.3.0, JVM target 11), and measure the UI
on a release-like build.

- The build toolchain runs only on the development machine. The app targets Java 11 bytecode and runs on
  the Shield's Android 11 runtime, so a newer JDK, Gradle or AGP gives the Shield nothing and makes every
  upstream pull request conflict in the build files.
- Runtime libraries are different: Media3 (1.8.0, patched AARs) and Compose (BOM 2026.05.01, TV Material
  1.1.0-rc01) can change playback and UI behaviour. They change only as measured experiments, each in its
  own pull request, because they affect every device.
- The CI debug APK is not minified and has no baseline profile, so UI baselines use the `benchmark` build
  type (release settings, debug key, `.debug` suffix).
- Branch state on 2026-10-16: 80 commits ahead of `upstream/main`, 0 behind; upstream's last commit was on
  2026-10-12, and it has merged one outside pull request. New item U1 plans one pull request per theme
  from `upstream/main`, after asking the maintainer.

## 2026-10-15: roadmap created

`docs/shield-todo.md` mixed the Nvidia defaults reference with open work. The open work moved into
`ROADMAP.md` as items R1–R3, Q1–Q4, S1–S4, M1–M3, E1 and D1. `docs/shield-todo.md` keeps the defaults, the
switches, the every-device changes and the quick reference.

A Codex review (gpt-6.1-sol, high) of the draft found, among others: the 1442 ms start jank was missing;
`DetailEntryTrace` already logs the details stages; a `playWhenReady` gate cannot cover the AFR hold;
several validation steps were tagged `desk` only; `PLAYBACK_STARTED` must exist before the playback
baseline; and the documented way to clear a switch fails on the device. Each claim was checked against
the code or the Shield before the roadmap changed.

### Corrections to docs/shield-todo.md (item D1)

| Where | Correction | Finding |
|---|---|---|
| `opaque_window` row, "Kept as they are" | `opaque_window` causes incident 02 and is to be reverted (R1). The Home check measured jank, not layer opacity. | W1, W2, W5 |
| `hbr_iec` row | The HAL refuses raw TrueHD; AudioFlinger's SPDIF encoder wraps it as IEC61937 at 192 kHz. "Kept" was a default, not an A/B. | A1, A7 |
| `hbr_buffer_scale` row and the switch header | Number switches revert with the listed value; `0` does not revert `hbr_buffer_scale`. | A-C02 |
| `lowram_from_ram` row | Mark *app*: `MemoryBudget` reads the switch once per process. | A-M1 |
| `libass_overlay_canvas` row | Drop *app*: a playback restart is enough. | A-M6 |
| `clear_audio_rejections` row | Any new token of 1–64 characters except `0`. | A-M5 |
| Switch parsing | `yes`/`no` work as well as `true`/`false` and `on`/`off`. | Lane A summary |
| Clearing a switch | `adb shell setprop debug.nuvio.<name> ""` fails with a usage error: adb drops the empty argument. Quote it inside the device command. | Checked on the Shield |
| Every-device changes | Add the audio changes that apply to every device: Bluetooth HDMI-route pin, passthrough-aware lossless default, decoder-keyed stall ledger (c36153c3a, d02a4efb5, 2e98bb12c, caaf081ae). | B6 |
| "translated in every locale" | New strings in every locale; `audio_tunneled_sub` is missing in pt, sr and zh. | A-M4 |
| Stabilize (round 3) | The 1969 ms came from the render thread waiting in `dequeueBuffer` during the HDMI re-link; the IO poll fixed the log line, not the start time. | P-10 |
| Switch-back delay (round 3) | The video layer was already gone before the hang; the delay does not touch the HDCP condition. | H1 |
| Pre-start hold (round 3) | It does not run on the Shield's non-tunneled start. | P-11 |
| Swap rule (round 3) | No session in the report was below 128 MB SwapFree, so the rule never applied. | P-05 |
| Media3 list | Three items labelled 1.11.1 shipped in 1.11.0; the Choreographer item is mostly covered by the fork's vsync re-sample. | C3, C12 |

## 2026-10-15: second assessment (after the device report)

A workflow read the device report, its raw logs and the code in four lanes: window and letterbox,
TrueHD audio, start/seek/memory, and incident 01. Skeptic agents checked the window, audio and incident
lanes; none of their findings was refuted. The start/seek/memory lane had no skeptic. A Codex review
(gpt-6.1-sol, high) of the plan added the corrections below.

| ID | Finding | Item |
|---|---|---|
| W1 | be0ce8ec9 sets a black window background in `onCreate` before the window attaches, so HWUI creates the renderer opaque and never clears; at player entry the window goes transparent and the bars keep stale pixels. | R1 |
| W2 | The default never made the app layer opaque in SurfaceFlinger: once a SurfaceView attaches, the window format is forced to TRANSLUCENT. | R1 |
| W3, W4 | Fix by reverting be0ce8ec9; confirm with `opaque_window 0` on the current APK. | R1 |
| W5 | Docs keep `opaque_window` as verified. | D1 |
| A1 | TrueHD ran as platform direct passthrough; the "HBR RAW" log line is the fork sink's forward path, not its packer. | Q1 |
| A2 | The 313 ms TrueHD discontinuity came from the MKV extractor's resync skip after the 4187 ms seek. | Q1 |
| A3 | The 251 ms discontinuity has no logged cause; the fork's audio components are ruled out. | Q1 |
| A4 | The HUD underrun row misses the client's `disabled due to previous underrun` restarts. | M3 |
| A5 | The `STHRESH` warning does nothing on API 30. | M3 |
| A6 | E-AC3 Atmos (JOC) is not detected in MKV. | Q1 |
| A7 | Round 3 addresses none of the audio-lane items. | Q1 |
| P-01 | After the IO stable poll, the result and the 1200 ms hold run on the main thread, which the HDMI re-link stalls. | S1 |
| P-02 | Track-AFR starts that miss the cache begin playing 1.8–2.7 s after the first frame. | S1 |
| P-03 | A cache-hit preflight is awaited before the player build (about 550 ms). Deferred. | Q3 |
| P-04 | The MKV Cues index parses at about 2.2 MB/s; the thumbnail worker parses it again. | S2 |
| P-05 | The 4K thumbnail sweep runs unpaced with 2 lanes on the Shield (strong box). | S2 |
| P-06 | Thumbnail work counts a paused player as idle and keeps fetching during a seek. | S2 |
| P-07 | The 4187 ms seek: a stalled read took 1249 ms to cancel, then a slow, damaged range. | S2 |
| P-08 | Stop holds the main thread 500–750 ms (memory snapshot, codec release). | S3 |
| P-09 | In scenario 03 the CPU and native-heap load more likely came from the thumbnail sweep than from tunneling. | S2 |
| P-10 | The stabilize root cause in the round-3 commit message is wrong. | D1 |
| P-11 | The pre-start settle hold is not applied on the non-tunneled start. | S1 |
| P-12 | The head and tail prewarm windows are not consumed by the default data source. | S1 |
| P-13 | Round 3 already covers the poll move, logs and swap rule. Closed. | — |
| H1 | The 750 ms delay moves the switch-back past the UI teardown but not past the HDCP condition. | R2 |
| H2 | The immediate restore when the activity is gone was not involved; prefer Skip. | R2 |
| H3 | No unprivileged leading sign; `READ_LOGS` over adb is the only direct one. Deferred. | R2 |
| H4 | Only skipping the switch-back removes the mode set at Stop. | R2 |
| H5 | 30 clean Stops cannot show the delay helps; condition the test on HDCP failures. | R2 |
| H6 | The 80 implausible-timestamp warnings before the hang are background noise. | Q3 |
| H7 | Only the composer's main thread was stuck. | D1 |

Corrections from the Codex review and from checking the code:

- (a) Fix incident 02 by reverting be0ce8ec9; nothing else reads `opaque_window`.
- (b) Home is TRANSLUCENT after profile entry, so `fmt=OPAQUE` is not an expected reading.
- (c) Hot-Stop arms A–C set `afr_restore_skip 0` explicitly; skip overrides every delay.
- (d) The detached-window branch also restores at once (`FrameRateUtils.kt:840-844`).
- (e) The Cues bulk read keeps the audio cue points.
- (f) The preflight overlap (P-03) stays deferred: `prepare()` can render through a live codec.
- (g) Stop and surface clearing already run before release; only the memory snapshot moves.
- (h) The re-entry test must hit an issued but unacknowledged restore.
- (i) The AFR work is split into reviewable commits.
- (j) The start/seek/memory lane was not skeptic-checked.

## 2026-10-15: first assessment

A workflow audited `docs/shield-todo.md` against the code, reviewed the riskiest branch code, triaged the
Media3 backports and researched known Shield issues. Skeptic agents checked the audit and the review.

- Every Nvidia default is gated by `DeviceProfile.isNvidia` (or `isShieldPro2019` for seek thumbnails),
  yields to a saved setting where one exists, and has a working revert switch (A-C01 to A-C27). The
  round-3 bullets, the every-device bullets and the "Still open" table matched the code. Nvidia gating
  covers every NVIDIA device, not only `mdarcy` (B7).

| ID | Finding | Item |
|---|---|---|
| A-M1 | `lowram_from_ram` is read once per process. | D1 |
| A-M2 | HDR video locked to Fit still cycles and saves the aspect mode. | Q4 |
| A-M3 | Four `PlayerSettings` data-class defaults ignore the Nvidia defaults. | R3 |
| A-M4 | `audio_tunneled_sub` untranslated in pt, sr, zh. | D1 |
| A-M5 | `clear_audio_rejections` ignores `0`, blank and tokens over 64 characters. | D1 |
| A-M6 | The libass *app* marker is over-conservative. | D1 |
| A-M7 | The mpv lifecycle pause does not save progress. | R3 |
| B1 | A restore in flight plus the "keep" plan leaves the new title at the UI rate. | Q2 |
| B2 | A pending restore is cancelled only when a new player plans a mode. | R2 |
| B3 | A finishing activity still restores at once on Nvidia. | R2 |
| B4 | The quiesce flips `isHdrVideo` and `tunnelingApplied` mid-switch. | Q2 |
| B5 | A large settle hold can use up the track-AFR deadline. | Q2 |
| B6 | Every-device audio changes are missing from the to-do. | D1 |
| B8 | The off-main stabilize poll and the quiesce lifecycle hold up. Closed. | — |
| C1 | 100 ms audio ready grace, app-side. | E1 |
| C2 | Display-listener leak: no upstream fix; heap dump before patching. | Q3 |
| C3 | The 1.11.0 Choreographer item is mostly in the fork. | E1 |
| C4 | cb0d86f25f fits in the rebuilt frame-release classes. | Q3 |
| C5–C11 | Further backports, only on a symptom. | E1 |
| C12 | Three 1.11.0 fixes labelled 1.11.1. | D1 |
| D1 | The Shield's own "Match frame rate" can fight in-app AFR. On SE 9.2.4 it is a one-shot quick-menu action, not a setting (device report). Closed. | — |
| D2 | No re-prepare when the HDMI sink stops accepting a bitstream mid-play. | Q1 |
| D3 | Passthrough mute or crash on seek/pause with high-bitrate TrueHD is a known Shield issue. | Q1 |
| D4 | Tunneling is inert on SE 9.2.4. No more tunneling work on `mdarcy`. Closed. | — |
| D5 | Re-handshake delay is handled by the settle hold and delayed restore. | Q2 |
| D6 | AI upscaling advice exists. Closed. | — |
| D7 | High-bitrate DV with Atmos over Wi-Fi is untested. | Q4 |
| D8 | Some users report YUV422 DV signalling (not profile 7). | Q4 |

## 2026-10-14: device report

The report ran on a debug build from before round 3 (CI run 38561775458) on SHIELD Experience 9.2.4. It is
kept locally; these are the numbers the roadmap relies on.

- **Device:** 3016 MB RAM; zram swap full at baseline (SwapFree 60 kB); app heap limit 512 MB (large
  heap). Display 3840x2160 with a 1920x1080 UI, 21 modes, UI mode 2160p 25 Hz; HDR types Dolby Vision and
  HDR10 only. The Shield's "Match frame rate" is a one-shot action, not a setting.
- **Decoders:** `OMX.Nvidia` HEVC, DOVI (profiles 4, 5, 7, 8), H.264, VP9, VP8, VC-1, MPEG-2 and others in
  hardware. No AV1 decoder. No decoder declares tunneled playback.
- **Scenarios** (HEVC HDR10 + TrueHD; DV profile 8 + E-AC3; DV profile 7 FEL + TrueHD):
  - video and app layers composed as DEVICE (overlay), no CLIENT layers; tunneling not applied;
  - click → first frame 3053, 2982 and 3389 ms;
  - AFR stabilize logged 1969 ms after the request in the first scenario, while the display had the
    mode after 383 ms; 482–562 ms in the others;
  - seek → first frame 81–4187 ms over 13 seeks in the first scenario;
  - TrueHD and E-AC3 as passthrough, 0 underruns on the HUD; two TrueHD timestamp discontinuities
    (251 and 313 ms) in the first scenario;
  - the third scenario: 43 % CPU, 387 MB native heap, 24 dropped frames and A/V jitter up to 522 ms at
    start, peak RSS 745 MB;
  - "Timestamp … seems implausible" on every frame of the first two scenarios (8886 and 6055 lines),
    none in the third;
  - one more leaked display listener per playback.
- **Home:** 867 frames, 0.23 % janky, p50 9 ms, p99 26 ms. JankStats on the player route: single frames
  up to 1442 ms at start (render thread blocked during the HDMI re-link, P-10) and 748 ms at Stop.
- **Memory:** 14 cached apps died as a 4K playback started.
- **Logs:** the 256 KiB main log buffer lost thousands of lines; start the next session with
  `adb logcat -G 4M`.
- **Incident 01:** 0.35 s after the player released, the switch back to the UI mode hung the NVIDIA
  composer HAL (`flush_work`); system_server was restarted six times by the Watchdog and only a power
  cycle recovered the box. `NvTsecHdcpReadCaps failed` had appeared 9 s before Stop. Earlier and later
  switch-backs completed.
- **Incident 02:** with "True black bars" on, the letterbox bars of a 2.40:1 title showed the previous
  screen and doubled subtitle lines. Turning the setting off fixed it; the upstream app does not do this.
