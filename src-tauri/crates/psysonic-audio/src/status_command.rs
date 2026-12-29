//! What the engine plays right now, for a web view that starts while music is on: iOS ends the
//! web process on its own, the engine goes on, and the new page took itself for paused.

use std::sync::atomic::Ordering;

use tauri::State;

use super::engine::AudioEngine;
use super::playback_rate::content_position_from_samples;
use super::state::active_sample_counter;

#[derive(Debug, Clone, PartialEq, serde::Serialize, specta::Type)]
#[serde(rename_all = "camelCase")]
pub struct AudioEngineStatus {
    pub track_id: String,
    pub server_id: Option<String>,
    pub paused: bool,
    pub position_secs: f64,
    pub duration_secs: f64,
}

/// The song the engine holds; `None` with nothing loaded, a song that is over, or a station.
pub fn engine_status(state: &AudioEngine) -> Option<AudioEngineStatus> {
    if state.radio_state.lock().unwrap().is_some() {
        return None;
    }
    let track_id = state.current_analysis_track_id.lock().unwrap().clone()?;
    let server_id = state.current_playback_server_id.lock().unwrap().clone();
    let current = state.current.lock().unwrap();
    let sink = current.sink.as_ref()?;
    if sink.empty() {
        return None;
    }
    let samples = active_sample_counter(
        &state.chained_sample_counter,
        &state.generation,
        &state.samples_played,
    )
    .load(Ordering::Relaxed);
    let position_secs = current.paused_at.unwrap_or_else(|| {
        content_position_from_samples(
            samples,
            state.current_sample_rate.load(Ordering::Relaxed),
            state.current_channels.load(Ordering::Relaxed),
            &state.playback_rate,
        )
    });
    Some(AudioEngineStatus {
        track_id,
        server_id,
        paused: sink.is_paused(),
        position_secs: position_secs.min(current.duration_secs.max(0.0)),
        duration_secs: current.duration_secs,
    })
}

#[tauri::command]
#[specta::specta]
pub fn audio_engine_status(state: State<'_, AudioEngine>) -> Option<AudioEngineStatus> {
    engine_status(&state)
}

#[cfg(test)]
mod tests {
    use std::sync::Arc;

    use super::*;
    use crate::stream_idle::tests::minimal_engine;

    fn playing_engine() -> (AudioEngine, impl Sized) {
        let engine = minimal_engine();
        let (player, output) = rodio::Player::new();
        player.append(rodio::source::Zero::new(
            std::num::NonZero::new(2).unwrap(),
            std::num::NonZero::new(44_100).unwrap(),
        ));
        *engine.current_analysis_track_id.lock().unwrap() = Some("song".into());
        *engine.current_playback_server_id.lock().unwrap() = Some("server".into());
        engine
            .samples_played
            .store(44_100 * 2 * 12, Ordering::Relaxed);
        {
            let mut current = engine.current.lock().unwrap();
            current.sink = Some(Arc::new(player));
            current.duration_secs = 200.0;
        }
        (engine, output)
    }

    #[test]
    fn a_new_page_learns_which_song_plays_and_where_it_is() {
        let (engine, _output) = playing_engine();
        let status = engine_status(&engine).unwrap();
        assert_eq!(status.track_id, "song");
        assert_eq!(status.server_id.as_deref(), Some("server"));
        assert!(!status.paused);
        assert!((status.position_secs - 12.0).abs() < 0.01, "{status:?}");
    }

    #[test]
    fn a_paused_song_says_so_and_keeps_its_place() {
        let (engine, _output) = playing_engine();
        {
            let mut current = engine.current.lock().unwrap();
            current.sink.as_ref().unwrap().pause();
            current.paused_at = Some(7.0);
        }
        let status = engine_status(&engine).unwrap();
        assert!(status.paused);
        assert_eq!(status.position_secs, 7.0);
    }

    #[test]
    fn an_engine_with_nothing_loaded_has_no_song() {
        assert_eq!(engine_status(&minimal_engine()), None);
    }
}
