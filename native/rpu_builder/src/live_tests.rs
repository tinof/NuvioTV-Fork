//! Live manifests (DV4.20) through the wrapper's calls, against the finished manifest of the same
//! title through the same calls: joined chunks give version 1's verdict and RPUs for every AU. The
//! crate's own `cut_chunk` makes the chunks, as every producer does. Where the crate's matcher waits
//! and joins again is hdr-analyze's to test; here every step goes through the handle table.

use std::sync::Arc;

use dovi84_composer::Composer;
use dovi_rpu_builder::manifest::{
    LiveHeader, LiveManifest, LiveProducer, ManifestLook, ManifestShot, PlaybackManifest,
};
use dovi_rpu_builder::{L3Offsets, L8Trim, ShotTrims, L1};
use serde_json::{json, Value};

use crate::api::{
    self, Entry, Handles, Result, ShotNals, BAD_ARGUMENT, PANIC_HANDLE, UNKNOWN_HANDLE,
};
use crate::live;
use crate::manifest::fixture::{self, CODEC_PRIVATE, HEAD, HEIGHT, KEY, SIZE, TAIL, WIDTH};
use crate::manifest::{self, FALLBACK, INJECT, MAX_MANIFEST_BYTES, PENDING, REJECTED, VERDICT_LEN};
use crate::manifest_fixture_tests::{
    au_bytes, au_table, hlg_json, l3_look, l8_look, read_of, LOOK, NAME,
};

const MANIFEST: i32 = 8;
const HELD: i32 = 9;
const GAP: i32 = 10;

/// The fields of a pending verdict.
const WAIT: [i64; VERDICT_LEN] = [PENDING, 0, 0, 0, 0, 0, 0, 0, -1];

/// `manifest` as a producer sends it while it works: the header, and one chunk that ends before each
/// shot of `borders`, then the last chunk. As JSON, which the crate says holds all of `manifest`.
pub(crate) fn live_parts(manifest: &PlaybackManifest, borders: &[usize]) -> (Vec<u8>, Vec<Value>) {
    let header = LiveHeader {
        producer: LiveProducer {
            mkvdovi_version: manifest.producer.mkvdovi_version.clone(),
            analyzer_version: manifest.producer.analyzer_version.clone(),
            au_table_version: manifest.producer.au_table_version,
            rpu_builder_version: manifest.producer.rpu_builder_version.clone(),
        },
        source: manifest.source.clone(),
        track: manifest.track.clone(),
        leading_skipped: manifest.leading_skipped,
        analysis: manifest.analysis.clone(),
        rpu: manifest.rpu.clone(),
        class: manifest.coverage[0].class,
        look: manifest.look.as_ref().map(|look| look.name.clone()),
        provisional: Vec::new(),
    };
    let json = bytes(&header.to_json().unwrap());
    let mut producer = LiveManifest::new(header).unwrap();
    let mut chunks = Vec::new();
    let mut from = 0;
    for end in borders.iter().copied().chain([manifest.shots.len()]) {
        let next_shot = manifest.shots.get(end);
        let trims = manifest.look.as_ref();
        let chunk = producer
            .cut_chunk(
                &manifest.aus,
                manifest.shots[from..end].to_vec(),
                next_shot.map_or(manifest.aus.picture_count(), |shot| shot.start),
                trims.map(|look| look.shots[from..end].to_vec()),
                next_shot.is_none(),
            )
            .unwrap();
        producer.append(&chunk).unwrap();
        chunks.push(chunk.to_json().unwrap());
        from = end;
    }
    producer.matches_playback(manifest).unwrap();
    (json, chunks)
}

pub(crate) fn bytes(json: &Value) -> Vec<u8> {
    serde_json::to_vec(json).unwrap()
}

fn code<T: std::fmt::Debug>(result: Result<T>) -> i32 {
    result.expect_err("expected an error").code()
}

/// A title: its finished manifest, and each AU's pts and bytes in decode order.
struct Title {
    name: &'static str,
    manifest: PlaybackManifest,
    aus: Vec<(i64, Vec<u8>)>,
}

