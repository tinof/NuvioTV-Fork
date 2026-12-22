//! The JNI entry points of `com.nuvio.tv.core.player.DoviRpuBuilder` (static methods: Kotlin
//! `@JvmStatic` on an object). Each one moves values between Java and `api.rs` inside
//! [`guard`], so a panic returns code 99 instead of unwinding into the JVM. The playback
//! manifest's exports (`nativeManifest*`, `nativeMatcher*`, DV4.6) call `manifest.rs`;
//! `nativeRenderManifestShot` (DV4.14) writes a manifest's shot with its look, and
//! `nativeUpgradeCmV40Look` (DV8.5) puts that look into an RPU a Dolby Vision track delivers.
//! `nativeLiveManifest*` and `nativeMatcherSkipPending` (DV4.20) are for a manifest that is still
//! being made (`live.rs`).

use std::panic::{catch_unwind, AssertUnwindSafe};
use std::ptr;

use jni::objects::{JByteArray, JClass, JIntArray, JLongArray, JObject};
use jni::sys::{jboolean, jbyteArray, jdouble, jint, jintArray, jlong, jobjectArray, jstring};
use jni::JNIEnv;

use crate::api::{self, WrapperError, HANDLES, OK, PANIC};
use crate::cm_upgrade;
use crate::live::{self, APPENDED_LEN};
use crate::manifest::{self, DIGEST_BYTES, MAX_MANIFEST_BYTES, VERDICT_LEN};

/// `body`'s value, or `on_panic` when it panics. The panic hook still runs (its message goes to
/// stderr, which Android discards).
pub(crate) fn guard<T>(on_panic: T, body: impl FnOnce() -> T) -> T {
    catch_unwind(AssertUnwindSafe(body)).unwrap_or(on_panic)
}

/// A handle, or the negated code (`nativeCreate*`).
pub(crate) fn handle_or_code(result: api::Result<i64>) -> jlong {
    result.unwrap_or_else(|error| -jlong::from(error.code()))
}

/// 0, or the code.
pub(crate) fn code(result: api::Result<()>) -> jint {
    result.map_or_else(|error| error.code(), |()| OK)
}

/// A failed JNI call as code 22. A failed array allocation or access leaves a Java exception
/// pending; it is cleared so that the code, not an exception, reaches Kotlin.
fn checked<T>(env: &mut JNIEnv<'_>, result: jni::errors::Result<T>) -> api::Result<T> {
    result.map_err(|error| {
        if env.exception_check().unwrap_or(true) {
            let _ = env.exception_clear();
        }
        WrapperError::Jni(error.to_string())
    })
}

/// Longer than any array argument; a longer one is refused (code 20) without being read.
const MAX_INT_ARGS: i32 = 16;

/// An optional `int[]` argument: `None` for null.
fn read_ints(env: &mut JNIEnv<'_>, array: &JIntArray<'_>) -> api::Result<Option<Vec<i32>>> {
    if array.is_null() {
        return Ok(None);
    }
    let length = env.get_array_length(array);
    let length = checked(env, length)?;
    if length > MAX_INT_ARGS {
        return Err(WrapperError::BadArgument(format!(
            "{length} values in an int[] argument"
        )));
    }
    let mut values = vec![0; length.max(0) as usize];
    let read = env.get_int_array_region(array, 0, &mut values);
    checked(env, read)?;
    Ok(Some(values))
}

/// Writes `values` to `out`, which must hold exactly `values.len()` ints.
fn write_ints(env: &mut JNIEnv<'_>, out: &JIntArray<'_>, values: &[i32]) -> api::Result<()> {
    if out.is_null() {
        return Err(WrapperError::BadArgument("null out array".into()));
    }
    let length = env.get_array_length(out);
    if checked(env, length)? as usize != values.len() {
        return Err(WrapperError::BadArgument(format!(
            "out array needs {} values",
            values.len()
        )));
    }
    let written = env.set_int_array_region(out, 0, values);
    checked(env, written)
}

