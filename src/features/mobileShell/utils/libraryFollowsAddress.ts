/**
 * The library sync runs natively with the address it was bound to, so after leaving the house
 * it went on asking the home address. This binds it again when a server's address changes.
 * Binding only replaces the session and stops a sync running on the old address; an unfinished
 * first sync then carries on where it was. A full sync is never started from here.
 */
import { bindIndexedServer, resumeInitialSyncIfIncomplete } from '@/lib/library/librarySession';
import { getCachedConnectBaseUrl, subscribeConnectCache } from '@/lib/server/serverEndpoint';
import { serverIndexKeyForProfile } from '@/lib/server/serverIndexKey';
import { useAuthStore } from '@/store/authStore';
import type { ServerProfile } from '@/store/authStoreTypes';
import { useLibraryIndexStore } from '@/store/libraryIndexStore';

/** Returns the cleanup. */
export function keepLibraryOnServerAddress(): () => void {
  /** Address the library of each server is bound to. The first one seen is the start's. */
  const bound = new Map<string, string>();

  const follow = async (server: ServerProfile, url: string, before: string) => {
    if ((await bindIndexedServer(server)) !== 'bound') {
      if (bound.get(server.id) === url) bound.set(server.id, before);
      return;
    }
    await resumeInitialSyncIfIncomplete(serverIndexKeyForProfile(server));
  };

  const check = () => {
    for (const server of useAuthStore.getState().servers) {
      const url = getCachedConnectBaseUrl(server.id);
      if (!url) continue;
      const before = bound.get(server.id);
      if (before === url) continue;
      if (before && !useLibraryIndexStore.getState().isIndexEnabled(server.id)) continue;
      bound.set(server.id, url);
      if (before) void follow(server, url, before).catch(() => {});
    }
  };

  check();
  return subscribeConnectCache(check);
}
