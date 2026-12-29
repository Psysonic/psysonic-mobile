//! When a stream reader last waited for network data, and what follows from it. The output watchdog uses it to tell
//! buffering (the reader is asked for data and has none) from a dead output (nobody asks).

use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::OnceLock;
use std::time::{Duration, Instant};

fn base() -> Instant {
    static BASE: OnceLock<Instant> = OnceLock::new();
    *BASE.get_or_init(Instant::now)
}

/// Milliseconds since `base()` at the last wait, plus one (0 = never).
static LAST_WAIT: AtomicU64 = AtomicU64::new(0);

/// A reader found no data and is about to sleep.
pub(crate) fn note_input_waiting() {
    let ms = base().elapsed().as_millis() as u64 + 1;
    LAST_WAIT.store(ms, Ordering::Relaxed);
}

/// True when a reader waited for data within the last `window`.
pub(crate) fn input_waited_within(window: Duration) -> bool {
    let last = LAST_WAIT.load(Ordering::Relaxed);
    if last == 0 {
        return false;
    }
    let now = base().elapsed().as_millis() as u64 + 1;
    now.saturating_sub(last) <= window.as_millis() as u64
}

/// The generation whose stream is being asked for right now (0 = none).
static OPENING: AtomicU64 = AtomicU64::new(0);

/// Marks a song as waiting for its server for as long as it lives.
pub(crate) struct OpeningStream(u64);

impl OpeningStream {
    pub(crate) fn mark(generation: u64) -> Self {
        OPENING.store(generation, Ordering::SeqCst);
        Self(generation)
    }

    /// Whether `generation` is still waiting for its server to answer.
    pub(crate) fn is_waiting(generation: u64) -> bool {
        generation != 0 && OPENING.load(Ordering::SeqCst) == generation
    }
}

impl Drop for OpeningStream {
    fn drop(&mut self) {
        // A newer song may have taken the mark over.
        let _ = OPENING.compare_exchange(self.0, 0, Ordering::SeqCst, Ordering::SeqCst);
    }
}

/// The generation whose song is held back until it can play through (0 = none).
static HELD: AtomicU64 = AtomicU64::new(0);

/// The song of `generation` plays silence while more of it loads. To the output watchdog that is
/// the same as a reader without data.
pub(crate) fn hold_output(generation: u64) {
    HELD.store(generation, Ordering::SeqCst);
    note_input_waiting();
}

/// The song of `generation` sounds, or is gone. A newer song keeps its hold.
pub(crate) fn release_output(generation: u64) {
    let _ = HELD.compare_exchange(generation, 0, Ordering::SeqCst, Ordering::SeqCst);
}

/// Whether the song of `generation` is held back.
pub(crate) fn output_is_held(generation: u64) -> bool {
    generation != 0 && HELD.load(Ordering::SeqCst) == generation
}

/// Time without a new sample, while the reader waits for data, after which a song counts as
/// silent.
const SILENT_AFTER: Duration = Duration::from_millis(1_500);

/// Tells a song that ran out of data (a dead spot) from one that plays.
pub(crate) struct Starvation {
    samples: u64,
    moved_at: Instant,
}

impl Starvation {
    pub(crate) fn new(now: Instant) -> Self {
        Self {
            samples: 0,
            moved_at: now,
        }
    }

    /// One look at the sample counter. `input_waiting`: a reader is out of data right now.
    pub(crate) fn update(
        &mut self,
        samples: u64,
        input_waiting: bool,
        paused: bool,
        now: Instant,
    ) -> bool {
        if samples != self.samples || paused {
            self.samples = samples;
            self.moved_at = now;
        }
        input_waiting && now.saturating_duration_since(self.moved_at) >= SILENT_AFTER
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_song_without_data_counts_as_silent_until_it_moves_again() {
        let start = Instant::now();
        let at = |ms| start + Duration::from_millis(ms);
        let mut watch = Starvation::new(start);
        assert!(!watch.update(100, true, false, at(0)));
        assert!(!watch.update(100, true, false, at(1_000)));
        assert!(watch.update(100, true, false, at(1_600)));
        assert!(!watch.update(150, false, false, at(1_700)));
    }

    #[test]
    fn a_paused_song_is_not_a_silent_one() {
        let start = Instant::now();
        let at = |ms| start + Duration::from_millis(ms);
        let mut watch = Starvation::new(start);
        assert!(!watch.update(100, true, true, at(0)));
        assert!(!watch.update(100, true, true, at(9_000)));
        assert!(!watch.update(100, true, false, at(9_100)));
    }

    #[test]
    fn a_stopped_output_that_asks_for_nothing_is_not_a_dead_spot() {
        let start = Instant::now();
        let mut watch = Starvation::new(start);
        assert!(!watch.update(0, false, false, start + Duration::from_secs(9)));
    }

    #[test]
    fn a_newer_song_keeps_its_mark_when_the_older_one_lets_go() {
        let older = OpeningStream::mark(7_001);
        let newer = OpeningStream::mark(7_002);
        drop(older);
        assert!(OpeningStream::is_waiting(7_002));
        assert!(!OpeningStream::is_waiting(7_001));
        drop(newer);
        assert!(!OpeningStream::is_waiting(7_002));
    }

    #[test]
    fn a_wait_counts_for_the_window() {
        note_input_waiting();
        assert!(input_waited_within(Duration::from_secs(4)));
    }
}
