import { useAuthStore } from '@/store/authStore';
import { useMigrationStore } from '@/store/migrationStore';
import { pingWithCredentialsForProfile, scheduleInstantMixProbeForServer } from '@/lib/api/subsonic';
import { admitSuccessfulPingForProfile } from '@/lib/server/serverEndpoint';
import { syncServerHttpContextForProfile } from '@/lib/server/syncServerHttpContext';
import { serverIndexKeyForProfile } from '@/lib/server/serverBaseUrl';
import { shortHostFromServerUrl } from '@/lib/server/serverDisplayName';
import { loadStarredFromAllLibraryIndexes, loadStarredFromAllServersOnline, resolveAlbum, resolveArtist } from '@/features/offline';
import { fetchAlbumBrowsePage } from '@/lib/library/albumBrowseLoad';
import { fetchLocalArtistCatalogChunk } from '@/lib/library/browseTextSearch';
import { getLibraryBrowseScope } from '@/lib/library/libraryBrowseScope';
import { useLibraryIndexStore } from '@/store/libraryIndexStore';
import { structuredArtistNames } from '@/lib/api/openArtistRefs';
import { star, unstar } from '@/lib/api/subsonicStarRating';
import { requestTvLyrics } from './tvLyricsRequest';
import { setTvEq, setTvLevelling, setTvTransition, tvAnalyzeAhead, tvAudioSettings } from './tvAudioSettings';
import { tvAutodjPlan, tvWaveform } from './tvAutodj';
import { tvResumePoints, tvResumeRemove, tvResumeSave } from './tvResume';
import { tvLuckyMixAvailable, tvLuckyMixFill, tvLuckyMixStart } from './tvLuckyMix';
import { tvRadioPlay, tvRadioStop, tvRandomMix, watchTvRadio } from './tvMixPages';
import { tvPlayed } from './tvPlays';
import { tvLibrarySync, tvLibrarySyncStatus } from './tvLibrarySync';
import { tvHubCancel, tvHubPoll, tvHubSignOut, tvHubStart, tvHubState } from './tvHub';
import { tvListened } from './tvListens';
import { tvExcludedArtists, tvHubScrobble, tvHubScrobbleAnswer, tvIsExcluded, tvSetExcluded, tvSetExcludedOnServer } from './tvScrobble';
import { tvLastfmDisconnect, tvLastfmStart, tvLastfmState } from './tvLastfm';
import { tvHubRemoteCommand, tvHubReport, tvHubTakeoverFailed, tvHubPlayOn, tvHubTransfer, tvHubYielded } from './tvHubLink';
import { tvBrowsedServerIds, tvSourceAll, tvSourceServer, tvSourceState, tvSourceToggle } from './tvSource';
import { runLocalLiveSearch, runNetworkLiveSearch } from '@/lib/library/liveSearchLocal';
import { getPlaylistForServer, getPlaylistsForServer } from '@/lib/api/subsonicPlaylists';
import type { SubsonicAlbum, SubsonicArtist, SubsonicSong } from '@/lib/api/subsonicTypes';
import i18n from '@/lib/i18n';
import { applyTvLanguage, setTvLanguage, tvLanguageState, tvTexts } from './tvTexts';
import { tvServerList, tvServerRemove, tvServerSwitch, tvServerUpdate } from './tvServers';
import { tvNativeHost } from './tvNativeHost';
import { tvCredits } from './tvCredits';

/**
 * Android TV build only: the native TV screens' way into the web side, which there runs
 * without a page of its own and keeps only the sign-in, the migrations and the library sync.
 *
 * The TV screens call `window.__psysonicTv.call(id, name, argsJson)`; the answer goes back
 * through `tvNativeHost()` as `reply(id, json)`.
 */

declare global {
  interface Window {
    /** Read only through `tvNativeHost()`. */
    PsysonicTvNative?: unknown;
    __psysonicTv?: { call(id: string, name: string, argsJson: string): void };
  }
}

type Args = Record<string, unknown>;

/** Bridge answers slower than this land in the TV log. */
const SLOW_ANSWER_MS = 300;

function snapshot() {
  const auth = useAuthStore.getState();
  return {
    loggedIn: auth.isLoggedIn,
    activeServerId: auth.activeServerId,
    migration: useMigrationStore.getState().phase,
    i18n: tvTexts(i18n.language),
    servers: auth.servers.map(server => ({
      id: server.id,
      name: server.name,
      url: server.url,
      username: server.username,
      password: server.password,
      indexKey: serverIndexKeyForProfile(server),
    })),
  };
}

