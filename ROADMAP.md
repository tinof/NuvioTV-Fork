# Shield roadmap

This is the single source of truth for open work on branch `perf/shield-pass`. The full text of each
progress step, the device report numbers and the finding IDs are in
[`docs/ROADMAP_LOG.md`](docs/ROADMAP_LOG.md). The Nvidia defaults, their revert switches and the device
quick reference are in [`docs/shield-todo.md`](docs/shield-todo.md). The patched engine AARs are described
in [`app/libs/README.md`](app/libs/README.md).

> **North star (owner, 2026-11-14):** the best player for one chain, an NVIDIA Shield TV Pro 2019 into a
> Sony HT-A9 and an LG OLED C9. A Remux plays at the right rate and pacing, TrueHD and DTS-HD MA reach
> the AVR bit-exact, and the UI answers every key press at once. HLG, HDR10+ and HDR10 titles reach the
> TV as Dolby Vision with the best dynamic metadata at hand, wherever the owner's A/B on the C9 prefers
> that to native playback. Each claim is measured against a baseline, and for the UI against the upstream
> app on the same box.

**Target:** Shield TV Pro 2019 (`mdarcy`, Tegra X1+, 3 GB RAM, Android 11, SHIELD Experience 9.2.4) →
Sony HT-A9 → LG OLED C9. Older Shields and other displays are handled case by case.