impl Title {
    /// mkvdovi's manifest of the clip in `app/src/test/resources/dv_manifest/`.
    fn clip(name: &'static str) -> Self {
        let json = read_of(name, "dvmanifest.json");
        let table = au_table(&serde_json::from_slice(&json).unwrap());
        let bin = read_of(NAME, "aus.bin");
        let pts = table.iter().map(|&(pts, _)| pts);
        let aus = au_bytes(&bin, &table);
        Self {
            name,
            manifest: PlaybackManifest::parse(std::str::from_utf8(&json).unwrap()).unwrap(),
            aus: pts.zip(aus.into_iter().map(<[u8]>::to_vec)).collect(),
        }
    }

    /// The clip with a look, cut into seven shots of different L1 and trims. Most of them start in
    /// the middle of a group of B-frames, so a shot's pictures are not a run of AUs. The clip's IRAPs
    /// are AUs 0 and 24, pictures 0 and 24.
    fn clip_in_seven_shots() -> Self {
        let mut title = Self::clip(LOOK);
        title.name = "seven shots";
        let shots = [0, 5, 11, 20, 27, 34, 46].into_iter().zip(0..);
        title.manifest.shots = shots
            .map(|(start, shot)| ManifestShot {
                start,
                l1: L1::new(shot, 700 + 300 * shot, 2500 + 100 * shot),
            })
            .collect();
        title.manifest.look = Some(ManifestLook {
            name: "auto".into(),
            shots: (0..7).map(trims).collect(),
        });
        title
    }

    /// The 8.4 clip of eight AUs and three shots (`manifest_fixture_tests.rs`): AU 1 is in shot 1 and
    /// decodes before the rest of shot 0, and AU 4 has no picture.
    fn hlg(name: &'static str, composer: Composer, look: Option<Value>) -> Self {
        let json = String::from_utf8(hlg_json(composer, look)).unwrap();
        Self {
            name,
            manifest: PlaybackManifest::parse(&json).unwrap(),
            aus: fixture::PTS
                .into_iter()
                .zip((0..8).map(fixture::data))
                .collect(),
        }
    }

    fn all() -> Vec<Self> {
        vec![
            Self::clip(NAME),
            Self::clip(LOOK),
            Self::clip_in_seven_shots(),
            Self::hlg("HLG", Composer::Bt2100V1, None),
            Self::hlg("HLG, L3", Composer::Bt2100V1, Some(l3_look())),
            Self::hlg("HLG, L8", Composer::Preset, Some(l8_look())),
        ]
    }

    /// Every set of borders between shots.
    fn borders(&self) -> Vec<Vec<usize>> {
        let shots = self.manifest.shots.len();
        (0..1 << (shots - 1))
            .map(|set: usize| (1..shots).filter(|&b| set & (1 << (b - 1)) != 0).collect())
            .collect()
    }
}

/// Trims with other values for each shot.
fn trims(shot: i16) -> ShotTrims {
    ShotTrims {
        l3: Some(L3Offsets::from_signed(-10 * shot, 100 + shot, 7 * shot).unwrap()),
        l8: vec![L8Trim {
            trim_power: 1800 + shot as u16,
            ..L8Trim::neutral(1)
        }],
        l2: Vec::new(),
    }
}

/// What a player has of a manifest of either kind: its matcher and its builder.
#[derive(Clone, Copy)]
struct Player {
    matcher: i64,
    builder: i64,
}

/// What a player gets for an AU: the verdict and, for a shot, its RPUs with the look and without.
struct Answer {
    verdict: [i64; VERDICT_LEN],
    rpus: Option<[ShotNals; 2]>,
}

/// Without the RPUs' bytes in the message.
fn assert_same(answer: &Answer, expected: &Answer, case: &str) {
    assert_eq!(answer.verdict, expected.verdict, "{case}");
    assert!(answer.rpus == expected.rpus, "{case}: other RPUs");
}

impl Player {
    fn finished(handles: &Handles, title: &Title) -> Self {
        let json = bytes(&title.manifest.to_json().unwrap());
        let manifest = manifest::parse(handles, &json).unwrap();
        Self {
            matcher: manifest::create_matcher(handles, manifest).unwrap(),
            builder: manifest::create_builder(handles, manifest).unwrap(),
        }
    }