/** The web sign-in without its page (`Login.tsx` `attemptConnect`, plain profile only). */
async function login(args: Args): Promise<{ ok: boolean }> {
  const url = String(args.url ?? '').trim();
  const username = String(args.username ?? '').trim();
  const password = String(args.password ?? '');
  if (!url || !username) return { ok: false };
  const auth = useAuthStore.getState();
  auth.setConnecting(true);
  auth.setConnectionError(null);
  let ping: Awaited<ReturnType<typeof pingWithCredentialsForProfile>>;
  try {
    ping = await pingWithCredentialsForProfile({ url, username, password }, url);
  } catch {
    ping = { ok: false };
  }
  auth.setConnecting(false);
  if (!ping.ok) return { ok: false };

  const existing = auth.servers.find(s => s.url === url && s.username === username);
  let serverId: string;
  if (existing) {
    auth.updateServer(existing.id, { password });
    serverId = existing.id;
  } else {
    serverId = auth.addServer({ name: shortHostFromServerUrl(url), url, username, password });
  }
  const saved = useAuthStore.getState().servers.find(s => s.id === serverId);
  if (!saved) return { ok: false };
  try {
    await admitSuccessfulPingForProfile(saved, url, ping);
  } catch {
    return { ok: false };
  }
  const identity = { type: ping.type, serverVersion: ping.serverVersion, openSubsonic: ping.openSubsonic };
  useAuthStore.getState().setSubsonicServerIdentity(serverId, identity);
  scheduleInstantMixProbeForServer(serverId, url, username, password, identity);
  void syncServerHttpContextForProfile(saved);
  if (args.add === true && useAuthStore.getState().activeServerId) {
    // Another server (source panel): it joins what the TV browses, the active one stays.
    await tvSourceServer({ serverId, included: true });
    return { ok: true };
  }
  useAuthStore.getState().setActiveServer(serverId);
  useAuthStore.getState().setLoggedIn(true);
  return { ok: true };
}

function serverOf(args: Args): string {
  return String(args.serverId ?? useAuthStore.getState().activeServerId ?? '');
}

function toTvSong(song: SubsonicSong) {
  return {
    id: song.id,
    title: song.title,
    artist: song.artist ?? '',
    album: song.album ?? '',
    albumId: song.albumId ?? null,
    coverArt: song.coverArt ?? null,
    duration: song.duration ?? 0,
    suffix: song.suffix ?? null,
    track: song.track ?? null,
    starred: !!song.starred,
    gainTrack: song.replayGain?.trackGain ?? null,
    gainAlbum: song.replayGain?.albumGain ?? null,
    gainPeak: song.replayGain?.trackPeak ?? null,
    serverId: song.serverId ?? null,
    artistId: song.artistId ?? null,
    artists: structuredArtistNames(song.artists) ?? [],
  };
}

function toTvAlbum(album: SubsonicAlbum) {
  return {
    id: album.id,
    name: album.name,
    artist: album.artist ?? '',
    artistId: album.artistId ?? null,
    coverArt: album.coverArt ?? null,
    songCount: album.songCount ?? 0,
    duration: album.duration ?? 0,
    year: album.originalYear ?? album.year ?? null,
    starred: !!album.starred,
    serverId: album.serverId ?? null,
  };
}

/** An album's tracks, local index first (`resolveAlbum`), in the shape the TV queue needs. */
async function albumTracks(args: Args) {
  const resolved = await resolveAlbum(serverOf(args), String(args.albumId ?? ''));
  return (resolved?.songs ?? []).map(toTvSong);
}

/** An album with its tracks, for the album page. */
async function album(args: Args) {
  const resolved = await resolveAlbum(serverOf(args), String(args.albumId ?? ''));
  if (!resolved) return null;
  return { album: toTvAlbum(resolved.album), songs: resolved.songs.map(toTvSong) };
}

