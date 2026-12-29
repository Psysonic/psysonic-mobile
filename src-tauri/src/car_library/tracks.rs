//! Songs for the car: a list's rows, and the queue its player plays. A queue entry has the
//! shape of `CarSnapshotTrack` (`mobileShell/android/androidAutoSnapshot.ts`), so the app can
//! take the queue over whoever built it.

use psysonic_library::advanced_search::run_advanced_search;
use psysonic_library::dto::{
    LibraryScopeAlbumDetailRequest, LibraryScopeArtistDetailRequest, LibraryTrackDto,
};
use psysonic_library::{scope_merge, starred_browse};
use serde_json::{json, Value};

use super::access::{CarAccess, Downloads};
use super::rows::{more_row, node, row, section, sections, Covers, PAGE};
use super::Reader;

/// Songs handed to the car's player at once; a shuffle picks them from the whole list.
const QUEUE_MAX: usize = 500;
/// Songs of a long list kept before the one that was tapped.
const QUEUE_BEFORE: usize = 100;

/// A song of a list, from the library or from a server's answer.
#[derive(Clone)]
pub struct Song {
    /// The server's index key.
    pub server: String,
    /// What the app's own player needs to know of it (`Track`).
    pub track: Value,
}

impl Song {
    pub fn text(&self, field: &str) -> &str {
        self.track[field].as_str().unwrap_or("")
    }
}

/// Unix milliseconds as the ISO text a Subsonic server dates a favourite with.
fn iso_time(ms: i64) -> String {
    let days = ms.div_euclid(86_400_000);
    let rest = ms.rem_euclid(86_400_000);
    // Howard Hinnant's civil-from-days.
    let z = days + 719_468;
    let era = z.div_euclid(146_097);
    let doe = z.rem_euclid(146_097);
    let yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let day = doy - (153 * mp + 2) / 5 + 1;
    let month = if mp < 10 { mp + 3 } else { mp - 9 };
    let year = yoe + era * 400 + i64::from(month <= 2);
    let secs = rest / 1000;
    format!(
        "{year:04}-{month:02}-{day:02}T{:02}:{:02}:{:02}.{:03}Z",
        secs / 3600,
        secs / 60 % 60,
        secs % 60,
        rest % 1000
    )
}

/// Leaves out what is not known: the app tells an absent field from a null one.
fn without_nulls(mut track: Value) -> Value {
    if let Some(fields) = track.as_object_mut() {
        fields.retain(|_, value| !value.is_null());
    }
    track
}

pub fn of_library(access: &CarAccess, song: LibraryTrackDto) -> Song {
    let track = without_nulls(json!({
        "id": song.id,
        "title": song.title,
        "artist": song.artist.unwrap_or_default(),
        "album": song.album,
        "coverArt": song.cover_art_id.or_else(|| song.album_id.clone()),
        "albumId": song.album_id.unwrap_or_default(),
        "artistId": song.artist_id,
        "duration": song.duration_sec,
        "discNumber": song.disc_number,
        "track": song.track_number,
        "year": song.year,
        "genre": song.genre,
        "starred": song.starred_at.map(iso_time),
        "serverId": access.profile_id(&song.server_id),
        "replayGainTrackDb": song.replay_gain_track_db,
        "replayGainAlbumDb": song.replay_gain_album_db,
        "replayGainPeak": song.replay_gain_peak,
        "suffix": song.suffix,
        "bitRate": song.bit_rate,
    }));
    Song {
        server: song.server_id,
        track,
    }
}

