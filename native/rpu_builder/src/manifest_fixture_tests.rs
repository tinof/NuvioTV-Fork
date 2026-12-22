//! The HDR10 → 8.1 playback manifest fixture of ROADMAP DV4.10 (`app/src/test/resources/dv_manifest/
//! hdr10_81/`, see its README) through the real parser, matcher and builder at this crate's pin:
//! every AU of the clip, as Matroska stores it, gets an RPU equal to `mkvdovi`'s 8.1 output for the
//! same clip. The verdicts go to `hdr10_81.verdicts.txt`, which the JVM extractor test
//! (`MatroskaRpuInjectionTest`) replays without the library; `NUVIO_WRITE_FIXTURES=1` rewrites it.
//!
//! DV4.14: `dv_manifest/hdr10_81_look/` is the same clip's manifest with `--look auto`, and every AU
//! gets `mkvdovi --look auto`'s RPU through `nativeRenderManifestShot`. DV8.5: its shots give a
//! delivered CM v2.9 RPU the lift mkvdovi's look aims at.
//!
//! DV4.15: Profile 8.4 manifests with a look, for both HLG composers. mkvdovi writes none yet, so
//! they are built here: a clip of three shots whose expected blocks are written out by hand.

use std::path::PathBuf;

use dolby_vision::rpu::dovi_rpu::DoviRpu;
use dolby_vision::rpu::extension_metadata::blocks::ExtMetadataBlock;
use dovi84_composer::{mappings_equal, Composer};
use dovi_rpu_builder::manifest::ManifestShot;
use dovi_rpu_builder::{static_84_params, L1};
use serde_json::{json, Value};

use crate::api::{self, Handles};
use crate::manifest::{self, fixture, FALLBACK, INJECT, REJECTED, VERDICT_LEN};

pub(crate) const NAME: &str = "hdr10_81";
/// The same clip with mkvdovi's `--look auto` (DV4.14); its AUs are [`NAME`]'s.
pub(crate) const LOOK: &str = "hdr10_81_look";
const MANIFEST: i32 = 8;
const VERDICTS_HEADER: &str = "# pts size kind min avg max refresh shot";

fn path_of(name: &str, suffix: &str) -> PathBuf {
    PathBuf::from(env!("CARGO_MANIFEST_DIR"))
        .join("../../app/src/test/resources/dv_manifest")
        .join(name)
        .join(format!("{name}.{suffix}"))
}

fn path(suffix: &str) -> PathBuf {
    path_of(NAME, suffix)
}

pub(crate) fn read_of(name: &str, suffix: &str) -> Vec<u8> {
    let path = path_of(name, suffix);
    std::fs::read(&path).unwrap_or_else(|error| panic!("{}: {error}", path.display()))
}

fn read(suffix: &str) -> Vec<u8> {
    read_of(NAME, suffix)
}

fn manifest_json() -> Value {
    serde_json::from_slice(&read("dvmanifest.json")).unwrap()
}

/// The records of an `RPU.bin`, in its order: each NAL after its start code, without the 2-byte
/// header. A NAL never holds `00 00 00 01` (emulation prevention), so the start codes split it.
fn records(bin: &[u8]) -> Vec<&[u8]> {
    const START: [u8; 4] = [0, 0, 0, 1];
    let mut starts = Vec::new();
    let mut i = 0;
    while i + START.len() <= bin.len() {
        if bin[i..i + START.len()] == START {
            starts.push(i + START.len());
            i += START.len();
        } else {
            i += 1;
        }
    }
    assert_eq!(
        starts.first(),
        Some(&START.len()),
        "RPU.bin starts with a start code"
    );
    starts
        .iter()
        .enumerate()
        .map(|(n, &start)| {
            let end = starts
                .get(n + 1)
                .map_or(bin.len(), |&next| next - START.len());
            &bin[start..end]
        })
        .collect()
}

/// `(pts, size)` of every AU in decode order, from the manifest's `aus`.
pub(crate) fn au_table(manifest: &Value) -> Vec<(i64, usize)> {
    let aus = &manifest["aus"];
    let mut pts = aus["pts_first"].as_i64().unwrap();
    let deltas = aus["pts_delta"].as_array().unwrap();
    let sizes = aus["size"].as_array().unwrap();
    assert_eq!(deltas.len() + 1, sizes.len());
    let mut table = Vec::with_capacity(sizes.len());
    for (index, size) in sizes.iter().enumerate() {
        if index > 0 {
            pts += deltas[index - 1].as_i64().unwrap();
        }
        table.push((pts, size.as_u64().unwrap() as usize));
    }
    table
}

