import { beforeEach, describe, expect, it, vi } from 'vitest';
import type { AudioEngineStatus } from '@/generated/bindings';

const engine = vi.hoisted(() => ({ status: vi.fn() }));
vi.mock('@/lib/api/audio', async importOriginal => ({
  ...(await importOriginal<object>()), audioEngineStatus: engine.status,
}));

import { makeTrack } from '@/test/helpers/factories';
import { resetAllStores } from '@/test/helpers/storeReset';
import { _resetEngineStateForTest, bumpPlayGeneration, getIsAudioPaused } from './engineState';
import { getPlaybackProgressSnapshot } from './playbackProgress';
import { usePlayerStore } from './playerStore';
import { _resetQueueResolverForTest } from './queueTrackResolver';
import { reattachRunningPlayback } from './reattachRunningPlayback';

const status = (over: Partial<AudioEngineStatus> = {}): AudioEngineStatus => ({
  trackId: 'one', serverId: 's', paused: false, positionSecs: 30, durationSecs: 200, ...over,
});

beforeEach(() => {
  resetAllStores();
  _resetEngineStateForTest();
  _resetQueueResolverForTest();
  usePlayerStore.setState({
    queueItems: ['one', 'two', 'one'].map(trackId => ({ serverId: 's', trackId })),
    queueIndex: 0,
    currentTrack: makeTrack({ id: 'one', serverId: 's', duration: 200 }),
    isPlaying: false,
  });
});

describe('a page that starts while the music plays', () => {
  it('shows the song as playing, at its place', async () => {
    engine.status.mockResolvedValue(status());
    expect(await reattachRunningPlayback()).toBe(true);
    expect(usePlayerStore.getState()).toMatchObject({ isPlaying: true, queueIndex: 0, currentTime: 30, scrobbled: false });
    expect(getPlaybackProgressSnapshot().currentTime).toBe(30);
    expect(getIsAudioPaused()).toBe(false);
  });

  it('keeps a paused song paused, so Play goes on instead of starting over', async () => {
    engine.status.mockResolvedValue(status({ paused: true }));
    expect(await reattachRunningPlayback()).toBe(true);
    expect(usePlayerStore.getState().isPlaying).toBe(false);
    expect(getIsAudioPaused()).toBe(true);
  });

  it('does not count a play the page before it has counted', async () => {
    engine.status.mockResolvedValue(status({ positionSecs: 190 }));
    await reattachRunningPlayback();
    expect(usePlayerStore.getState().scrobbled).toBe(true);
  });

  it('finds a repeated song from the last known place on', async () => {
    usePlayerStore.setState({ queueIndex: 1, currentTrack: makeTrack({ id: 'one', serverId: 's' }) });
    engine.status.mockResolvedValue(status());
    await reattachRunningPlayback();
    expect(usePlayerStore.getState().queueIndex).toBe(2);
  });

  it('waits for the title of a song the engine moved on to', async () => {
    engine.status.mockResolvedValue(status({ trackId: 'two' }));
    expect(await reattachRunningPlayback()).toBe(false);
    expect(usePlayerStore.getState()).toMatchObject({ isPlaying: false, queueIndex: 0 });
  });

  it('leaves everything alone when nothing plays or a song was started meanwhile', async () => {
    engine.status.mockResolvedValue(null);
    expect(await reattachRunningPlayback()).toBe(false);
    engine.status.mockImplementation(async () => { bumpPlayGeneration(); return status(); });
    expect(await reattachRunningPlayback()).toBe(false);
    expect(usePlayerStore.getState().isPlaying).toBe(false);
  });
});
