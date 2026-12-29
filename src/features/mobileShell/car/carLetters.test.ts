import { beforeEach, describe, expect, it, vi } from 'vitest';

const mocks = vi.hoisted(() => ({
  artists: [] as Array<{ id: string; name: string }>,
  albums: [] as Array<{ id: string; name: string }>,
  letters: null as Array<{ letter: string; cursor: string | null }> | null,
}));

vi.mock('@/lib/library/libraryBrowseScope', () => ({ getLibraryBrowseScope: () => ({ pairs: [] }) }));
vi.mock('@/lib/library/browseLetters', () => ({ fetchBrowseLetters: vi.fn(async () => mocks.letters) }));
vi.mock('@/lib/library/browseTextSearch', () => ({
  fetchLocalArtistCatalogChunk: vi.fn(async (_server: string, offset: number, size: number, _mode: string, letter: string | null) => ({
    artists: mocks.artists.filter(artist => !letter || artist.name.startsWith(letter)).slice(offset, offset + size),
    hasMore: false,
  })),
}));
// The cursor is the position in the list, as text.
vi.mock('@/lib/library/albumBrowseLoad', () => ({
  fetchAlbumBrowsePage: vi.fn(async (_s: string, _i: boolean, _q: unknown, offset: number, size: number) => ({
    albums: mocks.albums.slice(offset, offset + size), hasMore: false,
  })),
  runLocalAlbumScopeBrowse: vi.fn(async (_s: string, _sort: string, size: number, cursor?: string | null) => {
    const at = Number(cursor ?? 0);
    const albums = mocks.albums.slice(at, at + size);
    return { albums, hasMore: at + size < mocks.albums.length, nextCursor: at + size < mocks.albums.length ? String(at + size) : null };
  }),
}));

import { albumLetter, albumPage, artistPage } from './carLetters';

const named = (prefix: string, count: number) =>
  Array.from({ length: count }, (_, n) => ({ id: `${prefix}${n}`, name: `${prefix}${n}` }));

beforeEach(() => {
  mocks.artists = [];
  mocks.albums = [];
  mocks.letters = null;
});

describe('car lists by letter', () => {
  it('shows a list that fits on one page as it is', async () => {
    mocks.artists = named('A', 3);
    mocks.albums = named('B', 3);
    expect(await artistPage('s', undefined, 0, 3)).toMatchObject({ rows: mocks.artists, more: false });
    expect(await albumPage('s', true, undefined, 0, 3)).toMatchObject({ rows: mocks.albums, more: false });
  });

  it('opens a longer one with its letters', async () => {
    mocks.artists = named('A', 4);
    mocks.albums = named('B', 4);
    mocks.letters = [{ letter: 'A', cursor: null }, { letter: 'OTHER', cursor: 'x' }];
    expect(await artistPage('s', undefined, 0, 3)).toEqual({ letters: ['A', 'OTHER'] });
    expect(await albumPage('s', true, undefined, 0, 3)).toEqual({ letters: ['A', 'OTHER'] });
  });

  it('shows the first page where the index has no letters', async () => {
    mocks.artists = named('A', 4);
    expect(await artistPage('s', undefined, 0, 3)).toMatchObject({ rows: mocks.artists.slice(0, 3), more: false });
  });

  it('reaches every album of a letter page by page and none of the next one', async () => {
    mocks.albums = [...named('A', 2), ...named('B', 7), ...named('C', 2)];
    mocks.letters = [{ letter: 'A', cursor: null }, { letter: 'B', cursor: '2' }, { letter: 'C', cursor: '9' }];
    const seen: string[] = [];
    let offset = 0;
    for (;;) {
      const page = await albumPage('s', true, 'B', offset, 3);
      if ('letters' in page) throw new Error('letters inside a letter');
      seen.push(...page.rows.map(album => album.name));
      if (!page.more) break;
      offset += 3;
    }
    expect(seen).toEqual(named('B', 7).map(album => album.name));
  });

  it('does not offer more when a letter ends with its page', async () => {
    mocks.albums = [...named('B', 3), ...named('C', 2)];
    mocks.letters = [{ letter: 'B', cursor: null }, { letter: 'C', cursor: '3' }];
    expect(await albumPage('s', true, 'B', 0, 3)).toMatchObject({ more: false });
  });

  it('sorts names under the letters the library uses', () => {
    expect(['Abba', 'abba', 'Zoo', '99', '(x)', '', 'Über', '東京'].map(albumLetter))
      .toEqual(['A', 'A', 'Z', '#', '#', '#', 'OTHER', 'OTHER']);
  });
});
