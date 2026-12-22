//! `nativeUpgradeCmV40`: the CM v4.0 extension for an RPU that carries only CM v2.9 metadata, and
//! `nativeUpgradeCmV40Look` (DV8.5): the same with the look of a playback manifest's shot.
//!
//! The RPU the stream delivers is parsed, given a CM v4.0 block set and written again; its
//! header, mapping and every CM v2.9 block (L1, L2, L4, L5, L6) stay as read (a look moves one L2
//! field, below). The added blocks:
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
//!
//! ## With a look (DV8.5)
//!
//! A manifest made from the title's HDR10 base layer (`mkvdovi --look`) carries per-shot trims, and
//! `manifest::shot_look` turns a shot's into a [`ShotLook`]. The owner's rule of 2026-12-09
//! (`docs/dv-conversion/CM29_LOOK_PLAN.md`): the colorist's L1 stays as read, and the look goes on
//! top of the colorist's trims.
//!
//! - L3: minimum and maximum neutral, average 2048 plus the shot's lift, held to what the RPU's own
//!   L1 average still lacks of the look's target ([`Lift::on`]). Neutral when the look has no L3 or
//!   the RPU no L1.
//! - L8 at the 100-nit target: the copy above (or a neutral L8) plus the look's six deltas from 2048
//!   at that target, each clamped to 0..=4095, and not written when all six come out neutral. The
//!   look's other L8 targets go in as the look carries them.
//! - L2: a stream L2 whose target the look also trims gets the look's saturation delta, clamped. No
//!   L2 is added. The L8 copy reads the L2 as delivered, so the delta counts once.
//!
//! [`Upgraded::overshoot`] marks an RPU whose L1 average plus the lift passes its L1 maximum.

use dolby_vision::rpu::dovi_rpu::DoviRpu;
use dolby_vision::rpu::extension_metadata::blocks::{
    ExtMetadataBlock, ExtMetadataBlockLevel2, ExtMetadataBlockLevel3, ExtMetadataBlockLevel8,
    ExtMetadataBlockLevel9,
};
use dolby_vision::rpu::extension_metadata::{CmV40DmData, DmData, WithExtMetadataBlocks};
use dovi_rpu_builder::{L2Trim, L8Trim};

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
/// The largest 12-bit trim code.
const MAX_TRIM: u16 = 4095;

/// The largest lift: the largest L3 offset, 4095 − 2048.
pub const MAX_LIFT: u16 = 2047;
/// `nativeUpgradeCmV40Look`'s flag for [`Upgraded::overshoot`].
pub const FLAG_OVERSHOOT: i32 = 1;

/// A shot's mid-tone lift (DV8.5, DV8.9): the look's average target and how far it lies above the
/// shot's measured mean.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Lift {
    /// The target minus the measured mean, 0..=[`MAX_LIFT`].
    pub amount: u16,
    /// The L1 average the look aims at.
    pub target: u16,
}

impl Lift {
    /// The lift of an RPU whose L1 average is `avg`: `amount`, but never past `target`.
    ///
    /// A CM v2.9 stream stores a dark shot's average as 819, the format's floor, above the measured
    /// mean the lift was sized on. The whole amount on top of the floor would count that rise twice.
    /// An average at or below the mean gets the whole amount, one at or above the target none.
    fn on(self, avg: u16) -> u16 {
        self.amount
            .min(self.target.saturating_sub(avg))
            .min(MAX_LIFT)
    }
}

/// What a playback manifest's shot adds to an upgraded RPU (DV8.5); [`ShotLook::NONE`] adds nothing.
#[derive(Debug, Clone, Copy)]
pub struct ShotLook<'a> {
    /// The look's mid-tone lift on the L1 average; `None` for a look without L3.
    pub lift: Option<Lift>,
    /// The look's L8 trims, one per target display.
    pub l8: &'a [L8Trim],
    /// The look's L2 trims, one per target.
    pub l2: &'a [L2Trim],
}

