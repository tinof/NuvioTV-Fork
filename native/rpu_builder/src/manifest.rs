//! The playback manifest behind the handle table (ROADMAP DV4.6), with no JNI types: hdr-analyze's
//! `dovi_rpu_builder::manifest` (`docs/PLAYBACK_MANIFEST.md` there). `ffi.rs` moves the values.
//!
//! - [`parse`] keeps a parsed manifest under a handle. The crate's strict parser refuses anything it
//!   cannot use (code 8), so a manifest handle always describes a consistent manifest.
//! - [`check_source`], [`check_track`] and [`check_composer`] are the spec's candidate and track
//!   steps. Digests cross the boundary as 32 raw bytes and become the lowercase hex the crate
//!   compares, so the player never formats hex itself. [`check_profile_81`] (DV4.10) is the
//!   composer check's counterpart for a PQ track: only an 8.1 manifest passes it.
//! - [`create_builder`] makes the manifest's own RPU builder, whose RPUs equal mkvdovi's. It keeps the
//!   manifest, so `api::render_manifest_shot` writes each shot with its look's trims (DV4.14) after
//!   the manifest's own handle is released. [`look_name`] names that look for the player's log.
//! - [`create_matcher`], [`next`] and [`reset`] wrap `AuMatcher`. A matcher keeps its own copy of
//!   the AU table, so it outlives the release of its manifest.
//! - [`upgrade_cm_v40_look`] (DV8.5) upgrades an RPU a Dolby Vision track delivers to CM v4.0 with
//!   the look of a manifest's shot ([`shot_look`], `cm_upgrade.rs`).
//! - A handle of a live manifest (`live.rs`, DV4.20) is a manifest and its matcher in one, and every
//!   call here but [`parse`] and [`create_matcher`] takes it too ([`Manifest`], [`Document`]).
//!
//! Every refusal of the crate is code 8; a mismatch inside the stream is not a code but a
//! [`next`] verdict with the crate's stable reason (1 unknown pts, 2 size, 3 CRC, 4 order,
//! 5 laced, 6 past the end).

use std::sync::{Arc, Mutex, MutexGuard, PoisonError};

use dovi_rpu_builder::manifest::{
    AuMatcher, AuVerdict, LiveManifest, ManifestShot, PlaybackManifest, QualityClass,
};
use dovi_rpu_builder::{Error, HlgComposer, Profile, RpuBuilder, RpuParams, ShotTrims};

use crate::api::{bad, composer, u32_field, Entry, Handles, Result, WrapperError};
use crate::cm_upgrade::{self, Lift, ShotLook, Upgraded, MAX_LIFT};

/// Longer than any version 1 manifest: three hours at 60 fps is about 650 000 AUs, under 20 bytes
/// of JSON each. A longer one, or a longer header or chunk of a live one, is refused (code 20)
/// without being read.
pub const MAX_MANIFEST_BYTES: usize = 64 << 20;

/// A SHA-256 digest.
pub const DIGEST_BYTES: usize = 32;

/// The length of a [`next`] verdict:
///
/// | Index | Value |
/// |---|---|
/// | 0 | [`INJECT`], [`FALLBACK`], [`REJECTED`] or [`PENDING`] |
/// | 1-3 | inject: L1 min, avg, max (12-bit PQ, unclamped, as the manifest has them) |
/// | 4 | inject: 1 when the AU starts its shot (`scene_refresh`) |
/// | 5 | inject: the shot's index in the manifest |
/// | 6 | inject: the coverage class, [`CLASS_FULL`] or [`CLASS_APPROXIMATE`] |
/// | 7 | rejected: the reason code, 1-6 |
/// | 8 | rejected: the table's decode index the AU was checked against, or -1 |
///
/// Unused fields are 0, apart from index 8, which is -1.
pub const VERDICT_LEN: usize = 9;
pub const INJECT: i64 = 0;
pub const FALLBACK: i64 = 1;
pub const REJECTED: i64 = 2;
/// No chunk of a live manifest answers for the AU yet; a playback manifest never gives it.
pub const PENDING: i64 = 3;
pub const CLASS_FULL: i64 = 0;
pub const CLASS_APPROXIMATE: i64 = 1;

/// The code of a zero L3 offset: a parsed `L3Offsets` field is the signed offset plus this.
const L3_ZERO: i32 = 2048;
/// The largest 12-bit PQ code.
const MAX_PQ: i32 = 4095;

fn manifest_error(message: impl Into<String>) -> WrapperError {
    Error::Manifest(message.into()).into()
}

/// Code 20 for a document above [`MAX_MANIFEST_BYTES`].
pub(crate) fn check_length(json: &[u8]) -> Result<()> {
    if json.len() > MAX_MANIFEST_BYTES {
        return Err(bad(format!("a manifest of {} bytes", json.len())));
    }
    Ok(())
}

/// A document's text; code 8 when it is not UTF-8.
pub(crate) fn utf8(json: &[u8]) -> Result<&str> {
    std::str::from_utf8(json).map_err(|error| manifest_error(format!("not UTF-8: {error}")))
}

/// A count or an index as Java's `long`. Everything counted is held in memory, so it fits.
pub(crate) fn count(value: u64) -> i64 {
    i64::try_from(value).unwrap_or(i64::MAX)
}

/// `nativeManifestParse`: the manifest's UTF-8 JSON under a new handle.
pub fn parse(handles: &Handles, json: &[u8]) -> Result<i64> {
    check_length(json)?;
    let manifest = PlaybackManifest::parse(utf8(json)?)?;
    Ok(handles.insert(Entry::Manifest(Arc::new(manifest))))
}

/// A manifest out of the handle table, finished or live.
#[derive(Clone)]
pub(crate) enum Manifest {
    Finished(Arc<PlaybackManifest>),
    /// Inside the matcher that owns it and its chunks ([`Entry::Live`]).
    Live(Arc<Mutex<AuMatcher>>),
}

impl Manifest {
    fn of(handles: &Handles, handle: i64) -> Result<Self> {
        handles.get(handle, |entry| match entry {
            Entry::Manifest(manifest) => Some(Self::Finished(Arc::clone(manifest))),
            Entry::Live(live) => Some(Self::Live(Arc::clone(live))),
            _ => None,
        })
    }

    /// `body` with the manifest as it is now. A live one stays locked meanwhile, so no chunk arrives
    /// in the middle.
    pub(crate) fn read<T>(&self, body: impl FnOnce(Document<'_>) -> T) -> T {
        match self {
            Self::Finished(manifest) => body(Document::Finished(manifest)),
            Self::Live(live) => {
                let matcher = lock(live);
                let manifest = matcher.live();
                body(Document::Live(manifest.expect(
                    "a live entry's matcher is made from a live manifest",
                )))
            }
        }
    }
}

/// A manifest for one call. A live one says everything but its shots in its header, so the checks,
/// the builder's `rpu` and the look's name need no chunk.
#[derive(Clone, Copy)]
pub enum Document<'a> {
    Finished(&'a PlaybackManifest),
    Live(&'a LiveManifest),
}

impl<'a> From<&'a PlaybackManifest> for Document<'a> {
    fn from(manifest: &'a PlaybackManifest) -> Self {
        Self::Finished(manifest)
    }
}

impl<'a> Document<'a> {
    fn lookup_key(self) -> &'a str {
        match self {
            Self::Finished(manifest) => &manifest.source.lookup_key,
            Self::Live(manifest) => &manifest.header().source.lookup_key,
        }
    }

