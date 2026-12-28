//! The car's lists out of the library: the same rows in the same order as the web view's
//! (`mobileShell/car/carplayContent.ts`), long ones by letter and page.

use psysonic_library::advanced_search::run_advanced_search;
use psysonic_library::browse_support::genre_album_counts_for_server;
use psysonic_library::dto::{
    LibraryAlbumDto, LibraryArtistDto, LibraryGenreAlbumsRequest, LibraryMainstageAlbumFeed,
    LibraryMainstageAlbumsRequest, LibraryMostPlayedRequest, LibraryScopeArtistDetailRequest,
    LibraryScopeBrowseEntity, LibraryScopeBrowseRequest, LibraryScopeBrowseResponse,
    LibrarySortClause, LibraryStatisticsScope, SortDir,
};
use psysonic_library::scope_browse::{self, album_name_cursor};
use psysonic_library::{
    genre_album_browse, mainstage_browse, most_played, scope_merge, starred_browse,
};
use serde_json::{json, Value};

use super::access::CarAccess;
use super::rows::{
    album_row, artist_row, more_row, node, row, section, sections, AlbumTile, Covers, PAGE,
};
use super::tracks;
use super::Reader;

/// Albums per cover row on the Start tab, and behind its "show all" tile.
const SHELF_ROW: usize = 8;
const SHELF_LIST: usize = 100;

const OTHER: &str = "OTHER";
const DIGITS: &str = "#";

pub struct Lists<'a> {
    pub reader: &'a Reader,
    pub access: &'a CarAccess,
    pub covers: Covers,
}

fn offset_of(parts: &[String], at: usize) -> usize {
    parts
        .get(at)
        .and_then(|part| part.parse().ok())
        .unwrap_or(0)
}

fn sort_by(fields: &[&str]) -> Vec<LibrarySortClause> {
    fields
        .iter()
        .map(|field| LibrarySortClause {
            field: (*field).to_string(),
            dir: SortDir::Asc,
        })
        .collect()
}

/// Where a name stands in the album list, which is sorted by it without regard to case.
fn album_letter(name: &str) -> String {
    match name.bytes().next().map(|byte| byte.to_ascii_lowercase()) {
        Some(letter @ b'a'..=b'z') => (letter.to_ascii_uppercase() as char).to_string(),
        Some(byte) if byte > b'z' => OTHER.to_string(),
        _ => DIGITS.to_string(),
    }
}

fn letter_title(letter: &str) -> &str {
    if letter == OTHER {
        "…"
    } else {
        letter
    }
}

