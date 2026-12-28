/**
 * ⚠️ Android territory. What Android Auto can show and play while Psysonic is closed.
 *
 * Android Auto starts only Psysonic's car service (`src-tauri/android/PsysonicAutoService.kt`);
 * the web view, which builds the car's lists, comes with the app's window, and Android does not
 * let a background app open its window. So the web view leaves a copy for the car: the lists
 * the car opens most (tabs, Start, playlists, mixes, downloads, radio, the albums and playlists
 * behind them) with the tracks they play, and the queue to resume. The car service shows these
 * lists and plays them with its own player (`PsysonicCarPlayer.kt`) until the app is opened;
 * then the app takes over the car player's queue and position (`androidAutoHandover.ts`).
 */
import {
  carPlayFavoriteTracks,
  carPlayOfflineTracks,
  carPlayRandomMixTracks,
  carPlayShownStation,
  carPlayShownTracks,
} from '@/features/mobileShell/car/carplayContent';
import { carListJson } from '@/features/mobileShell/android/androidAuto';
import { carAlbumCoverPaths, carAlbumCoversOnDisk } from '@/features/mobileShell/car/carplayCovers';
import { usePlayerStore, resolveQueueTrack, playbackCacheKeyForTrack, resolvePlaybackUrl } from '@/features/playback';
import { takeOverCarPlayerAfterStart } from '@/features/mobileShell/android/androidAutoHandover';
import {
  carCopyWorthSaving,
  carServersKey,
  forgetCarCopy,
  noteCarCopySaved,
  savedCarCopyKey,
} from '@/features/mobileShell/android/androidAutoCopy';
import { useAuthStore } from '@/store/authStore';
import { buildStreamUrlForServer } from '@/lib/api/subsonicStreamUrl';
import { serverAddressEndpoints } from '@/lib/server/serverAddress';
import { findServerByIdOrIndexKey } from '@/lib/server/serverLookup';
import i18n from '@/lib/i18n';
import { frontendDebugLog } from '@/lib/api/debugLog';
import type { Track } from '@/lib/media/trackTypes';
import { IS_ANDROID } from '@/lib/util/platform';

interface CarSnapshotHost {
  /** Older app builds lack them. */
  saveCarSnapshot?(json: string): void;
  saveCarResume?(json: string): void;
  clearCarCopy?(): void;
}

function host(): CarSnapshotHost | undefined {
  return (window as unknown as { PsysonicAndroidMedia?: CarSnapshotHost }).PsysonicAndroidMedia;
}

/** One track as the car player plays it; `track` comes back with the handover. */
export interface CarSnapshotTrack {
  track: Track;
  /** Where the app would play it from: a `psysonic-local://` file or the server stream. */
  url: string;
  /** The server stream, for a local file that is gone by the time the car plays it. */
  stream: string;
  /** The same stream on the server's other address (home or public), or ''. */
  alt: string;
  /** Absolute path of the album cover on disk, or ''. */
  cover: string;
}

interface CarListRow { node: string; title: string; subtitle: string; browse: boolean; image: string }
interface CarListSection { header: string; grid: boolean; items: CarListRow[] }
interface CarListPayload { sections: CarListSection[]; failed?: boolean }

export interface CarSnapshot {
  v: 1;
  savedAt: number;
  /** The car's lists by node, in the shape `carListJson` sends. */
  lists: Record<string, CarListPayload>;
  /** Track lists by what plays them: a list node (album, playlist), `random`, `favorites`, `offline|<n>`. */
  plays: Record<string, CarSnapshotTrack[]>;
  /** Radio stations by their row's index. */
  stations: Record<string, { id: string; name: string; url: string; image: string }>;
  /** The row that says where artists, albums and genres are while the app is closed. */
  hint: { title: string; subtitle: string };
  /** The server did not answer for some lists. */
  incomplete: boolean;
}

export interface CarResume {
  tracks: CarSnapshotTrack[];
  index: number;
  positionSecs: number;
}