    fn rpu(self) -> &'a RpuParams {
        match self {
            Self::Finished(manifest) => &manifest.rpu,
            Self::Live(manifest) => &manifest.header().rpu,
        }
    }

    fn look_name(self) -> Option<&'a str> {
        match self {
            Self::Finished(manifest) => manifest.look.as_ref().map(|look| &*look.name),
            Self::Live(manifest) => manifest.header().look.as_deref(),
        }
    }

    /// The shots so far.
    fn shots(self) -> &'a [ManifestShot] {
        match self {
            Self::Finished(manifest) => &manifest.shots,
            Self::Live(manifest) => manifest.shots(),
        }
    }

    /// The trims of shot `shot`, empty without a look; `None` past the last shot so far.
    pub(crate) fn shot_trims(self, shot: usize) -> Option<&'a ShotTrims> {
        match self {
            Self::Finished(manifest) => manifest.shot_trims(shot),
            Self::Live(manifest) => manifest.shot_trims(shot),
        }
    }

    /// Code 20 for a shot the manifest does not have, or does not have yet.
    pub(crate) fn no_shot(self, shot: usize) -> WrapperError {
        let shots = self.shots().len();
        bad(format!("shot {shot}: the manifest has {shots} shots"))
    }

    fn check_source(self, size: u64, head: &str, tail: &str) -> Result<()> {
        Ok(match self {
            Self::Finished(manifest) => manifest.check_source(size, head, tail),
            Self::Live(manifest) => manifest.check_source(size, head, tail),
        }?)
    }

    fn check_track(self, digest: &str, size: (u32, u32), time_base: (i32, i32)) -> Result<()> {
        let (width, height) = size;
        Ok(match self {
            Self::Finished(manifest) => manifest.check_track(digest, width, height, time_base),
            Self::Live(manifest) => manifest.check_track(digest, width, height, time_base),
        }?)
    }

    fn check_composer(self, expected: HlgComposer) -> Result<()> {
        Ok(match self {
            Self::Finished(manifest) => manifest.check_composer(expected),
            Self::Live(manifest) => manifest.check_composer(expected),
        }?)
    }
}

/// The matcher of either kind of manifest: a live one's is its own handle.
fn matcher(handles: &Handles, handle: i64) -> Result<Arc<Mutex<AuMatcher>>> {
    handles.get(handle, |entry| match entry {
        Entry::Matcher(matcher) | Entry::Live(matcher) => Some(Arc::clone(matcher)),
        _ => None,
    })
}

/// A matcher also after a panic in an earlier call: the matcher changes its state in one assignment,
/// and `append` changes the manifest only after its last check, so what a panic leaves is consistent.
/// The lock is held only for one call, never across JNI calls.
pub(crate) fn lock(matcher: &Mutex<AuMatcher>) -> MutexGuard<'_, AuMatcher> {
    matcher.lock().unwrap_or_else(PoisonError::into_inner)
}

/// A raw SHA-256 digest as the 64 lowercase hex digits the manifest stores.
fn hex(name: &str, digest: &[u8]) -> Result<String> {
    if digest.len() != DIGEST_BYTES {
        return Err(bad(format!(
            "{name}: {} bytes, expected {DIGEST_BYTES}",
            digest.len()
        )));
    }
    Ok(digest.iter().map(|byte| format!("{byte:02x}")).collect())
}

/// `nativeManifestCheckSource`: the candidate step. The file's size, the SHA-256 of its first and
/// last MiB, and the `lookup_key` the player computed from them and fetched the manifest by.
pub fn check_source(
    handles: &Handles,
    handle: i64,
    size_bytes: i64,
    head_sha256: &[u8],
    tail_sha256: &[u8],
    lookup_key: &[u8],
) -> Result<()> {
    let size = u64::try_from(size_bytes)
        .map_err(|_| bad(format!("source size {size_bytes} is negative")))?;
    let head = hex("head digest", head_sha256)?;
    let tail = hex("tail digest", tail_sha256)?;
    let key = hex("lookup key", lookup_key)?;
    Manifest::of(handles, handle)?.read(|manifest| {
        // The crate does not compute SHA-256, so it cannot tie the key to the digests; the player
        // computed the key from the file, and a manifest filed under another key is not this file's.
        if key != manifest.lookup_key() {
            return Err(manifest_error("the lookup_key differs"));
        }
        manifest.check_source(size, &head, &tail)
    })
}

/// `nativeManifestCheckTrack`: the track step. The SHA-256 of the track's CodecPrivate, its
/// dimensions and its time base in seconds per tick. For Matroska that is `(TimestampScale,
/// 1_000_000_000)`. The manifest stores FFmpeg's stream time base, the same fraction in lowest terms
/// (1 000 000 → 1/1000, 3 000 000 → 3/1000), so a positive fraction is reduced here before the
/// crate compares it exactly.
pub fn check_track(
    handles: &Handles,
    handle: i64,
    codec_private_sha256: &[u8],
    width: i32,
    height: i32,
    time_base: (i32, i32),
) -> Result<()> {
    let digest = hex("CodecPrivate digest", codec_private_sha256)?;
    let width = u32_field("width", width)?;
    let height = u32_field("height", height)?;
    Manifest::of(handles, handle)?
        .read(|manifest| manifest.check_track(&digest, (width, height), reduced(time_base)))
}

/// `(num, den)` in lowest terms when both are positive, as FFmpeg's `av_reduce` leaves an exact
/// fraction; anything else unchanged, so it fails the crate's comparison.
fn reduced((num, den): (i32, i32)) -> (i32, i32) {
    if num <= 0 || den <= 0 {
        return (num, den);
    }
    let (mut a, mut b) = (num, den);
    while b != 0 {
        (a, b) = (b, a % b);
    }
    (num / a, den / a)
}

/// `nativeManifestCheckComposer`: refuses a manifest whose 8.4 composer is not the one the player
/// writes (`api::composer` values), and every 8.1 manifest.
pub fn check_composer(handles: &Handles, handle: i64, composer_value: i32) -> Result<()> {
    let expected = composer(composer_value)?;
    Manifest::of(handles, handle)?.read(|manifest| manifest.check_composer(expected))
}

/// `nativeManifestCheckProfile81` (DV4.10): refuses a manifest whose `rpu` is not Profile 8.1, so an
/// 8.4 manifest never drives a PQ track. The parser already refused an 8.1 `rpu` measured through
/// anything but PQ.
pub fn check_profile_81(handles: &Handles, handle: i64) -> Result<()> {
    Manifest::of(handles, handle)?.read(|manifest| match manifest.rpu().profile {
        Profile::P81 { .. } => Ok(()),
        Profile::P84 { .. } => Err(manifest_error("the manifest is profile 8.4, not 8.1")),
    })
}

/// `nativeManifestCreateBuilder`: a builder for the manifest's `rpu`, for `nativeRenderShot` (L1
/// only) and `nativeRenderManifestShot` (L1 and the shot's trims, DV4.14). It shares the parsed
/// manifest, which so lives until both handles are released; a live manifest's builder therefore
/// writes the shots of later chunks too. The parser already refused an `rpu` the builder would
/// refuse, so this fails only on a handle.
pub fn create_builder(handles: &Handles, handle: i64) -> Result<i64> {
    let manifest = Manifest::of(handles, handle)?;
    let builder = manifest.read(|manifest| RpuBuilder::new(manifest.rpu()))?;
    Ok(handles.insert(Entry::ManifestBuilder(Arc::new(builder), manifest)))
}

