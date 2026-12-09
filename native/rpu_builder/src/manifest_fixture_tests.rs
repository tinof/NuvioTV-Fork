//! The HDR10 → 8.1 playback manifest fixture of ROADMAP DV4.10 (`app/src/test/resources/dv_manifest/
//! hdr10_81/`, see its README) through the real parser, matcher and builder at this crate's pin:
//! every AU of the clip, as Matroska stores it, gets an RPU equal to `mkvdovi`'s 8.1 output for the
//! same clip. The verdicts go to `hdr10_81.verdicts.txt`, which the JVM extractor test
//! (`MatroskaRpuInjectionTest`) replays without the library; `NUVIO_WRITE_FIXTURES=1` rewrites it.
//!
//! DV4.14: `dv_manifest/hdr10_81_look/` is the same clip's manifest with `--look auto`, and every AU
//! gets `mkvdovi --look auto`'s RPU through `nativeRenderManifestShot`. DV8.5: its shots give a
//! delivered CM v2.9 RPU the lift mkvdovi's look aims at.

use std::path::PathBuf;

use dolby_vision::rpu::extension_metadata::blocks::ExtMetadataBlock;
use serde_json::Value;

use crate::api::{self, Handles};
use crate::manifest::{self, FALLBACK, INJECT, REJECTED, VERDICT_LEN};

const NAME: &str = "hdr10_81";
/// The same clip with mkvdovi's `--look auto` (DV4.14); its AUs are [`NAME`]'s.
const LOOK: &str = "hdr10_81_look";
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

fn read_of(name: &str, suffix: &str) -> Vec<u8> {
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
fn au_table(manifest: &Value) -> Vec<(i64, usize)> {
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
fn au_bytes<'a>(bin: &'a [u8], table: &[(i64, usize)]) -> Vec<&'a [u8]> {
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

/// DV8.5: mkvdovi's `--look auto` manifest gives a delivered CM v2.9 RPU the lift its first shot
/// needs: the written 819 plus the look's L3 average 138 minus the measured 709 is 248, which is
/// mkvdovi's average target 957 minus 709. The second shot (mean 3046) gets none.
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
        .map(|shot| manifest::shot_look(&parsed, shot).unwrap().lift)
        .collect();
    assert_eq!(lifts, [Some(248), Some(0)]);

    let handles = Handles::new();
    let handle = manifest::parse(&handles, &text).unwrap();
    let params = api::params(81, 0, 29, 29, None, None, None).unwrap();
    let builder = api::create(&handles, &params).unwrap();
    let nal = api::render_shot(&handles, builder, 0, 900, 2800)
        .unwrap()
        .scene_refresh;
    for (shot, avg_offset) in [(0, 2048 + 248), (1, 2048)] {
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
