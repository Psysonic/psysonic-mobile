//! Source-selection logic for `audio_play`: given a URL + various caches +
//! Subsonic hints, decide whether to play from in-memory bytes, a seekable
//! local file, a seekable RangedHttpSource, or a non-seekable streaming reader.

use std::sync::atomic::{AtomicBool, AtomicU64, AtomicUsize, Ordering};
use std::sync::{Arc, Mutex};
use std::time::Duration;

use ringbuf::traits::Split;
use ringbuf::{HeapCons, HeapRb};
use symphonia::core::io::MediaSource;
use tauri::{AppHandle, Emitter, State};

use super::analysis_dispatch::{
    prepare_playback_analysis, source_analysis_allowed, spawn_track_analysis_bytes,
    spawn_track_analysis_file, TrackAnalysisOrigin,
};
use super::engine::{audio_http_client, AudioEngine, PlaybackHttpHeaders};
use super::helpers::{
    content_type_to_hint, fetch_data, format_hint_from_content_disposition,
    normalize_audio_extension_for_hint, normalize_stream_suffix_for_hint, same_playback_target,
    sniff_stream_format_extension, STREAM_FORMAT_SNIFF_PROBE_BYTES,
};
use super::stream::{
    ranged_download_task, track_download_task, AudioStreamReader, LocalFileSource,
    RangedHttpSource, TRACK_STALL_TIMEOUT_SECS, TRACK_STREAM_MAX_BUF_CAPACITY,
    TRACK_STREAM_MIN_BUF_CAPACITY,
};

/// What `audio_play` will hand to `build_source` / `build_streaming_source`.
pub(crate) enum PlayInput {
    Bytes(Vec<u8>),
    /// Seekable on-demand source — `RangedHttpSource` for HTTP streams,
    /// `LocalFileSource` for `psysonic-local://` files. Goes through
    /// `build_streaming_source` (no iTunSMPB scan, since we don't have the
    /// bytes in memory; chained-track gapless trim still applies via the
    /// re-played `Bytes` path on the next start).
    SeekableMedia {
        reader: Box<dyn MediaSource>,
        format_hint: Option<String>,
        tag: &'static str,
        download_control: Option<Arc<super::stream::StreamDownloadControl>>,
        /// Source can cheaply seek to EOF (local file). Drives whether Ogg keeps
        /// seekability through the probe so its seek path does not panic.
        random_access: bool,
        /// When set, Symphonia probe waits for moov (tail or fast-start prefix).
        mp4_probe_gate: Option<super::stream::RangedMp4ProbeGate>,
        /// The reader's own playback generation, where it has one. Lets the
        /// decoder tell a skipped track from a truncated stream at end of media.
        /// `None` for a plain local file: it cannot be superseded mid-read, so
        /// EOF with nothing decoded there really is a broken file.
        superseded: Option<super::stream::GenerationGuard>,
        /// Phones, a song that is still loading: holds it back until it can play through.
        cushion: Option<Arc<super::stream::Cushion>>,
    },
    Streaming {
        reader: Box<dyn MediaSource>,
        format_hint: Option<String>,
        download_control: Arc<super::stream::StreamDownloadControl>,
        superseded: Option<super::stream::GenerationGuard>,
        /// Phones, a song that is still loading: holds it back until it can play through.
        cushion: Option<Arc<super::stream::Cushion>>,
    },
}

/// Inputs `audio_play` has already computed before source selection.
pub(super) struct PlayInputContext<'a> {
    pub url: &'a str,
    pub gen: u64,
    pub duration_hint: f64,
    pub stream_format_suffix: Option<&'a str>,
    pub format_hint: Option<&'a str>,
    pub cache_id_for_tasks: Option<&'a str>,
    /// Playback server scope for the analysis-cache write key (empty/`None` →
    /// legacy `''`). Rides alongside `cache_id_for_tasks` into every seed path.
    pub server_id: Option<&'a str>,
    /// Positive provenance for `psysonic-local://` bytes. Missing/false keeps
    /// playback available but suppresses canonical analysis writes.
    pub local_original_verified: Option<bool>,
    /// Final loudness is absent for this playback identity, so stream progress
    /// may emit provisional gain hints while loudness mode is active.
    pub needs_partial_loudness: bool,
    /// `Some(bytes)` when manual-skip onto a pre-chained track reuses bytes
    /// from the chained-info block.
    pub reuse_chained_bytes: Option<(Vec<u8>, Option<bool>)>,
    /// The listener picked this song, rather than the queue moving on by itself.
    pub manual: bool,
}

