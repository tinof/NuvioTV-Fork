# Transcode AAC to DTS: design and findings

The plan, status and open steps are roadmap item [Q6](../../ROADMAP.md#q6-transcode-aac-to-dts). This file
keeps what the first session (2026-10-21) established, so later sessions do not have to re-derive it:

- the evidence from the FFmpeg and Media3 sources;
- the architecture as built;
- the resampler measurements;
- the review findings and the device result;
- how to build and test it.

The DTS-HD Master Audio target (2026-10-22) has its own design and implementation record in
[DTSHD_PORT.md](DTSHD_PORT.md); §10 below summarizes what it changed here.

Work branch: `feat/Q6-aac-dts` (based on `perf/shield-pass`, not merged). Paths are relative to this
repository. FFmpeg citations are to tag n7.0.2 and Media3 citations to tag 1.8.0, the versions the app linked
then. The app links FFmpeg 9.1 since 2026-12-12 (§12).

## 1. Why, and the owner's decisions

- **Setup.** The owner's Shield is connected over HDMI to a Sony HT-A9. The HDMI profile (`dumpsys
  media.audio_policy`, 2026-10-21) lists PCM 16-bit up to 7.1 at 32–192 kHz, plus AC-3, E-AC3, E-AC3 JOC,
  TrueHD, DTS, DTS-HD and IEC61937.
- **Why DTS.** The owner prefers DTS input, because the HT-A9 upmixes it with Neural:X. Before this feature
  they converted files offline with `docs/todts`, a local script that is not committed (`/docs/*` is
  gitignored). Its settings: `-c:a dca -strict -2 -b:a 1509k`, resampled to 48 kHz with
  `aresample=48000:resampler=soxr:precision=28`. It keeps mono and stereo, turns 3–8 channels into
  5.1(side), and folds 7.1 at −3 dB per surround pair.
- **What the owner decided** (2026-10-21):
  - **Scope:** AAC with 1 or 2 channels only. Multichannel AAC keeps its 5.1 PCM path. Other codecs are
    unchanged.
  - **Scope widened (owner, 2026-12-08):** FLAC with 1 or 2 channels takes the same transcode and the same
    fallback chain (DTS-HD MA, else the core, else PCM). The setting reads "Transcode AAC and FLAC to DTS";
    its stored key and the `Format.id` markers keep their AAC names. FLAC above 48 kHz is resampled to 48 kHz.
    At 48 kHz the DTS-HD MA carries the FLAC PCM bit for bit (16 and 24 bits; host test `run_flac`). The app
    offers FLAC only when the linked FFmpeg renderer's `isDtsTranscodeSource` accepts it
    (`FfmpegRendererDtsHd.transcodesFlac`): the AAR in `app/libs` takes AAC only, and with it the app would
    skip MediaCodec for a FLAC track that then plays as PCM.
  - **Scope widened (owner, 2026-12-12):** AAC and FLAC with 6 channels go out as 5.1 DTS-HD MA, or stay on
    PCM. They never take the lossy DTS core. §11 has the design.
  - **Resampler:** keep swresample and tune it. No libsoxr dependency.
  - **Setting:** a toggle in Audio settings, per profile and device-local, off by default, on every device.
    It is active only when the output accepts DTS.
- **Quality caveat** (said once, the owner chose DTS anyway). Over HDMI, AAC already reaches the AVR as
  PCM with no loss beyond the AAC decode. DTS adds a second lossy step, made with an encoder FFmpeg flags as
  experimental.

## 2. FFmpeg `dca` encoder facts (n7.0.2)

All of these are from `libavcodec/dcaenc.c` and `dcaenc.h`:

- **Input:** packed `AV_SAMPLE_FMT_S32` only (`dcaenc.c:1325`). The AC-3 path uses planar float, so the
  JNI needs a format-aware buffer path.
- **Sample rates:** 8, 11.025, 12, 16, 22.05, 24, 32, 44.1 and 48 kHz (`dcaenc.h:34-36`). 88.2 kHz and up
  are rejected.
- **Layouts:** mono, stereo, 2_2, 5POINT0 and 5POINT1, the side variant (`dcaenc.c:1328-1335`).
  `av_channel_layout_default(6)` returns 5.1(back), and the encoder rejects it. §11 says
  how 5.1 sources get past that.
- **Frame size:** 512 samples (`dcaenc.c:290`), against 1536 for AC-3. One AAC-LC frame of 1024 samples is
  2 DTS frames, and one HE-AAC frame is 4.
- **Experimental flag:** the encoder carries `AV_CODEC_CAP_EXPERIMENTAL` (`dcaenc.c:1318`).
  `avcodec_open2` refuses it unless `strict_std_compliance = FF_COMPLIANCE_EXPERIMENTAL` (`avcodec.c:267-281`).
- **Bitrate:**
  - The default is 1411200 and the accepted range is 32k to 3.84M (`dcaenc.c:285-288`).
  - Frame bytes = FFALIGN(ceil(rate × 512 / sr), 32) / 8.
  - **1509k at 48 kHz gives 2012 B.** An IEC 61937 DTS type I burst carries at most 2040 B, so the ceiling
    is 1530000 bps at 48 kHz and 1405687 bps at 44.1 kHz. That is why the output is always 48 kHz.
  - 5.1 at 48 kHz needs at least about 669 kbps, so the AC-3 path's 640k would fail there.
- **Bitstream:** core-only DTS, 16-bit big-endian, sync `7F FE 80 01`, CBR, no `AV_CODEC_CAP_DELAY`.
  `DtsUtil` in Media3 parses it: NBLKS 15 gives 512 samples.
- **Licence:** FFmpeg's own LGPL code. `configure` needs neither gpl nor nonfree.
- **Quality, from reading the code:**
  - It has a psychoacoustic model.
  - All channels share one masking curve.
  - There is no transient handling and no joint or sum-difference coding.
  - It takes the LFE history from the wrong channel when encoding 5.1 (`dcaenc.c:970-975`; confirmed, §11).
    Mono and stereo are not affected.

## 3. Media3 1.8.0 facts that shaped the design

- **Access-unit count.** `DecoderAudioRenderer` always passes `encodedAccessUnitCount = 1` to
  `handleBuffer`. `DefaultAudioSink` counts written frames as frames-per-unit × count, and
  `getCurrentPositionUs` clamps to the written frames. With 2–4 DTS frames per buffer, the audio clock would
  run at half speed or slower. This was confirmed in the shipped engine AAR's bytecode, not only in the
  1.8.0 source.
- **End of stream.** `SimpleDecoder.decode()` (`SimpleDecoder.java:258`) handles an end-of-stream input
  buffer without calling the subclass, so a native flush keyed on `isEndOfStream()` never runs. That
  includes the old AC-3 path.
- **Priming.** Bitstream output skips the sink's `TrimmingAudioProcessor`, so MP4 AAC priming (usually
  2112 samples, about 44 ms) plays unless the decoder trims it.
- **Two sink questions.** `DecoderAudioRenderer.sinkSupportsFormat` calls `AudioSink.supportsFormat`.
  `PlaybackSpeedAwareAudioSink` overrides only `getFormatSupport`, which applies Bluetooth, speed, the
  session PCM latch and the passthrough policy. The DTS decision therefore uses `getSinkFormatSupport`.
  Since Q6.7 the denied-codec AC-3 decision asks `getSinkFormatSupport` too (`Ac3TranscodeDecision`),
  and still `sinkSupportsFormat`: the app sink claims AC-3 for denied formats whatever the platform
  reports, and the re-check of the AC-3 output in `supportsFormatInternal` uses `sinkSupportsFormat`.
  Force AC-3 asks no sink in that decision; the re-check covers it.
- **Errors.** When `onPlayerError` runs for an AudioTrack init failure, the player has already disabled the
  renderers and `player.audioFormat` is null.
- **Threads.** A `DefaultAudioSink` built with a Context pins its playback looper. Calling
  `getFormatSupport` from the main thread throws "accessed on multiple threads". The sink chain is only
  asked on the playback thread.

## 4. Architecture as built

**Routing (app)**
- `core/player/AacToDtsRouting.kt` decides which tracks qualify:
  - AAC with 1–2 channels, not encrypted, not xHE-AAC (`mp4a.40.42`, which FFmpeg 7.0 cannot decode);
  - or FLAC with 1–2 channels, not encrypted, when the linked FFmpeg renderer transcodes FLAC (`flacAllowed`);
  - or 5.1 of either when `surroundAllowed` (§11);
  - and the sink can play the target directly: DTS or DTS-HD at 48 kHz, for 5.1 only DTS-HD.
- `PlaybackSpeedAwareAudioSink.prefersDtsTranscode` asks that through `getFormatSupport`.
- `PlaybackSpeedAwareAudioRenderer.getDecoderInfos` returns no MediaCodec decoder for such a track, so track
  selection falls to the FFmpeg renderer. E-AC3, TrueHD and DTS keep their passthrough path.
- The flag needs `decoderPriority != 0`. It is part of `ExoConstructionFingerprint` and is skipped for
  streams in `aacToDtsOffStreamUrls`.

**Frame counting (app)**
- The FFmpeg renderer is rebuilt in `buildAudioRenderers` with an `EncodedFrameCountingAudioSink`. The
  rebuild happens before the MediaCodec renderer, which must stay the last owner of the shared sink listener.
- The wrapper walks the AC-3 or DTS sync frames of each buffer from index 0, so a partly consumed buffer
  gives the same count.
- This also fixes HE-AAC 5.1 → AC-3, which can put 2 AC-3 frames in one buffer.

**Renderer (module `ffmpeg-decoder-downmix`)**
- `FfmpegAudioRenderer.setTranscodeAacToDts` turns the transcode on.
- `shouldTranscodeToDts` is checked before the AC-3 rules.
- The output format is `audio/vnd.dts`, 48 kHz, 2 channels, even for a mono bitstream, so the AudioTrack
  gets a stereo mask that every HDMI DTS profile lists.
- New public API: `isTranscodingToDts`, `getDtsTranscodeChannelCount`, `isDtsTranscodeSource` and
  `dtsOutputFormat`.

**Decoder and JNI**
- The JNI takes a transcode target (none, AC-3 or DTS) instead of a boolean.
- **DTS:** `AV_CODEC_ID_DTS`, packed S32, 48000 Hz, 1509000 bit/s, opened with the experimental flag. The
  channel count of the first decoded frame (1 or 2) is locked for the decoder's life, because HE-AACv2 is
  signalled as 1 channel but decodes as 2.
- **Encoder lifetime:** `clearEncoder` is split from `clearResampler`. A mid-stream resampler reconfigure
  keeps the encoder and drains the old resampler into the FIFO.
- **Buffers:** `av_samples_alloc_array_and_samples` and `av_samples_set_silence`, so packed formats work.
  The limiter runs on planar float only.
- One info line per decoder:
  `DTS transcode: <in Hz> Hz <ch> ch -> 48000 Hz <ch> ch, 1509000 bit/s, frame 512 samples`.

**Timing (both targets)**
- `TranscodeClock` stamps output as the anchor plus the encoded samples, where the anchor is the first input
  after a reset.
- An input more than 200 ms away from that clock re-anchors it, but not before the first output after the
  anchor (a long priming trim).
- The priming trim (`Format.encoderDelay`) runs only when the first input after a reset is at media time
  ≤ one AAC frame, using `getStreamOffsetUs` and `onStreamChanged`. A resume or a track switch trims nothing.
- The end-of-stream flush runs with the packet flagged `BUFFER_FLAG_LAST_SAMPLE`.
- **Corrected 2026-10-22 (DTSHD_PORT.md F3, §3.4).** dcaenc's output lags its input by one frame (512
  samples, measured on n7.0.2) and it has no delay capability. Until commit `799767060` every DTS unit
  played 10.67 ms late and the last frame sent to dcaenc was never emitted, even with the flag, so the
  "511 + 108 samples (12.9 ms)" given here before understated the loss by 512 samples. Now the
  pre-roll packet is dropped and a zero frame flushes the last real frame:

  | end of stream | lost at the end |
  |---|---|
  | flagged | nothing; the last unit is padded with up to 511 samples of silence |
  | flag missing | FIFO remainder (≤ 511) + resampler (about 82, ≤ 108) + the held frame (512): ≤ 1131 samples, 23.6 ms |

  The host test (`ffmpeg-decoder-downmix/src/test/native`) checks both rows.

**Resampler (DTS target only, when the input is not 48 kHz)**
- `filter_size` 144, `cutoff` 0.875 (× in_rate / 44100 below 44.1 kHz) and `kaiser_beta` 13. See §5.

**Failures and live changes (app)**
- A refused DTS AudioTrack whose source is not DTS is not learned as a DTS denial. Learning it would also
  block real DTS on the route. The source MIME comes from `lastAudioInputMime`, which the analytics listener
  caches per player. The stream goes into `aacToDtsOffStreamUrls` and plays PCM.
- When the FFmpeg renderer comes first ("Prefer app decoders", Force AC-3, or a stream that prefers FFmpeg
  audio), it keeps an AAC track when Bluetooth, the speed or the policy changes.
  `recreateDtsTranscodeDecoderIfNeeded` handles that:
  - it compares, on the playback thread, the decoder's output with what the sink allows;
  - when they differ, it turns the audio track off and then on again, with the re-enable queued behind the
    disable;
  - it covers both directions and stands down during an AFR quiesce;
  - the AC-3 equivalent is not covered.
- The HUD reads "DTS transcode". The stats routing mode is `TRANSCODE_DTS`, "transcode DTS", shown as a
  good path, not a fallback.
- The issue report's raw events line gets `aacToDts=<setting>`. The structured report is unchanged: it goes
  to a server whose schema is unknown.

**Build**
- `--enable-encoder=dca` in `.github/workflows/build-ffmpeg-decoder.yml` and `jni/build_ffmpeg.sh`.
- The decoder AAR is built by CI from the module. The provenance is in `app/libs/README.md`:
  - `d8e211b4…` (run 39589348150): the first build from the module source, before the DTS work;
  - `a1152a6d…` (run 39594133508): with the DTS target.

## 5. Resampler measurements

Measured on 2026-10-21 by a host build of the exact n7.0.2 libswresample (arm64 NEON). Only the soxr
reference used Homebrew FFmpeg 9.0.2. The tools are in `swrtune/` (§8).

44.1 → 48 kHz. Spur levels are dB relative to the carrier. CPU is for 60 s of stereo.

| setting | ripple to 20 kHz | worst spur, tones ≤ 20k / 21k / 21.8k | empty band 22.35–23.9 kHz | delay (48k samples) | CPU |
|---|---|---|---|---|---|
| default swr (fs 32, cutoff 0.97, β 9) | 0.497 dB | −25.1 / −13.7 / −7.5 | −12.2 | 17 | 1× |
| fs 128, cutoff 0.875, β 12 | 0.0085 dB | −128.7 / −123.7 / −119.5 | −122.9 | 73 | 3.7× |
| **fs 144, cutoff 0.875, β 13 (shipped)** | **0.0033 dB** | **−135.3 / −132.0 / −130.7** | **−131.5** | **82** | **4.1×** |
| fs 144, cutoff 0.875, β 14 | 0.0067 dB | −144.9 / −142.8 / −152.9 | −136.8 | 82 | 4.1× |
| soxr precision 28 | 0.0062 dB | −165.7 / −159.2 / −170.1 | −152.5 | 266 | 3.4× |

**Notes**
- **What `cutoff` does in n7.0.2.** It puts the −6 dB edge at cutoff × 24 kHz, clamped at the input
  Nyquist. For 44.1k input every cutoff ≥ 0.919 gives the same filter, and the default leaves images.
- **Defaults and limits.** `exact_rational` is on by default. The maximum `kaiser_beta` is 16. No setting
  with `filter_size` ≤ 64 passes.
- **Other input rates** with the shipped setting:
  - 88.2k: ripple 0.0033 dB, images at or below −137 dB.
  - 96k: ripple 0.0034 dB, images at or below −134 dB.
  - 32k: needs cutoff 0.635 (scaled), images at or below −134 dB. With the unscaled 0.875, a tone near
    15.5 kHz images at −33 dB.
- **Delay.** swresample compensates the filter delay (impulse peak at 0 samples). About 82 output samples
  stay in the filter at end of stream.
- **CPU on the Shield:** a first number from 2026-10-26: the `ExoPlayer:SimpleDecoder` thread used
  19.5 % of one A57 core over 5 min of a DTS-HD MA transcode during 4K playback. The input rate was not
  logged, so Q6.5 (44.1 kHz) stays open. See the 2026-10-26 entry in `docs/ROADMAP_LOG.md`.

## 6. Reviews

**Plan review by Codex** (the `ExitPlanMode` hook, two rounds). Six concerns, all handled in the plan:
- Round 1: end-of-stream never reaches `decode()`; output timestamps; priming trimmed only at the stream
  start.
- Round 2: the clock must take the trimmed priming into account (hence the anchored clock); PREFER mode
  must re-create the decoder in both directions; the end-of-stream loss bound must be measured, not
  assumed to be one frame.

**Code review** (2026-10-21). A workflow ran 4 Opus finders (native, module Java, app routing,
settings/tests), each followed by an Opus verifier. Ten findings were confirmed, and all except the
first (the unshipped AAR, the planned Q6.1 step) were fixed in the branch:

1. The app called renderer methods that the shipped AAR did not have yet. This was the planned Q6.1
   step: the DTS AAR is now in `app/libs`.
2. The rejection guard read `player.audioFormat`, which is null at error time. A refused transcode was
   learned as a DTS denial. Fixed with `lastAudioInputMime`.
3. The in-place surround resolve ignored `aacToDtsOffStreamUrls`.
4. Re-creation was gated on PREFER only. Force AC-3 and prefer-FFmpeg streams also put FFmpeg first.
5. The re-creation check called the sink from the main thread. It now runs on the playback thread.
6. The re-enable was a blind post that could merge with the disable. It is now queued behind the disable.
7. The DTS decision used `sinkSupportsFormat`, bypassing speed, policy and the PCM latch. It now uses
   `getSinkFormatSupport`.
8. The clock re-anchored during a priming trim longer than 200 ms (input rates below about 10 kHz).
9. A TOCTOU race on `activeDecoder` in `isTranscodingToDts`, `isTranscodingToAc3` and the channel-count
   getter.
10. A double free in the JNI when an allocation after `avcodec_open2` fails. This predates the branch.

The review prompt is in the session's workflow script and is not kept here. Before merging, `/ship:land` runs the
cross-family (Codex) review. Fable was not used.

## 7. Device results

**2026-10-21**, `.shield` debug build with the local module, owner present:
- Title: *Blue Lights* S1E1, "2160p iP WEB-DL H265 HLG AAC 2.0", 48 kHz.
- **Logcat:** `DTS transcode: 48000 Hz 2 ch -> 48000 Hz 2 ch, 1509000 bit/s, frame 512 samples`. The
  encoder was opened twice, the second time by the AFR quiesce after the display mode switch. That is
  expected.
- **AudioFlinger:** a DIRECT output thread at 48000 Hz with processing format `AUDIO_FORMAT_DTS` (HAL format
  PCM_16_BIT, 2 channels: the IEC61937 carriage).
- **Errors:** one start-of-track `pause because of UNDERRUN, framesReady = 0` on the DIRECT thread, then no
  underruns, sink errors or discontinuities.
- **Owner reading:** the HT-A9 shows DTS 2.0 and it plays perfectly.
- **Not tested yet:** 44.1 kHz, mono, HE-AACv2, a lip-sync clip, seeks, speed changes, track switches,
  Bluetooth, end of stream, and the AC-3 regression (Q6.2–Q6.5).

The session snapshot (M2) is in `~/shield-snapshots/20261021-aacdts/`: settings, `debug.nuvio` props
(none), display mode, the package list, the previous APK `shield-before.apk` (SHA-256 `c7c3b0a9…`) and the
logcat. The installed build is APK SHA-256 `4106320a…`, built at the code state before the CI AAR commit.
The session raised the log buffer to 4 MB and set it back to 256 KiB.

## 8. How to build and test

**No CI AAR (since 2026-10-22).** The owner decided that APKs and AARs are built locally only; the
fork's binary workflows, `Build FFmpeg decoder AAR` among them, are disabled (PR #11). `app/libs` keeps
the DTS-core AAR `a1152a6d…` of 2026-10-21 (CI run 39594133508), and no AAR with the DTS-HD MA writer is
committed: it would put that binary on GitHub. A build with DTS-HD MA uses the local module below. The
owner's gitignored `local.properties` sets it, so `scripts/shield_build_install.sh --local` builds with
it by default, and the cloud build links the same libraries from the pinned asset (`scripts/cloud-build/`). `gh` in this repo needs `-R tinof/NuvioTV-Fork` (plain `gh` resolves to the upstream repo).

**Local module build.** Iterate on native code without CI:
1. `scripts/build_ffmpeg_libs.sh` builds the header tree and the static libraries for the four ABIs from the
   FFmpeg 9.1 release into `~/.local/share/nuvio-ffmpeg/ffmpeg-9.1/` (about 2 minutes). The n7.0.2 ones stay
   beside it in `ffmpeg-n7.0.2-headers` and `static-libs`.
2. Put the two lines it prints into `local.properties`, or export them.
3. Build:

Gradle needs JDK 17 and the Android SDK: `JAVA_HOME=$(/usr/libexec/java_home -v 17)` and
`ANDROID_HOME=$HOME/Library/Android/sdk` (or `sdk.dir` in `local.properties`). Without the SDK the
build stops before compiling anything.

```sh
export USE_LOCAL_FFMPEG_DECODER=true FFMPEG_SOURCE_DIR=<configured tree> FFMPEG_BUILD_DIR=<static libs>
./gradlew :ffmpeg-decoder-downmix:assembleRelease      # module only
scripts/shield_build_install.sh --local                # .shield APK with the local module, on the Mac
```

The env variables also switch the app to the local module. Unset them for the gate, which must run against
the AAR in `app/libs`.

**Tests.**
- Module JVM tests: `./gradlew :ffmpeg-decoder-downmix:testDebugUnitTest` (no env needed).
- App: `./gradlew :app:testFullDebugUnitTest`, once without and once with the env above.
- Host test of the JNI transcode path: `ffmpeg-decoder-downmix/src/test/native/README.md` (a host FFmpeg
  n7.0.2 tree with the `dca` encoder and decoder and the `aac` decoder, Homebrew `ffmpeg-full`).

**Shield.**
- Claude's sandboxed Bash cannot reach the Shield ("No route to host"); run adb with the sandbox
  disabled.
- Follow M2: snapshot first, `adb install -r` with the CI key only, and restore what the session changed.
- The app has no direct-URL playback, so the owner plays a title from their addons.
- Useful commands:

```sh
adb logcat -v time 'ffmpeg_jni:V' 'FfmpegAudioRenderer:V' 'PlayerViewModel:V' 'AudioTrack:V' \
  'DefaultAudioSink:V' 'AudioFlinger:W' '*:S'          # quote the filters in zsh
adb shell dumpsys media.audio_flinger | rg -A12 "type 1 \(DIRECT\)"
```

**Resampler tools** (`swrtune/`):
- `swrh.c` is a raw-f32 harness around `swr_convert`. It reports the delay and the timing.
- `swrtune.py` makes the signals and runs the grids (modes `grid`, `refine`, `rates`).
- `summarize.py` prints the tables.
- `results/rates.jsonl` holds the shortlisted settings at 32/44.1/88.2/96 kHz.
- Build `swrh` against a host n7.0.2 build (`./configure --disable-everything --disable-programs
  --disable-doc --enable-swresample`, then `make libswresample/libswresample.a libavutil/libavutil.a`), and
  `swrh_brew` against Homebrew FFmpeg for soxr.
- Run Python with `python3 -I`.

## 9. Open questions

- **Issue reports:** add `transcodeAacToDts` to the structured DTO? Owner decision, since the report
  server's schema is unknown.
- **AC-3 re-creation:** extend the PREFER/FFmpeg-first decoder re-creation to Force AC-3?
- **Mono:** the HT-A9 behaviour with mono DTS (a stereo AudioTrack carrying a 1-channel bitstream) is
  untested.
- **Compiler warnings:** a warning-clean native compile was not checked (the builds ran with `-q`).

## 10. DTS-HD MA target (2026-10-22)

Summary; the details, the Codex review and every deviation from the port design are in
[DTSHD_PORT.md](DTSHD_PORT.md) §11.

- **Target per stream:** DTS-HD MA when the output's pinned capabilities list DTS-HD (on both routes: the
  platform sink and the own IEC engine), else the DTS core, else PCM (5.1 skips the core, §11). A refused
  DTS-HD AudioTrack steps the stream to the core, a refused core to PCM, never learned as a denial of real DTS (D5).
  `debug.nuvio.aac_dts_target=hd|core` forces the target (D6).
- **JNI:** `TRANSCODE_TARGET_DTS_HD`; the vendored dcaxll writer pairs core packet p with the 24-bit PCM
  of frame p − 1; mono is dual mono at unity.
- **Fixes to the core target that came with it:** alignment and the last frame (§4), the priming trim in
  `TranscodeClock`, the discard of pre-target units after a seek, the step-down before the PCM recovery,
  no latch change while a same-configuration retry is scheduled, the tunnel guard.
- **AAR:** no CI AAR (binaries are local only since 2026-10-22, §8). The app reaches the DTS-HD API by
  reflection, so a build with the `app/libs` AAR stays on the core; a local-module build has DTS-HD MA.
- **Device, 2026-10-22:** the HT-A9 shows DTS-HD MA for a 48 kHz AAC 2.0 title. The log reads
  `DTS-HD MA transcode: 48000 Hz 2 ch -> 48000 Hz 2 ch (stereo)`; AudioFlinger has a DIRECT output with
  processing format `AUDIO_FORMAT_DTS_HD`, 2 channels (front left and right), 48 kHz; underruns only while
  the track starts and after a pause; the decoder thread uses about 20 % of one core.


## 11. 5.1 sources (2026-12-12)

- **Target:** DTS-HD MA when the output lists DTS-HD and takes 6 channels of it, else PCM. A refused
  DTS-HD AudioTrack sends a 5.1 stream to PCM. The owner chose PCM over the core: PCM carries the six
  channels without a lossy step, and the core's LFE is wrong (below).
- **What has priority over it:** Force AC-3, the Dolby Digital path for soundbars that take stereo PCM only
  (AAC in the transcode list of `DeniedTranscodePlanner`), a downmix below 5.1 and the channel target 2.0.
  `AacToDtsRouting.surroundAllowed` decides the settings part once per player. The sink and the renderer get
  the same value, so both agree on who takes the track.
- **Old AAR:** `FfmpegRendererDtsHd.writesSurround` looks for `setDtsTranscodeSurround`. The AAR in
  `app/libs` lacks it, so with that AAR 5.1 stays with MediaCodec.
- **Channel count:** the renderer passes 6 as the native output channel count and the native side keeps it
  for the decoder's life. A source that changes to stereo plays on L and R of the open 5.1 stream.
- **Layout:** FFmpeg's AAC decoder returns 5.1(back) and dcaenc takes only 5.1(side). The order of the
  channels is the same, so the JNI renames the layout; nothing is remixed.
- **Carrier:** the sink format says 6 channels, as a real 5.1 DTS-HD MA track does. The own IEC engine opens
  8 channels (period 8192) for it and the platform route gets the 8-channel layout (`passthroughLayout`).
  Stereo keeps its 2-channel carrier.
- **Buffers:** a 5.1 unit is at most 11951 bytes, so the stream is at most 8.97 Mbit/s. On the
  platform route the AudioTrack takes these units as they are, and its 245760-byte cap on Nvidia
  (`PassthroughBufferCaps`) holds at least 219 ms of them, above the pacer's 200 ms. The own IEC engine is not
  under that cap: it writes padded bursts (32768 bytes per unit on 8 channels, 3.07 MB/s) and asks for a buffer
  of 1 s (`IEC_BUFFER_TARGET_MS`).
- **The core's LFE was wrong in FFmpeg n7.0.2.** For 3/2 + LFE, dcaenc's `channel_reorder_lfe` has -1 for the
  LFE (`dcaenc.h:121`), and `shift_history` used it, so the LFE filter's history came from the right surround of
  the sample before. A 50 Hz tone came out about 9 dB low and distorted. FFmpeg 9.1 reads `lfe_index` there: the
  tone is 2 dB low (the filter's own response) and clean. The XLL does not depend on the core, so only a
  receiver that plays the core heard it.
- **Device, 2026-12-12:** a 48 kHz 5.1 title played on the HT-A9 and the owner reports it works flawlessly.
  The log reads `DTS-HD MA transcode: 48000 Hz 6 ch -> 48000 Hz 6 ch (5.1)`; the own IEC engine runs at 192 kHz
  with 8 channels, 0 underruns and 0 overflows in 90 s. The decoder thread takes 32 to 34 % of one core, against
  about 20 % for stereo (§5). The log does not name the source codec.

## 12. FFmpeg 9.1 (2026-12-12)

The decoder module links FFmpeg 9.1 instead of n7.0.2 (owner). `ffmpeg_jni.cc` needed no change. Compared with
n7.0.2 on the host:

- **DTS transcode:** the host test passes in full. FLAC sources reach the encoder bit for bit as before, also
  resampled from 44.1 and 96 kHz, so the resampler measurements in §5 hold.
- **AAC:** the new decoder rounds differently. 98.5 to 99.4 % of the samples are equal and the rest differ by 1
  step of 24 bits; on clipping square waves by at most 4.
- **The 5.1 core's LFE** is right (§11).
- **Decode to PCM**, native layout and stereo downmix: TrueHD and MP3 identical; AC-3, E-AC-3 and DTS within 1
  step of 16 bits.
- **Size:** the arm64 `libffmpegJNI.so` grows from 2.35 to 2.5 MB.

The Dolby Vision code links no FFmpeg. The AAR in `app/libs` stays on n7.0.2. The seek
thumbnails and the media info reader use FFmpeg copies of their own, which this module does not build.

**Optimisation level (2026-12-12).** Debug builds compiled `ffmpeg_jni.cc`, the stage and the writer at `-O0`.
The module's CMake file now sets `-O2` for every build type; the output is the same bytes (80 host test files,
`-O0` against `-O2`). Timed on the Shield with 60 s of synthetic 5.1 AAC, as a share of one core: decode 0.6 %,
DTS core 12 %, writer with rounding 8.8 % at `-O0` and 1.3 % at `-O2`. The core now takes most of the time.
