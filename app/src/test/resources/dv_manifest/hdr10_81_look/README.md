# HDR10 → 8.1 playback manifest fixture with a look (ROADMAP DV4.14)

The `hdr10_81` clip (`../hdr10_81/`, see its README) with the look of hdr-analyze's `mkvdovi --look auto`:
its playback manifest, which carries the look's per-shot trims, and `mkvdovi`'s own Profile 8.1 RPUs of the
same clip with the same look. The clip, its AUs (`../hdr10_81/hdr10_81.aus.bin`) and its verdicts
(`../hdr10_81/hdr10_81.verdicts.txt`) are `hdr10_81`'s: `gen.sh` reads `../hdr10_81/hdr10_81.mkv` and does
not encode again.

| File | What it is |
|---|---|
| `hdr10_81_look.dvmanifest.json` | `mkvdovi manifest hdr10_81.mkv --look auto --hwaccel none`: `hdr10_81`'s manifest plus a `look` object named `auto` (L3, L8 at target displays 1 and 27, L2 at 100 and 600 nits, for both shots) and the producer of the newer analyzer (sidecar version 9). The shots, AU table, source and track are `hdr10_81`'s. |
| `hdr10_81_look.mkvdovi.RPU.bin` | `dovi_tool extract-rpu` of `mkvdovi hdr10_81.mkv --keep-source --look auto --hwaccel none`'s output: one record per picture, in presentation order |

Tools, 2026-12-08 (macOS arm64): mkvdovi 0.9.0 and its `hdr_analyzer_mvp`, built from hdr-analyze `cacc0af`
(the RPU library's pin), and dovi_tool 2.3.4. Two runs of `gen.sh` gave the same bytes.

Who reads them: `native/rpu_builder/src/manifest_fixture_tests.rs` (`cargo test`). The real parser, matcher
and builder at the pin give every AU of `hdr10_81` an RPU through `nativeRenderManifestShot`'s path, and
each equals `7C 01` plus the `RPU.bin` record at the AU's presentation rank. Every AU's RPU differs from the
L1-only one, and the matcher's verdicts equal `hdr10_81.verdicts.txt`. CI does not run it.
