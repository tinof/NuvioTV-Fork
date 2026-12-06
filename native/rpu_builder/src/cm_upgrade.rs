//! `nativeUpgradeCmV40`: the CM v4.0 extension for an RPU that carries only CM v2.9 metadata.
//!
//! The RPU the stream delivers is parsed, given a CM v4.0 block set and written again; its
//! header, mapping and every CM v2.9 block (L1, L2, L4, L5, L6) stay as read. The added blocks:
//!
//! | Level | Value |
//! |---|---|
//! | L254 | `dm_mode` 0, `dm_version_index` 2: the display uses its CM v4.0 mapping |
//! | L3 | neutral (2048): the colorist's L1 offsets cannot be derived from the stream |
//! | L9 | the source primaries the caller detected, or P3-D65 (`dovi_tool`'s safe default) |
//! | L11 | cinema, D65 (`dovi_tool`'s safe default) |
//! | L8 | optional: the 100-nit L2 trim copied to the 100-nit target (index 1) |
//!
//! This is `DoviRpu::add_cmv40_safe_default_metadata` (`dovi_tool editor`'s
//! `add_cmv4_default_metadata`) plus the L9 and L8 choices. A display in CM v4.0 mode reads L8
//! and ignores L2, so without the L8 copy the title's L2 trims no longer apply.
//!
//! The L8 copy is split in two because one CM v4.0 title measured on 2026-12-06 (1103 frames,
//! four shots, both L2 and L8 at 100 nits) had `trim_chroma_weight` and `trim_saturation_gain`
//! equal in L2 and L8 in every shot, and slope, offset and power far apart (L2 slope 1373
//! against L8 slope 2017): Dolby's L8 → L2 derivation folds L3 and the curve difference into the
//! luminance trims. Only the 100-nit L2 is copied; that title's 600 and 1000-nit L2 trims are
//! what a CM v4.0 display interpolates by itself from the 100-nit L8.

use dolby_vision::rpu::dovi_rpu::DoviRpu;
use dolby_vision::rpu::extension_metadata::blocks::{
    ExtMetadataBlock, ExtMetadataBlockLevel2, ExtMetadataBlockLevel8, ExtMetadataBlockLevel9,
};
use dolby_vision::rpu::extension_metadata::{CmV40DmData, DmData, WithExtMetadataBlocks};

use crate::api::{bad, Result, WrapperError};

/// `source_primaries`: keep the safe default's P3-D65.
pub const DEFAULT_PRIMARIES: i32 = -1;
/// `l8_from_l2` bit: copy `trim_chroma_weight` and `trim_saturation_gain`.
pub const L8_SATURATION: i32 = 1;
/// `l8_from_l2` bit: copy `trim_slope`, `trim_offset` and `trim_power`.
pub const L8_LUMINANCE: i32 = 2;

/// L2's `target_max_pq` of the 100-nit target, and L8's preset `target_display_index` for it.
const PQ_100_NITS: u16 = 2081;
const TARGET_100_NITS: u8 = 1;
const NEUTRAL: u16 = 2048;

fn rewrite(error: impl std::fmt::Display) -> WrapperError {
    WrapperError::Rpu(error.to_string())
}

/// The 100-nit L8 trim for `l2` under the `l8_from_l2` bits, or `None` when it would be neutral.
fn level8(l2: &ExtMetadataBlockLevel2, l8_from_l2: i32) -> Option<ExtMetadataBlockLevel8> {
    let mut l8 = ExtMetadataBlockLevel8 {
        target_display_index: TARGET_100_NITS,
        ..Default::default()
    };
    if l8_from_l2 & L8_SATURATION != 0 {
        l8.trim_chroma_weight = l2.trim_chroma_weight;
        l8.trim_saturation_gain = l2.trim_saturation_gain;
    }
    if l8_from_l2 & L8_LUMINANCE != 0 {
        l8.trim_slope = l2.trim_slope;
        l8.trim_offset = l2.trim_offset;
        l8.trim_power = l2.trim_power;
    }
    let trims = [
        l8.trim_slope,
        l8.trim_offset,
        l8.trim_power,
        l8.trim_chroma_weight,
        l8.trim_saturation_gain,
    ];
    trims.iter().any(|trim| *trim != NEUTRAL).then_some(l8)
}