/** Lists the car service may show from the copy; artist, album and genre catalogues are the whole library. */
const WALK_KINDS = new Set(['tabs', 'home', 'library', 'playlists', 'mix', 'downloads', 'radio', 'feed', 'album', 'playlist']);
const MAX_ALBUMS = 80;
const MAX_PLAYLISTS = 40;
const MAX_LISTS = 160;
/** Queue tracks kept for resuming, from the playing one on. */
const RESUME_TRACKS = 200;
/** The copy is rebuilt at most this often (it reads a few hundred lists' worth of the index). */
const SNAPSHOT_MIN_INTERVAL_MS = 10 * 60 * 1000;
const SNAPSHOT_FIRST_DELAY_MS = 30 * 1000;
/** Before the car's Start tab, which names the song, is asked for again (`SONG_TABS_DELAY`). */
const RESUME_DELAY_MS = 500;

const kindOf = (node: string) => node.split('|')[0];
const partsOf = (node: string) => node.split('|').slice(1).map(decodeURIComponent);

/** Only what the app needs to queue the track again after the handover. */
function slimTrack(track: Track): Track {
  const {
    id, title, artist, album, albumId, artistId, duration, coverArt, discNumber, track: no, year,
    genre, starred, serverId, replayGainTrackDb, replayGainAlbumDb, replayGainPeak, suffix, bitRate,
  } = track;
  return {
    id, title, artist, album, albumId, artistId, duration, coverArt, discNumber, track: no, year,
    genre, starred, serverId, replayGainTrackDb, replayGainAlbumDb, replayGainPeak, suffix, bitRate,
  };
}

/** `url` on the server's other address: the car may start at home or on the road. */
function onOtherAddress(serverKey: string, url: string): string {
  const server = findServerByIdOrIndexKey(serverKey);
  if (!server) return '';
  const addresses = serverAddressEndpoints(server).map(endpoint => endpoint.url);
  const current = addresses.find(address => url.startsWith(`${address}/`));
  const other = addresses.find(address => address !== current);
  return current && other ? other + url.slice(current.length) : '';
}

function snapshotTrack(track: Track, covers: Map<string, string>, serverKey?: string): CarSnapshotTrack {
  const sid = serverKey || playbackCacheKeyForTrack(track);
  const url = track.directStreamUrl ?? resolvePlaybackUrl(track.id, sid);
  const stream = url.startsWith('psysonic-local://') ? buildStreamUrlForServer(sid, track.id) : url;
  return {
    track: slimTrack(track),
    url,
    stream,
    alt: onOtherAddress(sid, stream),
    cover: covers.get(track.albumId) ?? '',
  };
}

/** Album covers the lists carry, by album id, for the car player's now-playing screen. */
function coversFromLists(lists: Record<string, CarListPayload>): Map<string, string> {
  const covers = new Map<string, string>();
  for (const list of Object.values(lists)) {
    for (const section of list.sections) {
      for (const row of section.items) {
        if (row.image && kindOf(row.node) === 'album') covers.set(partsOf(row.node)[1] ?? '', row.image);
      }
    }
  }
  return covers;
}

function playableInCopy(node: string, snapshot: CarSnapshot): boolean {
  const kind = kindOf(node);
  const [first] = partsOf(node);
  switch (kind) {
    case 'playall':
    case 'shuffle':
    case 'track': return (snapshot.plays[first]?.length ?? 0) > 0;
    case 'random':
    case 'luckymix': return (snapshot.plays.random?.length ?? 0) > 0;
    case 'favplay': return (snapshot.plays.favorites?.length ?? 0) > 0;
    case 'resume': return true;
    case 'radio': return !!snapshot.stations[first];
    case 'offline': return (snapshot.plays[node]?.length ?? 0) > 0;
    default: return false;
  }
}

/** Rows the copy cannot answer go, so the car never opens a list that is not there. */
function pruneLists(snapshot: CarSnapshot): void {
  for (const list of Object.values(snapshot.lists)) {
    list.sections = list.sections
      .map(section => ({
        ...section,
        items: section.items.filter(row => (row.browse ? !!snapshot.lists[row.node] : playableInCopy(row.node, snapshot))),
      }))
      .filter(section => section.items.length > 0);
  }
}