**Scope.** In scope: video and audio quality (Remux, TrueHD, DTS-HD MA, Atmos and DTS:X passthrough),
UI speed, bugs and performance in the HDR10, HDR10+, HLG and Dolby Vision playback paths, and the two
conversions this chain uses: AAC → DTS-HD MA (Q6) and Dolby Vision from HLG, HDR10+ and HDR10
([Appendix A](#appendix-a-on-device-dolby-vision-conversion), built on `tinof/hdr-analyze`). Both are
ranked in [Priorities](#priorities) since 2026-11-14. Since 2027-01-02 also the Finnish of the AI subtitle
translation ([L1](#l1-finnish-ai-subtitle-translation), not ranked yet). Out of scope: anything that re-encodes the
picture, and FEL playback (the Shield's decoder ignores the enhancement layer).

Status meanings: **Open** has not shipped; **Partial** has useful pieces in place but does not meet the
gate; **Core complete** meets the gate but keeps named follow-up work; **Deferred** is intentionally not
scheduled. Items with no follow-up left move to the log.

**Step format.** Every open step is one line that `/ship:roadmap-next` reads:
`- [<ID>][tags] <step>. Gate: <evidence>.` with an optional `Needs: <ID>[, <ID>]` for a prerequisite.
IDs are `<item>.<n>` (for example `R2.1`), assigned once and never reused or renumbered. A new step
takes 1 + the highest number ever used for that item in `ROADMAP.md`, `docs/ROADMAP_LOG.md` and
`Roadmap-Step:` commit trailers.

| Tag | Meaning |
|---|---|
| `desk` | Code, AAR or doc work; no Shield needed |
| `device` | Needs the Shield over adb (see [M2](#m2-device-safety-protocol)) |
| `owner` | Needs the owner: a decision, a reading from the TV or AVR, or a power cycle at hand |
| `new-build` | Needs a debug APK of the current HEAD installed on the Shield |
| `reassess` | Use the recorded result to revise dependent steps before closing this one |
| `batch` | Routed to an unattended `/ship:roadmap-batch` run; set by `/ship:roadmap-init` or `/ship:roadmap-assess` with the owner's yes |

**How to update.** Change the item's status and open steps in place. Add one row to the progress log
(one sentence plus the PR) and the full text of the step to
[`docs/ROADMAP_LOG.md`](docs/ROADMAP_LOG.md). Measurements go to the log, not into the item.

- When a step ships, `/ship:land` removes its line in a `fork:` commit, updates the item's status, adds a
  progress-log row that cites the PR number (never a commit SHA: rebase merges rewrite SHAs), and adds
  the full step text with its ID, the gate evidence and the PR to the log.
- A step whose gate needs device or owner evidence that does not exist yet stays, with `Landed: PR #n;
  gate pending.` appended.
- A review finding that only the Shield can settle becomes a new `[device]` step with a fresh ID.
- An item with no steps left moves to the log.

## Current status (updated 2026-11-14)

`perf/shield-pass` is the default branch: the last synced upstream release plus the fork's commits,
rebased at every sync (U1.5), with `main` as a mirror of upstream. This repo's CI builds no APK, so every `new-build` step needs a
build of HEAD (docs changes aside) from `scripts/shield_build_install.sh` (on Modal by default, `--github` in the private build repo, `--local` on the Mac). The device report of 2026-10-14 and its numbers
are in the log; they predate every sync since, so a claim needs a fresh M1 measurement.

- **Sound.** TrueHD and DTS-HD MA take the IEC61937 packer (Q1.2), E-AC3 JOC shows as Atmos on the HT-A9
  (Q1.3), and mono, stereo and 5.1 AAC and FLAC can go out as DTS-HD MA (Q6, default off).
- **Picture.** With the setting on, HLG plays as Dolby Vision 8.4 with per-shot L1 from an hdr-analyze
  manifest where one exists and static L1 elsewhere (DV4.9), and HDR10+ plays as 8.1 with L1 from its own
  SEI (DV3.1, DV3.4). Plain HDR10 plays native unless "HDR10 from a manifest" is on and the title has one (DV4.13).
- **Stutter.** The 4K stutter of October no longer shows: 1 one-frame skip and no direct reclaim in 30 minutes
  (Q5.2). Analysis on the Shield during playback (DV5, T3) stays parked: a second 4K decode is untested on 3 GB.
- **Incidents.** 02 (letterbox bars): the `opaque_window` default is reverted and the incident did not
  reproduce (R1, deferred). 01 (composer hang at the switch-back after Stop): a gone activity now skips
  the switch-back on Nvidia (R2.1), and "On start" is the Nvidia default, without a switch-back (R2.4).
- **AFR and baselines.** The settle hold after a mode switch is 600 ms (Q2.5). `PLAYBACK_STARTED` and
  `shield_measure.py` exist (M1.1, M1.2); the baseline tables are not in the log yet (M1).

### Waiting for the owner

Steps that need a decision or a reading from the owner. Other steps of the same item stay startable.
`/ship:roadmap-next` reads this list; remove an entry when it is settled.

- **CM v4.0 readings (DV8.2).** The owner's A/B on the C9 decides whether the upgrade and its L9 and saturation
  switches stay on by default. The brightness switch is settled: it stays off (owner, 2026-12-22).
- **HLG look trial (DV4.17).** Deferred by the owner on 2026-12-22 until hdr-analyze's WS4.20 writes a real 8.4
  look; one C9 session then covers DV4.17 and hdr-analyze's WS4.24.
- **Analysis during playback (DV1.3).** Deferred by the owner on 2026-12-22: it stays parked, with the T3 steps
  behind it, until the owner revives it.

## Progress log

Newest first. One line per step. The full text is in [`docs/ROADMAP_LOG.md`](docs/ROADMAP_LOG.md).

| Date | Step | Items | Where |
|------|------|-------|-------|
| 2027-01-02 | U1.5: rebased onto upstream 1.2.0-arc.10.2, 18 commits behind, with no drop; both protected features kept every line; the fork's settle hold, sound hold and delayed switch-back were fitted into upstream's rebuilt frame-rate switch. Not run on the Shield yet. | U1 | [log](docs/ROADMAP_LOG.md), PR #150 |
| 2027-01-01 | R2.4 and S4.1 closed by the owner: the UI stays at 23.976 Hz, and without a saved choice Nvidia boxes now start with Frame Rate Matching "On start", so nothing switches the TV at Stop; the hot-Stop session was skipped. | R2, S4 | [log](docs/ROADMAP_LOG.md), PR #149 |
| 2026-12-29 | Read Kodi Tegra's Vulkan video path: it has code that imports the Shield decoder's 10-bit frames, which DV1.2 has to prove, so DV1.2, DV5.3, DV5.11 and G-A now name its import as the reference and the two things not to copy. Nothing ran on the Shield. | DV1, DV5 | [log](docs/ROADMAP_LOG.md), PR #148 |
| 2026-12-27 | U1.5: rebased onto upstream 1.2.0-arc.10.1 (official 1.2.0-beta.10), 504 commits behind, with one drop; the DTS-HD MA transcode kept every line, HLG to Dolby Vision changed two import lines; Dolby Digital and E-AC-3 now take the app's own IEC track. Not run on the Shield yet. | U1 | [log](docs/ROADMAP_LOG.md), PR #145 |
| 2026-12-22 | DV8.9 closed: the look's lift on a CM v2.9 title stops at the look's target, so dark shots whose stored average sits on the 819 floor are no longer lifted twice; the C9 check is DV8.7. | DV8 | [log](docs/ROADMAP_LOG.md), PR #142 |
| 2026-12-22 | M2.2 closed: the installed build stays current when only Markdown and `docs/` changed since it was built; Markdown packed into the app still asks for a new build. | M2 | [log](docs/ROADMAP_LOG.md), PR #140 |
| 2026-12-22 | Q5.3, Q5.4, Q5.5 and Q5.7 dropped by the owner: the 30-minute baseline shows almost no stutter, so the buffer changes have nothing left to fix. | Q5 | [log](docs/ROADMAP_LOG.md) |
| 2026-12-22 | Q5.1 closed by the owner on the Q5.2 run: the frame-gap script measured 30 minutes with no coverage gap; late presents did not occur. | Q5 | [log](docs/ROADMAP_LOG.md) |
| 2026-12-22 | S3.1 closed: upstream already reads the final memory snapshot off the main thread and times each phase of a Stop. | S3 | [log](docs/ROADMAP_LOG.md) |
| 2026-12-22 | Q6.2 dropped by the owner: Q6.11 checks the same titles as DTS-HD MA, and Q6.12 checks the plain DTS fallback. | Q6 | [log](docs/ROADMAP_LOG.md) |
| 2026-12-21 | Q6.7 closed: a surround track the output denies goes to Dolby Digital only when the app's sink also passes its speed, Bluetooth, passthrough-policy and PCM-latch checks; otherwise it decodes to PCM. Builds on the prebuilt FFmpeg AAR keep the old check. | Q6 | [log](docs/ROADMAP_LOG.md), PR #138 |
| 2026-12-21 | Q1.6 closed: upstream already detects E-AC3 Atmos (JOC) from the first MKV frame and the HUD names it "E-AC3 JOC", with unit tests on JOC frames; no fork code. | Q1 | [log](docs/ROADMAP_LOG.md), PR #137 |
| 2026-12-21 | Q1.4 closed: on the platform passthrough route a DTS-HD MA title seeks as fast with the plain as with the doubled track buffer (135 against 127 ms) and plays cleanly with neither; the ×2 cap stays (owner). | Q1 | [log](docs/ROADMAP_LOG.md), PR #136 |
| 2026-12-21 | Q5.2 closed: a 30-minute baseline of a 4K HDR10 DTS-HD title over Wi-Fi on a release build showed 1 one-frame skip, no late presents, no direct reclaim and no kills; one run instead of three (owner). | Q5 | [log](docs/ROADMAP_LOG.md), PR #135 |
| 2026-12-19 | Q2.7 closed: the settle hold before a start is applied; it runs while the stream opens, so it delays only a first frame that arrives before it ends, which none of three Shield starts had. | Q2 | [log](docs/ROADMAP_LOG.md), PR #133 |
| 2026-12-19 | DV4.16 closed: the player log no longer reports a manifest's grade as applied at acceptance; it names the selected look, then the first output of each kind and the final counts with every fallback reason. | DV4 | [log](docs/ROADMAP_LOG.md), PR #132 |
| 2026-12-19 | DV4.15 closed: host tests prove that an HLG manifest's grade reaches each shot's Dolby Vision 8.4 RPU with both composers; the `hdr-analyze` pin stays, and every shot needs a value, black included. | DV4 | [log](docs/ROADMAP_LOG.md), PR #131 |
| 2026-12-17 | U1.5: rebased onto upstream 1.2.0-arc.6.1 (official 1.2.0-beta.6), 429 commits behind, with no drop; the DTS-HD MA transcode kept every line, and the owner approved 20 changed lines of HLG to Dolby Vision; the fork's 64-bit update rule retired; a new commit keeps the loaded Trakt and Simkl history at start-up. Not yet checked on the Shield. | U1 | [log](docs/ROADMAP_LOG.md), PR #129 |
| 2026-12-13 | Q6.22 closed: the decoder module links FFmpeg 9.1 instead of n7.0.2; the DTS transcode stays bit-exact, the LFE of the 5.1 core is right, and no Dolby Vision code uses FFmpeg. | Q6 | [log](docs/ROADMAP_LOG.md), PR #127 |
| 2026-12-12 | Q6.20 closed: 5.1 AAC and FLAC go out as 5.1 DTS-HD MA, bit-exact, or stay PCM; the writer is dcaxll `f3cc38a` with unchanged mono and stereo output; the first title played on the HT-A9, the rest of the device check is Q6.21. | Q6 | [log](docs/ROADMAP_LOG.md), PR #126 |
| 2026-12-10 | DV8.8 closed: the player's badge row and the stats HUD's DV row show the CM version the TV gets for a Dolby Vision picture, and whether the box upgraded it to CM v4.0 with or without the manifest's look. | DV8 | [log](docs/ROADMAP_LOG.md), PR #125 |
| 2026-12-09 | DV8.6 closed: a labelled Profile 8.1 or converted Profile 7 MKV fetches its playback manifest during the CM v4.0 upgrade, and each matched frame gets the look on top of its own L1 and trims; the C9 check is DV8.7. | DV8 | [log](docs/ROADMAP_LOG.md), PR #124 |
| 2026-12-09 | DV8.5 closed: `libnuvio_rpu.so` can write a manifest shot's look into an upgraded CM v2.9 RPU (colorist L1 kept, the look's lift as L3, its L8 on the copied trim); playback wiring is DV8.6. | DV8 | [log](docs/ROADMAP_LOG.md), PR #123 |
| 2026-12-08 | Q6.17 closed: mono and stereo FLAC take the DTS-HD MA transcode too (bit for bit at 48 kHz), and the DTS-HD MA writer is dcaxll `7516511` with unchanged AAC output; the device check is Q6.18. | Q6 | [log](docs/ROADMAP_LOG.md), PR #118 |
| 2026-12-07 | DV8.3 closed: the CM v4.0 upgrade checks an RPU before the library reads it, takes RPU NALs with a layer id, decides L9 per track at track init so a resume and a start agree, and logs its counts when a title closes. | DV8 | [log](docs/ROADMAP_LOG.md), PR #117 |
| 2026-12-07 | DV8.1 closed: Dolby Vision MKV titles with only CM v2.9 metadata get the CM v4.0 extension during playback, on by default, with switches for L9 and the two L8 trim groups; the owner's A/B on the C9 is DV8.2. | DV8 | [log](docs/ROADMAP_LOG.md), PR #116 |
| 2026-12-05 | U1.23 closed: the Shield APK builds on Modal by default, about 16 min for a debug build; `--github` keeps the build repo as the fallback. | U1 | [log](docs/ROADMAP_LOG.md), PR #114 |
| 2026-12-04 | U1.18 closed: the fork's 453 commits are 36 commits by feature with the same tree; both protected features keep their lines, and the old history is under the tag `fold/2026-12-04/old-perf`. | U1 | [log](docs/ROADMAP_LOG.md), PR #111 |
| 2026-12-03 | U1.5: rebased onto upstream 1.2.0-arc.4 (official 1.2.0-beta.4), 646 commits behind; both protected features verified line by line and checked on the Shield; two flaky upstream tests fixed; the Nvidia keeps for the switch-back and trailers landed in PR #108. | U1 | [log](docs/ROADMAP_LOG.md), PR #109 |
| 2026-11-29 | DV4.13 closed: the player setting "HDR10 from a manifest", off by default, turns HDR10 manifests on and survives a reboot; the debug switch still wins when set. | DV4 | [log](docs/ROADMAP_LOG.md), PR #106 |
| 2026-11-28 | Q2.1 closed: a start planned while the switch-back after Stop is still on its way waits up to 4 s for the display to reach it, so a quick re-entry at the same frame rate no longer keeps the UI rate. | Q2 | [log](docs/ROADMAP_LOG.md), PR #104 |
| 2026-11-28 | M1.3 closed: the cloud benchmark build of this branch installs beside the daily test build and passes all five M1 UI journeys on the Shield. | M1 | [log](docs/ROADMAP_LOG.md), PR #103 |
| 2026-11-26 | R2.3 closed: upstream's Frame Rate Matching "On - start only" already keeps the content frame rate after playback and is saved per profile, so the fork adds no setting (owner). | R2 | [log](docs/ROADMAP_LOG.md), PR #102 |
| 2026-11-25 | Q5.8 closed: the Dolby Vision UHD remux that filled the Java heap on 2026-11-17 kept it at 171–218 MB for 10 minutes on HEAD, without and with the frame-gap capture; the cause is not named, and the 2026-11-18 sync is the likely fix. | Q5 | [log](docs/ROADMAP_LOG.md), PR #100 |
| 2026-11-20 | M1.5 closed: `shield_measure.py ui` compares a screencap after each journey with the start and stops when a journey ends elsewhere, so a Home that does not fit a journey is refused instead of measured wrongly. | M1 | [log](docs/ROADMAP_LOG.md), PR #98 |
| 2026-11-19 | U1.5: rebased onto upstream 1.2.0-arc.3 (official 1.2.0-beta.2); the Nvidia mpv direct-decoding default was retired because upstream asks for direct MediaCodec on every box; both protected features kept every line; a new CI commit runs upstream's baseline on the candidate's 1 GB test heap. | U1 | [log](docs/ROADMAP_LOG.md), PR #95 |
| 2026-11-18 | D1.5 closed: `ContinueWithoutAccountTest` waits until `AuthManager`'s session collector has handled `Initializing`, so its `Loading` write can no longer land after the test's `SignedOut`. | D1 | [log](docs/ROADMAP_LOG.md), PR #94 |
| 2026-11-18 | DV4.10 closed: with `debug.nuvio.dv_manifest_hdr10` on, an HDR10 track with a matching 8.1 manifest plays as Dolby Vision with per-shot L1 and a static 8.1 RPU from MaxCLL and MaxFALL as its fallback; without a manifest it stays native. | DV4 | [log](docs/ROADMAP_LOG.md), PR #93 |
| 2026-11-17 | R2.5 closed: a new player restores the UI mode only once its settings load, so its default OFF no longer switches the TV back before the real setting is read; a player closed before that still switches back. | R2 | [log](docs/ROADMAP_LOG.md), PR #91 |
| 2026-11-17 | Q6.6 closed: the playback issue report gets no `transcodeAacToDts` field (owner). | Q6 | [log](docs/ROADMAP_LOG.md) |
| 2026-11-16 | D1.1 closed: `audio_tunneled_sub` is translated in pt, sr and zh, so every locale has it. | D1 | [log](docs/ROADMAP_LOG.md), PR #86 |
| 2026-11-16 | M3.2 closed: `STHRESH` is logged only on API 31 and up, where the start threshold applies. | M3 | [log](docs/ROADMAP_LOG.md), PR #84 |
| 2026-11-16 | Q4.2 closed: while HDR video is locked to Fit, the aspect toggle shows "Fit (HDR)" and neither cycles nor saves the mode. | Q4 | [log](docs/ROADMAP_LOG.md), PR #83 |
| 2026-11-16 | Q1.1 closed: the passthrough sink logs "HBR DIRECT" when the packer is off by design, `MKV_RESYNC` gives the bytes skipped and the landing Cluster's time, and a sink discontinuity gives the time since the last seek. | Q1 | [log](docs/ROADMAP_LOG.md), PR #81 |
| 2026-11-16 | Q2.3 closed: on Nvidia the track-AFR deadline has a 2 s margin (9.6 s at the 600 ms floor), so it no longer runs out during the settle wait; other boxes keep 1 s. | Q2 | [log](docs/ROADMAP_LOG.md), PR #80 |
| 2026-11-16 | U1.5: rebased onto upstream 1.2.0-arc.1 (official 1.2.0-beta.1); the Nvidia 300 MB image cache tier was retired because upstream gives 500 MB; both protected features kept every line; the Nvidia exact-first gate now sits beside upstream's new "Allow 25 and 30 Hz" setting. | U1, Q2 | [log](docs/ROADMAP_LOG.md), PR #79 |
| 2026-11-15 | R2.2 closed: any new player cancels a pending switch-back after Stop, not only one that plans a display mode; R2.5 follows up on the review finding in `PlayerScreen`. | R2 | [log](docs/ROADMAP_LOG.md), PR #75 |
| 2026-11-15 | DV3.5 closed: with Tracks behind the Clusters, the Tracks read again at the file's end keep frame 0's Cluster, so a seek back gets its scene refresh. | DV3 | [log](docs/ROADMAP_LOG.md), PR #74 |
| 2026-11-15 | R3.2 and R3.3 dropped by the owner: they save and check progress on the mpv pause, and the owner uses only ExoPlayer. | R3 | [log](docs/ROADMAP_LOG.md) |
| 2026-11-15 | Q2.8 closed: on Nvidia, 25 and 29.97/30 fps titles take the exact refresh rate before the doubled one, with `afr_exact_first` as the revert switch; other boxes keep upstream's doubled-rate order. | Q2 | [log](docs/ROADMAP_LOG.md), PR #70 |
| 2026-11-15 | U1.5: rebased onto upstream 1.1.0-arc.4 with no drop; both protected features kept every line; the Nvidia 0.6 s settle hold is now the floor of upstream's new settle wait; upstream's 25p → 50 Hz order was taken, and Q2.8 adds an Nvidia exact-first gate. | U1, Q2 | [log](docs/ROADMAP_LOG.md), PR #69 |
| 2026-11-14 | Roadmap review: the north star names the Shield → HT-A9 → C9 chain and the conversions are ranked in Priorities; Q5 moves to the top; a PC is an accepted dependency, so only idle analysis (T2) stays scheduled on the Shield; the Shield reports Vulkan 1.1.178 with compute and the AHardwareBuffer import; DV4.10 to DV4.12 and U1.17 added; upstream pull requests deferred. | all | [log](docs/ROADMAP_LOG.md), PR #67 |
| 2026-11-14 | Q2.2 closed: while a track-AFR switch has audio and video off, the both-off selection no longer clears `isHdrVideo` or `tunnelingApplied` in the player UI state. | Q2 | [log](docs/ROADMAP_LOG.md), PR #66 |
| 2026-11-13 | R2.1 closed: on Nvidia a finishing, destroyed or detached activity skips the switch-back after Stop and clears the saved mode; other devices still restore at once. | R2 | [log](docs/ROADMAP_LOG.md), PR #65 |
| 2026-11-12 | U1.5: rebased onto upstream 1.1.0-arc.2 (official 1.1.0) with no drop; both protected features kept every line; new fork commits keep both AAC-to-DTS transcodes on their proven paths, give local Shield builds a version above the installed one and index the fork's settings rows for search. | U1 | [log](docs/ROADMAP_LOG.md), PR #62 |
| 2026-11-10 | DV4.9 closed (owner): a full-length HLG WEB-DL episode streamed through AIOStreams, its manifest made on the PC from a dashboard job and served by the subtitles add-on, plays as 8.4 with every AU from the manifest (21151 on the first run, 14707 on a resume, 0 from the fallback), fetched in 639–733 ms; seeks and the resume kept it; 2 single drops only while scrubbing fast. | DV4 | [log](docs/ROADMAP_LOG.md) |
| 2026-11-08 | DV4.8 closed: the manifest folder is a saved player setting with `https://subs.m4ntic.tech/dv/` as its default; after a Shield reboot the toggle stayed on and the next HLG playback took the folder from the setting and fetched its lookup (404, no manifest made yet). | DV4 | [log](docs/ROADMAP_LOG.md), PR #58, PR #59 |
| 2026-11-07 | DV4.5 closed (owner): a plain HLG cut with a `mkvdovi manifest` served from a LAN folder plays as 8.4 with all 1526 AUs from the manifest; the dumped RPUs equal `mkvdovi`'s 8.4 file from the same source, no dropped frames, and the owner preferred it to static L1 (G-E). | DV4 | [log](docs/ROADMAP_LOG.md), PR #55 |
| 2026-11-07 | M3.3 closed: the 10 s `BUFFER:` line logs the video renderer's dropped, max consecutive dropped and skipped counts, with a `counterScope` that changes when a new renderer restarts them, so single drops reach logcat. | M3 | [log](docs/ROADMAP_LOG.md), PR #54 |
| 2026-11-06 | DV1.8 closed (owner): the 8.4 bt2100 file from HLG and the 8.1 file from HDR10+, both made by `mkvdovi`, played through Nuvio with the RPU dump on; every dumped RPU equals the file's at the same PTS from the start, after seeks and on a resume, Dolby Vision with neutral colour on the TV. No `mkvdovi` HDR10 file or L1-only variants were made. | DV1 | [log](docs/ROADMAP_LOG.md), PR #53 |
| 2026-11-06 | DV4.1 closed: converted HLG tracks take per-shot L1 from the file's playback manifest, found by `lookup_key` on the folder `debug.nuvio.dv_manifest_url` names; a rejection keeps the static RPU for the rest of the playback. | DV4 | [log](docs/ROADMAP_LOG.md), PR #52 |
| 2026-11-06 | DV4.4 closed: hdr-analyze P15.3 writes the playback manifest (`mkvdovi manifest`), its gate passed there; the `RPU.bin` import (P15.4) stays deferred. | DV4 | [log](docs/ROADMAP_LOG.md), hdr-analyze PR #96 |
| 2026-11-06 | DV4.7 closed: `TrackRpus.next` gets each AU's raw Matroska ticks, lace count and decode index; a provider switch inside a shot refreshes the first fallback picture on screen, also when the rejected AU is a future reference. | DV4 | [log](docs/ROADMAP_LOG.md), PR #51 |
| 2026-11-05 | DV4.6 closed: `libnuvio_rpu.so` pins hdr-analyze `eb727a0` (P15.2) and exposes the manifest parser, the source, track and composer checks, the manifest's builder and the AU matcher over JNI; `PlaybackManifestSession` owns one playback's handles. | DV4 | [log](docs/ROADMAP_LOG.md), PR #50 |
| 2026-11-04 | U1.5: rebased onto upstream 1.1.0-nt.10 (official 1.1.0-beta.10) with no drop; both protected features kept every line; a new test commit mocks `TextUtils` in the HLG SEI tests, which upstream's new SEI peek logs through. | U1 | [log](docs/ROADMAP_LOG.md), PR #47 |
| 2026-11-04 | M1.2 closed: a Shield dry run of the merged `shield_measure.py` measured cold start, five UI journeys and playback with seeks; the details journey opens a collection on this Home, which M1.5 now covers. | M1 | [log](docs/ROADMAP_LOG.md), PR #45 |
| 2026-11-03 | Q2.5 closed: the settle hold after an AFR mode switch is 600 ms on Nvidia; 600 and 1200 ms were both clean over three starts each, and 600 ms starts sooner. | Q2 | [log](docs/ROADMAP_LOG.md), PR #43 |
| 2026-11-03 | Q1.2 closed: "System passthrough" reads as off unless saved, so TrueHD and DTS-HD take the IEC61937 packer, which played clean where the platform path restarted DTS-HD after a pause. | Q1 | [log](docs/ROADMAP_LOG.md), PR #42 |
| 2026-11-03 | Q1.3 closed: the HT-A9 shows Dolby Atmos for E-AC3 JOC passthrough. Q1.2 and Q2.5 readings done: the packer and a 600 ms settle hold become the defaults on their own branches; Q2.6 and Q2.7 added. | Q1, Q2 | [log](docs/ROADMAP_LOG.md) |
| 2026-11-03 | U1.1 dropped by the owner (asking the upstream maintainer is not relevant); the "Merge into `main`" owner entry removed, since `main` mirrors upstream after U1.7. | U1 | [log](docs/ROADMAP_LOG.md) |
| 2026-11-03 | U1.5: rebased onto upstream 1.1.0-nt.9.2 with no drop; both protected features kept every line; upstream's new thumbnail swap lift reads `thumb_swap_room`, and `PLAYBACK_STARTED`'s `pausedAtFirstFrame` ignores a thumbnails hold. | U1, M1 | [log](docs/ROADMAP_LOG.md), PR #41 |
| 2026-11-02 | M1.1 closed: ExoPlayer logs `PLAYBACK_STARTED` once per playback, at the first real play after the first frame, with click and first-frame gaps, so a start held by AFR shows its wait. | M1 | [log](docs/ROADMAP_LOG.md), PR #40 |
| 2026-11-02 | U1.9 closed: CI on a pushed `sync/*` candidate runs upstream's baseline and fails on a new failure or an incomplete run; local builds run `protected-apk` with library origins. U1.12 tooling and the U1.15 triage workflow landed with their gates pending on the next sync. | U1 | [log](docs/ROADMAP_LOG.md), PR #36 |
| 2026-11-02 | U1.14 closed: behavioural tests now cover the IEC route key on a live source switch, `swapRoom` at every memory governor entry point (now a required argument), and a real-extractor file with Tracks behind the Clusters; each went red when its case was reverted. | U1 | [log](docs/ROADMAP_LOG.md), PR #35 |
| 2026-11-01 | DV3.4 closed: an HDR10+ title's static metadata comes from its SEI, its RPUs equal real `mkvdovi` on all 7231 compared frames, and the owner saw no large difference on the TV. | DV3 | [log](docs/ROADMAP_LOG.md), PR #37 |
| 2026-10-31 | Sync cost study: 136 min on 10-31, spent on reading and hand execution, not conflicts; syncs now follow settled batches, at least weekly; U1.10 held; U1.12 to U1.15 added. | U1 | [log](docs/ROADMAP_LOG.md) |
| 2026-10-31 | U1.5: rebased onto upstream 1.1.0-nt.9 with no drop; both protected features kept every line; `mdarcy` keeps refusing upstream's new small-box swap room; a new base commit gives the unit test JVM 1 GB of heap, because upstream's suite alone reaches 488 of 512 MB. | U1, Q5 | [log](docs/ROADMAP_LOG.md), PR #33 |
| 2026-10-31 | DV3.1 closed: an HDR10+ series plays as Dolby Vision 8.1 on the owner's TV, with an RPU in every AU and L1 equal to `dovi_tool` on all 6115 compared frames; DV3.4 added for the static metadata that this title states only in its SEI. | DV3 | [log](docs/ROADMAP_LOG.md), PR #30 |
| 2026-10-29 | DV3.1 code: a Matroska PQ track with HDR10+ in its hvcC or first AU converts to Dolby Vision 8.1, L1 from each AU's own HDR10+ SEI (`dovi_tool` parity, 16 fixtures byte for byte), the scene refresh in presentation order; plain HDR10 stays native; the setting becomes "Convert HLG and HDR10+ to Dolby Vision". Device gate open. | DV3 | [log](docs/ROADMAP_LOG.md), PR #30 |
| 2026-10-29 | U1.8: `/upstream-sync` gains a light tier that skips classify for a sync with at most 3 conflicts and nothing protected, blocked or both-sided in Tier 2 (a version bump allowed); `stop-check` aborts a light rebase that goes past those limits. | U1 | [log](docs/ROADMAP_LOG.md), PR #28 |
| 2026-10-29 | U1.6: a ruleset with a deploy-key bypass works on this personal repo; a cloud session cannot review a deployment (GitHub 403) but can push any branch, dispatch a workflow and merge a PR through REST; the clone is shallow; routines load `/upstream-sync`. | U1 | [log](docs/ROADMAP_LOG.md), issue #26 |
| 2026-10-27 | U1.5: rebased onto upstream 1.1.0-nt.8.2 with no drop and no new Nvidia gate; both protected features kept every line; a base-layer commit fixes a race in upstream's rate-gate test that failed on CI, and `/upstream-sync` verify gains `--allow-new` for such commits. | U1 | [log](docs/ROADMAP_LOG.md), PR #24 |
| 2026-10-26 | Resource check during 4K DV playback with the DTS-HD MA transcode: 19 % of the four CPU cores (transcode 19.5 % of one core), GPU on overlay and near idle, 49 °C; memory is the limit (SwapFree 31 MB, NvMap full), so a live second decode for DV5 has no room now. | DV5, Q6 | [log](docs/ROADMAP_LOG.md) |
| 2026-10-26 | U1.5: rebased onto upstream 1.1.0-nt.8.1 (official 1.1.0-beta.8); three fork commits dropped as upstream does the same; the AAC-to-DTS and HLG-to-Dolby-Vision work is now a protected feature that `/upstream-sync` checks line by line. | U1 | [log](docs/ROADMAP_LOG.md), PR #22 |
| 2026-10-26 | M2.1 shipped: `shield_snapshot.sh` and `shield_restore.sh` save the Shield's state before a device session and put it back after, writing a setting back only when the session named it; one round trip on the Shield ended clean with an empty diff. | M2 | [log](docs/ROADMAP_LOG.md), PR #21 |
| 2026-10-25 | DV2.11 shipped: a Matroska HEVC track whose hvcC carries no parameter sets (BBC broadcast HLG) takes its SPS and alternative-transfer SEI from the first AU before the formats are published, and a converted track gets the AU's parameter sets as its initialization data. | DV2 | [log](docs/ROADMAP_LOG.md), PR #20 |
| 2026-10-25 | DV2.10 shipped: HLG signalled only in the alternative-transfer SEI (BBC broadcast HLG) converts to Dolby Vision 8.4; the SEI is read from the hvcC at track init or from the first AU by the extractor's early scan before the formats are published, and every case the scan cannot read stays native with a log line. | DV2 | [log](docs/ROADMAP_LOG.md), PR #19 |
| 2026-10-24 | DV2.7 shipped: the Matroska extractor injects the static 8.4 RPU into every AU of a converted HLG track, scene refresh on frame 0 only, with the setting shown on Nvidia; PQ stays native until an 8.1 provider exists. | DV2 | [log](docs/ROADMAP_LOG.md), PR #17 |
| 2026-10-24 | DV2.8 shipped: the RPU debug dump at the video renderer (first N AUs after a start, seek or Format change, and every scene refresh) and `rpu_dump_to_bin.py`; DV2.9 added for the device checks. | DV2 | [log](docs/ROADMAP_LOG.md), PR #16 |
| 2026-10-24 | DV2.3 shipped: the signalling decision table for Matroska, Dolby Vision 8.1 from PQ and 8.4 from HLG at track init, behind a hidden setting, a per-playback gate and a native retry on a decoder failure. | DV2 | [log](docs/ROADMAP_LOG.md), PR #15 |
| 2026-10-23 | Appendix A hand-off check: stale references in `DESIGN.md` fixed; DV2.3 and DV2.7 say what they must settle; DV4.5 needs DV1.8. | DV1–DV4 | [log](docs/ROADMAP_LOG.md) |
| 2026-10-23 | DV2.2 shipped: `libnuvio_rpu.so`, a JNI `cdylib` over `dovi_rpu_builder` that renders static 8.1 and 8.4 RPUs, shot L1 RPUs and HDR10+ L1, byte-identical to hdr-analyze's fixtures. | DV2 | [log](docs/ROADMAP_LOG.md), PR #14 |
| 2026-10-23 | DV2.4 shipped: the HLG contract decides HLG for 8.4 from the Matroska Colour values and the SPS VUI at track init, and logs the alternative-transfer SEI. | DV2 | [log](docs/ROADMAP_LOG.md), PR #13 |
| 2026-10-23 | DV1.4 closed on the owner's eye check; DV2.1 done in hdr-analyze (E16.1); DV2.2 becomes a separate `cdylib` after a link test; DV1.8, DV2.7 and DV2.8 added. | DV1, DV2, DV3 | [log](docs/ROADMAP_LOG.md), hdr-analyze PR #67 |
| 2026-10-22 | Q6.1 and Q6.10 shipped: DTS-HD MA for mono and stereo AAC when the output lists DTS-HD, AARs built locally only. | Q6 | [log](docs/ROADMAP_LOG.md), PR #12 |
| 2026-10-21 | Q6 added and built on `feat/Q6-aac-dts`: AAC to DTS transcode, DTS 2.0 confirmed on the owner's HT-A9. | Q6 | [log](docs/ROADMAP_LOG.md), [design](docs/aac-to-dts/DESIGN.md) |
| 2026-10-21 | Q5 and M3.3 added from a live capture: 12 stutter events in 5 min, correlated with memory pressure. | Q5, M3 | [log](docs/ROADMAP_LOG.md) |
| 2026-10-20 | U1.5 made repeatable: two-layer branches, the daily drift issue and the `/upstream-sync` skill. | U1 | [log](docs/ROADMAP_LOG.md), PR #9 |
| 2026-10-20 | U1.5: rebased onto upstream 1.1.0-nt.7.3; the fork keeps its Shield settings where upstream changed them. | U1, Q1 | [log](docs/ROADMAP_LOG.md), PR #6 |
| 2026-10-19 | Appendix A: DV7 added for Profile 7 input, from AetherEngine's FEL design and hdr-analyze's FEL plan. | DV7 | [log](docs/ROADMAP_LOG.md) |
| 2026-10-18 | R1.3 and D1.2 deferred by the owner: ASS subtitles are not in use. | R1, D1 | [log](docs/ROADMAP_LOG.md) |
| 2026-10-18 | R1.2 closed unrun: the default it tested was reverted in R1.1; its session did not reproduce incident 02. | R1 | [log](docs/ROADMAP_LOG.md) |
| 2026-10-18 | R1.1: the Nvidia `opaque_window` default reverted; R1.2 did not reproduce incident 02 with it. | R1 | [log](docs/ROADMAP_LOG.md), PR #4 |
| 2026-10-16 | Appendix A: plan for on-device Dolby Vision conversion (HDR10+, HDR10, HLG), a separate track. | DV1–DV6 | [log](docs/ROADMAP_LOG.md) |
| 2026-10-16 | Upstream plan: principles for upstreamable work and the toolchain, U1 added, UI baselines on the `benchmark` build. | U1, M1 | [log](docs/ROADMAP_LOG.md) |
| 2026-10-15 | Roadmap created from the two assessments and the device report. | all | [log](docs/ROADMAP_LOG.md) |
| 2026-10-15 | Second assessment: incident 02 traced to be0ce8ec9; switch-back delay unproven; start, Stop and thumbnail findings. | R1, R2, Q1, S1–S3 | [log](docs/ROADMAP_LOG.md) |
| 2026-10-15 | First assessment: every Nvidia gate and switch matches the doc; AFR, defaults and backport findings. | Q1, Q2, E1, D1 | [log](docs/ROADMAP_LOG.md) |
| 2026-10-14 | Device report on SE 9.2.4: three playback scenarios, Home frame stats, incidents 01 and 02. | all | [log](docs/ROADMAP_LOG.md) |

## Development principles

- **Regressions first.** A defect this branch introduced comes before any improvement.
- **No claim without a number.** A speed or quality claim cites an M1 measurement on the Shield, and for
  the UI the upstream app on the same journeys. "Feels faster" is not a gate.
- **What the owner sees and hears decides the order.** After regressions and baselines, the largest
  change to picture, sound or UI response comes next.
- **Nvidia changes stay gated and revertible.** Each Nvidia default is gated by `DeviceProfile`, yields
  to a saved setting where one exists, has a `debug.nuvio.*` revert switch and a row in
  [`docs/shield-todo.md`](docs/shield-todo.md).
- **Small commits.** One finding per commit where possible. The AFR work is split into reviewable
  commits. A step that changes a default gets its own branch.
- **No backport without a symptom.** A Media3 class is rebuilt only when the device logs show the
  problem it fixes.
- **Device safety.** Every device session follows [M2](#m2-device-safety-protocol). The Shield is in
  daily use.
- **Upstreamable by default.** The Shield work is written so that it can reach the upstream fork
  (`ysosrs123/NuvioTV-Fork`) as pull requests; the pull requests themselves are deferred (U1, 2026-11-14). A change is Nvidia-gated, revertible and tested, or
  it states why it applies to every device. Commits that only make sense in this fork (README,
  CONTRIBUTING, CI tweaks, this roadmap, the Claude skill, the Shield docs) start their subject with
  `fork:` so they are easy to leave out. See [U1](#u1-upstream-pull-requests).
- **Stay on upstream's toolchain.** JDK 17 (as in CI), Gradle 8.13, AGP 8.13.2, Kotlin 2.3.0, JVM target
  11. A newer build toolchain gives the Shield nothing at runtime and makes every upstream pull request
  conflict in the build files. Runtime libraries (Media3, Compose, TV Material) change only as a
  measured experiment in their own pull request.
- **Measure the UI on a release-like build.** The CI debug APK is not minified and runs without the
  baseline profile, so it is slower than what users get. UI numbers come from the `benchmark` build type
  (release settings, debug key); debug builds serve playback and log checks.

## Priorities

Order (owner, 2026-11-14; first set 2026-10-15; the stutter priority ended 2026-12-22): the
baselines every later claim needs and the safety of every Stop; then the owner's goals, sound before
picture because a wrong passthrough path is invisible until measured; then latency and the UI. The
conversions are ranked here since 2026-11-14, by step ID. A step that no entry names is not scheduled:
today that is analysis on the Shield during playback (T3: DV1.3, DV1.7, DV2.6, DV5.2, DV5.4, DV5.5,
DV5.7, DV5.9, DV5.10, DV5.12), which the owner keeps parked (2026-12-22), and the FEL provider DV7.8,
which waits for hdr-analyze.

**Focus (set 2026-12-22):** U1.5, M2.2, Q1.5, Q1.7, Q6.3, Q6.11, Q6.18, Q6.21, Q6.23; sync first, because upstream rewrote the audio path, then one HT-A9 session on that build.

1. **Device safety and baselines** (M2, M1). Outcome: every speed or smoothness claim can be checked
   against a measured table for this app and the upstream app, and a test session leaves the Shield as it
   was. Gate: baseline tables for this app and the upstream app in the log.
2. **Switch-back safety and AFR plan** (R2, Q2). Outcome: stopping a title never hangs the Shield, and
   every title starts and stays at its own frame rate, also right after another title. Gate: the
   mitigation ships; the re-entry test passes.
3. **Passthrough and transcode correctness** (Q1, Q6). Outcome: TrueHD, DTS-HD MA and Atmos reach the
   HT-A9 unchanged through seeks, pauses and input switches, and stereo AAC arrives as DTS-HD MA in sync.
   Gate: AVR readings recorded for TrueHD, DTS-HD MA and E-AC3; the `hbr_iec` default decided; the open Q6
   checks closed.
4. **Dolby Vision from a manifest** (DV4.17, DV4.18, DV4.19, DV4.11).
   Outcome: on Shield Pro the owner can verify a prepared HLG grade and compare it with measured
   playback on the C9. Gate: DV4.19 for HLG, or DV4.17 if the owner accepts measured L1 after a negative
   trial. Finish the separate HDR10 RPU comparison in DV4.11.
5. **Start and Stop latency** (S1, S3). Outcome: a title starts sooner after the click, and Stop returns
   to the UI without a freeze. Gate: click → playing and the Stop stall beat the M1 baseline.
6. **Seek and thumbnails** (S2). Outcome: seek thumbnails cost no dropped frames and no noticeable CPU or
   memory while a 4K remux plays, and they never hold up a seek. Gate: CPU, native heap and drops with
   thumbnails on within the S2 tolerance of thumbnails off. The measured 43 % CPU load comes before UI
   tuning.
7. **Small correctness fixes** (R3). Outcome: if the saved settings are ever lost or corrupt, the Shield
   still gets its Nvidia player defaults. Gate: unit tests.
8. **Conversion correctness** (DV3.2, DV3.3, DV2.9, DV7.1, DV7.2, DV7.3, DV7.4, DV7.5, DV7.6,
   DV7.7). Outcome: converted Dolby Vision is right from the first frame and after every seek, and a
   damaged Profile 7 title falls back instead of crashing the app. Gate: the HLG static session finished
   and no libdovi abort path reachable from a Profile 7 title.
9. **UI frames and navigation** (S4). Outcome: Home and navigation answer every key press without
    dropped frames, at least as smoothly as the upstream app, at the refresh rate the owner chose. Gate:
    the M1 journeys beat the baseline and the upstream app at the chosen refresh rate.
10. **Frame pacing, listener leak, decode-path bugs** (Q3, Q4, Q5). Outcome: video frames arrive evenly,
    playing many titles in a row leaks nothing, and the TV shows the right Dolby Vision mode for each
    profile.
11. **Media3 backports** (E1), only on a symptom; the ready grace is startable. Outcome: starts and seeks
    show no brief false buffering, and other engine fixes come in only when the Shield's logs show the
    problem they fix.
12. **Manifest reach** (DV4.22, DV4.12, DV4.2, DV4.3, DV1.1, DV5.1). Playback while the title's
    metadata is still made (DV4.22), the per-shot curve in the manifest (DV4.12) and the live
    server for a title no manifest was made for (DV4.2, DV4.3, with the renderer replacement). Outcome: a
    title nobody prepared a manifest for still gets per-shot Dolby Vision from a PC on the LAN, and
    prepared manifests carry each shot's tone curve. Gate: each step's own.
13. **Analysis on the Shield while idle, T2** (DV1.2, DV1.5, DV1.6, DV2.5, DV5.11, DV5.3, DV5.8, DV5.6). It buys independence from the PC, nothing else, so it comes after the manifest path. Outcome: the
    Shield prepares the next episode's Dolby Vision metadata by itself while idle, so per-shot Dolby
    Vision works without the PC. Gate: DV5.6.
14. **Diagnostics and docs** (M3, D1). Outcome: the HUD shows audio stalls, and a test fails only for a
    real reason, never by chance.
15. **Upstream** (U1). The sync (U1.5) runs whenever the drift issue says a batch is due; its cost steps
    follow. Upstream pull requests are deferred. Outcome: the fork is never more than a week behind
    upstream, and each sync costs less of the owner's time.

## Reliability

### R1: incident 02, letterbox bars show the previous screen

- **Status:** Deferred (owner, 2026-10-18). The `opaque_window` default is reverted (R1.1, PR #4), so the window background
  and True black bars match upstream. The device check of 2026-10-18 did not reproduce incident 02 with that
  default (black bars, no stale pixels; see the log), so the cause below is not confirmed. Findings W1–W5.
- be0ce8ec9 set a black window background in `MainActivity.onCreate` (`MainActivity.kt:407`), before
  the window is attached, so the renderer is created opaque and never clears. When the player switches
  the window to transparent for true black bars, the bar areas keep old pixels. The default never made
  the app layer opaque to the compositor either: once a SurfaceView has attached, the window format is
  forced to TRANSLUCENT (Home showed `isOpaque=0`). Nothing outside the commit reads `opaque_window`.
- Deferred (owner, 2026-10-18: ASS subtitles are not in use): R1.3, two 2.40:1 titles with True black
  bars on, started from the detail page, with ASS subtitles on the canvas overlay and on Overlay OpenGL.
  Gate: black bars, one subtitle line, no CLIENT composition in `dumpsys SurfaceFlinger`. Runs on a build
  with R1.1. Restore it as a `[device][new-build]` step when ASS subtitles come into use.

### R2: switch-back after Stop (incident 01)

- **Status:** Done, no step is open ([log](docs/ROADMAP_LOG.md)). Nvidia starts with "On start", which makes no
  switch at Stop; "On start/stop" keeps the unproven 750 ms delay. Findings H1–H5, H7, B2, B3.
  The item stays as the reason for that default, which the code cites.
- In the incident the video layer was already gone when the switch-back hung; HDCP read failures had
  started right after the switch-in. Of the strategies weighed, only skipping the switch-back removes the
  mode set at Stop (H4). A clean run of 30 Stops cannot tell the delay from no delay (H5).
- Deferred: reading logcat for the HDCP failure as a leading sign (H3); it needs `READ_LOGS` granted over
  adb and is only worth it if a Stop hangs again.

### R3: small correctness fixes

- **Status:** Open. Finding A-M3; A-M7 (mpv) dropped.
- [R3.1][desk] Make the four `PlayerSettings` data-class defaults Nvidia-aware, the way `libassRenderType` was
  until the sync of 2026-10-26 made it inert (a `default…()` function with a `debug.nuvio.*` switch) (`PlayerSettingsDataStore.kt:263, 307, 309, 311`); the corrupt-store fallback at `:1418` uses them. Gate:
  unit test on a Nvidia profile.
- Dropped by the owner on 2026-11-15: R3.2 and R3.3, the mpv progress save and its CEC check. The owner
  uses only ExoPlayer ([log](docs/ROADMAP_LOG.md)).

## Playback quality

### Q1: audio passthrough correctness

- **Status:** Partial. Q1.1 to Q1.4 and Q1.6 are done: the packer is the TrueHD/DTS-HD default, the
  log lines name their cause, the ×2 buffer cap stays, and upstream detects E-AC3 Atmos (PRs #42, #81, #136,
  #137, see the log). Q1.5 and Q1.7 are open. Findings A6, D2, D3.
- [Q1.5][device][owner] TrueHD stress: 20 seeks and 10 pause/resume cycles, then switch the AVR input away and
  back (D2, D3). Gate: no mute, no crash, sound returns without a restart; otherwise a re-prepare step is
  added here.
- [Q1.7][device][new-build] The HUD shows Atmos on an E-AC3 JOC stream: its audio row reads "E-AC3 JOC"
  (Q1.6). Since the sync of 2026-12-27 E-AC-3 takes the own IEC track, so Q1.3's reading of the HT-A9 no longer
  covers it. Gate: a screenshot of that label in the log, and the HT-A9 shows Atmos through a pause and a seek; if
  not, compare with `debug.nuvio.iec.dolby` `off`. Needs: Q1.6.

### Q2: AFR plan and settle correctness

- **Status:** Partial. Q2.5, Q2.2, Q2.8, Q2.3, Q2.1 and Q2.7 are done: settle floor, kept flags, exact rates
  first, deadline margin, a start waits for an in-flight switch-back, and what the pre-start hold delays
  ([log](docs/ROADMAP_LOG.md)). Open: Q2.4, Q2.6. Findings B4, D1, D5.
- [Q2.4][device][new-build] Re-entry: Stop a title whose rate differs from the UI mode, then start another of
  the same rate while the restore to the UI mode is issued but not yet reached. Gate: the new title plays at
  its own rate. Needs: Q2.1.
- [Q2.6][device][new-build] A 24.000 fps title stays at 23.976 Hz: on 2026-11-03 AFR picked 24.000002 Hz,
  then logged "stabilized at 23.976025Hz (modeId=21)" and played there. Find whether the Shield refused the
  mode or the plan lost it. Gate: the cause in the log; a fix step added if the app is at fault.

### Q3: frame pacing and display-listener leak

- **Status:** Open. Findings H6, C2, C4.
- SurfaceFlinger logged "Timestamp … seems implausible" on every frame of the HEVC and native DV runs
  and never on the run whose mode switch came before the codec started.
- [Q3.1][device] `render_trace 1`, check `releaseInMs` is 0–50 ms while the warning shows; then the same title
  with `afr_quiesce_av 1`. Gate: the live mode switch confirmed or ruled out as the trigger.
- [Q3.2][device][new-build] On a `-Pdebuggable=true` build installed beside the CI build with its own suffix
  (`-PnuvioAppIdSuffix=.shielddbg`; heap dumps only, never timings): `am dumpheap` after 3 playbacks and find
  the owner of each `DisplayListenerDelegate`. Gate: owner identified.
- [Q3.3][desk] Patch `VideoFrameReleaseHelper$DisplayHelper` (already in the rebuilt set) with an idempotent
  unregister, and fold in cb0d86f25f (no `Surface.setFrameRate` on an invalid surface). Gate: the AAR rebuild
  recipe reproduces the unchanged classes; unit tests green. Needs: Q3.2.
- [Q3.4][device][new-build] Five playbacks on the patched build. Gate: no "Handler on a dead thread" lines;
  the listener count stays flat. Needs: Q3.3.
- Deferred: building the player while the preflight mode switch settles (P-03). `prepare()` can render
  through a live codec, the suspected timestamp trigger.

### Q4: decode-path bugs

- **Status:** Partial. Q4.2 is done: an aspect toggle on HDR video locked to Fit shows "Fit (HDR)" and
  saves nothing (PR #83, see the log). Q4.1 and Q4.3–Q4.5 are open. Findings A-M2, D7, D8.
- [Q4.1][desk] The Dolby Vision 7 flag is set from the setting and the probe without a content check, so an
  HDR10 file logs `dv7dovi=true` and runs the DV extractor factory
  (`PlayerRuntimeControllerInitialization.kt:746-747`). Require a DV7 track. Gate: unit test.
- [Q4.3][device] `async_codec` 0 against 1 on a 4K60 title: dropped frames with thumbnails on. Gate: numbers
  in the log; default kept or reverted.
- [Q4.4][device] A high-bitrate DV remux with Atmos over Wi-Fi and over Ethernet (D7). Gate: rebuffers and
  drops recorded.
- [Q4.5][device][owner] Dolby Vision signalling: read the TV's info screen for a profile 5 and a profile 8
  title (DV mode and, where shown, the signal format) against the hwcomposer mode name in logcat (D8). Gate:
  readings in the log.

### Q5: memory pressure and frame skips

- **Status:** Partial. The stutter no longer shows (Q5.2), and the owner dropped the buffer changes Q5.3–Q5.5
  and their check Q5.7 on 2026-12-22 ([log](docs/ROADMAP_LOG.md)). Open: Q5.6.
- [Q5.6][device][new-build] Find the large-object churn (17–27 MB of large objects freed per GC, every 3–6 s
  during playback).
  - Use a `.shielddbg` debuggable build, heap dumps or allocation tracking only (M2).
  - First suspects: the per-access-unit copy in `IecPassthroughAudioSink.kt:1059` and the 8-frame burst
    pool (`:1177`).
  - Gate: allocation sites named in the log.

### Q6: Transcode AAC to DTS

- **Status:** Partial. A per-profile setting, default off, sends mono, stereo and (since Q6.20, log) 5.1 AAC and
  FLAC to the owner's HT-A9 and its Neural:X upmixer as DTS-HD MA; the rest of the device checks is open.
- **What it does:** DTS-HD Master Audio (DTS core + lossless XLL) when the output lists DTS-HD. Without it, mono and
  stereo take the DTS core (FFmpeg `dca`, 48 kHz, 1509 kbit/s), else PCM, and 5.1 stays PCM. Design, evidence,
  measurements, review findings and build steps: [`docs/aac-to-dts/DESIGN.md`](docs/aac-to-dts/DESIGN.md) and, for
  DTS-HD MA, [`docs/aac-to-dts/DTSHD_PORT.md`](docs/aac-to-dts/DTSHD_PORT.md).
  - MediaCodec declines such tracks while the sink can play DTS, so the FFmpeg renderer takes them.
  - The resampler (44.1 → 48 kHz) is tuned against soxr precision 28 (images ≤ −130 dB, 4.1× default CPU).
  - The lossless layer comes from our own XLL writer `dcaxll` (LGPL-2.1-or-later, `~/Documents/GitHub/dts-hdma`),
    vendored in `ffmpeg-decoder-downmix/src/main/jni/dcaxll/`. Mono goes out as dual-mono stereo. The core
    is aligned to its input (one 512-sample unit of lookahead); a refused DTS-HD track steps down to the
    core, then to PCM, and is never learned as a denial of real DTS.
  - The branch also carries AC-3 transcode fixes (frame count per buffer, end-of-stream flush, output
    timestamps, priming) and the first decoder AAR built from `ffmpeg-decoder-downmix`.
  - Since 2026-10-22 APKs and AARs are built locally only (PR #11). `app/libs` keeps the DTS-core AAR of
    2026-10-21; DTS-HD MA needs a build with the local module (DESIGN.md §8). The app reaches the new
    renderer API by reflection, so it runs on the core with the committed AAR.
  - 2026-10-21: the owner heard DTS 2.0 on the HT-A9 from a 48 kHz AAC 2.0 title (DIRECT `AUDIO_FORMAT_DTS`).
  - 2026-10-22: the HT-A9 shows DTS-HD MA for a 48 kHz AAC 2.0 title; the log and AudioFlinger agree
    (stereo kept, DIRECT `AUDIO_FORMAT_DTS_HD`, 2 channels; decoder thread about 20 % of one core).
  - After the merge, delete the CI-only branch `ci/Q6-ffmpeg-aar` on the fork (it holds no DTS-HD code).
- [Q6.3][device][owner][new-build] Sync and controls: a flash-and-beep clip as DTS against PCM (offset
  within 20 ms), 20 seeks, pause/resume, speed 1.25x (PCM) and back (DTS) in both decoder modes, play to
  the end, resume at 30 min, track switch AAC 2.0 ↔ E-AC3 5.1 ↔ AAC 5.1, Bluetooth during playback.
  Gate: results in the log, no `UnexpectedDiscontinuity` or `audioSinkError`. Needs: Q6.1.
- [Q6.4][device][new-build] Regression of Force AC-3 and denied-codec AC-3 on the module-built AAR.
  Gate: AC-3 output, sync and HUD as before. Needs: Q6.1.
- [Q6.5][device][new-build] CPU of the decoder thread for 44.1 kHz AAC with the tuned resampler
  (`top -H`). Gate: number in the log. Needs: Q6.1.
- [Q6.8][desk] Extend the FFmpeg-first decoder re-creation (`PlayerRuntimeControllerDtsTranscode.kt`) to
  Force AC-3 and denied-codec AC-3. Gate: unit test of the decision helper.
- [Q6.9][desk] `ffmpeg_jni.cc` compiles without warnings at `-Wall -Wextra`. Gate: build log.
- [Q6.11][device][owner][new-build] DTS-HD MA on both routes (System passthrough on and off) for 48 kHz and
  44.1 kHz AAC 2.0, mono (dual mono, level against the old mono core) and HE-AACv2; seeks, pause, the end
  of a title, HDMI replug. Gate: log `DTS-HD MA transcode:` line, DIRECT `AUDIO_FORMAT_DTS_HD`, the HUD
  names the DTS-HD MA transcode, the HT-A9 shows DTS-HD MA. 48 kHz AAC 2.0 on the platform route confirmed
  2026-10-22. Needs: Q6.10.
- [Q6.12][device][new-build] Fallback chain: `settings put global nuvio_fault_reject_mime audio/vnd.dts.hd`
  gives `aac_dts_step_down step=HD_OFF` and the core; rejecting `audio/vnd.dts` too gives PCM; delete the
  setting after. Gate: the log lines. Needs: Q6.10.
- [Q6.13][device][new-build] Review finding F2 of PR #12 (NEEDS-HUMAN): with MediaCodec first, AAC that the
  platform decoder cannot take (the Shield's `c2.android.aac.decoder` stops at 48 kHz, so 64–96 kHz AAC)
  stays on FFmpeg; a speed change to 1.25x then leaves its DTS decoder running, because
  `dtsTranscodeNeedsDecoderRecreate` assumes MediaCodec takes the track (`PlayerRuntimeControllerDtsTranscode.kt:86`,
  test `DtsTranscodeDecoderRecreateTest.mediaCodecFirst_onlyBetweenHdAndCore`). Play a 96 kHz AAC 2.0 file
  with MediaCodec first, switch to 1.25x and back. Gate: the log shows PCM at 1.25x and DTS again at 1x;
  if not, decide the fix (re-create when FFmpeg keeps the track, asking MediaCodec's renderer whether it
  handles the source). Needs: Q6.10.
- Three edge cases from the silent-break check of the sync of 2026-12-02 (low confidence, none a regression; the
  owner ranks them):
- [Q6.14][desk] A refused real bitstream track puts its stream URL in `pcmFallbackStreamUrls`
  (`PlayerRuntimeControllerErrorRecovery.kt:461`), so the stream starts as PCM for the rest of the session and
  the AAC-to-DTS transcode of its AAC tracks stays off too. Gate: a unit test that shows what a later AAC track of
  that stream gets, then a decision.
- [Q6.15][desk] In safe-audio mode a transient DTS refusal steps down without the same-configuration retry
  (`AudioInitPcmRule.sameOutputRetryAllowed`). Gate: a unit test of the order, then a decision.
- [Q6.16][desk] Upstream's stuck-output fallback (`tryStuckAudioSinkPcmFallback`,
  `PlayerRuntimeControllerErrorRecovery.kt:577`) goes straight to PCM on a DTS transcode stream, skipping the
  DTS-HD MA to DTS core step of `tryAacToDtsStepDown`. Gate: a unit test, then a decision whether the core step
  comes first.
- [Q6.18][device][owner][new-build] A FLAC 2.0 title (44.1 or 48 kHz) and a 96 kHz FLAC with the setting on:
  seeks, pause, the end of a title. Gate: the HT-A9 shows DTS-HD MA, the HUD names the DTS-HD MA transcode,
  no `audioSinkError` in the log. Needs: Q6.17.
- [Q6.21][device][owner][new-build] The rest of the 5.1 check: one AAC and one FLAC title, the channel test file
  `dcaxll_51_chid_video.mkv` (every channel from its own speaker, LFE included), seeks, pause, the end of a title,
  and a switch between a 5.1 and a 2.0 track. Gate: the HT-A9 shows DTS-HD MA 5.1, no `audioSinkError`, no repeated
  underruns. One 48 kHz 5.1 title played flawlessly on 2026-12-12 (DESIGN.md §11).
- [Q6.23][device][owner] Play `dcaxll_stereo_tones_lpc_video.mkv` from `dts-hdma/out/hw-test/with-video/` on the
  HT-A9. Gate: the HT-A9 shows DTS-HD MA and the tones are heard; the reading is in the log.
- [Q6.19][desk] Turn on adaptive prediction (`max_adapt_order` 15 in `dtshd_stage.c`). It roughly halves the XLL bit
  rate of decoded AAC; the audio stays lossless either way. Gate: host test bit-exact with the option on, then
  Q6.11 on the device. Needs: Q6.23.
- [Q6.24][desk] `IecForwardLines` logs `HBR DIRECT … IEC off by design` when a DTS-HD track should go out as its DTS
  core and the core route failed to open; upstream logs `iec_hbr_raw_fallback`. Pass `carriesOnIec(mime, …)` instead
  of `iecCarries(format)` (review of the sync of 2026-12-27). Gate: a unit test for the two cases.
- [Q6.25][desk] With the "through the TV to a soundbar" switch on, the transcode may still pick DTS-HD MA when the
  pinned output lists DTS-HD and the direct-playback probe does not (read from the code, not reproduced; the same
  before the sync of 2026-12-27). Gate: a routing test for that state, and the target is the DTS core.

## Snappiness

### S1: start latency

- **Status:** Open. Findings P-01, P-02, P-10, P-11, P-12. Not skeptic-checked.
- On a track-AFR start, playback began 1.8–2.7 s after the first frame. The stable time is read on an IO
  thread, but the result and the fixed 1200 ms hold run on the main thread, which the HDMI re-link
  stalls (`PlayerRuntimeControllerAfrTrack.kt:340-347`).
- [S1.1][desk] Re-read P-01, P-02 and P-11 against the code and the report logs before any change. Gate: each
  confirmed or dropped in the log.
- [S1.2][desk] Record the stable time on the IO thread and hold only `max(0, hold − (now − stableAt))`; apply
  the same rule to the pre-start path. Gate: unit test. Needs: S1.1.
- [S1.3][desk] When parallel networking is off, drop the 4 MB tail prewarm (P-12). Gate: unit test.
- [S1.4][device][new-build] Three starts of a 4K TrueHD remux that switches rate. Gate: click →
  `PLAYBACK_STARTED` beats the M1 baseline. Needs: M1.4.

### S2: seek and thumbnails

- **Status:** Open. Findings P-04 to P-07, P-09. Not skeptic-checked.
- The Shield counts as a strong box, so the 4K thumbnail sweep runs unpaced with 2 lanes while a remux
  plays (`SeekThumbnailEngine.kt:993`, `:1962`); strong boxes also skip the playback monitor
  (`:725`). The round-3 swap rule did not apply: SwapFree was 385 MB in that run.
- [S2.1][desk] Re-read P-05 to P-07 against the code and logs. Gate: confirmed or dropped in the log.
- [S2.2][desk] While a 4K remux plays on mdarcy: paced path, 1 lane, playback monitor on. Gate: unit test.
  Needs: S2.1. Since the sync of 2026-12-02 upstream paces 4K thumbnail decodes 2 s apart while a film plays on
  strong boxes, `mdarcy` included (31e0fa1a8, `STRONG_4K_PLAYING_PACE_MS`); the 1 lane and the monitor remain.
- [S2.3][desk] Hold thumbnail work while playback is starting or an AFR hold is active (an explicit start/hold
  state: the AFR path keeps `playWhenReady` false during the hold, `PlayerRuntimeControllerAfrTrack.kt:223`),
  and cancel non-urgent thumbnail fetches when a seek is committed (P-06). The sync of 2026-10-31 added a keyframe
  index fetch during player open on strong hardware (e8cec44a6), so this hold must cover it too. Gate: unit test.
- [S2.4][desk] Abort the socket when a load is cancelled, so a stalled read does not delay the seek (P-07).
  Gate: test with a stalled source.
- [S2.5][desk] Read the MKV Cues element in bulk with a size cap; keep the audio cue points (per-track seek
  and the audio-only fallback use them) (P-04). Gate: extractor tests green.
- [S2.6][device][new-build] Identical cold starts of a 4K remux with thumbnails on and off, measured over 60 s
  from the moment the sweep starts. Gate: with thumbnails on, CPU within 5 percentage points, native heap
  within 50 MB and dropped frames within 2 of thumbnails off. Needs: M1.4.

### S3: Stop freeze

- **Status:** Partial. Upstream times each Stop phase and reads the memory snapshot off the main thread (S3.1,
  [log](docs/ROADMAP_LOG.md)). Open: S3.2. Finding P-08, not skeptic-checked.
- [S3.2][device][new-build] Ten Stops: main-thread stall and JankStats on the player route. Gate: beats the M1
  baseline. Needs: S3.1, M1.4.

### S4: UI frames and navigation

- **Status:** Open.
- The report measured Home at 0.23 % janky frames, and player-route frames up to 1442 ms at start and
  748 ms at Stop. No visual-quality default reads `DeviceProfile.isNvidia`.
- **Decided 2027-01-01 (owner):** the UI stays at 23.976 Hz, without the 50/60 Hz A/B (S4.1, log).
- [S4.2][desk] Candidates, each behind a debug switch so one build can A/B them: the Home focus debounce of
  110/250 ms (`ModernHomeRows.kt:189-198`); the Coil cache and decode settings
  (`NuvioApplication.kt:163-293`); the automatic visual-quality tier on Nvidia (`VisualQuality.kt:32-47`).
  Gate: unit tests; each switch reverts.
- [S4.3][device][new-build] A/B each candidate, and `speed` compilation against the committed baseline
  profile, on the M1 journeys. Gate: a candidate lands only if it beats the baseline. Needs: S4.2, M1.4.
- Baseline-profile regeneration needs an API 34+ device or emulator (`scripts/perf_baseline.py:76-77`);
  the committed profile stays until then.
- Deferred: the focused-card width animation (a row redesign).

## Subtitles

### L1: Finnish AI subtitle translation

- **Status:** Open. Upstream's live AI translation (English to the viewer's language, batch by batch around the
  play position) gets the Finnish rules of the owner's translator `tinof/ikonsub`: its instructions, a
  reading-speed budget per line and two lines of 42 characters. The owner's key is Claude with "Higher-quality
  translations" on, which is Sonnet 5.5 alone. Plan checked by Gemini Neon and GPT Astra on 2027-01-02: fix the
  defects first, measure before choosing, and leave out cue merging, retiming and ikonsub's clean-up tool.
- **Decided 2027-01-02 (owner):** L1 is a roadmap item without a place in Priorities; the owner ranks it at the
  next steering. Not taken: the last entry before Upstream; no roadmap entry.
- **Decided 2027-01-02 (owner):** the paid measurement of L1.2 runs, stopped at US$3 in total, with the key from
  ikonsub's `.env`, which the test program loads itself. Not taken: a key file of its own; no paid test.
- Left as they are, each too rare to earn a hook in a file upstream rewrites: a reply line that starts with its
  own number loses it ("1. tammikuuta" as line 1), and a cached cue can outlive its translation session by one
  batch. The first translated ASS batch can wait 15 s; ASS is not in use (R1.3). L1.2 counts how often the
  repeat check rejects a Finnish batch.
- [L1.1][desk] Translate from where the viewer is. A track inside the file, and an ASS file that libass draws,
  never told the translator the play position, so a resume at minute 70 started at 0:00; a repeated line ("Okay.")
  was planned only at its first showing; two cues that show together were sent as one line and stayed English.
  Gate: unit tests for the planner, the cue lines and the playhead.
- [L1.2][desk][owner][reassess] Measure three prompts on ikonsub's two reference episodes with Sonnet 5.5, through
  the app's own run loop: upstream's prompt, a Finnish prompt, and the Finnish prompt with a character budget per
  line. Gate: per arm the share of cues above 15, 17 and 20 characters a second, lines over 42 characters, the
  cost, the rejected batches and a blind judge's verdict in the log. Needs: L1.1.
- [L1.3][desk] Build the arm L1.2 picks, for Finnish only: the prompt, the layout in two lines of 42 characters
  with dialogue dashes kept, and saved translations kept apart from those of upstream's prompt. Gate: unit tests,
  and the L1.2 numbers of that arm reproduced on one episode. Needs: L1.2.
- [L1.4][device][owner][new-build] One episode on the Shield with the Finnish translation on: a start, a resume
  and a long seek on an add-on subtitle and on a track inside the file. Gate: the owner's reading of the Finnish
  and of how soon the first lines show. Needs: L1.3.

## Measurement and safety

### M1: measurement protocol and baselines

- **Status:** Open. M1.1, M1.2, M1.3 and M1.5 are done (`scripts/shield_measure.py`, its end check and the
  benchmark build, see the [log](docs/ROADMAP_LOG.md)); the baselines (M1.4) are open.
- `scripts/perf_baseline.py` compiles the target (`:90`), and the macrobenchmark accepts only the v2 test
  packages (`NuvioNavigationBenchmark.kt:28`) at about 60 Hz (`:39-43`). Neither fits the daily apps or a
  24/25 Hz UI.
- On a fresh sign-in, Home keeps changing and the journeys move its layout on their first passes: M1.4
  repeats throwaway `--journey all` passes until one exits 0 before it takes UI numbers (log, 2026-11-28).
- [M1.4][device][new-build] Baselines on the same journeys: UI for this branch's `benchmark` build and the
  upstream `com.nuvio.tv.test` release build; playback for the CI debug build of this branch and the upstream
  app. Record the build type of each. Gate: both tables in the log. Needs: M1.2, M1.1, M1.3, M1.6.
- [M1.6][device][new-build] Check every journey of `scripts/shield_measure.py` against the new settings menu, Home and
  details pages of the sync of 2026-12-27; `settings` presses a fixed key sequence made for the old menu. Do not
  compare its new numbers with old ones. Gate: `--journey all` exits 0 and each end frame shows the intended page.

### M2: device-safety protocol

- **Status:** Done. The snapshot and restore scripts (M2.1) and the build check that ignores docs commits (M2.2) are in
  the [log](docs/ROADMAP_LOG.md); no step is open. The Shield is in daily use, and this item stays as the protocol
  every device session follows.
- **Before a session**, save to a dated local folder: `settings list global`, `secure` and `system`;
  `getprop | grep debug.nuvio`; the display mode from `dumpsys display`; `pm list packages
  --show-versioncode`; the installed path and SHA-256 of `com.nuvio.tv.test.shield`.
  `scripts/shield_snapshot.sh --serial "$s" --label <step>` saves all of this, plus the logcat buffer sizes
  and every `com.nuvio.tv.test.*` test build (`--pull-apk` keeps a copy of each APK), to
  `~/shield-snapshots/<date>-<label>/before/`. It first checks that the logs show no Watchdog or `flush_work`
  lines. It refuses to finish when a setting has a multi-line value or a listed test build has no APK
  path. It writes `before/complete` last, and restore uses only a snapshot that has it. The session names
  every settings key it changes in that folder's `session-changes.txt`.
- **App data.** The manifest sets `allowBackup="false"` and CI APKs are not debuggable
  (`app/build.gradle.kts:208`), so the debug app's data cannot be backed up. Safe without a backup:
  `adb install -r` of an APK signed with the same key (data kept), setprop, launching and measuring.
  Not allowed without a verified backup: uninstall, `pm clear`, an install that changes the signing key.
  A `-Pdebuggable=true` build allows `run-as … tar`; it is used for heap dumps and backups, never for
  timings. It installs beside the `.shield` build under its own suffix (`.shielddbg`), never over it: a
  `--local` build without the CI keystore has a different signing key, and a cloud build carries the CI key.
- **Builds.** `scripts/shield_build_install.sh [--local | --github] [--suffix S] [--release | --benchmark] [--debuggable] [--install]`
  builds a clean, pushed HEAD on Modal (since 2026-12-05; about 20 min debug), or with `--github` in the private
  repo `tinof/NuvioTV-Builds` (about 31 min debug, 35 min benchmark), and downloads and checks it; `--local` builds on the Mac with JDK 17. Either way it logs HEAD, package, certificate and APK hash to `.local/shield-builds.tsv`, and with
  `--install` runs `adb install -r` on `$ANDROID_SERIAL` and checks the installed hash. The daily build is `--release`
  ("Nuvio Arc (mdarcy ed.)", since 2026-12-12), which the Shield then compiles with its baseline profile. It builds `.shield` only
  with the CI debug keystore (`NUVIO_DEBUG_STORE_FILE`, or `~/.config/nuvio/nuvio-debug.keystore`), and it
  refuses to install when the installed app's certificate differs. Without that keystore, local builds use
  their own suffix (`.shieldlocal`) beside the CI build.
- **Daily apps** (`com.nuvio.tv.test`, Stremio): launch and measure only. Never `pm clear`, `force-stop`,
  `compile` or a setprop aimed at them.
- **After a session**, restore every `debug.nuvio.*` property this session changed to its snapshot
  value, and clear only those that were unset before, so an owner mitigation survives. Clear a property
  with the empty value quoted inside the device command, `adb -s <serial> shell "setprop <name> ''"`:
  adb drops a bare `""` argument and `setprop` then fails with a usage error. Restore changed
  settings and the UI display mode, then diff against the snapshot.
  `scripts/shield_restore.sh --serial "$s" [--setting ns/key]` does this.
  - It restores the properties and the logcat buffer sizes.
  - It writes a changed setting back only when the session named it. Any other changed setting is
    reported and left alone, so a change the owner made by hand survives.
  - adb cannot set the display mode on Android 11. When a test build is in front, restore sends HOME
    once. Otherwise the mode is an owner action.
  - It then diffs `after/` against `before/`. Exit codes: 0 clean, 3 drift remains, 4 owner action,
    5 stop.
- **If the Shield stops answering**, or Watchdog or `flush_work` shows up: stop, save the logs, and tell
  the owner. Only a power cycle recovers it.

### M3: diagnostics

- **Status:** Partial. M3.3 and M3.2 are done (log; `STHRESH` logs only on API 31+, PR #84); open: M3.1
  playback-head stalls.
- [M3.1][desk] Count playback-head stalls (the client's `disabled due to previous underrun` restarts) on the
  HUD, cumulative across track rebuilds (A4). Gate: unit test.

## Engine

### E1: Media3 backports

- **Status:** Open. Findings C1, C3–C12. The engine is Media3 1.8.0 with the backports listed in
  [`app/libs/README.md`](app/libs/README.md). None of these release notes mentions NVIDIA or Tegra.
- [E1.1][desk] Ready grace (be15915b6a, 1.11.0, androidx/media#3210): override `isReady()` in
  `PlaybackSpeedAwareAudioRenderer` with the 100 ms grace and install that renderer on every Shield start.
  Read the upstream commit first. Gate: unit test.
- [E1.2][device][new-build] Ten starts and ten seeks with the ready grace. Gate: no new transient buffering
  states in the log. Needs: E1.1.
- Only on a symptom in device logs:
  - PCM AudioTrack buffer of 500 ms (560be5a871, 1.11.0, app-side) (C5);
  - operating-rate fallback (d1a3251ca4, 1.11.0; the audio half is app-side) (C6);
  - skip the flush of a codec that had no input (da867c6b1a, 1.11.0; needs a MediaCodecRenderer
    rebuild) (C7);
  - AudioTrack retry with at least 1 s (6be48df57d, 1.11.0, androidx/media#3207); no effect under the
    passthrough caps (C8);
  - frame-rate estimate counting dropped frames, immediate rendering on a new surface (C9);
  - MPEG-TS fixes, blocked: the extractor AAR has no recorded source (C10);
  - tunneling audio-session race and prewarming fix; tunneling is inert on this firmware (C11).
- The 1.11.0 Choreographer change is mostly covered by the fork's vsync re-sample (C3).

## Upstream

### U1: upstream pull requests

- **Status:** Open. Upstream pull requests are deferred (owner, 2026-11-14); the sync and its cost steps stay.
  The U1.5 sync of 2027-01-02 put the branch onto 1.2.0-arc.10.2 (see the log) and has not run on the Shield yet.
  U1.19 and U1.20 build on the folded stack (U1.18). The "Upstream drift" issue (label `upstream-drift`)
  shows how far behind it is; a daily workflow on the default branch keeps it current.
  Since U1.8 a small sync with nothing to judge takes the light path and skips the classify agents.
- Deferred (owner, 2026-11-14): upstream pull requests, U1.2 to U1.4. Upstream has merged one outside pull
  request, and the owner dropped U1.1 (asking its maintainer). The plan was: sort
  `git log upstream/main..perf/shield-pass` into fork-only and upstreamable commits (U1.2), one branch per
  theme from `upstream/main` (U1.3), and pull request text with the M1 numbers (U1.4). The `fork:` prefix
  and the Nvidia gates stay, because every sync relies on them. Restore the steps with their IDs when
  upstreaming is wanted again.
- [U1.5][desk] Keep `perf/shield-pass` rebased on `upstream/main` while upstream moves: run `/upstream-sync`
  when the drift issue is open. One rebased branch, never merged: `perf/shield-pass` (the default branch) =
  `upstream/main` + the fork's CI, test and fix commits and the drift watcher + the Shield work; `main` mirrors
  upstream at the last synced base. Sync when a batch has settled (24 h with no first-parent push), and at
  least weekly. Syncing more often saves no conflict work, while its fixed cost repeats. Gate: no upstream
  commit waits more than 7 days, and each sync ends 0 commits behind.
- Sync v2 (plan of 2026-10-27): cut the fixed cost of a sync, then run small syncs in the cloud at night and
  publish them with one tap in the morning. Steps in order:
  - [U1.6][owner] Spikes before building: whether a ruleset on this personal repo can let only a publish deploy
    key bypass it (otherwise move the repo to an organization), and what a cloud session's GitHub access can do
    (push outside `claude/`, dispatch a workflow, approve an environment deployment, merge a PR through REST).
    Also: can a routine run `/upstream-sync`, the cloud clone and REST calls, and commit attribution. Gate:
    results in the log; the nightly run (U1.10) stays off until a server-side guard exists. Done 2026-10-29:
    the deploy-key ruleset works without an organization, and GitHub refuses a deployment review from the
    cloud token; a cloud REST merge still works, see U1.11.
  - [U1.7][desk] One layer: `main` mirrors upstream at the last synced base, `perf/shield-pass` becomes the
    default branch with the base commits at its bottom; preflight finds PRs through REST. Gate: the script
    tests and a replay of the 2026-10-27 sync pass; then the default branch switches and `main` moves to the
    base, each with the owner's go. Landed: PR #25; gate passed 2026-10-28 (default branch `perf/shield-pass`,
    `main` at upstream `2b51aba36`, drift dry run green, preflight exits 3).
- [U1.10][desk][owner] Held since 2026-10-31: the light path fired on 0 of 4 syncs, so this run would almost
  never start. Redefine it after U1.9 and U1.15 prove out, as a run that prepares every settled batch for the
  owner's tap. Until then, as first planned: nightly cloud run at 02:07 Helsinki time: light syncs only, pushed as
  `claude/sync/<date>-<n>` with a manifest of the exact verify inputs; anything else stops with a comment on
  the drift issue. The run unshallows its clone first, and the routine is created without connectors.
  Gate: a one-off run on a replay branch matches the local result, and its commits, PR text and comments carry
  no attribution footer. Needs: U1.6, U1.8, U1.9.
- [U1.11][desk][owner] One-tap publish: a GitHub Actions workflow that runs only after the owner approves the
  `sync-publish` environment. It re-checks the candidate with trusted code and the manifest's upstream SHA, then
  pushes both refs atomically with leases, keeps rollback tags per run, and can roll back both refs.
  `sync-publish` deploys only from `perf/shield-pass`, and a ruleset refuses a merge into `perf/shield-pass`
  from the Claude App token while the owner's merges go through. Gate: dry run, a publish and a rollback on
  spike branches; a cloud REST merge into a protected spike branch is refused. Needs: U1.6, U1.10.
- Sync cost (study of 2026-10-31, see the log): the cost sits in reading, hand execution and fixed ceremony, not
  in conflicts. Steps:
- [U1.12][desk] Tooling: `sync.py dry-run`, `due`, `official-preview`, `judgement` and `docs-entry`, a heap hint
  in `test-failures`, the rebase in one fresh subagent, and the docs follow-up on gate-skip paths. Gate: the
  script tests, and the next sync uses them. The sync of 2026-12-02 used `dry-run`, `judgement`, `docs-entry`
  and the subagent rebase (log); `official-preview` has not run in a sync yet. Landed: PR #36; gate pending.
- [U1.13][desk] Move the fork README to `.github/README.md`, so it never conflicts with upstream's. The fold
  and the Shield strings went to U1.18 and U1.19 (owner, 2026-12-02). Gate: the repository page shows the fork
  README, and upstream's `README.md` is unchanged.
- [U1.15][desk] Classify by exception: one resolver, up to 3 readers with an attachment checklist, and a short
  critic whose findings count. It replaces per-commit classify only after a blind test on frozen 2026-10-31
  state finds all 5 known adapts, and after one real sync run in shadow. Gate: that eval and that shadow run.
  The first eval failed on 2026-11-01: 4 of 5, 1.09M tokens and 30 min against 1.38M and 25, so per-commit classify
  stays the default. A changed prompt needs a new blind test on the frozen 2026-10-26 state. Landed: PR #36;
  gate pending.
- [U1.16][desk] The compare step fails on any upstream test class the candidate did not run, unless the sync
  names it as removed or renamed. Today up to 5 % may be missing with only a note (review finding F1 on PR #36:
  99 of 100 classes passed). Gate: a run with one unexplained missing class fails, and a named removal passes.
- [U1.17][desk] Each sync's log entry records its cost: wall time, the share spent waiting for the owner, and
  new tokens per stage (classify, rebase, verify, follow-up). No sync since the study of 2026-10-31 (136 min,
  1.66M new tokens) has a figure, so its 30 to 45 min target is still an estimate; the sync of 2026-11-12
  ran the full fan-out of 9 analysts and a critic. The sync of 2026-12-02 recorded its rebase time (about 114
  min for 22 real stops), the baseline U1.18 is measured against. Gate: `sync.py docs-entry` writes the fields,
  and the next sync's entry fills them.
- Sync model (owner, 2026-12-02): the stop count follows the fork's own commits in upstream's hot files, not
  upstream's volume. 94 commits behind gave 19 stops on 2026-11-18, 646 gave 22 on 2026-12-02; 49 fork commits
  touch `PlayerRuntimeControllerInitialization.kt`, and 202 of 433 commits are `fork:` bookkeeping. Keep
  rebasing (never merge: upstream rewrites synced history, retires need droppable commits, and `verify` checks
  per commit). Steps in order:
- [U1.19][desk] Move fork code out of upstream's hot files into fork-owned files with one-line hooks, one file
  per PR, each with behavioural tests: `PlayerRuntimeControllerInitialization.kt` first, then the Shield strings
  to `strings_shield.xml` per locale (a new key instead of overriding `audio_tunneled_sub` in 38 locales), then
  the constructor parameters of the Matroska transformer and the extractors factory (five stops on one
  constructor on 2026-12-02), then the settings rows and `PlayerScreen.kt`. Gate: per file, its tests, and a
  `sync.py dry-run` against the current upstream that predicts fewer stops in that file. Needs: U1.18.
- [U1.20][desk] `/upstream-sync` folds the commits landed since the last sync into their feature commits before
  each rebase, with a tree-identical check, so the stack stays small and U1.19's commits do not conflict again.
  A skill change, in its own PR with the script tests. Gate: the script tests, and the next sync's entry shows
  the fold. Needs: U1.18.
- [U1.21][desk] `sync.py verify` attributes a protected line by blame, so a line that upstream wrote inside a
  protected commit's context is not reported lost. On 2026-12-02 it reported `playerSettings.decoderPriority != 0`
  (`4c8edf532`) lost: upstream wrote that text (966b58186) and rewrote it, and the fork's own line survives.
  Gate: a script test that replays the case passes, and a truly lost protected line still fails.
- [U1.22][desk] The skill runs the unit tests and the APK build off the Mac (GitHub `Checks`, the cloud or Modal
  build) and throttles any local compile (`--priority low --max-workers=2`, Kotlin in process), as the owner set
  on 2026-12-02. A skill change, in its own PR. Gate: the script tests, and the next sync's entry shows no local
  test run.

## Docs

### D1: docs and hygiene

- **Status:** Partial. The `docs/shield-todo.md` corrections, D1.1's translations (PR #86) and D1.5's
  `ContinueWithoutAccountTest` race (PR #94) are done (log); D1.3, D1.4, D1.6 and D1.7 are open. Findings A-M1, A-M5, A-M6, B6, C12, W5, H6, H7, P-09, P-10.
- [D1.3][desk] `PlayerLoadingSourcePreferencesTest` "image subtitle size stays independent of text and other
  profiles" failed once in CI on PR #74 (1 of 10051 tests) and passed on the rerun; the change did not touch
  it. Find what makes it order- or timing-dependent and fix the test or its setup. Gate: the cause named in
  the log and the test green in repeated runs.
- [D1.4][desk] `ThumbnailCopyDebridTest` "aCallCancelledWhileItsRequestIsCountedGivesTheSlotBack" failed once
  in CI on PR #81 (with `ContinueWithoutAccountTest`), and the change did not touch it. Find what makes it
  order- or timing-dependent and fix the test or its setup. Gate: the cause named in the log and the test green
  in repeated runs.
- [D1.6][desk] Trim `ROADMAP.md` towards 48 KB: move the progress table, Done blocks and measurements to
  `docs/ROADMAP_LOG.md` (each step already has its full text there), drop the row rule from "How to update", and
  correct the two "open Q5.4" notes in `docs/shield-todo.md`. Gate: `roadmap-ready.sh` prints the same rows and
  `ready` hash before and after, and no step text is lost.
- [D1.7][desk] `PlexProviderTest` "playbackThatNeverStartedDoesNotBlockMarkWatched" failed at random in CI on PRs #50,
  #132 and #140, and none of them touched it. Find what makes it timing-dependent and fix the test or its setup. Gate:
  the cause named in the log and the test green in repeated runs. (`PausedOutputCheckTest`, once part of this step, is
  fixed in PR #143: it compared a thread's name before the coroutine's suffix was off.)
- Closed by the sync of 2026-10-26: D1.2, the settings label for libass. Upstream's atlas pipeline (4f2fd58e2)
  always renders the same way and the settings no longer offer a render type, so there is no label to fix.
- Closed: the Shield thermal threshold is not readable without root on SE 9.2.4; it stays unset.

## Appendix A: on-device Dolby Vision conversion

The Dolby Vision conversion track. Since 2026-11-14 (owner) it is part of the north star and its steps
are ranked in [Priorities](#priorities); a step no entry names there is not scheduled. Steps use the
format above, with item IDs DV1 to DV7. Work in
`hdr-analyze` (`tinof/hdr-analyze`) is named as such. Conversion steps follow the development
principles: each conversion is gated by `DeviceProfile`, yields to a saved setting, has a
`debug.nuvio.*` revert switch and is documented. The plan was drafted on 2026-10-16 with Codex
(gpt-6-astra, medium) as co-designer; the design, its evidence and the reviews are in
[`docs/dv-conversion/`](docs/dv-conversion/).

### A.1 Goal

Convert HDR video to Dolby Vision during playback on the Shield, without re-encoding the picture: add one
RPU NAL to each access unit (AU) and signal the track as Dolby Vision.

| Source | Output | Where L1 comes from | Pixels needed |
|---|---|---|---|
| HDR10+ | Profile 8.1 | The HDR10+ SEI of each AU | No |
| HDR10 | Profile 8.1 | Static, a shot list made elsewhere, or measured on the Shield | Only when measured on the Shield |
| HLG | Profile 8.4 | Static composer; L1 static, from a shot list, or measured on the Shield | Only when measured on the Shield |

Why: the 2019 Shield outputs Dolby Vision and HDR10 but not HDR10+, so HDR10+ titles play as static
HDR10 today. HDR10 and HLG titles gain a dynamic, TV-led mapping only when the L1 metadata is good.

**Profile 7.** The fork already converts Profile 7 to 8.1 per AU with libdovi (mode 2 on Nvidia). DV7
makes that path robust and prepares FEL improvements that change only the RPU. The Shield cannot play
the FEL residual: its decoder ignores the enhancement layer, and Android has no way to present composed
frames with a Dolby Vision RPU (`DESIGN.md` 5.2).

**Plan in one paragraph.** One RPU injection layer with interchangeable L1 providers. First the
providers that need no pixels (static, HDR10+), then shot lists made on a PC (a local sidecar, then a LAN
server), then analysis on the Shield: first while nothing plays, last during playback on a second
decoder. hdr-analyze contributes code (the RPU builders, the per-frame statistics, the shot aggregation,
the HLG composer), not its CLI: `mkvdovi` calls `hdr10plus_tool`, `dovi_tool`, `ffmpeg` and `mkvmerge` as
programs, which cannot run inside the APK.

### A.2 Design summary

The evidence, the architecture, the budget and the risks are in
[`docs/dv-conversion/DESIGN.md`](docs/dv-conversion/DESIGN.md). In short:

- Every AU carries a complete RPU. Providers are judged on admissibility (identity, timeline, colour
  contract, provenance), completeness and quality class (`full`, `approximate`, `static`); HDR10+
  content keeps its HDR10+ metadata unless an A/B says otherwise.
- L1 holds per shot. Before the first AU of a shot reaches the decoder, the shot's provider and L1 are
  committed and frozen; later results go to the cache or to a later shot.
- Providers that are ready at once inject in the extractor. Later providers swap a complete, newly
  written RPU into the codec input buffer at `onQueueInputBuffer`, which never waits.
- AUs are identified by track, configuration, analysis generation, decode order and presentation time;
  every seek, flush, release or discontinuity starts a new generation.
- Dolby Vision is signalled at track init from container metadata and the SPS; an unknown transfer or
  contradicting colour tags mean native playback. Untagged HLG range, matrix and primaries follow the
  logged defaults of `DESIGN.md` 2.5. Matroska first.
- CUDA is not available to Shield apps. Vulkan compute is: SE 9.2.4 reports Vulkan 1.1.178 with compute,
  the AHardwareBuffer import and YCbCr sampling of 10-bit 4:2:0 (capability list of 2026-11-14, log). The
  frame import still needs raw Vulkan (`ash` or C++). Kodi Tegra, a public Kodi fork for the Shield, has
  code for exactly this import (`DESIGN.md` 2.9); DV1.2 has to prove it here, with exact code values.
  Memory, not the GPU, is the limit (`docs/nvidia-shield.md`, resource use).

### A.3 Tiers

Each tier adds a provider to the same injector. A later tier is never required for an earlier one.

- **T0, no pixels.** Compatibility first: RPUs made on the desktop and played through the app. Then
  static providers and HDR10+ → 8.1 (L1 from each AU's own SEI, held while `dovi_tool`'s scene key
  is unchanged). HLG → 8.4 uses the bt2100 composer with a conservative nominal L1: maximum 3079 (the
  source-range ceiling, not a measured value) and a fixed average of 1283 (owner, 2026-10-22). HDR10 →
  8.1 static derives a heuristic L1 from MaxCLL and MaxFALL, with rules for missing, zero or
  implausible values, and is opt-in only: in Dolby Vision mode the TV probably does not apply its own
  HDR10 dynamic tone mapping (a guess, tested in G-E).
- **T1, shot lists made on a PC.** First a local sidecar with a playback manifest, made by `mkvdovi`.
  Then a LAN server mode in hdr-analyze that analyses the same source from a random-access point before
  the playhead and streams finished shots (its CUDA path runs at about 325 fps for 4K HDR10 and 490 fps
  for 4K HLG, 13 to 20 times real time at 24p).
- **T2, analysed on the Shield while idle.** One decoder, no playback: the next episode or a
  continue-watching item is analysed and cached. Needs the pixel path (G-A) and a thermal run (G-F), not
  a second concurrent decode.
- **T3, analysed on the Shield during playback.** A second, best-effort `MediaCodec` instance decodes a
  copy of the AUs the extractor has loaded, ahead of the playhead. Modes: every frame, without the
  sub-layer non-reference pictures (`_N` NAL types) of the highest TemporalId, which no other picture
  references (RFC 7798 §1.1.4; in the usual single-layer x265 encode all pictures have TemporalId 0),
  or IRAP only. PQ first, then HLG with the composer reconstruction from the start. A shot is committed
  with measured L1 only when the whole shot is analysed in time; otherwise it keeps its fallback. Shots
  are cached at their quality class.
- **T4, full parity.** Every frame at full resolution, the robust peak estimator, L1 within the parity
  tolerance of the desktop.

### A.4 Device gates

Probes and implementation may run before qualification. Enabling a configuration needs a passing result
for every gate that applies to its tier, recorded in
[`docs/dv-conversion/QUALIFICATION.md`](docs/dv-conversion/QUALIFICATION.md) against the device and
firmware, transfer and composer, resolution, frame rate, decode mode, pixel path and the playback and
display chain. A missing, failed or unrun result keeps that configuration off. Idle analysis (T2) needs
neither G-B nor the playback-time G-F run.

- **G-A, pixel path (T2, T3).** `vulkaninfo` on SE 9.2.4; an `ImageReader` (`YUV_420_888` first, then
  PRIVATE, with `USAGE_GPU_SAMPLED_IMAGE`) on the plain HEVC decoder; the AHardwareBuffer import, with the
  Y and CbCr planes read as raw code values; and patterns decoded
  on the Shield and compared with the code values the desktop decoder gives for the same file. PQ and
  HLG are qualified separately. Patterns: Y, Cb and Cr ramps, endpoints, saturated patches, chroma edges
  and siting, odd strides and crops. Also repeated buffer reuse, acquire and release fences, and image
  lifetime until the GPU finishes. A P010 ByteBuffer output read on the CPU is a second probe. GLES
  external sampling is allowed for scene cuts only.
- **G-B, a second 4K decode (T3).** `getMaxSupportedInstances` is an upper bound only. Dolby Vision
  playback plus an analysis decoder at `KEY_PRIORITY` 1, per mode, at 4K24 and 4K60. Pass for a
  configuration: no added dropped frames or rebuffers against the same title without analysis, memory
  within the budget model, the decoder reclaimed or analysis stopped cleanly under pressure, and
  sustained analysis faster than playback.
- **G-C, Dolby Vision from synthesized signalling (all tiers).** Files made by `mkvdovi` (8.1 from HDR10
  and from HDR10+, 8.4 bt2100 and canary) and the same title with deliberately different L1 values,
  played through Nuvio; then the same sources converted in the app. Pass: Dolby Vision on the TV, the
  canary turns green, the L1 variants change the picture as expected, the RPUs pulled from the debug
  log validate with `dovi_tool info`, no added dropped frames. Two more checks on DV7.6's fixed-pixel
  clip: a pulse variant whose L1 alternates (passes when the picture pulses with the L1 period), and,
  for the DV7 FEL candidates only, a Profile 8.1 mapping canary against its identity control (passes
  when only the canary turns green).
- **G-D, renderer replacement (T1 server, T3).** The framing and capacity read in DV1.1, then the
  replacement tests of `DESIGN.md` 2.3 and 2.4 (mutation, flushes, seeks, reuse) passing on the device.
- **G-E, worth it (T0 HDR10, T1, T3).** Owner A/B on the TV over a fixed corpus: dark scenes,
  highlights, fades, HLG broadcast and HLG dark material. Static HDR10 → 8.1 against native HDR10,
  shot lists against static, HDR10+ against measured.
- **G-F, sustained run (T2, T3).** A thermal steady-state run of two hours, once for idle analysis (T2)
  and once for playback with analysis (T3), recording frame drops, analysis rate and lead, memory
  high-water and the thermal state.

Every device run records, against the same title with the same settings: dropped frames, rebuffers,
start and seek latency, memory high-water, the analysis lead, and the share of AUs with a `full`,
`approximate` and `static` RPU. Before a gate is declared passed, its corpus, expected outcomes and
numerical tolerances are frozen. The corpus includes long uncut shots, repeated seeks, network stalls
and resource reclaim; the report covers recovery and fallback coverage as well as the steady state.

**Device builds.** `scripts/shield_build_install.sh --install` (`ANDROID_SERIAL` set) builds
`libnuvio_rpu.so` (`scripts/build_rpu_builder.sh`; with `--local` only when cargo-ndk is installed), then the APK, and installs
it with the certificate and hash checks of M2. Without cargo-ndk the APK has no builder and conversion
stays off. Every device session follows [M2](#m2-device-safety-protocol).

### A.5 Steps

#### DV1: device gates and desk checks

- **Status:** Open. DV1.4 closed on 2026-10-23 on the owner's eye check, and its precise half DV1.8 on
  2026-11-06 (log).
- [DV1.1][desk] Read the Media3 1.8.0 renderer path and the patched AARs: the sample framing at
  `onQueueInputBuffer` per container, the reconfiguration prefix, the real input-buffer capacity for 4K
  HEVC (`KEY_MAX_INPUT_SIZE` is only the request), and how flushes and releases reach the renderer.
  Gate: findings with file:line in the log.
- [DV1.2][device] G-A probe for PQ and HLG. The capability list is answered (log, 2026-11-14); the probe
  starts at the `ImageReader` on the HEVC decoder, with Kodi Tegra's import as the reference
  (`DESIGN.md` 2.9): `YUV_420_888`, one view per plane, no YCbCr sampler. It logs the Vulkan format of the
  imported buffer, the view formats the driver takes, and the GPU time of one full 4K read. Gate: the
  report in the log and the G-A rows of the qualification matrix set to pass or fail.
- [DV1.3][device] G-B probe per mode at 4K24 and 4K60. Parked by the owner (2026-12-22); a second 4K decode is untested on 3 GB. Gate: the report in the log and the G-B rows
  of the qualification matrix set to pass or fail.
- [DV1.5][desk] In hdr-analyze, measure what decimation costs: per-shot L1 at sample rates 2 and 3,
  downscale 2 and 4, without top-layer `_N` pictures and IRAP only, against full analysis on the
  validation corpus. Gate: error table in hdr-analyze `docs/VALIDATION.md`.
- [DV1.6][device] G-F idle thermal run (T2): two hours with the DV1.2 probe's decode and import loop as
  the load. Gate: the report in the log and the idle G-F row of the qualification matrix. Needs: DV1.2.
- [DV1.7][device][new-build] G-F playback thermal run (T3): two hours of playback with analysis. Gate:
  the report in the log and the playback G-F row of the qualification matrix. Needs: DV5.4.

#### DV2: shared code, signalling and injector

- **Status:** Partial. DV2.1 is done: hdr-analyze's `dovi_rpu_builder` (its E16.1, PR #67), one RPU NAL
  per AU, byte-identical to `dovi_tool generate` 2.3.4; contract in hdr-analyze `docs/RPU_BUILDER.md`.
  DV2.4 is done (PR #13): `HlgContract` decides at Matroska track init whether an HEVC track without
  Dolby Vision is HLG an 8.4 RPU can describe (`HlgDecision`, read by the extractor's `getHlgDecision`);
  nothing acts on it before DV2.3.
  DV2.2 is done (PR #14): `nuvio_rpu` (`native/rpu_builder`), its own `cdylib` `libnuvio_rpu.so` over
  `dovi_rpu_builder` at hdr-analyze `f55c779` (its PR #68, E16.2), read through `DoviRpuBuilder`; built
  locally only (`scripts/build_rpu_builder.sh`), nothing calls it before DV2.3 and DV2.7.
  DV2.3 is done (PR #15): `DvSignalling` publishes a Matroska HEVC track without Dolby Vision as 8.1
  (PQ) or 8.4 (HLG) at track init when `DvConversionGate` allows it, and keeps the decision on the track
  (`getDolbyVisionSignalling`) for DV2.7.
  DV2.8 is done (PR #16): with `debug.nuvio.rpu_dump` = N the video renderer logs the RPU of the first N
  AUs after a start, a seek or a Format change and of every scene-refresh AU (`RpuDumpRecorder`), and
  `scripts/rpu_dump_to_bin.py` rebuilds an `RPU.bin`; the device checks the review left are DV2.9.
  DV2.7 is done (PR #17): a converted track gets one RPU NAL per AU in the extractor
  (`ConvertedTrackInjector`), prepared at track init so a track without an RPU stays native; only the
  static 8.4 provider existed, so PQ stayed native until DV3.1; `scene_refresh_flag` on frame 0
  only, `debug.nuvio.dv_refresh_every_start` for every start; the setting is shown on Nvidia as
  "Convert HLG to Dolby Vision", off by default.
  DV2.10 is done (PR #19): HLG signalled only in an alternative-transfer SEI (BBC broadcast HLG, an SDR
  transfer in the VUI) converts as 8.4 when that SEI says 18 over an HLG-compatible stated transfer; an
  SEI in the hvcC decides at track init, one in the first AU is read by the extractor's early scan before
  the formats are published.
  DV2.11 is done (PR #20): a track whose hvcC carries no SPS (BBC broadcast HLG, parameter sets only in
  the access units) takes the SPS and the SEI from the first AU in the early scan; the contract decides
  again with that SPS, and a converted track gets the AU's parameter sets as its initialization data.
- [DV2.5][desk] In hdr-analyze, extract the per-frame statistics on plain planes and shot L1 into the lib
  crate, with no behaviour change. Gate: `mkvdovi` and `hdr_analyzer_mvp` output byte-identical on the
  test corpus. Needs: DV2.1.
- [DV2.6][desk] In hdr-analyze, a causal scene detector, versioned on its own, with a chosen delay and an
  irreversible commit rule. Gate: its cut and per-shot L1 disagreement with the global detector on the
  validation corpus, in hdr-analyze `docs/VALIDATION.md`. Needs: DV2.5.
- Deferred: one combined staticlib (`dolby_vision` 3.4 with `capi`, plus the builder) that replaces
  `libdovi.a`. It moves the Profile 7 path from 3.3.2 to 3.4.0, so it needs a Profile 7 regression check;
  worth it when DV7.3 needs a `scene_refresh_flag` setter.
- [DV2.9][device][new-build] The DV2.8 dump on the device, for what no JVM test reaches (PR #16 review
  F2 to F5): with `debug.nuvio.rpu_dump` set, a Matroska Dolby Vision title played from the start logs
  `pts=` equal to the file's presentation times (no Media3 stream offset); a seek back inside the buffer
  starts a generation that dumps its first N AUs again; an HLS or a DASH Dolby Vision title is dumped; on
  an Amlogic box with native FEL, if one is at hand, a Profile 7 title is dumped. Gate: the captures and
  `scripts/rpu_dump_to_bin.py --list` output in the log. Needs: DV2.8.
- [DV5.1][desk] Renderer replacement (moved here from DV5, ID kept): RPUs written off the renderer
  thread, the swap at `onQueueInputBuffer` in the verified framings, shot commitment, AU identity,
  analysis generations and the completeness watermark. Gate: the tests of `DESIGN.md` 2.3 and 2.4 pass.
  Needs: DV1.1, DV2.2.

#### DV3: T0, no pixels

- **Status:** Open. DV3.1, DV3.4 and DV3.5 are done (PR #30, PR #37, PR #74, log): HDR10+ MKV titles convert to
  8.1 with the setting on, and a seek back keeps frame 0's scene refresh with Tracks behind the Clusters. DV3.2
  and DV3.3 are open.
- [DV3.2][device][owner][new-build] HLG → 8.4 static provider: `DoviRpuBuilder.createStatic84(BT2100)`
  (the crate's `static_84_params`) with `static84L1()` (`STATIC_84_L1`, 0 / 1283 / 3079, V29 average
  floor). The RPU carries the default L6 and the crate's CM v4.0 L3 and
  L254. The canary comes from `debug.nuvio.dv_hlg_canary` = 1 (`DESIGN.md` 2.4), read once per
  extractor. Gate: G-C second half: the canary turns green through the app's conversion, bt2100 shows no
  tint; a BBC broadcast HLG sample (HLG only in the SEI, DV2.10) converts and its HLG contract log line names
  the SEI; the DV2.8 dump validates with `dovi_tool info`; a mid-file start and seeks played with both
  settings of the scene-refresh switch (`DESIGN.md` 2.2), the default kept or changed from what the TV
  shows. Needs: DV2.4, DV2.7, DV2.8, DV2.10, DV2.11. Session 1 (2026-10-25, log): a BBC broadcast
  HLG sample plays as Dolby Vision with normal colour on the owner's TV, its RPUs byte-identical to
  `dovi_tool generate`; still to run: the canary, a start from frame 0, seeks with both refresh
  settings and the `mkvdovi` comparison. The owner saw highlights slightly too bright (static L1; G-E).
- [DV3.3][device][owner][new-build] HDR10 → 8.1 static provider, opt-in. The MaxCLL/MaxFALL heuristic is
  not in `dovi_rpu_builder` (hdr-analyze E16.1 left it out); DV4.10 put it in `Static81DvRpuSource.kt` as
  the manifest path's fallback (log), and this step adds the opt-in for a track without a manifest. Gate: G-E A/B recorded; the default stays off
  unless the owner prefers it. Needs: DV2.7, DV4.10 (code).

#### DV4: T1, prepared playback manifests

- **Status:** HLG and HDR10 use measured L1; graded HDR10 and, in host tests, graded HLG work, and the log
  reports what reached the injector ([log](docs/ROADMAP_LOG.md)). Open: the HLG look steps below, DV4.11's
  HDR10 dump, DV4.12, DV4.2–DV4.3 and the live manifests' device test, DV4.22. P15.4 stays deferred.
- hdr-analyze owns analysis, calibration and look selection. The add-on owns delivery and rollback.
  Nuvio reads the validated shot data. Reuse DV4.14, including `debug.nuvio.dv_manifest_look`.
  DV4.12's 8.1 reshaping and DV8's source-RPU upgrade are independent of these version 1 trials.
- **Decided 2026-12-22 (owner):** DV4.17 waits for hdr-analyze's WS4.20. The C9 showed the 8.4 L3 and L8 pulses
  through Jellyfin on 2026-12-21 (WS4.11), and a session now would be repeated for WS4.24.
- [DV4.17][device][owner][new-build][reassess] Run the player half of hdr-analyze WS4.11 with
  its pulse assets, once hdr-analyze's WS4.20 writes a real 8.4 look and in one session with its
  WS4.24. Compare pre-injected and manifest versions on the same Shield Pro → Nuvio → C9 chain. Record APK, native pin, output mode and TV settings.
  Gate: dump and match RPUs by presentation time across a seek, including the neutral and
  L1/8.1 controls. Record the owner's response to isolated L3, L8 power and saturation pulses.
  Return results to WS4.11. If output differs, diagnose transport first. If only one control
  works, test just that control next. If neither works despite verified injection, record
  the owner’s verdict and move DV4.18 and DV4.19 to the log as deferred before closing DV4.17.
  Keep measured HLG, update the manifest priority and record the result for WS4.11 and H1.37. Needs: DV4.15, DV4.16.
- [DV4.18][desk] Once hdr-analyze produces graded 8.4 fixtures (WS4.20 and WS4.13, as
  applicable), compare actual manifests against the matching offline RPUs. Follow
  `native/rpu_builder/README.md` for pin and fixture updates only where required.
  Gate: native and JNI tests match every picture across shot boundaries, leading pictures,
  seeks and switch-off playback. Reject mismatched source, track or composer. Preserve static
  8.4, measured HLG, 8.1 looks, HDR10+ and CM v2.9 upgrade fixtures. Needs: DV4.17.
- [DV4.19][device][owner][new-build][reassess] Run the player checks for the add-on's H1.37
  with staged candidates after hdr-analyze WS4.22 and add-on H1.36. Gate: on Sweetpea S02E02
  RAWR then playWEB, verify distinct source keys, served digest, expected shot RPUs across
  seek and resume, full coverage and no added frame drops. Repeat on brighter HLG material.
  Compare measured, supported deterministic and advised looks blind with fixed TV settings.
  Reopen after rollback and verify the prior digest and measured playback. Record the verdict
  for H1.37 before the owner decides rollout. Needs: DV4.18.
- [DV4.2][desk] In hdr-analyze, a server mode: analyse a URL from a random-access point before a given
  time, with a warm-up for scene context and crop, and stream finished shots; the first shot after a
  start inside a long shot is marked incomplete. Gate: its shots equal an offline run with the same
  start point and policy. Needs: DV4.4.
- [DV4.3][device][owner][new-build] End to end with the LAN server. Gate: on fixtures whose declared
  analysis context lets a complete following shot be finished and delivered within 10 s, its metadata
  reaches the injector before that shot's commitment deadline; other fixtures, including a seek inside
  a long uncut shot, keep the fallback until an eligible shot is ready, and the time to the first usable
  finished shot is recorded; no added dropped frames. Needs: DV4.1, DV4.2, DV4.5, DV5.1.
- [DV4.11][device][owner][new-build] Finish the full-length HDR10 dump check through the add-on → Shield path. Gate: the release line shows every AU from the manifest and
  0 from the fallback; the dumped RPUs equal `mkvdovi`'s for the same source; no added dropped frames;
  and the owner's G-E A/B on the C9 against the same title as native HDR10, with the TV set as in daily
  use, is in the log. The default follows that verdict. The add-on accepts HDR10 releases from its H1.24 on.
  Needs: DV4.10, DV4.13.
  Trial 2026-12-02 on Sweetpea S01E01 (dOwn BluRay remux, 24.2 GB): the add-on's Modal job made an 8.1
  manifest in 11 minutes, the release line read 1600 AUs from the manifest and 0 from the fallback, 0 dropped
  frames across a seek, and the owner judged it better than native HDR10, so the setting is on by default
  (owner, 2026-12-02). Open: the RPU dump comparison with `mkvdovi`. Landed: PR #107; gate pending.
- [DV4.12][desk] A manifest version that carries each shot's reshaping and its curve-mapped L1 and L3
  (hdr-analyze P14, per-shot dynamic contrast, 8.1 only), built into every AU's RPU by the injector.
  Version 1 cannot carry it. It starts when hdr-analyze's P14.2 has passed on the C9; the manifest
  version is specified there first. Gate: on a fixture, every RPU equals
  `mkvdovi --dynamic-contrast` output for the same source and strength, and a version 1 manifest still
  plays. Needs: DV4.10.
- **Live manifests** (owner, 2026-12-22): Nuvio plays an HLG or HDR10 title while its metadata is still made. Plan: the add-on repository's
  `docs/plans/2026-12-22-live-dv-manifest.md`; the other halves are hdr-analyze P15.6 to P15.8 and the add-on's H1.40 to H1.44.
- [DV4.22][device][owner][new-build] One HLG and one HDR10 title on the Shield and the C9, started at "Ready to play": seek past the edge and back, pause, and resume the next day. Gate: no added dropped frames or stalls, no visible jump where shots
  join, frame counts per source in the log, and the owner's verdict; then the switch is on by default. Needs: DV4.21.

#### DV5: T2 and T3, analysed on the Shield

- **Status:** Open. T2 (idle analysis) is the target and depends on G-A and G-F. T3 (during playback)
  also needs G-B and stays parked, through DV1.3 (owner, 2026-12-22).
- [DV5.11][device] Vulkan frame import and synchronization (`ash` or C++): fences, image lifetime,
  buffer reuse, by the import rules of `DESIGN.md` 2.9. The reader holds as few images as the decoder
  allows, since eight 4K P010 images are about 200 MB. Gate: the G-A lifetime, fence and reuse tests pass
  on the Shield. Needs: DV1.2.
- [DV5.3][desk] PQ statistics and reductions in Vulkan: workgroup-local histograms and partial sums, a
  small final reduction, no global 64-bit atomics. The shader works on integer 10-bit code values with the
  10-bit range constants (`DESIGN.md` 2.9). Gate: on the same decoded frames, per-frame statistics
  within the parity tolerance of the desktop CPU path. Needs: DV5.11, DV2.5.
- [DV5.8][desk] Vulkan HLG composition (composer reconstruction, chroma siting). Gate: on the same
  decoded frames, within the parity tolerance of the desktop two-pass path. Needs: DV5.3.
- [DV5.6][device][new-build] T2: idle-time analysis of the next episode on one decoder, results cached
  as manifests with their quality class; PQ titles first, HLG titles once DV5.8 passes. Gate:
  identical-frame parity and the declared sampling and scene-policy error are evaluated separately; the
  next play uses the validated covered ranges at their recorded class and the fallback elsewhere;
  first-frame reuse is required only when the coverage includes that frame; offline parity is claimed
  only for a complete validated analysis. Needs: DV5.3, DV4.1, DV1.6.
- [DV5.2][desk] Analysis decoder feeding: the tee of loaded AUs and best-effort priority. Gate: feeding
  and lifecycle unit tests. Needs: DV1.3.
- [DV5.10][desk] Dependency-safe skipping modes (without top-layer `_N` pictures, IRAP only). Gate:
  reference-dependency and output-coverage tests for each mode. Needs: DV5.2.
- [DV5.7][desk] One memory budget for compressed playback data, the tee queue, decoder surfaces,
  imported images and scratch; analysis is turned off when it would cut the playback reserve. Gate:
  unit tests of the budget model; the time to reach the lead after start and seek is logged. Needs:
  DV5.2.
- [DV5.12][device][new-build] Stress run of decoder feeding, skipping and the memory budget. Gate:
  playback stays within the G-B criteria under pressure and reclaim. Needs: DV5.10, DV5.7.
- [DV5.4][device][new-build] T3 for PQ at 4K24, on qualified configurations only. Gate: no added dropped
  frames or rebuffers against the same title without analysis; the share of AUs at each quality class
  and the lead distribution recorded; per-shot L1 within the agreed tolerance for the declared
  approximation policy. Needs: DV5.1, DV5.2, DV5.3, DV5.7, DV5.12, DV2.6, DV1.5.
- [DV5.9][device][new-build] T3 for HLG at 4K24. Gate: as DV5.4, plus the HLG patterns of G-A. Needs:
  DV5.4, DV5.8, DV3.2.
- [DV5.5][desk] Cache finished ranges with provenance and quality class; uncovered ranges keep the
  fallback; cache filling does not depend on meeting playback deadlines. Gate: a partly watched title
  replays with its covered ranges at their recorded class. Needs: DV5.4, DV4.1.

#### DV6: T4, full parity

- **Status:** Deferred until DV5.4 passes.

#### DV7: Profile 7 input

- **Status:** Open. The evidence and what carries over from AetherEngine are in
  [`DESIGN.md` 5](docs/dv-conversion/DESIGN.md#5-profile-7-input). DV7.8 waits for hdr-analyze's FEL
  reference reconstruction and its decision gates (`docs/FEL_PLAN.md` sections 6 and 7).
- [DV7.1][desk] Guard every libdovi call in `dovi_bridge.cpp` (parse, convert, write and the read-only
  readers): check the RPU CRC (MPEG-2 CRC32 over the unescaped payload) and pre-scan for the known abort
  paths (`DESIGN.md` 5.1; hdr-analyze E15.1 guards the same parser) before libdovi sees the RPU; a
  refused RPU takes the failure path. Gate: tests that feed each known abort shape and a CRC-broken RPU
  through the guard and get a refusal, not a crash, and a CRC-repairing mutation run over synthetic and
  real Profile 7 RPUs with no crash.
- [DV7.2][device][owner][new-build] Probe how the Shield's Dolby Vision decoder handles, inside a
  converted Profile 7 stream, an AU without an RPU and an AU that repeats the previous AU's RPU, with a
  `debug.nuvio.*` switch that drops or repeats the RPU on every Nth AU. Gate: the HUD, logcat and the
  owner's TV reading for both cases in the log.
- [DV7.3][desk] Failure handling from DV7.2's result: a failed or refused RPU is replaced by the last good
  converted RPU for at most 3 AUs and then dropped; the run resets at every flush, seek and release;
  `use_prev_vdr_rpu_flag` is resolved in decode order in the extractor. A borrowed RPU is rewritten with
  `scene_refresh_flag` cleared, which the bundled libdovi C API cannot do: an entry point in DV2.2's
  staticlib, or a rebuilt libdovi with a setter. Gate: unit tests for the borrow run, its reset and a
  `use_prev_vdr_rpu_flag` fixture; every borrowed RPU has `scene_refresh_flag` 0 and a valid CRC. Needs:
  DV7.1, DV7.2, DV2.2.
- [DV7.4][desk] The per-RPU fallback from mode 2 to mode 1 on every path (in-band Matroska
  `DolbyVisionMatroskaTransformer.kt:453`, MP4 `dovi_bridge.cpp:757`, TS `dovi_bridge.cpp:878`), with
  `docs/shield-todo.md:49` kept accurate. Gate: unit tests per path that a mode-2 failure is retried in
  mode 1; the HUD's mode count shows the mode used.
- [DV7.5][desk] One log line per Dolby Vision load: conversion taken or not, with the first reason in a
  fixed order (setting, `DeviceProfile`, revert switch, profile, mode, abandon). Files: a new fork-owned
  helper beside `PlayerRuntimeControllerInitialization.kt`, with one wiring line there (the `DV7_` log
  block). Gate: unit tests for each reason.
- [DV7.6][desk] In hdr-analyze (its step WS6.7), an offline fixed-pixel HDR10 test clip in three
  Profile 8.1 variants that differ only in their RPUs: an identity control, a mapping canary whose
  chroma mapping turns the picture green on a device that applies the 8.1 mapping (like the 8.4
  canary), and a pulse whose L1 alternates
  between a mid value and a maximum of 4095 on a fixed period. Gate: every RPU validates with
  `dovi_tool info` and passes the `dolby_vision` crate's Profile 8 checks, the mapping and L1 read back
  as written, and the three files have byte-identical video apart from the RPU NAL units.
- [DV7.7][device][owner] The DV7.6 clips through Nuvio to the owner's TV, with the expected visible
  difference written down before the session and the playback chain recorded; then one FEL title in
  mode 2 and in mode 1, as a first look only (mode 1 is not FEL_PLAN candidate b, `DESIGN.md` 5.4). Gate:
  the RPUs pulled from the debug log equal the files' RPUs, the owner's readings are in the log, and the
  two G-C rows of the qualification matrix are set; the canary result is evidence for hdr-analyze's
  FEL_PLAN gate 3 on this chain; no default changes. Needs: DV7.6.
- [DV7.8][desk] A FEL RPU provider: complete RPUs from hdr-analyze in the playback manifest, injected in
  the extractor for Profile 7 titles, with a different RPU length per AU allowed, and the title's
  residual statistics (FEL_PLAN candidate d) in the HUD. Starts only when DV7.7's canary passes and
  hdr-analyze has passed FEL_PLAN gates 1 to 4 for candidate b or gates 1 to 5 for candidate c; turning
  it on by default needs FEL_PLAN gate 6. Gate: extractor unit tests with manifest fixtures: every AU
  carries the manifest's RPU, RPU lengths vary per AU, and a different encode of the same title is
  rejected. Needs: DV4.1, DV4.4, DV7.7.

#### DV8: CM v4.0 for CM v2.9 titles

- **Status:** Open. The upgrade is in the player, on by default, with its three level switches, an RPU
  check before the library and L9 decided per track at init (DV8.1, DV8.3; log). Open: the owner's A/B
  on the C9, which decides each default (DV8.2), unlabelled Profile 5 (DV8.4), and the hdr-analyze look
  for CM v2.9 titles from add-on manifests: the player applies it and badges the CM version (DV8.5,
  DV8.6, DV8.8, DV8.9), the C9 check is open (DV8.7).
- [DV8.2][device][owner][new-build] The owner's A/B on the C9 with the CM v2.9 release of the compared
  title: the upgrade off, on with the defaults, and with each level switch changed, against the CM v4.0
  release. Gate: the `DV_CM40` logcat lines for each run, the RPU dump read by `dovi_tool info` as CM
  v4.0 with the expected levels, and the owner's readings in the log; the readings decide each default.
  It runs on a build with DV8.3 (PR #117), where L9 is the same for a run from the start and a resumed
  one; the `DV_CM40: closed:` line of a run names the RPUs upgraded, kept, refused and failed.
- **Owner's reading for DV8.2 (2026-12-22, C9):** on a Profile 7 MEL title with CM v2.9, the picture is better with
  "brightness trims from L2 (L8)" off: with it on, the brightness expansion is not good. The default stays off.
  Still open: the upgrade against off and against the CM v4.0 release, and the L9 and saturation switches.
  Test L9 on a title whose mastering display is not P3-D65, where on and off differ.
- [DV8.4][desk] An unlabelled Profile 5 track that the first sample relabels (`relabelFromFirstSample`)
  takes the transform path, so its RPUs get the L5 rewrite and the CM v4.0 upgrade like a labelled
  one. Today `requiresDolbyVisionTransform` is decided at track init, from the HEVC codec string, and
  never again. The profile has to reach `transformHevcSample` too: the relabelled track has no config
  bytes, so the transformer resolves no profile and its Profile 5 branches do not see the track. Gate:
  an extractor test with an unlabelled Profile 5 file whose RPUs reach the transformer after the
  relabel, with the upgrade on and with the RPU strip on.
- [DV8.7][device][owner][new-build] One Profile 8.1 and one Profile 7 CM v2.9 title requested on the
  add-on desk ("Generate DV look metadata") and played on the C9. Gate: `DV_MANIFEST: … accepted`,
  `DV_CM40: closed:` with every upgraded RPU carrying the look and none rejected, a dump that `dovi_tool
  info` reads with L254, L1 equal to the source's, L3 minimum and maximum neutral and an average constant
  within a shot, L8 at indexes 1 and 27; the owner's A/B against the setprop `off` is in the log. Needs:
  DV8.2. hdr-analyze WS4.9 (PR #189), add-on H1.28 (PR #188, deployed) and DV8.6 are in; the desk
  already offers a never-requested Dolby Vision release, so H1.29 (button label, re-offer) does not
  block it (agent decision, 2026-12-09).

#### Owner decisions

- Decided 2026-10-22: the static 8.4 L1 is 0 / 1283 / 3079 with the V29 average floor (DV3.2, A.3).
- Decided 2026-10-23: DV1.4 closed on the owner's eye check of the 8.4 bt2100 and canary files; the
  `dovi_tool` checks and the other G-C rows move to DV1.8.
- Parity tolerances. Proposal: for identical frames, per-shot L1 median within 4 codes and maximum
  within 16 codes of the desktop; for approximation policies, the error table of DV1.5 decides.
- Whether static HDR10 → 8.1 is ever on by default (after G-E).
- Decided 2026-11-14: a PC running hdr-analyze is an acceptable dependency. Manifests made ahead of time
  are the main path (DV4); on the Shield only idle analysis (T2) is scheduled.
- Decided 2026-12-22: T3 stays parked until the owner revives it; Q5.7, which it waited for, was dropped.
- Whether Profile 7 FEL titles stay on mode 2 on Nvidia after DV7.7, and whether an RPU-only FEL
  provider (DV7.8) is wanted once hdr-analyze has measured what it gains; a default change needs
  FEL_PLAN gate 6 (real playback against dual-layer playback of the disc).