/// A song as a Subsonic server lists it (a playlist's entry).
pub fn of_server(access: &CarAccess, key: &str, song: &Value) -> Song {
    let gain = &song["replayGain"];
    let track = without_nulls(json!({
        "id": song["id"],
        "title": song["title"],
        "artist": song["artist"].as_str().unwrap_or(""),
        "album": song["album"].as_str().unwrap_or(""),
        "coverArt": song["coverArt"],
        "albumId": song["albumId"].as_str().unwrap_or(""),
        "artistId": song["artistId"],
        "duration": song["duration"].as_f64().unwrap_or(0.0),
        "discNumber": song["discNumber"],
        "track": song["track"],
        "year": song["year"],
        "genre": song["genre"],
        "starred": song["starred"],
        "serverId": access.profile_id(key),
        "replayGainTrackDb": gain["trackGain"],
        "replayGainAlbumDb": gain["albumGain"],
        "replayGainPeak": gain["trackPeak"],
        "suffix": song["suffix"],
        "bitRate": song["bitRate"],
    }));
    Song {
        server: key.to_string(),
        track,
    }
}

fn of_library_all(access: &CarAccess, songs: Vec<LibraryTrackDto>) -> Vec<Song> {
    songs
        .into_iter()
        .map(|song| of_library(access, song))
        .collect()
}

fn key_of<'a>(access: &'a CarAccess, server: &'a str) -> &'a str {
    access.server(server).map_or(server, |s| s.key.as_str())
}

pub fn of_album(
    reader: &Reader,
    access: &CarAccess,
    server: &str,
    album_id: &str,
) -> Result<Vec<Song>, String> {
    let detail = scope_merge::album_detail(
        &reader.store,
        &LibraryScopeAlbumDetailRequest {
            scopes: access.scopes(),
            album_id: album_id.to_string(),
            server_id: key_of(access, server).to_string(),
        },
    )?;
    Ok(of_library_all(access, detail.tracks))
}

pub fn of_artist(
    reader: &Reader,
    access: &CarAccess,
    server: &str,
    artist_id: &str,
) -> Result<Vec<Song>, String> {
    let detail = scope_merge::artist_detail(
        &reader.store,
        &LibraryScopeArtistDetailRequest {
            scopes: access.scopes(),
            artist_id: artist_id.to_string(),
            server_id: key_of(access, server).to_string(),
            include_tracks: true,
            top_tracks_limit: None,
        },
    )?;
    Ok(of_library_all(access, detail.tracks))
}

pub fn favorites(reader: &Reader, access: &CarAccess) -> Result<Vec<Song>, String> {
    let mut songs = Vec::new();
    for key in access.scope_servers() {
        songs.extend(starred_browse::list_starred(&reader.store, &key)?.tracks);
    }
    Ok(of_library_all(access, songs))
}

pub fn random(
    reader: &Reader,
    access: &CarAccess,
    limit: usize,
    genre: Option<&str>,
) -> Result<Vec<LibraryTrackDto>, String> {
    let filters = genre
        .map(|genre| json!([{ "field": "genre", "op": "eq", "value": genre }]))
        .unwrap_or_else(|| json!([]));
    let request = json!({
        "serverId": access.anchor,
        "libraryScopes": access.scopes(),
        "entityTypes": ["track"],
        "filters": filters,
        "sort": [{ "field": "random", "dir": "asc" }],
        "limit": limit, "skipTotals": true,
    });
    let request = serde_json::from_value(request).map_err(|e| e.to_string())?;
    Ok(run_advanced_search(&reader.store, &request)?.tracks)
}

/// The random mix: the playing song's genre, or any songs when that has too few.
pub fn random_mix(
    reader: &Reader,
    access: &CarAccess,
    genre: Option<&str>,
) -> Result<Vec<Song>, String> {
    const SIZE: usize = 50;
    const GENRE_MIN: usize = 10;
    if let Some(genre) = genre.map(str::trim).filter(|genre| !genre.is_empty()) {
        let songs = random(reader, access, SIZE, Some(genre)).unwrap_or_default();
        if songs.len() >= GENRE_MIN {
            return Ok(of_library_all(access, songs));
        }
    }
    Ok(of_library_all(access, random(reader, access, SIZE, None)?))
}

