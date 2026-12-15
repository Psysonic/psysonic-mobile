import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

const { apiForServer, probe, dispatchScrobble } = vi.hoisted(() => ({
  apiForServer: vi.fn(), probe: vi.fn(), dispatchScrobble: vi.fn(async () => undefined),
}));
vi.mock('@/lib/api/subsonicClient', async importOriginal => ({
  ...await importOriginal<typeof import('@/lib/api/subsonicClient')>(),
  apiForServer,
}));
vi.mock('@/lib/server/serverEndpoint', async importOriginal => ({
  ...await importOriginal<typeof import('@/lib/server/serverEndpoint')>(),
  ensureConnectUrlResolved: probe,
}));
vi.mock('@/music-network', async importOriginal => ({
  ...await importOriginal<typeof import('@/music-network')>(),
  getMusicNetworkRuntimeOrNull: () => ({ dispatchScrobble }),
}));

import { usePrivateModeStore } from '@/features/privateMode';
import { useOwedServerPlaysStore } from '@/features/playback';
import { setActiveServerReachable } from '@/lib/network/activeServerReachability';
import { useAuthStore } from '@/store/authStore';
import { resetAllStores } from '@/test/helpers/storeReset';
import { installTvPlays, tvPlayed } from './tvPlays';

const NOW = 1_800_000_000_000;
const STARTED = NOW - 100_000;
const heard = {
  trackId: 't1', serverId: 'a', title: 'Song', artist: 'Band', album: 'Album', albumId: 'al1',
  duration: 200, startedAtMs: STARTED,
};
const sent = () => apiForServer.mock.calls
  .filter(([, endpoint]) => endpoint === 'scrobble.view')
  .map(([, , params]) => params);
const queued = () => useOwedServerPlaysStore.getState().plays;
const pass = (ms: number) => vi.advanceTimersByTimeAsync(ms);

describe('tvPlays', () => {
  let stop: () => void = () => {};

  beforeEach(async () => {
    vi.useFakeTimers();
    vi.setSystemTime(NOW);
    resetAllStores();
    usePrivateModeStore.setState({ active: false });
    apiForServer.mockReset().mockResolvedValue({});
    probe.mockReset().mockResolvedValue({ ok: true });
    dispatchScrobble.mockClear();
    useAuthStore.setState({
      servers: [{ id: 'a', name: 'A', url: 'http://a.test', username: 'user', password: 'p' }],
      activeServerId: 'a',
      isLoggedIn: true,
    });
    setActiveServerReachable(null);
    stop = installTvPlays();
    await pass(0);
  });

  afterEach(() => {
    stop();
    setActiveServerReachable(null);
    vi.useRealTimers();
  });

  it('reports a song to the server once, although nothing had checked the connection', async () => {
    expect(tvPlayed(heard)).toBe(true);
    await pass(0);
    expect(sent()).toEqual([{ id: 't1', submission: true, time: STARTED }]);
    await pass(5 * 60_000);
    expect(sent()).toHaveLength(1);
    expect(queued()).toEqual([]);
  });

  it('hands the song to the connected scrobbling services', () => {
    tvPlayed(heard);
    expect(dispatchScrobble).toHaveBeenCalledWith({
      title: 'Song', artist: 'Band', album: 'Album', duration: 200, timestamp: STARTED,
    });
  });

  it('keeps songs heard while the server is away and sends them once it is back', async () => {
    probe.mockResolvedValue({ ok: false, reason: 'unreachable' });
    tvPlayed(heard);
    tvPlayed({ ...heard, trackId: 't2', startedAtMs: STARTED + 1 });
    await pass(3 * 60_000);
    expect(sent()).toEqual([]);
    expect(queued()).toHaveLength(2);

    probe.mockResolvedValue({ ok: true });
    await pass(60_000);
    expect(sent().map(p => p.id)).toEqual(['t1', 't2']);
    expect(queued()).toEqual([]);
  });

  it('reports nothing in private mode', async () => {
    usePrivateModeStore.setState({ active: true });
    expect(tvPlayed(heard)).toBe(false);
    await pass(60_000);
    expect(sent()).toEqual([]);
    expect(dispatchScrobble).not.toHaveBeenCalled();
  });

  it('ignores a report without a song, a server or a start time', () => {
    expect(tvPlayed({ ...heard, trackId: '' })).toBe(false);
    expect(tvPlayed({ ...heard, serverId: undefined })).toBe(false);
    expect(tvPlayed({ ...heard, startedAtMs: 0 })).toBe(false);
  });

  it('leaves the server alone while no play is waiting', async () => {
    await pass(5 * 60_000);
    expect(probe).not.toHaveBeenCalled();
  });
});