impl ShotLook<'static> {
    pub const NONE: Self = Self {
        lift: None,
        l8: &[],
        l2: &[],
    };
}

/// An upgraded RPU NAL.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Upgraded {
    pub nal: Vec<u8>,
    /// The RPU's L1 average plus the lift passes its L1 maximum: the look lifts the mid-tones above
    /// the frame's own peak. False when no lift was written.
    pub overshoot: bool,
}

impl Upgraded {
    /// `nativeUpgradeCmV40Look`'s `out[1]`.
    pub fn flags(&self) -> i32 {
        if self.overshoot {
            FLAG_OVERSHOOT
        } else {
            0
        }
    }
}

fn rewrite(error: impl std::fmt::Display) -> WrapperError {
    WrapperError::Rpu(error.to_string())
}

/// `value` moved by the look's `trim` minus 2048, clamped to a 12-bit code.
fn shifted(value: u16, trim: u16) -> u16 {
    let moved = i32::from(value) + i32::from(trim) - i32::from(NEUTRAL);
    moved.clamp(0, i32::from(MAX_TRIM)) as u16
}

/// `base` with the look's six deltas at the 100-nit target added, or `None` when every field comes
/// out neutral.
fn with_look(mut base: ExtMetadataBlockLevel8, look: &L8Trim) -> Option<ExtMetadataBlockLevel8> {
    for (field, trim) in [
        (&mut base.trim_slope, look.trim_slope),
        (&mut base.trim_offset, look.trim_offset),
        (&mut base.trim_power, look.trim_power),
        (&mut base.trim_chroma_weight, look.trim_chroma_weight),
        (&mut base.trim_saturation_gain, look.trim_saturation_gain),
        (&mut base.ms_weight, look.ms_weight),
    ] {
        *field = shifted(*field, trim);
    }
    let fields = [
        base.trim_slope,
        base.trim_offset,
        base.trim_power,
        base.trim_chroma_weight,
        base.trim_saturation_gain,
        base.ms_weight,
    ];
    fields.iter().any(|field| *field != NEUTRAL).then_some(base)
}

/// A look's L8 trim as the block it is, length 10 as `dovi_rpu_builder` writes it.
fn carried(trim: &L8Trim) -> ExtMetadataBlockLevel8 {
    ExtMetadataBlockLevel8 {
        target_display_index: trim.target_display_index,
        trim_slope: trim.trim_slope,
        trim_offset: trim.trim_offset,
        trim_power: trim.trim_power,
        trim_chroma_weight: trim.trim_chroma_weight,
        trim_saturation_gain: trim.trim_saturation_gain,
        ms_weight: trim.ms_weight,
        ..Default::default()
    }
}

/// Code 20 for a `source_primaries` or an `l8_from_l2` the upgrade does not know.
pub fn check_choices(source_primaries: i32, l8_from_l2: i32) -> Result<()> {
    if !(DEFAULT_PRIMARIES..=2).contains(&source_primaries) {
        return Err(bad(format!("source primaries {source_primaries}")));
    }
    if !(0..=(L8_SATURATION | L8_LUMINANCE)).contains(&l8_from_l2) {
        return Err(bad(format!("L8 from L2 {l8_from_l2}")));
    }
    Ok(())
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
    let upgraded = upgrade_cm_v40_look(nal, source_primaries, l8_from_l2, &ShotLook::NONE)?;
    Ok(upgraded.map(|upgraded| upgraded.nal))
}

