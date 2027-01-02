# Nvidia Shield: defaults, switches and device reference

This is the reference for the Shield pass on branch `perf/shield-pass` (October 2026): what changes on Nvidia,
how to revert it, and how to check it on the device. Open work is in [`ROADMAP.md`](../ROADMAP.md) and its
history in [`ROADMAP_LOG.md`](ROADMAP_LOG.md). The pass is tuned for a Shield TV Pro 2019
(`mdarcy`, Android 11 / API 30). Facts about the box:
- Shield Experience 9.x is Android 11 on every model.
- The system "Match frame rate" exists only from 9.2 (beta).
- AI upscaling covers 60 Hz HDR10 on the Pro from 9.1.
- There is no AV1 hardware, no HDR10+, and no DV profile 7 FEL.

## Installing a debug build next to the release app

A manual run of "PR Full Debug Build" builds `com.nuvio.tv.test.shield`. The `app_id_suffix` input defaults to
`.shield`. The APK installs beside the release app, shows as "Nuvio Arc Debug", and keeps its own settings and
logins.

When the repo secret `DEBUG_KEYSTORE_BASE64` is set, every run signs with the same key, so a newer debug build
updates the last one in place. Without it the run uses a throwaway key. The run log prints each APK's package and
SHA-256 certificate digest. A manual run stops with an error when `NUVIO_SUPABASE_URL` is missing from the
`LOCAL_PROPERTIES_BASE64` secret, because account login would not work in that APK.

Install `app-full-arm64-v8a-debug.apk` from the `full-debug-apks` artifact with `adb install -r`.

Since the sync of 2026-11-11, upstream's `app/build.gradle.kts` takes the version from `-ParcVersionCode` and
`-ParcVersionName`. Without them it falls back to 1568 / "1.1.0-nt.9.2", below the fork builds already installed.
`scripts/shield_build_install.sh` passes 1580 / "1.1.0-nt.10.shield" (51839059b), so `adb install -r` takes a local
build as an update. Set `NUVIO_VERSION_CODE` and `NUVIO_VERSION_NAME` to override them; keep the code above the
installed one. The cloud build passes the same values. This repo's CI and release builds pass neither, so they get upstream's 1568 default.

## Nvidia defaults set without measuring

The owner chose to take the likely-better side of each open question on Nvidia now. Each one:
- applies only when `Build.MANUFACTURER` is NVIDIA (or only on `mdarcy`, where the table says so);
- yields to a saved user setting where one exists;
- can be reverted with its switch.

Set a switch with `adb shell setprop debug.nuvio.<name> <0|1>` and clear it with
`adb shell "setprop debug.nuvio.<name> ''"` (the quotes must reach the device: adb drops a bare `""`
argument and `setprop` fails). Either value works on any box (for on/off switches `true`/`false`,
`on`/`off` and `yes`/`no` work too; the number switches take a number and revert only with the value the table
lists). Restart playback, or the app for the rows marked *app*.