/// `nativeManifestLookName` (DV4.14): the name of the look the manifest carries (`auto`, `l3`, or
/// `file:` and 12 hex digits, as mkvdovi gives it), or `None` for a manifest without a look, which
/// writes L1 only. For the player's log; no RPU depends on it.
pub fn look_name(handles: &Handles, handle: i64) -> Result<Option<String>> {
    let manifest = Manifest::of(handles, handle)?;
    Ok(manifest.read(|manifest| manifest.look_name().map(str::to_owned)))
}

/// The look of shot `shot` for a delivered CM v2.9 RPU (DV8.5, `cm_upgrade.rs`), or `None` past the
/// last shot so far. A manifest without a look gives [`ShotLook::NONE`].
///
/// The lift is the look's average target minus the measured mean, derived from version 1 as it is
/// (`docs/dv-conversion/CM29_LOOK_PLAN.md`): `shots.avg` is the measured mean `m`, unclamped, and
/// the look's L3 average is the target minus the average the generator writes, which is
/// [`L1::clamped`](dovi_rpu_builder::L1::clamped) of the whole shot L1 under the manifest's
/// `l1_avg_pq_cm_version`. So the target is that written average plus the L3 average, and the lift is
/// the target minus `m`, clamped to 0..=[`MAX_LIFT`]. [`cm_upgrade`] holds it to the target on the
/// delivered L1 average. The look's L3 minimum and maximum are not used.
pub fn shot_look<'a>(manifest: impl Into<Document<'a>>, shot: usize) -> Option<ShotLook<'a>> {
    let manifest = manifest.into();
    let measured = manifest.shots().get(shot)?.l1;
    let trims = manifest.shot_trims(shot)?;
    let lift = trims.l3.map(|l3| {
        let written = measured.clamped(manifest.rpu().l1_avg_pq_cm_version).avg_pq;
        // The parsed offset carries the 2048 bias; the manifest's JSON holds it signed.
        let offset = i32::from(l3.avg_pq_offset) - L3_ZERO;
        let target = (i32::from(written) + offset).clamp(0, MAX_PQ);
        let amount = target - i32::from(measured.avg_pq);
        Lift {
            amount: amount.clamp(0, i32::from(MAX_LIFT)) as u16,
            target: target as u16,
        }
    });
    Some(ShotLook {
        lift,
        l8: &trims.l8,
        l2: &trims.l2,
    })
}

/// `nativeUpgradeCmV40Look` (DV8.5): [`cm_upgrade::upgrade_cm_v40`] of `nal` with the look of shot
/// `shot` of the manifest under `handle` (a manifest, not its builder), the shot index of the
/// matcher's verdict. A manifest without a look writes the plain upgrade's bytes.
///
/// Code 20 for an unknown choice or a negative shot (before the handle is looked up) and for a shot
/// past the manifest's last; code 21 for a handle that is not a manifest; code 23 for an RPU that
/// does not parse or write.
pub fn upgrade_cm_v40_look(
    handles: &Handles,
    handle: i64,
    shot: i32,
    nal: &[u8],
    source_primaries: i32,
    l8_from_l2: i32,
) -> Result<Option<Upgraded>> {
    cm_upgrade::check_choices(source_primaries, l8_from_l2)?;
    let index = usize::try_from(shot).map_err(|_| bad(format!("shot {shot} is negative")))?;
    Manifest::of(handles, handle)?.read(|manifest| {
        let look = shot_look(manifest, index).ok_or_else(|| manifest.no_shot(index))?;
        cm_upgrade::upgrade_cm_v40_look(nal, source_primaries, l8_from_l2, &look)
    })
}

/// `nativeMatcherCreate`: a matcher for a finished manifest, waiting for its first IRAP. A live
/// manifest has its own already, under the same handle, so its handle is code 21.
pub fn create_matcher(handles: &Handles, manifest_handle: i64) -> Result<i64> {
    let manifest = handles.get(manifest_handle, |entry| match entry {
        Entry::Manifest(manifest) => Some(Arc::clone(manifest)),
        _ => None,
    })?;
    let matcher = AuMatcher::new(&manifest)?;
    Ok(handles.insert(Entry::Matcher(Arc::new(Mutex::new(matcher)))))
}

fn with_matcher<T>(
    handles: &Handles,
    handle: i64,
    body: impl FnOnce(&mut AuMatcher) -> T,
) -> Result<T> {
    let matcher = matcher(handles, handle)?;
    let mut matcher = lock(&matcher);
    Ok(body(&mut matcher))
}

/// `nativeMatcherNext`: the verdict for the next AU in decode order ([`VERDICT_LEN`] fields). `pts`
/// is in the track's ticks (cluster plus block timecode), `data` the AU's bytes as the container
/// stores them, `laced` whether its block was laced.
pub fn next(
    handles: &Handles,
    handle: i64,
    pts: i64,
    data: &[u8],
    laced: bool,
) -> Result<[i64; VERDICT_LEN]> {
    with_matcher(handles, handle, |matcher| {
        verdict_fields(&matcher.next(pts, data, laced))
    })
}

/// `nativeMatcherSkipPending` (DV4.20): the player goes on without the answer to a [`PENDING`] AU and
/// feeds the AU after it next. The matcher waits for an IRAP again, as after a seek. A rejection stays.
pub fn skip_pending(handles: &Handles, handle: i64) -> Result<()> {
    with_matcher(handles, handle, AuMatcher::skip_pending)
}

/// `nativeMatcherReset`: after a seek or a flush, wait for an IRAP again. A rejection stays.
pub fn reset(handles: &Handles, handle: i64) -> Result<()> {
    with_matcher(handles, handle, AuMatcher::reset)
}

pub fn verdict_fields(verdict: &AuVerdict) -> [i64; VERDICT_LEN] {
    let mut fields = [0; VERDICT_LEN];
    fields[8] = -1;
    match verdict {
        AuVerdict::Inject {
            l1,
            scene_refresh,
            shot,
            class,
        } => {
            fields[0] = INJECT;
            fields[1] = i64::from(l1.min_pq);
            fields[2] = i64::from(l1.avg_pq);
            fields[3] = i64::from(l1.max_pq);
            fields[4] = i64::from(*scene_refresh);
            fields[5] = count(*shot as u64);
            fields[6] = match class {
                QualityClass::Full => CLASS_FULL,
                QualityClass::Approximate => CLASS_APPROXIMATE,
            };
        }
        AuVerdict::Fallback => fields[0] = FALLBACK,
        AuVerdict::Pending => fields[0] = PENDING,
        AuVerdict::Rejected(rejection) => {
            fields[0] = REJECTED;
            fields[7] = i64::from(rejection.reason.code());
            fields[8] = rejection.decode_index.map_or(-1, count);
        }
    }
    fields
}

/// A manifest built in code for the tests here and in `jvm_tests.rs`, after hdr-analyze's own
/// `manifest/tests.rs`: 8.4 bt2100, two shots, one coverage range.
#[cfg(test)]
pub(crate) mod fixture {
    use dovi84_composer::Composer;
    use dovi_rpu_builder::manifest::{
        crc32, Aus, Coverage, L1Policy, ManifestLook, ManifestShot, PlaybackManifest, Producer,
        QualityClass, Source, Track,
    };
    use dovi_rpu_builder::{
        static_84_params, HlgComposer, L2Trim, L3Offsets, L8Trim, ShotTrims, L1,
    };
    use serde_json::json;

    pub const HEAD: [u8; 32] = [0x11; 32];
    pub const TAIL: [u8; 32] = [0xA0; 32];
    pub const KEY: [u8; 32] = [0x5C; 32];
    pub const CODEC_PRIVATE: [u8; 32] = [0x0F; 32];
    pub const SIZE: i64 = 1000;
    pub const WIDTH: i32 = 3840;
    pub const HEIGHT: i32 = 2160;
    pub const TIME_BASE: (i32, i32) = (1, 1000);

