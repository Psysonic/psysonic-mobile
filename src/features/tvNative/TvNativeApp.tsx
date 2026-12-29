import { useEffect } from 'react';
import { useAuthStore } from '@/store/authStore';
import { useLibraryIndexStore } from '@/store/libraryIndexStore';
import { useMigrationStore } from '@/store/migrationStore';
import { useMigrationOrchestrator } from '@/app/hooks/useMigrationOrchestrator';
import { bootstrapAllIndexedServers } from '@/lib/library/librarySession';
import { markStartupQueueSettled } from '@/features/playback';
import { useLibraryCoverBackfill } from '@/cover/useLibraryCoverBackfill';
import { dismissStartupSplash } from '@/app/startupSplash';
import { useHubStatsSync } from '@/features/hub';
import { installTvNativeBridge } from './tvNativeBridge';
import { TvLyricsHost } from './TvLyricsHost';
import { installTvAudioSync } from './tvAudioSettings';
import { installTvHubLink } from './tvHubLink';
import { installTvPlays } from './tvPlays';

/**
 * The web side of the Android TV build: no page, no player. The native TV screens own
 * playback and the queue, so nothing here listens to the engine or restores a queue (the
 * web side would otherwise start the next track when one ends). What stays is what the TV
 * screens build on: sign-in, the migrations and the library index with its covers.
 */
export default function TvNativeApp() {
  const activeServerId = useAuthStore(s => s.activeServerId);
  const serverIdsKey = useAuthStore(s => s.servers.map(srv => srv.id).join(','));
  const masterEnabled = useLibraryIndexStore(s => s.masterEnabled);
  const migrationReady = useMigrationStore(s => s.phase) === 'completed';

  useMigrationOrchestrator();
  // The TV's listens go to the hub when the user switched that on, as on the phone and desktop.
  useHubStatsSync();
  useEffect(() => {
    dismissStartupSplash();
    const stopBridge = installTvNativeBridge();
    // The engine takes the playback settings from here: the TV has no web player to do it.
    const stopAudioSync = installTvAudioSync();
    // The TV as a hub device once it is signed in to a hub (the app's hub client reads the web player).
    const stopHubLink = installTvHubLink();
    // Songs the server missed are sent once it can be reached.
    const stopPlays = installTvPlays();
    return () => {
      stopPlays();
      stopBridge();
      stopAudioSync();
      stopHubLink();
    };
  }, []);

  useEffect(() => {
    if (!migrationReady) return;
    void (async () => {
      try {
        await bootstrapAllIndexedServers();
      } finally {
        markStartupQueueSettled();
      }
    })();
  }, [activeServerId, serverIdsKey, masterEnabled, migrationReady]);

  useLibraryCoverBackfill(migrationReady);
  return <TvLyricsHost />;
}
