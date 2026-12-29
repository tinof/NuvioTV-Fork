# On-device Dolby Vision conversion: design

The plan, tiers, gates and steps are in [`ROADMAP.md` Appendix A](../../ROADMAP.md#appendix-a-on-device-dolby-vision-conversion).
This file holds the evidence, the architecture, the budget and the risks behind them. Fork paths are
relative to this repository; hdr-analyze paths are relative to `tinof/hdr-analyze`.

Reviews of this design are kept next to it:

- `codex-r0-prompt.txt`, `codex-r0-ideation.md`: Codex's independent design, made before any draft existed.
- `claude-factcheck-r1.md`: the citation check of draft 1.
- `codex-r1-review.md`: Codex's critique of draft 2, with what was changed for each point.
- `codex-r2-recheck.md`: Codex's re-check of those changes, with the fixes applied after it.
- `codex-dv7-review.md`: Codex's review of the Profile 7 additions (section 5, DV7), with the
  disposition of each point.

Device results go to `QUALIFICATION.md`.

## 1. What is established

Checked in code on 2026-10-16; fork references re-checked on 2026-10-23, after DV2.2 and DV2.4.

- **Fork pipeline.** Dolby Vision 7 → 8.1 runs per sample in the extractor (the NAL loop of
  `DolbyVisionMatroskaTransformer.kt:426-474`). The extractor rewrites the Format before Media3 picks a
  decoder. For Matroska, HEVC `initializationData` is the parameter sets from the hvcC only
  (`MatroskaExtractor.java:3521-3522`), so the Shield's Dolby Vision decoder already plays the fork's 8.1
  output with no dvcC: the MIME type and the codecs string select it. MP4 is different: Media3 appends
  the dvcC to `initializationData` (`BoxParser.java:1477-1493` in Media3 1.8.0), and the renderer sends it
  as csd-1. An HDR10 or HLG source has no dvcC to pass, which matches the Matroska case.
- **Signalling gap.** Both rewrite hooks run only for tracks that already carry Dolby Vision: a dvcC
  (`MatroskaExtractor.java:3696`) or a `dvhe.`/`dvh1.` codecs string (`:3741-3742`). HDR10, HDR10+ and HLG
  tracks need a new branch that sets `video/dolby-vision` and `dvhe.08.xx` (DV2.3); DV2.4 records the HLG
  decision on the track but does not rewrite the Format. The extractor publishes each
  track's Format at the end of its TrackEntry, before any frame (`MatroskaExtractor.java:1489-1498`), and
  its comment warns that holding the Format back can deadlock preparation (`:1494-1497`).
- **Sample framing.** The transformer sees length-prefixed NALs, but the Matroska extractor writes
  Annex B start codes into the sample queue (`MatroskaExtractor.java:2610-2611`, `:2681-2682`). At
  renderer input a sample is therefore Annex B for Matroska; other containers are for DV1.1 to read.
- **RPU generation.** The bundled libdovi C API parses, converts and writes RPUs; it cannot generate
  one per frame (`DV7/libdovi/android-arm64/include/libdovi/rpu_parser.h:551-741`). The pure-Rust crates
  can: `dolby_vision` 3.4 (`DoviRpu::profile81_config`, `profile84_config`, `write_hevc_unspec62_nalu`),
  `hdr10plus` 2.1.5 (`Hdr10PlusMetadata::parse` reads one ST 2094-40 payload) and hdr-analyze's
  `dovi84_composer` (a lib crate). None has C dependencies. Writing an RPU serializes it, computes its
  CRC and adds emulation prevention (dovi_tool `dolby_vision/src/rpu/dovi_rpu.rs:231-237`, `:293-309`),
  so a changed L1 is a newly written RPU, never a patch of the escaped bytes.
- **HDR10+ → L1** is arithmetic on metadata (dovi_tool `src/dovi/generator.rs:211-216`): min 0, max from
  the peak source (default `histogram`), average from `average_rgb / 10`, then the generator clamps
  (max in 2081..4095, avg ≥ 819 or 1229, min ≤ 12). dovi_tool takes these values from the first frame of
  each HDR10+ scene and holds them for the shot (`generator.rs:189`, `:205-209`); `hdr10plus_tool` starts
  a new scene when the metadata differs from the previous frame. A live port computes L1 from each AU's
  own SEI and holds it while the scene key stays the same: the fields `hdr10plus_tool` compares, not
  the whole payload (`fraction_bright_pixels` is not compared; hdr-analyze `docs/RPU_BUILDER.md`,
  `SceneKey` and `Hdr10PlusHold`).
- **hdr-analyze per frame.** The statistics (PQ histogram, max-RGB peak, the min at P0.1, means) need
  only the current frame (`hdr_analyzer_mvp/src/analysis/frame.rs:644-919`).
- **hdr-analyze per shot.** Scene detection looks 4 analyzed frames around each frame for the score and
  12 before and 12 after for the baseline (`analysis/scene.rs:6`, `:10`). It then sorts all candidates of
  the file, strongest first, and an accepted cut blocks candidates closer than the minimum scene length,
  counted in source frames (`scene.rs:110-147`). A suppression can chain through nearby candidates, so
  the detector has no fixed streaming delay. Shot L1 is the min of the frame minimums, the mean of the
  frame max-RGB means and the max of the frame peaks (`l1_sidecar.rs:278-295`), so a shot's L1 is known
  only after its last frame.
- **The L1 sidecar** indexes scenes by measured presentation frame, and since version 5 records the
  stream's coded pictures and the leading RASL pictures no decoder outputs (`l1_sidecar.rs:13-18`,
  `:92-103`). It has no timestamps and no content identity beyond file name and size.
- **Not needed for L1.** The optimizer, the hue histogram and the histogram smoothing feed only the madVR
  output. Crop detection seeks 7 times across the file; `--crop-probes 0` commits on the first usable
  frame, which is the causal route.
- **Shot holding.** In the nine retail RPUs hdr-analyze checked, L1 changes only at shot starts
  (`docs/CM_ANALYZE_PARITY.md:192-197`). Those samples have no fades or dissolves. This plan holds L1
  per shot as a conservative policy; how a display behaves under other policies is not measured.
- **HLG → 8.4.** The composer is fixed per title (`dovi84_composer/src/lib.rs:42-65`, `:107-145`), and
  so is everything else except L1. `mkvdovi` refuses HLG without L1 measured through the selected
  composer (`mkvdovi/src/metadata/rpu_config.rs:35-56`), so a static-L1 8.4 RPU is a new policy, not a
  port. The 8.4 RPU describes only limited-range BT.2020 NCL input with BT.2020 primaries, and
  `mkvdovi` refuses any source tag that contradicts this (`mkvdovi/src/metadata/format.rs:343-377`);
  changing tags cannot repair such a source.
- **8.4 on this Shield model.** Plex on a Shield TV Pro into an LG C9 showed the Dolby Vision badge for
  8.4 files, and a canary composer turned the unchanged HLG base layer green (hdr-analyze
  `docs/ROADMAP_LOG.md:237-262`). The Shield-to-TV chain therefore decodes 8.4 and applies the composer.
  The fork's path is untested. In the same test, an HLG source signalled only in the VUI played as SDR.
- **Fork HLG detection (DV2.4, PR #13).** At track init, `HlgContract.resolve`
  (`MatroskaExtractor.java:3884-3892`) decides from the Matroska Colour element, now with
  MatrixCoefficients and Range (`:1825-1832`), and the first SPS's VUI (`HevcInitNals.firstSps`,
  `HevcVuiColour`; `:3525-3529`). The alternative-transfer SEI, from the hvcC or the first sample
  (`:3529`, `:2414`), is logged only. The decision is kept on the track (`getHlgDecision`); nothing acts on
  it before DV2.3.
- **CUDA is not an option.** CUDA for Android ended with CodeWorks for Android (1R6 had CUDA 6.5 and
  7.0; 1R7 dropped CUDA). One NVIDIA forum thread (forums.developer.nvidia.com/t/77215, June 2019)
  reports `cudaErrorInsufficientDriver` on Shield TV with Android 8.0. hdr-analyze's GPU path needs
  CUDA 12 and NVRTC.
- **Vulkan on the Shield has what the import needs, on paper.** `cmd gpu vkjson` on SE 9.2.4
  (2026-11-14, `docs/ROADMAP_LOG.md`) reports Vulkan 1.1.178, NVIDIA driver 495.00, the feature
  `android.hardware.vulkan.compute`, `VK_ANDROID_external_memory_android_hardware_buffer`,
  `VK_KHR_sampler_ycbcr_conversion` with its feature on, `VK_EXT_queue_family_foreign`,
  `VK_KHR_external_fence_fd`, `VK_KHR_16bit_storage`, `shaderInt64` and 48 KB compute shared memory.
  `G10X6_B10X6R10X6_2PLANE_420_UNORM_3PACK16` can be sampled (midpoint and cosited chroma) but is no
  storage image. `VK_KHR_timeline_semaphore` is absent. The public reports on vulkan.gpuinfo.org are
  from Android 7.0 (Vulkan 1.0.x, no AHardwareBuffer import) and no longer describe this box. Not shown
  by a capability list: that the decoder's output buffers import, in which format, and with exact code
  values (G-A, DV1.2). Kodi Tegra has code for the first two (2.9); exact values are still unproven.
- **wgpu cannot import decoder frames.** It has no YCbCr samplers or external formats
  (github.com/water-rs/wgpu-external-frame issue 16 and PR 17); the import needs raw Vulkan (`ash` or
  C++). wgpu could still run the reductions after a copy. The public `YCBCR_P010` image format starts at
  API 31, so on API 30 a P010 output is a capability to probe, not an assumption.