    /// With the builder made before the first chunk, as the player makes it.
    fn live(handles: &Handles, header: &[u8]) -> Self {
        let live = live::open(handles, header).unwrap();
        Self {
            matcher: live,
            builder: manifest::create_builder(handles, live).unwrap(),
        }
    }

    fn next(self, handles: &Handles, (pts, au): &(i64, Vec<u8>)) -> Answer {
        let verdict = manifest::next(handles, self.matcher, *pts, au, false).unwrap();
        let [kind, min, avg, max, _, shot, ..] = verdict.map(|value| value as i32);
        let rpus = (i64::from(kind) == INJECT).then(|| {
            [
                api::render_manifest_shot(handles, self.builder, shot, min, avg, max).unwrap(),
                api::render_shot(handles, self.builder, min, avg, max).unwrap(),
            ]
        });
        Answer { verdict, rpus }
    }

    /// The answers to AUs `from..` after a start or a seek.
    fn read(self, handles: &Handles, title: &Title, from: usize) -> Vec<Answer> {
        manifest::reset(handles, self.matcher).unwrap();
        let aus = title.aus[from..].iter();
        aus.map(|au| self.next(handles, au)).collect()
    }

    fn kind(self, handles: &Handles, title: &Title, au: usize) -> i64 {
        self.next(handles, &title.aus[au]).verdict[0]
    }
}

/// From the start and from the second IRAP on, a player takes a chunk whenever it must wait, so in the
/// middle of the matcher's read, and only then. Then it seeks through the complete manifest.
#[test]
fn joined_chunks_give_version_1s_verdict_and_rpus_for_every_au() {
    for title in Title::all() {
        let handles = Handles::new();
        let finished = Player::finished(&handles, &title);
        let aus = title.aus.len();
        let expected: Vec<Vec<Answer>> = (0..aus)
            .map(|from| finished.read(&handles, &title, from))
            .collect();
        let (iraps, _): (Vec<u64>, Vec<u32>) =
            title.manifest.aus.irap_crc32.iter().copied().unzip();
        assert_eq!(iraps.len(), 2, "{}", title.name);
        assert!(expected[0].iter().any(|answer| answer.rpus.is_some()));

        for borders in title.borders() {
            let (header, chunks) = live_parts(&title.manifest, &borders);
            for from in iraps.iter().map(|&irap| irap as usize) {
                let case = format!("{}, borders {borders:?}, from AU {from}", title.name);
                let player = Player::live(&handles, &header);
                let mut arriving = chunks.iter();
                for (au, expected) in title.aus[from..].iter().zip(&expected[from]) {
                    let answer = loop {
                        let answer = player.next(&handles, au);
                        if answer.verdict[0] != PENDING {
                            break answer;
                        }
                        assert_eq!(answer.verdict, WAIT, "{case}");
                        let chunk = arriving.next().expect("a complete manifest never waits");
                        live::append(&handles, player.matcher, &bytes(chunk)).unwrap();
                    };
                    assert_same(&answer, expected, &format!("{case}, pts {}", au.0));
                }
                assert_eq!(arriving.next(), None, "{case}: every chunk was waited for");
                // The complete manifest no longer depends on its borders: seek with none and with all.
                if from == 0 && [0, title.manifest.shots.len() - 1].contains(&borders.len()) {
                    for (seek, expected) in expected.iter().enumerate() {
                        let answers = player.read(&handles, &title, seek);
                        for (answer, expected) in answers.iter().zip(expected) {
                            let case = format!("{case}, then a seek to AU {seek}");
                            assert_same(answer, expected, &case);
                        }
                    }
                }
                for handle in [player.matcher, player.builder] {
                    api::release(&handles, handle).unwrap();
                }
            }
        }
    }
}

