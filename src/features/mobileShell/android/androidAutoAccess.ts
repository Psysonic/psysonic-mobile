/**
 * ⚠️ Android territory. What the car's service needs to read the library and play from the
 * servers while Psysonic is closed (`src-tauri/src/car_library`): two files in the app's own
 * storage. One has the servers with a Subsonic token (never the password), the browsed
 * libraries and the lists' titles in the app's language, the other the downloaded songs.
 * Nothing of them is ever logged. `clearCarCopy` (androidAutoSnapshot.ts) deletes both with
 * the login.
 */
import md5 from 'md5';
import { carServersKey } from '@/features/mobileShell/android/androidAutoCopy';
import { carPlayMixItem } from '@/features/mobileShell/car/carplayContent';
import { restBaseFromUrl, secureRandomSalt, SUBSONIC_CLIENT } from '@/lib/api/subsonicClient';
import i18n from '@/lib/i18n';
import { deriveLibraryBrowseScope } from '@/lib/library/libraryBrowseScope';
import { serverAddressEndpoints } from '@/lib/server/serverAddress';
import { serverIndexKeyForProfile } from '@/lib/server/serverBaseUrl';
import { connectBaseUrlForServer } from '@/lib/server/serverEndpoint';
import { headersForServerRequest } from '@/lib/server/serverHttpHeaders';
import { isNavidromeServer } from '@/lib/server/subsonicServerIdentity';
import { IS_ANDROID } from '@/lib/util/platform';
import { useAuthStore } from '@/store/authStore';
import type { ServerProfile } from '@/store/authStoreTypes';
import { useLocalPlaybackStore } from '@/store/localPlaybackStore';
import { useMeteredStreamQualityStore } from '@/store/meteredStreamQualityStore';

interface CarAccessHost {
  /** Older app builds lack them. */
  saveCarAccess?(json: string): void;
  saveCarFiles?(json: string): void;
}

function host(): CarAccessHost | undefined {
  return (window as unknown as { PsysonicAndroidMedia?: CarAccessHost }).PsysonicAndroidMedia;
}

interface CarAddress {
  rest: string;
  headers: Record<string, string>;
  /** 0 streams the original. */
  maxBitRate: number;
  format: string;
  /** Goes before the two above on a metered connection; the service looks as a song loads. */
  metered?: { maxBitRate: number; format: string };
}

interface CarServer {
  /** The library index's name for the server. */
  key: string;
  id: string;
  user: string;
  token: string;
  salt: string;
  client: string;
  addresses: CarAddress[];
}

/** Read by `src-tauri/src/car_library/access.rs`. */
export interface CarAccess {
  anchor: string;
  scopes: Array<{ serverId: string; libraryId: string | null }>;
  servers: CarServer[];
  texts: Record<string, string>;
  lucky: boolean;
}

/** One salt per login and run, so an unchanged login makes an unchanged file. */
const tokens = new Map<string, { salt: string; token: string }>();

function tokenFor(server: ServerProfile): { salt: string; token: string } {
  const login = JSON.stringify([server.id, server.username, server.password]);
  let made = tokens.get(login);
  if (!made) {
    const salt = secureRandomSalt();
    made = { salt, token: md5(server.password + salt) };
    tokens.set(login, made);
  }
  return made;
}

function carServer(server: ServerProfile): CarServer {
  const auth = useAuthStore.getState();
  // Transcoding is asked of Navidrome only, as in the app (`streamQualityResolve.ts`).
  const transcodes = isNavidromeServer(auth.subsonicServerIdentityByServer[server.id]);
  const metered = (transcodes && useMeteredStreamQualityStore.getState().quality) || undefined;
  const current = connectBaseUrlForServer(server);
  const addresses = serverAddressEndpoints(server).map(endpoint => endpoint.url);
  return {
    key: serverIndexKeyForProfile(server),
    id: server.id,
    user: server.username,
    ...tokenFor(server),
    client: SUBSONIC_CLIENT,
    addresses: [...addresses.filter(url => url === current), ...addresses.filter(url => url !== current)]
      .map(url => ({
        rest: restBaseFromUrl(url),
        headers: headersForServerRequest(server, url),
        maxBitRate: (transcodes && auth.streamQualityByAddress[url]) || 0,
        format: (transcodes && auth.streamFormatByAddress[url]) || 'auto',
        ...(metered && { metered }),
      })),
  };
}

