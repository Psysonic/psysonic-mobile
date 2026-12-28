//! How a ranged download carries on after the connection broke.

use std::time::Duration;

use reqwest::{Response, StatusCode};

use crate::engine::PlaybackHttpHeaders;
use crate::stream::TRACK_STREAM_MAX_RECONNECTS;

/// Waits between the attempts on a phone, about forty seconds in all: long enough for a tunnel
/// or the way from Wi-Fi to mobile data, and well within the two minutes a decoder read waits.
const PHONE_WAITS_MS: [u64; 8] = [200, 1_000, 2_000, 4_000, 8_000, 8_000, 8_000, 8_000];

pub(super) struct StreamRetry {
    /// The address in use first, then the server's other ones.
    urls: Vec<String>,
    current: usize,
    waits: Vec<Duration>,
    /// Phone behaviour: also waits after a broken body, tries the other address, and takes a
    /// server error for a passing one.
    pub(super) patient: bool,
}

impl StreamRetry {
    /// The desktop keeps its three quick attempts on the one address.
    /// Mobile: see MOBILE.md "Deliberate differences".
    pub(super) fn for_playback(url: &str, headers: &PlaybackHttpHeaders) -> Self {
        if cfg!(any(target_os = "ios", target_os = "android")) {
            let mut urls = vec![url.to_string()];
            urls.extend(headers.other_urls(url));
            Self::patient(urls, PHONE_WAITS_MS.map(Duration::from_millis).to_vec())
        } else {
            Self::quick(url)
        }
    }

    pub(super) fn quick(url: &str) -> Self {
        Self {
            urls: vec![url.to_string()],
            current: 0,
            waits: vec![Duration::from_millis(200); TRACK_STREAM_MAX_RECONNECTS as usize],
            patient: false,
        }
    }

    pub(super) fn patient(urls: Vec<String>, waits: Vec<Duration>) -> Self {
        Self {
            urls,
            current: 0,
            waits,
            patient: true,
        }
    }

    pub(super) fn url(&self) -> &str {
        &self.urls[self.current]
    }

    pub(super) fn urls(&self) -> &[String] {
        &self.urls
    }

    pub(super) fn max_reconnects(&self) -> u32 {
        self.waits.len() as u32
    }

    pub(super) fn wait_before(&self, reconnect: u32) -> Duration {
        self.waits
            .get(reconnect as usize)
            .copied()
            .unwrap_or_default()
    }

    /// The attempt failed: the next one goes to the next address.
    pub(super) fn next_address(&mut self) {
        self.current = (self.current + 1) % self.urls.len();
    }

    /// The answer is a passing failure (a proxy whose server is still away).
    pub(super) fn is_passing_failure(&self, status: StatusCode) -> bool {
        self.patient && status.is_server_error()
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
