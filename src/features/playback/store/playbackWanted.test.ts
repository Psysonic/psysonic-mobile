import { beforeEach, describe, expect, it, vi } from 'vitest';

const audio = vi.hoisted(() => ({ pause: vi.fn(async () => {}), resume: vi.fn(async () => {}) }));
vi.mock('@/lib/util/platform', async importOriginal => ({ ...(await importOriginal<object>()), IS_MOBILE_SHELL: true }));
vi.mock('@/lib/api/audio', async importOriginal => ({
  ...(await importOriginal<object>()), audioPause: audio.pause, audioResume: audio.resume,
}));

import { executeRuntimeAction } from '@/config/shortcutActions';
import { makeTrack } from '@/test/helpers/factories';
import { resetAllStores } from '@/test/helpers/storeReset';
import { handleAudioProgress } from './audioEventHandlers';
import { playbackWanted } from './playbackWanted';
import { usePlayerStore } from './playerStore';
import { setSeekFallbackVisualTarget } from './seekFallbackState';

const act = (name: 'play' | 'pause') => executeRuntimeAction(name, { navigate: () => {}, previewPolicy: 'ignore' });

describe('a song that waits for the network', () => {
  beforeEach(() => {
    resetAllStores();
    audio.pause.mockClear();
    audio.resume.mockClear();
    usePlayerStore.setState({ currentTrack: makeTrack(), isPlaying: false, isPlaybackBuffering: true });
  });

  it('counts as wanted, and Pause from the car ends the wait', () => {
    expect(playbackWanted(usePlayerStore.getState())).toBe(true);
    act('pause');
    expect(audio.pause).toHaveBeenCalledOnce();
    expect(playbackWanted(usePlayerStore.getState())).toBe(false);
  });

  it('is paused by the play button too', () => {
    usePlayerStore.getState().togglePlay();
    expect(audio.pause).toHaveBeenCalledOnce();
    expect(playbackWanted(usePlayerStore.getState())).toBe(false);
  });

  it('is not started over by another Play', () => {
    act('play');
    expect(audio.resume).not.toHaveBeenCalled();
    expect(usePlayerStore.getState().isPlaybackBuffering).toBe(true);
  });
});

it('a song that loads paused at the start of the app is not wanted', () => {
  resetAllStores();
  const track = makeTrack({ duration: 240 });
  usePlayerStore.setState({ currentTrack: track, isPlaying: false, isPlaybackBuffering: false });
  setSeekFallbackVisualTarget({ trackId: track.id, seconds: 208, setAtMs: Date.now() });
  handleAudioProgress(0, 240, true);
  expect(playbackWanted(usePlayerStore.getState())).toBe(false);
});