- **Renderer input.** In Media3 1.8.0, `onQueueInputBuffer` receives the codec's own input buffer
  (`MediaCodecRenderer.java:432`, `:1394`). The hook runs at `:1542`, and `queueInputBuffer` sends
  `limit()` bytes after it (`:1555-1560`); after that the renderer no longer owns the buffer. A codec
  reconfiguration can put parameter sets in front of the sample (`:1421-1430`). A subclass can rewrite
  bytes in place or append up to the buffer's capacity; it cannot grow the buffer or wait. Codecs are
  flushed and released without a renderer reset (`:1494-1499`); the fork's
  `DecodeOrderPtsVideoRenderer.kt:146-154` already handles every flush and release.
- **Look-ahead.** The player loads 15 to 45 s ahead of the playhead
  (`NuvioExoPlayerPerformanceHelper.kt:57-58`), within a byte budget of at most 500 MB on the 3 GB
  Shield Pro (`BufferSizing.kt:17`; the 2 GB Shield gets 150 MB). The budget is lowered for the back
  buffer and other uses (`BufferSizing.kt:75-99`, `ReadAheadReserve.kt:54-63`), so a reservation for
  analysis shortens the look-ahead it needs.
- **Second decode today.** The app has no Vulkan or GLES code. Seek thumbnails decode sparse keyframes
  in software through a dlopen'd FFmpeg; the device report measured that sweep at 43 % CPU and 387 MB
  native heap.
- **Output formats.** The 2019 Shield outputs Dolby Vision and HDR10, not HDR10+ (The Verge,
  2019-10-28; androidtvnews.com, "NVIDIA Shield differences").
- **Decoder.** NVIDIA specifies "up to 4K HDR playback at 60 FPS (H.265/HEVC)" (nvidia.com/shield). No
  source shows two concurrent 4K decodes. On the desktop, decode limits hdr-analyze, not analysis
  (1888 fps against 766 fps for 4K HLG, `docs/CUDA_PIPELINE.md:215-217`); on the Shield the second
  decode and the shared LPDDR4 are the scarce resources, not the 256 GPU cores.

## 2. Architecture

```text
extractor, per AU in decode order
 ├─ HDR10+ SEI ──────────────► HDR10+ provider ─────────────────────────────┐
 ├─ copy of the AU ──► analysis decoder ──► Vulkan statistics ──► shot builder ──┐
 │                                                                              ▼
 │                                              shot commitment (per presentation-order shot)
 ├─ RPU of the committed or fallback provider ──► SampleQueue ──► renderer input:
 │                                                  swap in the RPU committed for this AU's shot
 │                                                  ──► Dolby Vision decoder ──► TV
 └─ Format at track init: video/dolby-vision, dvhe.08.LL (decision table below)
shot lists (playback manifest: local sidecar, LAN server, cache) ──► shot-list provider ─┘
```

### 2.1 Providers

Every AU carries a complete, valid RPU. Providers are judged on three separate questions:

1. **Admissible.** The provider matches the content identity, the timeline, the colour and composer
   contract, and has recorded provenance. An inadmissible provider is never used.
2. **Complete.** The provider covers the whole shot.
3. **Quality class.** `full` (every frame, full resolution, the reference scene policy), `approximate`
   (decimated frames, a causal scene detector, an approximate crop), or `static`.

Default choice per shot: for HDR10+ content, the HDR10+ provider; replacing it with any measured shot
list, `full` included, needs an explicitly enabled policy accepted by G-E. For other content, an
admissible, complete `full` shot list, then a complete `approximate` measurement, then static. "Exact"
means a full-quality analysis of the same file, never just a matching file.

### 2.2 Shot commitment

L1 holds for a shot and changes only at its first frame, where `scene_refresh_flag` is set. Before any AU
of a presentation-order shot is queued to the decoder, the injector commits a provider, an L1 and a
policy revision for that shot, and the commitment is frozen. With B-frames the first AU submitted for a
shot need not be its first frame in presentation order, so the commitment must exist before that AU.
Results that arrive after the commitment go to the cache or to a later shot that is not committed yet. A
mid-shot refresh is not allowed in this plan; if it is wanted later, it is a separate, tested policy.

**Scene refresh at a start or seek (2026-10-23).** The default is `mkvdovi` parity: the flag is set
only on a shot's first frame in the linear stream. A static title therefore sets it on frame 0 only, and
the first AU after a mid-file start or a seek carries 0, as an `mkvdovi` file played from the same point
does. A `debug.nuvio.*` switch instead sets it on the first AU of every generation (section 2.3), which
is the one exception to the rule above. DV3.2 plays a mid-file start and seeks with both settings and
keeps the default unless the TV shows a difference. Media3 can seek inside samples it has already
extracted without running the extractor again; such samples keep the flag they were given (DV1.1 reads
that path). `scene_refresh_flag` is coded ue(v), so the two variants of an RPU can differ in size: the
fork's wrapper renders both once per shot, and the headroom check below uses both.

**Implemented in DV2.7 (Matroska).** Frame 0 is the first AU of the track that the vendored extractor
reads while it reads from the start of the file (Media3 opens every load with `seek(0, 0)`, which
counts as the start). The extractor records the Cluster that holds it, which need not be the Segment's
first Cluster (a TS capture remuxed to MKV can open with an audio-only Cluster). A start from the
beginning and a seek back to that Cluster both set the flag on the track's first AU in it, and a laced
block sets it on its first frame only. If a seek to a non-zero position or a resync comes before the
track's first AU was read, frame 0 stays unknown for the rest of the extractor's life. Then no AU gets
the flag by default, which is what a mid-file resume shows anyway. The switch is
`debug.nuvio.dv_refresh_every_start`: with 1 the flag is also set on the first IRAP AU after every
`Extractor.seek` or resync. It is the first IRAP AU, not simply the first AU, because Media3 drops the
AUs before the first keyframe after a seek. The switch is read once per extractor.

Before a late provider is committed for a shot, a size and headroom guarantee must hold for every AU of
that shot, including the scene-refresh variant and any reconfiguration prefix; checking only the first AU
is not enough. If the guarantee cannot be established, the whole shot keeps its fallback. A test covers a
later AU with less headroom than the first; no fallback inside a shot is allowed.

**A rejected manifest inside a shot (settled in DV4.7).** The manifest matcher (section 2.8) can reject
on any AU. At that point the manifest is no longer admissible, so the provider changes inside the
shot: the one exception to the rule above. With B-frames, the AU that fails can be a reference picture
decoded ahead of earlier-presented B-pictures, so refreshing only that AU can leave the first presented
fallback picture without a scene refresh. The rule: the source marks the first AU it writes from the
fallback (`AuRpu.providerSwitch`); `ConvertedTrackInjector` sets the refresh on that AU and on every
later AU of the generation whose presentation time is lower than that of every AU written since the
switch. AUs are written one by one, so this running minimum is how the lowest-pts AU queued after the
rejection gets the flag; the price is a refresh on a few more fallback AUs inside the reorder window,
all with the fallback's L1. A seek or resync ends the window. The source gives the fallback's RPU from
the switch on, never the rejected manifest's last one. AUs decoded before the rejection keep the
manifest's L1 even when they are presented after fallback pictures; they are already written. Tests:
`MatroskaRpuInjectionTest` (a rejection on a future reference followed by earlier B-pictures) and
`ConvertedTrackInjectorTest`.

### 2.3 AU identity and invalidation

An AU is identified by content and track, configuration revision, analysis generation, decode-order
sequence number and original presentation time. A presentation time alone is not enough: a seek or
codec reuse can repeat it. Decoded analysis outputs are joined to these identities. The analysis
watermark is a presentation-order completeness watermark: it advances only when every earlier
presentation-order frame is analysed or known to be skipped, so a B-frame reorder gap holds it back.

Seek, codec flush, codec release, an incompatible format change and a discontinuity each start a new
analysis generation. Results of an older generation are dropped; only validated, immutable metadata (a
finished cached shot) carries over. Tests cover duplicate presentation times, B-frames across cuts,
backward seeks, late callbacks, end-of-stream drain, codec reuse and the drop-to-keyframe path.

The generation changes in the same critical section that stops issuing work for the old one, not after
it. AetherEngine changed its delivery epoch after the lock was released; a callback in that gap took a
new-epoch ticket, which was dropped as stale, and delivery stalled until its stall guard skipped the
hole (section 5.3). A test covers a new-generation result that arrives before the generation change is
installed.

### 2.4 Injection and replacement

- **Extractor injection** for providers that are ready when the AU is read: static, HDR10+ and a shot
  list loaded at start. It reuses the existing transformer.
- **Renderer replacement** for providers that become ready later: a LAN server or a measurement. Complete
  replacement RPUs are written off the renderer thread, CRC and emulation prevention included. At the
  synchronous `onQueueInputBuffer` hook the injector finds the placeholder RPU in the codec's actual
  framing (Annex B for Matroska, a length prefix where the container keeps one, with any reconfiguration
  prefix in front), checks the real serialized size against the buffer capacity, moves the following
  bytes, writes the RPU, updates a length prefix if there is one, and sets the limit. Parameter sets and
  every other NAL stay byte-identical. Codec-owned memory is never kept or changed after the buffer is
  queued.
- The hook does not wait. If a decision must wait for analysis, the wait belongs before the sample is
  copied into the codec buffer (a readiness gate on the sample stream), as in Codex's first design.
- Tests: growth and shrinkage of the RPU, CRC round trips, payloads that contain start-code patterns,
  reconfiguration prefixes, and byte-identical non-RPU data. The first implementation supports only the
  containers whose framing DV1.1 has verified.

**Extractor injection, implemented in DV2.7 (Matroska).** `DolbyVisionMatroskaTransformer` is the
injector:
- At track init, after the decision table and before the Format is built, the extractor asks
  `prepareDolbyVisionConversion`. Without an RPU for the target, or when the RPU does not fit the
  hvcC's NAL length field, the track stays native (`Native("no RPU: …")`), so a Dolby Vision Format never
  goes out without RPUs.
