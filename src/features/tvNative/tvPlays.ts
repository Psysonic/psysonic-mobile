import { isPrivateModeActive } from '@/features/privateMode';
import {
  rememberPlayStats,
  setupOwedServerPlays,
  submitTrackScrobble,
  useOwedServerPlaysStore,
} from '@/features/playback';
import { publishServerConnectionStatus } from '@/lib/network/serverReachability';
import { ensureConnectUrlResolved } from '@/lib/server/serverEndpoint';
import { useAuthStore } from '@/store/authStore';

/**
 * Android TV build only: songs heard on the TV go to the media server and to the connected
 * scrobbling services. The native player decides when a song counts (`TvPlayCount`); from here
 * on it is the phone's and desktop's own path, with plays the server missed kept for later.
 *
 * That path asks whether the server can be reached, which the phone learns from its connection
 * check. The TV has no such check, so a small one runs here while a play is waiting.
 */

type Args = Record<string, unknown>;

const CHECK_INTERVAL_MS = 60_000;

const text = (value: unknown): string => (typeof value === 'string' ? value : '');
const num = (value: unknown): number => (Number.isFinite(Number(value)) ? Number(value) : 0);

async function checkServerForOwedPlays(): Promise<void> {
  if (useOwedServerPlaysStore.getState().plays.length === 0) return;
  const server = useAuthStore.getState().getActiveServer();
  if (!server) return;
  const probe = await ensureConnectUrlResolved(server);
  if (useAuthStore.getState().activeServerId !== server.id) return;
  // Going from offline to online is what sends the waiting plays (`setupOwedServerPlays`).
  publishServerConnectionStatus(server.id, probe.ok ? 'online' : 'offline', true);
}

/** A song counts as heard. Private mode reports nothing, as on desktop. */
export function tvPlayed(args: Args): boolean {
  const id = text(args.trackId);
  const serverId = text(args.serverId);
  const startedAtMs = num(args.startedAtMs);
  if (!id || !serverId || startedAtMs <= 0 || isPrivateModeActive()) return false;
  // The single artists, main artist first, where the server names them.
  const artists = (Array.isArray(args.artists) ? args.artists : []).map(text).filter(Boolean).map(name => ({ name }));
  submitTrackScrobble({
    id,
    serverId,
    title: text(args.title),
    artist: text(args.artist),
    ...(artists.length ? { artists } : {}),
    album: text(args.album),
    albumId: text(args.albumId),
    duration: num(args.duration),
  }, serverId, startedAtMs);
  void checkServerForOwedPlays().catch(() => {});
  return true;
}

/** Sends plays the server missed. Returns the cleanup. */
export function installTvPlays(): () => void {
  const stopOwed = setupOwedServerPlays((play, stats) => {
    rememberPlayStats(play.trackId, play.serverId, stats);
  });
  const check = () => { void checkServerForOwedPlays().catch(() => {}); };
  const onVisibility = () => { if (document.visibilityState === 'visible') check(); };
  const timer = window.setInterval(check, CHECK_INTERVAL_MS);
  window.addEventListener('online', check);
  document.addEventListener('visibilitychange', onVisibility);
  check();
  return () => {
    stopOwed();
    window.clearInterval(timer);
    window.removeEventListener('online', check);
    document.removeEventListener('visibilitychange', onVisibility);
  };
}