impl Lists<'_> {
    /// The list behind `node`; `None` for one the library has no part in.
    pub fn list(
        &self,
        kind: &str,
        parts: &[String],
        args: &Value,
    ) -> Result<Option<Value>, String> {
        let part = |at: usize| parts.get(at).map_or("", String::as_str);
        Ok(Some(match kind {
            "tabs" => self.tabs(),
            "home" => self.home(&args["resume"]),
            "library" => self.library(),
            "mix" => self.mix(&args["resume"]),
            "feed" => sections(vec![section(
                self.albums(&self.shelf(part(0), SHELF_LIST)?),
            )]),
            "artists" => self.artists(parts)?,
            "artist" => self.artist(part(0), part(1), offset_of(parts, 2))?,
            "albums" => self.all_albums(parts)?,
            "genres" => self.genres(offset_of(parts, 0))?,
            "genre" => self.genre(part(0), offset_of(parts, 1))?,
            "album" => tracks::list(
                self.access,
                &node("album", &[part(0), part(1)]),
                &tracks::of_album(self.reader, self.access, part(0), part(1))?,
                offset_of(parts, 2),
            ),
            "favorites" => tracks::list(
                self.access,
                "favorites",
                &tracks::favorites(self.reader, self.access)?,
                offset_of(parts, 0),
            ),
            _ => return Ok(None),
        }))
    }

    fn albums(&self, albums: &[AlbumTile]) -> Vec<Value> {
        albums
            .iter()
            .map(|album| album_row(self.access, &self.covers, album))
            .collect()
    }

    fn tabs(&self) -> Value {
        let mix = if self.access.lucky {
            "luckyTab"
        } else {
            "mixTab"
        };
        sections(vec![section(
            [
                ("home", "home"),
                ("library", "library"),
                ("playlists", "playlists"),
                ("mix", mix),
            ]
            .iter()
            .map(|(kind, text)| row((*kind).to_string(), self.access.text(text), "", true))
            .collect(),
        )])
    }

    fn library(&self) -> Value {
        sections(vec![section(
            [
                ("artists", "artists"),
                ("albums", "albums"),
                ("feed|newest", "newest"),
                ("genres", "genres"),
                ("radio", "radio"),
            ]
            .iter()
            .map(|(kind, text)| row((*kind).to_string(), self.access.text(text), "", true))
            .collect(),
        )])
    }

    fn random_mix_row(&self, title: &str, resume: &Value) -> Value {
        let subtitle = match resume["genre"].as_str().map(str::trim) {
            Some(genre) if !genre.is_empty() => {
                format!("{} ({genre})", self.access.text("mixHint"))
            }
            _ => self.access.text("mixHintNoGenre").to_string(),
        };
        row("random".into(), self.access.text(title), &subtitle, false)
    }

    fn mix(&self, resume: &Value) -> Value {
        let item = if self.access.lucky {
            row(
                "luckymix".into(),
                self.access.text("luckyStart"),
                self.access.text("luckyStartHint"),
                false,
            )
        } else {
            self.random_mix_row("mixStart", resume)
        };
        sections(vec![section(vec![item])])
    }

    fn home(&self, resume: &Value) -> Value {
        let text = |name: &str| self.access.text(name);
        let mut out = Vec::new();
        if let Some(title) = resume["title"].as_str().filter(|title| !title.is_empty()) {
            let artist = resume["artist"].as_str().unwrap_or("");
            let subtitle = [artist, text("resumeHint")]
                .into_iter()
                .filter(|part| !part.is_empty())
                .collect::<Vec<_>>()
                .join(" · ");
            let mut item = row("resume".into(), title, &subtitle, false);
            item["image"] = json!(resume["cover"].as_str().unwrap_or(""));
            out.push(json!({ "header": text("resume"), "grid": false, "items": [item] }));
        }
        out.push(
            json!({ "header": text("quickPlay"), "grid": false, "items": [
            self.random_mix_row("mixTab", resume),
            row("favplay".into(), text("favorites"), text("favoritesHint"), false),
            row("downloads".into(), text("downloads"), text("downloadsHint"), true),
        ] }),
        );
        for (feed, title) in [
            ("recentlyPlayed", "recentlyPlayed"),
            ("frequent", "mostPlayed"),
            ("newest", "newest"),
            ("random", "randomAlbums"),
            ("starred", "starredAlbums"),
        ] {
            // One shelf that cannot be read leaves the others.
            let albums = self.shelf(feed, SHELF_ROW).unwrap_or_default();
            if albums.is_empty() {
                continue;
            }
            let mut items = self.albums(&albums);
            items.push(row(node("feed", &[feed]), text("showAll"), "", true));
            out.push(json!({ "header": text(title), "grid": true, "items": items }));
        }
        sections(out)
    }

    /// The albums of one Start shelf, kept for some minutes: the tab is asked for again with
    /// every song, and a random shelf must open to the albums it showed.
    fn shelf(&self, feed: &str, size: usize) -> Result<Vec<AlbumTile>, String> {
        let scopes = serde_json::to_string(&self.access.scopes()).unwrap_or_default();
        let mut albums = self.reader.kept_shelf(&format!("{feed} {scopes}"), || {
            self.load_shelf(feed, SHELF_LIST)
        })?;
        albums.truncate(size);
        Ok(albums)
    }

    fn load_shelf(&self, feed: &str, size: usize) -> Result<Vec<AlbumTile>, String> {
        let store = &self.reader.store;
        let scopes = self.access.scopes();
        let chronological = |feed| {
            let request = LibraryMainstageAlbumsRequest {
                scopes: scopes.clone(),
                feed,
                limit: Some(size as u32),
                offset: Some(0),
                genres: Vec::new(),
                include_genre_counts: false,
            };
            mainstage_browse::list_mainstage_albums(store, &request)
                .map(|page| page.albums.into_iter().map(AlbumTile::from).collect())
        };
        match feed {
            "newest" => chronological(LibraryMainstageAlbumFeed::NewReleases),
            "recentlyPlayed" => chronological(LibraryMainstageAlbumFeed::RecentlyPlayed),
            "frequent" => {
                let request = LibraryMostPlayedRequest {
                    scopes: self
                        .access
                        .scope_servers()
                        .into_iter()
                        .map(|key| LibraryStatisticsScope {
                            library_ids: self.access.libraries_of(&key),
                            server_id: key,
                        })
                        .collect(),
                    limit: Some(size as u32),
                    offset: None,
                };
                Ok(most_played::query_most_played(store, &request)?
                    .albums
                    .into_iter()
                    .map(|album| AlbumTile {
                        server: album.server_id,
                        id: album.id,
                        name: album.name,
                        artist: album.artist,
                        cover_art: album.cover_art_id,
                    })
                    .collect())
            }
            "random" => {
                let mut albums: Vec<AlbumTile> = Vec::new();
                for song in tracks::random(self.reader, self.access, size * 3, None)? {
                    let id = song.album_id.unwrap_or_default();
                    let known =
                        |album: &AlbumTile| album.id == id && album.server == song.server_id;
                    if id.is_empty() || albums.len() >= size || albums.iter().any(known) {
                        continue;
                    }
                    albums.push(AlbumTile {
                        id,
                        server: song.server_id,
                        name: song.album,
                        artist: song.album_artist.or(song.artist).unwrap_or_default(),
                        cover_art: song.cover_art_id,
                    });
                }
                Ok(albums)
            }
            "starred" => {
                let mut albums = Vec::new();
                for key in self.access.scope_servers() {
                    let starred = starred_browse::list_starred(store, &key)?;
                    albums.extend(starred.albums.into_iter().map(AlbumTile::from));
                }
                Ok(albums)
            }
            _ => Ok(Vec::new()),
        }
    }

    // ── Artists: by letter as soon as they do not fit on one page.

    fn artist_page(
        &self,
        letter: Option<&str>,
        offset: usize,
        limit: usize,
    ) -> Result<Vec<LibraryArtistDto>, String> {
        let request = json!({
            "serverId": self.access.anchor,
            "libraryScopes": self.access.scopes(),
            "entityTypes": ["artist"],
            "artistCreditMode": "album",
            "artistLetterBucket": letter,
            "sort": [{ "field": "name", "dir": "asc" }],
            "limit": limit, "offset": offset, "skipTotals": true,
        });
        let request = serde_json::from_value(request).map_err(|e| e.to_string())?;
        Ok(run_advanced_search(&self.reader.store, &request)?.artists)
    }

    fn artists(&self, parts: &[String]) -> Result<Value, String> {
        let letter = parts.first().map(String::as_str);
        let offset = offset_of(parts, 1);
        let mut artists = self.artist_page(letter, offset, PAGE + 1)?;
        let more = artists.len() > PAGE;
        if more && letter.is_none() {
            return Ok(sections(vec![section(self.artist_letters()?)]));
        }
        artists.truncate(PAGE);
        let mut items: Vec<Value> = artists
            .iter()
            .map(|artist| artist_row(self.access, &self.covers, artist))
            .collect();
        if let (true, Some(letter)) = (more, letter) {
            items.push(more_row(self.access, "artists", &[letter], offset + PAGE));
        }
        Ok(sections(vec![section(items)]))
    }

    fn artist_letters(&self) -> Result<Vec<Value>, String> {
        let letters = self.reader.kept_letters(
            &format!("artists {}", json!(self.access.scopes())),
            || {
                let mut found = Vec::new();
                let all = std::iter::once(DIGITS.to_string())
                    .chain(('A'..='Z').map(String::from))
                    .chain(std::iter::once(OTHER.to_string()));
                for letter in all {
                    if !self.artist_page(Some(&letter), 0, 1)?.is_empty() {
                        found.push(letter);
                    }
                }
                Ok(found)
            },
        )?;
        Ok(letter_rows("artists", &letters))
    }

    fn artist(&self, server: &str, id: &str, offset: usize) -> Result<Value, String> {
        let key = self
            .access
            .server(server)
            .map_or(server, |s| s.key.as_str());
        let detail = scope_merge::artist_detail(
            &self.reader.store,
            &LibraryScopeArtistDetailRequest {
                scopes: self.access.scopes(),
                artist_id: id.to_string(),
                server_id: key.to_string(),
                include_tracks: false,
                top_tracks_limit: None,
            },
        )?;
        let albums: Vec<AlbumTile> = detail
            .albums
            .into_iter()
            .chain(detail.appears_on_albums)
            .map(AlbumTile::from)
            .collect();
        let page: Vec<AlbumTile> = albums.iter().skip(offset).take(PAGE).cloned().collect();
        let mut items = self.albums(&page);
        if albums.len() > offset + PAGE {
            items.push(more_row(
                self.access,
                "artist",
                &[server, id],
                offset + PAGE,
            ));
        }
        Ok(sections(vec![section(items)]))
    }

    // ── Albums A–Z.

    fn album_page(
        &self,
        cursor: Option<String>,
        limit: usize,
    ) -> Result<LibraryScopeBrowseResponse, String> {
        scope_browse::browse(
            &self.reader.store,
            &LibraryScopeBrowseRequest {
                entity: LibraryScopeBrowseEntity::Album,
                scopes: self.access.scopes(),
                sort: sort_by(&["name", "artist"]),
                limit: limit as u32,
                cursor,
            },
        )
    }

    /// The first album from `letter` on: a cursor for its place in the list.
    fn album_cursor(&self, letter: &str) -> Option<String> {
        let from = match letter {
            DIGITS => return None,
            OTHER => "{".to_string(),
            letter => letter.to_ascii_lowercase(),
        };
        Some(album_name_cursor(&self.access.scopes(), &from))
    }

    fn all_albums(&self, parts: &[String]) -> Result<Value, String> {
        if let Some(letter) = parts.first() {
            return self.albums_from(letter, offset_of(parts, 1));
        }
        let Ok(first) = self.album_page(None, PAGE) else {
            // The app has not built the catalogue's own index yet: plain pages.
            return self.albums_from("", 0);
        };
        if first.has_more {
            return Ok(sections(vec![section(self.album_letters()?)]));
        }
        Ok(sections(vec![section(self.albums(&tiles(first.albums)))]))
    }

    fn album_letters(&self) -> Result<Vec<Value>, String> {
        let letters =
            self.reader
                .kept_letters(&format!("albums {}", json!(self.access.scopes())), || {
                    let mut found: Vec<String> = Vec::new();
                    let mut next = Some(DIGITS.to_string());
                    while let Some(letter) = next {
                        let page = self.album_page(self.album_cursor(&letter), 1)?;
                        // Letters without an album are passed over: the answer names the next one.
                        let Some(at) = page.albums.first().map(|album| album_letter(&album.name))
                        else {
                            break;
                        };
                        next = match at.as_str() {
                            DIGITS => Some("A".to_string()),
                            "Z" => Some(OTHER.to_string()),
                            OTHER => None,
                            letter => Some(((letter.as_bytes()[0] + 1) as char).to_string()),
                        };
                        found.push(at);
                    }
                    Ok(found)
                })?;
        Ok(letter_rows("albums", &letters))
    }

    fn albums_from(&self, letter: &str, offset: usize) -> Result<Value, String> {
        let (albums, more) = if letter.is_empty() {
            self.unindexed_albums(offset)?
        } else {
            let mut cursor = self.album_cursor(letter);
            for _ in 0..offset / PAGE {
                cursor = self.album_page(cursor, PAGE)?.next_cursor;
            }
            let page = self.album_page(cursor, PAGE)?;
            let of_letter = |album: &LibraryAlbumDto| album_letter(&album.name) == letter;
            let goes_on = page.next_cursor.is_some()
                && page.albums.last().is_some_and(of_letter)
                && self
                    .album_page(page.next_cursor, 1)?
                    .albums
                    .first()
                    .is_some_and(of_letter);
            (page.albums.into_iter().filter(of_letter).collect(), goes_on)
        };
        let mut items = self.albums(&tiles(albums));
        if more {
            items.push(more_row(self.access, "albums", &[letter], offset + PAGE));
        }
        Ok(sections(vec![section(items)]))
    }

    fn unindexed_albums(&self, offset: usize) -> Result<(Vec<LibraryAlbumDto>, bool), String> {
        let request = json!({
            "serverId": self.access.anchor,
            "libraryScopes": self.access.scopes(),
            "entityTypes": ["album"],
            "sort": sort_by(&["name", "artist"]),
            "limit": PAGE + 1, "offset": offset, "skipTotals": true,
        });
        let request = serde_json::from_value(request).map_err(|e| e.to_string())?;
        let mut albums = run_advanced_search(&self.reader.store, &request)?.albums;
        let more = albums.len() > PAGE;
        albums.truncate(PAGE);
        Ok((albums, more))
    }

    // ── Genres.

    fn genres(&self, offset: usize) -> Result<Value, String> {
        // Servers may spell a genre differently; one row, the first spelling, all albums.
        let mut genres: Vec<(String, u32)> = Vec::new();
        for key in self.access.scope_servers() {
            let libraries = self.access.libraries_of(&key);
            for genre in genre_album_counts_for_server(&self.reader.store, &key, &libraries)? {
                let name = genre.value.trim();
                if name.is_empty() {
                    continue;
                }
                match genres
                    .iter_mut()
                    .find(|(known, _)| known.to_lowercase() == name.to_lowercase())
                {
                    Some((_, albums)) => *albums += genre.album_count,
                    None => genres.push((name.to_string(), genre.album_count)),
                }
            }
        }
        genres.sort_by(|a, b| {
            b.1.cmp(&a.1)
                .then_with(|| a.0.to_lowercase().cmp(&b.0.to_lowercase()))
        });
        let mut items: Vec<Value> = genres
            .iter()
            .skip(offset)
            .take(PAGE)
            .map(|(name, albums)| row(node("genre", &[name]), name, &albums.to_string(), true))
            .collect();
        if genres.len() > offset + PAGE {
            items.push(more_row(self.access, "genres", &[], offset + PAGE));
        }
        Ok(sections(vec![section(items)]))
    }

    fn genre(&self, genre: &str, offset: usize) -> Result<Value, String> {
        let page = genre_album_browse::list_albums_by_genre(
            &self.reader.store,
            &LibraryGenreAlbumsRequest {
                server_id: self.access.anchor.clone(),
                genre: genre.to_string(),
                library_scope: None,
                library_scopes: Some(self.access.scopes()),
                sort: sort_by(&["name", "artist"]),
                limit: PAGE as u32,
                offset: offset as u32,
                include_total: false,
                count_only: false,
            },
        )?;
        let mut items = self.albums(&tiles(page.albums));
        if page.has_more {
            items.push(more_row(self.access, "genre", &[genre], offset + PAGE));
        }
        Ok(sections(vec![section(items)]))
    }
}

fn tiles(albums: Vec<LibraryAlbumDto>) -> Vec<AlbumTile> {
    albums.into_iter().map(AlbumTile::from).collect()
}

fn letter_rows(kind: &str, letters: &[String]) -> Vec<Value> {
    letters
        .iter()
        .map(|letter| row(node(kind, &[letter]), letter_title(letter), "", true))
        .collect()
}