export async function buildCarSnapshot(): Promise<CarSnapshot> {
  const snapshot: CarSnapshot = {
    v: 1, savedAt: Date.now(), lists: {}, plays: {}, stations: {}, incomplete: false,
    hint: { title: i18n.t('carPlay.moreInApp'), subtitle: i18n.t('carPlay.openOnPhone') },
  };
  const queue = ['tabs'];
  const queued = new Set(queue);
  let albums = 0;
  let playlists = 0;
  const playRows = new Set<string>();
  while (queue.length > 0 && Object.keys(snapshot.lists).length < MAX_LISTS) {
    const node = queue.shift()!;
    // Covers on disk only: no downloads while the app goes to the background (mobile data).
    const list = JSON.parse(await carListJson(node, { fetchCovers: false })) as CarListPayload;
    // Only a list that loaded belongs in the copy, not the row that says the server is away.
    if (list.failed) {
      snapshot.incomplete = true;
      continue;
    }
    snapshot.lists[node] = list;
    for (const section of list.sections) {
      for (const row of section.items) {
        if (!row.browse) {
          playRows.add(row.node);
          continue;
        }
        const kind = kindOf(row.node);
        if (queued.has(row.node) || !WALK_KINDS.has(kind)) continue;
        if (kind === 'album' && ++albums > MAX_ALBUMS) continue;
        if (kind === 'playlist' && ++playlists > MAX_PLAYLISTS) continue;
        queued.add(row.node);
        queue.push(row.node);
      }
    }
  }
  const played: Record<string, { tracks: Track[]; serverKey?: string }> = {};
  for (const node of Object.keys(snapshot.lists)) {
    const tracks = carPlayShownTracks(node);
    if (tracks?.length) played[node] = { tracks };
  }
  for (const node of playRows) {
    const kind = kindOf(node);
    const [first] = partsOf(node);
    if ((kind === 'random' || kind === 'luckymix') && !played.random) {
      played.random = { tracks: await carPlayRandomMixTracks().catch(() => []) };
    } else if (kind === 'favplay' && !played.favorites) {
      played.favorites = { tracks: await carPlayFavoriteTracks().catch(() => []) };
    } else if (kind === 'offline') {
      const offline = await carPlayOfflineTracks(Number(first), undefined, false).catch(() => null);
      if (offline) played[node] = offline;
    } else if (kind === 'radio') {
      const station = carPlayShownStation(Number(first));
      if (station?.streamUrl) snapshot.stations[first] = { id: station.id, name: station.name, url: station.streamUrl, image: '' };
    }
  }
  const covers = await carAlbumCoversOnDisk(Object.values(played).flatMap(({ tracks, serverKey }) =>
    tracks.map(track => ({
      albumId: track.albumId,
      coverArt: track.coverArt,
      serverId: serverKey || playbackCacheKeyForTrack(track),
    })))).catch(() => new Map<string, string>());
  for (const [albumId, image] of coversFromLists(snapshot.lists)) covers.set(albumId, image);
  for (const [node, { tracks, serverKey }] of Object.entries(played)) {
    if (tracks.length > 0) snapshot.plays[node] = tracks.map(track => snapshotTrack(track, covers, serverKey));
  }
  pruneLists(snapshot);
  return snapshot;
}

/**
 * The queue to resume, with each track's album cover on disk: with the app closed, the car
 * player has no other way to a cover for songs whose album is not in the car's lists.
 */
export async function buildCarResume(): Promise<CarResume | null> {
  const { queueItems, queueIndex, currentTime, currentRadio } = usePlayerStore.getState();
  if (currentRadio || queueItems.length === 0 || queueIndex < 0) return null;
  const refs = queueItems.slice(queueIndex, queueIndex + RESUME_TRACKS);
  const tracks = refs.map(ref => ({ ref, track: resolveQueueTrack(ref) }));
  const covers = await carAlbumCoverPaths(tracks.map(({ ref, track }) => ({
    albumId: track.albumId,
    coverArt: track.coverArt,
    serverId: ref.serverId || playbackCacheKeyForTrack(track),
  }))).catch(() => new Map<string, string>());
  return {
    tracks: tracks.map(({ ref, track }) => snapshotTrack(track, covers, ref.serverId)),
    index: 0,
    positionSecs: currentTime,
  };
}

