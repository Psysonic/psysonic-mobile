//! What only a server knows, playlists and radio stations. The car's service makes the
//! requests (`PsysonicCarHttp`); this says which, and reads the answers.

use serde_json::{json, Value};

use super::access::CarAccess;
use super::rows::{more_row, node, row, section, sections, Covers, PAGE};
use super::tracks::{of_server, Song};
use super::Failure;

/// The app's own shared-session playlists.
const HIDDEN_PREFIX: &str = "__psyorbit_";

/// The requests a node needs answered first: `[{server, urls}]`, the urls one per address of the
/// same server. Empty for everything the library answers.
pub fn requests(access: &CarAccess, kind: &str, parts: &[String]) -> Value {
    let ask = |key: &str, endpoint: &str, params: &[(&str, &str)]| {
        access
            .server(key)
            .map(|server| json!({ "server": server.key, "urls": server.urls(endpoint, params) }))
    };
    match kind {
        "playlists" => access
            .scope_servers()
            .iter()
            .filter_map(|key| ask(key, "getPlaylists", &[]))
            .collect(),
        "radio" => ask(&access.anchor, "getInternetRadioStations", &[])
            .into_iter()
            .collect(),
        "playlist" => match parts {
            [server, id, ..] => ask(server, "getPlaylist", &[("id", id)])
                .into_iter()
                .collect(),
            _ => json!([]),
        },
        _ => json!([]),
    }
}

/// The good answers among `replies` (`[{server, body}]`), by server; an error when none came,
/// since an empty list would say the server has nothing.
fn answers(replies: &Value) -> Result<Vec<(String, Value)>, Failure> {
    let good: Vec<(String, Value)> = replies
        .as_array()
        .into_iter()
        .flatten()
        .filter_map(|reply| {
            let mut body: Value = serde_json::from_str(reply["body"].as_str()?).ok()?;
            let response = body["subsonic-response"].take();
            (response["status"] == "ok")
                .then(|| (reply["server"].as_str().unwrap_or("").to_string(), response))
        })
        .collect();
    if good.is_empty() {
        return Err(Failure::Other("no server answered".into()));
    }
    Ok(good)
}

fn items<'a>(response: &'a Value, group: &str, name: &str) -> Vec<&'a Value> {
    response[group][name]
        .as_array()
        .into_iter()
        .flatten()
        .collect()
}

/// `(server key, playlist)` in the app's order.
pub fn playlists(replies: &Value) -> Result<Vec<(String, Value)>, Failure> {
    Ok(answers(replies)?
        .into_iter()
        .flat_map(|(server, response)| {
            items(&response, "playlists", "playlist")
                .into_iter()
                .filter(|playlist| {
                    let name = playlist["name"].as_str().unwrap_or("");
                    !name.starts_with(HIDDEN_PREFIX)
                })
                .map(|playlist| (server.clone(), playlist.clone()))
                .collect::<Vec<_>>()
        })
        .collect())
}

pub fn playlist_node(access: &CarAccess, server: &str, playlist: &Value) -> String {
    let id = playlist["id"].as_str().unwrap_or("");
    node("playlist", &[access.profile_id(server), id])
}

pub fn playlist_list(
    access: &CarAccess,
    covers: &Covers,
    replies: &Value,
    offset: usize,
) -> Result<Value, Failure> {
    let all = playlists(replies)?;
    let mut rows: Vec<Value> = all
        .iter()
        .skip(offset)
        .take(PAGE)
        .map(|(server, playlist)| {
            let mut row = row(
                playlist_node(access, server, playlist),
                playlist["name"].as_str().unwrap_or(""),
                &playlist["songCount"].as_u64().unwrap_or(0).to_string(),
                true,
            );
            if let Some(cover) = playlist["coverArt"].as_str() {
                covers.picture(&mut row, access, server, cover);
            }
            row
        })
        .collect();
    if all.len() > offset + PAGE {
        rows.push(more_row(access, "playlists", &[], offset + PAGE));
    }
    Ok(sections(vec![section(rows)]))
}

pub fn playlist_songs(access: &CarAccess, replies: &Value) -> Result<Vec<Song>, Failure> {
    Ok(answers(replies)?
        .iter()
        .flat_map(|(server, response)| {
            items(response, "playlist", "entry")
                .into_iter()
                .map(|song| of_server(access, server, song))
                .collect::<Vec<_>>()
        })
        .collect())
}

fn stations(replies: &Value) -> Result<Vec<(String, Value)>, Failure> {
    Ok(answers(replies)?
        .into_iter()
        .flat_map(|(server, response)| {
            items(&response, "internetRadioStations", "internetRadioStation")
                .into_iter()
                .map(|station| (server.clone(), station.clone()))
                .collect::<Vec<_>>()
        })
        .collect())
}

pub fn radio_list(access: &CarAccess, covers: &Covers, replies: &Value) -> Result<Value, Failure> {
    let rows = stations(replies)?
        .iter()
        .enumerate()
        .map(|(index, (server, station))| {
            let mut row = row(
                node(
                    "radio",
                    &[&index.to_string(), station["id"].as_str().unwrap_or("")],
                ),
                station["name"].as_str().unwrap_or(""),
                "",
                false,
            );
            if let Some(cover) = station["coverArt"].as_str() {
                covers.picture(&mut row, access, server, cover);
            }
            row
        })
        .collect();
    Ok(sections(vec![section(rows)]))
}

/// The tapped station, by its id; rows without one go by their place.
pub fn station(
    access: &CarAccess,
    covers: &Covers,
    replies: &Value,
    index: usize,
    id: &str,
) -> Result<Option<Value>, Failure> {
    let all = stations(replies)?;
    let found = if id.is_empty() {
        all.get(index)
    } else {
        all.iter().find(|(_, station)| station["id"] == id)
    };
    Ok(found.map(|(server, station)| {
        let mut logo = json!({});
        if let Some(cover) = station["coverArt"].as_str() {
            covers.picture(&mut logo, access, server, cover);
        }
        let mut entry = json!({
            "id": station["id"], "name": station["name"], "url": station["streamUrl"],
            "cover": logo["image"].as_str().unwrap_or(""),
        });
        if logo["fetch"].is_object() {
            entry["coverFetch"] = logo["fetch"].take();
        }
        entry
    }))
}