/// `nal` (an HEVC UNSPEC62 NAL with its 2-byte header) with the CM v4.0 extension added, as a NAL
/// of the same form; `None` when the RPU stays as it is: it already carries CM v4.0, or it has
/// no display management data.
///
/// - `source_primaries`: L9's index, 0 P3-D65, 1 BT.709, 2 BT.2020, or [`DEFAULT_PRIMARIES`].
/// - `l8_from_l2`: [`L8_SATURATION`] | [`L8_LUMINANCE`], 0 for no L8.
///
/// An unknown argument is code 20; an RPU that does not parse or cannot be written is code 23.
pub fn upgrade_cm_v40(
    nal: &[u8],
    source_primaries: i32,
    l8_from_l2: i32,
) -> Result<Option<Vec<u8>>> {
    if !(DEFAULT_PRIMARIES..=2).contains(&source_primaries) {
        return Err(bad(format!("source primaries {source_primaries}")));
    }
    if !(0..=(L8_SATURATION | L8_LUMINANCE)).contains(&l8_from_l2) {
        return Err(bad(format!("L8 from L2 {l8_from_l2}")));
    }
    let mut rpu = DoviRpu::parse_unspec62_nalu(nal).map_err(rewrite)?;
    let Some(dm) = rpu.vdr_dm_data.as_mut() else {
        return Ok(None);
    };
    if dm.cmv40_metadata.is_some() {
        return Ok(None);
    }

    let mut cmv40 = CmV40DmData::default_safe();
    if source_primaries != DEFAULT_PRIMARIES {
        for block in cmv40.blocks_mut() {
            if let ExtMetadataBlock::Level9(l9) = block {
                *l9 = ExtMetadataBlockLevel9 {
                    source_primary_index: source_primaries as u8,
                    ..ExtMetadataBlockLevel9::default_dci_p3()
                };
            }
        }
    }
    let l8 = dm.level_blocks_iter(2).find_map(|block| match block {
        ExtMetadataBlock::Level2(l2) if l2.target_max_pq == PQ_100_NITS => level8(l2, l8_from_l2),
        _ => None,
    });
    if let Some(l8) = l8 {
        cmv40.blocks_mut().push(ExtMetadataBlock::Level8(l8));
    }
    // Sets the block count and sorts by level, the order a CM v4.0 RPU carries them in.
    cmv40.update_extension_block_info();

    dm.cmv40_metadata = Some(DmData::V40(cmv40));
    // The CRC is computed for the new payload instead of checked against the parsed one.
    rpu.modified = true;
    rpu.write_hevc_unspec62_nalu().map(Some).map_err(rewrite)
}

#[cfg(test)]
mod tests {
    use dolby_vision::rpu::vdr_dm_data::VdrDmData;

    use super::*;
    use crate::api::{self, Handles};

    /// Four 8.1 NALs of two shots (scene refresh and not) as the builder writes them for `cm`.
    fn rendered(cm: i32) -> Vec<Vec<u8>> {
        let handles = Handles::new();
        let level5 = [0, 0, 276, 276];
        let params = api::params(81, 0, cm, cm, None, None, Some(&level5)).unwrap();
        let handle = api::create(&handles, &params).unwrap();
        [(0, 900, 2800), (20, 500, 2000)]
            .into_iter()
            .flat_map(|(min, avg, max)| {
                let nals = api::render_shot(&handles, handle, min, avg, max).unwrap();
                [nals.scene_refresh, nals.no_refresh]
            })
            .collect()
    }

    fn dm(nal: &[u8]) -> VdrDmData {
        DoviRpu::parse_unspec62_nalu(nal)
            .unwrap()
            .vdr_dm_data
            .unwrap()
    }

    fn levels(version: &Option<DmData>) -> Vec<u8> {
        match version {
            Some(DmData::V29(meta)) => meta.blocks_ref().iter().map(|b| b.level()).collect(),
            Some(DmData::V40(meta)) => meta.blocks_ref().iter().map(|b| b.level()).collect(),
            None => Vec::new(),
        }
    }

