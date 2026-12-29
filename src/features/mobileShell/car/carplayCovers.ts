import { coverCacheEnsureBatch, coverCachePeekBatch } from '@/lib/api/coverCache';
import {
  albumCoverRef,
  coverServerScopeForServerId,
  coverStorageKeyFromRef,
  resolveAlbumCoverRefsFromLibrary,
  resolveArtistCoverRefsFromLibrary,
  type CoverArtRef,
} from '@/cover';

/** Row thumbnails in CarPlay are small; this tier is sharp on every car screen. */
const CARPLAY_COVER_TIER = 256;
/**
 * Rows that get covers: every row of the longest list (200). With only the first 60, an
 * album list showed no covers further down, however long it stayed open (car test 21.10.).
 */
const CARPLAY_COVER_ROWS = 200;
/**
 * Rows whose covers are looked up before the list is sent; the rest follow with the
 * downloads. Looking all 200 up first kept an Android phone past the car's 10 s, and the
 * list stayed empty (car test 21.10.).
 */
const CARPLAY_COVER_ROWS_FIRST = 60;
/** Missing covers download in chunks, so the first rows show theirs before the rest are in. */
const COVER_CHUNK = 24;
/** Covers remembered from follow-ups; the oldest go first. */
const REMEMBERED_COVERS_MAX = 2000;

/**
 * Cover files that reached a list only in its follow-up (downloaded, or rows past the first 60),
 * by the entity they show. The next answer with the same row carries them straight away: Android
 * Auto shows new covers only by asking for the list again, and rows past the first 60 never had
 * one there.
 */
const rememberedCovers = new Map<string, string>();

function coverKey(cover: CarPlayCoverSource): string {
  return [cover.kind, cover.serverId, cover.id, cover.coverArt ?? ''].join('|');
}

function rememberCover(cover: CarPlayCoverSource, image: string): void {
  const key = coverKey(cover);
  rememberedCovers.delete(key);
  rememberedCovers.set(key, image);
  if (rememberedCovers.size > REMEMBERED_COVERS_MAX) {
    const oldest = rememberedCovers.keys().next().value;
    if (oldest !== undefined) rememberedCovers.delete(oldest);
  }
}

export function _resetCarPlayCoversForTest(): void {
  rememberedCovers.clear();
}

/** The entity whose cover a row shows. */
export interface CarPlayCoverSource {
  kind: 'album' | 'artist' | 'playlist';
  id: string;
  coverArt?: string;
  serverId: string;
}

/** A cover that arrived after the list was sent. */
export interface CarPlayCoverUpdate {
  section: number;
  row: number;
  image: string;
}

interface CoverRow {
  section: number;
  row: number;
  ref: CoverArtRef;
}

interface CoverTarget {
  cover?: CarPlayCoverSource;
  image?: string;
}

/** Cover-cache paths carry a `|<version>` suffix for the web layer; native wants the file. */
function bareCoverPath(path: string): string {
  const sep = path.lastIndexOf('|');
  return sep >= 0 && /^\d+$/.test(path.slice(sep + 1)) ? path.slice(0, sep) : path;
}

async function refFor(cover: CarPlayCoverSource): Promise<CoverArtRef | null> {
  const scope = coverServerScopeForServerId(cover.serverId);
  // A playlist's (or radio station's) cover is the server's image, keyed by its cover id like the
  // playlist cards do (no library lookup: the index holds no playlist covers).
  if (cover.kind === 'playlist') {
    return cover.coverArt ? albumCoverRef(cover.coverArt, cover.coverArt, scope) : null;
  }
  const entity = [{ id: cover.id, coverArt: cover.coverArt }];
  const refs = cover.kind === 'album'
    ? await resolveAlbumCoverRefsFromLibrary(entity, scope)
    : await resolveArtistCoverRefsFromLibrary(entity, scope);
  return refs[0]?.fetchCoverArtId ? refs[0] : null;
}

async function peekImages(rows: CoverRow[]): Promise<Map<CoverRow, string>> {
  const found = new Map<CoverRow, string>();
  if (rows.length === 0) return found;
  const paths = await coverCachePeekBatch(rows.map(row => row.ref), CARPLAY_COVER_TIER).catch(() => ({}));
  for (const row of rows) {
    const path = (paths as Record<string, string>)[coverStorageKeyFromRef(row.ref, CARPLAY_COVER_TIER)];
    if (path) found.set(row, bareCoverPath(path));
  }
  return found;
}

/** An album whose cover a track shows on the car's now-playing screen. */
export interface CarAlbumCoverSource {
  albumId: string;
  coverArt?: string;
  serverId: string;
}

/** Albums of a resume queue whose covers are fetched, from the playing track on. */
const RESUME_COVER_ALBUMS = 40;

/**
 * Cover files on disk for the albums of a queue, by album id, downloading the missing ones
 * first: the car player shows them when it resumes this queue with the app closed, where it
 * cannot fetch anything itself (remote cover URLs carry the server login).
 */
