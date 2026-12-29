import { audioPreload } from '@/lib/api/audio';
import { analysisTrackRef } from '@/features/playback/store/analysisTrackRef';
import {
  getBytePreloadingId,
  setBytePreloadingRequest,
} from '@/features/playback/store/gaplessPreloadState';
import { refreshLoudnessForTrack } from '@/features/playback/store/loudnessRefresh';
import { usePlayerStore } from '@/features/playback/store/playerStore';
import { resolveQueueTrack } from '@/features/playback/store/queueTrackView';
import { nextQueueRefForTransition } from '@/features/playback/utils/playback/autodjAutoAdvance';
import { playbackCacheKeyForRef } from '@/features/playback/utils/playback/playbackServer';
import { queueItemIdentityKey } from '@/features/playback/utils/playback/queueIdentity';
import {
  localPlaybackOriginalVerifiedForUrl,
  resolvePlaybackUrlForTrack,
} from '@/features/playback/utils/playback/resolvePlaybackUrl';
import { useAuthStore } from '@/store/authStore';
import { IS_MOBILE_SHELL } from '@/lib/util/platform';

/**
 * Phones: names the next song to the engine as soon as the current one plays, with gapless and
 * crossfade off too. The engine decides when it loads: once the current song is there, and on a
 * quick line shortly before its turn. Otherwise the next song on a slow line would only begin to
 * load when it should sound. See MOBILE.md "Deliberate differences".
 */
export function maybePhonePreload(): void {
  if (!IS_MOBILE_SHELL || useAuthStore.getState().hotCacheEnabled) return;
  const { currentTrack, currentRadio, isPlaying, queueItems, queueIndex, repeatMode } =
    usePlayerStore.getState();
  if (!currentTrack || currentRadio || !isPlaying || repeatMode === 'one') return;
  const nextRef = nextQueueRefForTransition(queueItems, queueIndex, repeatMode);
  const next = nextRef ? resolveQueueTrack(nextRef) : null;
  if (!nextRef || !next) return;
  const identity = queueItemIdentityKey(nextRef);
  if (identity === getBytePreloadingId()) return;
  const serverId = playbackCacheKeyForRef(nextRef);
  const url = resolvePlaybackUrlForTrack(next, serverId);
  if (url.startsWith('psysonic-local://')) return;
  setBytePreloadingRequest(identity, url);
  // Loudness cache only, as in the crossfade preload: the waveform shown belongs to the current song.
  void refreshLoudnessForTrack(analysisTrackRef(next.id, serverId), { syncPlayingEngine: false });
  audioPreload({
    url,
    durationHint: next.duration,
    analysisTrackId: next.id,
    serverId: serverId || null,
    localOriginalVerified: localPlaybackOriginalVerifiedForUrl(next.id, serverId, url),
  }).catch(() => {});
}
