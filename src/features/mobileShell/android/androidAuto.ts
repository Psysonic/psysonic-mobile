/**
 * ⚠️ Android territory. The web view's half of Android Auto (`src-tauri/android/
 * PsysonicAutoService.kt`): the car asks for a list by node, gets the same lists CarPlay
 * shows (`mobileShell/car/carplayContent`), plays a row by node, and voice requests
 * ("Play … on Psysonic") go through the same matching as Siri (`mobileShell/car/siriPlay`).
 * The player's shuffle, repeat, favourite and infinite queue buttons work as in CarPlay.
 */
import { carPlayCommand, carPlayList, carPlayListFailed, carPlayPlay, carPlayState, carRetryNode, watchCarSongTabs } from '@/features/mobileShell/car/carplayContent';
import type { CarPlayList } from '@/features/mobileShell/car/carListTypes';
import { usePlayerStore } from '@/features/playback';
import { useAuthStore } from '@/store/authStore';
import { playSiriRequest, type SiriPlayRequest } from '@/features/mobileShell/car/siriPlay';
import i18n from '@/lib/i18n';
import { frontendDebugLog } from '@/lib/api/debugLog';
import { IS_ANDROID } from '@/lib/util/platform';

interface AndroidAutoHost {
  carListResult(id: number, json: string): void;
  /** Older app builds lack it. */
  setCarState?(json: string): void;
  /** Tells the car to ask for its lists again (it kept the "open the app" list). */
  carListsReady?(): void;
  /** Tells the car these lists changed (JSON array of nodes). Older app builds lack it. */
  carListsChanged?(nodesJson: string): void;
}

declare global {
  interface Window {
    __psyAutoList?: (id: number, node: string) => void;
    __psyAutoPlay?: (node: string) => void;
    __psyAutoSearch?: (request: AutoSearchRequest) => void;
    __psyAutoCommand?: (action: string) => void;
  }
}

/**
 * A voice request from the car (`onPlayFromSearch`): the spoken text and what the assistant
 * made of it. `focus` is `MediaStore.EXTRA_MEDIA_FOCUS`, empty for free text.
 */
export interface AutoSearchRequest {
  query: string;
  focus?: string;
  title?: string;
  artist?: string;
  album?: string;
  playlist?: string;
}

/** `INMediaItemType` values the Siri matching understands. */
const FOCUS_TYPES: Record<string, number> = {
  'vnd.android.cursor.item/audio': 1,
  'vnd.android.cursor.item/album': 2,
  'vnd.android.cursor.item/artist': 3,
  'vnd.android.cursor.item/playlist': 5,
};

/** The car's request in the shape Siri hands over, so both go through the same matching. */
export function autoSearchToSiri(request: AutoSearchRequest): SiriPlayRequest {
  const mediaType = FOCUS_TYPES[request.focus ?? ''] ?? 0;
  const named = mediaType === 5 ? request.playlist
    : mediaType === 3 ? request.artist
    : mediaType === 2 ? request.album
    : request.title;
  return {
    mediaName: named || request.query,
    artistName: request.artist || null,
    albumName: request.album || null,
    mediaType,
  };
}

function host(): AndroidAutoHost | undefined {
  return (window as unknown as { PsysonicAndroidMedia?: AndroidAutoHost }).PsysonicAndroidMedia;
}

/** Albums per cover row in Android Auto; the rest is behind "show all". */
const AUTO_COVER_ROW_SIZE = 8;

/**
 * One car list as the native side reads it: sections of rows, covers as file paths.
 * `fetchCovers: false` sends what is on disk and downloads nothing (the copy for a car start,
 * built as the app goes to the background, possibly on mobile data).
 */
export async function carListJson(node: string, { fetchCovers = true }: { fetchCovers?: boolean } = {}): Promise<string> {
  const startedAt = performance.now();
  const list: CarPlayList = await carPlayList(node).catch((e: unknown) => {
    frontendDebugLog('car', JSON.stringify({ step: 'list', node, error: String(e) }));
    return carPlayListFailed();
  });
  if (!fetchCovers) list.refreshCovers = undefined;
  // The car gives up after 10 s (PsysonicMedia.requestCarList): how long each list takes.
  frontendDebugLog('car', JSON.stringify({
    step: 'list', node, ms: Math.round(performance.now() - startedAt),
    rows: list.sections.reduce((sum, section) => sum + section.items.length, 0),
  }));
  // Covers that come after the list (downloads, and rows past the first 60): once they are in,
  // the car asks for the list again and gets them (it showed rows without covers until the list
  // was opened anew, car test 21.10.). The next answer carries every cover reported here
  // (`carplayCovers` remembers them), so it reports nothing new and the reloading stops.
  if (list.refreshCovers) {
    let reported = false;
    void list.refreshCovers(updates => { if (updates.length > 0) reported = true; })
      .catch(() => {})
      .then(() => { if (reported) host()?.carListsChanged?.(JSON.stringify([node])); });
  }
  if (list.failed) {
    // The native side shows the list of its saved copy instead, if it has one. Android Auto has
    // no text for an empty list, so without a copy a row says why; a tap asks again.
    const row = { node: carRetryNode(node), title: list.emptyText ?? '', subtitle: '', browse: false, image: '' };
    return JSON.stringify({ failed: true, sections: [{ header: '', grid: false, items: [row] }] });
  }
  return JSON.stringify({
    sections: list.sections.map(section => ({
      header: section.header ?? '',
      // A cover row becomes a grid of tiles; its header link becomes a last "show all" tile.
      grid: !!section.more,
      items: [
        ...(section.more ? section.items.slice(0, AUTO_COVER_ROW_SIZE) : section.items).map(item => ({
          node: item.node,
          title: item.title,
          subtitle: item.subtitle ?? '',
          browse: item.browse,
          image: item.image ?? '',
        })),
        ...(section.more
          ? [{ node: section.more, title: i18n.t('carPlay.showAll'), subtitle: '', browse: true, image: '' }]
          : []),
      ],
    })),
  });
}

/** Answers the car; returns the cleanup. */
export function installAndroidAuto(): () => void {
  if (!IS_ANDROID) return () => {};
  window.__psyAutoList = (id, node) => {
    void carListJson(node)
      .then(json => host()?.carListResult(id, json))
      .catch((e: unknown) => frontendDebugLog('car', JSON.stringify({ step: 'list', node, error: String(e) })));
  };
  window.__psyAutoPlay = node => { void carPlayPlay(node); };
  window.__psyAutoSearch = request => {
    void playSiriRequest(autoSearchToSiri(request))
      .catch((e: unknown) => frontendDebugLog('car', JSON.stringify({ step: 'search', error: String(e) })));
  };
  // The player's shuffle, repeat, favourite and infinite queue buttons, as in CarPlay.
  window.__psyAutoCommand = action => carPlayCommand(action);
  let lastState = '';
  const pushState = () => {
    const { shuffle, repeat, starred, infinite } = carPlayState();
    const json = JSON.stringify({ shuffle, repeat, starred, infinite });
    if (json === lastState) return;
    lastState = json;
    host()?.setCarState?.(json);
  };
  const offPlayer = usePlayerStore.subscribe(pushState);
  const offAuth = useAuthStore.subscribe(pushState);
  const offSongTabs = watchCarSongTabs(nodes => host()?.carListsChanged?.(JSON.stringify(nodes)));
  pushState();
  host()?.carListsReady?.();
  return () => {
    offPlayer();
    offAuth();
    offSongTabs();
    delete window.__psyAutoList;
    delete window.__psyAutoPlay;
    delete window.__psyAutoSearch;
    delete window.__psyAutoCommand;
  };
}
