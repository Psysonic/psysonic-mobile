import { afterEach, beforeEach, expect, it, vi } from 'vitest';

const { probe, retry } = vi.hoisted(() => ({ probe: vi.fn(async () => ({ ok: true })), retry: vi.fn(async () => undefined) }));
vi.mock('@/lib/server/serverEndpoint', async importOriginal => ({
  ...await importOriginal<typeof import('@/lib/server/serverEndpoint')>(),
  ensureConnectUrlResolved: probe,
}));
vi.mock('@/features/playback', () => ({
  rememberPlayStats: vi.fn(),
  retryOwedServerPlays: retry,
  useOwedServerPlaysStore: { getState: () => ({ plays: [{}] }) },
}));

import { useDevOfflineBrowseStore } from '@/store/devOfflineBrowseStore';
import { sendOwedPlaysOnReturn } from './owedPlaysOnReturn';

let stop: () => void;
beforeEach(() => { stop = sendOwedPlaysOnReturn(); });
afterEach(() => {
  stop();
  useDevOfflineBrowseStore.setState({ forceOffline: false });
  vi.clearAllMocks();
});

const returnToApp = async () => {
  document.dispatchEvent(new Event('visibilitychange'));
  await new Promise(resolve => setTimeout(resolve, 0));
};

it('leaves the server alone while "downloaded music only" is on', async () => {
  useDevOfflineBrowseStore.setState({ forceOffline: true });
  await returnToApp();
  expect(probe).not.toHaveBeenCalled();
  expect(retry).not.toHaveBeenCalled();

  useDevOfflineBrowseStore.setState({ forceOffline: false });
  await returnToApp();
  expect(retry).toHaveBeenCalledTimes(1);
});
