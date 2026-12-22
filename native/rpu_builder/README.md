# nuvio_rpu

`libnuvio_rpu.so`: hdr-analyze's `dovi_rpu_builder` behind JNI, for the on-device Dolby Vision
conversion (ROADMAP Appendix A, step DV2.2; design in `docs/dv-conversion/DESIGN.md`). It writes
complete Profile 8.1 and 8.4 RPU NALs, byte-identical to `dovi_tool generate` 2.3.4: static 8.4
(composer preset, bt2100 or the canary), 8.1 from given params, shot L1 → both scene-refresh
variants of an RPU, HDR10+ payload → L1, and (DV3.1) HDR10+ payload → L1 plus its scene key and
mastering display → the 8.1 source range. Since DV4.6 it also carries hdr-analyze's playback manifest
(`dovi_rpu_builder::manifest`): parse, the source, track and composer checks, the manifest's own builder,
and the AU matcher. Since DV4.20 it also reads a manifest that arrives in chunks while the title is still
being analysed. The Kotlin side is `app/src/main/java/com/nuvio/tv/core/player/DoviRpuBuilder.kt`, and
`PlaybackManifestSession.kt` owns one playback's manifest handles.

- `src/api.rs`: the logic with no JNI types: argument decoding, the handle table, the codes.
- `src/manifest.rs`: the playback manifest calls, with no JNI types, and the test manifest.
- `src/live.rs`: a live manifest's header and chunks, with no JNI types. `src/live_tests.rs` compares it with
  the finished manifest of the same title.
- `src/cm_upgrade.rs`: the CM v4.0 extension for a CM v2.9 RPU the stream delivered, with no JNI types.
- `src/ffi.rs`: the `Java_com_nuvio_tv_core_player_DoviRpuBuilder_native*` exports, each inside
  `catch_unwind`.
- `src/fixture_tests.rs`, `tests-fixtures/`: the wrapper against hdr-analyze's committed
  `dovi_tool` output.
- `src/jvm_tests.rs` (feature `jvm-tests`): the `Java_*` exports called through a real JVM.

## Why a separate library

The vendored `DV7/libdovi/*/lib/libdovi.a` is a Rust staticlib with its own copy of std. A second Rust
staticlib in `libdovi_bridge.so` fails to link under fat LTO on the duplicate unmangled
`rust_eh_personality`, and links without LTO only while both archives come from the same rustc
(`DESIGN.md` 2.7). As its own `cdylib` the builder needs only `libc`, `libm` and `libdl`, exports only
the 25 `Java_*` functions, and is loaded by its own `System.loadLibrary("nuvio_rpu")`. Without it
(armeabi-v7a, a build without cargo-ndk) `DoviRpuBuilder.isAvailable()` is false and playback stays
native.

## The pin

`Cargo.toml` pins `dovi_rpu_builder` to hdr-analyze commit
`149f3e52324655ea609d7860a4539818163ce988` (main), and `Cargo.lock` records it. To move it:

1. Change both `rev`s in `Cargo.toml` (`dovi_rpu_builder`, and the dev-dependency `dovi84_composer`) and
   the seven-character commit in `VERSION` (`src/api.rs`); the test `the_version_names_the_pinned_commit`
   fails while they differ.
2. `cargo update -p dovi_rpu_builder` and commit the new `Cargo.lock`.
3. Copy the same fixture files from the new commit's `dovi_rpu_builder/tests/fixtures`, rewrite
   `tests-fixtures/SHA256SUMS` and the commit in `tests-fixtures/README.md`.
4. `cargo test`, then `scripts/build_rpu_builder.sh`.

`rust-toolchain.toml` pins rustc 1.93.0 (the compiler of the vendored `libdovi.a`) with the
`aarch64-linux-android` target; rustup installs both on the first `cargo` call here.

## Build and test

```sh
cd native/rpu_builder && cargo test        # host tests, fixtures included
scripts/build_rpu_builder.sh               # arm64-v8a .so into app/src/main/jniLibs (gitignored)
scripts/shield_build_install.sh --local    # runs build_rpu_builder.sh first when cargo-ndk is installed
python3 scripts/verify_native_apk.py app/build/outputs/apk/full/debug/app-full-arm64-v8a-debug.apk --abi arm64-v8a
```