/// A `byte[]` argument of at most `max` bytes, copied. Null, or longer than `max`, is code 20,
/// and a longer array is not read.
fn read_bytes(env: &mut JNIEnv<'_>, array: &JByteArray<'_>, max: usize) -> api::Result<Vec<u8>> {
    if array.is_null() {
        return Err(WrapperError::BadArgument("null byte[] argument".into()));
    }
    let length = env.get_array_length(array);
    let length = checked(env, length)?;
    if usize::try_from(length).map_or(true, |length| length > max) {
        return Err(WrapperError::BadArgument(format!(
            "{length} bytes in a byte[] argument, at most {max}"
        )));
    }
    let bytes = env.convert_byte_array(array);
    checked(env, bytes)
}

/// `length` bytes of `array` from `offset`, copied; code 20 for null or a range outside the array.
fn read_region(
    env: &mut JNIEnv<'_>,
    array: &JByteArray<'_>,
    offset: jint,
    length: jint,
) -> api::Result<Vec<u8>> {
    if array.is_null() {
        return Err(WrapperError::BadArgument("null data".into()));
    }
    let total = env.get_array_length(array);
    let total = checked(env, total)?;
    if offset < 0 || length < 0 || i64::from(offset) + i64::from(length) > i64::from(total) {
        return Err(WrapperError::BadArgument(format!(
            "bytes {offset}..+{length} of a {total}-byte array"
        )));
    }
    let mut bytes = vec![0; length as usize];
    let read = env.get_byte_array_region(array, offset, &mut bytes);
    checked(env, read)?;
    // jbyte is i8; the same allocation, reinterpreted value by value.
    Ok(bytes.into_iter().map(|byte| byte as u8).collect())
}

/// Code 20 unless `out` is a `long[]` of exactly `length` values.
fn check_longs(env: &mut JNIEnv<'_>, out: &JLongArray<'_>, length: usize) -> api::Result<()> {
    if out.is_null() {
        return Err(WrapperError::BadArgument("null out array".into()));
    }
    let actual = env.get_array_length(out);
    if checked(env, actual)? as usize != length {
        return Err(WrapperError::BadArgument(format!(
            "out array needs {length} values"
        )));
    }
    Ok(())
}

#[no_mangle]
pub extern "system" fn Java_com_nuvio_tv_core_player_DoviRpuBuilder_nativeVersion<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
) -> jstring {
    guard(ptr::null_mut(), || {
        let version = env.new_string(api::VERSION);
        match checked(&mut env, version) {
            Ok(version) => version.into_raw(),
            Err(_) => ptr::null_mut(),
        }
    })
}

#[no_mangle]
pub extern "system" fn Java_com_nuvio_tv_core_player_DoviRpuBuilder_nativeCreateStatic84<'local>(
    _env: JNIEnv<'local>,
    _class: JClass<'local>,
    composer: jint,
) -> jlong {
    guard(-jlong::from(PANIC), || {
        handle_or_code(api::create_static_84(&HANDLES, composer))
    })
}

