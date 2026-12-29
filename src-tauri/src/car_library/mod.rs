//! The car's lists and queues with the app closed: Android Auto starts only Psysonic's car
//! service then, without the web view that builds them otherwise. The service asks here
//! (`src/android/car_bridge.rs`); everything comes from the library index, opened for reading
//! only, and from the file with the server access the web view leaves (`access`). Playlists
//! and radio stations exist on the server alone (`server`).

mod access;
mod lists;
mod rows;
mod server;
mod spoken;
mod tracks;

use std::collections::HashMap;
use std::path::Path;
use std::sync::{Arc, Mutex, MutexGuard};
use std::time::{Duration, Instant};

use psysonic_library::live_search::run_live_search;
use psysonic_library::LibraryStore;
use serde_json::{json, Value};

use access::{CarAccess, Downloads};
use lists::Lists;
use rows::{AlbumTile, Covers};
use tracks::Song;

/// How long shelves and letters stand before they are read again.
const KEEP: Duration = Duration::from_secs(10 * 60);

/// `MediaStore`'s focus values.
const FOCUS_ALBUM: &str = "vnd.android.cursor.item/album";
const FOCUS_ARTIST: &str = "vnd.android.cursor.item/artist";
const FOCUS_SONG: &str = "vnd.android.cursor.item/audio";
const FOCUS_PLAYLIST: &str = "vnd.android.cursor.item/playlist";

struct Kept<T>(Mutex<HashMap<String, (Instant, T)>>);

impl<T: Clone> Kept<T> {
    fn new() -> Self {
        Self(Mutex::new(HashMap::new()))
    }

    fn get(&self, key: &str, load: impl FnOnce() -> Result<T, String>) -> Result<T, String> {
        let lock = || {
            self.0
                .lock()
                .unwrap_or_else(|poisoned| poisoned.into_inner())
        };
        if let Some((at, value)) = lock().get(key) {
            if at.elapsed() < KEEP {
                return Ok(value.clone());
            }
        }
        let value = load()?;
        let mut kept = lock();
        kept.retain(|_, (at, _)| at.elapsed() < KEEP);
        kept.insert(key.to_string(), (Instant::now(), value.clone()));
        Ok(value)
    }
}

/// The library, open for reading, and what was read of it lately.
pub struct Reader {
    store: LibraryStore,
    shelves: Kept<Vec<AlbumTile>>,
    letters: Kept<Vec<String>>,
}

impl Reader {
    pub fn new(store: LibraryStore) -> Self {
        Self {
            store,
            shelves: Kept::new(),
            letters: Kept::new(),
        }
    }

    fn kept_shelf(
        &self,
        key: &str,
        load: impl FnOnce() -> Result<Vec<AlbumTile>, String>,
    ) -> Result<Vec<AlbumTile>, String> {
        self.shelves.get(key, load)
    }

    fn kept_letters(
        &self,
        key: &str,
        load: impl FnOnce() -> Result<Vec<String>, String>,
    ) -> Result<Vec<String>, String> {
        self.letters.get(key, load)
    }
}

/// Why a question has no answer.
#[derive(Debug)]
pub enum Failure {
    /// The library could not be read.
    Library(String),
    /// Something beside it: no server answered, or there is no access to one yet.
    Other(String),
}

impl Failure {
    pub fn message(&self) -> &str {
        match self {
            Self::Library(message) | Self::Other(message) => message,
        }
    }
}

/// The library's own errors are plain messages.
impl From<String> for Failure {
    fn from(message: String) -> Self {
        Self::Library(message)
    }
}

/// Device and inode: restoring a backup puts another file in the same place.
type FileId = (u64, u64);

/// The open reader, kept from one question to the next with what it read, and its file.
pub struct KeptReader(Mutex<Option<(FileId, Arc<Reader>)>>);

impl KeptReader {
    pub const fn new() -> Self {
        Self(Mutex::new(None))
    }

    fn slot(&self) -> MutexGuard<'_, Option<(FileId, Arc<Reader>)>> {
        self.0
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
    }

    pub fn close(&self) {
        *self.slot() = None;
    }

    /// The reader for `file`. The lock is held for opening alone, so a quick list does not
    /// wait for a slow one.
    fn reader(
        &self,
        file: FileId,
        open: impl FnOnce() -> Result<Reader, String>,
    ) -> Result<Arc<Reader>, String> {
        let mut slot = self.slot();
        if let Some((kept, reader)) = slot.as_ref() {
            if *kept == file {
                return Ok(reader.clone());
            }
        }
        *slot = None;
        let reader = Arc::new(open()?);
        *slot = Some((file, reader.clone()));
        Ok(reader)
    }

    /// Answers with the library in `file`, which `open` opens when it is not open yet.
    pub fn answer(
        &self,
        file: FileId,
        open: impl FnOnce() -> Result<Reader, String>,
        data_dir: &Path,
        name: &str,
        args: &Value,
    ) -> Result<Value, Failure> {
        let reader = self.reader(file, open)?;
        let result = answer(&reader, data_dir, name, args);
        // Whatever went wrong with the file, the next question opens it anew. A silent server
        // is no reason to: what was read so far takes seconds to read again.
        if matches!(result, Err(Failure::Library(_))) {
            self.close();
        }
        result
    }
}

