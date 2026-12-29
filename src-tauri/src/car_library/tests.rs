use std::path::PathBuf;

use psysonic_library::repos::{ArtistRepository, TrackRepository};
use psysonic_library::sync::mapping::navidrome_song_to_track_row;

use super::*;

/// The app's folder for one test.
struct DataDir(PathBuf);

impl DataDir {
    fn new(name: &str, access: Value) -> Self {
        let dir = std::env::temp_dir().join(format!("psysonic-car-{name}-{}", std::process::id()));
        std::fs::create_dir_all(dir.join("files")).unwrap();
        std::fs::write(dir.join(access::ACCESS_FILE), access.to_string()).unwrap();
        Self(dir)
    }
}

impl Drop for DataDir {
    fn drop(&mut self) {
        let _ = std::fs::remove_dir_all(&self.0);
    }
}

fn access() -> Value {
    json!({
        "anchor": "home.example",
        "scopes": [{ "serverId": "home.example", "libraryId": null }],
        "servers": [{
            "key": "home.example", "id": "profile-1",
            "user": "user", "token": "tok", "salt": "salt", "client": "psysonic-android",
            "addresses": [
                { "rest": "http://lan.example/rest" },
                { "rest": "https://home.example/rest", "maxBitRate": 192, "format": "opus" },
            ],
        }],
        "texts": { "more": "Load more", "playAll": "Play all", "showAll": "Show all" },
    })
}

struct Song<'a> {
    id: &'a str,
    title: &'a str,
    artist: &'a str,
    album: &'a str,
    genre: &'a str,
    no: u32,
}

fn library(songs: &[Song]) -> Reader {
    let store = LibraryStore::open_in_memory();
    let slug = |text: &str| text.to_lowercase().replace(' ', "-");
    let rows: Vec<_> = songs
        .iter()
        .map(|song| {
            navidrome_song_to_track_row(
                "home.example",
                &json!({
                    "id": song.id, "title": song.title, "album": song.album,
                    "albumId": format!("al-{}", slug(song.album)),
                    "artist": song.artist, "artistId": format!("ar-{}", slug(song.artist)),
                    "albumArtist": song.artist, "albumArtistId": format!("ar-{}", slug(song.artist)),
                    "genre": song.genre, "trackNumber": song.no, "duration": 200,
                }),
                1,
                Some("lib1"),
            )
            .unwrap()
        })
        .collect();
    TrackRepository::new(&store).upsert_batch(&rows).unwrap();
    let artists: Vec<_> = songs
        .iter()
        .map(|song| {
            json!({
                "id": format!("ar-{}", slug(song.artist)), "name": song.artist, "albumCount": 1,
            })
        })
        .collect();
    let index = json!({ "ignoredArticles": "The", "index": [{ "name": "#", "artist": artists }] });
    ArtistRepository::new(&store)
        .upsert_index("home.example", &serde_json::from_value(index).unwrap(), 1)
        .unwrap();
    Reader::new(store)
}

fn small_library() -> Reader {
    library(&[
        Song {
            id: "t2",
            title: "Second Song",
            artist: "Band A",
            album: "First Album",
            genre: "Rock",
            no: 2,
        },
        Song {
            id: "t1",
            title: "First Song",
            artist: "Band A",
            album: "First Album",
            genre: "Rock",
            no: 1,
        },
        Song {
            id: "t3",
            title: "Other Song",
            artist: "Band B",
            album: "Second Album",
            genre: "Pop",
            no: 1,
        },
    ])
}

fn ask(reader: &Reader, dir: &DataDir, name: &str, args: Value) -> Value {
    answer(reader, &dir.0, name, &args).unwrap()
}

fn list(reader: &Reader, dir: &DataDir, node: &str) -> Value {
    ask(reader, dir, "list", json!({ "node": node }))
}

fn rows_of(list: &Value) -> Vec<Value> {
    list["sections"]
        .as_array()
        .unwrap()
        .iter()
        .flat_map(|section| section["items"].as_array().unwrap().clone())
        .collect()
}