fn spawn_playback_analysis_bytes(
    app: &AppHandle,
    state: &State<'_, AudioEngine>,
    ctx: &PlayInputContext<'_>,
    origin: TrackAnalysisOrigin,
    bytes: Vec<u8>,
) {
    if !source_analysis_allowed(ctx.url, ctx.local_original_verified) {
        return;
    }
    let Some(track_id) = ctx
        .cache_id_for_tasks
        .map(str::trim)
        .filter(|s| !s.is_empty())
    else {
        return;
    };
    let (sid, high) = prepare_playback_analysis(app, state, ctx.server_id, track_id, None);
    spawn_track_analysis_bytes(
        app.clone(),
        origin,
        sid,
        track_id.to_string(),
        bytes,
        Some(ctx.url.to_string()),
        high,
        Some((ctx.gen, state.generation.clone())),
        None,
    );
}

fn ranged_analysis_seed_hold_allowed(total_size: usize) -> bool {
    total_size <= super::stream::LOCAL_FILE_PLAYBACK_SEED_MAX_BYTES
}

/// Resolves the play input for `audio_play` honouring (in priority order):
/// 1. Reused chained bytes — manual skip onto pre-chained track.
/// 2. `psysonic-local://` files — open as seekable LocalFileSource.
/// 3. Remote HTTP without preload/stream-cache hit — try ranged HTTP, fall
///    back to non-seekable AudioStreamReader.
/// 4. Preload/stream-cache hit — replay in-memory bytes via `fetch_data`.
///
/// Returns `Ok(None)` when the operation was superseded by a later
/// `audio_play` call (generation bump) — caller should bail out silently.
pub(super) async fn select_play_input(
    mut ctx: PlayInputContext<'_>,
    state: &State<'_, AudioEngine>,
    app: &AppHandle,
) -> Result<Option<PlayInput>, String> {
    if let Some((d, retained_local_original_verified)) = ctx.reuse_chained_bytes.take() {
        if ctx.url.starts_with("psysonic-local://") {
            ctx.local_original_verified = retained_local_original_verified;
        }
        spawn_playback_analysis_bytes(
            app,
            state,
            &ctx,
            TrackAnalysisOrigin::InMemoryReplay,
            d.clone(),
        );
        return Ok(Some(PlayInput::Bytes(d)));
    }

    let stream_cache_hit = {
        let streamed = state.stream_completed_cache.lock().unwrap();
        streamed
            .as_ref()
            .is_some_and(|p| same_playback_target(&p.url, ctx.url))
    };
    let preloaded_hit = {
        let preloaded = state.preloaded.lock().unwrap();
        preloaded
            .as_ref()
            .is_some_and(|p| same_playback_target(&p.url, ctx.url))
    };
    let is_local = ctx.url.starts_with("psysonic-local://");

    if is_local && !stream_cache_hit && !preloaded_hit {
        return Ok(Some(open_local_file_input(&ctx, state, app)?));
    }
    if !stream_cache_hit && !preloaded_hit && !is_local {
        return open_ranged_or_streaming_input(&ctx, state, app).await;
    }

    // Preloaded or stream-cache hit → replay in-memory bytes.
    let (data, retained_local_original_verified) =
        match fetch_data(ctx.url, state, ctx.gen, app).await? {
            Some(d) => d,
            None => return Ok(None), // superseded while downloading
        };
    if is_local {
        ctx.local_original_verified = retained_local_original_verified;
    }
    spawn_playback_analysis_bytes(
        app,
        state,
        &ctx,
        TrackAnalysisOrigin::InMemoryReplay,
        data.clone(),
    );
    Ok(Some(PlayInput::Bytes(data)))
}

