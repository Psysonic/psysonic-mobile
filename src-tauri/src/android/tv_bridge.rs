//! Android TV only (`--features tv`): the bridge between the native TV screens (Kotlin,
//! `TvCore` in `src-tauri/android/tv/`) and the Rust core. Phone builds never compile it.
//!
//! The core's commands are called as they are, with the app handle Tauri gives at setup;
//! nothing in the core crates changes. Kotlin calls `TvCore.invoke(name, json)` and reads
//! the core's events with `TvCore.poll()`: no callbacks into Java, no global references.

use std::collections::VecDeque;
use std::sync::{Mutex, OnceLock};

use jni::errors::LogErrorAndDefault;
use jni::objects::{JObject, JString};
use jni::EnvUnowned;
use serde_json::{json, Value};
use tauri::{AppHandle, Listener, Manager};

use crate::audio::{commands, mix_commands, preload_commands, transport_commands, AudioEngine};

static APP: OnceLock<AppHandle> = OnceLock::new();
static EVENTS: Mutex<VecDeque<Value>> = Mutex::new(VecDeque::new());

/// Kept when Kotlin stops polling (the TV screen closed): old progress is worthless.
const MAX_QUEUED: usize = 256;

/// The core's events the TV screens follow.
const FORWARDED: &[&str] = &[
    "audio:playing",
    "audio:progress",
    "audio:ended",
    "audio:error",
    "audio:track_switched",
];

/// From the app's setup hook: keep the handle, start collecting the events.
pub fn install(app: AppHandle) {
    for name in FORWARDED {
        let event = (*name).to_string();
        app.listen_any(*name, move |e| {
            let payload: Value = serde_json::from_str(e.payload()).unwrap_or(Value::Null);
            if let Ok(mut queue) = EVENTS.lock() {
                if queue.len() >= MAX_QUEUED {
                    queue.pop_front();
                }
                queue.push_back(json!({ "event": event, "payload": payload }));
            }
        });
    }
    let _ = APP.set(app);
}

/// The ReplayGain part of a play or chain call: `gainDb`/`gainPeak` of the song (absent
/// when levelling is off or the song has none), `preGainDb` and `fallbackDb` from the settings.
struct Gain {
    db: Option<f32>,
    peak: Option<f32>,
    pre_db: f32,
    fallback_db: f32,
}

fn gain_of(args: &Value) -> Gain {
    let f = |key: &str| args[key].as_f64().map(|v| v as f32);
    Gain {
        db: f("gainDb"),
        peak: f("gainPeak"),
        pre_db: f("preGainDb").unwrap_or(0.0),
        fallback_db: f("fallbackDb").unwrap_or(0.0),
    }
}

/// The song's id and its server's index key: the engine analyses the song under them
/// (waveform, loudness), which is what AutoDJ plans its transitions from.
fn analysis_of(args: &Value) -> (Option<String>, Option<String>) {
    let s = |key: &str| {
        args[key]
            .as_str()
            .map(str::trim)
            .filter(|v| !v.is_empty())
            .map(str::to_string)
    };
    (s("trackId"), s("serverKey"))
}