    /// Decode order: IDR(pts 0) P(3) B(1) B(2) EOS(4, no picture) CRA(5) P(7) B(6). Pictures by
    /// pts: 0 1 2 3 5 6 7, so presentation ranks are 0 3 1 2 - 4 6 5.
    pub const PTS: [i64; 8] = [0, 3, 1, 2, 4, 5, 7, 6];
    pub const SIZES: [usize; 8] = [10, 6, 4, 4, 2, 8, 5, 4];
    pub const SHOT_L1: [[u16; 3]; 2] = [[0, 1000, 3000], [10, 1500, 3500]];

    /// AU `index`'s bytes.
    pub fn data(index: usize) -> Vec<u8> {
        vec![index as u8 + 1; SIZES[index]]
    }

    fn hex(bytes: &[u8]) -> String {
        bytes.iter().map(|byte| format!("{byte:02x}")).collect()
    }

    pub fn manifest() -> PlaybackManifest {
        let l1 = |[min, avg, max]: [u16; 3]| L1::new(min, avg, max);
        PlaybackManifest {
            producer: Producer {
                mkvdovi_version: "0.8.0".into(),
                analyzer_version: "0.8.0".into(),
                sidecar_version: Some(6),
                au_table_version: 1,
                rpu_builder_version: "0.8.0".into(),
                sidecar_sha256: Some(hex(&[0x22; 32])),
                rpu_bin_sha256: None,
            },
            source: Source {
                file_name: "title.mkv".into(),
                size_bytes: SIZE as u64,
                head_sha256: hex(&HEAD),
                tail_sha256: hex(&TAIL),
                lookup_key: hex(&KEY),
            },
            track: Track {
                container: "matroska".into(),
                codec: "hevc".into(),
                width: WIDTH as u32,
                height: HEIGHT as u32,
                codec_private_sha256: hex(&CODEC_PRIVATE),
                time_base: TIME_BASE,
            },
            aus: Aus {
                pts: PTS.to_vec(),
                size: SIZES.iter().map(|&size| size as u32).collect(),
                non_picture: vec![4],
                irap_crc32: vec![(0, crc32(&data(0))), (5, crc32(&data(5)))],
            },
            leading_skipped: 0,
            analysis: json!({
                "luminance_mapping": Composer::Bt2100V1.luminance_mapping(),
                "downscale": 1
            })
            .as_object()
            .unwrap()
            .clone(),
            rpu: static_84_params(HlgComposer::Bt2100),
            l1_policy: L1Policy::Measured,
            shots: vec![
                ManifestShot {
                    start: 0,
                    l1: l1(SHOT_L1[0]),
                },
                ManifestShot {
                    start: 4,
                    l1: l1(SHOT_L1[1]),
                },
            ],
            coverage: vec![Coverage {
                start: 0,
                end: 7,
                class: QualityClass::Full,
            }],
            look: None,
        }
    }

    pub fn json() -> Vec<u8> {
        serde_json::to_vec(&manifest().to_json().unwrap()).unwrap()
    }

    /// The same manifest as profile 8.1, measured through PQ, as hdr-analyze's `p81_manifest`.
    pub fn manifest_81() -> PlaybackManifest {
        let mut manifest = manifest();
        manifest.rpu.profile = dovi_rpu_builder::Profile::P81 { source_range: None };
        manifest.analysis.insert(
            "luminance_mapping".into(),
            json!(dovi_rpu_builder::manifest::PQ_MAPPING),
        );
        manifest
    }

    pub fn json_81() -> Vec<u8> {
        serde_json::to_vec(&manifest_81().to_json().unwrap()).unwrap()
    }

    /// The name of [`manifest_81_look`]'s look.
    pub const LOOK_NAME: &str = "auto";

    /// The trims of each shot of [`manifest_81_look`]: the same blocks (an L3, L8 for target
    /// displays 27 and 1, an L2 at 600 nits) with other values in each shot, so a shot written
    /// with another shot's trims differs.
    pub fn look_trims() -> [ShotTrims; 2] {
        let shot = |l3: [i16; 3], l8: [u16; 3], l2_offset: u16| ShotTrims {
            l3: Some(L3Offsets::from_signed(l3[0], l3[1], l3[2]).unwrap()),
            l8: vec![
                L8Trim {
                    trim_power: l8[0],
                    trim_saturation_gain: l8[1],
                    ..L8Trim::neutral(27)
                },
                L8Trim {
                    trim_slope: l8[2],
                    ..L8Trim::neutral(1)
                },
            ],
            l2: vec![L2Trim {
                trim_offset: l2_offset,
                ..L2Trim::neutral(2851)
            }],
        };
        [
            shot([-40, 150, -300], [1900, 2200, 2100], 1990),
            shot([10, -20, 30], [2000, 2100, 1950], 2100),
        ]
    }

    /// [`manifest_81`] with a look (DV4.14): CM v4.0 and measured L1, as mkvdovi writes one.
    pub fn manifest_81_look() -> PlaybackManifest {
        let mut manifest = manifest_81();
        manifest.look = Some(ManifestLook {
            name: LOOK_NAME.into(),
            shots: look_trims().to_vec(),
        });
        manifest
    }

    pub fn json_81_look() -> Vec<u8> {
        serde_json::to_vec(&manifest_81_look().to_json().unwrap()).unwrap()
    }

    /// The verdict of every AU of a read from the start, in decode order.
    pub fn expected_verdicts() -> [[i64; super::VERDICT_LEN]; 8] {
        let inject = |shot: usize, refresh: bool| {
            let [min, avg, max] = SHOT_L1[shot].map(i64::from);
            [0, min, avg, max, i64::from(refresh), shot as i64, 0, 0, -1]
        };
        [
            inject(0, true),
            inject(0, false),
            inject(0, false),
            inject(0, false),
            [1, 0, 0, 0, 0, 0, 0, 0, -1],
            inject(1, true),
            inject(1, false),
            inject(1, false),
        ]
    }
}

#[cfg(test)]
mod tests {
    use super::fixture::{
        self, data, expected_verdicts, look_trims, CODEC_PRIVATE, HEAD, HEIGHT, KEY, LOOK_NAME,
        PTS, SHOT_L1, SIZE, TAIL, TIME_BASE, WIDTH,
    };
    use super::*;
    use crate::api::{self, ShotNals, BAD_ARGUMENT, PANIC_HANDLE, UNKNOWN_HANDLE};
    use dolby_vision::rpu::extension_metadata::blocks::ExtMetadataBlock;
    use dovi_rpu_builder::{static_84_params, HlgComposer, L3Offsets, ShotTrims, L1};
    use serde_json::{json, Value};

    const MANIFEST: i32 = 8;

    fn code<T: std::fmt::Debug>(result: Result<T>) -> i32 {
        result.expect_err("expected an error").code()
    }

    fn parsed(handles: &Handles) -> i64 {
        parse(handles, &fixture::json()).unwrap()
    }

    fn json_with(edit: impl FnOnce(&mut Value)) -> Vec<u8> {
        let mut value = fixture::manifest().to_json().unwrap();
        edit(&mut value);
        serde_json::to_vec(&value).unwrap()
    }

    #[test]
    fn a_parsed_manifest_passes_the_checks_of_its_own_file() {
        let handles = Handles::new();
        let handle = parsed(&handles);
        check_source(&handles, handle, SIZE, &HEAD, &TAIL, &KEY).unwrap();
        check_track(&handles, handle, &CODEC_PRIVATE, WIDTH, HEIGHT, TIME_BASE).unwrap();
        check_composer(&handles, handle, 1).unwrap();
        api::release(&handles, handle).unwrap();
        assert_eq!(handles.len(), 0);
    }

