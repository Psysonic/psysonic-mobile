/**
 * Asks right away whether the servers are reachable, and over which of their addresses, when
 * the phone changes networks or the app comes back to the front. The regular check runs every
 * two minutes and stands still in the background: until then the app went on using the home
 * address on the road. Mounted by both phone bridges.
 */
import { publishServerConnectionStatus } from '@/lib/network/serverReachability';
import { ensureConnectUrlResolved, getCachedConnectBaseUrl } from '@/lib/server/serverEndpoint';
import { useAuthStore } from '@/store/authStore';
import type { ServerProfile } from '@/store/authStoreTypes';
import { isDevOfflineBrowseForced } from '@/store/devOfflineBrowseStore';

/** Networks change in bursts (Wi-Fi gone, mobile data there, address assigned). */
const SETTLE_MS = 500;

let timer: ReturnType<typeof setTimeout> | undefined;

async function recheck(server: ServerProfile): Promise<void> {
  let probe = await ensureConnectUrlResolved(server);
  // This may have joined a check that began on the old network.
  if (!probe.ok) probe = await ensureConnectUrlResolved(server);
  if (!probe.ok || isDevOfflineBrowseForced()) return;
  // Only good news: right after a change the network may still be coming up, and calling the
  // server away for that is left to the regular check.
  publishServerConnectionStatus(
    server.id,
    'online',
    useAuthStore.getState().activeServerId === server.id,
  );
}

export function recheckServersSoon(): void {
  clearTimeout(timer);
  timer = setTimeout(() => {
    if (isDevOfflineBrowseForced()) return;
    const { servers, activeServerId } = useAuthStore.getState();
    for (const server of servers) {
      // The others only when they are in use, i.e. were reached before.
      if (server.id !== activeServerId && !getCachedConnectBaseUrl(server.id)) continue;
      void recheck(server).catch(() => {});
    }
  }, SETTLE_MS);
}

/** Returns the cleanup. */
export function recheckServersOnReturn(): () => void {
  const onVisibility = () => {
    if (document.visibilityState === 'visible') recheckServersSoon();
  };
  document.addEventListener('visibilitychange', onVisibility);
  return () => document.removeEventListener('visibilitychange', onVisibility);
}