| What changed on Nvidia | Switch (revert value) | What to look at |
|---|---|---|
| TrueHD/DTS-HD take the fork's IEC61937 packer by default, as on every box: since PR #42 "System Passthrough" reads as off unless saved, as upstream has it. Since the sync of 2026-11-11, plain DTS at 44.1 or 48 kHz takes this own IEC track too (upstream 5acc8e739). The AAC-to-DTS core transcode stays on Android's DTS output. Upstream's TrueHD keep-alive through seek, pause and resume (3aeb1e180, tightened in 2064a052d) runs on this path. A saved "System Passthrough" on sends them to the platform sink instead, where AudioFlinger's SPDIF encoder wraps them as IEC61937 at 192 kHz (ROADMAP Q1.2). | `hbr_iec` (`0` = platform sink for TrueHD, DTS-HD and plain DTS; `1` = packer) | The AVR's Atmos / DTS:X indicator, A/V sync, the HUD underrun row, the AVR relocking after a seek or pause |
| TrueHD/DTS-HD passthrough buffer caps ×2, on the platform passthrough route only (the packer never reads it); read when a title starts | `hbr_buffer_scale` (`1`) | Underruns, `dumpsys media.audio_flinger` |
| A TrueHD/DTS-HD track that the platform sink plays keeps tunneling. Inert on mdarcy SE 9.2.4 (no decoder tunnels) | `hbr_tunnel` (`0`) | `PLAYBACK_TUNNELING: requested=… applied=`, stalls |
| The surround decision uses the stereo / 5.1 / 7.1 probe union and the HDMI channel count. Since the sync of 2027-01-02 upstream decodes all sound when the box claims every bitstream format and the HDMI plug lists only PCM (logcat `SURROUND_SCREEN_PCM_ONLY`); that check reads the plain probe, not the union, and this switch does not turn it off (manual format mode does) | `audio_probe_union` (`0`) | Settings > Advanced > Source & hardware |
| A track-AFR mode switch under tunneling with TrueHD/DTS-HD takes audio and video down and up together. Inert on mdarcy SE 9.2.4 (no decoder tunnels); `1` now forces it without tunneling too | `afr_quiesce_av` (`0`) | First play of a 24p TrueHD title: `Track AFR settle complete: … quiesced=AUDIO_AND_VIDEO`, and no stuck loading screen |
| AFR settle hold of 0.6 s instead of 2 s (Q2.5, PR #43), on the track-AFR path and (since round 3) the pre-start path. Since the sync of 2026-11-14 it is the floor of upstream's settle wait (d14c13cbc): 0.6 s from the stabilized switch, then until the HDMI audio link is back, at most 3 s more. A longer saved "Delay after refresh rate change" wins. The pre-start hold runs while the player prepares, so it delays only a first frame that arrives before it ends (Q2.7). Since the sync of 2027-01-02 the floor also holds in upstream's wait that a corrected frame rate can cut short (`settleOrCorrect`) | `afr_settle_ms` (`2000` = upstream's wait, counted from the switch request) | Logcat `Switching display mode` → `Display mode switch stabilized at … after N ms` → `Track AFR settle complete:` / `Preflight AFR settle complete: holdMs=` |
| 25 and 29.97/30 fps titles take the exact refresh rate before the doubled one (Q2.8). Upstream prefers 50 and 59.94/60 Hz again since the sync of 2026-11-14, and 4K50 Dolby Vision dropped the HDMI link on this chain (2026-10-28). A display without the exact rate still gets the doubled one. Interlaced 25 and 29.97 sources lose the field rate this way. Since the sync of 2026-11-16 upstream has an "Allow 25 and 30 Hz" setting (`afr_allow_25_30_hz`, off by default, 91ed74d65) for the same order; on Nvidia the exact rate comes first with that setting off too, so it reads off while 25p plays at 25 Hz | `afr_exact_first` (`0` = upstream's order, which then follows "Allow 25 and 30 Hz") | Logcat `Switching display mode` on a 25 fps title names 25 Hz; no HDMI hotplug storm on HLG 25p as Dolby Vision |
| A tunneled start waits for the real first frame (only for decoders seen reporting frames) | `tunnel_real_first_frame` (`0`) | The loading screen ends with the picture |
| Dolby Vision plays untunneled | `dv_no_tunnel` (`0`) | DV signalling on the TV, sync |
| With "Convert HLG and HDR10+ to Dolby Vision" on, an HDR10+ MKV plays as Dolby Vision 8.1 with L1 from each AU's HDR10+ SEI (ROADMAP DV3.1) | `dv_hdr10plus` (`0` keeps PQ native) | The TV's Dolby Vision badge; logcat `DV_INJECT track N: HDR10+ 8.1`; the DV2.8 dump compared with `dovi_tool` (`scripts/rpu_dump_to_bin.py --order pts`) |
| An HDR10+ track that converts to Dolby Vision 8.1 takes the mastering display and content light level of its SEI for what the container does not state (ROADMAP DV3.4) | `dv_sei_static` (`0` = the container and the defaults, as before) | Logcat `DV_INJECT track N: HDR10+ 8.1, … origin …, SEI states …`; dark scenes, saturated colours and highlights on the TV |
| Hardware DV decoders are tried first on DV displays | `dv_decoder_first` (`0`) | HUD "DV decoder" and "Decoder" rows on P8.1 and converted P7 |
| DV7 Auto converts with mode 2 (8.1 with no-op mapping; falls back per RPU to mode 1) | `dv7_manual` (`0` = mode 1) | The TV's DV info on one FEL and one MEL title |
| HDR10 metadata injection on DV strip is on by default (a saved value wins) | Setting "Inject HDR10 metadata on strip" | The TV's HDR info screen: mastering / MaxCLL |
| HDR video ignores the view-scaling aspect modes and plays at Fit (ExoPlayer) | `hdr_zoom` (`1` = allow) | `dumpsys SurfaceFlinger` keeps the video on an overlay plane |
| mpv tone mapping `bt.2446a` with no peak detection | `mpv_tonemap` (`0`) | HDR on an SDR TV through mpv |
| Full swap refuses a single thumbnail decode even with MemAvailable 200 MB above the decode floor (`mdarcy` only). NuvioTV 1.1.0-nt.7.1 (4f7c16200) allows that on 3 GB boxes; the fork's device data from round 3 says no on this box. The refusal also covers the small-box room of upstream's e8cec44a6 (SwapFree 48 MB or more, floor + 300 MB), and the lift after a 4K hardware decoder closes from upstream's f28fb06c6 (sync of 2026-11-03), which needs a low-RAM box and so never runs on `mdarcy`. Other boxes now log `swapRoom=true`. | `thumb_swap_room` (`1` = allow; `0` turns it off on every box) *app* | Logcat `ThumbMem init … swapRoom=false`, refusals `SwapFree … MB < 64` |
| AV1 trailers need a hardware decoder, so the Shield takes H.264 or VP9, or the HLS or progressive source when YouTube offers only AV1. NuvioTV 1.1.0-beta.7 accepts any decoder that claims the format, Android's software AV1 one included. | `trailer_av1_hw` (`0`) *app* | Logcat `Trailer adaptive: …/<height>p/<codec>` never shows AV1 |
| Trailers give no frame-rate hint, so only the film player's frame-rate matching switches the HDMI mode. Upstream's seamless hint is a plain rate request on Android 11. | `trailer_rate_hint` (`1` = upstream's hint) | No HDMI mode switch while a Home trailer plays |
| Low-RAM tier comes from device RAM when buffers are off-heap. Since the sync of 2026-12-02 this also keeps upstream's cut of the DV7 back buffer (2cd82e788) off the Shield | `lowram_from_ram` (`0`) *app* | Logcat `BACK_BUFFER_RESOLVED: … lowRam=` |
| Video codec queueing is async (from the first pass) | `async_codec` (`0`) | HUD dropped-frame row on 4K60 HEVC and an 80+ Mbit/s DV remux |
| Auto frame-rate matching starts in "On start" mode: no mode switch at Stop, so the TV keeps the film's rate (R2.4; Start/Stop before). A film that took another resolution still switches back | Setting "Frame Rate Matching" | Turn off the Shield's own "Match frame rate" while Nuvio AFR is on |
| When the player switches back after Stop ("On start/stop", or a film that took another resolution), it waits 750 ms, until the player surface is gone (round 3), then waits for the film's video decoder release, as upstream does. Since the sync of 2026-12-17 the 750 ms start after upstream's held player release (`PlayerExitSlot`), not at Stop. Since the sync of 2027-01-02 the switch-back is in `PlayerDisplayModeExitEffect.kt` and also runs on leaving the sound sync test | `afr_restore_delay_ms` (`0` = at once; up to 5000); `afr_restore_skip` (`1` = stay on the content rate); `afr_restore_decoder_wait` (`0` = plain restore, no decoder wait) | Logcat `Restoring display mode after 750ms`; no black screen or ANR after Stop |

### Switches that apply on every box

These are not Nvidia defaults. They are test and repair switches that work the same on any box.

| Switch | Default | Values | What it does |
|---|---|---|---|
| `thumb_swap_rule` | on (round 3, the Shield too) | `0` relaxes it | Full swap refuses strong seek thumbnails. With `0`, full swap refuses only below 900 MB MemAvailable. Logcat `ThumbMem` `session strongBox=…: <reason>` |
| `render_trace` | off | `1` | Logs `RENDER_TRACE: pts=… releaseInMs=…` (tag `NuvioRender`) every 240th video frame |
| `sw_av1` | off | only the literal `1` | AV1 takes the software decoder even when a hardware one exists |
| `aml_unstable_pts` | off | only the literal `1` | Asks Amlogic decoders to rebuild decode-order timestamps themselves; ignored on other chips |
| `clear_audio_rejections` | unset | any new token of 1–64 characters except `0` | Clears the learned audio-format rejections once per profile for each new token. Logcat `Learned audio rejections reset` |
| `thumb.backend` | auto (mpv first, then ff60) | `ff60` or `mpv` | Forces the FFmpeg backend of `libnuviothumb`. Read once per process, so set it before the app starts |

Changes for every device in this round:
- Controller buttons in the player get default jobs: L1/R1 seek, X play/pause, Y subtitles. They can be
  rebound on the remote-buttons page.
- Native libraries unpack at install again since the sync of 2026-12-02 (`useLegacyPackaging = arcBuiltInUsenet`,
  true by default, merge 773ce22d7): upstream's built-in Usenet engine runs as a program from `nativeLibraryDir`.
  From the sync of 2026-10-26 until then they loaded straight from the APK (1929fe0d7, aa9ef82d1). The owner took
  upstream's value (2026-12-02); a build with `-ParcBuiltInUsenet=false` loads them from the APK, without the
  Usenet engine.
- `libnuviothumb` is tuned for Cortex-A57 on arm64.
- Localhost streams report the real HTTP status, so expired links (404/410) and 416 retries are handled (fix on fork
  main). NuvioTV 1.1.0-beta.7 ships its own rebuild of the class that still reports 404/410 as 400; the fork's
  AAR replaces it (`app/libs/README.md`).
- When the decoder list cannot be read, a DV5 MKV takes the HEVC remap.
- The HUD queue row says `default (async)` on Fire TV API 28+.
- The episode-options dialog no longer draws the page's pre-blurred glass.
- New strings are translated in every locale, `audio_tunneled_sub` included.
- Audio for every device (not Nvidia-gated): on leanback boxes below API 33 the HDMI route holds under an idle
  Bluetooth pin, the lossless track default follows the passthrough policy, and the stall ledger is keyed by
  decoder (c36153c3a, d02a4efb5, 2e98bb12c, caaf081ae). Since the sync of 2026-11-11, upstream's transcode
  exception (fc879c6da) applies on top of the passthrough policy, on every box. A lossless pick that would be
  transcoded gives way to a surround track that plays directly. Device check: with a paired but idle Bluetooth
  headset, TrueHD still bitstreams (logcat `PASSTHROUGH_RETURN hdmi-under-bluetooth-pin`).
- Two races found by flaky tests are fixed: a failed meta lookup could stick for the whole session, and a
  profile switch right after start could keep the old profile's watched list.

### Upstream defaults taken with the sync of 2026-10-20

`perf/shield-pass` was rebased onto ysosrs123's 1.1.0-nt.7.3 (official NuvioTV 1.1.0-beta.7). Where upstream
changed a setting this pass also sets, the fork's value stays (the rows above that name upstream). Where this
pass has no setting, upstream's new default applies on the Shield too, with no fork switch:
- Automatic speed-up is on: it adds and hands back parallel downloads as a film needs them.
- The parallel-download limits rise to 8 connections (16 with native memory) and 128 MB chunks. The chunk
  ceiling on the Java heap still follows the heap rule (`MemoryBudget.lowHeap`), not the fork's RAM tier.
- The Android TV home screen gets a Continue Watching channel and Watch Next entries, synced at boot by a boot
  receiver.
- The Stats panel shows the Dolby Vision detail rows (DV HDR, CM, levels, L1, L5) only for native DV7 FEL, so
  never on the Shield. The fork's "DV decoder" row still shows on every DV stream.

Measurements taken before 2026-10-20 predate these defaults.

### Upstream defaults taken with the sync of 2026-10-26

`perf/shield-pass` was rebased onto ysosrs123's 1.1.0-nt.8.1 (official NuvioTV 1.1.0-beta.8). Where this pass
has no setting, upstream's new default applies on the Shield too, with no fork switch:
- Seek thumbnails start on from 2,600 MB of reported RAM (25ac9a184), so the Shield TV Pro 2019 (2946 MB) starts
  them on. The fork's `thumb_default_on` gate and switch are gone; the switch could no longer turn them off.
- libass always renders through upstream's GL atlas pipeline (4f2fd58e2). The render type is kept only so saved
  values parse, so the fork's canvas-overlay default and its `libass_overlay_canvas` switch are gone. A new render
  scale setting defaults to Full; libass itself stays off by default.
- Frame-rate matching picks the exact refresh rate before the doubled one (bbdac4577). On a chain without QMS, PAL
  25p now switches to 25 Hz instead of 50 Hz. Since the sync of 2026-11-14 the doubled rate comes first again for
  25 and 29.97/30 fps (d14c13cbc); see that section.
- Buffer sizing keeps a 28 MB margin instead of 100 + 40 MB (47d1c5834), so about 112 MB more buffer can be sized
  at start. Chunk sizes gain a 12 MB step (5ff59fca0). Seek thumbnails fetch with up to 4 lanes while playing
  instead of 3 (5ea64a68c). Since the sync of 2026-12-02 a box of up to 3.2 GB whose swap is used up (under 50 MB
  free) at a film's start keeps 164 MB (100 + 64) instead (`BufferSizing.sizingMarginMb`), so the Shield with full
  swap starts a film with a smaller buffer.
- The image disk cache follows upstream's rule (126b4b389). The Nvidia `image_cache_tier` row was retired with
  the sync of 2026-11-16, when upstream's rule gave every box 500 MB with 4 GB or more free.
  Pictures are decoded at most at screen size.
- Addons get 60 s to answer, with an "Addon response timeout" setting (9f27af2b0, 0f6a84041).
- Night mode, dialogue boost and a limiter are new audio settings, off by default and PCM only (a1359b2e6).
- The FFmpeg module mixes the LFE into stereo downmixes at -6 dB (a1359b2e6). The committed decoder AAR is still
  the fork's, built before that change, so only local module builds have it (`app/libs/README.md`).
- Updates can install in the background on Android 12 and newer, off by default. The Shield (Android 11) still
  asks before installing. Since 2026-12-12 a build with an application id suffix, such as `.shield`, does not
  check for updates.

Measurements taken before 2026-10-26 predate these defaults.

### Upstream defaults taken with the sync of 2026-10-27

`perf/shield-pass` was rebased onto ysosrs123's 1.1.0-nt.8.2. No upstream change touched a value this pass sets,
so there is no new Nvidia gate. Upstream's new defaults apply on the Shield too, with no fork switch:
- A "DTS-HD and DTS:X passthrough" setting (`dts_hd_tv_passthrough`, default Standard; ee09d86fc, d55a0681d,
  77eb738f3) sends DTS-HD and DTS:X through Android's own path on a TV panel that plays out of its ARC/eARC port.
  The row shows only on such a panel (`ro.hdmi.device_type` "0"; the Shield reports "4") and is greyed out while
  System passthrough is on, so it never appears or applies on the Shield. Since the sync of 2026-11-11, while it is
  active it also keeps plain DTS off the own IEC track (5acc8e739).
- The addon response timeout choices stop at 60 s (ee09d86fc). A saved 90 or 120 s reads as 60 s. The default
  stays 60 s.
- The Device Assessment suggests turning Custom network off ("Connections: Automatic") whenever Automatic
  speed-up is on (65c13275e).
- On a 429 from TorBox, pieces wait together behind one back-off, and Automatic speed-up remembers the start
  piece size per server (3baaf5c4d).
- 4K seek thumbnails try the lighter copies first (d2901bd5e).

Measurements taken before 2026-10-27 predate these defaults.

### Upstream defaults taken with the sync of 2026-10-31

`perf/shield-pass` was rebased onto ysosrs123's 1.1.0-nt.9. The one value this pass sets that upstream touched is the
`thumb_swap_room` row above, kept on `mdarcy`. These apply on the Shield too, with no fork switch unless a row says so:
- A film's buffer grows back after it was sized down: 32 MB steps after 60 s of quiet, towards the unsized budget
  (c5b872833). On `mdarcy` that is about 500 MB, the opposite direction to the open Q5.4. Near-full swap blocks growth
  unless 300 MB of room remains. Sizing no longer keeps the 32 MB arena reserve, and the first start of a heavy film
  can wait up to 6 s for a cushion, on top of the AFR settle hold.
- The player build waits up to 500 ms, not 100 ms, for Home to release pictures (c5b872833).
- With "Release decoder in background" on, leaving the app with the player open releases the decoder; playback
  rebuilds paused at the saved position on return (0b9269276). It does not switch the display mode back. Since the
  sync of 2026-11-11 the setting is off by default, so the decoder stays (3412e2803). Since the sync of 2026-11-14
  a player that holds 500 MB or more of buffer is released anyway (d14c13cbc).
- Tunnelled playback is skipped while a USB audio output is listed; below API 33 any listed USB output counts
  (2a32c1532).
- ASS render mode defaults to Overlay (d5da6bcaa). The new Video Effect mode tone-maps HDR to SDR and is refused on
  Dolby Vision, native FEL and tunnelled playback.
- Dimming the player controls on HDR video is off by default (0d08672f5).
- Night mode: Strong is stronger, and a toggle returns to the last level, Medium by default (3d619c993, 95c39db81).
  It is PCM only. A new remote job has no default button.
- Seek thumbnails read keyframes in multi-range batches, holding up to 48 MB on a strong box and 16 MB otherwise
  (e8cec44a6). `mdarcy` has a 384 MB heap and no heap reading of this yet.
- 4K strip decodes run on 2 lanes outside playback on a session that is not strong, which includes the Shield when
  swap is full at start. Every decode still passes the swap and floor checks (e8cec44a6).
- On strong hardware the keyframe index is fetched while the player opens (e8cec44a6); see S2.3.
- The 1080p-only thumbnail mode is gone; a stored choice reads as All (e8cec44a6).
- Home posters download 8 at a time, at most 2 of them for prefetch (cc1c72fcb).
- Extra downloads remember a server that refused a second connection, and TorBox stays within its request limit
  (9495cb83e).

Measurements taken before 2026-10-31 predate these defaults.

### Upstream defaults taken with the sync of 2026-11-03

`perf/shield-pass` was rebased onto ysosrs123's 1.1.0-nt.9.2. The one value this pass sets that upstream touched is the
`thumb_swap_room` row above: upstream's new lift after a 4K hardware decoder closes now reads it too. These apply on
the Shield too, with no fork switch unless a row says so:
- Seek thumbnails use the hardware decoder by default outside playback, behind the new setting "Hardware decoder for
  thumbnails" (`seek_thumbnails_hardware`, default on) (f28fb06c6). `setprop debug.nuvio.thumb.hw 0` still turns it
  off. S2's thumbnail CPU numbers predate it.
- Thumbnails come from a lighter copy first, and the `seek_thumbnails_from_copy` setting is gone. A second decode lane
  stays on while it gives 1.2 times the pictures per second (f28fb06c6).
- While the stream list is up, the thumbnail copy opens early and its servers count as idle, so more thumbnail
  connections run before a pick (3ef13c226). Early decodes still pass the swap rule.

Measurements taken before 2026-11-03 predate these defaults.

### Upstream defaults taken with the sync of 2026-11-04

`perf/shield-pass` was rebased onto ysosrs123's 1.1.0-nt.10 (official 1.1.0-beta.10). Upstream touched no value this
pass sets. These apply on the Shield too, with no fork switch:
- Subtitle edges are split into an outline size and a shadow. Shadow opacity defaults to 70; outline size and shadow
  follow the old edge choice when nothing is saved (8cc02f73e).
- A new DNS over HTTPS setting (Cloudflare, Google, Quad9, AdGuard or a custom server) defaults to the system resolver
  (32674052c). The playback OkHttp clients resolve through it too, so with DoH chosen the lookup time counts toward
  the `NET_CONN` time to headers.
- Upstream's TrueHD keep-alive now sends filler only once the sound has really run out (2064a052d). Since PR #42 the
  packer is the Shield's default path, so this applies to TrueHD here.

Measurements taken before 2026-11-04 predate these defaults.

### Upstream defaults taken with the sync of 2026-11-11

`perf/shield-pass` was rebased onto ysosrs123's 1.1.0-arc.2 (official NuvioTV 1.1.0). The one value this pass sets
that upstream touched is the lossless track default (the every-device list above). Plain DTS on the own IEC track
is new; the `hbr_iec` row above now covers it. The settle holds stay as the `afr_settle_ms` row has them;
upstream keeps its own at 2 s (replaced by a settle wait in the sync of 2026-11-14).
These apply on the Shield too, with no fork switch unless a row says so:
- Plain DTS at 44.1 or 48 kHz takes the own IEC track like TrueHD and DTS-HD (5acc8e739). `hbr_iec` `0` sends
  it back to the platform sink.
- Android's own DTS and DTS-HD outputs open as stereo, or as 7.1 for lossless, as Kodi does (5acc8e739).
- DTS Express is decoded in the app when FFmpeg is available (5acc8e739).
- A DTS film whose own IEC output fails twice is decoded in the app, with a notice (fc879c6da).
- An MKV or WebM with no declared frame rate holds playback up to 6 s for a probe, then runs track AFR
  (fc879c6da). The fork's settle hold and quiesce apply to that switch.
- A saved frame rate is checked against the track's reported rate, as a seed is (fc879c6da).
- Leaving the app with the player open keeps the decoder, unless "Release decoder in background" is on
  (3412e2803). This makes the release from the sync of 2026-10-31 (0b9269276) opt-in. Since the sync of
  2026-11-14 a player that holds 500 MB or more of buffer is released anyway (d14c13cbc).
- mpv decodes MPEG-4 Part 2 (XviD, DivX) in software and no longer hands it to MediaCodec (8868e2efe).
- The "Convert DV5 to DV8.1" row shows only while Dolby Vision handling converts to DV8.1, with new help
  text (b858c96aa). Before, it was always shown and greyed out.
- Forced subtitles and AutoSync start on when nothing is saved (7bc69ea42).
- Home hero descriptions can auto-scroll when cut off, off by default (5d925b210). The scroll pauses while a
  trailer plays (2670d72de).
- Playback reports go nowhere unless `PLAYBACK_REPORTS_BASE_URL` is set: the example value is now blank. A new
  `REPORTS_SIGNING_KEY` property signs them (86e7aa95a).
- A new `SCOUT_ENABLED` build flag is read from `local.properties` and defaults to false (6760afcce).
- Trakt progress refreshes pause while the app is not visible, and wait 5 minutes between refreshes during
  playback (2792431cb).

Fork rules kept on top of these, on every box, with no switch:
- The AAC-to-DTS core transcode stays on Android's own DTS output, off upstream's new plain-DTS IEC path
  (61bc391c0). Its buffers hold several core frames, which that path cannot pack as one burst.
- The stereo AAC-to-DTS-HD MA transcode keeps its 2-channel IEC carrier (period 2048), which the HT-A9 accepts
  (1282ea139). Upstream now moves lossless DTS-HD to 8 channels; real DTS-HD tracks still move.

Measurements taken before 2026-11-11 predate these defaults.

### Upstream defaults taken with the sync of 2026-11-14

`perf/shield-pass` was rebased onto ysosrs123's 1.1.0-arc.4 (`5575b0be0`, two issue-form commits past the tag). The
one value this pass sets that upstream touched is the settle hold: the `afr_settle_ms` row above now describes it
as the floor of upstream's new settle wait. These apply on the Shield too, with no fork switch unless a row says so:
- After a display-mode switch, playback waits on upstream's settle wait and no longer a fixed time (d14c13cbc): a
  minimum, then until the HDMI audio link reports up, at most 3 s more. The minimum is 2 s on other boxes and the
  fork's 0.6 s on Nvidia. Logcat tag `AfrSettle` prints `settled after N ms (hdmiAudio=…)`. mpv keeps upstream's
  2 s on every box.
- A new setting "Delay after refresh rate change" (Auto, or 3 to 10 s) is shown while frame-rate matching is on
  (d14c13cbc, 2d30534d8). Auto is the default. On Nvidia, Auto means the 0.6 s floor; a saved delay wins over it.
- 25 and 29.97/30 fps titles switch to 50 and 59.94/60 Hz again where the display has them (d14c13cbc). This
  reverses the exact-first order taken on 2026-10-26. On this chain, HLG 25p converted to Dolby Vision goes back
  to 4K50, the mode of the HDMI hotplug storm of 2026-10-28. On Nvidia the `afr_exact_first` row above keeps
  the exact rate first (Q2.8); a build of the sync tip without it switches 25p to 50 Hz.
- 48 fps switches to 60 Hz on a display without 48, 96, 120 or 144 Hz. A video up to 2 % larger than a mode
  (1928x1080, 3848x2160) still counts as that mode (d14c13cbc).
- The 23.976 preference covers 23.95 to 23.988 fps and no longer up to 23.999, on the track and the preflight
  path (d14c13cbc). This touches the open Q2.6.
- Leaving the app releases the player when it holds 500 MB or more of buffer, even with "Release decoder in
  background" off (d14c13cbc). The buffer budget on `mdarcy` is about 500 MB, so a film with a full buffer is
  usually released; playback rebuilds paused at the saved position on return.
- While paused with less than 300 MB of free memory, the buffer stops loading beyond what it holds, until
  playback resumes (d14c13cbc). The open Q5.4 sets no value here.
- When the measured refresh rate differs from the one Android reports, the player shows the display info again,
  and a one-time card offers "Turn off", which saves Frame Rate Matching as off (c113f7eb5). The "On start"
  default above yields to that saved value.
- Home waits 200 ms more before a focused card's lookups when focus steps come less than 450 ms apart
  (bb6c553a8), and the details prefetch waits up to 750 ms after focus settles (04c569908). The S4.2 focus
  debounce candidates now sit on top of these.
- Upstream's new thread caps (24 IO threads, 8 background lanes) apply to 32-bit, low-RAM and 2560 MB-and-under
  boxes only (679ecd174). The Shield TV Pro 2019 (2946 MB, 64-bit) keeps an uncapped IO pool; its new shared
  lane for big background jobs is 16 wide.

Measurements taken before 2026-11-14 predate these defaults.

### Upstream defaults taken with the sync of 2026-11-16

`perf/shield-pass` was rebased onto ysosrs123's 1.2.0-arc.1 (`343b27591`), which merges official NuvioTV
1.2.0-beta.1. Two values of this pass were touched by upstream: the image disk cache, whose Nvidia row was
retired, and the 25/30 fps order, where the `afr_exact_first` row above keeps the exact rate first on Nvidia.
These apply on the Shield too, with no fork switch unless a row says so:
- The image disk cache gives 500 MB on every box with 4 GB or more free (59f6cb471). This covers the Nvidia
  `image_cache_tier` row (300 MB), which was dropped with `debug.nuvio.image_cache_tier`.
- A frame-rate switch is a real mode change. A seamless (QMS) pick is a new opt-in setting,
  `afr_allow_seamless_switch`, off by default, shown only when the display offers seamless rates (91ed74d65).
- An MPEG-TS video on demand without a declared frame rate now waits up to 6 s to learn it, first from the
  stream's own sample times (2.5 s), then from the probe. A live TS is skipped (91ed74d65).
- The seek-thumbnail "before play" choice is gone; every box gets the old Faster behaviour, and a migration
  deletes the saved `seek_thumbnails_before_play` key (91ed74d65).
- Falling back to the next matching source when playback fails is a new setting, off by default: at most 3
  sources, and a 15 s timeout from load to the first rendered frame (c3a27b5e2).
- Playback downloads run on a pool of 24 threads on a 64-bit process (16 on 32-bit) with a 15 s keep-alive,
  instead of 32 core and 64 max threads. Under critical memory pressure a stream keeps at most 2 downloads
  and drops the pieces past the reader's next one (91ed74d65). The Shield runs the 64-bit APK, so it gets 24.
- Dialogs draw a near-solid surface when the box draws no blur (59f6cb471). With the fork's no-live-blur
  visual tier, that is every dialog on the Shield.

Measurements taken before 2026-11-16 predate these defaults.

### Upstream defaults taken with the sync of 2026-11-18

`perf/shield-pass` was rebased onto ysosrs123's 1.2.0-arc.3 (`90fd0be71`), which merges official NuvioTV
1.2.0-beta.2. One value of this pass was touched by upstream: mpv's direct MediaCodec decoding, whose Nvidia row
was retired. These apply on the Shield too, with no fork switch unless a row says so:
- mpv asks for direct MediaCodec on every video through the new "Direct decoding" setting (Automatic, baf30a024).
  This covers the Nvidia `mediacodec,mediacodec-copy` default, which was dropped with its row. After two refusals
  on a box, or with Direct decoding off, mpv falls back to upstream's Auto-safe (`mediacodec-copy`). Not checked
  on the device: the owner plays only through ExoPlayer on the Shield.
- DTS and DTS-HD stay locked through a pause on the own IEC track: silent DTS core bursts fill the pause, and
  unplayed audio is replayed on resume (64f9908df). Every box but a small one gets it, the Shield included. It also
  runs during the stereo AAC-to-DTS-HD MA transcode. Pause and resume on the HT-A9 worked as expected (owner,
  2026-11-19).
- 5.1 AAC goes to an ARC soundbar as Dolby Digital 5.1 through FFmpeg (64f9908df). The AAC-to-DTS transcode leaves
  5.1 AAC on that path. On Nvidia the `audio_probe_union` row above feeds the AC-3 capability this reads.
- Playback download threads on a 64-bit process stay alive for 180 s (90 s on 32-bit), up from the 15 s listed for
  2026-11-16 (64f9908df).
- A new Amlogic FEL setting, "Dolby Vision output" (TV by default; "Box, as HDR10" is `dv_output_box_hdr10`,
  7a9641c05), has no effect on the Shield.
- The fork's Home focus debounce (110 ms single press, 250 ms held) now also covers upstream's new Continue
  Watching row scroll (f02133600). Upstream's own constant stays 250 ms. The debounce has no Nvidia gate or revert
  switch yet; S4.2 plans one.

Measurements taken before 2026-11-18 predate these defaults.

### Upstream defaults taken with the sync of 2026-12-02

`perf/shield-pass` was rebased onto ysosrs123's 1.2.0-arc.4 (`5a207a796`), which merges official NuvioTV
1.2.0-beta.4 and official dev `9ce2f22b6`. Upstream touched three values of this pass: the switch-back after Stop
(its row now also waits for the decoder release), the trailers' frame-rate hint (Nvidia keeps none, new row) and
native library packaging (taken from upstream, see the every-box list). These apply on the Shield too, with no
fork switch unless a row says so:
- The film player gives Media3 no frame-rate hint at all (`FrameRateHintPolicy.PLAYER_STRATEGY`, 31e0fa1a8). With
  Frame Rate Matching Off it used to ask for seamless-only switches. Trailers on other devices get the
  seamless-only hint while matching is on (`trailerStrategy`).
- The own IEC track checks its play head rate (66b2ddad0). A TrueHD or DTS-HD track, the DTS-HD MA transcode
  included, that plays below 85 % of its rate for three 2.5 s windows reopens as MAT (TrueHD) or falls back to
  Android's output. There is no switch. Device check on 2026-12-03: `iec_head_rate rate=0.99..1.005 … off=0` on
  the own IEC route.
- A finished film's video decoder is released off the player thread (31e0fa1a8). The Nvidia async codec queueing
  runs inside upstream's `LeavingScreenCodecAdapterFactory`, so it keeps that release.
- Dolby Vision conversion stays off on ClearKey playback, because upstream rewrites no sample there (895209966).
  Logcat `DV_CONVERT: off (ClearKey)`.
- "Ignore Dolby Vision letterbox metadata (L5)" is a new device-local setting, off by default (`zero_dovi_level5`,
  4d7bf07bd), taken as is.
- Strong boxes pace 4K thumbnail decodes 2 s apart while the film plays (31e0fa1a8, `STRONG_4K_PLAYING_PACE_MS`).
  The Shield counts as strong: 2,946 MB against the 2,560 MB line.
- A film's start sizing reads free swap on boxes of up to 3.2 GB, the Shield included: with swap used up the
  margin is 164 MB instead of 28 MB (see the 2026-10-26 list). Not in the device log of 2026-12-03.
- The assessment advises the VOD disk cache only after a stall or a varying connection (0acbd903b).
- The built-in Usenet engine is packaged by default (`arcBuiltInUsenet`, ed2b409e2), and the audio-based subtitle
  sync bundles sherpa-onnx 1.13.8 (2defc5246); builds download both, SHA-checked.
- Engine 0.1.7 and mpv-android-lib 0.2.2 (3c14893c1); the owner plays only through ExoPlayer.
- Upstream ships a new extractor AAR (f9d2357b6, `app/libs/README.md`); the fork never changed it.
- Upstream's cut of the DV7 back buffer (2cd82e788) runs only on the low-RAM tier, which `lowram_from_ram` keeps
  off the Shield (row above).

Measurements taken before 2026-12-02 predate these defaults.

### Upstream defaults taken with the sync of 2026-12-17

`perf/shield-pass` was rebased onto ysosrs123's 1.2.0-arc.6.1 (`0a1a57708`), which merges official NuvioTV
1.2.0-beta.6. Upstream touched two values of this pass. Interlaced sources now get the field rate upstream
(0fc5bf9ba); Nvidia keeps the exact rate for them, as the `afr_exact_first` row says. The switch-back after Stop now
waits for upstream's held player release (`afr_restore_delay_ms` row). These apply on the Shield too, with no fork
switch:
- The default look is Liquid Glass instead of Frosted Glass (4d74c6e3c). The Shield has no live blur, so its panels
  show without blur; the fork's pre-blurred glass covers Frosted Glass only. A saved Frosted Glass choice stays.
- The aspect button shows during tunnelled playback and switches between Fit and Fill. The fork used to hide it.
- "Use another resolution if needed" is a new frame-rate setting, off by default (`afr_allow_other_sizes`,
  0068eb719). When on, it can change the output size, which skips the Shield's AI upscaling.
- TrueHD on the own IEC route is written without the keep-alive on outputs where the keep-alive failed before
  (`iec_plain_writer_routes`, 80f4cd912).
- A 3 GB box that this install once ran as 32-bit keeps the smaller 32-bit limits, for thumbnails too
  (`ProcessLimits`, 0fc5bf9ba). An install that was always 64-bit keeps the full limits.
- A box with under 128 MB of swap in total is judged by free memory alone for thumbnails (f97e3396d).
- Optimized installs by the updater are opt-in (396099591). The Shield build has its update check off.

Measurements taken before 2026-12-17 predate these defaults.

### Upstream defaults taken with the sync of 2026-12-27

`perf/shield-pass` was rebased onto ysosrs123's 1.2.0-arc.10.1 (`e216dcd2f`), which merges official NuvioTV
1.2.0-beta.10. Four rows above now also cover new upstream code: `afr_quiesce_av` (the fork's sound hold stays the only
one during a switch), `hdr_zoom` (upstream's new decoder crop follows the HDR Fit lock), `thumb_swap_room` (the new lift
for a paused film) and `hbr_iec` (Dolby, below). These apply on the Shield too:

Sound
- AC-3 and E-AC-3, Atmos included, take the own IEC track like TrueHD and DTS-HD (e825b12ef). `debug.nuvio.iec.dolby`
  `off` puts them back on Android's output. The Atmos reading of Q1.3 was taken on the old route (ROADMAP Q1.7).
- The own IEC track sends up to 1 s of filler before a film's first sound, so the receiver has locked (e825b12ef).
  `debug.nuvio.iec.preroll` takes `off` or a number of ms.
- While paused, DTS-HD holds on DTS silence and TrueHD Atmos on 7.1 silence, not on pause bursts (3149f078a, dbc40c61d).
  `debug.nuvio.iec.dtshd_hold` and `debug.nuvio.iec.atmos_hold` set to `pause` bring the bursts back.
- DTS-HD goes out as its DTS core where the output takes DTS but not DTS-HD, or where the settings say so (8163fcbd8).
  The AAC and FLAC transcode to DTS-HD MA is exempt and falls back to its own DTS core.
- The remembered sound delay is separate for PCM, Dolby Digital and TrueHD/DTS (0cb13c280). Bluetooth sound gets a 1 s
  output buffer (dbc40c61d).
- A film paused because the HDMI sound output went away plays on once HDMI is back (85bec656e).

Picture and player
- Crop of an SDR film is done by the decoder on a screen-sized surface (b8ae530fc, 450bc45e7).
- Trailers prefer an SDR version over HDR or Dolby Vision (450bc45e7).
- The Dolby Vision detail rows of the stats panel also show for Profile 7 on "Off (native)" (b8ae530fc).
- A box short of memory with full swap starts a film with a smaller stock buffer (b20486656).

Thumbnails (S2 numbers predate these)
- Pictures are spread over the whole film first. 4K decodes no longer stop for frames the film drops by itself
  (d4217790c).
- A copy picture held back by low swap is tried again after 2 s (fe3974a1d).
- TorBox gets at most 200 thumbnail requests a minute after a burst of 40 (42592fa44).

Look and settings
- Settings has a new menu (77c04f782). The Dolby Vision rows are under Picture. "Inject HDR10 metadata on strip", the L5
  letterbox row and "Convert DV5 to DV8.1" are under Help & system > Advanced > Fixes for this box.
- The start animation is "Arc of light" (25ad6a801). The automatic visual tier undoes a drop that did not help
  (logcat `ArcQuality`, 51ca8f5ad).
- Upstream's soft glass for boxes without live blur ships off, so the fork's pre-blurred glass stays (51ca8f5ad).
- The new stream proxy is off until it is set up (8e91af940).

Measurements taken before 2026-12-27 predate these defaults.

### Upstream defaults taken with the sync of 2027-01-02

`perf/shield-pass` was rebased onto ysosrs123's 1.2.0-arc.10.2 (`b09202cd6`), 18 commits with no official merge. Five
rows above now also cover new upstream code: `audio_probe_union`, `afr_settle_ms` and `afr_restore_delay_ms` (each says
how), `afr_quiesce_av` (the fork's sound hold stays the only one during a switch, so upstream's `debug.arc.afr.sound`
has no effect in this build) and `hdr_zoom` (the sync test page passes the HDR Fit lock too). These apply on the
Shield too:

Sound
- On the own IEC track the last sound of a film plays out. If the output stands still for 1 s at the end, the film
  ends (logcat `iec_end_still`, d69145c40). The AAC and FLAC transcode to DTS-HD MA runs on this track and gets it too.
- A screen that lists only PCM over HDMI, on a box that claims every bitstream format, gets decoded sound (6d853062e).
  It has no switch. If `SURROUND_SCREEN_PCM_ONLY` shows in logcat on the Shield, passthrough and the DTS transcode
  become PCM, and the check needs an Nvidia switch. Not checked on the Shield yet.
- With "Device decoders only", a film whose sound neither the box nor the output can play is decoded by Arc
  (6d853062e).
- Settings has a test for picture and sound that do not match (5dc5f3d99). Trying a delay there turns "remember the
  delay per device" on. Under an idle Bluetooth sink its list reads the plain route, without the fork's HDMI pin.

Picture and player
- Upstream's early frame-rate switches exist and are off: `debug.arc.afr.header`, `debug.arc.afr.openfirst` and
  `debug.arc.afr.show` set to `1` turn them on; `debug.arc.afr.hdrhold` sets their hold on the first HDR picture
  (6d853062e). Their "still settling" test uses upstream's 2 s, not the fork's 0.6 s.
- Further upstream switches of this batch: `debug.arc.earlyfetch`, `debug.arc.silostart`, `debug.arc.home.cut` and
  `debug.arc.episode.collect`.
- Films and Dolby Vision manifests, live ones included, need a valid HTTPS certificate. The player no longer falls
  back to a client that accepts any certificate (6d853062e).
- Automatic source picks, next episodes and failover leave out a file of another title and prefer the film's
  language (160b82e73).

Look and settings
- Liquid Glass panels get a dark clear shade and an edge line (003ce8110); `debug.arc.clearpanels` `0` reverts.
- Player buttons are denser, with dark bands behind the controls in both glass looks (003ce8110);
  `debug.arc.playercontrols` `0` reverts. Cost on the Shield not measured.
- Settings has a text size choice, off by default, longer choice menus, and explanations that unfold on focus
  (1b5122a89).
- Pop-ups in the Original look use the theme's elevated background (cd6e783d0).

Measurements taken before 2027-01-02 predate these defaults.

## History

Round 3 (2026-10-14) followed the first device report: the swap rule came back on `mdarcy`, stabilize detection
moved off the main thread, the switch-back after Stop waits 750 ms, the pre-start settle hold uses
`afr_settle_ms`, NET_CONN and ThumbWorker log only slow or failed work, and the `render_trace` switch was added.
A second reading of the report on 2026-10-15 found that several round-3 conclusions do not hold (the
`opaque_window` default, the switch-back delay as a fix, the stabilize root cause, `hbr_iec` "kept" without an
A/B). The corrections and the device numbers are in [`ROADMAP_LOG.md`](ROADMAP_LOG.md); the open device checks
and the former "Still open" items are in [`ROADMAP.md`](../ROADMAP.md).

## Not important for this fork

These are skipped on purpose. They do not matter for the owner's setup. Revisit them if the fork is ever
published to a wider audience.

| Item | Notes |
|---|---|
| VC-1 reader for MPEG-TS / M2TS | A Blu-ray `.m2ts` VC-1 remux goes to mpv (software VC-1). A VC-1 PES reader would plug in as an `ExtractorsFactory` wrapper like `AviTrackFormatExtractorsFactory`, replacing the `TsExtractor` that the `DefaultExtractorsFactory` at `PlayerRuntimeControllerInitialization.kt` (~1226) builds with a custom `TsPayloadReader.Factory` for stream type 0xEA. The decoder side (`video/wvc1` → `video/vc1` bridge) already exists. |
| Ethernet-aware network defaults | Read `NetworkCapabilities.TRANSPORT_ETHERNET` and suggest performance mode with 4 connections in the Device Assessment on a wired, non-small box. `NetworkSettingsScreen` already classifies the link. Since 65c13275e (sync of 2026-10-27) upstream's assessment suggests "Connections: Automatic" whenever Automatic speed-up is on, so this would have to change that rule. |
| VOD cache on USB storage | The cache is fixed to `cacheDir` (`PlayerMediaSourceFactory.kt` ~807). It would need a picker over `context.getExternalCacheDirs()`. |

## Media3 backports

The candidate list and its triage are roadmap item E1 in [`ROADMAP.md`](../ROADMAP.md).

## Quick reference

```sh
adb logcat -G 4M                                # bigger log buffer before a session
adb logcat -s 'NuvioCodecs:*'                   # decoder list, once per app start (quote it in zsh)
adb shell setprop debug.nuvio.<name> <0|1>      # switches above
adb shell "setprop debug.nuvio.<name> ''"       # clears one (quoted for the device shell)
adb shell getprop | grep debug.nuvio            # what is set
adb shell dumpsys media.audio_flinger           # audio tracks, underruns
adb shell dumpsys SurfaceFlinger                # composition per layer
adb shell dumpsys display | grep -i mode        # current display mode
```
