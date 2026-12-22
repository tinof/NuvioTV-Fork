# Plan: the look for CM v2.9 titles (approved, 2026-12-09)

Written by fable-planner; anchors spot-checked by the main session. Approved by the owner on 2026-12-09.
Roots: `F` = this repo, `H` = hdr-analyze, `A` = stremio-subtitles-add-on (origin/main 1c3ef72).

Owner decisions (2026-12-09): keep the colorist's L1; L3 is only the look's mid-tone lift on it (no cap; overshoot counted); look on top of the colorist's trims (600-nit L8 from the look alone); Profile 8.1 and 7 only; desk button "Generate DV look metadata", CM v4.0 releases refused with "This release already carries CM v4.0 metadata; the player keeps it."

Gemini 4 Neon plan check (2026-12-09): six P1 findings, all confirmed in the code and folded in (BlockAdditional site, track guard, Tracks-before-Info hook, H1.29 ordering, overshoot flag through JNI, JSON L3 sign).

## Steps

| ID | Repo | Step | Needs | Hard |
|---|---|---|---|---|
| WS4.9 | hdr-analyze | `mkvdovi manifest` admits labelled Profile 8.1 and Profile 7 input with CM v2.9 and measures its base layer. Final refusals exit 65 with one reason line. | none | yes (direct analysis of a DV MKV is unverified) |
| H1.28 | add-on | Worker hands DV releases to mkvdovi, maps exit 65 to a final answer, pins the WS4.9 commit. | WS4.9 | no |
| H1.29 | add-on | Desk button "Generate DV look metadata" for DV releases; DV releases already answered "not needed" become requestable again. Deployed only after H1.28's `modal deploy`. | H1.28; not concurrent with H2.1 | no |
| DV8.5 | fork | `libnuvio_rpu.so` writes a manifest shot's look into an upgraded RPU. | none | yes |
| DV8.6 | fork | A DV track fetches, checks and matches its manifest; every upgrade site takes the AU's shot. | DV8.5 | yes |
| DV8.7 | fork | Device gate on the C9. | all above, `modal deploy`, DV8.2 | device |

## Approach

- The manifest is the ordinary `--look auto` manifest of the title's HDR10 base layer. No schema change, no new key (unknown keys inside `look` are refused, `H/docs/PLAYBACK_MANIFEST.md:302-304`).
- WS4.9 does not touch `dovi_rpu_builder` (no diff `cacc0af..b563118`), so the fork pin stays.
- Shots are the analyzer's; the stream's `scene_refresh_flag` stays as authored.
- A labelled DV track never reaches the existing manifest path (`MatroskaExtractor.java:4509` requires `dolbyVisionConfigBytes == null`). Old APKs fetch the manifest and ignore it.
- DV8's switches choose the base the look's deltas add to. Defaults: 100-nit L8 = colorist saturation pair + look saturation delta, plus the look's power.

L3 rule (owner, 2026-12-09: "lift on colorist L1"): the stream's L1 is written back as read; L3 adds only the look's mid-tone lift, a constant per manifest shot. The lift is derived in Rust from version 1 as it is: `shots.avg[i]` is the measured mean, unclamped (`H/docs/PLAYBACK_MANIFEST.md:146`), and `look.l3.avg[i]` is `avg_target(m)` minus the generator's written average (`H/mkvdovi/src/look/mod.rs:232-252`, written = `L1::clamped`, `H/dovi_rpu_builder/src/builder.rs:47-50`). So `lift = avg_target(m) − m`, with no copy of 595 and 0.51 in the fork. A per-frame formula on the colorist's average was rejected: it halves the colorist's variation below 1214 codes and was not fitted on colorist L1.

Rust arithmetic in a refactor of `upgrade_cm_v40` (`F/native/rpu_builder/src/cm_upgrade.rs:84-126`):