/** The album catalog A–Z, local index first with the server as fallback (as CarPlay does). */
async function albums(args: Args) {
  const serverId = serverOf(args);
  const indexEnabled = useLibraryIndexStore.getState().isIndexEnabled(serverId);
  const page = await fetchAlbumBrowsePage(serverId, indexEnabled, {
    sort: 'alphabeticalByName',
    genres: [],
    losslessOnly: false,
    starredOnly: false,
    compFilter: 'all',
  }, Number(args.offset ?? 0), Number(args.size ?? 60));
  return { albums: page.albums.map(toTvAlbum), hasMore: page.hasMore };
}

/** The artist catalog A–Z from the local index. */
async function artists(args: Args) {
  const serverId = serverOf(args);
  const chunk = await fetchLocalArtistCatalogChunk(serverId, Number(args.offset ?? 0), Number(args.size ?? 60), 'album', null, {
    libraryScopes: getLibraryBrowseScope().pairs,
  });
  return {
    artists: (chunk?.artists ?? []).map(artist => ({
      id: artist.id,
      name: artist.name,
      coverArt: artist.coverArt ?? null,
      albumCount: artist.albumCount ?? 0,
    })),
    hasMore: chunk?.hasMore ?? false,
  };
}

/**
 * An artist with their albums: the server first, the local index only when it does not
 * answer (`resolveArtist`). On a 32-bit projector the index took 1–12 s per artist, the server
 * 0.04–0.17 s (measured).
 */
async function artist(args: Args) {
  const loaded = await resolveArtist(serverOf(args), String(args.artistId ?? ''));
  if (!loaded) return null;
  return {
    id: loaded.artist.id,
    name: loaded.artist.name,
    coverArt: loaded.artist.coverArt ?? null,
    albums: loaded.albums.map(toTvAlbum),
  };
}

function toTvArtist(artist: SubsonicArtist & { serverId?: string }) {
  return {
    id: artist.id,
    name: artist.name,
    coverArt: artist.coverArt ?? null,
    albumCount: artist.albumCount ?? 0,
    serverId: artist.serverId ?? null,
  };
}

type TvFound = { artists?: SubsonicArtist[]; albums?: SubsonicAlbum[]; songs?: SubsonicSong[] };

/** Marks every entry with the server it came from (several servers browsed). */
function tagFound(found: TvFound | null, serverId: string): TvFound | null {
  if (!found) return null;
  return {
    artists: (found.artists ?? []).map(a => ({ ...a, serverId })),
    albums: (found.albums ?? []).map(a => ({ ...a, serverId })),
    songs: (found.songs ?? []).map(s => ({ ...s, serverId })),
  };
}

function toTvLists(r: { artists?: SubsonicArtist[]; albums?: SubsonicAlbum[]; songs?: SubsonicSong[] } | null) {
  return {
    artists: (r?.artists ?? []).map(toTvArtist),
    albums: (r?.albums ?? []).map(toTvAlbum),
    songs: (r?.songs ?? []).map(toTvSong),
  };
}

/**
 * Search as you type. On the TV the server first: measured on the projector it
 * answers in about 0.3 s, the local index search there takes 8 to 23 s on its weak CPU. The
 * index only steps in when the server cannot answer (offline).
 */
async function searchOne(serverId: string, q: string): Promise<TvFound | null> {
  const found = await runNetworkLiveSearch(q, undefined, serverId).catch(() => null);
  return found ?? runLocalLiveSearch(serverId, q, { epoch: 0, isStale: () => false, suppressLog: true }).catch(() => null);
}

/** Search; with several servers browsed each is asked and the answers follow each other (as desktop). */
async function search(args: Args) {
  const q = String(args.q ?? '').trim();
  if (!q) return toTvLists(null);
  const ids = tvBrowsedServerIds();
  if (ids.length <= 1) return toTvLists(await searchOne(serverOf(args), q));
  const all = await Promise.all(ids.map(async id => tagFound(await searchOne(id, q), id)));
  return toTvLists({
    artists: all.flatMap(f => f?.artists ?? []),
    albums: all.flatMap(f => f?.albums ?? []),
    songs: all.flatMap(f => f?.songs ?? []),
  });
}

/** Favorites: the index snapshot, then the server's own list when it is reachable (as the favorites page). */
async function starred(args: Args) {
  const browsed = tvBrowsedServerIds();
  const serverIds = browsed.length > 1 ? browsed : [serverOf(args)];
  try {
    return toTvLists(await loadStarredFromAllServersOnline(serverIds));
  } catch {
    return toTvLists(await loadStarredFromAllLibraryIndexes(false, serverIds).catch(() => null));
  }
}