/// `psysonic-local://<path>` → seekable `LocalFileSource`. Spawns a
/// background CPU-seed for the analysis cache when the file is small
/// enough (skipped if the cache already has a row for this track).
fn open_local_file_input(
    ctx: &PlayInputContext<'_>,
    state: &State<'_, AudioEngine>,
    app: &AppHandle,
) -> Result<PlayInput, String> {
    let path = ctx.url.strip_prefix("psysonic-local://").unwrap();
    let file = std::fs::File::open(path).map_err(|e| e.to_string())?;
    let len = file.metadata().map(|m| m.len()).unwrap_or(0);
    let local_hint = std::path::Path::new(path)
        .extension()
        .and_then(|e| e.to_str())
        .map(|s| s.to_lowercase());
    crate::app_deprintln!(
        "[stream] LocalFileSource selected — size={} KB, hint={:?}",
        len / 1024,
        local_hint
    );
    if source_analysis_allowed(ctx.url, ctx.local_original_verified) {
        if let Some(seed_id) = ctx.cache_id_for_tasks {
            let (sid, high) = prepare_playback_analysis(app, state, ctx.server_id, seed_id, None);
            spawn_track_analysis_file(
                app.clone(),
                TrackAnalysisOrigin::LocalFilePlayback,
                sid,
                seed_id.to_string(),
                std::path::PathBuf::from(path),
                None,
                high,
                Some((ctx.gen, state.generation.clone())),
                None,
            );
        }
    }
    let reader = LocalFileSource { file, len };
    Ok(PlayInput::SeekableMedia {
        reader: Box::new(reader),
        format_hint: local_hint,
        tag: "local-file",
        download_control: None,
        random_access: true,
        mp4_probe_gate: None,
        superseded: None,
        cushion: None,
    })
}

