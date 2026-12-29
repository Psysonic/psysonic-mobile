import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

const playback = vi.hoisted(() => ({
  preparePausedRestoreOnStartup: vi.fn(),
  submitTrackScrobble: vi.fn(),
}));
vi.mock('@/features/playback', async importOriginal => ({
  ...(await importOriginal<object>()),
  ...playback,
  playbackCacheKeyForTrack: () => 'srv',
}));

import { usePlayerStore } from '@/features/playback/store/playerStore';
import { emitPlaybackProgress } from '@/features/playback/store/playbackProgress';
import { makeTrack } from '@/test/helpers/factories';
import { resetAllStores } from '@/test/helpers/storeReset';
import { takeOverCarPlayer } from './androidAutoHandover';

const tracks = [makeTrack({ id: 't1', serverId: 'srv' }), makeTrack({ id: 't2', serverId: 'srv' })];
const progress = (currentTime: number, buffering = false) =>
  emitPlaybackProgress({ currentTime, progress: 0, buffered: 0, buffering });

describe('taking the car player over', () => {
  const finish = vi.fn();
  const pause = vi.fn();
  const playTrack = vi.fn();
  const resume = vi.fn();
  const playRadio = vi.fn();
  const offer = (handover: object) => {
    (window as unknown as { PsysonicAndroidMedia?: object }).PsysonicAndroidMedia = {
      takeCarPlayer: () => JSON.stringify(handover),
      finishCarHandover: finish,
    };
  };

  beforeEach(() => {
    vi.useFakeTimers();
    vi.clearAllMocks();
    resetAllStores();
    progress(0);
    usePlayerStore.setState({ playTrack, resume, playRadio, pause, isPlaying: false } as never);
  });
  afterEach(() => {
    vi.useRealTimers();
    delete (window as unknown as { PsysonicAndroidMedia?: object }).PsysonicAndroidMedia;
  });

  it('lets the car player go only once the app is heard', async () => {
    offer({ tracks, index: 1, positionSecs: 42, playing: true, played: [] });
    takeOverCarPlayer();
    expect(resume).toHaveBeenCalled();
    usePlayerStore.setState({ isPlaying: true, currentTrack: tracks[1] } as never);
    progress(42, true);
    await vi.advanceTimersByTimeAsync(2000);
    expect(finish).not.toHaveBeenCalled();
    progress(42);
    progress(42.5);
    await vi.advanceTimersByTimeAsync(0);
    expect(finish.mock.calls).toEqual([[true]]);
  });

  it('gives the music back when the app does not get it going', async () => {
    offer({ tracks, index: 0, positionSecs: 0, playing: true, played: [] });
    takeOverCarPlayer();
    await vi.advanceTimersByTimeAsync(15000);
    expect(pause).toHaveBeenCalled();
    expect(finish.mock.calls).toEqual([[false]]);
  });

  it('lets a paused car player go right away', () => {
    offer({ tracks, index: 0, positionSecs: 3, playing: false, played: [] });
    takeOverCarPlayer();
    expect(playTrack).not.toHaveBeenCalled();
    expect(finish.mock.calls).toEqual([[true]]);
  });

  it('carries on with the radio station the car played', async () => {
    offer({
      tracks: [], index: 0, positionSecs: 0, playing: true, played: [],
      station: { id: 's', name: 'Station', url: 'https://radio/s' },
    });
    takeOverCarPlayer();
    const station = { id: 's', name: 'Station', streamUrl: 'https://radio/s' };
    expect(playRadio).toHaveBeenCalledWith(station);
    usePlayerStore.setState({ isPlaying: true, currentRadio: station } as never);
    await vi.advanceTimersByTimeAsync(0);
    expect(finish.mock.calls).toEqual([[true]]);
  });

  it('does nothing without a car player', () => {
    (window as unknown as { PsysonicAndroidMedia?: object }).PsysonicAndroidMedia = {
      takeCarPlayer: () => '', finishCarHandover: finish,
    };
    takeOverCarPlayer();
    expect(finish).not.toHaveBeenCalled();
  });
});
