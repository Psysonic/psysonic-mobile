import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

const mocks = vi.hoisted(() => ({
  resolve: vi.fn(),
  cached: vi.fn((_id: string): string | null => null),
  publish: vi.fn(),
  forcedOffline: false,
  state: {} as { activeServerId: string; servers: Array<Record<string, unknown>> },
}));
vi.mock('@/lib/server/serverEndpoint', () => ({
  ensureConnectUrlResolved: mocks.resolve,
  getCachedConnectBaseUrl: mocks.cached,
}));
vi.mock('@/lib/network/serverReachability', () => ({ publishServerConnectionStatus: mocks.publish }));
vi.mock('@/store/authStore', () => ({ useAuthStore: { getState: () => mocks.state } }));
vi.mock('@/store/devOfflineBrowseStore', () => ({ isDevOfflineBrowseForced: () => mocks.forcedOffline }));

import { recheckServersOnReturn, recheckServersSoon } from './serverRecheck';

const active = { id: 'a', url: 'http://192.168.0.10' };
const other = { id: 'b', url: 'http://192.168.0.11' };

describe('server recheck', () => {
  beforeEach(() => {
    vi.useFakeTimers();
    vi.clearAllMocks();
    mocks.forcedOffline = false;
    mocks.state = { activeServerId: 'a', servers: [active, other] };
    mocks.cached.mockImplementation(() => null);
    mocks.resolve.mockResolvedValue({ ok: true });
  });
  afterEach(() => { vi.useRealTimers(); });

  it('asks the active server once for a burst of network changes', async () => {
    recheckServersSoon();
    recheckServersSoon();
    await vi.advanceTimersByTimeAsync(1000);
    expect(mocks.resolve.mock.calls).toEqual([[active]]);
    expect(mocks.publish).toHaveBeenCalledWith('a', 'online', true);
  });

  it('asks the other servers in use as well', async () => {
    mocks.cached.mockImplementation(id => (id === 'b' ? 'http://192.168.0.11' : null));
    recheckServersSoon();
    await vi.advanceTimersByTimeAsync(1000);
    expect(mocks.resolve.mock.calls).toEqual([[active], [other]]);
    expect(mocks.publish).toHaveBeenCalledWith('b', 'online', false);
  });

  it('asks a second time when the first check ran into the change', async () => {
    mocks.resolve.mockResolvedValueOnce({ ok: false }).mockResolvedValueOnce({ ok: true });
    recheckServersSoon();
    await vi.advanceTimersByTimeAsync(1000);
    expect(mocks.resolve).toHaveBeenCalledTimes(2);
    expect(mocks.publish).toHaveBeenCalledWith('a', 'online', true);
  });

  it('never calls a server away', async () => {
    mocks.resolve.mockResolvedValue({ ok: false });
    recheckServersSoon();
    await vi.advanceTimersByTimeAsync(1000);
    expect(mocks.publish).not.toHaveBeenCalled();
  });

  it('stays quiet with "downloaded music only" on', async () => {
    mocks.forcedOffline = true;
    recheckServersSoon();
    await vi.advanceTimersByTimeAsync(1000);
    expect(mocks.resolve).not.toHaveBeenCalled();
  });

  it('checks when the app comes back to the front', async () => {
    const off = recheckServersOnReturn();
    document.dispatchEvent(new Event('visibilitychange'));
    await vi.advanceTimersByTimeAsync(1000);
    expect(mocks.resolve).toHaveBeenCalledTimes(1);
    off();
    document.dispatchEvent(new Event('visibilitychange'));
    await vi.advanceTimersByTimeAsync(1000);
    expect(mocks.resolve).toHaveBeenCalledTimes(1);
  });
});
