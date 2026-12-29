import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

vi.mock('@/lib/util/platform', async importOriginal => ({ ...(await importOriginal<object>()), IS_ANDROID: true }));
vi.mock('@tauri-apps/api/event', () => ({ emit: vi.fn() }));

import { usePlaybackAlternativeStore } from '@/features/playback/store/playbackAlternativeStore';
import { usePlayerStore } from '@/features/playback/store/playerStore';
import { RADIO_STARTING_EVENT } from '@/features/playback/store/radioPlayer';
import { makeTrack } from '@/test/helpers/factories';
import { resetAllStores } from '@/test/helpers/storeReset';
import { installAndroidMediaCommands } from './androidMedia';

const station = { id: 'r1', name: 'Jazz', streamUrl: 'https://x' };

describe('a song that cannot be played', () => {
  it('is named to the native side, which shows it in the car', () => {
    const setPlaybackError = vi.fn();
    window.PsysonicAndroidMedia = { setMetadata: vi.fn(), setPlayback: vi.fn(), setPlaybackError } as never;
    const stop = installAndroidMediaCommands();
    usePlaybackAlternativeStore.setState({ failure: { key: 'k', track: makeTrack({ title: 'Song' }) } as never });
    usePlaybackAlternativeStore.setState({ status: 'ready' });
    expect(setPlaybackError).toHaveBeenCalledTimes(1);
    expect(setPlaybackError.mock.calls[0][0]).toContain('Song');
    usePlaybackAlternativeStore.getState().close();
    expect(setPlaybackError).toHaveBeenCalledTimes(1);
    stop();
    delete window.PsysonicAndroidMedia;
  });
});

describe('radio state for the native media session', () => {
  let setRadio: ReturnType<typeof vi.fn>;
  let stop: () => void;

  beforeEach(() => {
    resetAllStores();
    setRadio = vi.fn();
    window.PsysonicAndroidMedia = { setMetadata: vi.fn(), setPlayback: vi.fn(), setRadio } as never;
    stop = installAndroidMediaCommands();
  });
  afterEach(() => {
    stop();
    delete window.PsysonicAndroidMedia;
  });

  it('reports radio as soon as a station starts, before the store knows the station', () => {
    expect(setRadio).toHaveBeenLastCalledWith(false);
    window.dispatchEvent(new Event(RADIO_STARTING_EVENT));
    expect(setRadio).toHaveBeenLastCalledWith(true);
    // Other updates while the stream starts do not undo it.
    usePlayerStore.setState({ progress: 0.1, isPlaying: true });
    expect(setRadio).toHaveBeenLastCalledWith(true);
    usePlayerStore.setState({ currentRadio: station });
    expect(setRadio).toHaveBeenLastCalledWith(true);
  });

  it('reports the end of the radio when a song takes over or the start fails', () => {
    window.dispatchEvent(new Event(RADIO_STARTING_EVENT));
    usePlayerStore.setState({ currentRadio: station, isPlaying: true });
    usePlayerStore.setState({ currentRadio: null });
    expect(setRadio).toHaveBeenLastCalledWith(false);

    window.dispatchEvent(new Event(RADIO_STARTING_EVENT));
    usePlayerStore.setState({ isPlaying: false, currentRadio: null });
    expect(setRadio).toHaveBeenLastCalledWith(false);
  });

  it('lets go of a starting station when a song is picked before the stream comes', () => {
    window.dispatchEvent(new Event(RADIO_STARTING_EVENT));
    expect(setRadio).toHaveBeenLastCalledWith(true);
    usePlayerStore.setState({ currentTrack: makeTrack({ id: 's1' }), isPlaying: true });
    expect(setRadio).toHaveBeenLastCalledWith(false);
  });

  it('lets go of a station start that fails while paused', () => {
    vi.useFakeTimers();
    try {
      window.dispatchEvent(new Event(RADIO_STARTING_EVENT));
      // The failed start writes the state it started from: nothing for the store to compare.
      usePlayerStore.setState({ isPlaying: false, currentRadio: null });
      expect(setRadio).toHaveBeenLastCalledWith(true);
      vi.advanceTimersByTime(15000);
      expect(setRadio).toHaveBeenLastCalledWith(false);
      // A later song keeps the flag down.
      usePlayerStore.setState({ currentTrack: makeTrack({ id: 's2' }), isPlaying: true });
      expect(setRadio).toHaveBeenLastCalledWith(false);
    } finally {
      vi.useRealTimers();
    }
  });
});