/** The lists' titles by the names `car_library` asks for. */
function carTexts(): Record<string, string> {
  const t = (key: string) => i18n.t(key);
  return {
    home: t('sidebar.mainstage'),
    library: t('sidebar.library'),
    playlists: t('sidebar.playlists'),
    mixTab: t('sidebar.randomMix'),
    luckyTab: t('sidebar.feelingLucky'),
    artists: t('sidebar.artists'),
    albums: t('sidebar.allAlbums'),
    genres: t('sidebar.genres'),
    radio: t('sidebar.radio'),
    newest: t('carPlay.recentlyAdded'),
    recentlyPlayed: t('home.recentlyPlayed'),
    mostPlayed: t('home.mostPlayed'),
    randomAlbums: t('carPlay.randomAlbums'),
    starredAlbums: t('carPlay.starredAlbums'),
    resume: t('carPlay.resume'),
    resumeHint: t('carPlay.resumeHint'),
    quickPlay: t('carPlay.quickPlay'),
    mixHint: t('carPlay.randomMixHint'),
    mixHintNoGenre: t('carPlay.randomMixHintNoGenre'),
    favorites: t('carPlay.favoritesPlay'),
    favoritesHint: t('carPlay.favoritesPlayHint'),
    downloads: t('carPlay.downloads'),
    downloadsHint: t('carPlay.downloadsHint'),
    luckyStart: t('carPlay.luckyMixStart'),
    luckyStartHint: t('carPlay.luckyMixStartHint'),
    mixStart: t('carPlay.randomMixStart'),
    showAll: t('carPlay.showAll'),
    more: t('artists.loadMore'),
    playAll: t('albumDetail.playAll'),
    shuffle: t('albumDetail.shuffle'),
  };
}

/** Null when logged out. */
export function buildCarAccess(): CarAccess | null {
  const auth = useAuthStore.getState();
  if (!auth.isLoggedIn || !auth.activeServerId) return null;
  const servers = auth.servers.map(carServer);
  const keyOf = (id: string) => servers.find(server => server.id === id)?.key ?? id;
  // Servers out of reach stay in: their library is on the phone, and the car may reach them.
  const scope = deriveLibraryBrowseScope(auth, new Set());
  return {
    anchor: keyOf(scope.anchorServerId ?? auth.activeServerId),
    scopes: scope.pairs.map(pair => ({ serverId: keyOf(pair.serverId), libraryId: pair.libraryId })),
    servers,
    texts: carTexts(),
    lucky: carPlayMixItem().node === 'luckymix',
  };
}

/** Downloaded songs by server key and song id; cached ones come and go. */
export function buildCarFiles(): Record<string, Record<string, string>> {
  const files: Record<string, Record<string, string>> = {};
  for (const entry of Object.values(useLocalPlaybackStore.getState().entries)) {
    if (entry.tier === 'ephemeral' || !entry.localPath) continue;
    (files[entry.serverIndexKey] ??= {})[entry.trackId] = entry.localPath;
  }
  return files;
}

/** Settings and downloads often change several times at once. */
const SAVE_DELAY_MS = 1000;

/** Keeps both files current; returns the cleanup. */
export function installAndroidAutoAccess(): () => void {
  if (!IS_ANDROID) return () => {};
  let savedAccess = '';
  let savedFiles = '';
  let timer: ReturnType<typeof setTimeout> | undefined;
  const save = () => {
    const access = buildCarAccess();
    if (!access) {
      savedAccess = '';
      savedFiles = '';
      return;
    }
    const accessJson = JSON.stringify(access);
    // A login that changed took both files with it (`clearCarCopy`), whatever is in them.
    const accessKey = carServersKey(useAuthStore.getState()) + accessJson;
    if (accessKey !== savedAccess) {
      host()?.saveCarAccess?.(accessJson);
      savedFiles = '';
    }
    savedAccess = accessKey;
    const filesJson = JSON.stringify(buildCarFiles());
    if (filesJson !== savedFiles) host()?.saveCarFiles?.(filesJson);
    savedFiles = filesJson;
  };
  const saveSoon = () => {
    clearTimeout(timer);
    timer = setTimeout(save, SAVE_DELAY_MS);
  };
  const offAuth = useAuthStore.subscribe(saveSoon);
  const offFiles = useLocalPlaybackStore.subscribe((state, prev) => {
    if (state.entries !== prev.entries) saveSoon();
  });
  const offQuality = useMeteredStreamQualityStore.subscribe(saveSoon);
  i18n.on('languageChanged', saveSoon);
  saveSoon();
  return () => {
    offAuth();
    offFiles();
    offQuality();
    i18n.off('languageChanged', saveSoon);
    clearTimeout(timer);
  };
}
