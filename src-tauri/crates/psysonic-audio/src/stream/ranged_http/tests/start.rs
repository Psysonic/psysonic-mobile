use std::sync::atomic::{AtomicUsize, Ordering};
use std::time::Duration;

use wiremock::matchers::method;
use wiremock::{Mock, MockServer, Request, Respond, ResponseTemplate};

use super::super::retry::{open_stream, resume_stream, StreamRetry};
use crate::engine::PlaybackHttpHeaders;

/// Answers 503 `failures` times, then with the song.
struct SongAfter {
    failures: usize,
    seen: AtomicUsize,
}

impl Respond for SongAfter {
    fn respond(&self, _: &Request) -> ResponseTemplate {
        if self.seen.fetch_add(1, Ordering::SeqCst) < self.failures {
            ResponseTemplate::new(503)
        } else {
            ResponseTemplate::new(200).set_body_bytes(b"song".to_vec())
        }
    }
}

async fn server(failures: usize) -> MockServer {
    let server = MockServer::start().await;
    Mock::given(method("GET"))
        .respond_with(SongAfter {
            failures,
            seen: AtomicUsize::new(0),
        })
        .mount(&server)
        .await;
    server
}

/// An address nobody listens on.
async fn dead_address() -> String {
    let gone = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
    format!("http://{}/track", gone.local_addr().unwrap())
}

fn waits(count: usize) -> Vec<Duration> {
    vec![Duration::from_millis(5); count]
}

#[tokio::test]
async fn a_song_starts_over_the_other_address() {
    let away = server(0).await;
    let away_url = format!("{}/track", away.uri());
    let mut retry = StreamRetry::patient(vec![dead_address().await, away_url.clone()], waits(3));
    let response = open_stream(
        &reqwest::Client::new(),
        &mut retry,
        &PlaybackHttpHeaders::default(),
        || true,
    )
    .await
    .unwrap()
    .unwrap();
    assert!(response.status().is_success());
    assert_eq!(retry.url(), away_url);
}

#[tokio::test]
async fn a_song_starts_once_the_server_is_back() {
    let home = server(2).await;
    let mut retry = StreamRetry::patient(vec![format!("{}/track", home.uri())], waits(3));
    let response = open_stream(
        &reqwest::Client::new(),
        &mut retry,
        &PlaybackHttpHeaders::default(),
        || true,
    )
    .await
    .unwrap()
    .unwrap();
    assert!(response.status().is_success());
}

#[tokio::test]
async fn a_skipped_song_is_not_asked_for_again() {
    let mut retry = StreamRetry::patient(vec![dead_address().await], waits(3));
    let answer = open_stream(
        &reqwest::Client::new(),
        &mut retry,
        &PlaybackHttpHeaders::default(),
        || false,
    )
    .await;
    assert!(matches!(answer, Ok(None)));
}

#[tokio::test]
async fn the_desktop_asks_once() {
    let home = server(1).await;
    let mut retry = StreamRetry::for_playback(
        &format!("{}/track", home.uri()),
        &PlaybackHttpHeaders::default(),
    );
    let response = open_stream(
        &reqwest::Client::new(),
        &mut retry,
        &PlaybackHttpHeaders::default(),
        || true,
    )
    .await
    .unwrap()
    .unwrap();
    assert_eq!(response.status(), reqwest::StatusCode::SERVICE_UNAVAILABLE);
    assert_eq!(home.received_requests().await.unwrap().len(), 1);
}

#[test]
fn a_tapped_song_gives_up_sooner() {
    let mut tapped = StreamRetry::patient(vec!["http://127.0.0.1/track".into()], waits(8));
    tapped.shorten_for_a_tap();
    assert_eq!(tapped.max_reconnects(), 4);
}

#[tokio::test]
async fn the_next_song_waits_as_long_as_the_dead_spot_lasts() {
    let gone = dead_address().await;
    let asked = AtomicUsize::new(0);
    let mut retry = StreamRetry::patient(vec![gone], waits(2)).then_every(Duration::from_millis(1));
    let answer = open_stream(
        &reqwest::Client::new(),
        &mut retry,
        &PlaybackHttpHeaders::default(),
        // Far beyond the two waits, then the listener presses next.
        || asked.fetch_add(1, Ordering::SeqCst) < 12,
    )
    .await;
    assert!(matches!(answer, Ok(None)));
}

#[tokio::test]
async fn a_song_the_server_cannot_serve_is_given_up() {
    let home = server(100).await;
    let mut retry = StreamRetry::patient(vec![format!("{}/track", home.uri())], waits(2))
        .then_every(Duration::from_millis(1));
    let response = open_stream(
        &reqwest::Client::new(),
        &mut retry,
        &PlaybackHttpHeaders::default(),
        || true,
    )
    .await
    .unwrap()
    .unwrap();
    assert_eq!(response.status(), reqwest::StatusCode::SERVICE_UNAVAILABLE);
    assert_eq!(home.received_requests().await.unwrap().len(), 3);
}

#[tokio::test]
async fn a_converted_stream_carries_on_behind_what_was_played() {
    let home = server(2).await;
    let mut retry = StreamRetry::patient(vec![format!("{}/track", home.uri())], waits(2))
        .then_every(Duration::from_millis(1));
    let mut reconnects = 0;
    let resumed = resume_stream(
        &reqwest::Client::new(),
        &mut retry,
        &PlaybackHttpHeaders::default(),
        3,
        &mut reconnects,
        || true,
    )
    .await
    .unwrap();
    assert_eq!(resumed.already_had, 3);
    assert_eq!(reconnects, 3);
}

#[tokio::test]
async fn a_converted_stream_the_server_no_longer_serves_is_given_up() {
    let home = server(100).await;
    let mut retry = StreamRetry::patient(vec![format!("{}/track", home.uri())], waits(2))
        .then_every(Duration::from_millis(1));
    let mut reconnects = 0;
    let resumed = tokio::time::timeout(
        Duration::from_secs(5),
        resume_stream(
            &reqwest::Client::new(),
            &mut retry,
            &PlaybackHttpHeaders::default(),
            3,
            &mut reconnects,
            || true,
        ),
    )
    .await
    .expect("asked without an end");
    assert!(resumed.is_none());
    assert_eq!(home.received_requests().await.unwrap().len(), 3);
}

#[test]
fn a_tapped_song_does_not_wait_without_an_end() {
    let mut tapped = StreamRetry::patient(vec!["http://127.0.0.1/track".into()], waits(8))
        .then_every(Duration::from_millis(1));
    tapped.shorten_for_a_tap();
    assert_eq!(tapped.max_reconnects(), 4);
}
