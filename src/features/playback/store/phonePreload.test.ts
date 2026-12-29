import { beforeEach, describe, expect, it, vi } from 'vitest';

const platform = vi.hoisted(() => ({ mobile: true }));
vi.mock('@/lib/util/platform', async importOriginal => ({
  ...(await importOriginal<typeof import('@/lib/util/platform')>()),
  get IS_MOBILE_SHELL() { return platform.mobile; },
}));
const { audioPreload } = vi.hoisted(() => ({ audioPreload: vi.fn(async () => {}) }));
vi.mock('@/lib/api/audio', async importOriginal => ({
  ...(await importOriginal<typeof import('@/lib/api/audio')>()),
  audioPreload,
}));
vi.mock('@/features/playback/store/loudnessRefresh', () => ({ refreshLoudnessForTrack: vi.fn() }));
vi.mock('@/features/playback/utils/playback/resolvePlaybackUrl', async importOriginal => ({
  ...(await importOriginal<typeof import('@/features/playback/utils/playback/resolvePlaybackUrl')>()),
  resolvePlaybackUrlForTrack: (track: { id: string }) => `https://example.test/${track.id}`,
}));

import { maybePhonePreload } from '@/features/playback/store/phonePreload';
import { _resetGaplessPreloadStateForTest } from '@/features/playback/store/gaplessPreloadState';
import { usePlayerStore } from '@/features/playback/store/playerStore';
import { useAuthStore } from '@/store/authStore';
import { makeTrack } from '@/test/helpers/factories';
import { toQueueItemRefs } from '@/features/playback/store/queueItemRef';

describe('maybePhonePreload', () => {
  beforeEach(() => {
    platform.mobile = true;
    audioPreload.mockClear();
    _resetGaplessPreloadStateForTest();
    const tracks = [makeTrack({ id: 'a' }), makeTrack({ id: 'b' })];
    useAuthStore.setState({ hotCacheEnabled: false, gaplessEnabled: false, crossfadeEnabled: false });
    usePlayerStore.setState({
      currentTrack: tracks[0], currentRadio: null, isPlaying: true, repeatMode: 'off',
      queueItems: toQueueItemRefs('s', tracks), queueIndex: 0,
    });
  });

  it('names the next song once, with gapless and crossfade off', () => {
    maybePhonePreload();
    maybePhonePreload();
    expect(audioPreload).toHaveBeenCalledTimes(1);
    expect(audioPreload).toHaveBeenCalledWith(expect.objectContaining({ analysisTrackId: 'b' }));
  });

  it('leaves the desktop and the hot cache alone', () => {
    platform.mobile = false;
    maybePhonePreload();
    platform.mobile = true;
    useAuthStore.setState({ hotCacheEnabled: true });
    maybePhonePreload();
    expect(audioPreload).not.toHaveBeenCalled();
  });
});