/// The verdict kinds by hand, on mkvdovi's own clip: chunk 0 is shot 0, AUs 0 to 19; chunk 1 is shot
/// 1, whose IRAP is AU 24.
#[test]
fn a_player_that_does_not_wait_goes_on_with_the_fallback_and_joins_at_the_next_irap() {
    let title = Title::clip(LOOK);
    let handles = Handles::new();
    let expected = Player::finished(&handles, &title).read(&handles, &title, 0);
    let (header, chunks) = live_parts(&title.manifest, &[1]);
    let player = Player::live(&handles, &header);
    let kind = |au| player.kind(&handles, &title, au);
    assert_eq!(kind(0), PENDING, "no chunk yet");
    live::append(&handles, player.matcher, &bytes(&chunks[0])).unwrap();
    for (au, expected) in expected[..20].iter().enumerate() {
        assert_same(
            &player.next(&handles, &title.aus[au]),
            expected,
            &format!("AU {au}"),
        );
    }
    // The same AU, as often as the player asks.
    assert_eq!((kind(20), kind(20)), (PENDING, PENDING));
    manifest::skip_pending(&handles, player.matcher).unwrap();
    assert_eq!(kind(21), PENDING);
    manifest::skip_pending(&handles, player.matcher).unwrap();
    live::append(&handles, player.matcher, &bytes(&chunks[1])).unwrap();
    assert_eq!((kind(22), kind(23)), (FALLBACK, FALLBACK));
    for (au, expected) in expected.iter().enumerate().skip(24) {
        assert_same(
            &player.next(&handles, &title.aus[au]),
            expected,
            &format!("AU {au}"),
        );
    }
}

/// While chunks are missing, a seek to any AU waits or falls back, and a seek back to the finished part
/// gives version 1's answers again.
#[test]
fn a_seek_past_the_edge_and_back_is_never_rejected() {
    let title = Title::clip_in_seven_shots();
    let handles = Handles::new();
    let finished = Player::finished(&handles, &title);
    let expected = finished.read(&handles, &title, 0);
    let (header, chunks) = live_parts(&title.manifest, &[2, 5]);
    let player = Player::live(&handles, &header);
    live::append(&handles, player.matcher, &bytes(&chunks[0])).unwrap();
    // Chunk 0 holds shots 0 and 1, pictures 0 to 10. AU 9 is picture 12.
    let before_the_edge = 9;
    let mut waits = 0;
    for from in 0..title.aus.len() {
        manifest::reset(&handles, player.matcher).unwrap();
        for au in from..title.aus.len() {
            match player.kind(&handles, &title, au) {
                PENDING => {
                    waits += 1;
                    manifest::skip_pending(&handles, player.matcher).unwrap();
                }
                kind => assert!([INJECT, FALLBACK].contains(&kind), "AU {au} from {from}"),
            }
        }
        manifest::reset(&handles, player.matcher).unwrap();
        for (au, expected) in expected[..before_the_edge].iter().enumerate() {
            let answer = player.next(&handles, &title.aus[au]);
            assert_same(&answer, expected, &format!("back at AU {au}"));
        }
    }
    assert!(waits > 0);
}

