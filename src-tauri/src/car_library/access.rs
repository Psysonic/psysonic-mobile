//! How the car's service reaches the servers without the web view: the file the web view
//! leaves in the app's own storage (`mobileShell/android/androidAutoAccess.ts`). It carries a
//! Subsonic token and its salt, never the password. Nothing of it may be logged, so these
//! types have no `Debug`.

use std::collections::HashMap;
use std::path::Path;

use psysonic_library::dto::LibraryScopePair;
use serde::Deserialize;

use super::Failure;

pub const ACCESS_FILE: &str = "files/car-access.json";
pub const DOWNLOADS_FILE: &str = "files/car-files.json";

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct CarAccess {
    /// The browsed server (its index key), first in the scope.
    pub anchor: String,
    /// The browsed libraries, in the app's order.
    #[serde(default)]
    pub scopes: Vec<LibraryScopePair>,
    pub servers: Vec<CarServer>,
    /// Titles in the app's language, by the names `CarText` asks for.
    #[serde(default)]
    pub texts: HashMap<String, String>,
    /// The mix tab starts a Lucky Mix.
    #[serde(default)]
    pub lucky: bool,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct CarServer {
    /// The key the library index knows the server by.
    pub key: String,
    /// The app's id for it, which the car's rows carry.
    pub id: String,
    pub user: String,
    pub token: String,
    pub salt: String,
    pub client: String,
    /// The address in use first, then the other one.
    pub addresses: Vec<CarAddress>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct CarAddress {
    /// With `/rest`. The headers an address wants stand beside it; `PsysonicCarHttp` adds them.
    pub rest: String,
    /// 0 streams the original.
    #[serde(default)]
    pub max_bit_rate: u32,
    #[serde(default)]
    pub format: String,
}

impl CarAccess {
    pub fn read(data_dir: &Path) -> Result<Self, Failure> {
        let text = std::fs::read_to_string(data_dir.join(ACCESS_FILE))
            .map_err(|_| Failure::Other("no server access yet".into()))?;
        // serde's message can quote the text: keep it out.
        serde_json::from_str(&text).map_err(|_| Failure::Other("server access not readable".into()))
    }

    pub fn scopes(&self) -> Vec<LibraryScopePair> {
        if self.scopes.is_empty() {
            vec![LibraryScopePair {
                server_id: self.anchor.clone(),
                library_id: None,
            }]
        } else {
            self.scopes.clone()
        }
    }

    /// The browsed servers' keys, each once, in order.
    pub fn scope_servers(&self) -> Vec<String> {
        let mut keys: Vec<String> = Vec::new();
        for pair in self.scopes() {
            if !keys.contains(&pair.server_id) {
                keys.push(pair.server_id);
            }
        }
        keys
    }

    /// The libraries chosen on a server; none means all of them.
    pub fn libraries_of(&self, key: &str) -> Vec<String> {
        let scopes = self.scopes();
        let of_server = || scopes.iter().filter(|pair| pair.server_id == key);
        if of_server().any(|pair| pair.library_id.is_none()) {
            return Vec::new();
        }
        of_server()
            .filter_map(|pair| pair.library_id.clone())
            .collect()
    }

    /// A server by its index key or by the app's id for it.
    pub fn server(&self, key_or_id: &str) -> Option<&CarServer> {
        self.servers
            .iter()
            .find(|server| server.key == key_or_id || server.id == key_or_id)
    }

    pub fn profile_id<'a>(&'a self, key: &'a str) -> &'a str {
        self.server(key).map_or(key, |server| server.id.as_str())
    }

    pub fn text(&self, name: &str) -> &str {
        self.texts.get(name).map_or("", String::as_str)
    }
}

impl CarServer {
    fn url(&self, address: &CarAddress, endpoint: &str, params: &[(&str, &str)]) -> String {
        let mut query = url::form_urlencoded::Serializer::new(String::new());
        query
            .extend_pairs(params)
            .append_pair("u", &self.user)
            .append_pair("t", &self.token)
            .append_pair("s", &self.salt)
            .append_pair("v", "1.16.1")
            .append_pair("c", &self.client)
            .append_pair("f", "json");
        format!("{}/{endpoint}.view?{}", address.rest, query.finish())
    }

    /// The same request on each address.
    pub fn urls(&self, endpoint: &str, params: &[(&str, &str)]) -> Vec<String> {
        self.addresses
            .iter()
            .map(|address| self.url(address, endpoint, params))
            .collect()
    }

    /// The song's stream on each address, in the quality chosen for it.
    pub fn stream_urls(&self, song_id: &str) -> Vec<String> {
        self.addresses
            .iter()
            .map(|address| {
                let rate = address.max_bit_rate.to_string();
                let mut params = vec![("id", song_id)];
                if address.max_bit_rate > 0 {
                    params.push(("maxBitRate", &rate));
                }
                if !address.format.is_empty() && address.format != "auto" {
                    params.push(("format", &address.format));
                }
                self.url(address, "stream", &params)
            })
            .collect()
    }
}

/// Songs on the phone, by server key and song id.
#[derive(Default, Deserialize)]
#[serde(transparent)]
pub struct Downloads(HashMap<String, HashMap<String, String>>);

impl Downloads {
    pub fn read(data_dir: &Path) -> Self {
        std::fs::read_to_string(data_dir.join(DOWNLOADS_FILE))
            .ok()
            .and_then(|text| serde_json::from_str(&text).ok())
            .unwrap_or_default()
    }

    pub fn path(&self, key: &str, song_id: &str) -> Option<&str> {
        self.0.get(key)?.get(song_id).map(String::as_str)
    }
}