/// Manual or auto-advance starts that aren't already cached: try ranged HTTP
/// (seekable) first, fall back to a non-seekable `AudioStreamReader` if the
/// server doesn't advertise byte-range support or a length.
async fn open_ranged_or_streaming_input(
    ctx: &PlayInputContext<'_>,
    state: &State<'_, AudioEngine>,
    app: &AppHandle,
) -> Result<Option<PlayInput>, String> {
    let http_headers = PlaybackHttpHeaders::from_app(app, ctx.server_id);
    let mut retry = super::stream::StreamRetry::for_playback(ctx.url, &http_headers);
    if ctx.manual {
        retry.shorten_for_a_tap();
    }
    let opening = crate::input_wait::OpeningStream::mark(ctx.gen);
    let response =
        super::stream::open_stream(&audio_http_client(state), &mut retry, &http_headers, || {
            state.generation.load(Ordering::SeqCst) == ctx.gen
        })
        .await
        .map_err(psysonic_core::log_sanitize::reqwest_error_text)?;
    drop(opening);
    let Some(response) = response else {
        return Ok(None); // superseded
    };
    if !response.status().is_success() {
        if state.generation.load(Ordering::SeqCst) != ctx.gen {
            return Ok(None); // superseded
        }
        let status = response.status().as_u16();
        let msg = format!("HTTP {status}");
        app.emit("audio:error", &msg).ok();
        return Err(msg);
    }

    let mut stream_hint = content_type_to_hint(
        response
            .headers()
            .get(reqwest::header::CONTENT_TYPE)
            .and_then(|v| v.to_str().ok())
            .unwrap_or(""),
    )
    .or_else(|| {
        response
            .headers()
            .get(reqwest::header::CONTENT_DISPOSITION)
            .and_then(|v| v.to_str().ok())
            .and_then(format_hint_from_content_disposition)
    })
    .or_else(|| normalize_stream_suffix_for_hint(ctx.stream_format_suffix))
    .or_else(|| ctx.format_hint.map(|s| s.to_string()));

    let supports_range = response
        .headers()
        .get(reqwest::header::ACCEPT_RANGES)
        .and_then(|v| v.to_str().ok())
        .is_some_and(|v| v.to_ascii_lowercase().contains("bytes"));
    let total_size = response.content_length();
    let ranged_total_size = total_size.filter(|&total| total > 0);

    if stream_hint.is_none() && supports_range {
        if let Some(total_u64) = total_size.filter(|&t| t > 0) {
            let last = total_u64
                .saturating_sub(1)
                .min((STREAM_FORMAT_SNIFF_PROBE_BYTES - 1) as u64);
            if let Ok(pr) = http_headers
                .apply(retry.url(), audio_http_client(state).get(retry.url()))
                .header(reqwest::header::RANGE, format!("bytes=0-{last}"))
                .send()
                .await
            {
                let stat = pr.status();
                let ok =
                    stat == reqwest::StatusCode::PARTIAL_CONTENT || stat == reqwest::StatusCode::OK;
                if ok {
                    match pr.bytes().await {
                        Ok(bytes) if !bytes.is_empty() => {
                            stream_hint = sniff_stream_format_extension(&bytes).or(stream_hint);
                            if stream_hint.is_some() {
                                crate::app_deprintln!(
                                    "[stream] ranged: format sniff from {} B prefix → hint={:?}",
                                    bytes.len(),
                                    stream_hint
                                );
                            }
                        }
                        _ => {}
                    }
                }
            }
        }
    }

    let ranged_len = ranged_total_size.and_then(|total| {
        super::stream::ranged_ram_len(total, super::stream::RANGED_RAM_MAX_BYTES)
    });
    if ranged_total_size.is_some() && ranged_len.is_none() {
        crate::app_eprintln!(
            "[stream] {} MB is too large for the RAM-backed ranged source; streaming instead",
            ranged_total_size.unwrap_or(0) / (1024 * 1024)
        );
    }
    if let (true, Some(total_usize), true) = (supports_range, ranged_len, stream_hint.is_some()) {
        let total = total_usize as u64;
        crate::app_deprintln!(
            "[stream] RangedHttpSource selected — total={} KB, hint={:?}",
            total_usize / 1024,
            stream_hint
        );
        let buf = Arc::new(Mutex::new(vec![0u8; total_usize]));
        let downloaded_to = Arc::new(AtomicUsize::new(0));
        let priority_fetches = Arc::new(AtomicUsize::new(0));
        let download_control = super::stream::StreamDownloadControl::new();
        let done = download_control.done.clone();
        state.stream_playback_armed.store(false, Ordering::SeqCst);
        let playback_armed = state.stream_playback_armed.clone();
        let tail_ready = Arc::new(AtomicBool::new(false));
        let tail_filled_from = Arc::new(AtomicU64::new(0));
        let tail_prefetch = super::stream::mp4_needs_tail_prefetch(&[], stream_hint.as_deref());
        let mp4_probe_gate = tail_prefetch.then(|| super::stream::RangedMp4ProbeGate {
            tail_ready: tail_ready.clone(),
            buf: buf.clone(),
            downloaded_to: downloaded_to.clone(),
            gen_arc: state.generation.clone(),
            gen: ctx.gen,
            format_hint: stream_hint.clone(),
        });
        let analysis_seed_hold = ranged_analysis_seed_hold_allowed(total_usize)
            .then(|| {
                super::stream::AnalysisSeedHoldGuard::arm(
                    Some(&state.playback_analysis_seed_hold),
                    ctx.cache_id_for_tasks,
                    ctx.gen,
                    &state.generation,
                )
            })
            .flatten();
        tokio::spawn(ranged_download_task(
            ctx.gen,
            state.generation.clone(),
            audio_http_client(state),
            app.clone(),
            ctx.duration_hint,
            ctx.url.to_string(),
            response,
            buf.clone(),
            downloaded_to.clone(),
            Some(priority_fetches.clone()),
            download_control.clone(),
            state.stream_completed_cache.clone(),
            state.stream_completed_spill.clone(),
            state.normalization_engine.clone(),
            state.normalization_target_lufs.clone(),
            state.loudness_pre_analysis_attenuation_db.clone(),
            ctx.cache_id_for_tasks.map(|s| s.to_string()),
            ctx.server_id.map(|s| s.to_string()),
            ctx.needs_partial_loudness,
            http_headers.clone(),
            analysis_seed_hold,
            playback_armed,
            stream_hint.clone(),
            tail_ready.clone(),
            tail_filled_from.clone(),
        ));
        // On-demand random-access fetcher: lets seeks (Ogg bisection, end-of-
        // stream probe, forward scrubs) pull arbitrary byte ranges over HTTP
        // Range instead of blocking until the linear filler reaches the target.
        // This is what makes seeking work on a still-downloading Opus/Ogg stream
        // (previously a contained no-op) without forcing a full pre-download.
        let on_demand = Arc::new(super::stream::OnDemand::new(
            audio_http_client(state),
            tokio::runtime::Handle::current(),
            ctx.url.to_string(),
            buf.clone(),
            total,
            state.generation.clone(),
            ctx.gen,
            priority_fetches,
            http_headers.clone(),
        ));
        let read_to = Arc::new(AtomicU64::new(0));
        let owner = super::stream::GenerationGuard {
            gen: ctx.gen,
            gen_arc: state.generation.clone(),
        };
        let cushion = super::stream::Cushion::for_playback(
            || {
                Arc::new(super::stream::RangedView {
                    read_to: read_to.clone(),
                    downloaded_to: downloaded_to.clone(),
                    tail_ready: tail_ready.clone(),
                    tail_filled_from: tail_filled_from.clone(),
                    total_size: total,
                    done: done.clone(),
                    on_demand: on_demand.clone(),
                })
            },
            &owner,
            ctx.duration_hint,
            url_stream_cap_kbps(ctx.url),
        );
        let reader = RangedHttpSource {
            buf,
            downloaded_to,
            tail_ready,
            tail_filled_from,
            total_size: total,
            pos: 0,
            done,
            gen_arc: state.generation.clone(),
            gen: ctx.gen,
            on_demand: Some(on_demand),
            sequential_read_end: None,
            sequential_read_bytes: 0,
            superseded_reported: false,
        };
        return Ok(Some(PlayInput::SeekableMedia {
            reader: watched(Box::new(reader), read_to, cushion.is_some()),
            format_hint: stream_hint,
            tag: "ranged-stream",
            download_control: Some(download_control),
            superseded: Some(owner),
            cushion,
            // The on-demand fetcher makes a seek-to-EOF during the probe cheap,
            // so Ogg can stay seekable through the probe (records its byte range
            // → real seeking) without forcing a full download.
            random_access: true,
            mp4_probe_gate,
        }));
    }

    // Legacy non-seekable streaming reader fallback.
    crate::app_deprintln!(
        "[stream] legacy AudioStreamReader (non-seekable) — accept-ranges={}, content-length={:?}, hint={:?}",
        supports_range, total_size, stream_hint
    );
    let buffer_cap = total_size
        .or_else(|| converted_song_bytes(ctx))
        .map(|n| n as usize)
        .unwrap_or(TRACK_STREAM_MIN_BUF_CAPACITY)
        .clamp(TRACK_STREAM_MIN_BUF_CAPACITY, TRACK_STREAM_MAX_BUF_CAPACITY);
    let rb = HeapRb::<u8>::new(buffer_cap);
    let (prod, cons) = rb.split();
    let received = Arc::new(AtomicU64::new(0));
    let download_control = super::stream::StreamDownloadControl::new();
    let done = download_control.done.clone();
    state.stream_playback_armed.store(false, Ordering::SeqCst);
    let playback_armed = state.stream_playback_armed.clone();
    let analysis_seed_hold = super::stream::AnalysisSeedHoldGuard::arm(
        Some(&state.playback_analysis_seed_hold),
        ctx.cache_id_for_tasks,
        ctx.gen,
        &state.generation,
    );
    tokio::spawn(track_download_task(
        ctx.gen,
        state.generation.clone(),
        audio_http_client(state),
        app.clone(),
        ctx.url.to_string(),
        response,
        prod,
        download_control.clone(),
        state.stream_completed_cache.clone(),
        state.stream_completed_spill.clone(),
        ctx.cache_id_for_tasks.map(|s| s.to_string()),
        ctx.server_id.map(|s| s.to_string()),
        analysis_seed_hold,
        http_headers,
        playback_armed,
        received.clone(),
    ));
    let read_to = Arc::new(AtomicU64::new(0));
    let owner = super::stream::GenerationGuard {
        gen: ctx.gen,
        gen_arc: state.generation.clone(),
    };
    let cushion = super::stream::Cushion::for_playback(
        || {
            Arc::new(super::stream::RingView {
                read_to: read_to.clone(),
                received,
                capacity: buffer_cap as u64,
                total: ranged_total_size,
                done: done.clone(),
            })
        },
        &owner,
        ctx.duration_hint,
        url_stream_cap_kbps(ctx.url),
    );

    let (_new_cons_tx, new_cons_rx) = std::sync::mpsc::channel::<HeapCons<u8>>();
    let reader = AudioStreamReader {
        read_timeout_secs: TRACK_STALL_TIMEOUT_SECS,
        cons: Mutex::new(cons),
        new_cons_rx: Mutex::new(new_cons_rx),
        deadline: std::time::Instant::now() + Duration::from_secs(TRACK_STALL_TIMEOUT_SECS),
        gen_arc: state.generation.clone(),
        gen: ctx.gen,
        source_tag: "track-stream",
        eof_when_empty: Some(done),
        pos: 0,
    };
    Ok(Some(PlayInput::Streaming {
        reader: watched(Box::new(reader), read_to, cushion.is_some()),
        format_hint: stream_hint,
        download_control,
        superseded: Some(owner),
        cushion,
    }))
}