```
m       = shots.avg[i]
written = L1(shots[i]).clamped(rpu.l1_avg_pq_cm_version).avg_pq
target  = clamp(written + (L3Offsets.avg_pq_offset[i] - 2048), 0, 4095)       // parsed, biased field
lift    = clamp(min(target - m, target - rpu.l1_avg), 0, 2047)                // DV8.9; was target - m
L3.min_pq_offset = L3.max_pq_offset = 2048
L3.avg_pq_offset = 2048 + lift          // no look L3, or no L1 block in the RPU: 2048 on all three
base       = level8(l2_100, l8_from_l2), else a neutral index-1 block
for each of slope, offset, power, chroma_weight, saturation_gain, ms_weight:
    L8[1].field = clamp(base.field + look_l8_100.field - 2048, 0, 4095)
                                        // `auto` moves only power and saturation_gain
L8[1] all neutral: not written; every other look L8 target (index 27) as carried
stream L2 whose target_max_pq equals a look L2 target:
    saturation_gain = clamp(l2.sat + look_l2.sat - 2048, 0, 4095)
```

No L2 block is created. An RPU that already has CM v4.0 returns `None`, as today.

WS4.9 adds one sentence to `PLAYBACK_MANIFEST.md` and a fixture test pinning the JSON identity `written + look.shots.l3.avg[i] − shots.avg[i] = avg_target(m) − m` (the JSON offset is signed; only the parsed `L3Offsets` is 2048-biased, `F/native/rpu_builder/src/manifest.rs:388`; fixture `hdr10_81_look.dvmanifest.json`: 819 + 138 − 709 = 248), so a later change to the written-average rule fails there first. `dovi_rpu_builder` and the fork pin stay untouched.

Changed by DV8.9 (owner, 2026-12-22): the lift stops at the look's target on the RPU's own L1 average.
Retail CM v2.9 averages sit on the 819 floor in most dark shots (100%, 86% and 70% of the frames of three
retail cuts), while the measured mean lies below it, so the whole lift counted that rise twice. On one
film's manifest, 44% of the frames have a measured mean below 819; with the stream at the floor, the
median dark shot landed at 1120 against a target of 901. The lift only shrinks, never grows: a studio average
below the measured mean still gets `target - m`.

## Files

- WS4.9: `H/mkvdovi/src/pipeline/manifest/mod.rs:390-446` (`admit_input`, `refusal_hint`); refusals exit 65 (no DV record via `verify/dv_record.rs probe_input`, CM v4.0 via `metadata::sample_rpus`, Profile 5, `--look off`); `H/mkvdovi/src/main.rs:142-143`; `H/docs/PLAYBACK_MANIFEST.md`.
- H1.28: `A/scripts/dv_worker.py:312-315` drop DV refusal, `:457-458` exit 65 → `not_hlg` with reason; `A/modal_worker/hlg_app.py:44` `HDR_ANALYZE_SHA`.
- H1.29: `A/src/stremio_subtitles/synced_store/dv_jobs.py:59,167`; `dashboard/context/dv_line.py:53-116`; `routes/dv_jobs.py:51`.
- DV8.5: `cm_upgrade.rs`, `manifest.rs`, `ffi.rs` (22nd export, with an out array `[code, flags]` whose flag reports L1 avg + lift > L1 max, for the overshoot counter), `native/rpu_builder/README.md`, `scripts/verify_native_apk.py:17-21` (`RPU_BUILDER_MARKERS` gains the export); `DoviRpuBuilder.kt`, `PlaybackManifestSession.kt`, `FakePlaybackManifestNative.kt`. L8[1] sums all six `(look − 2048)` deltas onto the base (identical for `auto`, correct for a custom look file); an all-neutral L8[1] is not written (`--look l3`).
- DV8.6: `DolbyVisionExtractorsFactory.kt:116-119` (fetch also when `cmV40Upgrade != null`); three hooks in `MatroskaExtractor.java`: identity at `:4725`, ticks and lace count at `:2868`, and `Track.onTimestampScaleKnown` (`:4918-4933`) for a file whose Tracks precede Info (today it only notifies converted tracks). The `:4725` hook fires only for `!isDolbyVisionConverted()`, `dolbyVisionConfigBytes != null`, and Profile 8 with compatibility ID 1 (`DolbyVisionBaseLayerColor.compatibilityId`) or Profile 7 with `config.shouldConvert(7)`: `shouldTransform` (`DolbyVisionMatroskaTransformer.kt:366-374`) is also true for converted HDR10/HLG, Profile 5, 8.4 and any track under `stripHdr10PlusSei`. New `DvCmV40Look.kt`, opened with `DvManifestLook.fromSwitch()` as `applyLook` and closed in `onRelease()` (`:330-334`). `DolbyVisionMatroskaTransformer.kt`: feed at `:452`; the shot reaches the two in-band upgrade sites `:669-671` and `:779`; `:648` (`convertedRpu`) is the BlockAdditional path only (via `convertRpuNal` at `:204`) and keeps plain DV8 with no shot; reset at `:361`. `DvCmV40Upgrade.kt` logs and counts.

