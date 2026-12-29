/**
 * The Start tab's album shelves. They come from the server or the local index, one request
 * each; the tab is rebuilt with every song. A shelf is therefore kept for some minutes, the tab
 * waits only a moment for one that is missing, and a shelf that comes later is reported.
 */
import type { SubsonicAlbum } from '@/lib/api/subsonicTypes';
import { noteCarListFailed, reportCarListChanged, withinTime } from './carListAnswers';

const SHELF_WAIT_MS = 3000;
const SHELF_KEEP_MS = 5 * 60_000;

interface Shelf { albums: SubsonicAlbum[]; loadedAt: number }
const shelves = new Map<string, Shelf>();
const loadingShelves = new Map<string, Promise<SubsonicAlbum[]>>();

function loadShelf(key: string, load: () => Promise<SubsonicAlbum[]>): Promise<SubsonicAlbum[]> {
  const running = loadingShelves.get(key);
  if (running) return running;
  const loading = load()
    .then(albums => {
      shelves.set(key, { albums, loadedAt: Date.now() });
      return albums;
    })
    .finally(() => loadingShelves.delete(key));
  loadingShelves.set(key, loading);
  return loading;
}

/**
 * The shelf behind `key`: kept, freshly loaded, or an older one when loading fails or takes too
 * long. `node` is the list to report once a shelf that missed it is there.
 */
export async function carShelf(key: string, node: string, load: () => Promise<SubsonicAlbum[]>): Promise<SubsonicAlbum[]> {
  const kept = shelves.get(key);
  if (kept && Date.now() - kept.loadedAt < SHELF_KEEP_MS) return kept.albums;
  const loading = loadShelf(key, load);
  const albums = await withinTime(loading, SHELF_WAIT_MS).catch(() => undefined);
  if (albums) return albums;
  if (albums === null) {
    void loading.then(late => { if (late.length > 0) reportCarListChanged(node); }, () => {});
  } else {
    noteCarListFailed(node);
  }
  return kept?.albums ?? [];
}

export function _resetCarShelvesForTest(): void {
  shelves.clear();
  loadingShelves.clear();
}