/// Each refusal in the middle of a read: its code, and then the read and the next chunk as if it had
/// never come.
#[test]
fn a_refused_chunk_has_its_code_and_changes_nothing() {
    let title = Title::clip_in_seven_shots();
    let (header, chunks) = live_parts(&title.manifest, &[2, 5]);
    let edited = |chunk: usize, edit: &dyn Fn(&mut Value)| {
        let mut chunk = chunks[chunk].clone();
        edit(&mut chunk);
        bytes(&chunk)
    };
    let foreign = |chunk: &mut Value| chunk["lookup_key"] = json!("ab".repeat(32));
    let mut not_utf8 = bytes(&chunks[1]);
    not_utf8.insert(1, 0xFF);
    let refusals = [
        ("the chunk it holds", bytes(&chunks[0]), HELD),
        ("a chunk after a missing one", bytes(&chunks[2]), GAP),
        (
            "the next chunk of another file",
            edited(1, &foreign),
            MANIFEST,
        ),
        (
            "a held chunk of another file",
            edited(0, &foreign),
            MANIFEST,
        ),
        (
            "rows that do not follow",
            edited(1, &|chunk| chunk["aus"]["start"] = json!(0)),
            MANIFEST,
        ),
        (
            "a shot that does not follow",
            edited(1, &|chunk| chunk["shots"]["start"][0] = json!(12)),
            MANIFEST,
        ),
        (
            "no trims under a look",
            edited(1, &|chunk| {
                chunk.as_object_mut().unwrap().remove("look");
            }),
            MANIFEST,
        ),
        (
            "an unknown key",
            edited(1, &|chunk| chunk["future"] = json!(1)),
            MANIFEST,
        ),
        ("the header", header.clone(), MANIFEST),
        ("no JSON", b"{".to_vec(), MANIFEST),
        ("nothing", Vec::new(), MANIFEST),
        ("not UTF-8", not_utf8, MANIFEST),
        ("too long", vec![b' '; MAX_MANIFEST_BYTES + 1], BAD_ARGUMENT),
    ];
    let handles = Handles::new();
    let expected = Player::finished(&handles, &title).read(&handles, &title, 0);
    for (case, refused, refusal) in &refusals {
        let player = Player::live(&handles, &header);
        let append = |chunk: &[u8]| live::append(&handles, player.matcher, chunk);
        let continues = |aus: std::ops::Range<usize>| {
            for au in aus {
                let answer = player.next(&handles, &title.aus[au]);
                assert_same(&answer, &expected[au], &format!("{case}, AU {au}"));
            }
        };
        assert_eq!(code(append(&bytes(&chunks[1]))), GAP, "chunk 1 comes first");
        assert_eq!(append(&bytes(&chunks[0])).unwrap(), [11, 1, 0], "{case}");
        continues(0..5);
        assert_eq!(code(append(refused)), *refusal, "{case}");
        // Pictures 0 to 10 are AUs 0 to 11, and AU 9 is picture 12.
        continues(5..9);
        assert_eq!(player.kind(&handles, &title, 9), PENDING, "{case}");
        assert_eq!(code(append(refused)), *refusal, "{case}, at the edge");
        assert_eq!(player.next(&handles, &title.aus[9]).verdict, WAIT, "{case}");
        assert_eq!(append(&bytes(&chunks[1])).unwrap(), [34, 2, 0], "{case}");
        continues(9..20);
        assert_eq!(append(&bytes(&chunks[2])).unwrap(), [48, 3, 1], "{case}");
        // Complete: every chunk is held, and none may follow.
        for chunk in &chunks {
            assert_eq!(code(append(&bytes(chunk))), HELD, "{case}, complete");
        }
        let after = edited(2, &|chunk| chunk["index"] = json!(3));
        assert_eq!(code(append(&after)), MANIFEST, "{case}, complete");
        continues(20..48);
    }
}

#[test]
fn a_chunk_after_a_rejection_is_taken_and_the_rejection_stays() {
    let title = Title::clip(NAME);
    let handles = Handles::new();
    let (header, chunks) = live_parts(&title.manifest, &[1]);
    let live = live::open(&handles, &header).unwrap();
    live::append(&handles, live, &bytes(&chunks[0])).unwrap();
    let (pts, au) = &title.aus[0];
    let rejected = manifest::next(&handles, live, *pts, au, true).unwrap();
    assert_eq!(rejected, [REJECTED, 0, 0, 0, 0, 0, 0, 5, -1], "laced");
    let last = live::append(&handles, live, &bytes(&chunks[1])).unwrap();
    assert_eq!(last, [48, 2, 1]);
    manifest::skip_pending(&handles, live).unwrap();
    manifest::reset(&handles, live).unwrap();
    let again = manifest::next(&handles, live, *pts, au, false).unwrap();
    assert_eq!(again, rejected);
}

