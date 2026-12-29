use super::*;

const MP3: f64 = 40_000.0;
const FLAC: f64 = 110_000.0;

/// What a listener hears of one song.
#[derive(Debug, Default)]
struct Heard {
    /// Seconds until the first sound.
    start: f64,
    /// Interruptions after it, and how long they lasted together.
    gaps: u32,
    silent: f64,
}

struct Line(Mutex<Loaded>);

impl LoadView for Line {
    fn loaded(&self) -> Loaded {
        *self.0.lock().unwrap()
    }
}

/// Plays a `secs` long song over a line that brings `line(t)` bytes per second. `ready` stands in
/// for the rule: `None` takes the cushion, `Some(bytes)` the fixed start and nothing after it.
fn listen(song: f64, secs: f64, line: impl Fn(f64) -> f64, ready: Option<f64>) -> Heard {
    const STEP: f64 = 0.02;
    let total = song * secs;
    let view = Arc::new(Line(Mutex::new(Loaded {
        total: Some(total as u64),
        ..Loaded::default()
    })));
    let owner = GenerationGuard {
        gen: 1,
        gen_arc: Arc::new(AtomicU64::new(1)),
    };
    let cushion = Cushion::new(view.clone(), owner, secs, None);
    let begin = Instant::now();
    let (mut t, mut got, mut played) = (0.0, 0.0_f64, 0.0_f64);
    let mut heard = Heard::default();
    let (mut started, mut silent) = (false, true);
    while played < total - 1.0 {
        t += STEP;
        assert!(t < 100_000.0, "the song never came to its end");
        got = (got + line(t) * STEP).min(total);
        *view.0.lock().unwrap() = Loaded {
            read_to: played as u64,
            covered_to: got as u64,
            received: got as u64,
            total: Some(total as u64),
            finished: got >= total,
        };
        cushion.tick(begin + Duration::from_secs_f64(t), true, 1.0);
        let may = match ready {
            Some(bytes) => started || got >= bytes.min(total),
            None => !cushion.is_holding(),
        };
        let step = (song * STEP).min(total - played);
        if may && got - played >= step {
            if !started {
                heard.start = t;
            }
            (started, silent) = (true, false);
            played += step;
        } else {
            if may {
                cushion.ran_dry();
            }
            if started {
                heard.gaps += u32::from(!silent);
                heard.silent += STEP;
            }
            silent = true;
        }
    }
    heard
}

/// Six good seconds, then four with next to nothing.
fn wavering(song: f64) -> impl Fn(f64) -> f64 {
    move |t| song * if t % 10.0 < 6.0 { 2.0 } else { 0.1 }
}

#[test]
fn a_fixed_start_chops_the_song_up() {
    let old = listen(FLAC, 240.0, |_| FLAC * 0.9, Some(PACE_MIN_BYTES as f64));
    assert!(old.gaps > 100, "{old:?}");
}

#[test]
fn a_song_plays_through_on_a_line_slower_than_itself() {
    for song in [MP3, FLAC] {
        for part in [0.95, 0.9, 0.6, 0.4, 0.1] {
            let heard = listen(song, 240.0, |_| song * part, None);
            assert_eq!(heard.gaps, 0, "{part}: {heard:?}");
            // Never longer than the whole song takes.
            assert!(heard.start <= 240.0 / part + 1.0, "{part}: {heard:?}");
        }
    }
}

#[test]
fn a_song_plays_through_on_a_line_that_wavers() {
    for song in [MP3, FLAC] {
        let heard = listen(song, 240.0, wavering(song), None);
        assert_eq!(heard.gaps, 0, "{heard:?}");
    }
}

#[test]
fn a_good_line_starts_a_song_at_once() {
    for song in [MP3, FLAC] {
        let old = listen(song, 240.0, |_| 5_000_000.0, Some(PACE_MIN_BYTES as f64));
        let heard = listen(song, 240.0, |_| 5_000_000.0, None);
        assert_eq!(heard.gaps, 0);
        assert!(heard.start <= old.start + 0.1, "{old:?} {heard:?}");
    }
}

#[test]
fn a_line_that_breaks_down_in_the_song_interrupts_it_once() {
    let heard = listen(
        FLAC,
        240.0,
        |t| FLAC * if t < 30.0 { 1.4 } else { 0.5 },
        None,
    );
    assert_eq!(heard.gaps, 1, "{heard:?}");
}

#[test]
fn a_song_goes_on_soon_after_a_dead_spot() {
    let line = |t: f64| {
        if (20.0..80.0).contains(&t) {
            0.0
        } else {
            FLAC * 1.6
        }
    };
    let heard = listen(FLAC, 240.0, line, None);
    assert_eq!(heard.gaps, 1, "{heard:?}");
    assert!(heard.silent < 85.0, "{heard:?}");
}

#[test]
fn a_song_without_a_known_size_waits_for_a_long_cushion() {
    let at = |secs: f64| Loaded {
        covered_to: (secs * MP3) as u64,
        received: (secs * MP3) as u64,
        ..Loaded::default()
    };
    assert!(!may_sound(at(20.0), MP3, Some(MP3), 0));
    assert!(may_sound(at(31.0), MP3, Some(MP3), 0));
    assert!(may_sound(at(2.0), MP3, Some(MP3 * 10.0), 0));
}

#[test]
fn a_full_buffer_lets_the_song_go() {
    let view = RingView {
        read_to: Arc::new(AtomicU64::new(1_000)),
        received: Arc::new(AtomicU64::new(97_000)),
        capacity: 100_000,
        total: Some(9_000_000),
        done: Arc::new(AtomicBool::new(false)),
    };
    assert!(may_sound(view.loaded(), MP3, None, 3));
}

#[test]
fn the_next_song_loads_early_only_on_a_slow_line() {
    assert!(!next_song_is_due(200.0, 5.0));
    assert!(next_song_is_due(70.0, 5.0));
    assert!(next_song_is_due(200.0, 150.0));
}