/// Shows the cushion where the decoder reads; without one the reader stays as it is.
fn watched(
    reader: Box<dyn MediaSource>,
    read_to: Arc<AtomicU64>,
    has_cushion: bool,
) -> Box<dyn MediaSource> {
    if has_cushion {
        Box::new(super::stream::WatchedReader::new(reader, read_to))
    } else {
        reader
    }
}

/// Phones: room for all of a song the server converts on the way and sends without its size, or a
/// slow line could never get ahead of it.
fn converted_song_bytes(ctx: &PlayInputContext<'_>) -> Option<u64> {
    if !cfg!(any(target_os = "ios", target_os = "android")) {
        return None;
    }
    let kbps = f64::from(url_stream_cap_kbps(ctx.url).unwrap_or(320));
    (ctx.duration_hint > 0.0).then_some((kbps * 125.0 * ctx.duration_hint * 1.1) as u64)
}

/// Pulled out of the format_hint extraction block in `audio_play` — strip the
/// query string first so Subsonic-style URLs (`stream.view?...&v=1.16.1&...`)
/// don't latch onto random query-param substrings; only accept short
/// alphanumeric tails that look like an actual audio extension.
pub(crate) fn url_format_hint(url: &str) -> Option<String> {
    url.split('?')
        .next()
        .and_then(|path| path.rsplit('.').next())
        .and_then(normalize_audio_extension_for_hint)
}

/// The `maxBitRate` cap (kbps) a `stream.view` URL was opened with, if any.
/// This latches the requested quality to the stream itself — the setting may
/// change while the track is still playing, but the URL records what this
/// playback generation actually asked the server for.
pub(crate) fn url_stream_cap_kbps(url: &str) -> Option<u32> {
    let query = url.split_once('?')?.1;
    query.split('&').find_map(|kv| {
        let (k, v) = kv.split_once('=')?;
        if k != "maxBitRate" {
            return None;
        }
        v.parse::<u32>().ok().filter(|&n| n > 0)
    })
}

#[cfg(test)]
mod url_param_tests;