    #[test]
    fn another_file_or_track_is_code_8() {
        let handles = Handles::new();
        let h = parsed(&handles);
        let other = [0x12; 32];
        for (case, result) in [
            (
                "size",
                check_source(&handles, h, SIZE + 1, &HEAD, &TAIL, &KEY),
            ),
            ("head", check_source(&handles, h, SIZE, &other, &TAIL, &KEY)),
            ("tail", check_source(&handles, h, SIZE, &HEAD, &other, &KEY)),
            ("key", check_source(&handles, h, SIZE, &HEAD, &TAIL, &other)),
            (
                "codec private",
                check_track(&handles, h, &other, WIDTH, HEIGHT, TIME_BASE),
            ),
            (
                "width",
                check_track(&handles, h, &CODEC_PRIVATE, 1920, HEIGHT, TIME_BASE),
            ),
            (
                "height",
                check_track(&handles, h, &CODEC_PRIVATE, WIDTH, 1080, TIME_BASE),
            ),
            (
                "time base",
                check_track(&handles, h, &CODEC_PRIVATE, WIDTH, HEIGHT, (1, 1_000_000)),
            ),
            ("preset composer", check_composer(&handles, h, 0)),
            ("canary composer", check_composer(&handles, h, 2)),
        ] {
            assert_eq!(code(result), MANIFEST, "{case}");
        }
        // Lowercase hex: a digest with letters matches only as the crate stores it.
        assert!(fixture::manifest().source.tail_sha256.starts_with("a0a0"));
    }

    #[test]
    fn only_an_8_1_manifest_passes_the_profile_check() {
        let handles = Handles::new();
        let p84 = parsed(&handles);
        assert_eq!(code(check_profile_81(&handles, p84)), MANIFEST);
        let p81 = parse(&handles, &fixture::json_81()).unwrap();
        check_profile_81(&handles, p81).unwrap();
        // The composer check refuses it: an 8.1 manifest never drives an HLG track either.
        for composer in 0..=2 {
            assert_eq!(code(check_composer(&handles, p81, composer)), MANIFEST);
        }
        let matcher = create_matcher(&handles, p81).unwrap();
        assert_eq!(code(check_profile_81(&handles, matcher)), UNKNOWN_HANDLE);
        api::release(&handles, p81).unwrap();
        assert_eq!(code(check_profile_81(&handles, p81)), UNKNOWN_HANDLE);
        assert_eq!(code(check_profile_81(&handles, 12_345)), UNKNOWN_HANDLE);
    }

    #[test]
    fn bad_arguments_are_code_20_before_the_handle_is_looked_up() {
        let handles = Handles::new();
        let unknown = 12_345;
        for (case, result) in [
            (
                "negative size",
                check_source(&handles, unknown, -1, &HEAD, &TAIL, &KEY),
            ),
            (
                "short head",
                check_source(&handles, unknown, SIZE, &HEAD[..31], &TAIL, &KEY),
            ),
            (
                "long tail",
                check_source(&handles, unknown, SIZE, &HEAD, &[0; 33], &KEY),
            ),
            (
                "empty key",
                check_source(&handles, unknown, SIZE, &HEAD, &TAIL, &[]),
            ),
            (
                "short digest",
                check_track(&handles, unknown, &[0; 20], WIDTH, HEIGHT, TIME_BASE),
            ),
            (
                "negative width",
                check_track(&handles, unknown, &CODEC_PRIVATE, -1, HEIGHT, TIME_BASE),
            ),
            (
                "negative height",
                check_track(&handles, unknown, &CODEC_PRIVATE, WIDTH, -1, TIME_BASE),
            ),
            ("composer 3", check_composer(&handles, unknown, 3)),
        ] {
            assert_eq!(code(result), BAD_ARGUMENT, "{case}");
        }
        assert_eq!(
            code(parse(&handles, &vec![b' '; MAX_MANIFEST_BYTES + 1])),
            BAD_ARGUMENT
        );
        assert_eq!(handles.len(), 0);
    }

    #[test]
    fn parse_refusals_are_code_8_and_take_no_handle() {
        let handles = Handles::new();
        let mut not_utf8 = fixture::json();
        not_utf8.insert(1, 0xFF);
        let refused = [
            ("empty", Vec::new()),
            ("not JSON", b"{".to_vec()),
            ("not UTF-8", not_utf8),
            ("version 2", json_with(|v| v["version"] = json!(2))),
            ("format", json_with(|v| v["format"] = json!("other"))),
            ("no AUs", json_with(|v| v["aus"] = json!({}))),
            (
                "composer differs from the analysis",
                json_with(|v| v["analysis"]["luminance_mapping"] = json!("pq")),
            ),
        ];
        for (case, json) in refused {
            assert_eq!(code(parse(&handles, &json)), MANIFEST, "{case}");
        }
        assert_eq!(handles.len(), 0);
        // Unknown keys are ignored within version 1.
        let extra = json_with(|v| v["future"] = json!({"x": 1}));
        assert!(parse(&handles, &extra).is_ok());
    }

    #[test]
    fn a_read_from_the_start_gets_each_shots_l1() {
        let handles = Handles::new();
        let matcher = create_matcher(&handles, parsed(&handles)).unwrap();
        let verdicts: Vec<_> = (0..8)
            .map(|i| next(&handles, matcher, PTS[i], &data(i), false).unwrap())
            .collect();
        assert_eq!(verdicts, expected_verdicts());
        // Past the table's last AU: rejected, reason 6.
        let past = next(&handles, matcher, 8, &[0; 3], false).unwrap();
        assert_eq!(past, [REJECTED, 0, 0, 0, 0, 0, 0, 6, -1]);
    }

    #[test]
    fn after_a_reset_the_matcher_waits_for_an_irap() {
        let handles = Handles::new();
        let matcher = create_matcher(&handles, parsed(&handles)).unwrap();
        for (i, &pts) in PTS.iter().enumerate().take(3) {
            next(&handles, matcher, pts, &data(i), false).unwrap();
        }
        reset(&handles, matcher).unwrap();
        // A seek lands on AU 6: no IRAP yet, so AUs 6 and 7 get the fallback (their pts and size
        // still checked). A second seek lands on the CRA, AU 5, and the shots resume there.
        assert_eq!(
            next(&handles, matcher, PTS[6], &data(6), false).unwrap()[0],
            FALLBACK
        );
        assert_eq!(
            next(&handles, matcher, PTS[7], &data(7), false).unwrap()[0],
            FALLBACK
        );
        reset(&handles, matcher).unwrap();
        for (i, &pts) in PTS.iter().enumerate().skip(5) {
            let verdict = next(&handles, matcher, pts, &data(i), false).unwrap();
            assert_eq!(verdict, expected_verdicts()[i], "AU {i}");
        }
    }

