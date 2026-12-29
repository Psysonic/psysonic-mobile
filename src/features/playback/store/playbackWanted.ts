import type { PlayerState } from '@/features/playback/store/playerStoreTypes';
import { IS_MOBILE_SHELL } from '@/lib/util/platform';

/**
 * Whether the listener wants music: it plays, or (on mobile) a song is on its way. `isPlaying`
 * turns true only with the first sound, and a dead spot can put that off for minutes. Until
 * then the button, the lock screen and the car offer Pause, which ends the wait.
 */
export function playbackWanted(
  state: Pick<PlayerState, 'isPlaying' | 'isPlaybackBuffering' | 'currentTrack' | 'currentRadio'>,
): boolean {
  return state.isPlaying
    || (IS_MOBILE_SHELL && state.isPlaybackBuffering && !state.currentRadio && state.currentTrack !== null);
}