/// The AUs of `aus.bin`, split by the table's sizes.
pub(crate) fn au_bytes<'a>(bin: &'a [u8], table: &[(i64, usize)]) -> Vec<&'a [u8]> {
    let mut offset = 0;
    let aus = table
        .iter()
        .map(|&(_, size)| {
            let au = &bin[offset..offset + size];
            offset += size;
            au
        })
        .collect();
    assert_eq!(offset, bin.len(), "aus.bin holds exactly the table's AUs");
    aus
}

/// One verdict as a `verdicts.txt` line.
fn line(pts: i64, size: usize, verdict: &[i64; VERDICT_LEN]) -> String {
    let kind = match verdict[0] {
        INJECT => "inject",
        FALLBACK => "fallback",
        REJECTED => "rejected",
        other => panic!("verdict kind {other}"),
    };
    let [_, min, avg, max, refresh, shot, ..] = *verdict;
    format!("{pts} {size} {kind} {min} {avg} {max} {refresh} {shot}")
}

#[test]
fn manifest_fixture_is_an_8_1_manifest_for_a_pq_track_only() {
    let handles = Handles::new();
    let handle = manifest::parse(&handles, &read("dvmanifest.json")).unwrap();
    manifest::check_profile_81(&handles, handle).unwrap();
    for composer in 0..=2 {
        let refused = manifest::check_composer(&handles, handle, composer).unwrap_err();
        assert_eq!(refused.code(), MANIFEST, "composer {composer}");
    }
    let json = manifest_json();
    assert_eq!(json["rpu"]["profile"], "8.1");
    assert_eq!(json["analysis"]["luminance_mapping"], "pq");
    api::release(&handles, handle).unwrap();
}

#[test]
fn manifest_fixture_every_au_gets_mkvdovis_rpu() {
    let json = manifest_json();
    let table = au_table(&json);
    let bin = read("aus.bin");
    let aus = au_bytes(&bin, &table);
    let rpu_bin = read("mkvdovi.RPU.bin");
    let records = records(&rpu_bin);
    assert_eq!(records.len(), table.len(), "one mkvdovi RPU per picture");
    let mut by_pts: Vec<i64> = table.iter().map(|&(pts, _)| pts).collect();
    by_pts.sort_unstable();

    let handles = Handles::new();
    let handle = manifest::parse(&handles, &read("dvmanifest.json")).unwrap();
    let matcher = manifest::create_matcher(&handles, handle).unwrap();
    let builder = manifest::create_builder(&handles, handle).unwrap();
    let mut lines = vec![VERDICTS_HEADER.to_string()];
    for (index, (&(pts, size), au)) in table.iter().zip(&aus).enumerate() {
        let verdict = manifest::next(&handles, matcher, pts, au, false).unwrap();
        lines.push(line(pts, size, &verdict));
        assert_eq!(verdict[0], INJECT, "AU {index}: {verdict:?}");
        let [_, min, avg, max, refresh, shot, ..] = verdict.map(|value| value as i32);
        let nals = api::render_shot(&handles, builder, min, avg, max).unwrap();
        // DV4.14: without a look, the manifest's shot is the L1-only shot.
        let manifest_shot =
            api::render_manifest_shot(&handles, builder, shot, min, avg, max).unwrap();
        assert_eq!(manifest_shot, nals, "AU {index}: shot {shot}");
        let written = if refresh == 1 {
            &nals.scene_refresh
        } else {
            &nals.no_refresh
        };
        let rank = by_pts.binary_search(&pts).unwrap();
        let mut expected = vec![0x7C, 0x01];
        expected.extend_from_slice(records[rank]);
        assert!(
            *written == expected,
            "AU {index} (pts {pts}, picture {rank}) differs from mkvdovi's RPU"
        );
    }
    let text = lines.join("\n") + "\n";
    if std::env::var("NUVIO_WRITE_FIXTURES").as_deref() == Ok("1") {
        std::fs::write(path("verdicts.txt"), &text).unwrap();
    }
    let committed = String::from_utf8(read("verdicts.txt")).unwrap();
    assert_eq!(
        committed, text,
        "verdicts.txt is not the matcher's; NUVIO_WRITE_FIXTURES=1 rewrites it"
    );
    for handle in [matcher, builder, handle] {
        api::release(&handles, handle).unwrap();
    }
    assert_eq!(handles.len(), 0);
}