/// The builder is made from the header. A shot renders once its chunk came, with its own trims, and
/// what arrived stays when the manifest's handle is released.
#[test]
fn a_builder_made_from_the_header_writes_the_shots_of_later_chunks() {
    let handles = Handles::new();
    let title = Title::clip_in_seven_shots();
    let finished = Player::finished(&handles, &title);
    let (header, chunks) = live_parts(&title.manifest, &[2, 5]);
    let player = Player::live(&handles, &header);
    let render = |builder: i64, shot: usize| {
        // One L1 for every shot, so only the trims differ.
        api::render_manifest_shot(&handles, builder, shot as i32, 5, 1500, 3000)
    };
    let mut held = 0;
    for (chunk, shots) in chunks.iter().zip([2, 5, 7]) {
        for shot in held..7 {
            assert_eq!(code(render(player.builder, shot)), BAD_ARGUMENT, "{shot}");
        }
        live::append(&handles, player.matcher, &bytes(chunk)).unwrap();
        held = shots;
        for shot in 0..held {
            let expected = render(finished.builder, shot).unwrap();
            assert_eq!(render(player.builder, shot).unwrap(), expected, "{shot}");
        }
    }
    let rpus: std::collections::HashSet<_> = (0..7)
        .map(|shot| render(finished.builder, shot).unwrap().no_refresh)
        .collect();
    assert_eq!(rpus.len(), 7, "each shot has its own trims");
    assert_eq!(code(render(player.builder, 7)), BAD_ARGUMENT);
    assert_eq!(code(render(player.matcher, 0)), UNKNOWN_HANDLE);

    api::release(&handles, player.matcher).unwrap();
    let last = bytes(&chunks[2]);
    assert_eq!(
        code(live::append(&handles, player.matcher, &last)),
        UNKNOWN_HANDLE
    );
    assert_eq!(
        render(player.builder, 6).unwrap(),
        render(finished.builder, 6).unwrap()
    );
    api::release(&handles, player.builder).unwrap();
    assert_eq!(code(render(player.builder, 0)), UNKNOWN_HANDLE);
}

/// A Dolby Vision film's CM v2.9 RPUs take the look of a live manifest's shot as of a finished one's.
#[test]
fn a_live_manifests_shot_upgrades_a_delivered_rpu_as_the_finished_ones() {
    let handles = Handles::new();
    let params = api::params(81, 0, 29, 29, None, None, Some(&[0, 0, 276, 276])).unwrap();
    let cm_v29 = api::create(&handles, &params).unwrap();
    let nal = api::render_shot(&handles, cm_v29, 7, 900, 3079)
        .unwrap()
        .scene_refresh;
    for manifest in [fixture::manifest_81_look(), fixture::manifest_81()] {
        let finished = manifest::parse(&handles, &bytes(&manifest.to_json().unwrap())).unwrap();
        let (header, chunks) = live_parts(&manifest, &[1]);
        let live = live::open(&handles, &header).unwrap();
        let upgrade = |handle, shot: usize| {
            manifest::upgrade_cm_v40_look(&handles, handle, shot as i32, &nal, -1, 1)
        };
        for (shot, chunk) in chunks.iter().enumerate() {
            assert_eq!(code(upgrade(live, shot)), BAD_ARGUMENT, "not there yet");
            live::append(&handles, live, &bytes(chunk)).unwrap();
            let expected = upgrade(finished, shot).unwrap();
            assert!(expected.is_some());
            assert_eq!(upgrade(live, shot).unwrap(), expected, "shot {shot}");
        }
        assert_eq!(code(upgrade(live, 2)), BAD_ARGUMENT);
        assert_eq!(code(upgrade(live, usize::MAX)), BAD_ARGUMENT, "negative");
        api::release(&handles, live).unwrap();
        assert_eq!(code(upgrade(live, 0)), UNKNOWN_HANDLE);
    }
}

