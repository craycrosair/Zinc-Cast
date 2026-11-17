//! Zinc Cast Android JNI Bridge (Phase 2 DLNA Core & Direct URL Casting)
//!
//! Provides the JNI bindings between the Android Runtime (ART) and the
//! platform-agnostic `zinc-core` library.

use jni::objects::{JClass, JString};
use jni::sys::{jint, jlong, jstring};
use jni::JNIEnv;
use serde_json::json;
use zinc_core::ZincEngine;

/// Helper to create a Java String or panic with a clear message.
fn to_jstring(env: &mut JNIEnv, s: &str) -> jstring {
    env.new_string(s)
        .expect("Failed to allocate Java String")
        .into_raw()
}

/// Helper to extract Rust String from JString safely.
fn extract_string(env: &mut JNIEnv, j_str: &JString) -> String {
    if j_str.is_null() {
        return String::new();
    }
    match env.get_string(j_str) {
        Ok(s) => s.into(),
        Err(_) => String::new(),
    }
}

// =========================================================================
// Phase 1 Baseline Diagnostic APIs
// =========================================================================

/// Returns the Zinc Cast core engine version string to Android.
#[no_mangle]
pub extern "system" fn Java_com_zinccast_app_ZincCore_nativeGetVersion(
    mut env: JNIEnv,
    _class: JClass,
) -> jstring {
    to_jstring(&mut env, zinc_core::version())
}

/// Executes a ping diagnostic roundtrip with a 64-bit nonce.
#[no_mangle]
pub extern "system" fn Java_com_zinccast_app_ZincCore_nativePing(
    _env: JNIEnv,
    _class: JClass,
    nonce: jlong,
) -> jlong {
    zinc_core::ping(nonce as u64) as jlong
}

/// Returns a formatted greeting from the Rust core.
#[no_mangle]
pub extern "system" fn Java_com_zinccast_app_ZincCore_nativeFormatGreeting(
    mut env: JNIEnv,
    _class: JClass,
    caller: JString,
) -> jstring {
    let caller_str = extract_string(&mut env, &caller);
    let greeting = zinc_core::format_greeting(&caller_str);
    to_jstring(&mut env, &greeting)
}

/// Returns core engine info.
#[no_mangle]
pub extern "system" fn Java_com_zinccast_app_ZincCore_nativeGetCoreInfo(
    mut env: JNIEnv,
    _class: JClass,
) -> jstring {
    let info = zinc_core::get_core_info();
    let formatted = format!(
        "Engine: {} | Version: {} | Initialized: {}",
        info.engine, info.version, info.initialized
    );
    to_jstring(&mut env, &formatted)
}

// =========================================================================
// Phase 2 DLNA Device Discovery APIs
// =========================================================================

/// Initiates SSDP discovery scan and returns discovered devices as a JSON string.
///
/// Signature: (I)Ljava/lang/String;
#[no_mangle]
pub extern "system" fn Java_com_zinccast_app_ZincCore_nativeStartDiscovery(
    mut env: JNIEnv,
    _class: JClass,
    timeout_secs: jint,
) -> jstring {
    let engine = ZincEngine::get_instance();
    let result = match engine.start_discovery(timeout_secs as u32) {
        Ok(devices) => json!({
            "ok": true,
            "devices": devices,
            "count": devices.len()
        }),
        Err(e) => json!({
            "ok": false,
            "error": e.to_string(),
            "devices": []
        }),
    };

    to_jstring(&mut env, &result.to_string())
}

/// Returns all currently registered and active devices as a JSON string.
///
/// Signature: ()Ljava/lang/String;
#[no_mangle]
pub extern "system" fn Java_com_zinccast_app_ZincCore_nativeGetDiscoveredDevices(
    mut env: JNIEnv,
    _class: JClass,
) -> jstring {
    let engine = ZincEngine::get_instance();
    let devices = engine.get_discovered_devices();
    let payload = json!({
        "devices": devices,
        "count": devices.len()
    });
    to_jstring(&mut env, &payload.to_string())
}

/// Selects a DLNA MediaRenderer device by its UDN.
///
/// Signature: (Ljava/lang/String;)Ljava/lang/String;
#[no_mangle]
pub extern "system" fn Java_com_zinccast_app_ZincCore_nativeSelectDevice(
    mut env: JNIEnv,
    _class: JClass,
    udn: JString,
) -> jstring {
    let udn_str = extract_string(&mut env, &udn);
    let engine = ZincEngine::get_instance();

    let result = match engine.select_device(&udn_str) {
        Ok(device) => json!({
            "ok": true,
            "device": device
        }),
        Err(e) => json!({
            "ok": false,
            "error": e.to_string()
        }),
    };

    to_jstring(&mut env, &result.to_string())
}

/// Returns the currently selected device, if any.
///
/// Signature: ()Ljava/lang/String;
#[no_mangle]
pub extern "system" fn Java_com_zinccast_app_ZincCore_nativeGetSelectedDevice(
    mut env: JNIEnv,
    _class: JClass,
) -> jstring {
    let engine = ZincEngine::get_instance();
    let device = engine.get_selected_device();
    let payload = json!({
        "device": device
    });
    to_jstring(&mut env, &payload.to_string())
}

// =========================================================================
// Phase 2 Direct URL Casting & AVTransport Control APIs
// =========================================================================