    #[test]
    fn a_mismatch_rejects_for_the_rest_of_the_playback() {
        let handles = Handles::new();
        let manifest = parsed(&handles);
        // Each reason with its code; the decode index where the table has one.
        // (pts, bytes, laced) per AU.
        type Aus<'a> = &'a [(i64, Vec<u8>, bool)];
        let cases: [(&str, Aus, [i64; 2]); 5] = [
            ("unknown pts", &[(99, vec![0; 4], false)], [1, -1]),
            ("size", &[(0, vec![1; 9], false)], [2, 0]),
            ("CRC", &[(0, vec![2; 10], false)], [3, 0]),
            ("order", &[(0, data(0), false), (1, data(2), false)], [4, 1]),
            ("laced", &[(0, data(0), true)], [5, -1]),
        ];
        for (case, aus, [reason, index]) in cases {
            let matcher = create_matcher(&handles, manifest).unwrap();
            let mut last = [0; VERDICT_LEN];
            for (pts, bytes, laced) in aus {
                last = next(&handles, matcher, *pts, bytes, *laced).unwrap();
            }
            assert_eq!(last, [REJECTED, 0, 0, 0, 0, 0, 0, reason, index], "{case}");
            // Sticky across a reset and for an AU that would match.
            reset(&handles, matcher).unwrap();
            assert_eq!(
                next(&handles, matcher, 0, &data(0), false).unwrap(),
                last,
                "{case}"
            );
        }
    }

    #[test]
    fn the_manifests_builder_writes_the_params_rpus() {
        let handles = Handles::new();
        let manifest = parsed(&handles);
        let builder = create_builder(&handles, manifest).unwrap();
        let reference =
            dovi_rpu_builder::RpuBuilder::new(&static_84_params(HlgComposer::Bt2100)).unwrap();
        for [min, avg, max] in SHOT_L1 {
            let nals =
                api::render_shot(&handles, builder, min.into(), avg.into(), max.into()).unwrap();
            let mut shot = reference.shot(L1::new(min, avg, max)).unwrap();
            assert_eq!(nals.scene_refresh, shot.write(true).unwrap());
            assert_eq!(nals.no_refresh, shot.write(false).unwrap());
        }
    }

    #[test]
    fn handles_of_another_kind_are_code_21() {
        let handles = Handles::new();
        let manifest = parsed(&handles);
        let matcher = create_matcher(&handles, manifest).unwrap();
        let builder = create_builder(&handles, manifest).unwrap();
        assert_eq!(
            (manifest, matcher, builder),
            (1, 2, 3),
            "one counter for every kind"
        );
        let [min, avg, max] = SHOT_L1[0].map(i32::from);
        assert_eq!(
            code(api::render_shot(&handles, manifest, min, avg, max)),
            UNKNOWN_HANDLE
        );
        assert_eq!(
            code(api::render_shot(&handles, matcher, min, avg, max)),
            UNKNOWN_HANDLE
        );
        // A manifest's shot needs a manifest's builder: a plain builder is another kind too.
        let plain = api::create_static_84(&handles, 1).unwrap();
        for wrong in [manifest, matcher, plain] {
            assert_eq!(
                code(api::render_manifest_shot(&handles, wrong, 0, min, avg, max)),
                UNKNOWN_HANDLE
            );
        }
        api::release(&handles, plain).unwrap();
        for wrong in [matcher, builder] {
            assert_eq!(code(look_name(&handles, wrong)), UNKNOWN_HANDLE);
            assert_eq!(
                code(check_source(&handles, wrong, SIZE, &HEAD, &TAIL, &KEY)),
                UNKNOWN_HANDLE
            );
            assert_eq!(
                code(check_track(
                    &handles,
                    wrong,
                    &CODEC_PRIVATE,
                    WIDTH,
                    HEIGHT,
                    TIME_BASE
                )),
                UNKNOWN_HANDLE
            );
            assert_eq!(code(check_composer(&handles, wrong, 1)), UNKNOWN_HANDLE);
            assert_eq!(code(create_matcher(&handles, wrong)), UNKNOWN_HANDLE);
            assert_eq!(code(create_builder(&handles, wrong)), UNKNOWN_HANDLE);
        }
        for wrong in [manifest, builder] {
            assert_eq!(
                code(next(&handles, wrong, 0, &data(0), false)),
                UNKNOWN_HANDLE
            );
            assert_eq!(code(reset(&handles, wrong)), UNKNOWN_HANDLE);
        }
        assert_eq!(handles.len(), 3, "no failed call took a handle");
    }

    /// `rpu`'s RPUs of `l1` with `trims`, as the crate writes them.
    fn with_trims(rpu: &dovi_rpu_builder::RpuParams, l1: [u16; 3], trims: &ShotTrims) -> ShotNals {
        let builder = dovi_rpu_builder::RpuBuilder::new(rpu).unwrap();
        let mut shot = builder
            .shot_with_trims(L1::new(l1[0], l1[1], l1[2]), trims)
            .unwrap();
        ShotNals {
            scene_refresh: shot.write(true).unwrap(),
            no_refresh: shot.write(false).unwrap(),
        }
    }

    #[test]
    fn without_a_look_a_manifest_shot_is_the_l1_only_shot() {
        // The HLG (8.4) and the 8.1 manifest: nativeRenderManifestShot is nativeRenderShot.
        let handles = Handles::new();
        for json in [fixture::json(), fixture::json_81()] {
            let manifest = parse(&handles, &json).unwrap();
            assert_eq!(look_name(&handles, manifest).unwrap(), None);
            let builder = create_builder(&handles, manifest).unwrap();
            for (shot, [min, avg, max]) in SHOT_L1.into_iter().enumerate() {
                let [min, avg, max] = [min, avg, max].map(i32::from);
                let l1_only = api::render_shot(&handles, builder, min, avg, max).unwrap();
                let written =
                    api::render_manifest_shot(&handles, builder, shot as i32, min, avg, max)
                        .unwrap();
                assert_eq!(written, l1_only, "shot {shot}");
            }
            // Past the last shot, and a negative one, are refused.
            let [min, avg, max] = SHOT_L1[0].map(i32::from);
            for shot in [2, -1] {
                assert_eq!(
                    code(api::render_manifest_shot(
                        &handles, builder, shot, min, avg, max
                    )),
                    BAD_ARGUMENT,
                    "shot {shot}"
                );
            }
            for handle in [builder, manifest] {
                api::release(&handles, handle).unwrap();
            }
        }
        assert_eq!(handles.len(), 0);
    }

    #[test]
    fn a_manifest_shot_carries_the_trims_its_look_gives_that_shot() {
        let handles = Handles::new();
        let manifest = parse(&handles, &fixture::json_81_look()).unwrap();
        assert_eq!(
            look_name(&handles, manifest).unwrap().as_deref(),
            Some(LOOK_NAME)
        );
        let builder = create_builder(&handles, manifest).unwrap();
        let rpu = fixture::manifest_81_look().rpu;
        let trims = look_trims();
        // Shot 1 with shot 0's L1: the index, not the L1, picks the trims.
        let [min, avg, max] = SHOT_L1[0].map(i32::from);
        let written = api::render_manifest_shot(&handles, builder, 1, min, avg, max).unwrap();
        assert_eq!(written, with_trims(&rpu, SHOT_L1[0], &trims[1]));
        assert_ne!(written, with_trims(&rpu, SHOT_L1[0], &trims[0]));
        let l1_only = api::render_shot(&handles, builder, min, avg, max).unwrap();
        assert_ne!(written, l1_only, "the look changes the RPU");
        for (shot, l1) in SHOT_L1.into_iter().enumerate() {
            let [min, avg, max] = l1.map(i32::from);
            assert_eq!(
                api::render_manifest_shot(&handles, builder, shot as i32, min, avg, max).unwrap(),
                with_trims(&rpu, l1, &trims[shot]),
                "shot {shot}"
            );
        }
        assert_eq!(
            code(api::render_manifest_shot(
                &handles, builder, 2, min, avg, max
            )),
            BAD_ARGUMENT
        );
        // A bad L1 is code 20 before the handle is looked up.
        assert_eq!(
            code(api::render_manifest_shot(&handles, 12_345, 0, -1, avg, max)),
            BAD_ARGUMENT
        );
        assert_eq!(
            code(api::render_manifest_shot(
                &handles, 12_345, -1, min, avg, max
            )),
            BAD_ARGUMENT
        );
    }

