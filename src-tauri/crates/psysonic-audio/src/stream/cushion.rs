//! Phones: when a song that is still loading may sound.
//!
//! A line slower than the song used to play every crumb the moment it came in, which chopped the
//! music up. A song now starts, and goes on after it ran dry, once the rest will be there in time
//! at the pace the line shows. The worker that decodes the stream asks this; the output callback
//! only reads flags. The desktop has no cushion. See MOBILE.md "Deliberate differences".

use std::collections::VecDeque;
use std::io::{Read, Seek, SeekFrom};
use std::sync::atomic::{AtomicBool, AtomicU32, AtomicU64, Ordering};
use std::sync::{Arc, Mutex, Weak};
use std::time::{Duration, Instant};

use symphonia::core::io::MediaSource;

use super::GenerationGuard;

/// The pace is taken over this stretch: long enough to level out a line that comes and goes.
const PACE_WINDOW: Duration = Duration::from_secs(20);
/// After this long without a look the reader sat in a dead spot, which says nothing about the
/// line that follows.
const DEAD_SPOT: Duration = Duration::from_secs(12);
/// Less time than this shows no pace yet, unless this much came in.
const PACE_MIN_TIME: Duration = Duration::from_secs(1);
const PACE_MIN_BYTES: u64 = super::TRACK_STREAM_PLAY_START_BYTES;
/// How much of the measured pace is counted on. Less after every time the song ran dry.
const TRUST: f64 = 0.85;
const TRUST_PER_STALL: f64 = 0.8;
/// Assumed for a song whose bitrate nobody knows.
const FALLBACK_BYTES_PER_SEC: f64 = 320_000.0 / 8.0;
/// Seconds of music asked for when the song's length in bytes is unknown.
const UNKNOWN_LENGTH_SECS: f64 = 30.0;
const MAX_RESERVE_SECS: f64 = 60.0;
/// The next song loads this long before its turn, earlier on a slow line.
const NEXT_SONG_WINDOW_SECS: f64 = 75.0;
/// How often the pace is looked at.
const LOOK_EVERY: Duration = Duration::from_millis(50);

/// What of a song is there.
#[derive(Clone, Copy, Default)]
pub(crate) struct Loaded {
    /// Where the decoder reads.
    pub(crate) read_to: u64,
    /// Everything from there up to here is in memory.
    pub(crate) covered_to: u64,
    /// All bytes that came in, wherever they belong.
    pub(crate) received: u64,
    /// The song's size, if known.
    pub(crate) total: Option<u64>,
    /// Nothing more will come, or nothing more fits.
    pub(crate) finished: bool,
}

/// A loading song as the cushion sees it.
pub(crate) trait LoadView: Send + Sync {
    fn loaded(&self) -> Loaded;
    /// Keeps the bytes after the reading position coming; a full buffer keeps the decoder from
    /// asking.
    fn keep_loading(&self) {}
}

/// Whether the song may sound, from what is there and how fast the rest comes in.
fn may_sound(at: Loaded, song_bytes_per_sec: f64, pace: Option<f64>, stalls: u32) -> bool {
    if at.finished || at.total.is_some_and(|total| at.covered_to >= total) {
        return true;
    }
    let Some(pace) = pace else {
        return false;
    };
    let ahead_secs = at.covered_to.saturating_sub(at.read_to) as f64 / song_bytes_per_sec;
    let ease = pace / song_bytes_per_sec;
    // Against a line that wavers: nothing to speak of on a quick one, more the closer it gets.
    let reserve = if ease >= 3.0 {
        1.0
    } else if ease >= 1.5 {
        4.0
    } else {
        10.0
    };
    let reserve = (reserve * f64::from(1u32 << stalls.min(6))).min(MAX_RESERVE_SECS);
    let Some(total) = at.total else {
        let wanted = if ease >= 1.5 {
            reserve
        } else {
            UNKNOWN_LENGTH_SECS.max(reserve)
        };
        return ahead_secs >= wanted;
    };
    let counted_on = pace * TRUST * TRUST_PER_STALL.powi(stalls.min(6) as i32);
    let load_secs = total.saturating_sub(at.covered_to) as f64 / counted_on;
    let play_secs = total.saturating_sub(at.read_to) as f64 / song_bytes_per_sec;
    ahead_secs >= reserve && load_secs <= play_secs
}

/// How fast bytes come in.
struct Pace {
    looks: VecDeque<(Instant, u64)>,
}

impl Pace {
    fn new(now: Instant, received: u64) -> Self {
        Self {
            looks: VecDeque::from([(now, received)]),
        }
    }

    fn look(&mut self, now: Instant, received: u64) {
        if let Some(&(last, _)) = self.looks.back() {
            if now.saturating_duration_since(last) >= DEAD_SPOT {
                self.looks.clear();
            }
        }
        self.looks.push_back((now, received));
        while self.looks.len() > 2 && now.saturating_duration_since(self.looks[1].0) >= PACE_WINDOW
        {
            self.looks.pop_front();
        }
    }

