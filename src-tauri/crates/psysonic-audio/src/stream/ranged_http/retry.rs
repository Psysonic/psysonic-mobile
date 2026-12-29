//! How a ranged download carries on after the connection broke.

use std::time::Duration;

use reqwest::{Response, StatusCode};

use crate::engine::PlaybackHttpHeaders;
use crate::stream::TRACK_STREAM_MAX_RECONNECTS;

/// Waits between the attempts on a phone, about forty seconds in all: long enough for a tunnel
/// or the way from Wi-Fi to mobile data, and well within the two minutes a decoder read waits.
const PHONE_WAITS_MS: [u64; 8] = [200, 1_000, 2_000, 4_000, 8_000, 8_000, 8_000, 8_000];

/// The gap between the attempts once these waits are used up. A song that has begun, or that the
/// queue moved on to, keeps its place for as long as the dead spot lasts.
const PHONE_LONG_WAIT_MS: u64 = 8_000;

/// How many of these waits a song the listener picked gets, about seven seconds.
const TAP_ATTEMPTS: usize = 4;

pub(crate) struct StreamRetry {
    /// The address in use first, then the server's other ones.
    urls: Vec<String>,
    current: usize,
    waits: Vec<Duration>,
    /// Set: goes on asking at this pace after `waits`, until the song is no longer wanted.
    then_every: Option<Duration>,
    /// Server errors in answer since music last came in.
    refusals: usize,
    /// Phone behaviour: also waits after a broken body, tries the other address, and takes a
    /// server error for a passing one.
    pub(crate) patient: bool,
}

impl StreamRetry {
    /// The desktop keeps its three quick attempts on the one address.
    /// Mobile: see MOBILE.md "Deliberate differences".
    pub(crate) fn for_playback(url: &str, headers: &PlaybackHttpHeaders) -> Self {
        if cfg!(any(target_os = "ios", target_os = "android")) {
            let mut urls = vec![url.to_string()];
            urls.extend(headers.other_urls(url));
            Self::patient(urls, PHONE_WAITS_MS.map(Duration::from_millis).to_vec())
                .then_every(Duration::from_millis(PHONE_LONG_WAIT_MS))
        } else {
            Self::quick(url)
        }
    }

    pub(super) fn quick(url: &str) -> Self {
        Self {
            urls: vec![url.to_string()],
            current: 0,
            waits: vec![Duration::from_millis(200); TRACK_STREAM_MAX_RECONNECTS as usize],
            then_every: None,
            refusals: 0,
            patient: false,
        }
    }

    pub(super) fn patient(urls: Vec<String>, waits: Vec<Duration>) -> Self {
        Self {
            urls,
            current: 0,
            waits,
            then_every: None,
            refusals: 0,
            patient: true,
        }
    }

    pub(super) fn then_every(mut self, gap: Duration) -> Self {
        self.then_every = Some(gap);
        self
    }

    pub(crate) fn url(&self) -> &str {
        &self.urls[self.current]
    }

    pub(super) fn urls(&self) -> &[String] {
        &self.urls
    }

    pub(crate) fn max_reconnects(&self) -> u32 {
        match self.then_every {
            Some(_) => u32::MAX,
            None => self.waits.len() as u32,
        }
    }

    pub(super) fn wait_before(&self, reconnect: u32) -> Duration {
        self.waits
            .get(reconnect as usize)
            .copied()
            .or(self.then_every)
            .unwrap_or_default()
    }

    /// Whoever tapped the song is looking at the screen: tell them after seconds, not after the
    /// time a tunnel takes.
    pub(crate) fn shorten_for_a_tap(&mut self) {
        self.waits.truncate(TAP_ATTEMPTS);
        self.then_every = None;
    }

    /// The attempt failed: the next one goes to the next address.
    pub(super) fn next_address(&mut self) {
        self.current = (self.current + 1) % self.urls.len();
    }