- `StaticDvRpuSource` is the 8.4 provider: the BT.2100 composer and `static84L1()`. For
  DV3.2's G-C check, `debug.nuvio.dv_hlg_canary` = 1 gives it the canary composer instead (a TV that
  applies the composer shows the picture green); like the refresh switch it is read once per extractor,
  and the `DV_INJECT` log line names the composer a playback used. It renders
  the one shot at track init and releases the builder handle at once, because `ShotRpu` holds its own
  bytes. 8.1 comes from the HDR10+ provider of DV3.1 (below), and for a PQ track with a playback manifest
  from the static 8.1 RPU of DV4.10 (2.8); static HDR10 on its own is DV3.3.
- A converted track always takes the transform path. There `injectDolbyVisionRpu` (one
  `ConvertedTrackInjector` per track) copies every NAL byte for byte, drops any RPU NAL the AU already
  carries and appends the shot's RPU as the last NAL, where `dovi_tool` and the Profile 7 path put it.
  The HDR10+ strip mode runs after it.
- An AU whose NAL lengths do not parse keeps its bytes; the extractor's Annex B writer then refuses it
  as before.

**HDR10+ → 8.1, the rules (DV3.1, Matroska).** The provider ports `dovi_tool generate --hdr10plus-json`
as `mkvdovi` runs it, per AU, in the extractor. The rules of hdr-analyze `docs/RPU_BUILDER.md` ("HDR10+ →
L1"), and what the extractor's decode order changes in them:

- **Which tracks.** A PQ track (the PQ row of 2.5) converts only when its first AU, or the hvcC, carries
  an HDR10+ payload that `Hdr10PlusFrame::parse` accepts. A PQ track without one stays native, unless
  its playback manifest converts it (DV4.10, 2.8), until DV3.3 adds static HDR10. Matroska has no
  HDR10+ flag, and BlockAdditions with T.35 are VP9 only in the extractor, so the evidence is the
  in-band SEI, read by the first-AU scan of DV2.10.
- **Which messages.** Every `user_data_registered_itu_t_t35` message (payloadType 4) of every prefix SEI
  NAL before the first slice. Its RBSP from the country code on is the payload. One that is not HDR10+
  (code 4) is skipped, as `hdr10plus_tool` skips it; the first HDR10+ message of the AU counts. A
  suffix SEI is not read: encoders put HDR10+ in a prefix SEI, so a suffix-only stream is a known gap.
- **L1 per AU.** L1 is a function of the fields in `SceneKey` alone (average maxRGB, the percentiles,
  MaxSCL; the peak source and the CM version are fixed per track). So the L1 of an AU's own payload
  equals the L1 `dovi_tool` holds for that AU's scene, in any read order. The provider computes L1 from
  each AU's payload and never holds a decode-order "current scene": that would give the leading
  pictures of an open-GOP cut the next scene's L1. Defaults are `mkvdovi`'s: peak source `histogram`,
  CM v4.0, the L1 average floor of the CM version (V29's floor is for measured L1 only).
- **An AU without a payload** gets the previous payload in decode order, as `hdr10plus_tool` (and FFmpeg)
  give it to `dovi_tool`. A payload that fails to parse or validate (code 5, a multi-window payload
  included) or has no value for the peak source (code 6) is treated the same way, with one log line per
  track. After a seek or a resync the previous AU in decode order is not known. Until the first payload
  of the new generation, an AU carries the last L1 the track wrote, which is the first AU's L1 when
  nothing was written yet. This is the one place where the L1 can differ from `dovi_tool`. Real HDR10+
  streams carry a payload in every AU, and the extractor resumes at a keyframe, so the gap is the AUs of
  a stream that omits payloads, not the normal case.
- **Scene refresh.** `dovi_tool` sets `scene_refresh_flag` on the first frame of each scene, and a scene
  starts when the key differs from the previous frame's in presentation order. The extractor writes each
  AU's bytes before it reads the next AU, so with B-frames the previous frame in presentation order may
  not be read yet. The rule used: an AU gets the flag when its key differs from the key of the AU with the
  largest presentation time below its own among the AUs read since the last reset (a small map from
  presentation time to key, the last 64 AUs). When the true predecessor was already read, this is
  `dovi_tool`'s rule. When it was not, the AU is compared with an earlier frame. That gives an extra flag
  on an AU whose L1 equals its predecessor's (a B-pyramid whose scene starts on a B-frame: the anchors
  read before it are flagged too), and misses a flag only when the keys go A, B, A within an anchor's
  display lead. The bound is that lead (the frames between two anchors), not `sps_max_num_reorder_pics`:
  on the DV3.1 title the reorder depth is 2 and extra flags lie up to 4 frames after a scene start. So
  every L1 change in presentation order carries the flag, except that A-B-A case. Extra flags
  carry an unchanged L1; this is the HDR10+ exception to "no mid-shot refresh" in 2.2.
  Leading pictures of an open-GOP cut compare with the old scene's trailing pictures and get no flag.
  Codex's review (2026-10-29) proposed the flag on every AU whose predecessor is not known to be read;
  with x265's default B-pyramid that flags most frames of every scene, a larger departure from `mkvdovi`
  than the A-B-A case, so it is not used.
- **Starts and seeks.** The DV2.7 rules stay: the flag on frame 0, and with
  `debug.nuvio.dv_refresh_every_start` on the first IRAP AU of every generation. A reset clears the
  map, so the first AU after a seek has no predecessor and gets no flag of its own (`mkvdovi` parity
  for a start inside a scene). A seek that lands on the first AU of a scene therefore gets no flag where
  the `mkvdovi` file has one; the switch is the way to test whether the TV cares (DV3.2 asks the same for
  8.4). The first payload after a carried-over L1 gets the flag when its L1 differs from the carried one.
- **Presentation time.** A Matroska block time is a presentation time. The extractor passes each AU's,
  with a laced block's frames at the block time plus the default duration per frame, as the sample
  queue gets them.
- **The RPUs.** The builder handle is created at track init with the Profile 8.1 params of `mkvdovi`:
  CM v4.0 with the crate's default config and neutral trims (`CmMetadata::mkvdovi_default`), L6 from
  the Matroska MasteringMetadata, MaxCLL and MaxFALL, and the source range of `source_range_81` over
  the final L6 mastering values (none when they are implausible). A field the container does not state
  takes `mkvdovi`'s default (1000 / 0.005 nits, MaxCLL 1000, MaxFALL 400); a zero MaxCLL or MaxFALL
  counts as not stated, a zero mastering minimum is kept, as `mkvdovi` keeps it. When only one of MaxCLL
  and MaxFALL is stated and the filled one breaks MaxFALL <= MaxCLL, the filled one gives way
  (`resolve_light_levels`). L9's source primaries are `detect_source_primaries`': the mastering display's
  gamut (P3 0, BT.709 1, BT.2020 2, matched on the red, green and blue chromaticities within 0.002),
  then the container's Primaries (1, 9, 11 and 12), BT.2020 otherwise. The mastering minimum
  is rounded to 0.0001 nits, and each field is capped at 10 000 (`Level6::clamped`), where `mkvdovi`
  would refuse the title. What the container does not state comes from the stream's SEI when it has
  it (DV3.4, below). A shot is rendered
  when an L1 is new, and the last few are cached (scenes can alternate). The handle lives until the
  extractor is released: `release()` now reaches the transformer, and preparing a track again releases
  the injector it had.
- **Every AU gets an RPU.** The track converts only when the first AU's payload renders and the NAL
  length field has at least 2 bytes (an 8.1 RPU is far below 64 KiB). A shot that fails to render, or an
  exception in the provider, gives the AU the last shot written, with one log line per track. An AU
  whose NAL lengths do not parse is refused by the extractor's Annex B writer, as before.
- **HDR10+ SEIs stay in the stream**, as `dovi_tool inject-rpu` leaves them. The HDR10+ strip mode still
  runs after the injection when it is on. The provider reads the payload before that.
- **Revert.** `debug.nuvio.dv_hdr10plus` = 0 keeps every PQ track native, read once per extractor, apart
  from one an HDR10 playback manifest converts (DV4.10, its own setting, 2.8). The setting, now "Convert HLG and
  HDR10+ to Dolby Vision", covers both.

**Implemented in DV3.1 (Matroska).** `DvRpuSources` asks `StaticDvRpuSource` for 8.4 and
`Hdr10PlusDvRpuSource` for 8.1; `prepare` gets the track's `DvTrackFacts` (the HDR10+ candidates of the
hvcC or the first AU, and the MasteringMetadata, MaxCLL and MaxFALL the container states; the extractor
now records whether MaxCLL and MaxFALL are stated, as Media3 fills in 1000 and 200 otherwise).
- At track init a PQ track whose hvcC has no HDR10+ payload the library accepts is native (`no RPU: …`). If
  the table made it 8.1 and the transformer converts HDR10+ (`convertsHdr10Plus`: conversion on and the
  switch not 0), the DV2.10 early scan reads its first AU too, under the log name `HDR10+ SEI scan`.
  `HevcInitNals.readAuPrefix` collects the T.35 payloads of the prefix SEI NALs before the first slice
  (`hdr10PlusPayloadsInSei`: payloadType 4 with the header `B5 003C 0001`). When there is one,
  `applyFirstAu` runs the table again with them, and the Dolby Vision 8.1 Format replaces the provisional
  HEVC one before any sample, as for HLG. The scan's limits are DV2.10's: a laced, compressed or
  encrypted first block, or a payload only in a later AU, leaves the track native.