#[test]
fn look_manifest_fixture_every_au_gets_mkvdovis_look_rpu() {
    let json: Value = serde_json::from_slice(&read_of(LOOK, "dvmanifest.json")).unwrap();
    assert_eq!(json["look"]["name"], "auto", "the fixture carries a look");
    let table = au_table(&json);
    assert_eq!(
        table,
        au_table(&manifest_json()),
        "the clip's AUs are hdr10_81's"
    );
    let bin = read("aus.bin");
    let aus = au_bytes(&bin, &table);
    let rpu_bin = read_of(LOOK, "mkvdovi.RPU.bin");
    let records = records(&rpu_bin);
    assert_eq!(records.len(), table.len(), "one mkvdovi RPU per picture");
    let mut by_pts: Vec<i64> = table.iter().map(|&(pts, _)| pts).collect();
    by_pts.sort_unstable();

    let handles = Handles::new();
    let handle = manifest::parse(&handles, &read_of(LOOK, "dvmanifest.json")).unwrap();
    manifest::check_profile_81(&handles, handle).unwrap();
    assert_eq!(
        manifest::look_name(&handles, handle).unwrap().as_deref(),
        Some("auto")
    );
    let matcher = manifest::create_matcher(&handles, handle).unwrap();
    let builder = manifest::create_builder(&handles, handle).unwrap();
    // The builder keeps the look after the manifest's handle is gone, as the player's session may.
    api::release(&handles, handle).unwrap();
    let mut lines = vec![VERDICTS_HEADER.to_string()];
    let mut graded = 0;
    for (index, (&(pts, size), au)) in table.iter().zip(&aus).enumerate() {
        let verdict = manifest::next(&handles, matcher, pts, au, false).unwrap();
        lines.push(line(pts, size, &verdict));
        assert_eq!(verdict[0], INJECT, "AU {index}: {verdict:?}");
        let [_, min, avg, max, refresh, shot, ..] = verdict.map(|value| value as i32);
        let nals = api::render_manifest_shot(&handles, builder, shot, min, avg, max).unwrap();
        let l1_only = api::render_shot(&handles, builder, min, avg, max).unwrap();
        let (written, plain) = if refresh == 1 {
            (&nals.scene_refresh, &l1_only.scene_refresh)
        } else {
            (&nals.no_refresh, &l1_only.no_refresh)
        };
        let rank = by_pts.binary_search(&pts).unwrap();
        let mut expected = vec![0x7C, 0x01];
        expected.extend_from_slice(records[rank]);
        assert!(
            *written == expected,
            "AU {index} (pts {pts}, picture {rank}) differs from mkvdovi's look RPU"
        );
        if written != plain {
            graded += 1;
        }
    }
    assert_eq!(graded, table.len(), "the look changes every AU's RPU");
    // Same shots and AUs as hdr10_81, so the JVM test's replay of its verdicts holds here too.
    let committed = String::from_utf8(read("verdicts.txt")).unwrap();
    assert_eq!(committed, lines.join("\n") + "\n");
    for handle in [matcher, builder] {
        api::release(&handles, handle).unwrap();
    }
    assert_eq!(handles.len(), 0);
}