/// "Play all", "Shuffle" and a row per song. A song's row names it as well as its place: the
/// list may have changed by the time it is tapped.
pub fn list(access: &CarAccess, list_node: &str, songs: &[Song], offset: usize) -> Value {
    if songs.is_empty() {
        return sections(Vec::new());
    }
    let mut out = Vec::new();
    if offset == 0 {
        out.push(section(vec![
            row(
                node("playall", &[list_node]),
                access.text("playAll"),
                "",
                false,
            ),
            row(
                node("shuffle", &[list_node]),
                access.text("shuffle"),
                "",
                false,
            ),
        ]));
    }
    let mut items: Vec<Value> = songs
        .iter()
        .enumerate()
        .skip(offset)
        .take(PAGE)
        .map(|(index, song)| {
            row(
                node("track", &[list_node, &index.to_string(), song.text("id")]),
                song.text("title"),
                song.text("artist"),
                false,
            )
        })
        .collect();
    if songs.len() > offset + PAGE {
        let (kind, parts) = super::rows::parse(list_node);
        let parts: Vec<&str> = parts.iter().map(String::as_str).collect();
        items.push(more_row(access, kind, &parts, offset + PAGE));
    }
    out.push(section(items));
    sections(out)
}

/// Where a tapped row's song is now: at its place, or wherever the list has it since.
pub fn place_of(songs: &[Song], index: usize, id: &str) -> usize {
    let is_it = |song: &Song| song.text("id") == id;
    if id.is_empty() || songs.get(index).is_some_and(is_it) {
        return index.min(songs.len().saturating_sub(1));
    }
    songs
        .iter()
        .position(is_it)
        .unwrap_or_else(|| index.min(songs.len().saturating_sub(1)))
}

/// Fisher–Yates; the clock is random enough for a playlist.
pub fn shuffle<T>(items: &mut [T]) {
    let mut state = std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map_or(1, |now| now.as_nanos() as u64)
        | 1;
    for at in (1..items.len()).rev() {
        state ^= state << 13;
        state ^= state >> 7;
        state ^= state << 17;
        items.swap(at, (state % (at as u64 + 1)) as usize);
    }
}

/// What the car's player plays: entries, and the one to start with.
pub fn queue(
    access: &CarAccess,
    covers: &Covers,
    downloads: &Downloads,
    songs: &[Song],
    index: usize,
) -> Value {
    let from = if songs.len() > QUEUE_MAX {
        index.saturating_sub(QUEUE_BEFORE)
    } else {
        0
    };
    let tracks: Vec<Value> = songs
        .iter()
        .skip(from)
        .take(QUEUE_MAX)
        .map(|song| entry(access, covers, downloads, song))
        .collect();
    json!({ "tracks": tracks, "index": index - from })
}

fn entry(access: &CarAccess, covers: &Covers, downloads: &Downloads, song: &Song) -> Value {
    let mut streams = access
        .server(&song.server)
        .map(|server| server.stream_urls(song.text("id")))
        .unwrap_or_default()
        .into_iter();
    let stream = streams.next().unwrap_or_default();
    let url = downloads
        .path(&song.server, song.text("id"))
        .map_or_else(|| stream.clone(), |path| format!("psysonic-local://{path}"));
    let mut cover = json!({});
    covers.album(
        &mut cover,
        access,
        &song.server,
        song.text("albumId"),
        Some(song.text("coverArt")).filter(|id| !id.is_empty()),
    );
    let mut entry = json!({
        "track": song.track,
        "url": url,
        "stream": stream,
        "alt": streams.next().unwrap_or_default(),
        "cover": cover["image"].as_str().unwrap_or(""),
    });
    if !cover["fetch"].is_null() {
        entry["coverFetch"] = cover["fetch"].take();
    }
    entry
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn dates_a_favourite_like_the_web_view() {
        assert_eq!(iso_time(0), "1970-01-01T00:00:00.000Z");
        assert_eq!(iso_time(1_709_210_096_789), "2024-02-29T12:34:56.789Z");
    }
}
