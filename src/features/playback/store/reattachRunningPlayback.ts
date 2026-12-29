/**
 * Mobile: a page that starts while the engine already plays. iOS ends the web process on its
 * own to save memory; the music goes on, but the new page took itself for paused: the button
 * showed Play, and the first tap started the song over. Here the page takes over what plays.
 */
import { audioEngineStatus } from '@/lib/api/audio';
import type { Track } from '@/lib/media/trackTypes';
import { useAuthStore } from '@/store/authStore';
import { getPlayGeneration, setIsAudioPaused } from '@/features/playback/store/engineState';
import { emitPlaybackProgress } from '@/features/playback/store/playbackProgress';
import { usePlayerStore } from '@/features/playback/store/playerStore';
import { markPlaybackActive } from '@/features/playback/store/queuePlaybackIdle';
import { getCachedTrack } from '@/features/playback/store/queueTrackResolver';
import { resolveQueueTrack } from '@/features/playback/store/queueTrackView';
import { queueItemRefMatchesTrack } from '@/features/playback/utils/playback/queueIdentity';

/** True once the page shows what the engine plays. False: nothing plays, or its song is not known (yet). */
export async function reattachRunningPlayback(): Promise<boolean> {
  const generation = getPlayGeneration();
  const status = await audioEngineStatus().catch(() => null);
  if (!status) return false;
  const { queueItems, queueIndex, currentTrack, currentRadio, isPlaying } = usePlayerStore.getState();
  // Something was started here meanwhile: that is the newer word.
  if (getPlayGeneration() !== generation || isPlaying || currentRadio) return false;

  // The song may have moved on while no page was there, so look from the last known place on.
  const playing = { id: status.trackId, serverId: status.serverId ?? undefined };
  const at = (index: number) => queueItemRefMatchesTrack(queueItems[index], playing);
  const order = queueItems.map((_, offset) => (Math.max(queueIndex, 0) + offset) % queueItems.length);
  const index = order.find(at);
  if (index === undefined) return false;
  const ref = queueItems[index];
  const known: Track | null = queueItemRefMatchesTrack(ref, currentTrack) ? currentTrack : null;
  if (!known && !getCachedTrack(ref)) return false;
  const track = resolveQueueTrack(ref, known ?? undefined);

  const currentTime = status.positionSecs ?? 0;
  const duration = status.durationSecs || track.duration;
  const progress = duration > 0 ? currentTime / duration : 0;
  setIsAudioPaused(status.paused);
  if (!status.paused) markPlaybackActive();
  emitPlaybackProgress({ currentTime, progress, buffered: 0 });
  usePlayerStore.setState({
    queueIndex: index,
    currentTrack: track,
    currentTime,
    progress,
    isPlaying: !status.paused,
    // The page before this one counted the play when it passed the mark.
    scrobbled: progress >= useAuthStore.getState().scrobbleThresholdPercent / 100,
  });
  return true;
}