/// DV8.5, DV8.9: mkvdovi's `--look auto` manifest gives a delivered CM v2.9 RPU the lift its first
/// shot needs. The written 819 plus the look's L3 average 138 is mkvdovi's average target 957, 248
/// above the measured 709. The RPU's average is 900, so 57 are left. The second shot (mean 3046)
/// gets none.
#[test]
fn look_manifest_fixture_lifts_a_cm_v29_rpu_by_its_shot() {
    let text = read_of(LOOK, "dvmanifest.json");
    let json: Value = serde_json::from_slice(&text).unwrap();
    assert_eq!(json["shots"]["avg"], serde_json::json!([709, 3046]));
    assert_eq!(
        json["look"]["shots"]["l3"]["avg"],
        serde_json::json!([138, 0])
    );
    let parsed =
        dovi_rpu_builder::manifest::PlaybackManifest::parse(std::str::from_utf8(&text).unwrap())
            .unwrap();
    let lifts: Vec<_> = (0..2)
        .map(|shot| manifest::shot_look(&parsed, shot).unwrap().lift.unwrap())
        .map(|lift| (lift.amount, lift.target))
        .collect();
    assert_eq!(lifts, [(248, 957), (0, 3046)]);

    let handles = Handles::new();
    let handle = manifest::parse(&handles, &text).unwrap();
    let params = api::params(81, 0, 29, 29, None, None, None).unwrap();
    let builder = api::create(&handles, &params).unwrap();
    let nal = api::render_shot(&handles, builder, 0, 900, 2800)
        .unwrap()
        .scene_refresh;
    for (shot, avg_offset) in [(0, 2048 + 57), (1, 2048)] {
        let upgraded = manifest::upgrade_cm_v40_look(&handles, handle, shot, &nal, -1, 1)
            .unwrap()
            .unwrap();
        assert!(!upgraded.overshoot);
        let rpu = dolby_vision::rpu::dovi_rpu::DoviRpu::parse_unspec62_nalu(&upgraded.nal).unwrap();
        let dm = rpu.vdr_dm_data.unwrap();
        let mut l3 = None;
        let mut l8 = Vec::new();
        for block in dm.level_blocks_iter(3).chain(dm.level_blocks_iter(8)) {
            match block {
                ExtMetadataBlock::Level3(b) => {
                    l3 = Some((b.min_pq_offset, b.max_pq_offset, b.avg_pq_offset))
                }
                ExtMetadataBlock::Level8(b) => {
                    l8.push((b.target_display_index, b.trim_power, b.trim_saturation_gain))
                }
                _ => {}
            }
        }
        // The look's L3 minimum and maximum (633 and -1300) are not written.
        assert_eq!(l3, Some((2048, 2048, avg_offset)), "shot {shot}");
        // This RPU has no L2, so the 100-nit L8 is the look's alone; the 600-nit one as carried.
        assert_eq!(l8, [(1, 1853, 2171), (27, 2048, 2171)], "shot {shot}");
    }
    for handle in [builder, handle] {
        api::release(&handles, handle).unwrap();
    }
}

#[test]
fn manifest_fixture_a_changed_irap_is_rejected() {
    // The JVM test's stand-in rejects an AU whose bytes differ from aus.bin; the library does too.
    let json = manifest_json();
    let table = au_table(&json);
    let bin = read("aus.bin");
    let mut first = au_bytes(&bin, &table)[0].to_vec();
    let last = first.len() - 1;
    first[last] ^= 0x01;
    let handles = Handles::new();
    let handle = manifest::parse(&handles, &read("dvmanifest.json")).unwrap();
    let matcher = manifest::create_matcher(&handles, handle).unwrap();
    let verdict = manifest::next(&handles, matcher, table[0].0, &first, false).unwrap();
    assert_eq!(
        verdict,
        [REJECTED, 0, 0, 0, 0, 0, 0, 3, 0],
        "a CRC mismatch on AU 0"
    );
}

/// The composers an HLG manifest can name, with the player's value for each (`api::composer`).
const HLG_COMPOSERS: [(Composer, i32); 2] = [(Composer::Preset, 0), (Composer::Bt2100V1, 1)];

/// The measured L1 of each shot of [`hlg_json`] (min, avg, max) and what its RPU carries: the
/// generator's clamp keeps min at most 12, avg at least 819 and max at least 2081.
const HLG_MEASURED: [[u16; 3]; 3] = [[0, 0, 0], [5, 1000, 3000], [20, 1500, 3500]];
const HLG_WRITTEN: [[u16; 3]; 3] = [[0, 819, 2081], [5, 1000, 3000], [12, 1500, 3500]];

/// `(shot, scene refresh)` of each AU in decode order, `None` for the AU without a picture. The
/// AUs are `fixture::PTS`'s, shown in the order 0 2 3 1 5 7 6 of their decode indices, and the
/// shots start at pictures 0 (black), 2 and 4. AU 1 is decoded before the pictures it follows, so
/// shot 1 begins with AU 1 in decode order but refreshes on AU 3, its first picture shown.
const HLG_AUS: [Option<(usize, bool)>; 8] = [
    Some((0, true)),
    Some((1, false)),
    Some((0, false)),
    Some((1, true)),
    None,
    Some((2, true)),
    Some((2, false)),
    Some((2, false)),
];

