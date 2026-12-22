//! `libnuvio_rpu.so`: hdr-analyze's `dovi_rpu_builder` behind JNI, for the Dolby Vision
//! conversion of NuvioTV (ROADMAP DV2.2). Kotlin side: `com.nuvio.tv.core.player.DoviRpuBuilder`.
//!
//! - `api`: the logic with no JNI types (arguments, the handle table, the codes); host-tested.
//! - `manifest`: the playback manifest (DV4.6): parse, the source, track and composer checks,
//!   the manifest's builder and the AU matcher, on the same handle table.
//! - `live`: a manifest that is still being made (DV4.20): its header and its chunks.
//! - `cm_upgrade`: the CM v4.0 extension for a delivered CM v2.9 RPU, with a manifest shot's look
//!   (DV8.5).
//! - `ffi`: the exported `Java_*` functions, each inside `catch_unwind`.
//!
//! A separate `cdylib`, not part of `libdovi_bridge.so`: the vendored `libdovi.a` carries its own
//! copy of Rust's std, and a second Rust staticlib in the same link fails on
//! `rust_eh_personality` (`docs/dv-conversion/DESIGN.md` 2.7).

mod api;
mod cm_upgrade;
mod ffi;
mod live;
mod manifest;

#[cfg(test)]
mod fixture_tests;
#[cfg(all(test, feature = "jvm-tests"))]
mod jvm_tests;
#[cfg(test)]
mod live_tests;
#[cfg(test)]
mod manifest_fixture_tests;