    #[test]
    fn a_manifests_builder_keeps_the_look_after_the_manifest_is_released() {
        let handles = Handles::new();
        let manifest = parse(&handles, &fixture::json_81_look()).unwrap();
        let builder = create_builder(&handles, manifest).unwrap();
        let [min, avg, max] = SHOT_L1[1].map(i32::from);
        let before = api::render_manifest_shot(&handles, builder, 1, min, avg, max).unwrap();
        api::release(&handles, manifest).unwrap();
        assert_eq!(code(look_name(&handles, manifest)), UNKNOWN_HANDLE);
        assert_eq!(
            api::render_manifest_shot(&handles, builder, 1, min, avg, max).unwrap(),
            before
        );
        api::release(&handles, builder).unwrap();
        assert_eq!(
            code(api::render_manifest_shot(
                &handles, builder, 1, min, avg, max
            )),
            UNKNOWN_HANDLE
        );
        assert_eq!(handles.len(), 0);
    }

    #[test]
    fn a_matcher_outlives_its_manifest_and_every_kind_is_released() {
        let handles = Handles::new();
        let manifest = parsed(&handles);
        let matcher = create_matcher(&handles, manifest).unwrap();
        api::release(&handles, manifest).unwrap();
        assert_eq!(code(check_composer(&handles, manifest, 1)), UNKNOWN_HANDLE);
        assert_eq!(
            next(&handles, matcher, 0, &data(0), false).unwrap(),
            expected_verdicts()[0]
        );
        api::release(&handles, matcher).unwrap();
        assert_eq!(
            code(next(&handles, matcher, PTS[1], &data(1), false)),
            UNKNOWN_HANDLE
        );
        assert_eq!(code(reset(&handles, matcher)), UNKNOWN_HANDLE);
        assert_eq!(code(api::release(&handles, matcher)), UNKNOWN_HANDLE);
        assert_eq!(handles.len(), 0);
    }

    #[test]
    fn a_panic_in_the_table_leaves_matchers_usable() {
        let handles = Handles::new();
        let matcher = create_matcher(&handles, parsed(&handles)).unwrap();
        let panicked = crate::ffi::guard(Err(api::PANIC), || {
            next(&handles, PANIC_HANDLE, 0, &[], false).map_err(|e| e.code())
        });
        assert_eq!(panicked, Err(99));
        assert_eq!(
            next(&handles, matcher, 0, &data(0), false).unwrap(),
            expected_verdicts()[0]
        );
    }

    #[test]
    fn the_time_base_is_compared_in_lowest_terms() {
        assert_eq!(reduced((1_000_000, 1_000_000_000)), (1, 1000));
        assert_eq!(reduced((3_000_000, 1_000_000_000)), (3, 1000));
        assert_eq!(reduced((1, 1000)), (1, 1000));
        assert_eq!(reduced((0, 1000)), (0, 1000));
        assert_eq!(reduced((1, -1000)), (1, -1000));
        let handles = Handles::new();
        let h = parsed(&handles);
        // Matroska's TimestampScale over 1e9, as the player reads it.
        check_track(
            &handles,
            h,
            &CODEC_PRIVATE,
            WIDTH,
            HEIGHT,
            (1_000_000, 1_000_000_000),
        )
        .unwrap();
        assert_eq!(
            code(check_track(
                &handles,
                h,
                &CODEC_PRIVATE,
                WIDTH,
                HEIGHT,
                (3_000_000, 1_000_000_000)
            )),
            MANIFEST
        );
    }

    #[test]
    fn verdict_fields_are_fixed() {
        assert_eq!((INJECT, FALLBACK, REJECTED, PENDING), (0, 1, 2, 3));
        assert_eq!((CLASS_FULL, CLASS_APPROXIMATE), (0, 1));
        assert_eq!(VERDICT_LEN, 9);
        assert_eq!(
            verdict_fields(&AuVerdict::Fallback),
            [1, 0, 0, 0, 0, 0, 0, 0, -1]
        );
        assert_eq!(
            verdict_fields(&AuVerdict::Pending),
            [3, 0, 0, 0, 0, 0, 0, 0, -1]
        );
        let approximate = AuVerdict::Inject {
            l1: L1::new(7, 8, 9),
            scene_refresh: false,
            shot: 41,
            class: QualityClass::Approximate,
        };
        assert_eq!(verdict_fields(&approximate), [0, 7, 8, 9, 0, 41, 1, 0, -1]);
    }

    // DV8.5: the look of a manifest's shot for a delivered CM v2.9 RPU.

    /// [`fixture::manifest_81_look`] with each shot's L1 `[min, avg, max]` and the signed L3 average
    /// of its look, through the strict parser. The look's L3 minimum and maximum are far from 0.
    fn lift_manifest(shots: [([u16; 3], i16); 2]) -> PlaybackManifest {
        let mut manifest = fixture::manifest_81_look();
        let look = manifest.look.as_mut().unwrap();
        for (index, ([min, avg, max], l3_avg)) in shots.into_iter().enumerate() {
            manifest.shots[index].l1 = L1::new(min, avg, max);
            look.shots[index].l3 = Some(L3Offsets::from_signed(633, l3_avg, -1300).unwrap());
        }
        let json = serde_json::to_string(&manifest.to_json().unwrap()).unwrap();
        PlaybackManifest::parse(&json).unwrap()
    }

    /// CM v2.9 8.1 RPUs as a Dolby Vision track delivers them, both variants of each `l1`.
    fn delivered(handles: &Handles, cm: i32, l1s: &[[u16; 3]]) -> Vec<Vec<u8>> {
        let params = api::params(81, 0, cm, cm, None, None, Some(&[0, 0, 276, 276])).unwrap();
        let builder = api::create(handles, &params).unwrap();
        let nals = l1s
            .iter()
            .flat_map(|l1| {
                let [min, avg, max] = l1.map(i32::from);
                let nals = api::render_shot(handles, builder, min, avg, max).unwrap();
                [nals.scene_refresh, nals.no_refresh]
            })
            .collect();
        api::release(handles, builder).unwrap();
        nals
    }

    /// `(min, max, avg)` offsets of the RPU's L3.
    fn l3_of(nal: &[u8]) -> (u16, u16, u16) {
        let rpu = dolby_vision::rpu::dovi_rpu::DoviRpu::parse_unspec62_nalu(nal).unwrap();
        match rpu.vdr_dm_data.unwrap().get_block(3) {
            Some(ExtMetadataBlock::Level3(l3)) => {
                (l3.min_pq_offset, l3.max_pq_offset, l3.avg_pq_offset)
            }
            other => panic!("no L3: {other:?}"),
        }
    }

