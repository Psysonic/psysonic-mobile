import { beforeEach, describe, expect, it, vi } from 'vitest';

const { record, ready } = vi.hoisted(() => ({ record: vi.fn(), ready: vi.fn() }));
vi.mock('@/lib/api/library', async importOriginal => ({
  ...await importOriginal<typeof import('@/lib/api/library')>(),
  libraryRecordPlaySession: record,
}));
vi.mock('@/lib/library/libraryReady', async importOriginal => ({
  ...await importOriginal<typeof import('@/lib/library/libraryReady')>(),
  libraryIsReady: ready,
}));

import { onPlaySessionRecorded } from '@/features/playback';
import { usePrivateModeStore } from '@/features/privateMode';
import { useLibraryIndexStore } from '@/store/libraryIndexStore';
import { resetAllStores } from '@/test/helpers/storeReset';
import { tvListened } from './tvListens';

const heard = {
  serverId: 'a', trackId: 't1', startedAtMs: 1_800_000_000_000, listenedSec: 42.5,
  positionMaxSec: 43, durationSec: 200, reason: 'skip',
};

describe('tvListens', () => {
  beforeEach(() => {
    resetAllStores();
    usePrivateModeStore.setState({ active: false });
    useLibraryIndexStore.setState({ masterEnabled: true });
    record.mockReset().mockResolvedValue(undefined);
    ready.mockReset().mockResolvedValue(true);
  });

  it('records a listen where the phone and desktop record theirs, and says so', async () => {
    const recorded = vi.fn();
    const stop = onPlaySessionRecorded(recorded);
    expect(await tvListened(heard)).toBe(true);
    stop();
    expect(record).toHaveBeenCalledExactlyOnceWith({
      serverId: 'a', trackId: 't1', startedAtMs: 1_800_000_000_000, listenedSec: 42.5,
      positionMaxSec: 43, endReason: 'skip', durationSecHint: 200,
    });
    expect(recorded).toHaveBeenCalledExactlyOnceWith({ serverId: 'a', trackId: 't1', startedAtMs: 1_800_000_000_000 });
  });

  it('records nothing in private mode', async () => {
    usePrivateModeStore.setState({ active: true });
    expect(await tvListened(heard)).toBe(false);
    expect(record).not.toHaveBeenCalled();
  });

  it('records nothing without the library index', async () => {
    ready.mockResolvedValue(false);
    expect(await tvListened(heard)).toBe(false);
    expect(record).not.toHaveBeenCalled();
  });

  it('sends nothing on when the listen could not be stored', async () => {
    record.mockRejectedValue(new Error('no such track'));
    const recorded = vi.fn();
    const stop = onPlaySessionRecorded(recorded);
    expect(await tvListened(heard)).toBe(false);
    stop();
    expect(recorded).not.toHaveBeenCalled();
  });

  it('ignores a listen without a song, a start or a known end', async () => {
    expect(await tvListened({ ...heard, trackId: '' })).toBe(false);
    expect(await tvListened({ ...heard, startedAtMs: 0 })).toBe(false);
    expect(await tvListened({ ...heard, reason: 'other' })).toBe(false);
    expect(record).not.toHaveBeenCalled();
  });
});