## Tests and gates

- WS4.9: `p8_clip` and `profile7_mel_source` fixtures: `shots`, `look`, `rpu` equal the RPU-stripped twin; every packet passes `AuMatcher`; refusals exit 65.
- DV8.5: `cargo test` and `cargo test --features jvm-tests` (README `:62-81`), plus Kotlin tests for `DoviRpuBuilder` and `PlaybackManifestSession`; the overshoot flag asserted; no look = byte-identical; lift = `max(m, round_ties_even(595 + 0.51 m)) − m` for m below 819, between 819 and 1214, above 1214 (lift 0), and m at its maximum; L3 min/max 2048 even when the manifest's are not; two RPUs of one shot with different L1 get the same L3 and keep their L1; lift never negative; no look L3 or no L1 keeps 2048; L8 clamps; four switch combinations; no L2 created; CM v4.0 kept.
- DV8.6: JVM tests with fake native: shot reaches both in-band sites, BlockAdditional (`:648`) gets no shot, rejection drops to DV8, seek resets, `applyLook = false` gives plain DV8, Tracks-before-Info file gets its look (as `MatroskaRpuInjectionTest.kt:513`), converted HDR10/HLG, Profile 5 and 8.4 tracks open no second session, overshoot counter in `closed:`; `ProtectedDvExtractorTest` and `ShotListDvRpuSourceTest` green.
- H1.28/H1.29: `make check` (+ `make design-press` for H1.29); `modal deploy` after H1.28 merges.
- DV8.7: one P8.1 and one P7 CM v2.9 title from the desk; `DV_MANIFEST: … accepted`, `DV_CM40: closed:` all upgraded with look; `dovi_tool info` shows L254, L1 equal to the source's, L3 min/max 2048 and an average ≥ 2048 constant within a shot, L8 at 1 and 27; owner A/B against setprop off.

## Risks

- Closed by DV8.9: the lift was sized on the measured mean alone, so where the colorist's average sat well above it, the sum overshot the look's intent. `DV_CM40: closed:` counts RPUs whose L1 average plus lift passes their L1 maximum. Not verified how close colorist averages are to measured means on real CM v2.9 titles.
- WS4.9 (hdr-analyze PR #189) found that `--mdfix` already analyses the DV container directly.
- WS4.9 added a FEL fixture. Unlabelled DV would take the HDR10 path (refusal test covers it). Shot start without scene refresh: counter added. Host down: up to 3 s added to a DV start. L2 change provable only in Rust tests (C9 ignores L2 under L254). Modal cost grows. `dv_worker.py` at 730 of 800 lines.
- `dvManifestEnabled` gates the lookup (`PlayerSettingsDataStore.kt:401`); with it off there is no look.

## Out of scope

Profile 5, CM v4.0 sources, MP4/TS, unconverted Profile 7, BlockAdditional RPUs, HLG look, regenerating manifests, a settings row.

## Builders

opus-professor for WS4.9, DV8.5, DV8.6; H1.28 and H1.29 routine (T3 Gemini or main); DV8.7 device step in main.