/// Casts a direct HTTP or HTTPS media URL to the selected DLNA MediaRenderer.
///
/// Signature: (Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;
#[no_mangle]
pub extern "system" fn Java_com_zinccast_app_ZincCore_nativeCastUrl(
    mut env: JNIEnv,
    _class: JClass,
    url: JString,
    title: JString,
) -> jstring {
    let media_url = extract_string(&mut env, &url);
    let media_title = extract_string(&mut env, &title);
    let title_opt = if media_title.trim().is_empty() {
        None
    } else {
        Some(media_title.as_str())
    };

    let engine = ZincEngine::get_instance();
    let result = match engine.cast_url(&media_url, title_opt) {
        Ok(()) => json!({ "ok": true }),
        Err(e) => json!({
            "ok": false,
            "error": e.to_string()
        }),
    };

    to_jstring(&mut env, &result.to_string())
}

/// Resumes playback on the selected renderer (`Play`).
///
/// Signature: ()Ljava/lang/String;
#[no_mangle]
pub extern "system" fn Java_com_zinccast_app_ZincCore_nativePlay(
    mut env: JNIEnv,
    _class: JClass,
) -> jstring {
    let engine = ZincEngine::get_instance();
    let result = match engine.play() {
        Ok(()) => json!({ "ok": true }),
        Err(e) => json!({ "ok": false, "error": e.to_string() }),
    };
    to_jstring(&mut env, &result.to_string())
}

/// Pauses playback on the selected renderer (`Pause`).
///
/// Signature: ()Ljava/lang/String;
#[no_mangle]
pub extern "system" fn Java_com_zinccast_app_ZincCore_nativePause(
    mut env: JNIEnv,
    _class: JClass,
) -> jstring {
    let engine = ZincEngine::get_instance();
    let result = match engine.pause() {
        Ok(()) => json!({ "ok": true }),
        Err(e) => json!({ "ok": false, "error": e.to_string() }),
    };
    to_jstring(&mut env, &result.to_string())
}

/// Stops playback on the selected renderer (`Stop`).
///
/// Signature: ()Ljava/lang/String;
#[no_mangle]
pub extern "system" fn Java_com_zinccast_app_ZincCore_nativeStop(
    mut env: JNIEnv,
    _class: JClass,
) -> jstring {
    let engine = ZincEngine::get_instance();
    let result = match engine.stop() {
        Ok(()) => json!({ "ok": true }),
        Err(e) => json!({ "ok": false, "error": e.to_string() }),
    };
    to_jstring(&mut env, &result.to_string())
}

/// Seeks to a specific target position in milliseconds (`Seek`).
///
/// Signature: (J)Ljava/lang/String;
#[no_mangle]
pub extern "system" fn Java_com_zinccast_app_ZincCore_nativeSeek(
    mut env: JNIEnv,
    _class: JClass,
    position_ms: jlong,
) -> jstring {
    let engine = ZincEngine::get_instance();
    let pos = position_ms.max(0) as u64;
    let result = match engine.seek(pos) {
        Ok(()) => json!({ "ok": true }),
        Err(e) => json!({ "ok": false, "error": e.to_string() }),
    };
    to_jstring(&mut env, &result.to_string())
}

/// Returns the current playback status without sending a network query.
///
/// Signature: ()Ljava/lang/String;
#[no_mangle]
pub extern "system" fn Java_com_zinccast_app_ZincCore_nativeGetPlaybackStatus(
    mut env: JNIEnv,
    _class: JClass,
) -> jstring {
    let engine = ZincEngine::get_instance();
    let status = engine.get_playback_status();
    let payload = json!({
        "status": status
    });
    to_jstring(&mut env, &payload.to_string())
}

/// Queries the renderer over the network for transport state and position, and returns the status.
///
/// Signature: ()Ljava/lang/String;
#[no_mangle]
pub extern "system" fn Java_com_zinccast_app_ZincCore_nativeRefreshPlaybackStatus(
    mut env: JNIEnv,
    _class: JClass,
) -> jstring {
    let engine = ZincEngine::get_instance();
    let result = match engine.refresh_playback_status() {
        Ok(status) => json!({
            "ok": true,
            "status": status
        }),
        Err(e) => json!({
            "ok": false,
            "error": e.to_string()
        }),
    };
    to_jstring(&mut env, &result.to_string())
}

/// Sets volume (0-100) via RenderingControl.
///
/// Signature: (I)Ljava/lang/String;
#[no_mangle]
pub extern "system" fn Java_com_zinccast_app_ZincCore_nativeSetVolume(
    mut env: JNIEnv,
    _class: JClass,
    volume: jint,
) -> jstring {
    let engine = ZincEngine::get_instance();
    let vol = volume.clamp(0, 100) as u8;
    let result = match engine.set_volume(vol) {
        Ok(()) => json!({ "ok": true }),
        Err(e) => json!({ "ok": false, "error": e.to_string() }),
    };
    to_jstring(&mut env, &result.to_string())
}

/// Gets volume (0-100) via RenderingControl. Returns -1 on error.
///
/// Signature: ()I
#[no_mangle]
pub extern "system" fn Java_com_zinccast_app_ZincCore_nativeGetVolume(
    _env: JNIEnv,
    _class: JClass,
) -> jint {
    let engine = ZincEngine::get_instance();
    match engine.get_volume() {
        Ok(vol) => vol as jint,
        Err(_) => -1,
    }
}
