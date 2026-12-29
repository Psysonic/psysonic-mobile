//! The rows the car shows. Node ids are the ones of `mobileShell/car/carplayContent.ts`
//! (`kind|part|part`, each part URI-encoded), so the web view can play every row of these
//! lists once the app is open. A list goes on behind a last row that names where.

use std::path::{Path, PathBuf};

use psysonic_core::cover_cache_layout::{self, CoverEntry};
use psysonic_library::dto::{LibraryAlbumDto, LibraryArtistDto};
use serde_json::{json, Value};

use super::access::CarAccess;

/// Rows per page: a car shows a few hundred at most, and every one carries a picture.
pub const PAGE: usize = 200;

/// `encodeURIComponent`, which the web view builds the ids with.
fn encode(part: &str) -> String {
    let mut out = String::with_capacity(part.len());
    for byte in part.bytes() {
        if byte.is_ascii_alphanumeric() || b"-_.!~*'()".contains(&byte) {
            out.push(byte as char);
        } else {
            out.push_str(&format!("%{byte:02X}"));
        }
    }
    out
}

pub fn node(kind: &str, parts: &[&str]) -> String {
    std::iter::once(kind.to_string())
        .chain(parts.iter().map(|part| encode(part)))
        .collect::<Vec<_>>()
        .join("|")
}

fn decode(part: &str) -> String {
    let bytes = part.as_bytes();
    let mut out = Vec::with_capacity(bytes.len());
    let mut at = 0;
    while at < bytes.len() {
        let hex = (bytes[at] == b'%')
            .then(|| part.get(at + 1..at + 3))
            .flatten()
            .and_then(|hex| u8::from_str_radix(hex, 16).ok());
        out.push(hex.unwrap_or(bytes[at]));
        at += if hex.is_some() { 3 } else { 1 };
    }
    String::from_utf8_lossy(&out).into_owned()
}

/// The kind and the parts of a node id.
pub fn parse(node: &str) -> (&str, Vec<String>) {
    let mut pieces = node.split('|');
    let kind = pieces.next().unwrap_or("");
    (kind, pieces.map(decode).collect())
}

/// Where covers are: the app's cache, then what the car fetched itself.
pub struct Covers {
    cache: PathBuf,
    fetched: PathBuf,
}

/// The tiers of the cover cache, best fit for a car row first.
const TIERS: [u32; 4] = [256, 512, 800, 128];

impl Covers {
    pub fn new(data_dir: &Path) -> Self {
        Self {
            cache: data_dir.join("cover-cache"),
            fetched: data_dir.join("cache").join("car-covers"),
        }
    }

    /// Sets `image`, or `fetch` (the file to make and where to get it) when it is not here yet.
    fn attach(&self, row: &mut Value, access: &CarAccess, server: &str, entry: &CoverEntry) {
        let dir = cover_cache_layout::cover_dir(
            &self.cache,
            server,
            entry.cache_kind,
            &entry.cache_entity_id,
        );
        let name = cover_cache_layout::sanitize_path_segment(&format!(
            "{server} {} {}",
            entry.cache_kind, entry.cache_entity_id
        ));
        let fetched = self.fetched.join(name);
        let found = TIERS
            .iter()
            .map(|tier| dir.join(format!("{tier}.webp")))
            .chain(std::iter::once(fetched.clone()))
            .find(|path| path.is_file());
        if let Some(path) = found {
            row["image"] = json!(path.to_string_lossy());
        } else if let Some(server) = access.server(server) {
            row["fetch"] = json!({
                "file": fetched.to_string_lossy(),
                "urls": server.urls("getCoverArt", &[("id", &entry.fetch_cover_art_id), ("size", "256")]),
            });
        }
    }

    pub fn album(
        &self,
        row: &mut Value,
        access: &CarAccess,
        server: &str,
        album_id: &str,
        cover_art: Option<&str>,
    ) {
        if let Some(entry) = cover_cache_layout::resolve_album_cover(album_id, cover_art, false) {
            self.attach(row, access, server, &entry);
        }
    }

    pub fn artist(&self, row: &mut Value, access: &CarAccess, server: &str, artist_id: &str) {
        if let Some(entry) = cover_cache_layout::resolve_artist_cover(artist_id, None) {
            self.attach(row, access, server, &entry);
        }
    }

    /// A playlist's or station's picture: kept under its own cover id.
    pub fn picture(&self, row: &mut Value, access: &CarAccess, server: &str, cover_art: &str) {
        self.album(row, access, server, cover_art, Some(cover_art));
    }
}

pub fn row(node: String, title: &str, subtitle: &str, browse: bool) -> Value {
    json!({ "node": node, "title": title, "subtitle": subtitle, "browse": browse, "image": "" })
}

/// The part of an album its row needs; kept for the Start tab's shelves.
#[derive(Clone)]
pub struct AlbumTile {
    pub server: String,
    pub id: String,
    pub name: String,
    pub artist: String,
    pub cover_art: Option<String>,
}

impl From<LibraryAlbumDto> for AlbumTile {
    fn from(album: LibraryAlbumDto) -> Self {
        Self {
            server: album.server_id,
            id: album.id,
            name: album.name,
            artist: album.artist.unwrap_or_default(),
            cover_art: album.cover_art_id,
        }
    }
}

pub fn album_row(access: &CarAccess, covers: &Covers, album: &AlbumTile) -> Value {
    let mut row = row(
        node("album", &[access.profile_id(&album.server), &album.id]),
        &album.name,
        &album.artist,
        true,
    );
    covers.album(
        &mut row,
        access,
        &album.server,
        &album.id,
        album.cover_art.as_deref(),
    );
    row
}

pub fn artist_row(access: &CarAccess, covers: &Covers, artist: &LibraryArtistDto) -> Value {
    let mut row = row(
        node(
            "artist",
            &[access.profile_id(&artist.server_id), &artist.id],
        ),
        &artist.name,
        "",
        true,
    );
    covers.artist(&mut row, access, &artist.server_id, &artist.id);
    row
}

pub fn section(items: Vec<Value>) -> Value {
    json!({ "header": "", "grid": false, "items": items })
}

pub fn sections(sections: Vec<Value>) -> Value {
    json!({ "sections": sections })
}

/// The row behind which a list goes on at `offset`.
pub fn more_row(access: &CarAccess, kind: &str, parts: &[&str], offset: usize) -> Value {
    let offset = offset.to_string();
    let parts: Vec<&str> = parts.iter().copied().chain([offset.as_str()]).collect();
    row(node(kind, &parts), access.text("more"), "", true)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn node_ids_are_the_web_views() {
        // encodeURIComponent('playlist|1 ä') === 'playlist%7C1%20%C3%A4'
        let id = node("track", &["playlist|1 ä", "3"]);
        assert_eq!(id, "track|playlist%7C1%20%C3%A4|3");
        assert_eq!(
            parse(&id),
            ("track", vec!["playlist|1 ä".into(), "3".into()])
        );
        assert_eq!(parse("genre|100%"), ("genre", vec!["100%".into()]));
    }
}
