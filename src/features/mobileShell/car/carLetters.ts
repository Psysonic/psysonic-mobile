/**
 * Artists and albums for the car. A car shows a few hundred rows and has nothing to scroll fast
 * with, so a list that does not fit on one page opens with its letters, as the Android car
 * library does for a closed app (`src-tauri/src/car_library/lists.rs`, same nodes).
 * CarPlay allows five screens on top of each other, which the way down to an album just fills:
 * library, artists, letter, artist, album.
 */
import { fetchAlbumBrowsePage, runLocalAlbumScopeBrowse } from '@/lib/library/albumBrowseLoad';
import { fetchBrowseLetters } from '@/lib/library/browseLetters';
import { fetchLocalArtistCatalogChunk } from '@/lib/library/browseTextSearch';
import { getLibraryBrowseScope } from '@/lib/library/libraryBrowseScope';
import type { SubsonicAlbum, SubsonicArtist } from '@/lib/api/subsonicTypes';

const ALBUM_ORDER = 'alphabeticalByName';
const DIGITS = '#';
const OTHER = 'OTHER';

/** What a list node shows: rows, `more` when the letter goes on, or the letters to choose from. */
export type LetterPage<T> = { rows: T[]; more: boolean } | { letters: string[] };

export const letterTitle = (letter: string) => (letter === OTHER ? '…' : letter);

/** The list is sorted by the lower-case name; `album_letter` in the library says the same. */
export function albumLetter(name: string): string {
  const first = name.slice(0, 1).replace(/[A-Z]/, c => c.toLowerCase());
  if (first >= 'a' && first <= 'z') return first.toUpperCase();
  return first > 'z' ? OTHER : DIGITS;
}

export async function artistPage(
  serverId: string, letter: string | undefined, offset: number, size: number,
): Promise<LetterPage<SubsonicArtist> | null> {
  const chunk = await fetchLocalArtistCatalogChunk(serverId, offset, size + 1, 'album', letter ?? null, {
    libraryScopes: getLibraryBrowseScope().pairs,
  });
  if (!chunk) return null;
  const more = chunk.artists.length > size;
  if (more && !letter) {
    const letters = await fetchBrowseLetters(serverId, 'artists');
    if (letters && letters.length > 0) return { letters: letters.map(entry => entry.letter) };
  }
  // Without letters there is nothing to reach the rest with: no "more" row without one.
  return { rows: chunk.artists.slice(0, size), more: more && !!letter };
}

export async function albumPage(
  serverId: string, indexEnabled: boolean, letter: string | undefined, offset: number, size: number,
): Promise<LetterPage<SubsonicAlbum>> {
  if (letter) return albumsOfLetter(serverId, letter, offset, size);
  const page = await fetchAlbumBrowsePage(serverId, indexEnabled, {
    sort: ALBUM_ORDER, genres: [], losslessOnly: false, starredOnly: false, compFilter: 'all',
  }, 0, size + 1);
  if (page.albums.length > size && indexEnabled) {
    const letters = await fetchBrowseLetters(serverId, 'albums');
    if (letters && letters.length > 0) return { letters: letters.map(entry => entry.letter) };
  }
  return { rows: page.albums.slice(0, size), more: false };
}

async function albumsOfLetter(
  serverId: string, letter: string, offset: number, size: number,
): Promise<LetterPage<SubsonicAlbum>> {
  const start = (await fetchBrowseLetters(serverId, 'albums'))?.find(entry => entry.letter === letter);
  if (!start) return { rows: [], more: false };
  let cursor: string | null | undefined = start.cursor;
  for (let skipped = 0; skipped < offset; skipped += size) {
    cursor = (await runLocalAlbumScopeBrowse(serverId, ALBUM_ORDER, size, cursor))?.nextCursor;
    if (!cursor) return { rows: [], more: false };
  }
  const page = await runLocalAlbumScopeBrowse(serverId, ALBUM_ORDER, size, cursor);
  if (!page) throw new Error('album list not available');
  const rows = page.albums.filter(album => albumLetter(album.name) === letter);
  if (rows.length < page.albums.length || !page.nextCursor) return { rows, more: false };
  const next = await runLocalAlbumScopeBrowse(serverId, ALBUM_ORDER, 1, page.nextCursor);
  return { rows, more: !!next?.albums[0] && albumLetter(next.albums[0].name) === letter };
}