    #[test]
    fn a_shots_lift_is_the_looks_average_target_minus_the_measured_mean() {
        // (L1, the look's L3 average, the lift). mkvdovi writes the L3 average as its target
        // minus the average the generator writes (the clamped L1: floor 819 under V29, at most
        // max - 1). The targets come from mkvdovi's own table (hdr-analyze
        // mkvdovi/src/look/tests.rs, avg_target) and from the hdr10_81_look fixture's first shot.
        let cases: [([u16; 3], i16, u16); 8] = [
            // Below 819, where the generator writes 819.
            ([0, 0, 3000], -224, 595),   // target 595
            ([5, 450, 3000], 5, 374),    // target 824
            ([645, 709, 781], 138, 248), // target 957; the maximum clamps up to 2081
            // Between 819 and 1214.
            ([5, 1050, 3000], 80, 80), // target 1130
            ([5, 1213, 3000], 1, 1),   // target 1214
            // From 1214 up the target is m itself: no lift.
            ([5, 1214, 3000], 0, 0),
            ([5, 2000, 3000], 0, 0),
            // m at its maximum: the generator writes max - 1, the target is 4095.
            ([5, 4095, 4095], 1, 0),
        ];
        for pair in cases.chunks(2) {
            let manifest = lift_manifest([(pair[0].0, pair[0].1), (pair[1].0, pair[1].1)]);
            for (shot, (l1, _, lift)) in pair.iter().enumerate() {
                let look = shot_look(&manifest, shot).unwrap();
                let target = l1[1] + *lift; // m plus its lift, by the definition of the lift
                let amount = *lift;
                assert_eq!(look.lift, Some(Lift { amount, target }), "L1 {l1:?}");
                let trims = &manifest.look.as_ref().unwrap().shots[shot];
                assert_eq!((look.l8, look.l2), (&trims.l8[..], &trims.l2[..]));
            }
        }
    }

    #[test]
    fn the_lift_is_never_negative_and_needs_the_looks_l3() {
        // A look whose L3 average sits below the written average gives no lift, not a negative one.
        let manifest = lift_manifest([([5, 2000, 3000], -100), ([5, 1500, 3000], -1500)]);
        for shot in 0..2 {
            assert_eq!(shot_look(&manifest, shot).unwrap().lift.unwrap().amount, 0);
        }
        // The test manifest's look: L1 averages 1000 and 1500, L3 averages +150 and -20.
        let manifest = fixture::manifest_81_look();
        let lifts: Vec<_> = (0..2)
            .map(|shot| shot_look(&manifest, shot).unwrap().lift.unwrap())
            .map(|lift| (lift.amount, lift.target))
            .collect();
        assert_eq!(lifts, [(150, 1150), (0, 1480)]);
        assert!(shot_look(&manifest, 2).is_none());

        // No look: nothing; a look without L3: its L8 and L2, no lift.
        let plain = fixture::manifest_81();
        let none = shot_look(&plain, 1).unwrap();
        assert_eq!((none.lift, none.l8.len(), none.l2.len()), (None, 0, 0));
        assert!(shot_look(&plain, 2).is_none());
        let mut no_l3 = fixture::manifest_81_look();
        for trims in &mut no_l3.look.as_mut().unwrap().shots {
            trims.l3 = None;
        }
        let no_l3 =
            PlaybackManifest::parse(&serde_json::to_string(&no_l3.to_json().unwrap()).unwrap())
                .unwrap();
        let look = shot_look(&no_l3, 0).unwrap();
        assert_eq!((look.lift, look.l8.len(), look.l2.len()), (None, 2, 1));
    }

    #[test]
    fn a_manifests_shot_upgrades_a_delivered_rpu_with_its_look() {
        let handles = Handles::new();
        // Shot 0 aims at 1150, 150 above its mean of 1000: the first RPU's average is 1000, the
        // others' are past the target.
        let nals = delivered(&handles, 29, &[SHOT_L1[0], SHOT_L1[1], [0, 2000, 2100]]);
        let manifest = parse(&handles, &fixture::json_81_look()).unwrap();
        let reference = fixture::manifest_81_look();
        for (index, nal) in nals.iter().enumerate() {
            for shot in 0..2 {
                for l8_from_l2 in 0..=3 {
                    let look = shot_look(&reference, shot).unwrap();
                    let expected =
                        cm_upgrade::upgrade_cm_v40_look(nal, -1, l8_from_l2, &look).unwrap();
                    let upgraded =
                        upgrade_cm_v40_look(&handles, manifest, shot as i32, nal, -1, l8_from_l2)
                            .unwrap();
                    assert_eq!(upgraded, expected, "RPU {index}, shot {shot}");
                    let upgraded = upgraded.unwrap();
                    let (min, max, avg) = l3_of(&upgraded.nal);
                    assert_eq!((min, max), (2048, 2048), "the look's are -40 and -300");
                    let lifted = shot == 0 && index < 2;
                    assert_eq!(avg, if lifted { 2198 } else { 2048 }, "RPU {index}");
                    assert!(!upgraded.overshoot, "RPU {index}");
                }
            }
        }

        // A shot with a mean of 2000 aims at 2150: past the maximum of 2100 of the last RPU.
        let bright = lift_manifest([([0, 2000, 3000], 150), (SHOT_L1[1], 0)]);
        let bright = serde_json::to_vec(&bright.to_json().unwrap()).unwrap();
        let bright = parse(&handles, &bright).unwrap();
        for (index, overshoot) in [(0, false), (4, true)] {
            let upgraded = upgrade_cm_v40_look(&handles, bright, 0, &nals[index], -1, 0);
            assert_eq!(upgraded.unwrap().unwrap().overshoot, overshoot);
        }

        // Without a look, every shot gives the plain upgrade's bytes.
        let plain = parse(&handles, &fixture::json_81()).unwrap();
        for nal in &nals {
            for shot in 0..2 {
                for (primaries, l8_from_l2) in [(-1, 0), (0, 1), (1, 2), (2, 3)] {
                    let upgraded =
                        upgrade_cm_v40_look(&handles, plain, shot, nal, primaries, l8_from_l2);
                    let bytes = cm_upgrade::upgrade_cm_v40(nal, primaries, l8_from_l2).unwrap();
                    let upgraded = upgraded.unwrap().unwrap();
                    assert_eq!(Some(upgraded.nal), bytes);
                    assert!(!upgraded.overshoot);
                }
            }
        }

        // CM v4.0 stays; an RPU that does not parse is code 23.
        let cm_v40 = delivered(&handles, 40, &[SHOT_L1[0]]);
        let kept = upgrade_cm_v40_look(&handles, manifest, 0, &cm_v40[0], -1, 3);
        assert_eq!(kept.unwrap(), None);
        let nal = &nals[0];
        assert_eq!(
            code(upgrade_cm_v40_look(
                &handles,
                manifest,
                0,
                &[0x7C, 0x01, 0x19],
                -1,
                0
            )),
            api::RPU_REWRITE
        );
        // Bad choices and a negative shot are code 20 before the handle is looked up, a shot
        // past the last is code 20, and a handle that is not a manifest is code 21.
        let unknown = 1 << 40;
        for (shot, primaries, l8_from_l2) in [(-1, -1, 0), (0, 3, 0), (0, -1, 4)] {
            assert_eq!(
                code(upgrade_cm_v40_look(
                    &handles, unknown, shot, nal, primaries, l8_from_l2
                )),
                BAD_ARGUMENT
            );
        }
        assert_eq!(
            code(upgrade_cm_v40_look(&handles, manifest, 2, nal, -1, 0)),
            BAD_ARGUMENT
        );
        let builder = create_builder(&handles, manifest).unwrap();
        let matcher = create_matcher(&handles, manifest).unwrap();
        for handle in [unknown, builder, matcher] {
            assert_eq!(
                code(upgrade_cm_v40_look(&handles, handle, 0, nal, -1, 0)),
                UNKNOWN_HANDLE
            );
        }
        for handle in [bright, builder, matcher, manifest, plain] {
            api::release(&handles, handle).unwrap();
        }
        assert_eq!(
            code(upgrade_cm_v40_look(&handles, manifest, 0, nal, -1, 0)),
            UNKNOWN_HANDLE
        );
        assert_eq!(handles.len(), 0);
    }
}