    fn bytes_per_sec(&self) -> Option<f64> {
        let (&(from, before), &(to, after)) = (self.looks.front()?, self.looks.back()?);
        let time = to.saturating_duration_since(from);
        let bytes = after.saturating_sub(before);
        if bytes == 0 || (time < PACE_MIN_TIME && bytes < PACE_MIN_BYTES) {
            return None;
        }
        Some(bytes as f64 / time.as_secs_f64().max(0.05))
    }
}

/// The song that loads for the listener right now, and the pace and bitrate the line showed last.
static LINE: Mutex<Line> = Mutex::new(Line {
    song: Weak::new(),
    pace: None,
    song_bytes_per_sec: FALLBACK_BYTES_PER_SEC,
});

struct Line {
    song: Weak<Cushion>,
    pace: Option<f64>,
    song_bytes_per_sec: f64,
}

/// The next song is on its way to memory.
static NEXT_LOADS: AtomicU32 = AtomicU32::new(0);

/// Held while the next song loads: larger work in the background keeps off the line.
pub(crate) struct NextLoads(());

impl NextLoads {
    pub(crate) fn begin() -> Self {
        NEXT_LOADS.fetch_add(1, Ordering::SeqCst);
        Self(())
    }
}

impl Drop for NextLoads {
    fn drop(&mut self) {
        NEXT_LOADS.fetch_sub(1, Ordering::SeqCst);
    }
}

/// Whether the playing or the next song needs the line, for everything else that wants it.
fn line_is_wanted() -> bool {
    let song = LINE.lock().unwrap().song.upgrade();
    NEXT_LOADS.load(Ordering::SeqCst) > 0 || song.is_some_and(|song| song.needs_line())
}

/// Whether the next song may load now: not while the playing one still needs the line, and on a
/// quick line not long before its turn, as the listener may pick another one. `remaining_secs` is
/// left of the playing song; `None` asks for the line alone.
pub(crate) fn line_is_free_for_next(next_secs: f64, remaining_secs: Option<f64>) -> bool {
    let line = LINE.lock().unwrap();
    if line.song.upgrade().is_some_and(|song| song.needs_line()) {
        return false;
    }
    remaining_secs.is_none_or(|remaining| {
        let load_secs = line
            .pace
            .map_or(0.0, |pace| next_secs * line.song_bytes_per_sec / pace);
        next_song_is_due(remaining, load_secs)
    })
}

fn next_song_is_due(remaining_secs: f64, load_secs: f64) -> bool {
    remaining_secs <= NEXT_SONG_WINDOW_SECS.max(load_secs * 2.0 + 15.0)
}

/// Holds a song back until it can play through.
pub(crate) struct Cushion {
    view: Arc<dyn LoadView>,
    owner: GenerationGuard,
    duration_secs: f64,
    /// The bitrate limit asked of the server, for a song it converts on the way.
    cap_bytes_per_sec: Option<f64>,
    pace: Mutex<Pace>,
    /// Silence is played, nothing is taken from the decoded music.
    holding: AtomicBool,
    stalls: AtomicU32,
}

impl Cushion {
    /// `None` on the desktop, whose playback stays as it is.
    pub(crate) fn for_playback(
        view: impl FnOnce() -> Arc<dyn LoadView>,
        owner: &GenerationGuard,
        duration_secs: f64,
        cap_kbps: Option<u32>,
    ) -> Option<Arc<Self>> {
        if !cfg!(any(target_os = "ios", target_os = "android")) {
            return None;
        }
        let song = Self::new(view(), owner.clone(), duration_secs, cap_kbps);
        LINE.lock().unwrap().song = Arc::downgrade(&song);
        psysonic_core::song_line::watch(line_is_wanted);
        Some(song)
    }

    pub(crate) fn new(
        view: Arc<dyn LoadView>,
        owner: GenerationGuard,
        duration_secs: f64,
        cap_kbps: Option<u32>,
    ) -> Arc<Self> {
        let received = view.loaded().received;
        crate::input_wait::hold_output(owner.gen);
        Arc::new(Self {
            view,
            owner,
            duration_secs,
            cap_bytes_per_sec: cap_kbps
                .filter(|kbps| *kbps > 0)
                .map(|kbps| f64::from(kbps) * 1000.0 / 8.0),
            pace: Mutex::new(Pace::new(Instant::now(), received)),
            holding: AtomicBool::new(true),
            stalls: AtomicU32::new(0),
        })
    }

    /// Whether this song is the listener's and still loads.
    fn needs_line(&self) -> bool {
        !self.owner.is_superseded() && !self.view.loaded().finished
    }

