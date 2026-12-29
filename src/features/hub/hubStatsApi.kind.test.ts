import { afterEach, expect, it, vi } from 'vitest';

afterEach(() => {
  vi.doUnmock('@/lib/util/platform');
  vi.resetModules();
  vi.unstubAllGlobals();
});

async function sentKind(isTv: boolean): Promise<string> {
  vi.resetModules();
  vi.doMock('@/lib/util/platform', async importOriginal => ({
    ...await importOriginal<typeof import('@/lib/util/platform')>(),
    IS_TV: isTv,
  }));
  const post = vi.fn(async (_url: string, _init: RequestInit) => ({ status: 200, json: async () => ({ epoch: 'e' }) }));
  vi.stubGlobal('fetch', post);
  const { hubStatsSend } = await import('./hubStatsApi');
  await hubStatsSend({ url: 'http://hub.test', token: 't' }, { id: 'd', name: 'D' }, 'e', []);
  return JSON.parse(String(post.mock.calls[0][1].body)).device.kind;
}

it('names a TV as one among the devices of the statistics', async () => {
  expect(await sentKind(true)).toBe('tv');
  expect(await sentKind(false)).toBe('desktop');
});