const NEUTRAL_TRIM: [i32; 6] = [2048; 6];
/// The L2 targets every RPU of a manifest carries: 100, 600 and 1000 nits.
const L2_TARGETS: [u16; 3] = [2081, 2851, 3079];

/// An 8.4 manifest of the black, dark and bright shots above, as JSON, with `look` as its key.
pub(crate) fn hlg_json(composer: Composer, look: Option<Value>) -> Vec<u8> {
    let mut manifest = fixture::manifest();
    manifest.rpu = static_84_params(composer.into());
    manifest.analysis.insert(
        "luminance_mapping".into(),
        json!(composer.luminance_mapping()),
    );
    manifest.shots = [0, 2, 4]
        .into_iter()
        .zip(HLG_MEASURED)
        .map(|(start, [min, avg, max])| ManifestShot {
            start,
            l1: L1::new(min, avg, max),
        })
        .collect();
    let mut value = manifest.to_json().unwrap();
    assert_eq!(value["rpu"]["profile"], "8.4");
    if let Some(look) = look {
        value["look"] = look;
    }
    serde_json::to_vec(&value).unwrap()
}

/// An L3 on every shot and nothing else; the black shot's is neutral.
pub(crate) fn l3_look() -> Value {
    json!({"name": "l3", "shots": {
        "l3": {"min": [0, -40, 10], "avg": [0, 150, -20], "max": [0, -300, 30]},
        "l8": [],
        "l2": []
    }})
}

/// The 100-nit L8 with its compatibility L2, neutral on the black shot. Every field of a graded
/// shot has its own value, so swapped fields, shots or levels show.
pub(crate) fn l8_look() -> Value {
    json!({"name": "file:0123456789ab", "shots": {
        "l3": null,
        "l8": [{"target_display_index": 1,
            "slope": [2048, 2060, 2070], "offset": [2048, 2030, 2040],
            "power": [2048, 1853, 1900], "chroma_weight": [2048, 2055, 2065],
            "saturation_gain": [2048, 2171, 2100], "ms_weight": [2048, 2000, 2010]}],
        "l2": [{"target_max_pq": 2081,
            "slope": [2048, 2061, 2071], "offset": [2048, 2031, 2041],
            "power": [2048, 1854, 1901], "chroma_weight": [2048, 2056, 2066],
            "saturation_gain": [2048, 2172, 2101], "ms_weight": [2048, 2001, 2011]}]
    }})
}

/// The blocks a look can change, as an RPU carries them. A trim is `[slope, offset, power, chroma
/// weight, saturation gain, ms weight]`.
#[derive(Debug, PartialEq)]
struct ShotBlocks {
    l1: Vec<[u16; 3]>,
    /// 12-bit codes (2048 is no offset), min, avg, max.
    l3: Vec<[u16; 3]>,
    /// `(target_display_index, trim)`.
    l8: Vec<(u8, [i32; 6])>,
    /// `(target_max_pq, trim)`, by target.
    l2: Vec<(u16, [i32; 6])>,
}

impl ShotBlocks {
    fn of(rpu: &DoviRpu) -> Self {
        let dm = rpu.vdr_dm_data.as_ref().unwrap();
        let mut blocks = Self {
            l1: Vec::new(),
            l3: Vec::new(),
            l8: Vec::new(),
            l2: Vec::new(),
        };
        for block in [1, 2, 3, 8]
            .into_iter()
            .flat_map(|level| dm.level_blocks_iter(level))
        {
            match block {
                ExtMetadataBlock::Level1(b) => blocks.l1.push([b.min_pq, b.avg_pq, b.max_pq]),
                ExtMetadataBlock::Level3(b) => {
                    blocks
                        .l3
                        .push([b.min_pq_offset, b.avg_pq_offset, b.max_pq_offset])
                }
                ExtMetadataBlock::Level8(b) => blocks.l8.push((
                    b.target_display_index,
                    [
                        b.trim_slope,
                        b.trim_offset,
                        b.trim_power,
                        b.trim_chroma_weight,
                        b.trim_saturation_gain,
                        b.ms_weight,
                    ]
                    .map(i32::from),
                )),
                ExtMetadataBlock::Level2(b) => blocks.l2.push((
                    b.target_max_pq,
                    [
                        i32::from(b.trim_slope),
                        i32::from(b.trim_offset),
                        i32::from(b.trim_power),
                        i32::from(b.trim_chroma_weight),
                        i32::from(b.trim_saturation_gain),
                        i32::from(b.ms_weight),
                    ],
                )),
                other => panic!("level {}", other.level()),
            }
        }
        blocks.l2.sort_unstable_by_key(|&(target, _)| target);
        blocks
    }

