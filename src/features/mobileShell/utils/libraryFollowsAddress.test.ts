import { beforeEach, describe, expect, it, vi } from 'vitest';

const mocks = vi.hoisted(() => ({
  urls: {} as Record<string, string | null>,
  changed: undefined as (() => void) | undefined,
  bind: vi.fn(),
  resume: vi.fn(),
  bootstrap: vi.fn(),
  indexed: true,
  servers: [{ id: 'a', url: 'http://192.168.0.10' }],
}));
vi.mock('@/lib/server/serverEndpoint', () => ({
  getCachedConnectBaseUrl: (id: string) => mocks.urls[id] ?? null,
  subscribeConnectCache: (cb: () => void) => {
    mocks.changed = cb;
    return () => { mocks.changed = undefined; };
  },
}));
vi.mock('@/lib/library/librarySession', () => ({
  bindIndexedServer: mocks.bind,
  bootstrapIndexedServer: mocks.bootstrap,
  resumeInitialSyncIfIncomplete: mocks.resume,
}));
vi.mock('@/lib/server/serverIndexKey', () => ({ serverIndexKeyForProfile: () => 'key-a' }));
vi.mock('@/store/authStore', () => ({ useAuthStore: { getState: () => ({ servers: mocks.servers }) } }));
vi.mock('@/store/libraryIndexStore', () => ({
  useLibraryIndexStore: { getState: () => ({ isIndexEnabled: () => mocks.indexed }) },
}));

import { keepLibraryOnServerAddress } from './libraryFollowsAddress';

const flip = async (url: string | null) => {
  mocks.urls.a = url;
  mocks.changed?.();
  await new Promise(resolve => { setTimeout(resolve, 0); });
};

describe('library sync follows the address', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    mocks.urls = { a: 'http://192.168.0.10' };
    mocks.indexed = true;
    mocks.bind.mockResolvedValue('bound');
    mocks.resume.mockResolvedValue(undefined);
  });

  it('binds again on another address and carries on with an unfinished first sync', async () => {
    const off = keepLibraryOnServerAddress();
    await flip('https://music.example.com');
    expect(mocks.bind.mock.calls).toEqual([[mocks.servers[0]]]);
    expect(mocks.resume).toHaveBeenCalledWith('key-a');
    // `bootstrapIndexedServer` could queue a full sync; a changed address must not.
    expect(mocks.bootstrap).not.toHaveBeenCalled();
    off();
    expect(mocks.changed).toBeUndefined();
  });

  it('leaves the library alone while the address is only dropped and found again', async () => {
    const off = keepLibraryOnServerAddress();
    await flip(null);
    await flip('http://192.168.0.10');
    expect(mocks.bind).not.toHaveBeenCalled();
    off();
  });

  it('tries again with the next change after a failed bind', async () => {
    const off = keepLibraryOnServerAddress();
    mocks.bind.mockResolvedValueOnce('offline');
    await flip('https://music.example.com');
    expect(mocks.resume).not.toHaveBeenCalled();
    await flip('https://music.example.com');
    expect(mocks.bind).toHaveBeenCalledTimes(2);
    off();
  });

  it('ignores servers without a library index', async () => {
    mocks.indexed = false;
    const off = keepLibraryOnServerAddress();
    await flip('https://music.example.com');
    expect(mocks.bind).not.toHaveBeenCalled();
    off();
  });
});
