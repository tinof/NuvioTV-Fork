# dcaxll: provenance

`dcaxll_enc.c` and `dcaxll_enc.h` are verbatim copies of the dcaxll library, a DCA core + ExSS + XLL
access-unit writer (ETSI TS 102 114) whose output is compatible with DTS-HD Master Audio decoders.
They come from the owner's own repository `dts-hdma` (`~/Documents/GitHub/dts-hdma`, `src/`).

| | |
|---|---|
| Author | tinof (the NuvioTV fork owner), written with Claude |
| Licence | LGPL-2.1-or-later (SPDX header in both files; full text in `COPYING` of that repository) |
| Commit | `7516511e688b44850c3d72fdf5a0a1aa590759ba` ("Adaptive LPC prediction with part A coding and a segment search") |
| `dcaxll_enc.c` SHA-256 | `ca30452daae1a63758954660b55308380dabf76540df616296554f45a43357ad` |
| `dcaxll_enc.h` SHA-256 | `72dbc3626228a9ab63c6fbcca6cdde78cb1e5a1f83854265da9426f3331659eb` |
| Copied | 2026-12-08 (first copy 2026-10-22, from `f8df9b3`) |

**Rename:** until 2026-10-22 the library was called dtshdma (`dtshdma_enc.{c,h}`, prefix `dtshdma_`,
macros `DTSHDMA_`, folder `jni/dtshdma/`, copied from commit `991777a`). dts-hdma commit `c4866a4`
renamed it to dcaxll, so the library's name is not a trademark. The code did not change: the only
differences from the `991777a` copy are the names and the licence header (`537a0ed`).

The library is portable C17, uses only libc, allocates once at create time and contains no code
derived from Swift_DTSHDMAX or any other encoder (see its README, "Provenance"). The field-level
contract is `docs/WRITER_SPEC.md` in that repository.

**Update of 2026-12-08:** `7516511` adds adaptive (LPC) predictors (`max_adapt_order`) and a
per-unit segment search (`seg_search`), both off by default until the HT-A9 has played them.
`dtshd_stage.c` keeps the defaults, so the output is unchanged: the host test's 21 AAC streams are
byte-identical to those of the `f8df9b3` copy. The header bounds grew with the new options:
`DCAXLL_MAX_UNIT_BYTES_24(2, 2012)` is 5447 bytes (was 5369), still inside the 8172-byte payload
of a 2-channel DTS-HD burst.

**Rule:** never edit the copies here. Fix the library in `dts-hdma` first (with its unit tests and
`tests/run.sh`), commit there, copy both files again, and update the commit and the hashes above.

**Licence:** the library is LGPL-2.1-or-later. This module is distributed under GPL-3.0-only
(`../../../../NOTICE.md`); LGPL-2.1-or-later code may be combined with it and distributed under
GPL-3.0 (LGPL-2.1 section 3). The copies keep their own LGPL headers.

`dtshd_stage.c` and `dtshd_stage.h` in this folder are not copies: they are this module's glue
between the JNI and the library (quantizing, lookahead and pairing), GPL-3.0-only like the rest of
the module.