    /// The measured baseline of shot `shot`: its L1, the neutral L3 that every CM v4.0 RPU of the
    /// `dolby_vision` crate carries, and the neutral default L2s.
    fn measured(shot: usize) -> Self {
        Self {
            l1: vec![HLG_WRITTEN[shot]],
            l3: vec![[2048; 3]],
            l8: Vec::new(),
            l2: L2_TARGETS.map(|target| (target, NEUTRAL_TRIM)).to_vec(),
        }
    }
}

/// Reads [`hlg_json`] from its first AU to its last through the parser, the matcher and the
/// builder, and checks every AU: its shot and scene refresh against [`HLG_AUS`], its blocks against
/// `expected`, and everything a look must leave alone against the measured RPU. With the player's
/// look switch off (`render_shot`) the AU gets the static 8.4 builder's bytes for the shot's L1.
/// Returns how many AUs differ from that measured RPU.
fn check_hlg(
    (composer, value): (Composer, i32),
    look: Option<Value>,
    expected: &[ShotBlocks; 3],
) -> usize {
    let handles = Handles::new();
    let name = look
        .as_ref()
        .map(|look| look["name"].as_str().unwrap().to_owned());
    let handle = manifest::parse(&handles, &hlg_json(composer, look)).unwrap();
    assert_eq!(manifest::look_name(&handles, handle).unwrap(), name);
    for other in 0..=2 {
        let checked = manifest::check_composer(&handles, handle, other);
        assert_eq!(
            checked.map_err(|error| error.code()),
            if other == value {
                Ok(())
            } else {
                Err(MANIFEST)
            },
            "composer {other}"
        );
    }
    assert_eq!(
        manifest::check_profile_81(&handles, handle)
            .unwrap_err()
            .code(),
        MANIFEST
    );
    let matcher = manifest::create_matcher(&handles, handle).unwrap();
    let builder = manifest::create_builder(&handles, handle).unwrap();
    let static_84 = api::create_static_84(&handles, value).unwrap();

    let mut graded = 0;
    for (index, au) in HLG_AUS.iter().enumerate() {
        let context = format!("{composer:?}, look {name:?}, AU {index}");
        let verdict = manifest::next(
            &handles,
            matcher,
            fixture::PTS[index],
            &fixture::data(index),
            false,
        )
        .unwrap();
        let Some((shot, refresh)) = *au else {
            assert_eq!(verdict[0], FALLBACK, "{context}");
            continue;
        };
        let [min, avg, max] = HLG_MEASURED[shot].map(i64::from);
        assert_eq!(
            verdict[..6],
            [INJECT, min, avg, max, i64::from(refresh), shot as i64],
            "{context}"
        );
        let [_, min, avg, max, refresh, shot_arg, ..] = verdict.map(|value| value as i32);
        let written =
            api::render_manifest_shot(&handles, builder, shot_arg, min, avg, max).unwrap();
        let measured = api::render_shot(&handles, builder, min, avg, max).unwrap();
        assert_eq!(
            measured,
            api::render_shot(&handles, static_84, min, avg, max).unwrap(),
            "{context}: the switch off writes the measured RPU"
        );
        let (written, measured) = if refresh == 1 {
            (written.scene_refresh, measured.scene_refresh)
        } else {
            (written.no_refresh, measured.no_refresh)
        };
        graded += usize::from(written != measured);

        let [written, measured] =
            [written, measured].map(|nal| DoviRpu::parse_unspec62_nalu(&nal).unwrap());
        assert_eq!(ShotBlocks::of(&written), expected[shot], "{context}");
        assert_eq!(
            ShotBlocks::of(&measured),
            ShotBlocks::measured(shot),
            "{context}"
        );
        for rpu in [&written, &measured] {
            assert_eq!(rpu.dovi_profile, 8, "{context}");
            assert!(
                mappings_equal(
                    rpu.rpu_data_mapping.as_ref().unwrap(),
                    &composer.rpu_data_mapping()
                ),
                "{context}: the composer's curves"
            );
            let dm = rpu.vdr_dm_data.as_ref().unwrap();
            assert_eq!(dm.scene_refresh_flag, refresh as u64, "{context}");
            assert_eq!((dm.source_min_pq, dm.source_max_pq), (62, 3079));
        }
        // The crate's blocks have no `PartialEq`; their `Debug` text holds every field.
        let [written, measured] = [&written, &measured].map(|rpu| {
            let dm = rpu.vdr_dm_data.as_ref().unwrap();
            [4, 5, 6, 9, 10, 11, 254]
                .map(|level| format!("{:?}", dm.level_blocks_iter(level).collect::<Vec<_>>()))
        });
        assert_eq!(written, measured, "{context}: the other levels");
    }
    for handle in [static_84, builder, matcher, handle] {
        api::release(&handles, handle).unwrap();
    }
    assert_eq!(handles.len(), 0);
    graded
}

