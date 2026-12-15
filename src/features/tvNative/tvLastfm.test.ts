import { invoke } from '@tauri-apps/api/core';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { setupMusicNetworkRuntime } from '@/app/musicNetworkBridge';
import { useAuthStore } from '@/store/authStore';
import { openExternalUrl } from '@/lib/api/externalLink';
import { TV_LASTFM_WAIT_MS, tvLastfmDisconnect, tvLastfmStart, tvLastfmState } from './tvLastfm';

vi.mock('@/lib/api/externalLink', () => ({ openExternalUrl: vi.fn() }));

type Params = [string, string][];
const methodOf = (args: unknown) => (args as { params: Params }).params.find(([k]) => k === 'method')?.[1];

describe('tvLastfm', () => {
  const invokeMock = vi.mocked(invoke);
  /** What Last.fm answers: no session until the phone has confirmed. */
  let confirmed = false;
  let reachable = true;
  let tokens = 0;

  beforeEach(() => {
    vi.useFakeTimers();
    setupMusicNetworkRuntime();
    useAuthStore.setState({ musicNetworkAccounts: [], enrichmentPrimaryId: null });
    confirmed = false;
    reachable = true;
    tokens = 0;
    invokeMock.mockReset();
    invokeMock.mockImplementation(async (_cmd, args) => {
      const method = methodOf(args);
      if (!reachable) throw new Error('offline');
      if (method === 'auth.getToken') return { token: `token-${++tokens}` };
      if (method === 'auth.getSession') {
        if (!confirmed) throw new Error('14 Unauthorized Token');
        return { session: { key: 'session-key', name: 'listener' } };
      }
      return {};
    });
  });
  afterEach(async () => {
    // A sign-in still waiting ends here, so the next test starts without one.
    reachable = true;
    confirmed = true;
    await vi.advanceTimersByTimeAsync(4000);
    vi.useRealTimers();
  });

  it('hands out the sign-in page for the QR code and opens no browser on the TV', async () => {
    const s = await tvLastfmStart();
    expect(s).toMatchObject({ connected: false, failed: false });
    expect(s.url).toMatch(/^https:\/\/www\.last\.fm\/api\/auth\/\?api_key=.+&token=token-1$/);
    expect(openExternalUrl).not.toHaveBeenCalled();
  });

  it('connects once the phone has confirmed and never hands the session key over', async () => {
    await tvLastfmStart();
    await vi.advanceTimersByTimeAsync(4000);
    expect(tvLastfmState().connected).toBe(false);
    confirmed = true;
    await vi.advanceTimersByTimeAsync(4000);
    expect(tvLastfmState()).toEqual({ connected: true, user: 'listener', reconnect: false, url: '', failed: false });
    expect(JSON.stringify(tvLastfmState())).not.toContain('session-key');
  });

  it('still connects when the phone confirms well after two minutes', async () => {
    await tvLastfmStart();
    await vi.advanceTimersByTimeAsync(10 * 60_000);
    expect(tvLastfmState().url).toContain('token-1');
    confirmed = true;
    await vi.advanceTimersByTimeAsync(4000);
    expect(tvLastfmState().connected).toBe(true);
  });

  it('shows the same code again instead of asking for a second one', async () => {
    const [a, b] = await Promise.all([tvLastfmStart(), tvLastfmStart()]);
    const c = await tvLastfmStart();
    expect(new Set([a.url, b.url, c.url]).size).toBe(1);
    expect(tokens).toBe(1);
  });

  it('gives a new code after the first one ran out', async () => {
    await tvLastfmStart();
    await vi.advanceTimersByTimeAsync(TV_LASTFM_WAIT_MS + 4000);
    expect(tvLastfmState()).toMatchObject({ url: '', failed: false });
    expect((await tvLastfmStart()).url).toContain('token-2');
  });

  it('says so when Last.fm does not answer, and a new try works', async () => {
    reachable = false;
    expect(await tvLastfmStart()).toMatchObject({ url: '', failed: true });
    reachable = true;
    expect(await tvLastfmStart()).toMatchObject({ failed: false, url: expect.stringContaining('token-1') });
  });

  it('disconnects', async () => {
    await tvLastfmStart();
    confirmed = true;
    await vi.advanceTimersByTimeAsync(4000);
    expect(tvLastfmDisconnect()).toEqual({ connected: false, user: '', reconnect: false, url: '', failed: false });
  });
});