fn titles(list: &Value) -> Vec<String> {
    rows_of(list)
        .iter()
        .map(|row| row["title"].as_str().unwrap().to_string())
        .collect()
}

fn songs(queue: &Value) -> Vec<String> {
    queue["tracks"]
        .as_array()
        .unwrap()
        .iter()
        .map(|entry| entry["track"]["title"].as_str().unwrap().to_string())
        .collect()
}

#[test]
fn walks_from_an_artist_to_a_song() {
    let dir = DataDir::new("walk", access());
    let reader = small_library();

    let artists = list(&reader, &dir, "artists");
    assert_eq!(titles(&artists), ["Band A", "Band B"]);
    // The rows carry the app's id for the server: the web view plays them too.
    assert_eq!(rows_of(&artists)[0]["node"], "artist|profile-1|ar-band-a");

    let albums = list(&reader, &dir, "artist|profile-1|ar-band-a");
    assert_eq!(titles(&albums), ["First Album"]);

    let album = list(&reader, &dir, rows_of(&albums)[0]["node"].as_str().unwrap());
    assert_eq!(titles(&album)[2..], ["First Song", "Second Song"]);

    let tapped = rows_of(&album)[3]["node"].clone();
    let queue = ask(&reader, &dir, "play", json!({ "node": tapped }));
    assert_eq!(songs(&queue), ["First Song", "Second Song"]);
    assert_eq!(queue["index"], 1);
}

#[test]
fn a_song_carries_both_addresses_with_their_quality() {
    let dir = DataDir::new("streams", access());
    std::fs::write(
        dir.0.join(access::DOWNLOADS_FILE),
        json!({ "home.example": { "t2": "/music/t2.opus" } }).to_string(),
    )
    .unwrap();

    let queue = ask(
        &small_library(),
        &dir,
        "play",
        json!({ "node": rows::node("playall", &["album|profile-1|al-first-album"]) }),
    );

    let first = &queue["tracks"][0];
    let login = "u=user&t=tok&s=salt&v=1.16.1&c=psysonic-android&f=json";
    assert_eq!(
        first["url"],
        format!("http://lan.example/rest/stream.view?id=t1&{login}")
    );
    assert_eq!(
        first["alt"],
        format!("https://home.example/rest/stream.view?id=t1&maxBitRate=192&format=opus&{login}")
    );
    assert_eq!(first["track"]["serverId"], "profile-1");
    assert_eq!(queue["tracks"][1]["url"], "psysonic-local:///music/t2.opus");
}

#[test]
fn a_long_catalogue_opens_by_letter_and_page() {
    let names: Vec<(String, String)> = (0..450)
        .map(|n| {
            (
                format!("t{n}"),
                if n < 430 {
                    format!("B{n:03}")
                } else {
                    format!("Z{n:03}")
                },
            )
        })
        .collect();
    let songs: Vec<Song> = names
        .iter()
        .map(|(id, name)| Song {
            id,
            title: "Song",
            artist: name,
            album: name,
            genre: "Rock",
            no: 1,
        })
        .collect();
    let dir = DataDir::new("letters", access());
    let reader = library(&songs);

    for kind in ["artists", "albums"] {
        let letters = list(&reader, &dir, kind);
        assert_eq!(titles(&letters), ["B", "Z"], "{kind}");
        let mut seen = 0;
        let mut node = format!("{kind}|B");
        loop {
            let mut names = titles(&list(&reader, &dir, &node));
            let more = names.last().is_some_and(|name| name == "Load more");
            if more {
                names.pop();
            }
            for name in names {
                assert_eq!(name, format!("B{seen:03}"), "{kind}");
                seen += 1;
            }
            if !more {
                break;
            }
            node = format!("{kind}|B|{seen}");
        }
        assert_eq!(seen, 430, "{kind}");
        assert_eq!(
            titles(&list(&reader, &dir, &format!("{kind}|Z"))).len(),
            20,
            "{kind}"
        );
    }
}