#[no_mangle]
#[allow(clippy::too_many_arguments)]
pub extern "system" fn Java_com_nuvio_tv_core_player_DoviRpuBuilder_nativeCreate<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    profile: jint,
    composer: jint,
    cm_version: jint,
    l1_avg_cm_version: jint,
    level6: JIntArray<'local>,
    source_range: JIntArray<'local>,
    level5: JIntArray<'local>,
    source_primaries: jint,
) -> jlong {
    guard(-jlong::from(PANIC), || {
        handle_or_code((|| {
            let level6 = read_ints(&mut env, &level6)?;
            let source_range = read_ints(&mut env, &source_range)?;
            let level5 = read_ints(&mut env, &level5)?;
            let params = api::params_with_primaries(
                profile,
                composer,
                cm_version,
                l1_avg_cm_version,
                level6.as_deref(),
                source_range.as_deref(),
                level5.as_deref(),
                source_primaries,
            )?;
            api::create(&HANDLES, &params)
        })())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_nuvio_tv_core_player_DoviRpuBuilder_nativeStatic84L1<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
) -> jintArray {
    guard(ptr::null_mut(), || {
        let result = (|| {
            let array = env.new_int_array(3);
            let array = checked(&mut env, array)?;
            write_ints(&mut env, &array, &api::static_84_l1())?;
            Ok::<_, WrapperError>(array)
        })();
        result.map_or(ptr::null_mut(), JIntArray::into_raw)
    })
}

/// `[sceneRefresh, noRefresh]` as a Java `byte[][]`.
fn shot_arrays(env: &mut JNIEnv<'_>, nals: &api::ShotNals) -> api::Result<jobjectArray> {
    let class = env.find_class("[B");
    let class = checked(env, class)?;
    let array = env.new_object_array(2, &class, JObject::null());
    let array = checked(env, array)?;
    for (index, nal) in [&nals.scene_refresh, &nals.no_refresh]
        .into_iter()
        .enumerate()
    {
        let bytes = env.byte_array_from_slice(nal);
        let bytes = checked(env, bytes)?;
        let set = env.set_object_array_element(&array, index as i32, &bytes);
        checked(env, set)?;
        let _ = env.delete_local_ref(bytes);
    }
    Ok(array.into_raw())
}

#[no_mangle]
pub extern "system" fn Java_com_nuvio_tv_core_player_DoviRpuBuilder_nativeRenderShot<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    handle: jlong,
    min_pq: jint,
    avg_pq: jint,
    max_pq: jint,
    code_out: JIntArray<'local>,
) -> jobjectArray {
    let result = guard(Err(PANIC), || {
        let nals = api::render_shot(&HANDLES, handle, min_pq, avg_pq, max_pq);
        nals.and_then(|nals| shot_arrays(&mut env, &nals))
            .map_err(|error| error.code())
    });
    match result {
        Ok(array) => array,
        Err(code) => {
            // Without a usable codeOut, Kotlin still sees null.
            guard((), || {
                let _ = write_ints(&mut env, &code_out, &[code]);
            });
            ptr::null_mut()
        }
    }
}

/// DV4.14: shot `shot` of a manifest's builder with the trims of the manifest's look; without a
/// look, the same bytes as `nativeRenderShot`. Null with `codeOut[0]` set on a failure.
#[no_mangle]
pub extern "system" fn Java_com_nuvio_tv_core_player_DoviRpuBuilder_nativeRenderManifestShot<
    'local,
>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    handle: jlong,
    shot: jint,
    min_pq: jint,
    avg_pq: jint,
    max_pq: jint,
    code_out: JIntArray<'local>,
) -> jobjectArray {
    let result = guard(Err(PANIC), || {
        let nals = api::render_manifest_shot(&HANDLES, handle, shot, min_pq, avg_pq, max_pq);
        nals.and_then(|nals| shot_arrays(&mut env, &nals))
            .map_err(|error| error.code())
    });
    match result {
        Ok(array) => array,
        Err(code) => {
            // Without a usable codeOut, Kotlin still sees null.
            guard((), || {
                let _ = write_ints(&mut env, &code_out, &[code]);
            });
            ptr::null_mut()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_nuvio_tv_core_player_DoviRpuBuilder_nativeHdr10PlusL1<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    payload: JByteArray<'local>,
    peak_source: jint,
    cm_version: jint,
    out: JIntArray<'local>,
) -> jint {
    guard(PANIC, || {
        code((|| {
            if payload.is_null() {
                return Err(WrapperError::BadArgument("null payload".into()));
            }
            let bytes = env.convert_byte_array(&payload);
            let bytes = checked(&mut env, bytes)?;
            let l1 = api::hdr10plus_l1(&bytes, peak_source, cm_version)?;
            write_ints(&mut env, &out, &l1)
        })())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_nuvio_tv_core_player_DoviRpuBuilder_nativeHdr10PlusFrame<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    payload: JByteArray<'local>,
    peak_source: jint,
    cm_version: jint,
    out: JIntArray<'local>,
) -> jint {
    guard(PANIC, || {
        code((|| {
            if payload.is_null() {
                return Err(WrapperError::BadArgument("null payload".into()));
            }
            let bytes = env.convert_byte_array(&payload);
            let bytes = checked(&mut env, bytes)?;
            let frame = api::hdr10plus_frame(&bytes, peak_source, cm_version)?;
            write_ints(&mut env, &out, &frame)
        })())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_nuvio_tv_core_player_DoviRpuBuilder_nativeSourceRange81<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    min_nits: jdouble,
    max_nits: jdouble,
    out: JIntArray<'local>,
) -> jint {
    guard(PANIC, || {
        code(write_ints(
            &mut env,
            &out,
            &api::source_range_81(min_nits, max_nits),
        ))
    })
}

#[no_mangle]
pub extern "system" fn Java_com_nuvio_tv_core_player_DoviRpuBuilder_nativeRelease<'local>(
    _env: JNIEnv<'local>,
    _class: JClass<'local>,
    handle: jlong,
) -> jint {
    guard(PANIC, || code(api::release(&HANDLES, handle)))
}

#[no_mangle]
pub extern "system" fn Java_com_nuvio_tv_core_player_DoviRpuBuilder_nativeManifestParse<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    json: JByteArray<'local>,
) -> jlong {
    guard(-jlong::from(PANIC), || {
        handle_or_code((|| {
            let json = read_bytes(&mut env, &json, MAX_MANIFEST_BYTES)?;
            manifest::parse(&HANDLES, &json)
        })())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_nuvio_tv_core_player_DoviRpuBuilder_nativeManifestCheckSource<
    'local,
>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    handle: jlong,
    size_bytes: jlong,
    head_sha256: JByteArray<'local>,
    tail_sha256: JByteArray<'local>,
    lookup_key: JByteArray<'local>,
) -> jint {
    guard(PANIC, || {
        code((|| {
            let head = read_bytes(&mut env, &head_sha256, DIGEST_BYTES)?;
            let tail = read_bytes(&mut env, &tail_sha256, DIGEST_BYTES)?;
            let key = read_bytes(&mut env, &lookup_key, DIGEST_BYTES)?;
            manifest::check_source(&HANDLES, handle, size_bytes, &head, &tail, &key)
        })())
    })
}

#[no_mangle]
#[allow(clippy::too_many_arguments)]
pub extern "system" fn Java_com_nuvio_tv_core_player_DoviRpuBuilder_nativeManifestCheckTrack<
    'local,
>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    handle: jlong,
    codec_private_sha256: JByteArray<'local>,
    width: jint,
    height: jint,
    time_base_num: jint,
    time_base_den: jint,
) -> jint {
    guard(PANIC, || {
        code((|| {
            let digest = read_bytes(&mut env, &codec_private_sha256, DIGEST_BYTES)?;
            let time_base = (time_base_num, time_base_den);
            manifest::check_track(&HANDLES, handle, &digest, width, height, time_base)
        })())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_nuvio_tv_core_player_DoviRpuBuilder_nativeManifestCheckComposer<
    'local,
>(
    _env: JNIEnv<'local>,
    _class: JClass<'local>,
    handle: jlong,
    composer: jint,
) -> jint {
    guard(PANIC, || {
        code(manifest::check_composer(&HANDLES, handle, composer))
    })
}

/// DV4.10: 0 for an 8.1 manifest, 8 for an 8.4 one.
#[no_mangle]
pub extern "system" fn Java_com_nuvio_tv_core_player_DoviRpuBuilder_nativeManifestCheckProfile81<
    'local,
>(
    _env: JNIEnv<'local>,
    _class: JClass<'local>,
    handle: jlong,
) -> jint {
    guard(PANIC, || code(manifest::check_profile_81(&HANDLES, handle)))
}

#[no_mangle]
pub extern "system" fn Java_com_nuvio_tv_core_player_DoviRpuBuilder_nativeManifestCreateBuilder<
    'local,
>(
    _env: JNIEnv<'local>,
    _class: JClass<'local>,
    handle: jlong,
) -> jlong {
    guard(-jlong::from(PANIC), || {
        handle_or_code(manifest::create_builder(&HANDLES, handle))
    })
}

/// DV4.14: the name of the manifest's look. Null with `codeOut[0]` 0 for a manifest without a look,
/// null with the code when the call failed.
#[no_mangle]
pub extern "system" fn Java_com_nuvio_tv_core_player_DoviRpuBuilder_nativeManifestLookName<
    'local,
>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    handle: jlong,
    code_out: JIntArray<'local>,
) -> jstring {
    let result = guard(Err(PANIC), || {
        (|| match manifest::look_name(&HANDLES, handle)? {
            Some(name) => {
                let name = env.new_string(name);
                Ok(checked(&mut env, name)?.into_raw())
            }
            None => Ok(ptr::null_mut()),
        })()
        .map_err(|error: WrapperError| error.code())
    });
    let (name, code) = match result {
        Ok(name) => (name, OK),
        Err(code) => (ptr::null_mut(), code),
    };
    // Without a usable codeOut, Kotlin still sees the name or null.
    guard((), || {
        let _ = write_ints(&mut env, &code_out, &[code]);
    });
    name
}

#[no_mangle]
pub extern "system" fn Java_com_nuvio_tv_core_player_DoviRpuBuilder_nativeMatcherCreate<'local>(
    _env: JNIEnv<'local>,
    _class: JClass<'local>,
    manifest_handle: jlong,
) -> jlong {
    guard(-jlong::from(PANIC), || {
        handle_or_code(manifest::create_matcher(&HANDLES, manifest_handle))
    })
}

/// The arguments are checked before the matcher sees the AU, so a refused call (code 20) leaves
/// its state as it was. Only a failure to write `out` (code 22) comes after the matcher moved on.
#[no_mangle]
#[allow(clippy::too_many_arguments)]
pub extern "system" fn Java_com_nuvio_tv_core_player_DoviRpuBuilder_nativeMatcherNext<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    handle: jlong,
    pts: jlong,
    data: JByteArray<'local>,
    offset: jint,
    length: jint,
    laced: jboolean,
    out: JLongArray<'local>,
) -> jint {
    guard(PANIC, || {
        code((|| {
            check_longs(&mut env, &out, VERDICT_LEN)?;
            let bytes = read_region(&mut env, &data, offset, length)?;
            let verdict = manifest::next(&HANDLES, handle, pts, &bytes, laced != 0)?;
            let written = env.set_long_array_region(&out, 0, &verdict);
            checked(&mut env, written)
        })())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_nuvio_tv_core_player_DoviRpuBuilder_nativeMatcherReset<'local>(
    _env: JNIEnv<'local>,
    _class: JClass<'local>,
    handle: jlong,
) -> jint {
    guard(PANIC, || code(manifest::reset(&HANDLES, handle)))
}

/// DV4.20: after a pending verdict, go on with the next AU. The matcher waits for an IRAP again.
#[no_mangle]
pub extern "system" fn Java_com_nuvio_tv_core_player_DoviRpuBuilder_nativeMatcherSkipPending<
    'local,
>(
    _env: JNIEnv<'local>,
    _class: JClass<'local>,
    handle: jlong,
) -> jint {
    guard(PANIC, || code(manifest::skip_pending(&HANDLES, handle)))
}

/// DV4.20: a live manifest from its header's JSON, under one handle that is also its matcher.
#[no_mangle]
pub extern "system" fn Java_com_nuvio_tv_core_player_DoviRpuBuilder_nativeLiveManifestOpen<
    'local,
>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    header: JByteArray<'local>,
) -> jlong {
    guard(-jlong::from(PANIC), || {
        handle_or_code((|| {
            let header = read_bytes(&mut env, &header, MAX_MANIFEST_BYTES)?;
            live::open(&HANDLES, &header)
        })())
    })
}

/// DV4.20: the live manifest's next chunk. `out` is a `long[3]` ([`live::append`]), written on code 0
/// only. The arguments are checked before the chunk is added, so only a failure to write `out`
/// (code 22) comes after the manifest took it; the same chunk is code 9 then.
#[no_mangle]
pub extern "system" fn Java_com_nuvio_tv_core_player_DoviRpuBuilder_nativeLiveManifestAppend<
    'local,
>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    handle: jlong,
    chunk: JByteArray<'local>,
    out: JLongArray<'local>,
) -> jint {
    guard(PANIC, || {
        code((|| {
            check_longs(&mut env, &out, APPENDED_LEN)?;
            let chunk = read_bytes(&mut env, &chunk, MAX_MANIFEST_BYTES)?;
            let appended = live::append(&HANDLES, handle, &chunk)?;
            let written = env.set_long_array_region(&out, 0, &appended);
            checked(&mut env, written)
        })())
    })
}

/// `nativeUpgradeCmV40`: the RPU NAL in `nal[offset..offset + length]` with the CM v4.0 extension
/// (`cm_upgrade.rs`), as a new array. Null with `codeOut[0]` 0 when the RPU stays as it is, null
/// with the code when the call failed.
#[no_mangle]
pub extern "system" fn Java_com_nuvio_tv_core_player_DoviRpuBuilder_nativeUpgradeCmV40<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    nal: JByteArray<'local>,
    offset: jint,
    length: jint,
    source_primaries: jint,
    l8_from_l2: jint,
    code_out: JIntArray<'local>,
) -> jbyteArray {
    let result = guard(Err(PANIC), || {
        (|| {
            let bytes = read_region(&mut env, &nal, offset, length)?;
            match cm_upgrade::upgrade_cm_v40(&bytes, source_primaries, l8_from_l2)? {
                Some(upgraded) => {
                    let array = env.byte_array_from_slice(&upgraded);
                    Ok(checked(&mut env, array)?.into_raw())
                }
                None => Ok(ptr::null_mut()),
            }
        })()
        .map_err(|error: WrapperError| error.code())
    });
    let (array, code) = match result {
        Ok(array) => (array, OK),
        Err(code) => (ptr::null_mut(), code),
    };
    // Without a usable codeOut, Kotlin still sees the array or null.
    guard((), || {
        let _ = write_ints(&mut env, &code_out, &[code]);
    });
    array
}

/// `nativeUpgradeCmV40Look` (DV8.5): `nativeUpgradeCmV40` with the look of shot `shot` of the
/// manifest under `manifest` (`manifest::upgrade_cm_v40_look`). `out` is an `int[2]`: the code, and
/// the flags ([`cm_upgrade::FLAG_OVERSHOOT`]). Null with `out` `[0, 0]` when the RPU stays as it is,
/// null with the code when the call failed.
#[no_mangle]
#[allow(clippy::too_many_arguments)]
pub extern "system" fn Java_com_nuvio_tv_core_player_DoviRpuBuilder_nativeUpgradeCmV40Look<
    'local,
>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    nal: JByteArray<'local>,
    offset: jint,
    length: jint,
    source_primaries: jint,
    l8_from_l2: jint,
    manifest: jlong,
    shot: jint,
    out: JIntArray<'local>,
) -> jbyteArray {
    let result = guard(Err(PANIC), || {
        (|| {
            let bytes = read_region(&mut env, &nal, offset, length)?;
            let upgraded = manifest::upgrade_cm_v40_look(
                &HANDLES,
                manifest,
                shot,
                &bytes,
                source_primaries,
                l8_from_l2,
            )?;
            match upgraded {
                Some(upgraded) => {
                    let array = env.byte_array_from_slice(&upgraded.nal);
                    Ok((checked(&mut env, array)?.into_raw(), upgraded.flags()))
                }
                None => Ok((ptr::null_mut(), 0)),
            }
        })()
        .map_err(|error: WrapperError| error.code())
    });
    let (array, values) = match result {
        Ok((array, flags)) => (array, [OK, flags]),
        Err(code) => (ptr::null_mut(), [code, 0]),
    };
    // Without a usable out, Kotlin still sees the array or null.
    guard((), || {
        let _ = write_ints(&mut env, &out, &values);
    });
    array
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::api::{Handles, PANIC_HANDLE};

    #[test]
    fn a_panic_is_code_99_at_every_kind_of_entry() {
        let builders = Handles::new();
        let handle = api::create_static_84(&builders, 1).unwrap();
        let [min, avg, max] = api::static_84_l1();
        // The bodies of nativeRelease, nativeCreate* and nativeRenderShot, with a panic in the
        // handle table (cfg(test) only).
        let release = guard(PANIC, || code(api::release(&builders, PANIC_HANDLE)));
        assert_eq!(release, 99);
        let create = guard(-jlong::from(PANIC), || -> jlong { panic!("test panic") });
        assert_eq!(create, -99);
        let render = guard(Err(PANIC), || {
            api::render_shot(&builders, PANIC_HANDLE, min, avg, max).map_err(|e| e.code())
        });
        assert_eq!(render, Err(99));
        // The table survives the panics: the lock is not poisoned for later calls.
        assert!(api::render_shot(&builders, handle, min, avg, max).is_ok());
        assert_eq!(code(api::release(&builders, handle)), OK);
    }

    #[test]
    fn results_become_handles_and_codes() {
        assert_eq!(handle_or_code(Ok(5)), 5);
        assert_eq!(handle_or_code(Err(WrapperError::UnknownHandle(5))), -21);
        assert_eq!(
            handle_or_code(Err(
                dovi_rpu_builder::Error::OutOfRange(String::new()).into()
            )),
            -3
        );
        assert_eq!(code(Ok(())), 0);
        assert_eq!(code(Err(WrapperError::Jni(String::new()))), 22);
    }
}