    pub(crate) fn is_holding(&self) -> bool {
        self.holding.load(Ordering::Acquire)
    }

    /// The decoded music ran out in the middle of the song. Called by the output callback.
    pub(crate) fn ran_dry(&self) {
        if !self.holding.swap(true, Ordering::AcqRel) {
            self.stalls.fetch_add(1, Ordering::Relaxed);
        }
    }

    /// The song goes on somewhere else, where little may be loaded.
    pub(crate) fn moved(&self) {
        self.holding.store(true, Ordering::Release);
    }

    /// The size of a song the server converts on the way, from its limit; a little too large.
    fn total(&self, at: &Loaded) -> Option<u64> {
        at.total.or_else(|| {
            let cap = self.cap_bytes_per_sec?;
            (self.duration_secs > 0.0).then_some((cap * self.duration_secs * 1.03) as u64)
        })
    }

    fn song_bytes_per_sec(&self, total: Option<u64>) -> f64 {
        match total {
            Some(total) if self.duration_secs > 0.0 => total as f64 / self.duration_secs,
            _ => self.cap_bytes_per_sec.unwrap_or(FALLBACK_BYTES_PER_SEC),
        }
        .max(1.0)
    }

    /// One look by the decoding worker. `decoded_ready`: the decoded music has its usual depth.
    /// `speed`: the playback speed.
    pub(crate) fn tick(&self, now: Instant, decoded_ready: bool, speed: f64) {
        if self.owner.is_superseded() {
            return;
        }
        let holding = self.is_holding();
        if holding {
            crate::input_wait::hold_output(self.owner.gen);
        }
        let mut pace = self.pace.lock().unwrap();
        let due = pace
            .looks
            .back()
            .is_none_or(|(last, _)| now.saturating_duration_since(*last) >= LOOK_EVERY);
        if !due && !(holding && decoded_ready) {
            return;
        }
        let mut at = self.view.loaded();
        if due {
            pace.look(now, at.received);
        }
        if !at.finished {
            self.view.keep_loading();
        }
        at.total = self.total(&at);
        let song = self.song_bytes_per_sec(at.total);
        let pace = pace.bytes_per_sec();
        if due && !at.finished && pace.is_some() {
            let mut line = LINE.lock().unwrap();
            line.pace = pace;
            line.song_bytes_per_sec = song;
        }
        if !holding || !(decoded_ready || at.finished) {
            return;
        }
        let stalls = self.stalls.load(Ordering::Relaxed);
        if may_sound(at, song * speed.max(0.1), pace, stalls) {
            crate::input_wait::release_output(self.owner.gen);
            self.holding.store(false, Ordering::Release);
        }
    }
}

impl Drop for Cushion {
    fn drop(&mut self) {
        crate::input_wait::release_output(self.owner.gen);
    }
}

/// A reader whose position the cushion can see.
pub(crate) struct WatchedReader {
    inner: Box<dyn MediaSource>,
    at: Arc<AtomicU64>,
}

impl WatchedReader {
    pub(crate) fn new(inner: Box<dyn MediaSource>, at: Arc<AtomicU64>) -> Self {
        Self { inner, at }
    }
}

impl Read for WatchedReader {
    fn read(&mut self, buf: &mut [u8]) -> std::io::Result<usize> {
        let n = self.inner.read(buf)?;
        self.at.fetch_add(n as u64, Ordering::Relaxed);
        Ok(n)
    }
}

impl Seek for WatchedReader {
    fn seek(&mut self, pos: SeekFrom) -> std::io::Result<u64> {
        let to = self.inner.seek(pos)?;
        self.at.store(to, Ordering::Relaxed);
        Ok(to)
    }
}

impl MediaSource for WatchedReader {
    fn is_seekable(&self) -> bool {
        self.inner.is_seekable()
    }

    fn byte_len(&self) -> Option<u64> {
        self.inner.byte_len()
    }
}

/// The view of a stream without ranges: a ring buffer that fills in order.
pub(crate) struct RingView {
    pub(crate) read_to: Arc<AtomicU64>,
    pub(crate) received: Arc<AtomicU64>,
    pub(crate) capacity: u64,
    pub(crate) total: Option<u64>,
    pub(crate) done: Arc<AtomicBool>,
}

impl LoadView for RingView {
    fn loaded(&self) -> Loaded {
        let read_to = self.read_to.load(Ordering::Relaxed);
        let received = self.received.load(Ordering::Relaxed);
        // Nearly full counts as full: the writer waits for room and the reader for the go.
        let full = received.saturating_sub(read_to) >= self.capacity / 100 * 95;
        Loaded {
            read_to,
            covered_to: received,
            received,
            total: self.total,
            finished: full || self.done.load(Ordering::SeqCst),
        }
    }
}

#[cfg(test)]
mod tests;