/** The server's playlists, without Orbit's session lists. */
async function playlists(args: Args) {
  const browsed = tvBrowsedServerIds();
  const ids = browsed.length > 1 ? browsed : [serverOf(args)];
  const lists = await Promise.all(ids.map(async serverId => {
    const list = await getPlaylistsForServer(serverId).catch(() => (ids.length > 1 ? [] : Promise.reject(new Error('playlists'))));
    return list.map(p => ({
      id: p.id,
      name: p.name,
      songCount: p.songCount ?? 0,
      duration: p.duration ?? 0,
      coverArt: p.coverArt ?? null,
      serverId: ids.length > 1 ? serverId : null,
    }));
  }));
  return lists.flat();
}

/** One playlist's songs, in its order. */
async function playlist(args: Args) {
  const serverId = serverOf(args);
  const { songs } = await getPlaylistForServer(serverId, String(args.playlistId ?? ''));
  const tag = tvBrowsedServerIds().length > 1;
  return songs.map(s => toTvSong(tag ? { ...s, serverId } : s));
}

/** Favorite on or off, through the web side so the index and the favorites follow. */
async function setAlbumStarred(args: Args) {
  const albumId = String(args.albumId ?? '');
  const meta = { serverId: serverOf(args) };
  if (args.starred) await star(albumId, 'album', meta);
  else await unstar(albumId, 'album', meta);
  return { ok: true };
}

/** Favorite on or off for one song (Now Playing). */
async function setSongStarred(args: Args) {
  const songId = String(args.songId ?? '');
  const meta = { serverId: serverOf(args) };
  if (args.starred) await star(songId, 'song', meta);
  else await unstar(songId, 'song', meta);
  return { ok: true };
}

/** Lyrics of the playing song, through the shared lyrics loader (see `TvLyricsHost`). */
function lyrics(args: Args) {
  return requestTvLyrics({
    id: String(args.id ?? ''),
    title: String(args.title ?? ''),
    artist: String(args.artist ?? ''),
    album: String(args.album ?? ''),
    albumId: String(args.albumId ?? ''),
    duration: Number(args.duration ?? 0),
    serverId: serverOf(args) || undefined,
  });
}

/**
 * The TV's settings. Lyrics sources: the shared list, each source on or off; the loader asks
 * them in this order and takes the first that has text (server, then LRCLIB, then Netease).
 * Playback: transitions, levelling and the equalizer (`tvAudioSettings`). Credits: for Info.
 */
function settings() {
  return {
    lyricsSources: useAuthStore.getState().lyricsSources.map(({ id, enabled }) => ({ id, enabled })),
    ...tvAudioSettings(),
    countAtPercent: useAuthStore.getState().scrobbleThresholdPercent,
    credits: tvCredits(),
  };
}

function setLyricsSource(args: Args) {
  const id = String(args.id ?? '');
  const enabled = !!args.enabled;
  const sources = useAuthStore.getState().lyricsSources;
  if (sources.some(source => source.id === id)) {
    useAuthStore.getState().setLyricsSources(sources.map(source => (source.id === id ? { ...source, enabled } : source)));
  }
  return settings();
}

function logout() {
  useAuthStore.getState().logout();
  return { ok: true };
}

