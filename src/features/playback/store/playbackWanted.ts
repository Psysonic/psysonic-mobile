import { IS_MOBILE_SHELL } from '@/lib/util/platform';

/** The part of the player's state that is asked for; the store's own type would import this file in a circle. */
interface PlaybackWantedState {
  isPlaying: boolean;
  isPlaybackBuffering: boolean;
  currentTrack: object | null;
  currentRadio: object | null;
}

/**
 * Whether the listener wants music: it plays, or (on mobile) a song is on its way. `isPlaying`
 * turns true only with the first sound, and a dead spot can put that off for minutes. Until
 * then the button, the lock screen and the car offer Pause, which ends the wait.
 */
export function playbackWanted(state: PlaybackWantedState): boolean {
  return state.isPlaying
    || (IS_MOBILE_SHELL && state.isPlaybackBuffering && !state.currentRadio && state.currentTrack !== null);
}
