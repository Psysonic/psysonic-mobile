import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

vi.mock('@/lib/api/subsonic', () => ({
  pingWithCredentials: vi.fn(),
  pingWithCredentialsForProfile: vi.fn(),
}));

import { pingWithCredentialsForProfile } from '@/lib/api/subsonic';
import {
  ensureConnectUrlResolved,
  getCachedConnectBaseUrl,
  invalidateReachableEndpointCache,
} from '@/lib/server/serverEndpoint';
import type { ServerProfile } from '@/store/authStoreTypes';

const LAN = 'http://192.168.0.10';
const PUBLIC = 'https://music.example.com';
const profile: ServerProfile = {
  id: 'p1', name: 'Test', url: PUBLIC, alternateUrl: LAN, username: 'u', password: 'p',
};

const ok = { ok: true as const, type: 'navidrome', serverVersion: '0.55.0', openSubsonic: true };
const after = <T,>(ms: number, value: T) =>
  new Promise<T>(resolve => { setTimeout(() => resolve(value), ms); });

/** Answers per address: after how long, and whether well. */
function answers(plan: Record<string, { ms: number; ok: boolean }>) {
  vi.mocked(pingWithCredentialsForProfile).mockImplementation((_p, url) => {
    const { ms, ok: good } = plan[url]!;
    return after(ms, good ? ok : { ok: false as const });
  });
}
const pinged = () => vi.mocked(pingWithCredentialsForProfile).mock.calls.map(call => call[1]);

describe('two addresses on a phone', () => {
  beforeEach(() => {
    vi.useFakeTimers();
    vi.mocked(pingWithCredentialsForProfile).mockReset();
    invalidateReachableEndpointCache();
  });
  afterEach(() => { vi.useRealTimers(); });

  it('takes the public address soon when the LAN one hangs', async () => {
    answers({ [LAN]: { ms: 15000, ok: false }, [PUBLIC]: { ms: 200, ok: true } });
    const probe = ensureConnectUrlResolved(profile);
    await vi.advanceTimersByTimeAsync(1800);
    expect(getCachedConnectBaseUrl('p1')).toBe(PUBLIC);
    expect(await probe).toMatchObject({ ok: true, baseUrl: PUBLIC });
  });

  it('never asks the public address while the LAN one answers quickly', async () => {
    answers({ [LAN]: { ms: 100, ok: true }, [PUBLIC]: { ms: 10, ok: true } });
    const probe = ensureConnectUrlResolved(profile);
    await vi.advanceTimersByTimeAsync(100);
    expect(await probe).toMatchObject({ ok: true, baseUrl: LAN });
    await vi.advanceTimersByTimeAsync(10000);
    expect(pinged()).toEqual([LAN]);
  });

  it('goes back to the LAN address once it answers again', async () => {
    answers({ [LAN]: { ms: 15000, ok: false }, [PUBLIC]: { ms: 50, ok: true } });
    void ensureConnectUrlResolved(profile);
    await vi.advanceTimersByTimeAsync(20000);
    answers({ [LAN]: { ms: 50, ok: true }, [PUBLIC]: { ms: 50, ok: true } });
    void ensureConnectUrlResolved(profile);
    await vi.advanceTimersByTimeAsync(100);
    expect(getCachedConnectBaseUrl('p1')).toBe(LAN);
  });

  it('confirms the public address within two seconds while away', async () => {
    answers({ [LAN]: { ms: 15000, ok: false }, [PUBLIC]: { ms: 50, ok: true } });
    void ensureConnectUrlResolved(profile);
    await vi.advanceTimersByTimeAsync(20000);
    const settled = vi.fn();
    void ensureConnectUrlResolved(profile).then(settled);
    await vi.advanceTimersByTimeAsync(2000);
    expect(settled).toHaveBeenCalledWith(expect.objectContaining({ ok: true, baseUrl: PUBLIC }));
  });

  it('stops retrying the address that lost', async () => {
    answers({ [LAN]: { ms: 1600, ok: false }, [PUBLIC]: { ms: 50, ok: true } });
    void ensureConnectUrlResolved(profile);
    await vi.advanceTimersByTimeAsync(30000);
    expect(pinged()).toEqual([LAN, PUBLIC]);
  });

  it('is unreachable only after both addresses failed their retries', async () => {
    answers({ [LAN]: { ms: 10, ok: false }, [PUBLIC]: { ms: 10, ok: false } });
    const probe = ensureConnectUrlResolved(profile);
    await vi.advanceTimersByTimeAsync(10000);
    expect(await probe).toEqual({ ok: false, reason: 'unreachable' });
    expect(pinged().filter(url => url === LAN)).toHaveLength(3);
    expect(pinged().filter(url => url === PUBLIC)).toHaveLength(3);
  });
});