- `ConvertedTrackInjector` takes a `TrackRpus`: `StaticTrackRpus` for 8.4, `Hdr10PlusTrackRpus` for
  8.1. The injector still sets the DV2.7 refresh (frame 0, the switch) and ORs in the source's own.
  `Hdr10PlusTrackRpus.next` reads the AU's payloads (`HevcInitNals.hdr10PlusPayloadsInAu`, before the
  strip mode), asks `nativeHdr10PlusFrame` for L1 and key, and keeps the presentation time → key map of
  the last 64 AUs. Shots are cached by L1 (8). The extractor passes each AU's presentation time to
  `injectDolbyVisionRpu`.
- `MatroskaExtractor.release()` calls the transformer's `onRelease`, which releases every track's
  injector; `prepareDolbyVisionConversion` releases the injector a track had before.
- Tests: `Hdr10PlusDvRpuSourceTest` (the rules above on a fake library: B-pyramid, open GOP, gaps,
  resets, the L6 rules), `MatroskaHdr10PlusTest` (through the extractor), `HevcInitNalsTest` (the
  payload walk, emulation prevention included), and in `native/rpu_builder` the fixture test that
  per-AU L1 with key-change refresh writes the 16 HDR10+ `dovi_tool` outputs byte for byte.
- Device check: `scripts/rpu_dump_to_bin.py --order pts` writes the DV2.8 dump in presentation order,
  and `scripts/rpu_l1_compare.py` compares it with `dovi_tool generate --hdr10plus-json`'s RPUs frame by
  frame: L1 and the rest of the RPU must be equal, `scene_refresh_flag` differences are reported.

**HDR10+ static metadata from the SEI, the rules (DV3.4, Matroska).** `mkvdovi` reads its static metadata
from MediaInfo, so these rules follow what MediaInfo 26.10 reports for encoded and hand-muxed Matroska
files with differing container and SEI values. They change L6, the source range and L9, never L1 or the
scene refresh.

- **Which messages.** Mastering display colour volume (payloadType 137) and content light level (144) in
  the prefix SEI NALs of the hvcC and of the first AU before its first slice. No later AU is read. A
  message of at least 24 or 4 bytes counts, because MediaInfo accepts a longer payload too; a shorter one
  is ignored and the walk goes on. MediaInfo reads the SEI suffix NALs and later slices too (known
  differences, below).
- **Layout.** Three x, y pairs as u16 in 0.00002 units, the white point the same way, then maximum and
  minimum luminance as u32 in 0.0001 nits. H.265 orders the pairs G, B, R. `DvTrackFacts.masteringPrimaries`
  is R, G, B, W. MediaInfo also accepts other orders: it reports P3 for R, G, B and for B, G, R. So
  each pair is sorted by its chromaticity (blue: x and y below 0.35; green: y >= x; red: the rest), and
  the spec's order is used when that does not give one of each.
- **Several messages.** In reading order, hvcC first, the first mastering display message with usable
  primaries stays whole, and the last stated content light level wins. Until a message has usable
  primaries, a later message's luminance pair replaces an earlier one. MediaInfo does all of this, across
  the hvcC and the AU as well as inside one AU.
- **Precedence, one rule per MediaInfo field.** The container's value wins over the SEI, then the default
  applies, for each of four fields.

| Field | Container wins when | Otherwise |
|---|---|---|
| Mastering luminance | it states both LuminanceMax and LuminanceMin, a zero included | the SEI's pair, then DV3.1's rule |
| Mastering primaries | it states all 8 chromaticities | the SEI's, then the Colour element, then BT.2020 |
| MaxCLL | it states a value above 0 | the SEI's value above 0, then the default |
| MaxFALL | it states a value above 0 | the SEI's value above 0, then the default |

  Mastering luminance is one field because MediaInfo reports it as one. A lone LuminanceMax or LuminanceMin
  beside an SEI loses to the SEI's pair, so one RPU never mixes the two sources. Without an SEI, a lone
  value stays as DV3.1 uses it, with the default for the other; there MediaInfo reports nothing and
  `mkvdovi` writes both defaults. A container MaxCLL of 0 counts as not stated: MediaInfo then gives the
  stream's value as `MaxCLL_Original`, which `mkvdovi` reads.
- **Values that are not stated.** An SEI MaxCLL or MaxFALL of 0 or 65535 is not stated. MediaInfo drops
  0. It passes 65535 on and `dovi_tool` then refuses the RPU; hdr-analyze's `Level6::clamped` notes that
  65535 often means "not measured". Any other value above 10 000 is capped as in DV3.1. One chromaticity
  of 0xFFFF leaves the primaries unstated, and a luminance of 0xFFFFFFFF, either one, leaves the pair
  unstated. MediaInfo drops both, and 0xFFFFFFFE is not treated that way.
- **Implausible mastering values** from the SEI stay in L6, capped, as `mkvdovi` keeps them.
  `source_range_81` judges the SEI's pair as stated, before the cap and the rounding of the peak. A 5-nit
  minimum capped to 1 nit, or a 99.6-nit peak rounded to 100, would pass otherwise. Without a source range
  the generator's L6 lookup decides. For a peak above 10 000 nits that lookup gives 4095, the same as the
  cap would. Container values keep DV3.1's rule, with the capped values, so switch 0 changes nothing.
- **MaxFALL <= MaxCLL.** The rule of `resolve_light_levels` stays for a filled default, and a value from
  the SEI counts as stated. When both are stated and at least one comes from the SEI, a MaxFALL above
  MaxCLL is lowered to MaxCLL. This departs from `mkvdovi`, which keeps both when both are stated; its
  ROADMAP C3 lists that as a gap. Two container values stay as DV3.1 keeps them.
- **A wrong MaxCLL is passed on.** The SEI of the DV3.1 title, S01E02, says MaxCLL 108, while its HDR10+ L1
  reaches 351 nits in the first 255 s. `mkvdovi` writes the stated value and at most warns. `dovi_tool
  generate` with MaxCLL 108, 351 or 1000 changes only the two L6 fields and the CRC, on all 9 fixture
  frames: no L1, trim or source range. Dolby describes L6 as HDR10 cross-compatibility data, but nothing
  found states that an LG panel ignores it. A truer value is not available at track init, and L6 is
  static, so a running maximum would change L6 during playback. The app keeps `mkvdovi` parity, and the
  owner's A/B is the check.
- **Both conversion paths.** A track that the first-AU scan converts reads the SEI from the hvcC and from
  that AU. A track that converts at init from an hvcC HDR10+ payload was not scanned before. When the
  container and the hvcC leave a field open, the scan now reads its first AU too, and the track's RPU
  source is prepared again before any sample. The Format does not change. When the scan ends without the
  AU, or the new source fails, the track keeps the source it has: such a track never falls back to
  native. HLG tracks, native tracks and conversion off read nothing new, and their samples stay
  byte-identical.
- **Revert.** `debug.nuvio.dv_sei_static` = 0 gives today's RPUs and adds no scan, read once per extractor.
- **Log.** The `DV_INJECT` line names the origin of each value (container, SEI or default) and prints what
  the SEI stated, marked as ignored when the switch is 0, so both sides of an A/B show the same inputs.

**Known differences from `mkvdovi` (DV3.4).**
- An SEI that first appears after the first AU is not read, and a later MaxCLL does not replace the first
  AU's. MediaInfo reads ahead. A track with the hvcC's values complete does not read the first AU either.
- Static metadata in a suffix SEI, or in a prefix SEI after the first slice, is not read. MediaInfo reads
  both, so such a title gets the defaults here.
- The primaries tolerance stays 0.002. MediaInfo names a gamut only up to about 0.0004, so between the two
  the app writes the nearest gamut's L9 where `mkvdovi` falls back to the Colour element. It also ignores
  the white point, where MediaInfo prints the raw values for one it does not know.
- `mkvdovi` truncates `minimum * 10000`, so a printed 0.0003 becomes 2 and 573 of the codes up to 10 000
  drop by one. The app keeps the SEI's own code. Codes 1, 5, 10, 50, 100 and 500 are equal.
- A 2- or 3-byte content light level message gives MediaInfo its MaxCLL. The app ignores it as truncated.
- After a short message, MediaInfo loses a following mastering display of the same NAL. The app reads it.
- `mkvdovi` truncates a fractional peak in L6 where the app rounds it: 999.6 nits gives 999 and 1000. The
  source range is the same for both.

### 2.5 Signalling decision table

The Matroska extractor publishes the Format before it reads a frame, so the decision uses only container
metadata and the SPS in the initialization data.

| Input at track init | Decision |
|---|---|
| Track already carries Dolby Vision (dvcC or `dv*` codecs) | Existing path; no conversion |
| Protected content, setting off, or no Dolby Vision display or decoder | Native playback |
| HEVC Main10, PQ from the container or SPS VUI, no contradicting tag | Dolby Vision 8.1 when the hvcC or the first AU carries HDR10+ (DV3.1, 2.4), or with HDR10 manifests on (DV4.13, or `debug.nuvio.dv_manifest_hdr10` 1) when the file's playback manifest passes every check (DV4.10, 2.8); native otherwise until DV3.3 |
| HEVC Main10, HLG from the container or SPS VUI, limited range, BT.2020 NCL matrix and BT.2020 primaries (untagged fields accepted with a log line) | Dolby Vision 8.4 |
| HLG with a contradicting range, matrix or primaries tag | Native playback |
| HLG in an alternative-transfer SEI (preferred transfer 18) of the hvcC or the first AU, over stated transfers that are HLG-compatible (1, 6, 14, 15) or unspecified, the other fields as in the HLG row (BBC broadcast HLG) | Dolby Vision 8.4 (DV2.10) |
| An hvcC without an SPS (parameter sets only in the access units): the first AU's SPS and alternative-transfer SEI, read before the Format is published, decide as in the rows above | As those rows (DV2.11) |
| Transfer unknown at track init and no HLG SEI before the Format is published | Native playback, unless a separately tested Format-change path is enabled |

