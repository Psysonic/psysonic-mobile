use std::sync::Arc;
use std::time::Duration;

use tauri::Manager;

use super::AudioEngine;

pub(crate) fn audio_http_client(state: &AudioEngine) -> reqwest::Client {
    state
        .http_client
        .read()
        .map(|c| c.clone())
        .unwrap_or_default()
}

/// Time to open the connection to the server.
const CONNECT_TIMEOUT: Duration = Duration::from_secs(15);
/// A body that sends nothing for this long counts as stalled.
const READ_TIMEOUT: Duration = Duration::from_secs(30);

/// Builder for the playback HTTP clients. Audio is already compressed, and a
/// proxy that compresses it anyway drops `Content-Length` and `Accept-Ranges`,
/// which sends playback to the non-seekable stream reader.
///
/// No total deadline: it would include the body, so every stream and preload
/// longer than the deadline was cut off (a transcoded stream has no length and
/// stays open for the whole song). Stalls are caught per read instead.
pub(crate) fn audio_http_client_builder(ua: &str) -> reqwest::ClientBuilder {
    audio_http_client_builder_with(ua, READ_TIMEOUT)
}

fn audio_http_client_builder_with(ua: &str, read_timeout: Duration) -> reqwest::ClientBuilder {
    reqwest::Client::builder()
        .connect_timeout(CONNECT_TIMEOUT)
        .read_timeout(read_timeout)
        .use_rustls_tls()
        .user_agent(ua)
        .no_gzip()
        .no_brotli()
}

pub fn refresh_http_user_agent(state: &AudioEngine, ua: &str) {
    let client = audio_http_client_builder(ua).build().unwrap_or_default();
    if let Ok(mut slot) = state.http_client.write() {
        *slot = client;
    }
}

pub(crate) fn apply_playback_request_headers(
    registry: Option<&psysonic_core::server_http::ServerHttpRegistry>,
    server_id: Option<&str>,
    url: &str,
    req: reqwest::RequestBuilder,
) -> reqwest::RequestBuilder {
    psysonic_core::server_http::apply_optional_registry_headers(registry, server_id, url, req)
}

/// Custom HTTP headers for reverse-proxy gates — cloned into background download tasks.
#[derive(Clone, Default)]
pub(crate) struct PlaybackHttpHeaders {
    registry: Option<Arc<psysonic_core::server_http::ServerHttpRegistry>>,
    server_id: Option<String>,
}

impl PlaybackHttpHeaders {
    pub fn from_app(app: &tauri::AppHandle, server_id: Option<&str>) -> Self {
        Self {
            registry: app
                .try_state::<Arc<psysonic_core::server_http::ServerHttpRegistry>>()
                .map(|s| Arc::clone(&*s)),
            server_id: server_id.filter(|s| !s.is_empty()).map(str::to_string),
        }
    }

    /// `url` on the server's other addresses (home and public).
    pub fn other_urls(&self, url: &str) -> Vec<String> {
        self.registry
            .as_ref()
            .map(|registry| registry.other_urls(self.server_id.as_deref(), url))
            .unwrap_or_default()
    }

    pub fn apply(&self, url: &str, req: reqwest::RequestBuilder) -> reqwest::RequestBuilder {
        apply_playback_request_headers(
            self.registry.as_deref(),
            self.server_id.as_deref(),
            url,
            req,
        )
    }
}

pub(crate) fn scoped_http_get(
    state: &AudioEngine,
    registry: Option<&psysonic_core::server_http::ServerHttpRegistry>,
    server_id: Option<&str>,
    url: &str,
) -> reqwest::RequestBuilder {
    apply_playback_request_headers(registry, server_id, url, audio_http_client(state).get(url))
}

/// Resolve registry + server id for playback/preload HTTP GETs.
pub(crate) fn playback_scoped_get(
    state: &AudioEngine,
    app: &tauri::AppHandle,
    url: &str,
    server_id: Option<&str>,
) -> reqwest::RequestBuilder {
    let registry = app
        .try_state::<Arc<psysonic_core::server_http::ServerHttpRegistry>>()
        .map(|s| Arc::clone(&*s));
    let sid = server_id
        .filter(|s| !s.is_empty())
        .map(str::to_string)
        .or_else(|| state.current_playback_server_id.lock().unwrap().clone());
    scoped_http_get(state, registry.as_deref(), sid.as_deref(), url)
}

#[cfg(test)]
mod tests {
    use super::audio_http_client_builder;
    use wiremock::matchers::method;
    use wiremock::{Mock, MockServer, ResponseTemplate};

    #[tokio::test]
    async fn audio_client_does_not_offer_content_coding() {
        let server = MockServer::start().await;
        Mock::given(method("GET"))
            .respond_with(ResponseTemplate::new(200))
            .mount(&server)
            .await;

        let client = audio_http_client_builder("psysonic-test").build().unwrap();
        client.get(server.uri()).send().await.unwrap();

        let requests = server.received_requests().await.unwrap();
        assert_eq!(requests.len(), 1);
        assert!(requests[0].headers.get("accept-encoding").is_none());
    }

    /// A chunked body that sends `chunks` pieces, `gap` apart, after the headers.
    async fn dribbling_server(chunks: usize, gap: std::time::Duration) -> String {
        use tokio::io::{AsyncReadExt, AsyncWriteExt};
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        tokio::spawn(async move {
            let (mut socket, _) = listener.accept().await.unwrap();
            let mut request = [0u8; 1024];
            let _ = socket.read(&mut request).await;
            socket
                .write_all(b"HTTP/1.1 200 OK\r\nContent-Type: audio/ogg\r\nTransfer-Encoding: chunked\r\n\r\n")
                .await
                .unwrap();
            for _ in 0..chunks {
                tokio::time::sleep(gap).await;
                if socket.write_all(b"4\r\naudi\r\n").await.is_err() {
                    return;
                }
            }
            let _ = socket.write_all(b"0\r\n\r\n").await;
        });
        format!("http://{addr}/stream")
    }

    #[tokio::test]
    async fn a_body_longer_than_the_read_timeout_is_not_cut_off() {
        use std::time::Duration;
        // 8 pieces 150 ms apart: 1.2 s in all, four times the read timeout.
        let url = dribbling_server(8, Duration::from_millis(150)).await;
        let client =
            super::audio_http_client_builder_with("psysonic-test", Duration::from_millis(300))
                .build()
                .unwrap();
        let body = client.get(url).send().await.unwrap().bytes().await.unwrap();
        assert_eq!(body.len(), 8 * 4);
    }

    #[tokio::test]
    async fn a_stalled_body_still_fails() {
        use std::time::Duration;
        let url = dribbling_server(2, Duration::from_millis(900)).await;
        let client =
            super::audio_http_client_builder_with("psysonic-test", Duration::from_millis(300))
                .build()
                .unwrap();
        let result = client.get(url).send().await.unwrap().bytes().await;
        assert!(result.is_err());
    }
}