Without cargo-ndk, `shield_build_install.sh --local` packages the library already in `jniLibs`, and stops unless
`libnuvio_rpu.so.stamp` beside it names HEAD's `native/rpu_builder` tree. With no library it stops too.
`NUVIO_ALLOW_NATIVE_MISMATCH=1` keeps a build that fails only on the stamp, so use it only for a library
you know is current.

Plain `cargo test` needs no JDK and does not touch `src/ffi.rs`'s JNI code. The JNI layer has its
own host tests, behind the test-only feature `jvm-tests` (it turns on jni's `invocation`; never use
it for the Android build):

```sh
cd native/rpu_builder
JAVA_HOME="$(/usr/libexec/java_home -v 17)" cargo test --features jvm-tests
```

They start one JVM with `-Xcheck:jni` in the test process and call every `Java_*` export with a real
`JNIEnv` and Java arrays: static 8.4 (bt2100, canary) and an 8.1 case equal the fixtures through
JNI, `nativeHdr10PlusL1` fills its out array, `nativeHdr10PlusFrame` gives one key per HDR10+ scene and
`nativeSourceRange81` the fixtures' 7..3079, wrong-length and null arrays are code 20, a released
handle is code 21, `nativeUpgradeCmV40` and `nativeUpgradeCmV40Look` return what `cm_upgrade.rs` returns
for a NAL inside a larger array, the manifest exports parse, check, match and reset the test manifest with AU bytes
inside a larger array, `nativeRenderManifestShot` writes each shot's trims (and without a look what
`nativeRenderShot` writes), a live manifest takes its chunks and then answers as the finished one, and no
call leaves a Java exception pending. jni finds `libjvm` through
`JAVA_HOME` (without it, macOS's default `/usr/libexec/java_home`, or the `java` on `PATH` on Linux)
and loads `$JAVA_HOME/lib/server/libjvm.dylib` by its full path, so macOS needs no
`DYLD_LIBRARY_PATH`. `cargo clippy --all-targets --features jvm-tests` checks the test code.

The build needs cargo-ndk (`cargo install cargo-ndk --locked`) and the NDK that `app/build.gradle.kts`
names (`ndkVersion`). It links with `-z max-page-size=16384` (`.cargo/config.toml`), and the script
refuses a result whose LOAD segments are not 16 KB aligned. The release profile keeps
`panic = "unwind"` (needed by `catch_unwind`), fat LTO, one codegen unit and strips symbols. This repo's CI builds
no Rust; the library is built on the Mac (`--local`) or in the cloud build (Modal, or the private build repo; `scripts/cloud-build/`).

## Codes

Every call returns one of these (Kotlin: `DoviRpuBuilder.Code`). A code is never renumbered.

| Code | Kotlin | Meaning |
|---|---|---|
| 0 | `OK` | ok |
| 1 | `INVALID_COMPOSER` | the composer cannot be written |
| 2 | `BLOCK_LEVEL` | a metadata block does not belong to the RPU's CM version |
| 3 | `OUT_OF_RANGE` | a value the RPU cannot carry (L6 above 10 000 nits, L5 above 8191, a source range above 4095 or inverted) |
| 4 | `NOT_HDR10_PLUS` | the T.35 payload is not HDR10+; skip the SEI |
| 5 | `HDR10_PLUS_PARSE` | a broken or multi-window HDR10+ payload |
| 6 | `HDR10_PLUS_NO_PEAK` | the payload has no value for the selected peak source |
| 7 | `RPU` | the `dolby_vision` crate failed after the checks passed (internal) |
| 8 | `MANIFEST` | the playback manifest, or a live manifest's header or chunk, does not parse, or its source, track, composer or profile differs |
| 9 | `LIVE_CHUNK_HELD` | the live manifest already holds a chunk with this index; the two are not compared |
| 10 | `LIVE_CHUNK_GAP` | a live chunk after a missing one |
| 20 | `BAD_ARGUMENT` | a null or wrong-length array, an unknown enum value, a value that does not fit its field (negative, or above 65535 for a 16-bit field), a shot the manifest does not have, or not yet |
| 21 | `UNKNOWN_HANDLE` | a handle never created or already released, or of another kind (`nativeRenderManifestShot` takes a manifest's builder only, `nativeUpgradeCmV40Look` a manifest only, `nativeLiveManifestAppend` a live one only, `nativeMatcherCreate` a finished one only) |
| 22 | `JNI_FAILURE` | a Java array could not be allocated or accessed (the pending exception is cleared) |
| 23 | `RPU_REWRITE` | an RPU the stream delivered does not parse, or cannot be written again (`nativeUpgradeCmV40`, `nativeUpgradeCmV40Look`) |
| 99 | `PANIC` | a panic, caught at the JNI boundary |
| - | `UNAVAILABLE` | Kotlin only: the library is not loaded, or the call threw |
| - | `UNKNOWN` | Kotlin only: a number the library should not return |

1 to 10 are `dovi_rpu_builder::Error::code`. `nativeCreate*`, `nativeManifestParse`, `nativeLiveManifestOpen`,
`nativeManifestCreateBuilder` and `nativeMatcherCreate` return a handle > 0 or the negated code;
`nativeRenderShot` and `nativeRenderManifestShot` return null and set `codeOut[0]`. `nativeUpgradeCmV40`
returns the new NAL, or null with `codeOut[0]` 0 when the RPU stays as it is, or null with the code;
`nativeUpgradeCmV40Look` does the same with `out[0]` and sets `out[1]` to its flags;
`nativeManifestLookName` returns the name, or null with `codeOut[0]` 0 for no look, or null with the code.

`nativeHdr10PlusFrame` (DV3.1) fills `[min, avg, max, k0, k1, k2, k3]`: the L1 of `nativeHdr10PlusL1` and
two 64-bit hashes of the payload's `SceneKey`, the fields `dovi_tool`'s scene rule compares. The app
compares keys between AUs in presentation order (`docs/dv-conversion/DESIGN.md` 2.4), which
`Hdr10PlusHold`, fed in one order, cannot do. A digest is stable within one library build only.
`fixture_tests.rs` shows that L1 from every AU's own payload, with the scene refresh where the key
changes, writes the 16 HDR10+ fixtures byte for byte. `nativeSourceRange81` fills `[min, max]` from
`source_range_81`, or `[-1, -1]` when the mastering display is not plausible. `nativeCreate` takes
L9's source primaries last (0 P3-D65, 1 BT.709, 2 BT.2020; read under CM v4.0, which otherwise keeps
`CmMetadata::mkvdovi_default`), as `mkvdovi` detects them for the title.

## CM v2.9 to CM v4.0

`nativeUpgradeCmV40(nal, offset, length, sourcePrimaries, l8FromL2, codeOut)` takes one RPU NAL (its
`0x7C01` header first, escaped as the stream carries it) and returns it with the CM v4.0 extension: L254,
a neutral L3, L9, L11 "cinema" (the crate's `CmV40DmData::default_safe`) and optionally an L8. Every CM
v2.9 block, the mapping and the profile stay as read, and the CRC is computed again. An RPU that already
carries CM v4.0, or has no display management data, stays as it is.

- `sourcePrimaries`: L9's index (0 P3-D65, 1 BT.709, 2 BT.2020), or -1 for the safe default, P3-D65.
- `l8FromL2`: bit 1 copies the chroma weight and saturation gain of the L2 block for 100 nits
  (`target_max_pq` 2081) into an L8 for the same target, bit 2 its slope, offset and power. A display in
  CM v4.0 mode reads L8 and ignores L2. No L8 is written when the RPU has no 100-nit L2 or the copied
  trims are all neutral.

A CM v2.9 stream holds nothing to fill L3 (the colorist's offsets to L1) from. On the one title compared
with its own CM v4.0 release (2026-12-06, 1103 frames, 4 shots), the saturation pair was equal in L2 and
L8 in every shot and slope, offset and power were not, so the app copies only the first by default.
The Kotlin side is `DvCmV40Upgrade.kt`; it covers Matroska only.

### With a manifest's look (DV8.5)

`nativeUpgradeCmV40Look(nal, offset, length, sourcePrimaries, l8FromL2, manifest, shot, out)` is
`nativeUpgradeCmV40` plus the look of shot `shot` of a parsed playback manifest (the manifest handle,
not its builder), the shot index of the matcher's verdict. The manifest is the ordinary `--look`
manifest of the title's HDR10 base layer. The owner's rule (2026-12-09, `docs/dv-conversion/CM29_LOOK_PLAN.md`):

- L1 stays as the stream delivered it. L3 adds only the look's mid-tone lift to its average; minimum
  and maximum stay neutral. The target is derived from version 1 as it is: the generator's written
  average of the shot's measured L1 (`L1::clamped`) plus the look's L3 average, which is mkvdovi's
  average target. The lift is the target minus the measured mean `shots.avg`, or the target minus the
  RPU's own L1 average when that is less, within 0..2047 (DV8.9). A CM v2.9 stream stores a dark shot's
  average as 819, the format's floor, and the full lift on top of it would overshoot the target. A
  look without L3, or an RPU without L1, keeps L3 neutral.
- The 100-nit L8 is the `l8FromL2` copy (or a neutral L8) plus the look's six deltas from 2048 at
  target display 1, each clamped to 0..4095; an all-neutral result is not written. The look's other
  L8 targets go in as it carries them.
- A stream L2 whose target the look also trims gets the look's saturation delta. No L2 is added, and
  the L8 copy reads the L2 as delivered.

`out` is an `int[2]`: the code, and the flags. Flag 1 means the RPU's L1 average plus the lift passes
its L1 maximum. A manifest without a look writes `nativeUpgradeCmV40`'s
bytes. A negative shot, one past the manifest's last, or an unknown choice is code 20; a handle that is
not a manifest is code 21.

The player calls it from `DvCmV40Upgrade.kt` for each in-band RPU whose AU `DvCmV40Look.kt` matched to a
manifest shot; every other RPU takes `nativeUpgradeCmV40`.

## Playback manifest (DV4.6)

hdr-analyze `docs/PLAYBACK_MANIFEST.md` is the contract; the crate's parser and `AuMatcher` do the work.

- `nativeManifestParse(byte[] json)`: UTF-8 JSON of at most 64 MiB (longer is code 20, unread). Anything
  the strict parser refuses, invalid UTF-8 included, is code 8.
- `nativeManifestCheckSource(manifest, size, head, tail, lookupKey)`: the candidate step. The digests are
  32 raw SHA-256 bytes (other lengths are code 20) and become the lowercase hex the crate compares. The
  crate computes no SHA-256, so the wrapper also compares `lookupKey` with the manifest's `lookup_key`.
- `nativeManifestCheckTrack(manifest, codecPrivateSha256, width, height, num, den)` and
  `nativeManifestCheckComposer(manifest, composer)`: the track step, and the 8.4 composer the player
  writes (an 8.1 manifest fails it). The time base is seconds per tick, for Matroska
  `(TimestampScale, 1000000000)`; the wrapper reduces a positive fraction to lowest terms, the form
  FFmpeg's stream time base and so the manifest have.
- `nativeManifestCheckProfile81(manifest)` (DV4.10): the composer check's counterpart for a PQ track,
  0 for an 8.1 manifest and 8 for an 8.4 one.
- `nativeManifestCreateBuilder(manifest)`: a builder handle for the manifest's `rpu`. It keeps the
  parsed manifest, so the manifest's memory lives until both handles are released.
- `nativeRenderManifestShot(builder, shot, min, avg, max, codeOut)` (DV4.14): the shot index of the
  matcher's verdict and its L1, written with the trims the manifest's `look` gives that shot (L3, L8,
  L2; `PlaybackManifest::shot_trims`) in both scene-refresh variants. A manifest without a look has no
  trims, so the bytes equal `nativeRenderShot`'s, which still writes L1 only with the same builder (the
  player's `debug.nuvio.dv_manifest_look off`). A negative shot, or one past the manifest's last, is
  code 20; a plain builder from `nativeCreate*` is code 21.
- `nativeManifestLookName(manifest, codeOut)` (DV4.14): the look's name (`auto`, `l3`, `file:<sha12>`)
  for the player's log, or null with `codeOut[0]` 0 when the manifest has no look.
- `nativeMatcherCreate(manifest)`, `nativeMatcherNext(matcher, pts, data, offset, length, laced, long[9])`,
  `nativeMatcherReset(matcher)`. A matcher keeps its own AU table and outlives its manifest. `nativeMatcherNext`
  checks its arguments before the matcher sees the AU, so a code 20 leaves the matcher as it was. It
  copies the AU's bytes once per call. The out array holds `[kind, min, avg, max, sceneRefresh, shot,
  class, reason, decodeIndex]`: kind 0 inject, 1 fallback, 2 rejected, 3 pending (a live manifest only);
  class 0 full, 1 approximate;
  reason 1 unknown pts, 2 size, 3 CRC, 4 order, 5 laced, 6 past the end; decodeIndex -1 when there is none.
  A rejection is a verdict, not a code, and it stays for the rest of the playback.

`src/manifest.rs` tests every call on a manifest built in code after hdr-analyze's own test table (8.4
bt2100, B-pictures, a non-picture AU, two IRAPs), and `src/jvm_tests.rs` repeats them through JNI. The
manifest's builder writes the same bytes as `static_84_params(bt2100)`. Its 8.1 copy with a look gives
each of its two shots other trims, so a shot written with another shot's trims shows.
`src/manifest_fixture_tests.rs` replays the HDR10 fixtures (`app/src/test/resources/dv_manifest/`):
every AU of `hdr10_81` gets `mkvdovi`'s RPU through both render calls, and every AU of `hdr10_81_look`
gets `mkvdovi --look auto`'s. The same file builds 8.4 manifests for both HLG composers (DV4.15), with no
look, an L3 look and an L8 look with its 100-nit L2, and compares every AU's decoded blocks and scene refresh
with values written by hand. The pinned reader takes a look on 8.4 as it does on 8.1. Every shot must carry the
same blocks, so a shot without a grade (black) needs neutral values; a gap is refused with code 8.

## Live manifest (DV4.20)

hdr-analyze `docs/LIVE_MANIFEST.md` is the contract: one header, then numbered chunks of AU rows and final
shots. The finished manifest of the same title gives the same verdict and the same RPUs for every AU, apart
from the MaxCLL and MaxFALL in L6 when the header lists them as `provisional`.

- `nativeLiveManifestOpen(byte[] header)`: a handle that is the manifest and its matcher in one, since in
  the crate the matcher owns a live manifest. Every manifest call above takes this handle, and so do
  `nativeMatcherNext` and `nativeMatcherReset`. `nativeMatcherCreate` refuses it (code 21). The checks, the
  look's name and the builder need no chunk.
- `nativeLiveManifestAppend(live, byte[] chunk, long[3])`: the next chunk, at any point of the playback. On
  code 0 the out array holds `[coveredTo, nextChunk, complete]`: every picture below the presentation index
  `coveredTo` has its shot, `nextChunk` is the index of the chunk to ask for, and `complete` is 1 after the
  last chunk. A refused chunk (8, 9, 10, 20 or 21) changes nothing and leaves the array unwritten.
- Verdict kind 3, pending: no chunk answers for this AU yet. The matcher stays where it was, so the player
  can ask again for the same AU after a chunk. To go on without the answer it writes its own RPU and calls
  `nativeMatcherSkipPending(matcher)` before the next AU; the matcher then waits for an IRAP in finished
  shots, as after a seek. Without that call the next AU can be out of order, which rejects the manifest.
  A complete live manifest and a finished one never answer pending.
- A builder made from a live manifest writes the shots of every chunk so far, also of chunks that came after
  the builder. A shot of a later chunk is code 20, in `nativeRenderManifestShot` and `nativeUpgradeCmV40Look`.
- One call on a live manifest holds its lock: `nativeRenderManifestShot` and `nativeUpgradeCmV40Look` write
  the RPU under it. A chunk is parsed before the lock is taken.

`src/live_tests.rs` cuts finished manifests with the crate's `cut_chunk`: both HDR10 fixtures, the clip in
seven shots, and 8.4 with and without a look. For every set of borders, a read that appends a chunk whenever
it must wait gets version 1's verdict and RPUs for each AU. So does a seek to every AU of the complete
manifest, cut nowhere and cut between all shots.

## Handles

Builders, manifests and matchers live in one table keyed by a counter that starts at 1 and never
reuses a number, so a stale or invented handle, or one of another kind, is code 21, never freed memory
or the wrong object. `nativeRelease` releases any kind. `nativeRenderShot` and `nativeRenderManifestShot`
clone the builder (and the manifest) out of the table and write outside the lock; a builder is `Send + Sync`, so threads may share a handle. A
panic never leaves the table unusable (a poisoned lock is taken over). Every handle must be released
with `nativeRelease`. A matcher is used under its own lock, held for one call only. A live manifest is one
handle; its builder keeps the manifest and the chunks so far after that handle is released.
