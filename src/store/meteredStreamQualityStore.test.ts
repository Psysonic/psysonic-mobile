import { beforeEach, expect, it } from 'vitest';
import { useMeteredStreamQualityStore } from '@/store/meteredStreamQualityStore';

const KEY = 'psysonic_metered_stream_quality';
const restore = async (quality: unknown) => {
  localStorage.setItem(KEY, JSON.stringify({ state: { quality }, version: 1 }));
  await useMeteredStreamQualityStore.persist.rehydrate();
  return useMeteredStreamQualityStore.getState().quality;
};

beforeEach(() => { useMeteredStreamQualityStore.setState({ quality: null }); });

it('brings a chosen quality back', async () => {
  expect(await restore({ maxBitRate: 128, format: 'opus' })).toEqual({ maxBitRate: 128, format: 'opus' });
});

it('makes the best of a broken value', async () => {
  expect(await restore({ maxBitRate: 77, format: 'wav' })).toEqual({ maxBitRate: 0, format: 'auto' });
  for (const broken of [null, 128, 'opus']) expect(await restore(broken)).toBeNull();
});
