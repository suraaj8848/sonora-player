//! JNI bridge between `Native.kt` and `music-core`.
//!
//! A handle is created, used and destroyed only by `EqProcessor`, which Media3
//! drives from a single playback thread, so it is never aliased.
#[cfg(windows)]
mod win;

use jni::JNIEnv;
use jni::objects::{JByteBuffer, JByteArray, JFloatArray, JObject, JString};
use jni::sys::{JNI_FALSE, JNI_TRUE, jboolean, jint, jlong, jstring};
use music_core::dsp::{Band, Equalizer, Settings};
use music_core::link::{Query, parse};

struct Engine {
    eq: Equalizer,
    channels: usize,
    scratch: Vec<f32>,
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_app_sonora_player_Native_create(
    _env: JNIEnv,
    _this: JObject,
    rate: jint,
    channels: jint,
) -> jlong {
    let channels = channels.clamp(1, 32) as usize;
    let eq = Equalizer::new(rate.max(8000) as u32, channels, &Settings::default());
    Box::into_raw(Box::new(Engine { eq, channels, scratch: Vec::new() })) as jlong
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_app_sonora_player_Native_destroy(_env: JNIEnv, _this: JObject, handle: jlong) {
    if handle != 0 {
        // SAFETY: `handle` came from `create`, and the caller zeroes its copy.
        drop(unsafe { Box::from_raw(handle as *mut Engine) });
    }
}

/// `values` holds the seven sliders, then (frequency, gain, q) for each band.
#[unsafe(no_mangle)]
pub extern "system" fn Java_app_sonora_player_Native_apply(
    env: JNIEnv,
    _this: JObject,
    handle: jlong,
    enabled: jboolean,
    level: jboolean,
    values: JFloatArray,
) {
    // SAFETY: see the module comment.
    let Some(engine) = (unsafe { (handle as *mut Engine).as_mut() }) else { return };
    let len = env.get_array_length(&values).unwrap_or(0).clamp(0, 103) as usize;
    let mut flat = vec![0f32; len];
    if env.get_float_array_region(&values, 0, &mut flat).is_err() {
        return;
    }
    let Some((&[preamp_db, bass_boost_db, treble_db, beats, width, room, balance], bands)) = flat.split_first_chunk()
    else {
        return;
    };
    let bands = bands.as_chunks::<3>().0.iter().map(|b| Band { freq: b[0], gain_db: b[1], q: b[2] }).collect();
    engine.eq.apply(&Settings {
        enabled: enabled != JNI_FALSE,
        level: level != JNI_FALSE,
        preamp_db,
        bass_boost_db,
        treble_db,
        beats,
        width,
        room,
        balance,
        bands,
    });
}

/// A new song starts.
#[unsafe(no_mangle)]
pub extern "system" fn Java_app_sonora_player_Native_restart(_env: JNIEnv, _this: JObject, handle: jlong) {
    // SAFETY: see the module comment.
    if let Some(engine) = unsafe { (handle as *mut Engine).as_mut() } {
        engine.eq.restart();
    }
}

/// Filters `len` bytes of 16-bit PCM. Returns false, writing nothing, on bad input.
#[unsafe(no_mangle)]
pub extern "system" fn Java_app_sonora_player_Native_process(
    env: JNIEnv,
    _this: JObject,
    handle: jlong,
    input: JByteBuffer,
    offset: jint,
    output: JByteBuffer,
    len: jint,
) -> jboolean {
    // SAFETY: see the module comment.
    let Some(engine) = (unsafe { (handle as *mut Engine).as_mut() }) else { return JNI_FALSE };
    let (Ok(offset), Ok(len)) = (usize::try_from(offset), usize::try_from(len)) else { return JNI_FALSE };
    let (Ok(src), Ok(src_cap), Ok(dst), Ok(dst_cap)) = (
        env.get_direct_buffer_address(&input),
        env.get_direct_buffer_capacity(&input),
        env.get_direct_buffer_address(&output),
        env.get_direct_buffer_capacity(&output),
    ) else {
        return JNI_FALSE;
    };
    let fits = offset.checked_add(len).is_some_and(|end| end <= src_cap) && len <= dst_cap;
    if !fits || len % (2 * engine.channels) != 0 {
        return JNI_FALSE;
    }
    // SAFETY: both ranges were bounds-checked, and Media3 uses separate buffers.
    let (src, dst) = unsafe {
        (std::slice::from_raw_parts(src.add(offset), len), std::slice::from_raw_parts_mut(dst, len))
    };
    engine.scratch.clear();
    engine.scratch.extend(src.as_chunks::<2>().0.iter().map(|b| f32::from(i16::from_ne_bytes(*b)) / 32768.0));
    engine.eq.process(&mut engine.scratch);
    for (out, s) in dst.as_chunks_mut::<2>().0.iter_mut().zip(&engine.scratch) {
        out.copy_from_slice(&((s * 32768.0).round().clamp(-32768.0, 32767.0) as i16).to_ne_bytes());
    }
    JNI_TRUE
}

/// Classifies search-box text as "kind|value". Returns null if Java cannot supply the text.
#[unsafe(no_mangle)]
pub extern "system" fn Java_app_sonora_player_Native_parseLink(
    mut env: JNIEnv,
    _this: JObject,
    text: JString,
) -> jstring {
    let Ok(text) = env.get_string(&text).map(String::from) else { return std::ptr::null_mut() };
    let (kind, value) = match parse(&text) {
        Query::Empty => ("empty", String::new()),
        Query::Search(q) => ("search", q),
        Query::YoutubeVideo { id, .. } => ("video", id),
        Query::YoutubePlaylist(id) => ("playlist", id),
        Query::YoutubeMix { list, video } => ("mix", format!("{list} {}", video.unwrap_or_default())),
        Query::YoutubePage(id) => ("page", id),
        Query::SpotifyTrack(id) => ("spotify-track", id),
        Query::SpotifyAlbum(id) => ("spotify-album", id),
        Query::SpotifyPlaylist(id) => ("spotify-playlist", id),
        Query::UnsupportedLink(u) => ("unsupported", u),
    };
    env.new_string(format!("{kind}|{value}")).map_or(std::ptr::null_mut(), |s| s.into_raw())
}

/// The short form of a YouTube Music answer, or null if it cannot be read.
#[unsafe(no_mangle)]
pub extern "system" fn Java_app_sonora_player_Native_readPage(env: JNIEnv, _this: JObject, answer: JByteArray) -> jstring {
    let Ok(bytes) = env.convert_byte_array(&answer) else { return std::ptr::null_mut() };
    let short = std::panic::catch_unwind(|| music_core::pages::read(&bytes)).ok().flatten();
    short.and_then(|s| env.new_string(s).ok()).map_or(std::ptr::null_mut(), |s| s.into_raw())
}