export function carAlbumCoverPaths(albums: CarAlbumCoverSource[]): Promise<Map<string, string>> {
  return albumCoverPaths(albums, RESUME_COVER_ALBUMS, true);
}

/** Albums of the car's copy whose covers are looked up. */
const COPY_COVER_ALBUMS = 600;

/** The same without downloads: what is on disk for the songs in the car's copy. */
export function carAlbumCoversOnDisk(albums: CarAlbumCoverSource[]): Promise<Map<string, string>> {
  return albumCoverPaths(albums, COPY_COVER_ALBUMS, false);
}

async function albumCoverPaths(
  albums: CarAlbumCoverSource[],
  limit: number,
  download: boolean,
): Promise<Map<string, string>> {
  const seen = new Set<string>();
  const unique = albums.filter(album => {
    if (!album.albumId || seen.has(album.albumId)) return false;
    seen.add(album.albumId);
    return true;
  }).slice(0, limit);
  const rows = (await Promise.all(unique.map((album, index) =>
    refFor({ kind: 'album', id: album.albumId, coverArt: album.coverArt, serverId: album.serverId })
      .then(ref => (ref ? { section: 0, row: index, ref } : null))
      .catch(() => null))))
    .filter((row): row is CoverRow => row !== null);
  const found = await peekImages(rows);
  const missing = download ? rows.filter(row => !found.has(row)) : [];
  for (let start = 0; start < missing.length; start += COVER_CHUNK) {
    const chunk = missing.slice(start, start + COVER_CHUNK);
    await coverCacheEnsureBatch(chunk.map(row => row.ref), CARPLAY_COVER_TIER).catch(() => {});
    for (const [row, image] of await peekImages(chunk)) found.set(row, image);
  }
  const paths = new Map<string, string>();
  for (const [row, image] of found) paths.set(unique[row.row].albumId, image);
  return paths;
}

/**
 * Downloads the missing covers chunk by chunk, top rows first, reporting each chunk.
 * `downloaded` is false for rows further down whose covers were on disk already.
 */
export type CarPlayCoverRefresh = (
  onImages: (updates: CarPlayCoverUpdate[], downloaded: boolean) => void,
) => Promise<void>;

/**
 * Sets `image` on rows whose cover is already on disk (no network) or came in a
 * follow-up before, and returns a follow-up that downloads the missing ones and
 * reports them, or null when none are missing. Each cover is reported once: a
 * reported cover is on the row in every later answer.
 */
export async function attachCarPlayCovers(
  sections: ReadonlyArray<{ items: CoverTarget[] }>,
): Promise<CarPlayCoverRefresh | null> {
  const first: Array<{ section: number; row: number; cover: CarPlayCoverSource }> = [];
  const later: typeof first = [];
  sections.forEach((section, sectionIndex) => {
    section.items.slice(0, CARPLAY_COVER_ROWS).forEach((item, rowIndex) => {
      if (!item.cover) return;
      const remembered = item.image ? undefined : rememberedCovers.get(coverKey(item.cover));
      if (remembered) {
        item.image = remembered;
        return;
      }
      (rowIndex < CARPLAY_COVER_ROWS_FIRST ? first : later)
        .push({ section: sectionIndex, row: rowIndex, cover: item.cover });
    });
  });
  const report = (
    onImages: Parameters<CarPlayCoverRefresh>[0],
    found: Map<CoverRow, string>,
    downloaded: boolean,
  ) => {
    if (found.size === 0) return;
    for (const [row, image] of found) {
      const cover = sections[row.section].items[row.row].cover;
      if (cover) rememberCover(cover, image);
    }
    onImages([...found].map(([row, image]) => ({ section: row.section, row: row.row, image })), downloaded);
  };
  const resolve = async (targets: typeof first): Promise<CoverRow[]> =>
    (await Promise.all(targets.map(target => refFor(target.cover)
      .then(ref => (ref ? { section: target.section, row: target.row, ref } : null))
      .catch(() => null))))
      .filter((row): row is CoverRow => row !== null);

  const rows = await resolve(first);
  const onDisk = await peekImages(rows);
  for (const [row, image] of onDisk) sections[row.section].items[row.row].image = image;

  const missing = rows.filter(row => !onDisk.has(row));
  if (missing.length === 0 && later.length === 0) return null;
  return async onImages => {
    // Rows further down: covers already on disk go straight out, the rest join the downloads.
    if (later.length > 0) {
      const laterRows = await resolve(later);
      const laterOnDisk = await peekImages(laterRows);
      report(onImages, laterOnDisk, false);
      missing.push(...laterRows.filter(row => !laterOnDisk.has(row)));
    }
    for (let start = 0; start < missing.length; start += COVER_CHUNK) {
      const chunk = missing.slice(start, start + COVER_CHUNK);
      await coverCacheEnsureBatch(chunk.map(row => row.ref), CARPLAY_COVER_TIER).catch(() => {});
      report(onImages, await peekImages(chunk), true);
    }
  };
}
