//! A playback manifest that is still being made (ROADMAP DV4.20), with no JNI types: hdr-analyze's
//! `LiveManifest` (`docs/LIVE_MANIFEST.md` there), which gets its AU rows and shots in chunks.
//!
//! - [`open`] keeps a header under one handle that is both the manifest and its matcher. In the crate
//!   the matcher owns the live manifest, so its table and the chunks cannot drift apart; a second
//!   handle for the matcher would only be a second name.
//! - [`append`] adds the next chunk, at any point of the playback.
//!
//! Every other call is the one of a finished manifest and takes either kind (`manifest.rs`): the
//! source, track, composer and profile checks, the look's name, the builder and a shot's look for
//! the CM v4.0 upgrade, and `next`, `skip_pending` and `reset` of the matcher. Only
//! `manifest::create_matcher` refuses a live handle.

use std::sync::{Arc, Mutex};

use dovi_rpu_builder::manifest::{AuMatcher, LiveChunk, LiveHeader, LiveManifest};

use crate::api::{Entry, Handles, Result};
use crate::manifest::{check_length, count, lock, utf8};

/// The length of [`append`]'s answer:
///
/// | Index | Value |
/// |---|---|
/// | 0 | the new `covered_to`: every picture below this presentation index has its shot |
/// | 1 | the index of the chunk that comes next |
/// | 2 | 1 when this was the last chunk, else 0 |
pub const APPENDED_LEN: usize = 3;

/// `nativeLiveManifestOpen`: the header's UTF-8 JSON under a new handle, without a chunk. Its matcher
/// waits for its first IRAP.
pub fn open(handles: &Handles, header: &[u8]) -> Result<i64> {
    check_length(header)?;
    let live = LiveManifest::new(LiveHeader::parse(utf8(header)?)?)?;
    let matcher = AuMatcher::from_live(live);
    Ok(handles.insert(Entry::Live(Arc::new(Mutex::new(matcher)))))
}

/// `nativeLiveManifestAppend`: the next chunk's UTF-8 JSON. A refusal leaves the manifest and its
/// matcher as they were: code 9 for a chunk that is already held, 10 for one after a missing one, 8
/// for everything else that is wrong with it, a chunk of another file included. A rejection by the
/// matcher stays, and the chunk is still taken.
pub fn append(handles: &Handles, handle: i64, chunk: &[u8]) -> Result<[i64; APPENDED_LEN]> {
    check_length(chunk)?;
    let live = handles.get(handle, |entry| match entry {
        Entry::Live(live) => Some(Arc::clone(live)),
        _ => None,
    })?;
    // Parsed before the lock, so a large chunk does not hold up a read.
    let chunk = LiveChunk::parse(utf8(chunk)?)?;
    let added = lock(&live).append(&chunk)?;
    Ok([
        count(added.covered_to),
        count(chunk.index.saturating_add(1)),
        i64::from(added.complete),
    ])
}