/// One question of the car's service. `data_dir` is the app's own folder.
///
/// - `requests` {node}: what the service must ask a server first, `[{server, urls}]`
/// - `list` {node, resume, replies}: the list behind a node, `null` for one not made here
/// - `play` {node, resume, replies}: `{tracks, index}`, `{station}` or `null`
/// - `search` {query, focus, title, artist, album, playlist, replies}: as `play`, or `{node}`
///
/// `resume` is the song to carry on with (`{title, artist, genre, cover}`), `replies` the
/// servers' answers (`[{server, body}]`).
fn answer(reader: &Reader, data_dir: &Path, name: &str, args: &Value) -> Result<Value, Failure> {
    let access = CarAccess::read(data_dir)?;
    let (kind, parts) = rows::parse(args["node"].as_str().unwrap_or(""));
    let replies = &args["replies"];
    let covers = Covers::new(data_dir);
    match name {
        // A song's row plays its list: that is what has to be asked for.
        "requests" => {
            if matches!(kind, "playall" | "shuffle" | "track") {
                let (kind, parts) = rows::parse(parts.first().map_or("", String::as_str));
                return Ok(server::requests(&access, kind, &parts));
            }
            Ok(server::requests(&access, kind, &parts))
        }
        "list" => {
            let offset = |at: usize| parts.get(at).and_then(|p| p.parse().ok()).unwrap_or(0);
            match kind {
                "playlists" => server::playlist_list(&access, &covers, replies, offset(0)),
                "radio" => server::radio_list(&access, &covers, replies),
                "playlist" => {
                    let [server, id, ..] = parts.as_slice() else {
                        return Ok(Value::Null);
                    };
                    Ok(tracks::list(
                        &access,
                        &rows::node("playlist", &[server, id]),
                        &server::playlist_songs(&access, replies)?,
                        offset(2),
                    ))
                }
                _ => {
                    let lists = Lists {
                        reader,
                        access: &access,
                        covers,
                    };
                    Ok(lists.list(kind, &parts, args)?.unwrap_or(Value::Null))
                }
            }
        }
        "play" => {
            let Some((songs, index)) = (match kind {
                "radio" => {
                    let index = parts.first().and_then(|p| p.parse().ok()).unwrap_or(0);
                    let id = parts.get(1).map_or("", String::as_str);
                    let station = server::station(&access, &covers, replies, index, id)?;
                    return Ok(station.map_or(Value::Null, |station| json!({ "station": station })));
                }
                _ => songs_of(reader, &access, kind, &parts, args)?,
            }) else {
                return Ok(Value::Null);
            };
            Ok(play(data_dir, &access, &covers, &songs, index))
        }
        "search" => search(reader, data_dir, &access, &covers, args),
        other => Err(Failure::Other(format!("unknown question {other}"))),
    }
}

fn play(
    data_dir: &Path,
    access: &CarAccess,
    covers: &Covers,
    songs: &[Song],
    index: usize,
) -> Value {
    if songs.is_empty() {
        return Value::Null;
    }
    tracks::queue(access, covers, &Downloads::read(data_dir), songs, index)
}

/// The songs a playable row stands for, and the one to start with.
fn songs_of(
    reader: &Reader,
    access: &CarAccess,
    kind: &str,
    parts: &[String],
    args: &Value,
) -> Result<Option<(Vec<Song>, usize)>, Failure> {
    let shuffled = |mut songs: Vec<Song>| {
        tracks::shuffle(&mut songs);
        Some((songs, 0))
    };
    let list_songs = |list_node: &str| -> Result<Option<Vec<Song>>, Failure> {
        let (kind, parts) = rows::parse(list_node);
        Ok(Some(match (kind, parts.as_slice()) {
            ("album", [server, id, ..]) => tracks::of_album(reader, access, server, id)?,
            ("playlist", _) => server::playlist_songs(access, &args["replies"])?,
            ("favorites", _) => tracks::favorites(reader, access)?,
            _ => return Ok(None),
        }))
    };
    let first = parts.first().map_or("", String::as_str);
    Ok(match kind {
        "playall" => list_songs(first)?.map(|songs| (songs, 0)),
        "shuffle" => list_songs(first)?.and_then(shuffled),
        "track" => list_songs(first)?.map(|songs| {
            let index = parts.get(1).and_then(|p| p.parse().ok()).unwrap_or(0);
            let index = tracks::place_of(&songs, index, parts.get(2).map_or("", String::as_str));
            (songs, index)
        }),
        "random" | "luckymix" => {
            let genre = args["resume"]["genre"].as_str();
            Some((tracks::random_mix(reader, access, genre)?, 0))
        }
        "favplay" => shuffled(tracks::favorites(reader, access)?),
        _ => None,
    })
}

