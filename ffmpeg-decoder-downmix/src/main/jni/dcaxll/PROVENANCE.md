# dcaxll: provenance

`dcaxll_enc.c` and `dcaxll_enc.h` are verbatim copies of the dcaxll library, a DCA core + ExSS + XLL
access-unit writer (ETSI TS 102 114) whose output is compatible with DTS-HD Master Audio decoders.
They come from the owner's own repository `dts-hdma` (`~/Documents/GitHub/dts-hdma`, `src/`).

| | |
|---|---|
| Author | tinof (the NuvioTV fork owner), written with Claude |
| Licence | LGPL-2.1-or-later (SPDX header in both files; full text in `COPYING` of that repository) |
| Commit | `f3cc38a24c4ebb7f68737c98f2212badbc53baec` (the library itself last changed in `d8d4668`, "Write 5.1 (six channels, one channel set) beside mono and stereo") |
| `dcaxll_enc.c` SHA-256 | `7bc3255890456953851155a442e20f86ccb01e7a8585d593eaea2ae8b1e54cad` |
| `dcaxll_enc.h` SHA-256 | `bc430944963946b0b5251ae9095d07b887d6ed43b86ca9b9011c90662fe76352` |
| Copied | 2026-12-12 (first copy 2026-10-22, from `f8df9b3`; second 2026-12-08, from `7516511`) |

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

**Update of 2026-12-12:** `d8d4668` adds 5.1 (six channels in the order L, R, C, LFE, Ls, Rs, one
channel set) beside mono and stereo. Mono and stereo output is unchanged: the host test's 27 streams
are byte-identical to those of the `7516511` copy. A 5.1 unit with a 2012-byte core is at most
`DCAXLL_MAX_UNIT_BYTES_24(6, 2012)` = 11951 bytes, inside the 32748-byte payload of the 8-channel
DTS-HD burst, but not inside the 2-channel one.

**Rule:** never edit the copies here. Fix the library in `dts-hdma` first (with its unit tests and
`tests/run.sh`), commit there, copy both files again, and update the commit and the hashes above.

**Licence:** the library is LGPL-2.1-or-later. This module is distributed under GPL-3.0-only
(`../../../../NOTICE.md`); LGPL-2.1-or-later code may be combined with it and distributed under
GPL-3.0 (LGPL-2.1 section 3). The copies keep their own LGPL headers.

`dtshd_stage.c` and `dtshd_stage.h` in this folder are not copies: they are this module's glue
between the JNI and the library (quantizing, lookahead and pairing), GPL-3.0-only like the rest of
the module.