    /// A CM v2.9 NAL with L2 trims at 100 nits (`trims`: slope, offset, power, chroma weight,
    /// saturation gain) and at 600 nits.
    fn with_l2(trims: [u16; 5]) -> Vec<u8> {
        let mut rpu = DoviRpu::parse_unspec62_nalu(&rendered(29)[0]).unwrap();
        let dm = rpu.vdr_dm_data.as_mut().unwrap();
        let [trim_slope, trim_offset, trim_power, trim_chroma_weight, trim_saturation_gain] = trims;
        let l2 = |target_max_pq: u16, offset: u16| {
            ExtMetadataBlock::Level2(ExtMetadataBlockLevel2 {
                target_max_pq,
                trim_slope: trim_slope + offset,
                trim_offset: trim_offset + offset,
                trim_power: trim_power + offset,
                trim_chroma_weight: trim_chroma_weight + offset,
                trim_saturation_gain: trim_saturation_gain + offset,
                ms_weight: 2048,
            })
        };
        // The 600-nit trim comes first and differs, so a copy of the wrong target shows.
        dm.add_metadata_block(l2(2851, 7)).unwrap();
        dm.add_metadata_block(l2(PQ_100_NITS, 0)).unwrap();
        rpu.modified = true;
        rpu.write_hevc_unspec62_nalu().unwrap()
    }

    fn l8_of(nal: &[u8]) -> Option<ExtMetadataBlockLevel8> {
        dm(nal).level_blocks_iter(8).find_map(|block| match block {
            ExtMetadataBlock::Level8(l8) => Some(l8.clone()),
            _ => None,
        })
    }

    fn upgraded(nal: &[u8], primaries: i32, l8_from_l2: i32) -> Vec<u8> {
        upgrade_cm_v40(nal, primaries, l8_from_l2).unwrap().unwrap()
    }

    #[test]
    fn a_cm_v29_rpu_gains_the_safe_default_blocks_and_keeps_the_rest() {
        for nal in rendered(29) {
            let before = DoviRpu::parse_unspec62_nalu(&nal).unwrap();
            let out = upgraded(&nal, DEFAULT_PRIMARIES, 0);
            assert_eq!(out[..2], [0x7C, 0x01]);
            let after = DoviRpu::parse_unspec62_nalu(&out).unwrap();
            assert_eq!(before.dovi_profile, after.dovi_profile);

            let (before_dm, after_dm) = (before.vdr_dm_data.unwrap(), after.vdr_dm_data.unwrap());
            assert_eq!(levels(&before_dm.cmv40_metadata), [0u8; 0]);
            assert_eq!(
                levels(&after_dm.cmv40_metadata),
                [3, 9, 11, 254],
                "no L8 without the L8 bits"
            );
            match after_dm.get_block(254) {
                Some(ExtMetadataBlock::Level254(l254)) => {
                    assert_eq!((l254.dm_mode, l254.dm_version_index), (0, 2));
                }
                other => panic!("no L254: {other:?}"),
            }
            match after_dm.get_block(3) {
                Some(ExtMetadataBlock::Level3(l3)) => assert_eq!(
                    (l3.min_pq_offset, l3.max_pq_offset, l3.avg_pq_offset),
                    (2048, 2048, 2048)
                ),
                other => panic!("no L3: {other:?}"),
            }
            match after_dm.get_block(11) {
                Some(ExtMetadataBlock::Level11(l11)) => {
                    assert_eq!((l11.content_type, l11.whitepoint), (1, 0));
                    assert!(!l11.reference_mode_flag);
                }
                other => panic!("no L11: {other:?}"),
            }
            // Every CM v2.9 block is the one that was read (the blocks have no PartialEq).
            assert!(!levels(&before_dm.cmv29_metadata).is_empty());
            assert_eq!(
                format!("{:?}", before_dm.cmv29_metadata),
                format!("{:?}", after_dm.cmv29_metadata)
            );
            assert_eq!(before_dm.source_min_pq, after_dm.source_min_pq);
            assert_eq!(before_dm.source_max_pq, after_dm.source_max_pq);
            assert_eq!(before_dm.scene_refresh_flag, after_dm.scene_refresh_flag);
        }
    }

    #[test]
    fn a_cm_v40_rpu_stays_as_it_is() {
        for nal in rendered(40) {
            assert_eq!(
                upgrade_cm_v40(&nal, 2, L8_SATURATION | L8_LUMINANCE).unwrap(),
                None
            );
        }
    }

    #[test]
    fn an_upgraded_rpu_is_not_upgraded_twice() {
        let out = upgraded(&rendered(29)[0], DEFAULT_PRIMARIES, 0);
        assert_eq!(upgrade_cm_v40(&out, DEFAULT_PRIMARIES, 0).unwrap(), None);
    }