/// The letters come from a query of their own: it must agree with the lists behind them.
#[test]
fn every_letter_shown_has_artists_and_none_is_missing() {
    let names: Vec<String> = ('A'..='X')
        .flat_map(|letter| (0..10).map(move |n| format!("{letter}{n}")))
        .chain(["2 Bands".into(), "The Yard".into(), "Ägypt".into()])
        .collect();
    let songs: Vec<Song> = names
        .iter()
        .map(|name| Song {
            id: name,
            title: "Song",
            artist: name,
            album: name,
            genre: "Rock",
            no: 1,
        })
        .collect();
    let reader = library(&songs);
    let whole = json!([{ "serverId": "home.example", "libraryId": null }]);
    let one = json!([{ "serverId": "home.example", "libraryId": "lib1" }]);
    for (name, scopes) in [("whole", whole), ("one", one)] {
        let mut access = access();
        access["scopes"] = scopes;
        let dir = DataDir::new(&format!("initials-{name}"), access);
        let letters = rows_of(&list(&reader, &dir, "artists"));
        let mut listed = 0;
        for letter in &letters {
            let artists = titles(&list(&reader, &dir, letter["node"].as_str().unwrap()));
            assert!(!artists.is_empty(), "{name}: {letter}");
            listed += artists.len();
        }
        assert_eq!(listed, names.len(), "{name}");
        assert_eq!(letters.len(), 24 + 3, "{name}");
    }
}

#[test]
fn genres_lead_to_their_albums() {
    let dir = DataDir::new("genres", access());
    let reader = small_library();

    let mut genres = titles(&list(&reader, &dir, "genres"));
    genres.sort();
    assert_eq!(genres, ["Pop", "Rock"]);
    assert_eq!(titles(&list(&reader, &dir, "genre|Rock")), ["First Album"]);
}

#[test]
fn start_offers_the_queue_and_the_shelves() {
    let dir = DataDir::new("home", access());
    let resume = json!({ "title": "First Song", "artist": "Band A", "genre": "Rock" });

    let home = ask(
        &small_library(),
        &dir,
        "list",
        json!({ "node": "home", "resume": resume }),
    );

    assert_eq!(rows_of(&home)[0]["title"], "First Song");
    let shelves: Vec<_> = home["sections"]
        .as_array()
        .unwrap()
        .iter()
        .filter(|section| section["grid"] == true)
        .collect();
    assert!(!shelves.is_empty());
    assert!(rows_of(&home)
        .iter()
        .any(|row| row["node"] == "feed|random"));
}

#[test]
fn playlists_and_stations_come_from_the_server() {
    let dir = DataDir::new("server", access());
    let reader = small_library();
    let reply = |body: Value| {
        let body = json!({ "subsonic-response": body }).to_string();
        json!([{ "server": "home.example", "body": body }])
    };

    let requests = ask(&reader, &dir, "requests", json!({ "node": "playlists" }));
    assert_eq!(requests[0]["urls"].as_array().unwrap().len(), 2);
    let replies = reply(json!({ "status": "ok", "playlists": { "playlist": [
        { "id": "p1", "name": "Road Trip", "songCount": 2 },
        { "id": "p2", "name": "__psyorbit_x", "songCount": 1 },
    ] } }));
    let playlists = ask(
        &reader,
        &dir,
        "list",
        json!({ "node": "playlists", "replies": replies }),
    );
    assert_eq!(titles(&playlists), ["Road Trip"]);

    // A song of the playlist asks for the playlist again, then plays it from there.
    let node = rows::node("track", &["playlist|profile-1|p1", "0", "b"]);
    let requests = ask(&reader, &dir, "requests", json!({ "node": node }));
    assert!(requests[0]["urls"][0]
        .as_str()
        .unwrap()
        .contains("getPlaylist.view?id=p1&"));
    let replies = reply(json!({ "status": "ok", "playlist": { "entry": [
        { "id": "a", "title": "One" }, { "id": "b", "title": "Two" },
    ] } }));
    let queue = ask(
        &reader,
        &dir,
        "play",
        json!({ "node": node, "replies": replies }),
    );
    assert_eq!(songs(&queue), ["One", "Two"]);
    assert_eq!(queue["index"], 1);

    let replies = reply(
        json!({ "status": "ok", "internetRadioStations": { "internetRadioStation": [
        { "id": "r1", "name": "Radio A", "streamUrl": "http://radio.example/a", "coverArt": "ra-r1" },
    ] } }),
    );
    let played = ask(
        &reader,
        &dir,
        "play",
        json!({ "node": "radio|4|r1", "replies": replies }),
    );
    assert_eq!(played["station"]["url"], "http://radio.example/a");
    let logo = &played["station"]["coverFetch"]["urls"][0];
    assert!(logo.as_str().unwrap().contains("id=ra-r1&"));

    let refused = json!({ "node": "playlists", "replies": reply(json!({ "status": "failed" })) });
    assert!(answer(&reader, &dir.0, "list", &refused).is_err());
}