**Implemented in DV2.10 (Matroska).** Broadcast HLG states an SDR transfer in the VUI (BBC broadcast
HLG states 14, BT.2020 10-bit) and HLG only in an alternative-transfer SEI (H.265 D.2.38), so a decoder that
ignores the SEI shows SDR; the Shield does. H.273 gives transfers 1, 6, 14 and 15 one curve, the SDR
curve HLG is backward compatible with, so `HlgContract.resolve(container, vui, sei)` reads them, and an
unspecified transfer, as HLG when the SEI says 18; every other field rule stays, and a stated transfer
outside that set (PQ, linear) keeps the decision the SEI would not change. An SEI in the hvcC decides at
track init. An SEI in the first AU is read by the extractor's early scan, the one that refines DTS
mime types: right after the Tracks element, before the formats are published, it peeks the track's first
block and walks its NALs up to the first slice (at most 64 KiB; `HevcInitNals.preferredTransferInAuPrefix`).
Only a track that the SEI would make HLG is scanned: conversion on, no hvcC SEI, no encryption, no
compression, and `resolve(..., 18)` an 8.4 decision; an encrypted or compressed track that the SEI could
make HLG is logged as not scanned. Track init has already published a provisional HEVC Format (as for
DTS); when the SEI says HLG, the decision table runs again and the Dolby Vision Format replaces it before
`endTracks` and before any sample, so no sample is ever attached to the HEVC Format and there is no
Format change during playback. The scan reads only the track's first block: a laced, empty or unsized
first block, malformed NAL lengths, NALs before the first slice past the cap, an SEI only in a later AU,
or a first block the scan does not reach (the end of the input or the 8 MB scan budget) leave the track
native with a `HLG SEI scan` log line; an HLG SEI that the first written sample shows after that is
logged as found after the Format was published. H.265 lets a prefix SEI follow a slice that is not the
last of its AU; encoders put the alternative-transfer SEI before the first slice, and one between slices
is not read. A read error during the scan (not the end of the input) is rethrown with the Tracks
element still pending: the scan only peeks, so Media3's retry reuses the extractor at the same position
and scans again (a retry of a stream of unknown length restarts at 0, where the re-read Tracks element
starts the scan again); a pending scan runs before the parser reads on, so a retry never reads past
the first AU. A Cluster after an unknown-size Cluster is read as its sibling, and a Cluster or BlockGroup
nested deeper than a BlockGroup in a Cluster is not descended into. The HLG contract log line says `HLG for 8.4 from the
alternative transfer SEI` when the SEI decided. With conversion off nothing is scanned and nothing
changes: the native Format keeps the transfer the container states.

**Implemented in DV2.11 (Matroska).** The BBC broadcast HLG samples of the DV3.2 device session have an
hvcC with no parameter-set arrays: the VPS, SPS and PPS travel only in the access units, so track init
had no SPS, the HLG contract refused ("no readable SPS") and the SEI could not act. A track whose hvcC
has no SPS is a scan candidate too: the early scan collects the parameter sets with the SEI from the
NALs before the first slice of the first AU (`HevcInitNals.readAuPrefix`), the contract decides again
with that SPS (an in-band SPS that states HLG converts without an SEI), and a converted track gets the
AU's parameter sets as its initialization data, one Annex B buffer as Media3's `HevcConfig` builds it,
followed by whatever the hvcC held (an SEI array), so the Dolby Vision decoder has them before the first
sample. A native track keeps its empty
initialization data. Track init logs the decision's inputs (`HLG inputs`: the container Colour, the
parsed SPS, and for an unreadable SPS the hvcC's NAL types and SPS bytes), and an HEVC track an HLG SEI
could not convert says why (`not scanned, an HLG SEI would give …`).

The Dolby Vision level comes from the stream's resolution and frame rate. If the decoder fails to
configure, playback falls back to native. The first implementation covers Matroska; MP4 and TS each need
their own signalling and injection step.

**Implemented in DV2.3 (Matroska).** `DvSignalling.decide` (`core/player/DvSignalling.kt`) is the table;
the vendored extractor runs it in `Track.initializeFormat` before the Format is built, after the HLG
contract, for HEVC tracks without a dvcC or `dv*` codecs, and keeps the result on the track
(`getDolbyVisionSignalling`, for DV2.7).
- The PQ row is `HlgContract.resolvePq`: the HLG contract's field rules with transfer 16.
- A converted Format is `video/dolby-vision`, `dvhe.08.LL`, with the contract's base-layer ColorInfo
  (8.4: `Hlg84.baseLayerColorInfo`, HLG; 8.1: PQ), the container's static HDR block and the hvcC
  parameter sets.
- The level is the lowest whose pixel rate and width hold the stream, from FFmpeg's
  `libavcodec/dovi_rpuenc.c` table (Dolby's PDF was not read), with the DefaultDuration rate or 60 fps
  without one; above level 13 the track plays native.
- The gate, once per playback (`DvConversionGate`): the setting `convertHdrToDolbyVision` (off; shown
  on Nvidia since DV2.7, as "Convert HLG and HDR10+ to Dolby Vision" since DV3.1; greyed out in
  the strip and HDR10 base-layer modes), the revert switch `debug.nuvio.dv_convert` (0 turns it off, nothing turns it on),
  Nvidia, a Dolby Vision decoder and display, `DoviRpuBuilder.isAvailable()`, and neither the strip,
  HDR10 base-layer nor map-to-HEVC mode. Since the sync of 2026-12-02 a playback with ClearKey keys is disarmed
  after the gate (`DvConversionGate.disarmedByClearKey`, log `DV_CONVERT: off (ClearKey)`), because upstream
  rewrites no sample on ClearKey playback (895209966). A Dolby Vision decoder failure of a playback that signalled a
  converted track adds the stream to `dvConvertDisabledStreamUrls` and replays it native through
  `retryCurrentStreamWithDolbyVisionFallback`.

### 2.6 HLG measurement

Measured HLG L1 is taken in the PQ domain reconstructed by the selected composer: the luma curve, the
chroma MMR on downsampled luma, the upsampling at the stream's chroma siting, then the RPU matrix and
max-RGB (`frame.rs:682-710`, `:766-784`; `kernels.cu:178-289`). Generic HLG luminance is a different
signal and never stands in for it. The compose pass is therefore part of the first measured HLG tier.
Sampling may be approximate; the signal may not. An absent curve is the identity, not zero: AetherEngine
showed a green and purple picture when chroma curves with fewer than two pivots returned 0.

### 2.7 Shared Rust code

hdr-analyze provides three separate pieces, each in its own pull request:

1. **RPU builders** (8.1, 8.4, HDR10+, static), which the Android bridge needs first. `mkvdovi` output
   stays byte-identical. Done: `dovi_rpu_builder`, hdr-analyze E16.1 (PR #67, 2026-10-22), byte-identical
   to `dovi_tool generate` 2.3.4; contract in hdr-analyze `docs/RPU_BUILDER.md`. Not included: the HDR10
   MaxCLL/MaxFALL heuristic of DV3.3, which lives in the fork's Kotlin (`Static81L1`, DV4.10, 2.8).
2. **Analyzer extraction**: per-frame statistics on plain planes and shot L1, with no behaviour change.
3. **A causal scene detector**, versioned on its own, with a chosen delay and a rule that commits a
   boundary irreversibly. It is a new policy: its disagreement with the global detector is measured, and
   the global detector stays the reference for offline parity.

JNI, Gradle and APK integration stay in the fork.

**Packaging (link test, 2026-10-23).** The vendored `libdovi.a` is itself a Rust staticlib (`dolby_vision`
3.3.2, rustc 1.93.0, not LTO-merged), so a second Rust staticlib cannot share `libdovi_bridge.so` with it:
- With fat LTO, the NDK 29 link fails on `duplicate symbol: rust_eh_personality`, an unmangled name in
  both copies of std. `panic = "abort"` does not remove it.
- Without LTO and with the exact rustc that built `libdovi.a`, the link succeeds, because both archives
  carry the same std object and the linker keeps one. That holds only while the two compilers match, so
  it is not used.

The builder therefore ships as its own `cdylib` (`System.loadLibrary`; 519 KB stripped for arm64-v8a in
the 2026-10-23 test build, needing only libc, libm and libdl). The first static 8.4 AU from such a test build, bt2100 and canary,
equalled hdr-analyze's committed `dovi_tool` fixtures. One combined staticlib (`dolby_vision` 3.4 with
`capi`, plus the builder) replacing `libdovi.a` is the later alternative; it moves the Profile 7 path to
3.4.0.

**Shipped in DV2.2 (PR #14).** The crate `native/rpu_builder` (`nuvio_rpu`, pinned to hdr-analyze
`f55c779`, the merge of its PR #68) builds `libnuvio_rpu.so` (558192 bytes) with
`scripts/build_rpu_builder.sh` into the gitignored `app/src/main/jniLibs/arm64-v8a/`;
`scripts/shield_build_install.sh` runs it first (with `--local`, when cargo-ndk is installed). `DoviRpuBuilder.kt` loads it
and reports unavailable without it (armeabi-v7a APKs, JVM tests). CI builds no Rust: the disabled release
workflow verifies with `verify_native_apk.py --allow-missing-rpu-builder`. Codes, pin and tests:
`native/rpu_builder/README.md`.

### 2.8 Playback manifest

The L1 sidecar is not yet a playback protocol. hdr-analyze defines a manifest around the existing L1
payload with:

- the encoded track identity and incremental validation of AUs or chunks as they are read;
- the mapping from presentation index to AU and presentation time, the timebase and the leading-picture
  rule (no `time × fps` arithmetic);
- the analyzer version and settings, crop, composer and metadata policy;
- the coverage and quality class of each range.

An imported `RPU.bin` needs the same manifest. File size plus hashes of the first and last chunks only
identify a candidate; the AU checks during playback confirm it. Tests: variable frame rate, a non-zero
start time, an open-GOP start, a different cut or encode, and a mismatched composer.

**Designed 2026-11-04** as hdr-analyze P15 (`docs/PLAYBACK_MANIFEST.md` there).
- Identity: the size and SHA-256 of the first and last MiB form a `lookup_key`, and the manifest is
  served as `<lookup_key>.dvmanifest.json`.
- Track: the file's only video track, by CodecPrivate digest, dimensions and time base (FFmpeg
  does not expose the TrackNumber).
- AUs in decode order: pts ticks, size, a non-picture flag, and a CRC-32 over each IRAP AU.
- Presentation index: the pts rank, checked by the analyzer against its decoder output.
- Shots in stream frames, plus the `RpuParams` that make the builder's RPUs equal mkvdovi's byte for
  byte.
- Provenance, and coverage with `full` or `approximate`.
- The matcher waits for an IRAP after a seek. Before it, AUs keep the fallback.
- Version 1 refuses laced video, a missing or duplicate pts, and more than one video track.

**Bridged in DV4.6.** `libnuvio_rpu.so` pinned hdr-analyze `eb727a0` (P15.2 is its PR #93; `cacc0af` since
DV4.14, below; `149f3e5` since DV4.20) and exposes the
parser, the source, track and composer checks, the manifest's own RPU builder and `AuMatcher` over JNI,
on the builders' handle table (code 8 for a refusal; the matcher's reject reasons 1 to 6 arrive in its
verdict). `PlaybackManifestSession` owns one playback's handles. Fetching by `lookup_key` is DV4.1 (below).
Calls and codes: `native/rpu_builder/README.md`.