fn dispatch(name: &str, args: &Value) -> Result<Value, String> {
    let app = APP.get().ok_or("core not ready")?.clone();
    match name {
        "play" => {
            let url = args["url"].as_str().ok_or("url missing")?.to_string();
            let duration = args["duration"].as_f64().unwrap_or(0.0);
            let suffix = args["suffix"].as_str().map(str::to_string);
            // A pick starts at once; the queue's own next song (`manual: false`) fades in
            // when crossfade is on.
            let manual = args["manual"].as_bool().unwrap_or(true);
            let gain = gain_of(args);
            let (track_id, server_key) = analysis_of(args);
            // AutoDJ: start past the song's quiet head and fade over the planned overlap.
            let start_secs = args["startSecs"].as_f64().filter(|s| *s > 0.05);
            // A resumed song: loaded paused exactly there, `resume` then lets it sound.
            let hold_at_start = args["holdAtStart"].as_bool().filter(|hold| *hold);
            let overlap = args["overlapSecs"].as_f64().map(|v| v as f32);
            let outgoing_fade = args["outgoingFadeSecs"].as_f64().map(|v| v as f32);
            tauri::async_runtime::block_on(commands::audio_play(
                url,
                1.0,              // volume
                duration,         // duration_hint
                gain.db,          // replay_gain_db
                gain.peak,        // replay_gain_peak
                None,             // loudness_gain_db
                gain.pre_db,      // pre_gain_db
                gain.fallback_db, // fallback_db
                manual,
                false,         // hi_res_enabled
                None,          // hi_res_crossfade_resample_hz
                track_id,      // analysis_track_id
                server_key,    // server_id
                None,          // local_original_verified
                suffix,        // stream_format_suffix
                hold_at_start, // start_paused
                start_secs,    // start_secs
                hold_at_start, // require_start_seek
                overlap,       // crossfade_secs_override
                outgoing_fade, // outgoing_fade_secs_override
                None,          // manual_autodj_blend
                None,          // album_gapless
                None,          // prepare_album_gapless
                app.clone(),
                app.state::<AudioEngine>(),
            ))?;
            Ok(Value::Null)
        }
        // Gapless: the next song queued behind the playing one; the engine switches at the
        // boundary and reports it as `audio:track_switched`. Does nothing when gapless is off.
        "chain" => {
            let url = args["url"].as_str().ok_or("url missing")?.to_string();
            let duration = args["duration"].as_f64().unwrap_or(0.0);
            let gain = gain_of(args);
            let (track_id, server_key) = analysis_of(args);
            tauri::async_runtime::block_on(commands::audio_chain_preload(
                url,
                1.0,              // volume
                duration,         // duration_hint
                gain.db,          // replay_gain_db
                gain.peak,        // replay_gain_peak
                None,             // loudness_gain_db
                gain.pre_db,      // pre_gain_db
                gain.fallback_db, // fallback_db
                false,            // hi_res_enabled
                None,             // hi_res_crossfade_resample_hz
                track_id,         // analysis_track_id
                server_key,       // server_id
                None,             // local_original_verified
                None,             // album_gapless
                app.clone(),
                app.state::<AudioEngine>(),
            ))?;
            Ok(Value::Null)
        }
        // Crossfade and AutoDJ: the next song's bytes into the engine's RAM slot ahead of
        // the fade, so it does not start on a cold stream.
        "preload" => {
            let url = args["url"].as_str().ok_or("url missing")?.to_string();
            let duration = args["duration"].as_f64().unwrap_or(0.0);
            let (track_id, server_key) = analysis_of(args);
            tauri::async_runtime::block_on(preload_commands::audio_preload(
                url,
                duration,
                track_id,
                server_key,
                None,       // local_original_verified
                Some(true), // eager
                app.clone(),
                app.state::<AudioEngine>(),
            ))?;
            Ok(Value::Null)
        }
        // AutoDJ: while the TV drives a planned transition, the engine's own early crossfade
        // stays off (it would start the next song too soon).
        "autodjSuppress" => {
            let enabled = args["enabled"].as_bool().unwrap_or(false);
            mix_commands::audio_set_autodj_suppress(enabled, app.state::<AudioEngine>());
            Ok(Value::Null)
        }
        "pause" => {
            transport_commands::audio_pause(None, app.state::<AudioEngine>());
            Ok(Value::Null)
        }
        "resume" => {
            tauri::async_runtime::block_on(transport_commands::audio_resume(
                None,
                Some(true),
                app.state::<AudioEngine>(),
                app.clone(),
            ))?;
            Ok(Value::Null)
        }
        "seek" => {
            let seconds = args["seconds"].as_f64().ok_or("seconds missing")?;
            tauri::async_runtime::block_on(transport_commands::audio_seek(
                seconds,
                app.state::<AudioEngine>(),
            ))?;
            Ok(Value::Null)
        }
        // Whether the playing or the next song needs the line: the hot cache waits meanwhile.
        "lineWanted" => Ok(Value::Bool(psysonic_core::song_line::is_wanted())),
        other => Err(format!("unknown command {other}")),
    }
}

/// `TvCore.invoke(name, argsJson)`: `{"ok": result}` or `{"error": message}`.
#[unsafe(no_mangle)]
pub extern "system" fn Java_dev_psysonic_player_TvCore_invoke<'caller>(
    mut unowned_env: EnvUnowned<'caller>,
    _this: JObject<'caller>,
    name: JString<'caller>,
    args: JString<'caller>,
) -> JObject<'caller> {
    unowned_env
        .with_env(|env| -> jni::errors::Result<JObject<'caller>> {
            let name = name.try_to_string(env)?;
            let args = args.try_to_string(env)?;
            let args: Value = serde_json::from_str(&args).unwrap_or(Value::Null);
            let reply = match dispatch(&name, &args) {
                Ok(v) => json!({ "ok": v }),
                Err(e) => json!({ "error": e }),
            };
            Ok(env.new_string(reply.to_string())?.into())
        })
        .resolve::<LogErrorAndDefault>()
}

/// `TvCore.poll()`: the events since the last call, as a JSON array.
#[unsafe(no_mangle)]
pub extern "system" fn Java_dev_psysonic_player_TvCore_poll<'caller>(
    mut unowned_env: EnvUnowned<'caller>,
    _this: JObject<'caller>,
) -> JObject<'caller> {
    unowned_env
        .with_env(|env| -> jni::errors::Result<JObject<'caller>> {
            let drained: Vec<Value> = EVENTS
                .lock()
                .map(|mut q| q.drain(..).collect())
                .unwrap_or_default();
            Ok(env.new_string(Value::Array(drained).to_string())?.into())
        })
        .resolve::<LogErrorAndDefault>()
}