#[test]
fn a_spoken_request_finds_song_album_and_artist() {
    let dir = DataDir::new("spoken", access());
    let reader = small_library();
    let say = |query: &str| ask(&reader, &dir, "search", json!({ "query": query }));

    let song = say("Second Song on Psysonic");
    assert_eq!((songs(&song).len(), &song["index"]), (2, &json!(1)));
    assert_eq!(
        songs(&say("Band A First Album")),
        ["First Song", "Second Song"]
    );
    let mut artist = songs(&say("band a"));
    artist.sort();
    assert_eq!(artist, ["First Song", "Second Song"]);
    assert!(say("nothing like that").is_null());
}

#[test]
fn an_unreadable_access_file_is_not_quoted() {
    let dir = DataDir::new(
        "broken",
        json!({ "servers": [{ "token": "secret-token" }] }),
    );
    let error = answer(&small_library(), &dir.0, "list", &json!({ "node": "tabs" })).unwrap_err();
    assert!(!error.message().contains("secret"));
}

/// Asks through a kept reader; says how often the library was opened.
fn opens(kept: &KeptReader, dir: &DataDir, opened: &std::cell::Cell<u32>, args: Value) -> u32 {
    let open = || {
        opened.set(opened.get() + 1);
        Ok(small_library())
    };
    let _ = kept.answer((1, 1), open, &dir.0, "list", &args);
    opened.get()
}

#[test]
fn a_silent_server_leaves_the_open_library_and_what_was_read_of_it() {
    let dir = DataDir::new("kept", access());
    let kept = KeptReader::new();
    let opened = std::cell::Cell::new(0);
    assert_eq!(opens(&kept, &dir, &opened, json!({ "node": "artists" })), 1);
    for node in ["playlists", "radio", "playlist|home.example|p1"] {
        let args = json!({ "node": node, "replies": [] });
        assert_eq!(opens(&kept, &dir, &opened, args), 1, "{node}");
    }
    assert_eq!(opens(&kept, &dir, &opened, json!({ "node": "artists" })), 1);
}

#[test]
fn a_library_that_fails_is_opened_anew() {
    let dir = DataDir::new("kept-broken", access());
    let path = dir.0.join("library.sqlite");
    drop(LibraryStore::open_staged_path(&path).unwrap());
    let kept = KeptReader::new();
    let broken = kept.answer(
        (1, 1),
        || {
            let reader = Reader::new(LibraryStore::open_read_only(&path)?);
            let other = rusqlite::Connection::open(&path).unwrap();
            other.execute_batch("DROP TABLE track").unwrap();
            Ok(reader)
        },
        &dir.0,
        "list",
        &json!({ "node": "albums" }),
    );
    assert!(matches!(broken, Err(Failure::Library(_))), "{broken:?}");

    let opened = std::cell::Cell::new(0);
    assert_eq!(opens(&kept, &dir, &opened, json!({ "node": "albums" })), 1);
}

#[test]
fn another_file_in_the_same_place_is_opened_anew() {
    let dir = DataDir::new("kept-restored", access());
    let kept = KeptReader::new();
    let tabs = json!({ "node": "tabs" });
    let opened = std::cell::Cell::new(0);
    opens(&kept, &dir, &opened, tabs.clone());
    let open = || {
        opened.set(opened.get() + 1);
        Ok(small_library())
    };
    kept.answer((1, 2), open, &dir.0, "list", &tabs).unwrap();
    assert_eq!(opened.get(), 2);
}
