import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

const { apiForServer, probe } = vi.hoisted(() => ({ apiForServer: vi.fn(), probe: vi.fn() }));
vi.mock('@/lib/api/subsonicClient', async importOriginal => ({
  ...await importOriginal<typeof import('@/lib/api/subsonicClient')>(),
  apiForServer,
}));
vi.mock('@/lib/server/serverEndpoint', async importOriginal => ({
  ...await importOriginal<typeof import('@/lib/server/serverEndpoint')>(),
  ensureConnectUrlResolved: probe,
}));

import { setupOwedServerPlays } from '@/features/playback/store/owedServerPlays';
import { useOwedServerPlaysStore, type OwedServerPlay } from '@/features/playback/store/owedServerPlaysStore';
import { submitTrackScrobble } from '@/features/playback/store/submitTrackScrobble';
import { setActiveServerReachable } from '@/lib/network/activeServerReachability';
import { useAuthStore } from '@/store/authStore';
import { useDevOfflineBrowseStore } from '@/store/devOfflineBrowseStore';
import { makeTrack } from '@/test/helpers/factories';
import { resetAllStores } from '@/test/helpers/storeReset';
import { applyCarHandover } from '@/features/mobileShell/android/androidAutoSnapshot';
import { sendOwedPlaysOnReturn } from './owedPlaysOnReturn';

const NOW = 1_800_000_000_000;
const HOUR = 60 * 60_000;

const settle = () => vi.advanceTimersByTimeAsync(0);
const queued = () => useOwedServerPlaysStore.getState().plays;
const sent = () => apiForServer.mock.calls
  .filter(([, endpoint]) => endpoint === 'scrobble.view')
  .map(([, , params]) => params);

async function show(state: 'visible' | 'hidden'): Promise<void> {
  vi.spyOn(document, 'visibilityState', 'get').mockReturnValue(state);
  document.dispatchEvent(new Event('visibilitychange'));
  await settle();
}

const owed = (over: Partial<OwedServerPlay> = {}): OwedServerPlay => ({
  serverId: 'a', username: 'user', trackId: 't1', playedAt: NOW - HOUR,
  uncertain: false, refusals: 0, attempts: 0, nextAttemptAt: 0, ...over,
});

describe('sendOwedPlaysOnReturn', () => {
  let stop: () => void = () => {};

  beforeEach(() => {
    vi.useFakeTimers();
    vi.setSystemTime(NOW);
    resetAllStores();
    useDevOfflineBrowseStore.setState({ forceOffline: false });
    apiForServer.mockReset().mockResolvedValue({});
    probe.mockReset().mockResolvedValue({ ok: true });
    useAuthStore.setState({
      servers: [{ id: 'a', name: 'A', url: 'http://a.test', username: 'user', password: 'p' }],
      activeServerId: 'a',
      isLoggedIn: true,
    });
    setActiveServerReachable(false);
    stop = sendOwedPlaysOnReturn();
  });

  afterEach(() => {
    stop();
    setActiveServerReachable(null);
    vi.restoreAllMocks();
    vi.useRealTimers();
  });

  it('sends a play heard offline on return, although the app still thinks the server is away', async () => {
    submitTrackScrobble(makeTrack({ id: 't1', serverId: 'a' }), 'a', NOW - HOUR);
    await settle();
    expect(sent()).toEqual([]);

    await show('hidden');
    expect(probe).not.toHaveBeenCalled();
    await show('visible');

    expect(sent()).toEqual([{ id: 't1', submission: true, time: NOW - HOUR }]);
    expect(queued()).toEqual([]);
  });

  it('keeps songs the car played with the app closed until the server answers', async () => {
    // Handed over at app start, before the first connection check is done.
    setActiveServerReachable(null);
    applyCarHandover({
      tracks: [], index: 0, positionSecs: 0, playing: false,
      played: [{ track: makeTrack({ id: 't1', serverId: 'a' }), startedAtMs: NOW - HOUR }],
    });
    await settle();
    expect(sent()).toEqual([]);

    await show('visible');
    expect(sent()).toEqual([{ id: 't1', submission: true, time: NOW - HOUR }]);
  });

  it('does not wait out a long backoff', async () => {
    setActiveServerReachable(true);
    useOwedServerPlaysStore.setState({ plays: [owed({ attempts: 9, nextAttemptAt: NOW + HOUR })] });
    await show('visible');
    expect(sent()).toHaveLength(1);
  });

  it('sends once when the connection trigger fires for the same return', async () => {
    const stopShared = setupOwedServerPlays();
    useOwedServerPlaysStore.setState({ plays: [owed()] });
    await show('visible');
    expect(sent()).toHaveLength(1);
    stopShared();
  });

  it('keeps the play while the server cannot be reached', async () => {
    probe.mockResolvedValue({ ok: false, reason: 'unreachable' });
    useOwedServerPlaysStore.setState({ plays: [owed()] });
    await show('visible');
    expect(sent()).toEqual([]);
    expect(queued()).toHaveLength(1);
  });

  it('asks the server for nothing when no play is waiting', async () => {
    await show('visible');
    expect(probe).not.toHaveBeenCalled();
  });

  it('stops listening after cleanup', async () => {
    stop();
    useOwedServerPlaysStore.setState({ plays: [owed()] });
    await show('visible');
    expect(sent()).toEqual([]);
  });
});