#[test]
fn hlg_manifest_without_a_look_writes_the_measured_baseline() {
    for composer in HLG_COMPOSERS {
        let graded = check_hlg(composer, None, &[0, 1, 2].map(ShotBlocks::measured));
        assert_eq!(graded, 0, "{composer:?}");
    }
}

#[test]
fn hlg_manifest_with_an_l3_look_writes_each_shots_offsets() {
    let offsets = [[2048, 2048, 2048], [2008, 2198, 1748], [2058, 2028, 2078]];
    let expected = [0, 1, 2].map(|shot| ShotBlocks {
        l3: vec![offsets[shot]],
        ..ShotBlocks::measured(shot)
    });
    for composer in HLG_COMPOSERS {
        // The black shot's neutral L3 is the baseline's, so only the five other pictures differ.
        assert_eq!(check_hlg(composer, Some(l3_look()), &expected), 5);
    }
}

#[test]
fn hlg_manifest_with_an_l8_look_writes_each_shots_trims_and_compatibility_l2() {
    let l8 = [
        NEUTRAL_TRIM,
        [2060, 2030, 1853, 2055, 2171, 2000],
        [2070, 2040, 1900, 2065, 2100, 2010],
    ];
    let l2 = [
        NEUTRAL_TRIM,
        [2061, 2031, 1854, 2056, 2172, 2001],
        [2071, 2041, 1901, 2066, 2101, 2011],
    ];
    let expected = [0, 1, 2].map(|shot| ShotBlocks {
        l8: vec![(1, l8[shot])],
        // The look's 100-nit L2 replaces the default one; the other targets stay neutral.
        l2: vec![(2081, l2[shot]), (2851, NEUTRAL_TRIM), (3079, NEUTRAL_TRIM)],
        ..ShotBlocks::measured(shot)
    });
    for composer in HLG_COMPOSERS {
        // The baseline has no L8, so the black shot's neutral one changes its RPUs too.
        assert_eq!(check_hlg(composer, Some(l8_look()), &expected), 7);
    }
}

/// The reader's one restriction a producer of 8.4 looks meets: every shot carries the same blocks,
/// so an ungraded shot such as black needs neutral values, not a gap.
#[test]
fn hlg_look_needs_a_value_for_every_shot() {
    let handles = Handles::new();
    for (composer, _) in HLG_COMPOSERS {
        for (look, column) in [
            (l3_look(), "/shots/l3/avg"),
            (l8_look(), "/shots/l8/0/power"),
            (l8_look(), "/shots/l2/0/power"),
        ] {
            let column_of = |edit: fn(&mut Vec<Value>)| {
                let mut look = look.clone();
                edit(look.pointer_mut(column).unwrap().as_array_mut().unwrap());
                manifest::parse(&handles, &hlg_json(composer, Some(look)))
            };
            for refused in [
                column_of(|values| values[0] = Value::Null),
                column_of(|values| drop(values.remove(0))),
            ] {
                assert_eq!(refused.unwrap_err().code(), MANIFEST, "{column}");
            }
            let accepted = column_of(|_| ()).unwrap();
            api::release(&handles, accepted).unwrap();
        }
    }
    assert_eq!(handles.len(), 0);
}