/// [`upgrade_cm_v40`] with `look` on top (the module's "With a look"); with [`ShotLook::NONE`] the
/// same bytes. `None`, the arguments and the codes are [`upgrade_cm_v40`]'s.
pub fn upgrade_cm_v40_look(
    nal: &[u8],
    source_primaries: i32,
    l8_from_l2: i32,
    look: &ShotLook<'_>,
) -> Result<Option<Upgraded>> {
    check_choices(source_primaries, l8_from_l2)?;
    let mut rpu = DoviRpu::parse_unspec62_nalu(nal).map_err(rewrite)?;
    let Some(dm) = rpu.vdr_dm_data.as_mut() else {
        return Ok(None);
    };
    if dm.cmv40_metadata.is_some() {
        return Ok(None);
    }

    // The lift and the RPU's L1 average and maximum, when both are there.
    let lifted = look.lift.and_then(|lift| {
        dm.level_blocks_iter(1).find_map(|block| match block {
            ExtMetadataBlock::Level1(l1) => Some((lift.on(l1.avg_pq), l1.avg_pq, l1.max_pq)),
            _ => None,
        })
    });
    let mut cmv40 = CmV40DmData::default_safe();
    for block in cmv40.blocks_mut() {
        match block {
            ExtMetadataBlock::Level9(l9) if source_primaries != DEFAULT_PRIMARIES => {
                *l9 = ExtMetadataBlockLevel9 {
                    source_primary_index: source_primaries as u8,
                    ..ExtMetadataBlockLevel9::default_dci_p3()
                };
            }
            ExtMetadataBlock::Level3(l3) => {
                if let Some((lift, _, _)) = lifted {
                    *l3 = ExtMetadataBlockLevel3 {
                        min_pq_offset: NEUTRAL,
                        max_pq_offset: NEUTRAL,
                        avg_pq_offset: NEUTRAL + lift,
                    };
                }
            }
            _ => {}
        }
    }
    // From the L2 as delivered, before the look's L2 delta below.
    let copy = dm.level_blocks_iter(2).find_map(|block| match block {
        ExtMetadataBlock::Level2(l2) if l2.target_max_pq == PQ_100_NITS => level8(l2, l8_from_l2),
        _ => None,
    });
    let look_100 = look
        .l8
        .iter()
        .find(|trim| trim.target_display_index == TARGET_100_NITS);
    let l8_100 = match look_100 {
        // Default is the neutral L8 of the 100-nit target.
        Some(trim) => with_look(copy.unwrap_or_default(), trim),
        None => copy,
    };
    let others = look
        .l8
        .iter()
        .filter(|trim| trim.target_display_index != TARGET_100_NITS)
        .map(carried);
    let l8 = l8_100
        .into_iter()
        .chain(others)
        .map(ExtMetadataBlock::Level8);
    cmv40.blocks_mut().extend(l8);
    // Sets the block count and sorts by level, the order a CM v4.0 RPU carries them in.
    cmv40.update_extension_block_info();

    for block in dm.level_blocks_iter_mut(2) {
        if let ExtMetadataBlock::Level2(l2) = block {
            let trim = look
                .l2
                .iter()
                .find(|trim| trim.target_max_pq == l2.target_max_pq);
            if let Some(trim) = trim {
                l2.trim_saturation_gain =
                    shifted(l2.trim_saturation_gain, trim.trim_saturation_gain);
            }
        }
    }

    dm.cmv40_metadata = Some(DmData::V40(cmv40));
    // The CRC is computed for the new payload instead of checked against the parsed one.
    rpu.modified = true;
    let nal = rpu.write_hevc_unspec62_nalu().map_err(rewrite)?;
    let overshoot = lifted.is_some_and(|(lift, avg, max)| avg + lift > max);
    Ok(Some(Upgraded { nal, overshoot }))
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

    /// Every plain upgrade of [`plain_inputs`], for both kinds of L9 and every switch, one after
    /// another: `(length, CRC-32)`.
    fn plain_fingerprint() -> (usize, u32) {
        let mut all = Vec::new();
        for nal in plain_inputs() {
            for primaries in [DEFAULT_PRIMARIES, 2] {
                for l8_from_l2 in 0..=(L8_SATURATION | L8_LUMINANCE) {
                    all.extend(upgraded(&nal, primaries, l8_from_l2));
                }
            }
        }
        (all.len(), dovi_rpu_builder::manifest::crc32(&all))
    }

    /// The builder's four CM v2.9 NALs, and one with L2 trims of each kind.
    fn plain_inputs() -> Vec<Vec<u8>> {
        let mut inputs = rendered(29);
        inputs.push(with_l2([1373, 2036, 1162, 1843, 1850]));
        inputs.push(with_l2([1373, 2036, 1162, 2048, 2048]));
        inputs
    }

    /// DV8.5 moved the upgrade into [`upgrade_cm_v40_look`]. The 48 NALs are the ones the upgrade
    /// wrote before DV8.5, where they were compared one by one.
    #[test]
    fn the_plain_upgrade_writes_the_bytes_it_wrote_before_the_look() {
        assert_eq!(plain_fingerprint(), (8366, 3153863660));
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
        // The look's call checks the same.
        let look = lift(100);
        let code = |result: Result<Option<Upgraded>>| result.expect_err("expected an error").code();
        assert_eq!(code(upgrade_cm_v40_look(nal, 3, 0, &look)), 20);
        assert_eq!(code(upgrade_cm_v40_look(nal, 0, 4, &look)), 20);
        assert_eq!(code(upgrade_cm_v40_look(&corrupt, 0, 0, &look)), 23);
    }

    // DV8.5: the look of a manifest's shot.

    /// The trims of mkvdovi's `--look auto` at both L8 targets and both L2 targets, as the
    /// `hdr10_81_look` fixture carries them: power 1853 at 100 nits, saturation 2171 everywhere.
    fn auto_l8() -> [L8Trim; 2] {
        [
            L8Trim {
                trim_power: 1853,
                trim_saturation_gain: 2171,
                ..L8Trim::neutral(1)
            },
            L8Trim {
                trim_saturation_gain: 2171,
                ..L8Trim::neutral(27)
            },
        ]
    }

    fn auto_l2() -> [L2Trim; 2] {
        [
            L2Trim {
                trim_saturation_gain: 2171,
                ..L2Trim::neutral(PQ_100_NITS)
            },
            L2Trim {
                trim_saturation_gain: 2171,
                ..L2Trim::neutral(2851)
            },
        ]
    }

    fn look_upgraded(nal: &[u8], l8_from_l2: i32, look: &ShotLook<'_>) -> Upgraded {
        upgrade_cm_v40_look(nal, DEFAULT_PRIMARIES, l8_from_l2, look)
            .unwrap()
            .unwrap()
    }

    /// A lift whose target no L1 average here reaches, so the whole amount applies.
    fn far(amount: u16) -> Option<Lift> {
        let target = MAX_TRIM;
        Some(Lift { amount, target })
    }

    fn lift(amount: u16) -> ShotLook<'static> {
        ShotLook {
            lift: far(amount),
            ..ShotLook::NONE
        }
    }

    /// `(min, max, avg)` offsets of the RPU's L3.
    fn l3_of(nal: &[u8]) -> (u16, u16, u16) {
        match dm(nal).get_block(3) {
            Some(ExtMetadataBlock::Level3(l3)) => {
                (l3.min_pq_offset, l3.max_pq_offset, l3.avg_pq_offset)
            }
            other => panic!("no L3: {other:?}"),
        }
    }

    /// `(min, avg, max)` of the RPU's L1.
    fn l1_of(nal: &[u8]) -> Option<(u16, u16, u16)> {
        dm(nal).level_blocks_iter(1).find_map(|block| match block {
            ExtMetadataBlock::Level1(l1) => Some((l1.min_pq, l1.avg_pq, l1.max_pq)),
            _ => None,
        })
    }

    fn l8s_of(nal: &[u8]) -> Vec<ExtMetadataBlockLevel8> {
        dm(nal)
            .level_blocks_iter(8)
            .filter_map(|block| match block {
                ExtMetadataBlock::Level8(l8) => Some(l8.clone()),
                _ => None,
            })
            .collect()
    }

    fn l2s_of(nal: &[u8]) -> Vec<ExtMetadataBlockLevel2> {
        dm(nal)
            .level_blocks_iter(2)
            .filter_map(|block| match block {
                ExtMetadataBlock::Level2(l2) => Some(l2.clone()),
                _ => None,
            })
            .collect()
    }

    /// `[slope, offset, power, chroma weight, saturation gain, ms weight]` of an L8.
    fn trims_of(l8: &ExtMetadataBlockLevel8) -> [u16; 6] {
        [
            l8.trim_slope,
            l8.trim_offset,
            l8.trim_power,
            l8.trim_chroma_weight,
            l8.trim_saturation_gain,
            l8.ms_weight,
        ]
    }

    /// A CM v2.9 NAL whose L1 average and maximum are `avg` and `max`, or with no L1 at all.
    fn with_stream_l1(l1: Option<(u16, u16)>) -> Vec<u8> {
        let mut rpu = DoviRpu::parse_unspec62_nalu(&rendered(29)[0]).unwrap();
        let dm = rpu.vdr_dm_data.as_mut().unwrap();
        match l1 {
            Some((avg, max)) => match dm.get_block_mut(1) {
                Some(ExtMetadataBlock::Level1(block)) => {
                    block.avg_pq = avg;
                    block.max_pq = max;
                }
                other => panic!("no L1: {other:?}"),
            },
            None => match dm.cmv29_metadata.as_mut() {
                Some(DmData::V29(meta)) => {
                    meta.blocks_mut().retain(|block| block.level() != 1);
                    meta.update_extension_block_info();
                }
                other => panic!("no CM v2.9 data: {other:?}"),
            },
        }
        rpu.modified = true;
        rpu.write_hevc_unspec62_nalu().unwrap()
    }

    #[test]
    fn the_lift_is_the_l3_average_and_its_minimum_and_maximum_stay_neutral() {
        for nal in rendered(29) {
            let before = dm(&nal);
            let out = look_upgraded(&nal, 0, &lift(248));
            assert_eq!(l3_of(&out.nal), (2048, 2048, 2048 + 248));
            assert_eq!(levels(&dm(&out.nal).cmv40_metadata), [3, 9, 11, 254]);
            // The colorist's L1 and every other CM v2.9 block stay as read.
            assert_eq!(l1_of(&out.nal), l1_of(&nal));
            assert_eq!(
                format!("{:?}", before.cmv29_metadata),
                format!("{:?}", dm(&out.nal).cmv29_metadata)
            );
        }
        let nal = &rendered(29)[0];
        assert_eq!(
            l3_of(&look_upgraded(nal, 0, &lift(0)).nal),
            (2048, 2048, 2048)
        );
        // A lift past the largest L3 offset is held there.
        let out = look_upgraded(nal, 0, &lift(5000));
        assert_eq!(l3_of(&out.nal), (2048, 2048, 4095));
    }

    #[test]
    fn the_lift_stops_at_the_looks_target_and_never_grows() {
        // A shot with a measured mean of 600: the look aims at 901, 301 above it.
        let look = ShotLook {
            lift: Some(Lift {
                amount: 301,
                target: 901,
            }),
            ..ShotLook::NONE
        };
        for (avg, expected) in [
            (819, 82),  // the CM v2.9 floor: only what is left up to 901, not 301
            (600, 301), // the measured mean itself: the whole lift
            (500, 301), // below it: the look's lift, not the gap of 401
            (900, 1),
            (901, 0),
            (1500, 0), // a brighter studio average is not pulled down
        ] {
            let nal = with_stream_l1(Some((avg, 3000)));
            let out = look_upgraded(&nal, 0, &look);
            assert_eq!(l3_of(&out.nal), (2048, 2048, 2048 + expected), "avg {avg}");
            assert_eq!(l1_of(&out.nal), l1_of(&nal), "avg {avg}");
        }
    }

    #[test]
    fn every_rpu_of_a_shot_gets_the_same_l3_and_keeps_its_own_l1() {
        // Two shots of the builder, so two different L1, in both scene-refresh variants.
        let nals = rendered(29);
        assert_ne!(l1_of(&nals[0]), l1_of(&nals[2]));
        let l8 = auto_l8();
        let look = ShotLook {
            lift: far(248),
            l8: &l8,
            l2: &[],
        };
        for nal in &nals {
            let out = look_upgraded(nal, L8_SATURATION, &look);
            assert_eq!(l3_of(&out.nal), (2048, 2048, 2296));
            assert_eq!(l1_of(&out.nal), l1_of(nal));
            let l8s: Vec<[u16; 6]> = l8s_of(&out.nal).iter().map(trims_of).collect();
            assert_eq!(
                l8s,
                [
                    [2048, 2048, 1853, 2048, 2171, 2048],
                    [2048, 2048, 2048, 2048, 2171, 2048]
                ]
            );
        }
    }

    #[test]
    fn the_overshoot_flag_marks_an_l1_average_plus_lift_above_the_l1_maximum() {
        let overshoot = |l1: Option<(u16, u16)>, look: ShotLook<'_>| {
            look_upgraded(&with_stream_l1(l1), 0, &look).overshoot
        };
        assert!(
            !overshoot(Some((1000, 1248)), lift(248)),
            "equal is no overshoot"
        );
        assert!(overshoot(Some((1000, 1247)), lift(248)));
        assert!(!overshoot(Some((1000, 3000)), lift(248)));
        assert!(!overshoot(Some((1000, 1247)), ShotLook::NONE), "no lift");
        let l8 = auto_l8();
        let l8_only = ShotLook {
            l8: &l8,
            ..ShotLook::NONE
        };
        assert!(!overshoot(Some((1000, 1247)), l8_only), "no look L3");
        assert!(!overshoot(None, lift(248)), "no L1");
        let out = look_upgraded(&with_stream_l1(Some((1000, 1247))), 0, &lift(248));
        assert_eq!(out.flags(), FLAG_OVERSHOOT);
        let out = look_upgraded(&with_stream_l1(Some((1000, 3000))), 0, &lift(248));
        assert_eq!(out.flags(), 0);
    }

    #[test]
    fn without_a_look_l3_or_an_rpu_l1_the_l3_stays_neutral() {
        let l8 = auto_l8();
        let l8_only = ShotLook {
            l8: &l8,
            ..ShotLook::NONE
        };
        let out = look_upgraded(&rendered(29)[0], 0, &l8_only);
        assert_eq!(l3_of(&out.nal), (2048, 2048, 2048));
        assert_eq!(l8s_of(&out.nal).len(), 2, "the look's L8 still goes in");

        let no_l1 = with_stream_l1(None);
        assert_eq!(l1_of(&no_l1), None);
        let out = look_upgraded(&no_l1, 0, &lift(248));
        assert_eq!(l3_of(&out.nal), (2048, 2048, 2048));
        assert_eq!(l1_of(&out.nal), None, "no L1 is added");
    }

    #[test]
    fn the_looks_l8_deltas_go_on_the_copy_of_each_switch() {
        // L2 at 100 nits: slope 1373, offset 2036, power 1162, chroma weight 1843, saturation 1850.
        let nal = with_l2([1373, 2036, 1162, 1843, 1850]);
        let (l8, l2) = (auto_l8(), auto_l2());
        let look = ShotLook {
            lift: far(100),
            l8: &l8,
            l2: &l2,
        };
        // Power 1853 is -195, saturation 2171 is +123.
        for (l8_from_l2, expected) in [
            (0, [2048, 2048, 1853, 2048, 2171, 2048]),
            (L8_SATURATION, [2048, 2048, 1853, 1843, 1973, 2048]),
            (L8_LUMINANCE, [1373, 2036, 967, 2048, 2171, 2048]),
            (
                L8_SATURATION | L8_LUMINANCE,
                [1373, 2036, 967, 1843, 1973, 2048],
            ),
        ] {
            let out = look_upgraded(&nal, l8_from_l2, &look);
            assert_eq!(levels(&dm(&out.nal).cmv40_metadata), [3, 8, 8, 9, 11, 254]);
            let l8s = l8s_of(&out.nal);
            assert_eq!(
                l8s.iter()
                    .map(|l8| (l8.target_display_index, l8.length))
                    .collect::<Vec<_>>(),
                [(1, 10), (27, 10)]
            );
            assert_eq!(trims_of(&l8s[0]), expected, "switch {l8_from_l2}");
            assert_eq!(
                trims_of(&l8s[1]),
                [2048, 2048, 2048, 2048, 2171, 2048],
                "the 600-nit L8 is the look's"
            );
            // The 100-nit L2 gets +123 once; the copy read it before, so L8 has it once too.
            let l2s = l2s_of(&out.nal);
            let l2_100 = l2s.iter().find(|l2| l2.target_max_pq == PQ_100_NITS);
            assert_eq!(l2_100.unwrap().trim_saturation_gain, 1973);
        }
    }

    #[test]
    fn a_stream_l2_the_look_also_trims_gets_its_saturation_delta_and_no_l2_is_added() {
        // L2 at 600 nits (2851): every trim 7 above the 100-nit one, saturation 1857.
        let nal = with_l2([1373, 2036, 1162, 1843, 1850]);
        let before = l2s_of(&nal);
        // The look trims 600 and 1000 nits (3079), not 100: saturation +123 and -100.
        let l2 = [
            L2Trim {
                trim_saturation_gain: 2171,
                trim_slope: 1000,
                ..L2Trim::neutral(2851)
            },
            L2Trim {
                trim_saturation_gain: 1948,
                ..L2Trim::neutral(3079)
            },
        ];
        let look = ShotLook {
            l2: &l2,
            ..ShotLook::NONE
        };
        let after = l2s_of(&look_upgraded(&nal, 0, &look).nal);
        assert_eq!(
            after.iter().map(|l2| l2.target_max_pq).collect::<Vec<_>>(),
            before.iter().map(|l2| l2.target_max_pq).collect::<Vec<_>>(),
            "no L2 is added"
        );
        for (before, after) in before.iter().zip(&after) {
            let saturation = if after.target_max_pq == 2851 {
                1980
            } else {
                1850
            };
            assert_eq!(after.trim_saturation_gain, saturation);
            // Only the saturation gain moves, not the look's other L2 deltas.
            assert_eq!(
                (after.trim_slope, after.trim_offset, after.trim_power),
                (before.trim_slope, before.trim_offset, before.trim_power)
            );
            assert_eq!(after.trim_chroma_weight, before.trim_chroma_weight);
        }
        // An RPU without L2 gets none from the look.
        let l2 = auto_l2();
        let out = look_upgraded(
            &rendered(29)[0],
            L8_SATURATION,
            &ShotLook {
                l2: &l2,
                ..ShotLook::NONE
            },
        );
        assert!(l2s_of(&out.nal).is_empty());
    }

    #[test]
    fn the_looks_deltas_clamp_to_12_bits() {
        // Power 100 and saturation 4000 at 100 nits.
        let nal = with_l2([2048, 2048, 100, 2048, 4000]);
        let (l8, l2) = (auto_l8(), auto_l2());
        let look = ShotLook {
            lift: None,
            l8: &l8,
            l2: &l2,
        };
        let out = look_upgraded(&nal, L8_SATURATION | L8_LUMINANCE, &look);
        let l8_100 = &l8s_of(&out.nal)[0];
        assert_eq!((l8_100.trim_power, l8_100.trim_saturation_gain), (0, 4095));
        let l2s = l2s_of(&out.nal);
        let l2_100 = l2s.iter().find(|l2| l2.target_max_pq == PQ_100_NITS);
        assert_eq!(l2_100.unwrap().trim_saturation_gain, 4095);

        // A look that takes the saturation down by 2048 or more stops at 0.
        let l2 = [L2Trim {
            trim_saturation_gain: 0,
            ..L2Trim::neutral(PQ_100_NITS)
        }];
        let look = ShotLook {
            l2: &l2,
            ..ShotLook::NONE
        };
        let l2s = l2s_of(&look_upgraded(&nal, 0, &look).nal);
        let l2_100 = l2s.iter().find(|l2| l2.target_max_pq == PQ_100_NITS);
        assert_eq!(l2_100.unwrap().trim_saturation_gain, 1952);
        let low = with_l2([2048, 2048, 2048, 2048, 1850]);
        let l2s = l2s_of(&look_upgraded(&low, 0, &look).nal);
        let l2_100 = l2s.iter().find(|l2| l2.target_max_pq == PQ_100_NITS);
        assert_eq!(l2_100.unwrap().trim_saturation_gain, 0);
    }

    #[test]
    fn an_all_neutral_l8_at_100_nits_is_not_written() {
        // The look's saturation undoes the copied 1850 exactly: every field ends at 2048.
        let nal = with_l2([2048, 2048, 2048, 2048, 1850]);
        let l8 = [
            L8Trim {
                trim_saturation_gain: 2246,
                ..L8Trim::neutral(1)
            },
            L8Trim {
                trim_saturation_gain: 2171,
                ..L8Trim::neutral(27)
            },
        ];
        let look = ShotLook {
            l8: &l8,
            ..ShotLook::NONE
        };
        let out = look_upgraded(&nal, L8_SATURATION, &look);
        let targets: Vec<u8> = l8s_of(&out.nal)
            .iter()
            .map(|l8| l8.target_display_index)
            .collect();
        assert_eq!(targets, [27], "only the 600-nit L8");
        // A neutral look L8 with no copy, and a look of L3 only (mkvdovi --look l3).
        let neutral = [L8Trim::neutral(1)];
        let look = ShotLook {
            l8: &neutral,
            ..ShotLook::NONE
        };
        assert!(l8s_of(&look_upgraded(&nal, 0, &look).nal).is_empty());
        let out = look_upgraded(&nal, 0, &lift(248));
        assert_eq!(levels(&dm(&out.nal).cmv40_metadata), [3, 9, 11, 254]);
    }

    #[test]
    fn a_cm_v40_rpu_stays_as_it_is_with_a_look_too() {
        let (l8, l2) = (auto_l8(), auto_l2());
        let look = ShotLook {
            lift: far(248),
            l8: &l8,
            l2: &l2,
        };
        for nal in rendered(40) {
            let kept = upgrade_cm_v40_look(&nal, 2, L8_SATURATION | L8_LUMINANCE, &look);
            assert_eq!(kept.unwrap(), None);
        }
    }

    #[test]
    fn without_a_look_the_bytes_are_the_plain_upgrades() {
        for nal in plain_inputs() {
            for primaries in [DEFAULT_PRIMARIES, 0, 2] {
                for l8_from_l2 in 0..=(L8_SATURATION | L8_LUMINANCE) {
                    let plain = upgraded(&nal, primaries, l8_from_l2);
                    let none = upgrade_cm_v40_look(&nal, primaries, l8_from_l2, &ShotLook::NONE);
                    let none = none.unwrap().unwrap();
                    assert_eq!(none.nal, plain);
                    assert!(!none.overshoot);
                }
            }
        }
    }
}