/// Every check of the source, the track and the target, with what it answers.
fn checks(handles: &Handles, h: i64) -> Vec<(&'static str, i32)> {
    let other = [0x12; 32];
    let source = |size: i64, head: &[u8], tail: &[u8], key: &[u8]| {
        manifest::check_source(handles, h, size, head, tail, key)
    };
    let track = |digest: &[u8], width: i32, num: i32| {
        manifest::check_track(handles, h, digest, width, HEIGHT, (num, 1_000_000_000))
    };
    [
        ("source", source(SIZE, &HEAD, &TAIL, &KEY)),
        ("size", source(SIZE + 1, &HEAD, &TAIL, &KEY)),
        ("head", source(SIZE, &other, &TAIL, &KEY)),
        ("tail", source(SIZE, &HEAD, &other, &KEY)),
        ("key", source(SIZE, &HEAD, &TAIL, &other)),
        ("short digest", source(SIZE, &HEAD[..31], &TAIL, &KEY)),
        ("track", track(&CODEC_PRIVATE, WIDTH, 1_000_000)),
        ("CodecPrivate", track(&other, WIDTH, 1_000_000)),
        ("width", track(&CODEC_PRIVATE, 1920, 1_000_000)),
        ("time base", track(&CODEC_PRIVATE, WIDTH, 3_000_000)),
        ("preset", manifest::check_composer(handles, h, 0)),
        ("bt2100", manifest::check_composer(handles, h, 1)),
        ("canary", manifest::check_composer(handles, h, 2)),
        ("composer 3", manifest::check_composer(handles, h, 3)),
        ("profile 8.1", manifest::check_profile_81(handles, h)),
    ]
    .map(|(check, result)| {
        (
            check,
            result.map_or_else(|error| error.code(), |()| api::OK),
        )
    })
    .to_vec()
}

/// The checks and the look's name need the header only, and answer as for a finished manifest.
#[test]
fn a_header_answers_the_checks_as_its_finished_manifest() {
    let handles = Handles::new();
    for (manifest, look, passes) in [
        (fixture::manifest(), None, "bt2100"),
        (fixture::manifest_81_look(), Some("auto"), "profile 8.1"),
    ] {
        let finished = manifest::parse(&handles, &bytes(&manifest.to_json().unwrap())).unwrap();
        let live = live::open(&handles, &live_parts(&manifest, &[]).0).unwrap();
        let answers = checks(&handles, live);
        assert_eq!(answers, checks(&handles, finished));
        for (check, answer) in answers {
            let expected = match check {
                "source" | "track" => api::OK,
                "short digest" | "composer 3" => BAD_ARGUMENT,
                _ if check == passes => api::OK,
                _ => MANIFEST,
            };
            assert_eq!(answer, expected, "{check}");
        }
        assert_eq!(
            manifest::look_name(&handles, live).unwrap().as_deref(),
            look
        );
    }
}

#[test]
fn a_header_that_does_not_parse_takes_no_handle() {
    let handles = Handles::new();
    let title = fixture::manifest();
    let (header, chunks) = live_parts(&title, &[1]);
    let mut other_mapping: Value = serde_json::from_slice(&header).unwrap();
    other_mapping["analysis"]["luminance_mapping"] = json!("pq");
    let mut unknown_key: Value = serde_json::from_slice(&header).unwrap();
    unknown_key["future"] = json!(1);
    let mut not_utf8 = header.clone();
    not_utf8.insert(1, 0xFF);
    for (case, json, refusal) in [
        ("a finished manifest", fixture::json(), MANIFEST),
        ("a chunk", bytes(&chunks[0]), MANIFEST),
        ("another mapping", bytes(&other_mapping), MANIFEST),
        ("an unknown key", bytes(&unknown_key), MANIFEST),
        ("no JSON", b"{".to_vec(), MANIFEST),
        ("not UTF-8", not_utf8, MANIFEST),
        ("too long", vec![b' '; MAX_MANIFEST_BYTES + 1], BAD_ARGUMENT),
    ] {
        assert_eq!(code(live::open(&handles, &json)), refusal, "{case}");
    }
    assert_eq!(code(manifest::parse(&handles, &header)), MANIFEST);
    assert_eq!(handles.len(), 0);
}