**Extractor inputs (DV4.7).** `TrackRpus.next` gets an `AuInput` per AU: the presentation time, the
raw ticks (Cluster timestamp plus the block's signed relative timestamp, in TimestampScale units, not
rounded to microseconds; every frame of a laced block has the block's), the block's lace count, and a
decode index among the track's AUs since the extractor's last start, seek or resync. The DV4.1 provider
gives the matcher `ticks` as its `pts` and `laced` (lace count above 1); the matcher keeps its own
decode index into the manifest's table, and refuses laced video.

**Shot-list provider (DV4.1).** Opt-in with `debug.nuvio.dv_manifest_url` (an HTTP or `file://` folder) or the saved
manifest folder (DV4.8); with neither, nothing is looked up. When the extractor is created, `ShotListManifests` reads the
file's identity through the playback's own `DataSource` stack (one read from the start for the size and
the head, one range read of the last MiB), hashes the `lookup_key` and fetches
`<lookup_key>.dvmanifest.json` without the stream's headers. Track init waits for it at most
`debug.nuvio.dv_manifest_wait_ms` (3 s by default) on the loading thread. `ShotListDvRpuSource` then
runs the source, track (CodecPrivate digest, dimensions, TimestampScale / 10^9 in lowest terms) and
composer checks and creates the manifest's builder; any failure keeps the static 8.4 provider, which is
also every AU's fallback. Per AU the matcher's `Inject` gives the shot's RPU (rendered once per shot),
`Fallback` the static RPU; a rejection or a native failure gives the static RPU for the rest of the
playback. An AU whose provider differs from the previous AU of the generation is a provider switch
(2.2), so the first injected AU after a seek's leading fallback AUs is refreshed too. Profile 8.1 is
DV4.10 (below). Not checked: that the file has one video track, since the extractor decides each
TrackEntry as it ends; the CodecPrivate digest and the AU checks stand in.

**HDR10 manifests (DV4.10, DV4.13).** The player setting "HDR10 from a manifest", under the
manifest folder's toggle and counted only with it; on by default since DV4.11 (the owner judged 8.1 from a
manifest better than native HDR10 on the C9), per profile, and not synced. A profile that switched it off keeps that.
`debug.nuvio.dv_manifest_hdr10` set to 1 or 0 wins over it, read once per extractor. Off, the 8.1 source is the
HDR10+ provider itself. On, `ShotListDvRpuSource` also serves 8.1:

- An HDR10+ track keeps its own RPUs and is not looked up.
- Any other PQ track runs the source and track checks and `nativeManifestCheckProfile81`, which passes an
  8.1 manifest only (the composer check refuses every 8.1 manifest, and an 8.4 one must never drive a PQ
  track). It converts only when all pass, with the static 8.1 RPU below before the first validated IRAP
  and after a rejection.
- A PQ track without a usable manifest stays native HDR10, not DV3.3's static conversion (agent's
  decision of 2026-11-18; the owner may override it). Its Format waits for the lookup: track init asks
  the provider before the formats are published, so every PQ track without HDR10+ in its hvcC waits up
  to `debug.nuvio.dv_manifest_wait_ms`. A manifest that exists took 458 to 733 ms (DV4.5, DV4.9 logs). A
  missing one answered in 0.10 to 0.17 s from a Mac (three requests, 2026-11-29, the HTTP request alone); on
  the Shield it is not measured.
- A drop is kept per file (`Pending.dropped`). A track that this extractor's provider gave the manifest
  is Dolby Vision already, so when it is prepared again it gets the static RPU alone. Any other track,
  and a new extractor for the same file, stays native.

The static 8.1 RPU (`Static81DvRpuSource`) lives in the fork's Kotlin, where the JVM gate tests it, not
in hdr-analyze's `dovi_rpu_builder` (agent's decision of 2026-11-18). It has `mkvdovi`'s HDR10 params:
CM v4.0, L6 and L9 from the container and the stream's static SEI (2.4). Where the track's facts are
those `mkvdovi` read, it differs from `mkvdovi`'s RPUs only in L1. Its L1 is a heuristic (section 4),
with a MaxCLL or MaxFALL of 0 or 65535 not stated:

- max = `nits_to_pq_code(max(L6 MaxCLL when MaxCLL is stated, else the L6 mastering peak; the stated
  MaxFALL))`, clamped to 2081..4095;
- avg = `nits_to_pq_code(L6 MaxFALL)` when MaxFALL is stated, else the CM v4.0 floor 1229, clamped to
  1229..max - 1;
- min = 0. The clamps are `dovi_tool`'s (dolby_vision 3.4.0 `level1.rs`), applied in Kotlin so the logged
  L1 is the one written. MaxCLL 1000 and MaxFALL 400 give 0/2672/3079; nothing stated gives 0/1229/3079.

`mkvdovi`'s measured HDR10 RPUs use the V29 average floor of 819; the static RPU keeps 1229. The fixture
`app/src/test/resources/dv_manifest/hdr10_81` holds a PQ clip muxed by mkvmerge with its manifest and
`mkvdovi`'s own 8.1 RPUs. `cargo test` runs it through the pinned matcher and builder, and every AU's RPU
equals `mkvdovi`'s. The extractor test replays the library's verdicts on it.

Known limits, each native HDR10 or safe:

- With `debug.nuvio.dv_hdr10plus` 0 the first AU's static SEI is not read (`readsSeiStatic` is HDR10+
  behaviour), so the static RPU has the container's and the hvcC's facts only.
- An HDR10+ track whose payload is only in its first AU is looked up before that AU is read. With a
  manifest it converts through the manifest, and falls back to the static RPU, not to HDR10+.
- A PQ track whose SPS is only in its first AU stays native: the first-AU scan acts on such a track only
  when it is HLG or has HDR10+.
- Tracks before Info give no identity at track init, so no lookup.
- A wrong-low MaxCLL gives a low L1 maximum, seen only before the first IRAP and after a rejection.

**The look (DV4.14).** Since hdr-analyze `cacc0af` an HDR10 manifest can carry the look of `mkvdovi --look`
(`auto` by default): an optional `look` object with each shot's L3 offsets, L8 trims and L2 trims, as columns
with one entry per shot (hdr-analyze `docs/PLAYBACK_MANIFEST.md`, "Look"). Only manifests made from then on
carry one; existing manifests are not made again (owner, 2026-12-08). The library's pin moved from `eb727a0`
to `cacc0af`, and the RPUs of static 8.4, 8.1, HDR10+, both manifest builders and the CM v4.0 upgrade
stayed the same byte for byte.

- The manifest's builder keeps the parsed manifest. `nativeRenderManifestShot` writes a shot by the
  matcher's shot index, with its L1 and that shot's trims; `ShotListTrackRpus` passes the verdict's index
  through `PlaybackManifestSession.renderShot`.
- A manifest without a look has no trims, and the call writes exactly what `nativeRenderShot` writes. Older
  manifests and every HLG manifest so keep L1 only.
- `adb shell setprop debug.nuvio.dv_manifest_look off` (also 0, false or no) writes L1 only from every
  manifest through `nativeRenderShot`, for an A/B on the TV. It is read once per extractor (`DvManifestLook`);
  any other value, or none, writes the look.
