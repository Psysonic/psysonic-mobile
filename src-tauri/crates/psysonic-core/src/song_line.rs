//! Phones: work in the background keeps off the line while a song needs it.
//!
//! On a line about as fast as the song, a second download took half of it and the music ran dry.
//! The audio core says when it needs the line; other crates wait here with large downloads. Nobody
//! asks for the line on the desktop, where all of this goes on at once.

use std::future::Future;
use std::sync::OnceLock;
use std::time::Duration;

static WANTED: OnceLock<fn() -> bool> = OnceLock::new();

const LOOK_EVERY: Duration = Duration::from_millis(500);
/// The line has to stay free this many looks: between two songs nobody asks for it for a moment.
const FREE_LOOKS: u32 = 4;

/// Names who knows whether a song needs the line.
pub fn watch(wanted: fn() -> bool) {
    let _ = WANTED.set(wanted);
}

/// Whether a song needs the line right now.
pub fn is_wanted() -> bool {
    WANTED.get().is_some_and(|wanted| wanted())
}

/// Waits until no song needs the line. `true`: it had to wait.
pub async fn until_free() -> bool {
    match WANTED.get() {
        Some(wanted) => free(wanted).await,
        None => false,
    }
}

/// Runs a download only while no song needs the line; one that gets in the way is dropped and
/// begun again later. The download learns whether it had to wait.
pub async fn beside_songs<F: Future>(download: impl FnMut(bool) -> F) -> F::Output {
    run(WANTED.get().copied(), download).await
}

async fn free(wanted: impl Fn() -> bool) -> bool {
    let mut waited = false;
    let mut quiet = 0;
    loop {
        if wanted() {
            waited = true;
            quiet = 0;
        } else {
            quiet += 1;
            if quiet > FREE_LOOKS {
                return waited;
            }
        }
        tokio::time::sleep(LOOK_EVERY).await;
    }
}

async fn run<F: Future>(
    wanted: Option<impl Fn() -> bool>,
    mut download: impl FnMut(bool) -> F,
) -> F::Output {
    let Some(wanted) = wanted else {
        return download(false).await;
    };
    let mut waited = false;
    loop {
        waited |= free(&wanted).await;
        let interrupted = async {
            while !wanted() {
                tokio::time::sleep(LOOK_EVERY).await;
            }
        };
        tokio::select! {
            done = download(waited) => return done,
            () = interrupted => waited = true,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::cell::Cell;
    use tokio::time::Instant;

    #[tokio::test(start_paused = true)]
    async fn a_download_gives_the_line_to_a_song_and_begins_again() {
        let start = Instant::now();
        // A song loads for the first 60 s and another one from 70 s to 100 s.
        let wanted = || {
            let now = start.elapsed().as_secs();
            now < 60 || (70..100).contains(&now)
        };
        let begun = Cell::new(0);
        let waited = run(Some(wanted), |waited| {
            assert!(!wanted());
            begun.set(begun.get() + 1);
            async move {
                tokio::time::sleep(Duration::from_secs(20)).await;
                waited
            }
        })
        .await;
        assert!(waited);
        assert_eq!(begun.get(), 2);
        assert!(start.elapsed() >= Duration::from_secs(120));
    }

    #[tokio::test(start_paused = true)]
    async fn nobody_waits_where_no_song_asks_for_the_line() {
        let start = Instant::now();
        let waited = run(None::<fn() -> bool>, |waited| async move { waited }).await;
        assert!(!waited);
        assert_eq!(start.elapsed(), Duration::ZERO);
    }
}