    #[test]
    fn level9_takes_the_given_primaries_or_p3() {
        let nal = &rendered(29)[0];
        let l9 = |primaries: i32| match dm(&upgraded(nal, primaries, 0)).get_block(9) {
            Some(ExtMetadataBlock::Level9(l9)) => (l9.source_primary_index, l9.length),
            other => panic!("no L9: {other:?}"),
        };
        assert_eq!(l9(DEFAULT_PRIMARIES), (0, 1));
        assert_eq!(l9(0), (0, 1));
        assert_eq!(l9(1), (1, 1));
        assert_eq!(l9(2), (2, 1));
    }

    #[test]
    fn level8_copies_the_100_nit_l2_by_group() {
        let nal = with_l2([1373, 2036, 1162, 1843, 1850]);
        assert_eq!(
            levels(&dm(&nal).cmv29_metadata)
                .iter()
                .filter(|l| **l == 2)
                .count(),
            2
        );

        assert!(l8_of(&upgraded(&nal, 0, 0)).is_none());

        let saturation = l8_of(&upgraded(&nal, 0, L8_SATURATION)).unwrap();
        assert_eq!(saturation.target_display_index, 1);
        assert_eq!(saturation.length, 10);
        assert_eq!(
            (
                saturation.trim_chroma_weight,
                saturation.trim_saturation_gain
            ),
            (1843, 1850)
        );
        assert_eq!(
            (
                saturation.trim_slope,
                saturation.trim_offset,
                saturation.trim_power
            ),
            (2048, 2048, 2048)
        );
        assert_eq!(saturation.ms_weight, 2048);

        let luminance = l8_of(&upgraded(&nal, 0, L8_LUMINANCE)).unwrap();
        assert_eq!(
            (
                luminance.trim_slope,
                luminance.trim_offset,
                luminance.trim_power
            ),
            (1373, 2036, 1162)
        );
        assert_eq!(
            (luminance.trim_chroma_weight, luminance.trim_saturation_gain),
            (2048, 2048)
        );

        let both = upgraded(&nal, 0, L8_SATURATION | L8_LUMINANCE);
        assert_eq!(levels(&dm(&both).cmv40_metadata), [3, 8, 9, 11, 254]);
        let both = l8_of(&both).unwrap();
        assert_eq!(
            (
                both.trim_slope,
                both.trim_chroma_weight,
                both.trim_saturation_gain
            ),
            (1373, 1843, 1850)
        );
        // The L2 trims themselves stay in the RPU for a CM v2.9 display.
        assert_eq!(
            format!("{:?}", dm(&nal).cmv29_metadata),
            format!("{:?}", dm(&upgraded(&nal, 0, 3)).cmv29_metadata)
        );
    }

    #[test]
    fn a_neutral_copy_and_a_missing_100_nit_l2_write_no_level8() {
        // Luminance trims only: the saturation copy alone is neutral.
        let nal = with_l2([1373, 2036, 1162, 2048, 2048]);
        assert!(l8_of(&upgraded(&nal, 0, L8_SATURATION)).is_none());
        assert!(l8_of(&upgraded(&nal, 0, L8_LUMINANCE)).is_some());
        // The builder's CM v2.9 RPU has no L2 at all.
        assert!(l8_of(&upgraded(&rendered(29)[0], 0, L8_SATURATION | L8_LUMINANCE)).is_none());
    }

    #[test]
    fn bad_arguments_and_bad_rpus_have_their_codes() {
        let nal = &rendered(29)[0];
        let code = |result: Result<Option<Vec<u8>>>| result.expect_err("expected an error").code();
        assert_eq!(code(upgrade_cm_v40(nal, 3, 0)), 20);
        assert_eq!(code(upgrade_cm_v40(nal, -2, 0)), 20);
        assert_eq!(code(upgrade_cm_v40(nal, 0, 4)), 20);
        assert_eq!(code(upgrade_cm_v40(nal, 0, -1)), 20);
        assert_eq!(code(upgrade_cm_v40(&[0x7C, 0x01, 0x19], 0, 0)), 23);
        assert_eq!(code(upgrade_cm_v40(&[0u8; 64], 0, 0)), 23);
        // A flipped payload byte fails the CRC the parser checks.
        let mut corrupt = nal.clone();
        let middle = corrupt.len() / 2;
        corrupt[middle] ^= 0xFF;
        assert_eq!(code(upgrade_cm_v40(&corrupt, 0, 0)), 23);
    }
}