    /// Whether to ask again after this answer: a server error may pass (a proxy whose server is
    /// still away). One that stays may be about this one song, so it gets as many attempts as
    /// there are `waits`; only silence is worth waiting for without an end. Counted on its own,
    /// or the first error after a long dead spot would end the song.
    pub(super) fn waits_out(&mut self, status: StatusCode) -> bool {
        if !self.patient || !status.is_server_error() {
            return false;
        }
        self.refusals += 1;
        self.refusals <= self.waits.len()
    }

    /// Music came in: the server serves this song.
    pub(crate) fn music_came_in(&mut self) {
        self.refusals = 0;
    }

    /// Another address must serve the very same file, or the rest would not fit.
    pub(super) fn is_same_file(&self, response: &Response, total_size: usize) -> bool {
        if !self.patient {
            return true;
        }
        response
            .headers()
            .get(reqwest::header::CONTENT_RANGE)
            .and_then(|value| value.to_str().ok())
            .and_then(|value| value.rsplit('/').next())
            .and_then(|total| total.parse::<usize>().ok())
            .is_none_or(|total| total == total_size)
    }
}

/// Asks for a song's stream from the start. A song that is due in a dead spot waits for the
/// connection like one that breaks off, or the queue would race past song after song.
/// `Ok(None)`: another song was chosen meanwhile. The desktop asks once.
pub(crate) async fn open_stream(
    client: &reqwest::Client,
    retry: &mut StreamRetry,
    headers: &PlaybackHttpHeaders,
    wanted: impl Fn() -> bool,
) -> Result<Option<Response>, reqwest::Error> {
    let mut attempt = 0;
    loop {
        let answer = headers
            .apply(retry.url(), client.get(retry.url()))
            .send()
            .await;
        let passing = match &answer {
            Ok(response) => retry.waits_out(response.status()),
            Err(_) => retry.patient,
        };
        if !passing || attempt >= retry.max_reconnects() {
            return answer.map(Some);
        }
        if !wanted() {
            return Ok(None);
        }
        tokio::time::sleep(retry.wait_before(attempt)).await;
        if !wanted() {
            return Ok(None);
        }
        attempt += 1;
        retry.next_address();
    }
}

/// The rest of a stream that broke off.
pub(crate) struct Resumed {
    pub(crate) response: Response,
    /// Bytes at its start that were played already: the server sent the song from the beginning.
    pub(crate) already_had: u64,
}

/// Asks for the rest of a song after a break. A stream the server converts on the way knows no
/// ranges, so it is asked for again and its known part left out. `None`: the song is over, or
/// another one was chosen meanwhile. Phones only, see [`StreamRetry::for_playback`].
pub(crate) async fn resume_stream(
    client: &reqwest::Client,
    retry: &mut StreamRetry,
    headers: &PlaybackHttpHeaders,
    downloaded: u64,
    reconnects: &mut u32,
    wanted: impl Fn() -> bool,
) -> Option<Resumed> {
    loop {
        if *reconnects >= retry.max_reconnects() {
            return None;
        }
        tokio::time::sleep(retry.wait_before(*reconnects)).await;
        if !wanted() {
            return None;
        }
        *reconnects += 1;
        retry.next_address();
        let mut request = client.get(retry.url());
        if downloaded > 0 {
            request = request.header(reqwest::header::RANGE, format!("bytes={downloaded}-"));
        }
        let Ok(response) = headers.apply(retry.url(), request).send().await else {
            continue;
        };
        match response.status() {
            StatusCode::PARTIAL_CONTENT => {
                return Some(Resumed {
                    response,
                    already_had: 0,
                })
            }
            StatusCode::OK => {
                return Some(Resumed {
                    response,
                    already_had: downloaded,
                })
            }
            status if retry.waits_out(status) => continue,
            status => {
                crate::app_eprintln!("[audio] streaming reconnect returned {status}, stopping");
                return None;
            }
        }
    }
}