- The log line of an accepted manifest names the look (`nativeManifestLookName`): `look auto selected`,
  `look auto not selected, L1 only (debug.nuvio.dv_manifest_look off)`, or `no look, L1 only`. It also has
  `digest` (the first 12 hex characters of the manifest's SHA-256), `profile`, `composer` (`n/a` for 8.1)
  and `look switch on` or `off`. Acceptance does not show that an RPU carried the look (DV4.16).
- The first AU of each output kind is logged once per track, as `first output:` and then `graded`,
  `measured L1`, `look unknown` (the name could not be read) or `fallback (<reason>)`.
- The release line keeps `<n> AUs from the manifest, <n> from the fallback`. It adds the manifest AUs per
  kind and the fallback AUs per reason: `no shot from the matcher`, `refused argument` or `after drop`.
  It repeats the digest, profile, composer and switch state.
- The fixture `app/src/test/resources/dv_manifest/hdr10_81_look` is the `hdr10_81` clip's manifest with
  `--look auto` and `mkvdovi --look auto`'s own RPUs. `cargo test` gives every AU that RPU, and each differs
  from the L1-only one.
- A library from before DV4.14 lacks the call, so the app would drop every manifest at its first injected
  AU, HLG included. `scripts/verify_native_apk.py` requires the export, and `shield_build_install.sh --local`
  checks the library's stamp against HEAD's `native/rpu_builder`.

**Live manifests (DV4.20, DV4.21).** A title plays while its manifest is still made. Off unless
`debug.nuvio.dv_manifest_live` is 1, read once per player; off, nothing below asks, waits or logs. hdr-analyze's
`docs/LIVE_MANIFEST.md` is the format, `native/rpu_builder/README.md` has the calls.

- **Lookup.** The finished manifest comes first. Only a 404 for it leads to `GET <folder>/<lookup_key>/live`, in the same
  fetch and within the same wait at track init. The header alone passes the source, track, composer and profile checks,
  so an HDR10 track becomes 8.1 before its first chunk. Without a header the viewing goes on as without a manifest, to its end.
  A Dolby Vision track (`DvCmV40Look`) never uses a live manifest.
- **Poller.** `LiveManifestFeed` holds the header and every chunk so far, and asks for more (`?after=<n>`) on a daemon thread
  of its own: every 2 s while a reader stands at the edge or stood there in the last 30 s, else every 15 s, and at once when an
  answer did not hold all. It stops at `complete` and `stopped`, at another `run`, at a chunk that is still missing after
  a second question or that the library refuses, when a track drops the manifest, and with its last reader. A failed
  question is asked again at the same pace. None of these takes a finished shot back.
- **One playback** is one `ShotListManifests`, which `initializePlayer` makes. An extractor made again for the same file (a
  load error, an attached subtitle) gets the chunks so far and the same feed. A later start of the title, or a rebuilt
  player, asks for the finished manifest again.
- **Edge.** When the matcher answers `Pending`, `LiveManifestReader` takes the chunks that are here into the session, on the
  loading thread, and the same AU is asked again. Without a new chunk the thread waits for one, but only with at least 15 s
  buffered: one extractor reads picture and sound, so the wait holds back both. It ends below 15 s, when no chunk will
  come, at the release, and at once when Media3 interrupts the load (a seek, a stop). Then the AU gets the fallback and
  the matcher joins again at the next keyframe in finished shots. Only what is buffered counts, not the saved buffer
  setting: a player that never holds 15 s, by its buffer settings or because the bitrate fills the buffer's memory
  first, never waits.
- **Buffer level.** The player's thread publishes it (`LiveEdgeBuffer`) on its 500 ms tick and at every player event. It counts
  as low before the first picture, while the player buffers, and when it is older than 2 s while playing. The
  loading thread never asks the player.
- **Who sees the wait.** The stall watchdog acts only while the player buffers, and then no wait lasts. The start watchdog
  ends with the first picture, and no wait starts before it. Automatic speed-up would take the draining buffer for a slow
  line, so it hears that the loader rests (`loadsAtLineSpeed`).
- **Log** (`DvShotList`): `live manifest for lookup <key> opened`, then one line at its end (`complete`, `stopped before its end` or
  `given up (<reason>)`), and one for a row of failed questions. The release line adds the AUs `at the live edge` that got the
  fallback, and `live: <n> waits at the edge, <ms> ms in total, longest <ms> ms`.

### 2.9 Measuring on the Shield

Pixels from the playback decoder arrive after the input deadline of their own RPU, so they cannot give
same-frame L1. The live design therefore uses a second decoder. Whether the app can read pixels while
keeping Dolby Vision output is not verified. Two single-decoder modes stay open, because neither needs a
second concurrent decode (G-B):

- **Idle-time pre-analysis** of the next episode or a continue-watching item, while nothing plays. It
  needs the pixel path (G-A) and a thermal run (G-F), and fills the cache.
- **Native first play.** The title plays as native HDR10 while the playback output is analysed for the
  cache. An experiment only; it depends on reading the playback output at all.

The first Vulkan port is smaller than the CUDA pipeline: PQ statistics with workgroup-local histograms
and partial sums, finished by a small CPU or second-dispatch reduction, with no global 64-bit atomics.
Then every-frame cut statistics plus sparse full-resolution peak measurements, sampled more densely
around changes. This saves analysis work, not HEVC reference decoding. HLG composition follows as its own
step, checked against the two-pass desktop path. A tiled compose pass with a halo might avoid the scratch
write and read; it is a hypothesis to measure.

Two rules from AetherEngine's Metal composer apply to the Vulkan import (DV5.11): a GPU completion
callback releases its slot and does nothing that can block, and every other step moves to another
queue (its first asynchronous version deadlocked against the decoder lock); and an imported image keeps
both its view and its source buffer alive until the GPU has finished with it.

**Reference for the import: Kodi Tegra.** `bb-qq/kodi-tegra` at `e09353ad28` (GPL-2.0-or-later, which this
repository's GPL-3.0 can take; keep the notice when code is copied) runs the Shield's `MediaCodec` output
through Vulkan compute. Its README describes 4K HDR10 and HLG on this path; Dolby Vision bypasses it. Read
in the source, not run here. The files are in `xbmc/cores/VideoPlayer/DVDCodecs/Video/`:

- **Reader** (`MediaCodecImageReader.cpp`): `AImageReader_newWithUsage` with `AIMAGE_FORMAT_YUV_420_888` and
  `AHARDWAREBUFFER_USAGE_GPU_SAMPLED_IMAGE`, eight images. It takes images with `acquireNextImageAsync` and
  waits for the acquire fence before use.
- **Import** (`MediaCodecVulkanProcessor.cpp`, `ImportImage`): the driver's own format for the buffer, a
  dedicated allocation and `VK_IMAGE_CREATE_MUTABLE_FORMAT_BIT`. It accepts NV12, P010 and P016 layouts.
- **Raw planes:** one image view per plane, `R10X6_UNORM_PACK16` and `R10X6G10X6_UNORM_2PACK16`, or
  `R16_UNORM` and `R16G16_UNORM` when the driver refuses those, read with `texelFetch`. No YCbCr sampler
  is involved, so the driver converts no colour and the shader sees the planes.
- **Ownership:** a barrier acquires the image from `VK_QUEUE_FAMILY_FOREIGN_EXT`. The `AImage` is deleted only
  after the fence of the frame that read it. Imports are cached per buffer (16 entries), and the other
  frame in flight is drained before an entry is evicted.
- **Late images:** the image can arrive after `releaseOutputBuffer`. The code retries for up to a second and
  matches the image timestamp to the codec's within 2 ms, so a stale frame is never taken for the next.
- **Provisional format:** right after start the Nvidia decoder can report BT.601. The code waits for the
  format-change event before it trusts the colour tags.

Two things not to copy:

- **Range constants.** It expands limited range with 16/255, 255/219 and 255/224, also for 10-bit input.
  By calculation, luma then comes out low, by up to 3.2 of 1023 codes at peak white and 4.3 with the `R16`
  views, which G-A's comparison of code values would fail. The analysis recovers the integer code first
  (`v` × 1023 for the `R10X6` views, `v` × 65535 / 64 for the `R16` views, rounded). Its 10-bit constants
  are 64 and 876 for luma, 512 and 896 for chroma.
- **Chroma siting.** Its unscaled shader takes the chroma as centred horizontally, its 4K cleanup shader as
  left-sited. DV5.8 takes the siting from the stream.

## 3. Budget

Derived, not measured. One 4K frame in P010 is 24.9 MB.

| Resource | 4K24 | 4K60 |
|---|---:|---:|
| Pixels analysed per second, every frame | 199 M | 498 M |
| One full read of every frame | 0.60 GB/s | 1.49 GB/s |
| HLG composed-chroma scratch (two f32 per chroma sample) | 16.6 MB | 16.6 MB |
| HLG scratch, one write and one read | 0.80 GB/s | 1.99 GB/s |
| Frame interval | 41.7 ms | 16.7 ms |

- **Bandwidth.** The frame read is 2 to 6 % of the Tegra X1's 25.6 GB/s LPDDR4 peak (the X1+ figure is
  unconfirmed); HLG adds the scratch traffic, then extra taps, two decodes, the display and the HDR
  composition. A stride of 2 in both directions quarters the statistics samples; the end-to-end
  bandwidth and time, composition included, are measured, not derived.
- **GPU.** Guess: 10 to 20 ms per 4K frame at stride 1 on the Maxwell GPU for PQ. A comment in Kodi
  Tegra's 4K cleanup shader claims under 8 ms on a Shield for a full read, a small filter and a 4K write
  (its author's figure, not checked), so the guess is probably on the high side. DV1.2 times one full read;
  the kernel runtime is measured on the device after DV5.3.
- **Memory.** One budget covers the compressed playback and back buffer, the tee queue, the analysis
  decoder's surfaces, imported images held until the GPU finishes, the scratch buffers and driver
  allocations. Guess for the decoder side: 150 to 400 MB. Ten seconds of compressed video at 80 Mb/s is
  about 100 MB before overhead. Analysis is turned off when its reservation would cut the playback
  reserve; the time to reach the lead after start and after a seek is measured.
- **Decode.** Two full-rate 4K24 streams need 48 decoded frames per second, and the analysis decoder must
  run faster than playback to catch up. Two 4K60 streams are outside the validated envelope: they stay
  off until G-B measures them. The enable decision is a pure, unit-tested pixel-rate check (width ×
  height × frame rate of both decodes against a ceiling that G-B sets), as AetherEngine gates its
  dual-layer route at 311 Mpx/s. An unknown frame rate or size refuses the second decode until it is
  measured; budgeting it as 24 fps, as AetherEngine does, would admit a 60 fps stream.
- **Thermal.** Unknown. Under pressure the analysis lowers its rate first, then stops; playback keeps
  the committed or fallback RPUs. The signal can be the GPU time per frame from Vulkan timestamp queries,
  smoothed, with a hold time before the rate goes up again; Kodi Tegra steps its shaders down this way.
- **Measured headroom (2026-10-26).** One 4K DV playback with the DTS-HD MA transcode used 19 % of the
  four cores. The video was on a hardware overlay, at 49 °C with the fan off. Memory had no room:
  SwapFree 31 MB, NvMap 785 MB used and 0 free. The seek-thumbnail worker's memory gate refused 4K work
  twice in 5 min. A live analysis decoder would hit the same gate. See the 2026-10-26 entry in
  `docs/ROADMAP_LOG.md`.

## 4. Risks and rejected ideas

- Static HDR10 → 8.1 may look worse than the TV's own HDR10 processing. It stays opt-in until G-E.
- A per-frame L1 without shot holding risks visible pumping. Not used.
- Static L1 values are heuristics, not measurements: the 8.4 maximum of 3079 is the source-range ceiling,
  and MaxFALL is the brightest frame average of the title, not a shot average. Dark HLG material and
  missing, zero or implausible MaxCLL/MaxFALL are part of the quality gate.
- Peaks measured through GLES external sampling: unknown colour conversion, possibly 8 bits. Allowed
  for cut detection only.
- A full-rate second 4K60 decode. Off unless G-B shows headroom.
- An approximate measurement does not become exact by being cached. The cache stores finished ranges
  with their provenance and quality class and reuses them at that class.
- Shot lists shared with other users: a wrong match spoils a film, and the key reveals what a user plays.
  Own devices only.
- An untagged HLG stream signalled as 8.1 would get HDR10 colour info. The HLG contract (DV2.4, done in
  PR #13) comes before any HLG tier.
- Dolby Vision is a Dolby trademark; this is an unofficial conversion with no certification claim, as in
  hdr-analyze's `docs/PROVENANCE.md`.

## 5. Profile 7 input

Added on 2026-10-19 after reading AetherEngine's FEL design
(github.com/superuser404notfound/AetherEngine, `docs/dolby-vision-fel.md`) against this fork's code and
hdr-analyze `docs/FEL_PLAN.md`. The steps are DV7 in Appendix A.

### 5.1 What the fork does today

Checked in code on 2026-10-19.

- **Conversion per AU.** libdovi 3.3.2 rewrites each RPU: in-band Matroska at
  `DolbyVisionMatroskaTransformer.kt:453`, BlockAdditional through `convertRpuNal` (`:150`, `:399-414`),
  MP4 in `dovi_bridge.cpp:746-780` and TS in `dovi_bridge.cpp:862-900`. Enhancement-layer NAL units are
  dropped. Active Auto conversion uses mode 2 on Nvidia and on devices whose decoder capabilities select
  it, subject to the `dv7_manual` switch (`DolbyVisionBaseLayerPolicy.kt:56-66`, `:150-157`;
  `DolbyVisionExtractorsFactory.kt:308-324`); other devices keep Auto's mode 1.
- **What the modes keep.** For FEL, mode 2 sets the mapping to the identity and drops the residual; the
  display-management levels stay. Mode 1 (`ToMel`) keeps the authored mapping and produces a
  MEL-compatible RPU that keeps Profile 7 syntax; the fork carries it under its Profile 8 signalling
  (`DolbyVisionExtractorsFactory.kt:724-728`). That is a compatibility path, not a Profile 8.1 RPU with
  the mapping kept (`To81MappingPreserved`, which the 3.3.2 C API cannot reach,
  `DolbyVisionExtractorsFactory.kt:313-315`), and not FEL_PLAN candidate (b).
- **Fallback.** The per-RPU fallback from mode 2 to mode 1 exists only in `convertRpuNal`, the
  BlockAdditional path (`:405-411`). In-band Matroska (`:453`), MP4 (`dovi_bridge.cpp:757`) and TS
  (`:878`) use one mode. `docs/shield-todo.md:49` describes the fallback as general. Separately, when the
  decoder fails under mode 2 the whole playback retries once in mode 1
  (`PlayerRuntimeControllerInitialization.kt:2382-2402`, `retryCurrentStreamWithDolbyVisionFallback` in
  `PlayerRuntimeControllerObservers.kt:908`; mode 1 forced on the retry at
  `PlayerRuntimeControllerInitialization.kt:1261`).
- **Failure.** A failed RPU is dropped and the AU goes on without one (`DolbyVisionMatroskaTransformer.kt:461-466`,
  `dovi_bridge.cpp:773-780`, `:894-900`). Matroska abandons conversion after 60 consecutive failures
  (`:168-187`, `:607`); MP4 and TS keep trying and only count the drops (`dovi_bridge.cpp:102-113`). What
  the Shield's Dolby Vision decoder does with an AU without an RPU inside a Dolby Vision stream is not
  measured. The bundled C API cannot change a scene-refresh flag: apart from conversion it can only
  remove the mapping and set the L5 offsets (`DV7/libdovi/android-arm64/include/libdovi/rpu_parser.h`).
- **libdovi can end the process.** The `dolby_vision` 3.3.2 crate, libdovi's Rust core, calls
  `unimplemented!` on a polynomial piece with `poly_order_minus1 == 0` and `linear_interp_flag` set, in
  the parser (`src/rpu/rpu_data_mapping.rs:414`) and the writer (`:229`). Its cargo-c build sets
  `-Cpanic=abort` (`Cargo.toml:35`) and the C API has no `catch_unwind`, so the panic aborts the app.
  Whether the bundled binaries were built with that configuration is not recorded; without
  `catch_unwind` a panic that leaves an `extern "C"` function aborts anyway on Rust 1.81 and later. The
  `catch (...)` in `dovi_bridge.cpp:682` and `runCatching` in `DoviBridge.kt` cannot stop an abort.
  AetherEngine also reports a writer crash on a curve that mixes polynomial and MMR pieces, and that
  libdovi parses before it checks the CRC. The bridge checks no CRC. hdr-analyze found no such RPU on
  its eight FEL test cuts; a corrupt stream can still produce one.

### 5.2 Why the Shield cannot play the FEL residual

- AetherEngine composes the base layer, the enhancement layer and the RPU on the GPU of Apple devices
  and hands the frames to the display layer with a per-frame Profile 8.1 RPU attached, which tvOS
  applies as Dolby Vision display management. Android has no such route: a surface takes only static
  HDR metadata (`ASurfaceTransaction_setHdrMetadata_smpte2086`, `_cta861_3` in the NDK
  `surface_control.h`), and no dataspace or app API carries a Dolby Vision RPU. The gralloc
  `SMPTE2094_10` metadata type is a HAL field that no app API writes. Dolby Vision output comes only from
  a Dolby Vision bitstream into `OMX.Nvidia.DOVI.decode`.
- That decoder uses the base layer and the RPU and ignores the residual (`docs/shield-todo.md:10`;
  NVIDIA and AVS forum reports, no official NVIDIA statement found).
- Composing and re-encoding breaks the rule of A.1. The X1 encoder is specified at 4K30 HEVC, and
  10-bit encoding is not confirmed.
- Real FEL playback in this fork is the Amlogic route (`core/player/amlfel/`, on the AM9 FEL kernel).

### 5.3 What carries over from AetherEngine

| Lesson | Where |
|---|---|
| Check the RPU CRC and pre-scan for the known abort paths before libdovi; targeted tests and a CRC-repairing mutation run | DV7.1 |
| A missing or failed RPU borrows the previous one for at most 3 frames, then the base layer goes on alone; `use_prev_vdr_rpu_flag` is resolved in decode order at demux. Here the borrowed RPU must have its scene-refresh flag cleared, which needs a writer the bundled C API lacks | DV7.2, DV7.3 |
| One log line per load says whether the route was taken, with the first reason in a fixed order | DV7.5 |
| A pulse clip (pixels constant, only the RPU changes) shows that the TV uses the metadata, not only the Dolby Vision mode | G-C, DV7.6, DV7.7 |
| Change the generation inside the critical section that stops the old work | section 2.3, DV5.1 |
| A pure pixel-rate gate for a second decode (an unknown frame rate refuses here) | section 3, DV5.4 |
| Completion callbacks never block; imported images and their buffers live until the GPU finishes | section 2.9, DV5.11 |
| An absent curve is the identity | section 2.6, DV5.8 |

### 5.4 FEL quality through the RPU alone

hdr-analyze's FEL candidates (`docs/FEL_PLAN.md` section 5) all keep the base layer and change only the
RPU, so this injector can carry them with no pixels on the Shield:

- (a) mapping set to the identity, residual dropped: mode 2, what the Shield plays today.
- (b) authored mapping kept in a Profile 8.1 RPU, residual dropped. The fork's mode 1 keeps the
  mapping too, but in a Profile 7 MEL-compatible RPU (5.1), so a mode 1 against mode 2 comparison is a
  first look, not a test of (b). The fork prefers mode 2 because the curves "assume the enhancement
  layer this pipeline strips" (`DolbyVisionExtractorsFactory.kt:313-315`), which is FEL_PLAN's open
  question for (b). hdr-analyze's reference reconstruction decides it.
- (c) a mapping refitted per frame or shot against the reference reconstruction: computed on a PC,
  delivered as complete RPUs in the playback manifest (section 2.8).
- (d) residual statistics per title, for the HUD.

Order: the device question first (does the Shield-to-TV chain apply a Profile 8.1 mapping at all; the
8.4 canary shows that it applies an 8.4 composer, not that it reads the 8.1 mapping), then hdr-analyze's
FEL_PLAN gates: (b) needs gates 1 to 4, (c) gates 1 to 5, and a default change gate 6. A refitted
mapping can change the serialized RPU size (variable-length coefficients, emulation prevention), so
extractor injection from a manifest must accept a different RPU length per AU; it does not meet the
capacity limit of section 2.4.