/// A live handle is a manifest and a matcher, but no builder, and no other handle takes a chunk.
#[test]
fn handles_of_another_kind_and_released_ones_are_code_21() {
    let handles = Handles::new();
    let title = fixture::manifest();
    let (header, chunks) = live_parts(&title, &[1]);
    let chunk = bytes(&chunks[0]);
    let (pts, au) = (fixture::PTS[0], fixture::data(0));

    let live = live::open(&handles, &header).unwrap();
    assert_eq!(
        code(manifest::create_matcher(&handles, live)),
        UNKNOWN_HANDLE
    );
    assert_eq!(
        code(api::render_shot(&handles, live, 0, 1283, 3079)),
        UNKNOWN_HANDLE
    );
    let finished = manifest::parse(&handles, &fixture::json()).unwrap();
    let matcher = manifest::create_matcher(&handles, finished).unwrap();
    let builder = manifest::create_builder(&handles, live).unwrap();
    for wrong in [finished, matcher, builder, 12_345] {
        assert_eq!(code(live::append(&handles, wrong, &chunk)), UNKNOWN_HANDLE);
    }
    for wrong in [finished, builder] {
        assert_eq!(
            code(manifest::skip_pending(&handles, wrong)),
            UNKNOWN_HANDLE
        );
    }
    // On a finished manifest's matcher a skip is a reset: AU 1 is no IRAP.
    assert_eq!(
        manifest::next(&handles, matcher, pts, &au, false).unwrap()[0],
        INJECT
    );
    manifest::skip_pending(&handles, matcher).unwrap();
    let after = manifest::next(&handles, matcher, fixture::PTS[1], &fixture::data(1), false);
    assert_eq!(after.unwrap()[0], FALLBACK);

    live::append(&handles, live, &chunk).unwrap();
    assert_eq!(
        manifest::next(&handles, live, pts, &au, false).unwrap()[0],
        INJECT
    );
    api::release(&handles, live).unwrap();
    for (case, released) in [
        (
            "append",
            live::append(&handles, live, &bytes(&chunks[1])).map(drop),
        ),
        (
            "append, no JSON",
            live::append(&handles, live, b"{").map(drop),
        ),
        (
            "next",
            manifest::next(&handles, live, pts, &au, false).map(drop),
        ),
        ("skip", manifest::skip_pending(&handles, live)),
        ("reset", manifest::reset(&handles, live)),
        (
            "source",
            manifest::check_source(&handles, live, SIZE, &HEAD, &TAIL, &KEY),
        ),
        (
            "track",
            manifest::check_track(&handles, live, &CODEC_PRIVATE, WIDTH, HEIGHT, (1, 1000)),
        ),
        ("composer", manifest::check_composer(&handles, live, 1)),
        ("profile", manifest::check_profile_81(&handles, live)),
        ("look", manifest::look_name(&handles, live).map(drop)),
        (
            "builder",
            manifest::create_builder(&handles, live).map(drop),
        ),
        ("release", api::release(&handles, live)),
    ] {
        assert_eq!(code(released), UNKNOWN_HANDLE, "{case}");
    }
    for handle in [builder, matcher, finished] {
        api::release(&handles, handle).unwrap();
    }
    assert_eq!(handles.len(), 0);
}

#[test]
fn a_panic_leaves_a_live_manifest_usable() {
    let handles = Handles::new();
    let (header, chunks) = live_parts(&fixture::manifest(), &[1]);
    let live = live::open(&handles, &header).unwrap();
    let in_the_table = crate::ffi::guard(Err(api::PANIC), || {
        live::append(&handles, PANIC_HANDLE, &bytes(&chunks[0])).map_err(|error| error.code())
    });
    assert_eq!(in_the_table, Err(99));
    // With the manifest's own lock held, which poisons it.
    let builder = manifest::create_builder(&handles, live).unwrap();
    let under_the_lock = crate::ffi::guard(api::PANIC, || {
        let matcher = handles.get(live, |entry| match entry {
            Entry::Live(matcher) => Some(Arc::clone(matcher)),
            _ => None,
        });
        let matcher = matcher.unwrap();
        let _locked = manifest::lock(&matcher);
        panic!("test panic under the lock")
    });
    assert_eq!(under_the_lock, 99);
    assert_eq!(
        live::append(&handles, live, &bytes(&chunks[0])).unwrap(),
        [4, 1, 0]
    );
    let first = manifest::next(&handles, live, fixture::PTS[0], &fixture::data(0), false);
    assert_eq!(first.unwrap(), fixture::expected_verdicts()[0]);
    assert!(api::render_manifest_shot(&handles, builder, 0, 0, 1000, 3000).is_ok());
}