const handlers: Record<string, (args: Args) => unknown> = {
  state: () => snapshot(),
  login,
  albumTracks,
  album,
  albums,
  artists,
  artist,
  setAlbumStarred,
  setSongStarred,
  lyrics,
  settings,
  librarySyncStatus: () => tvLibrarySyncStatus(),
  librarySync: (args: Args) => tvLibrarySync(args),
  hubState: () => tvHubState(),
  hubStart: (args: Args) => tvHubStart(args),
  hubPoll: () => tvHubPoll(),
  hubCancel: () => tvHubCancel(),
  hubSignOut: () => tvHubSignOut(),
  hubScrobble: (args: Args) => tvHubScrobble(args),
  hubScrobbleAnswer: (args: Args) => tvHubScrobbleAnswer(args),
  excludedArtists: () => tvExcludedArtists(),
  isExcluded: (args: Args) => tvIsExcluded(args),
  setExcluded: (args: Args) => tvSetExcluded(args),
  setExcludedOnServer: (args: Args) => tvSetExcludedOnServer(args),
  lastfmState: () => tvLastfmState(),
  lastfmStart: () => tvLastfmStart(),
  lastfmDisconnect: () => tvLastfmDisconnect(),
  hubReport: (args: Args) => tvHubReport(args),
  hubYielded: (args: Args) => tvHubYielded(args),
  hubTakeoverFailed: (args: Args) => tvHubTakeoverFailed(args),
  hubPlayOn: () => tvHubPlayOn(),
  hubTransfer: (args: Args) => tvHubTransfer(args),
  hubRemote: (args: Args) => tvHubRemoteCommand(args),
  setLyricsSource,
  setTransition: (args: Args) => {
    setTvTransition(args);
    return settings();
  },
  setLevelling: (args: Args) => {
    setTvLevelling(args);
    return settings();
  },
  setEq: (args: Args) => {
    setTvEq(args);
    return settings();
  },
  autodjPlan: (args: Args) => tvAutodjPlan(args),
  analyzeAhead: (args: Args) => tvAnalyzeAhead(args),
  waveform: (args: Args) => tvWaveform(args),
  search,
  starred,
  playlists,
  playlist,
  played: (args: Args) => tvPlayed(args),
  listened: (args: Args) => tvListened(args),
  resumeSave: (args: Args) => tvResumeSave(args),
  resumeRemove: (args: Args) => tvResumeRemove(args),
  resumePoints: (args: Args) => tvResumePoints(args),
  luckyMixAvailable: (args: Args) => tvLuckyMixAvailable(args),
  luckyMixStart: async (args: Args) => {
    const started = await tvLuckyMixStart(args).catch((err: unknown) => ({ failed: String(err) }));
    return 'failed' in started ? started : { runId: started.runId, first: toTvSong(started.first) };
  },
  luckyMixFill: async (args: Args) => (await tvLuckyMixFill(args)).map(toTvSong),
  randomMix: async (args: Args) => {
    const mix = await tvRandomMix(args);
    return { size: mix.size, songs: mix.songs.map(toTvSong) };
  },
  radioPlay: (args: Args) => tvRadioPlay(args),
  radioStop: () => tvRadioStop(),
  sourceState: () => tvSourceState(),
  sourceToggle: (args: Args) => tvSourceToggle(args),
  sourceAll: (args: Args) => tvSourceAll(args),
  sourceServer: (args: Args) => tvSourceServer(args),
  serverList: () => tvServerList(),
  serverSwitch: (args: Args) => tvServerSwitch(args),
  serverRemove: (args: Args) => tvServerRemove(args),
  serverUpdate: (args: Args) => tvServerUpdate(args),
  languages: () => tvLanguageState(),
  setLanguage: (args: Args) => setTvLanguage(args),
  logout,
};

export function installTvNativeBridge(): () => void {
  const host = tvNativeHost();
  if (!host) return () => {};
  window.__psysonicTv = {
    call(id, name, argsJson) {
      void (async () => {
        let answer: unknown;
        const started = Date.now();
        try {
          // Own names only: `constructor`, `toString` and the like sit on the prototype.
          const handler = Object.prototype.hasOwnProperty.call(handlers, name) ? handlers[name] : undefined;
          if (!handler) throw new Error(`unknown call: ${name}`);
          answer = { ok: true, value: await handler(JSON.parse(argsJson || '{}') as Args) };
        } catch (error) {
          answer = { ok: false, error: String(error instanceof Error ? error.message : error) };
        }
        // Slow answers in the TV log, also for calls made from outside the screens.
        const took = Date.now() - started;
        if (took >= SLOW_ANSWER_MS) host.log?.(`bridge ${name} ${took} ms`);
        host.reply(id, JSON.stringify(answer));
      })();
    },
  };
  // The TV screens follow sign-in and migration changes without asking.
  const push = () => host.changed(JSON.stringify(snapshot()));
  applyTvLanguage();
  const stopAuth = useAuthStore.subscribe(push);
  const stopMigration = useMigrationStore.subscribe(push);
  i18n.on('languageChanged', push);
  push();
  const stopRadioWatch = watchTvRadio(() => host.radioGone?.());
  return () => {
    stopRadioWatch();
    stopAuth();
    stopMigration();
    i18n.off('languageChanged', push);
    delete window.__psysonicTv;
  };
}