/** Keeps the car's copy current; returns the cleanup. */
export function installAndroidAutoSnapshot(): () => void {
  if (!IS_ANDROID) return () => {};
  let lastSnapshot = 0;
  let building = false;
  let serversKey = carServersKey(useAuthStore.getState());
  const saveSnapshot = async () => {
    const save = host()?.saveCarSnapshot;
    if (!save || building || Date.now() - lastSnapshot < SNAPSHOT_MIN_INTERVAL_MS) return;
    building = true;
    const startedAt = performance.now();
    try {
      const key = serversKey;
      const snapshot = await buildCarSnapshot();
      // Another login since: this copy is the old one's.
      if (!key || key !== serversKey) return;
      if (!carCopyWorthSaving(snapshot, key)) {
        frontendDebugLog('car', JSON.stringify({ step: 'snapshot', kept: 'earlier' }));
        return;
      }
      const json = JSON.stringify(snapshot);
      host()?.saveCarSnapshot?.(json);
      noteCarCopySaved(key);
      lastSnapshot = Date.now();
      frontendDebugLog('car', JSON.stringify({
        step: 'snapshot',
        ms: Math.round(performance.now() - startedAt),
        lists: Object.keys(snapshot.lists).length,
        plays: Object.keys(snapshot.plays).length,
        kb: Math.round(json.length / 1024),
      }));
    } catch (e) {
      frontendDebugLog('car', JSON.stringify({ step: 'snapshot', error: String(e) }));
    } finally {
      building = false;
    }
  };
  // Saves run one after another, so a slower earlier save never overwrites a newer queue.
  let resumeChain: Promise<void> = Promise.resolve();
  const saveResume = () => {
    resumeChain = resumeChain
      .then(async () => {
        const key = serversKey;
        const resume = key ? await buildCarResume() : null;
        if (resume && key === serversKey) host()?.saveCarResume?.(JSON.stringify(resume));
      })
      .catch(e => frontendDebugLog('car', JSON.stringify({ step: 'resume', error: String(e) })));
  };
  let resumeTimer: ReturnType<typeof setTimeout> | undefined;
  const offPlayer = usePlayerStore.subscribe((state, prev) => {
    if (state.currentTrack?.id === prev.currentTrack?.id && state.isPlaying === prev.isPlaying
      && state.queueItems === prev.queueItems) return;
    clearTimeout(resumeTimer);
    resumeTimer = setTimeout(saveResume, RESUME_DELAY_MS);
  });
  // A copy of another login (switched, logged out, password changed) neither shows nor plays.
  let rebuildTimer: ReturnType<typeof setTimeout> | undefined;
  const dropCopy = () => {
    host()?.clearCarCopy?.();
    forgetCarCopy();
    lastSnapshot = 0;
  };
  if (savedCarCopyKey() && savedCarCopyKey() !== serversKey) dropCopy();
  const offAuth = useAuthStore.subscribe((state, prev) => {
    if (state.servers === prev.servers && state.activeServerId === prev.activeServerId
      && state.isLoggedIn === prev.isLoggedIn) return;
    const next = carServersKey(state);
    if (next === serversKey) return;
    serversKey = next;
    dropCopy();
    clearTimeout(rebuildTimer);
    if (!next) return;
    saveResume();
    rebuildTimer = setTimeout(() => void saveSnapshot(), SNAPSHOT_FIRST_DELAY_MS);
  });
  const onVisibility = () => {
    if (document.visibilityState !== 'hidden') return;
    saveResume();
    void saveSnapshot();
  };
  document.addEventListener('visibilitychange', onVisibility);
  const firstTimer = setTimeout(() => void saveSnapshot(), SNAPSHOT_FIRST_DELAY_MS);
  const offHandover = takeOverCarPlayerAfterStart();
  return () => {
    offHandover();
    offPlayer();
    offAuth();
    clearTimeout(rebuildTimer);
    clearTimeout(resumeTimer);
    clearTimeout(firstTimer);
    document.removeEventListener('visibilitychange', onVisibility);
  };
}