/// "Play … on Psysonic", matched as the app does it (`mobileShell/car/siriPlay.ts`).
fn search(
    reader: &Reader,
    data_dir: &Path,
    access: &CarAccess,
    covers: &Covers,
    args: &Value,
) -> Result<Value, Failure> {
    let said = |name: &str| spoken::strip_app_name(args[name].as_str().unwrap_or(""));
    let focus = args["focus"].as_str().unwrap_or("");
    let named = match focus {
        FOCUS_PLAYLIST => said("playlist"),
        FOCUS_ARTIST => said("artist"),
        FOCUS_ALBUM => said("album"),
        _ => said("title"),
    };
    let query = [named, said("query"), said("artist"), said("album")]
        .into_iter()
        .find(|text| !text.is_empty());
    let Some(query) = query else {
        let songs = tracks::random_mix(reader, access, None)?;
        return Ok(play(data_dir, access, covers, &songs, 0));
    };
    if focus == FOCUS_PLAYLIST {
        let playlists = server::playlists(&args["replies"]).unwrap_or_default();
        let named = playlists
            .iter()
            .find(|(_, playlist)| spoken::same(playlist["name"].as_str().unwrap_or(""), &query));
        if let Some((server, playlist)) = named {
            let list = server::playlist_node(access, server, playlist);
            return Ok(json!({ "node": rows::node("playall", &[&list]) }));
        }
    }
    let artist_hint = said("artist");
    let hits = run_live_search(
        &reader.store,
        &access.anchor,
        &query,
        None,
        Some(&access.scopes()),
        20,
        50,
        100,
    )?;
    let artist = hits
        .artists
        .iter()
        .find(|artist| spoken::same(&artist.name, &query));
    let album = hits
        .albums
        .iter()
        .map(|album| {
            let by = album.artist.as_deref().unwrap_or("");
            (spoken::score(&query, &album.name, by, &artist_hint), album)
        })
        .filter(|(score, _)| *score > 0)
        // The first of the best: `max_by_key` keeps the last one.
        .rev()
        .max_by_key(|(score, _)| *score);
    let song = hits
        .tracks
        .iter()
        .map(|song| {
            let by = song.artist.as_deref().unwrap_or("");
            (spoken::score(&query, &song.title, by, &artist_hint), song)
        })
        .filter(|(score, _)| *score > 0)
        .rev()
        .max_by_key(|(score, _)| *score);
    let score_of = |score: Option<u32>| score.unwrap_or(0);
    let order: [&str; 3] = match focus {
        FOCUS_ARTIST => ["artist", "album", "song"],
        FOCUS_ALBUM => ["album", "song", "artist"],
        FOCUS_SONG => ["song", "album", "artist"],
        _ if artist.is_some() => ["artist", "album", "song"],
        // Album over song on a tie: an album with a title track starts at its first song.
        _ if album.is_some()
            && score_of(album.as_ref().map(|a| a.0)) >= score_of(song.as_ref().map(|s| s.0)) =>
        {
            ["album", "song", "artist"]
        }
        _ => ["song", "album", "artist"],
    };
    for what in order {
        let (songs, index) = match what {
            "artist" => match artist.or(hits.artists.first()) {
                Some(artist) => {
                    let mut songs =
                        tracks::of_artist(reader, access, &artist.server_id, &artist.id)?;
                    tracks::shuffle(&mut songs);
                    (songs, 0)
                }
                None => continue,
            },
            "album" => match album
                .as_ref()
                .map(|(_, album)| *album)
                .or(hits.albums.first())
            {
                Some(album) => (
                    tracks::of_album(reader, access, &album.server_id, &album.id)?,
                    0,
                ),
                None => continue,
            },
            _ => match song.as_ref().map(|(_, song)| *song).or(hits.tracks.first()) {
                Some(song) => song_in_album(reader, access, song)?,
                None => continue,
            },
        };
        let queue = play(data_dir, access, covers, &songs, index);
        if !queue.is_null() {
            return Ok(queue);
        }
    }
    Ok(Value::Null)
}

/// A song, going on with its album.
fn song_in_album(
    reader: &Reader,
    access: &CarAccess,
    song: &psysonic_library::dto::LibraryTrackDto,
) -> Result<(Vec<Song>, usize), String> {
    if let Some(album) = song.album_id.as_deref().filter(|id| !id.is_empty()) {
        let songs = tracks::of_album(reader, access, &song.server_id, album)?;
        if let Some(index) = songs.iter().position(|s| s.text("id") == song.id) {
            return Ok((songs, index));
        }
    }
    Ok((vec![tracks::of_library(access, song.clone())], 0))
}

#[cfg(test)]
mod tests;
