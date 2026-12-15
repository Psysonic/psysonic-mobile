/**
 * Plays the server missed are sent as soon as the app comes back to the front.
 *
 * The phone freezes a page in the background: the once-a-minute retry and the connection
 * check then stand still, and after coming back the app may go on believing for up to two
 * minutes that the server is away. So the server is asked right then, but only when a play
 * is waiting. Mounted by both phone bridges (`ios/MobileIosBridge`,
 * `android/MobileAndroidBridge`).
 */
import { rememberPlayStats, retryOwedServerPlays, useOwedServerPlaysStore } from '@/features/playback';
import { publishServerConnectionStatus } from '@/lib/network/serverReachability';
import { ensureConnectUrlResolved } from '@/lib/server/serverEndpoint';
import { useAuthStore } from '@/store/authStore';
import { isDevOfflineBrowseForced } from '@/store/devOfflineBrowseStore';

async function sendOwedPlays(): Promise<void> {
  if (useOwedServerPlaysStore.getState().plays.length === 0) return;
  // "Downloaded music only" is on: nothing goes to the server.
  if (isDevOfflineBrowseForced()) return;
  const server = useAuthStore.getState().getActiveServer();
  if (server) {
    const probe = await ensureConnectUrlResolved(server);
    if (isDevOfflineBrowseForced()) return;
    // Only good news is published: right after waking the network may still be coming up,
    // and calling the server away for that is left to the regular connection check.
    if (probe.ok && useAuthStore.getState().activeServerId === server.id) {
      publishServerConnectionStatus(server.id, 'online', true);
    }
  }
  await retryOwedServerPlays((play, stats) => {
    rememberPlayStats(play.trackId, play.serverId, stats);
  });
}

/** Returns the cleanup. */
export function sendOwedPlaysOnReturn(): () => void {
  const onVisibility = () => {
    if (document.visibilityState === 'visible') void sendOwedPlays().catch(() => {});
  };
  document.addEventListener('visibilitychange', onVisibility);
  return () => document.removeEventListener('visibilitychange', onVisibility);
}
