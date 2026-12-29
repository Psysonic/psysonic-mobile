//! The album list by letter, for the car: it shows a few hundred rows and has no scroll bar to
//! pull, so a long list starts with its letters.

use crate::dto::{
    LibraryScopeBrowseEntity, LibraryScopeBrowseRequest, LibraryScopeBrowseResponse,
    LibraryScopePair, LibrarySortClause, SortDir,
};
use crate::store::LibraryStore;

use super::{album_name_cursor, browse};

/// Names before `a` in the list: digits, signs, no name.
pub const DIGITS: &str = "#";
/// Names after `z`: other alphabets.
pub const OTHER: &str = "OTHER";

/// Where a name stands in the album list, which is sorted by it without regard to case.
pub fn album_letter(name: &str) -> String {
    match name.bytes().next().map(|byte| byte.to_ascii_lowercase()) {
        Some(letter @ b'a'..=b'z') => (letter.to_ascii_uppercase() as char).to_string(),
        Some(byte) if byte > b'z' => OTHER.to_string(),
        _ => DIGITS.to_string(),
    }
}

/// The first album from `letter` on: a cursor for its place in the list.
pub fn album_letter_cursor(scopes: &[LibraryScopePair], letter: &str) -> Option<String> {
    let from = match letter {
        DIGITS => return None,
        OTHER => "{".to_string(),
        letter => letter.to_ascii_lowercase(),
    };
    Some(album_name_cursor(scopes, &from))
}

/// One page of the album list A to Z.
pub fn album_page(
    store: &LibraryStore,
    scopes: &[LibraryScopePair],
    cursor: Option<String>,
    limit: usize,
) -> Result<LibraryScopeBrowseResponse, String> {
    let sort = ["name", "artist"].map(|field| LibrarySortClause {
        field: field.to_string(),
        dir: SortDir::Asc,
    });
    browse(
        store,
        &LibraryScopeBrowseRequest {
            entity: LibraryScopeBrowseEntity::Album,
            scopes: scopes.to_vec(),
            sort: sort.to_vec(),
            limit: limit as u32,
            cursor,
        },
    )
}

/// The letters that have an album, in the order of the list.
pub fn album_letters(
    store: &LibraryStore,
    scopes: &[LibraryScopePair],
) -> Result<Vec<String>, String> {
    let mut found: Vec<String> = Vec::new();
    let mut next = Some(DIGITS.to_string());
    while let Some(letter) = next {
        let page = album_page(store, scopes, album_letter_cursor(scopes, &letter), 1)?;
        // Letters without an album are passed over: the answer names the next one.
        let Some(at) = page.albums.first().map(|album| album_letter(&album.name)) else {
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
}
