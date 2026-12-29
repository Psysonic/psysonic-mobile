import { emitPlaySessionRecorded } from '@/features/playback';
import { isPrivateModeActive } from '@/features/privateMode';
import { libraryRecordPlaySession, type PlaySessionEndReason } from '@/lib/api/library';
import { libraryIsReady } from '@/lib/library/libraryReady';
import { useLibraryIndexStore } from '@/store/libraryIndexStore';

/**
 * Android TV build only: the listens of this TV, stored in the library database like those of
 * the phone and desktop (`playListenSession`), under the same conditions. The native player
 * measures them (`TvListen`), because the web player plays nothing here. From the database the
 * hub's sync takes them (`hubStatsSync`), also after a restart.
 */

type Args = Record<string, unknown>;

const END_REASONS: readonly string[] = ['ended', 'skip', 'stop', 'switch', 'close'] satisfies PlaySessionEndReason[];

const text = (value: unknown): string => (typeof value === 'string' ? value : '');
const num = (value: unknown): number => (Number.isFinite(Number(value)) ? Number(value) : 0);

/** One finished listen. True once it is stored. */
export async function tvListened(args: Args): Promise<boolean> {
  const serverId = text(args.serverId);
  const trackId = text(args.trackId);
  const startedAtMs = num(args.startedAtMs);
  const reason = text(args.reason);
  const durationSec = Math.round(num(args.durationSec));
  if (!serverId || !trackId || startedAtMs <= 0 || !END_REASONS.includes(reason)) return false;
  if (isPrivateModeActive() || !useLibraryIndexStore.getState().isIndexEnabled(serverId)) return false;
  if (!await libraryIsReady(serverId)) return false;
  try {
    await libraryRecordPlaySession({
      serverId,
      trackId,
      startedAtMs,
      listenedSec: num(args.listenedSec),
      positionMaxSec: num(args.positionMaxSec),
      endReason: reason as PlaySessionEndReason,
      durationSecHint: durationSec > 0 ? durationSec : undefined,
    });
  } catch {
    // The library does not know the song (yet), as on the phone.
    return false;
  }
  emitPlaySessionRecorded({ serverId, trackId, startedAtMs });
  return true;
}
