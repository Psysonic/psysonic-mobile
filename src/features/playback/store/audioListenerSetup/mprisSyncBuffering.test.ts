import { afterEach, beforeEach, expect, it, vi } from 'vitest';

const { setPlayback } = vi.hoisted(() => ({ setPlayback: vi.fn(() => Promise.resolve()) }));
vi.mock('@/lib/util/platform', async importOriginal => ({ ...(await importOriginal<object>()), IS_MOBILE_SHELL: true }));
vi.mock('@tauri-apps/api/core', () => ({ invoke: vi.fn(() => Promise.resolve()) }));
vi.mock('@/lib/api/mpris', () => ({
  mprisSetMetadata: vi.fn(() => Promise.resolve()),
  mprisSetPlayback: setPlayback,
  mprisSetVolume: vi.fn(() => Promise.resolve()),
}));

import { usePlayerStore } from '@/features/playback/store/playerStore';
import { makeTrack } from '@/test/helpers/factories';
import { resetPlayerStore } from '@/test/helpers/storeReset';
import { setupMprisSync } from './mprisSync';

let stop: () => void;
beforeEach(() => {
  resetPlayerStore();
  stop = setupMprisSync();
});
afterEach(() => stop());

it('tells the car when a song waits for data and when it plays again', () => {
  usePlayerStore.setState({ isPlaying: true, isPlaybackBuffering: true });
  expect(setPlayback).toHaveBeenLastCalledWith({ playing: true, positionSecs: null, buffering: true });
  usePlayerStore.setState({ isPlaybackBuffering: false });
  expect(setPlayback).toHaveBeenLastCalledWith({ playing: true, positionSecs: null });
});

it('a next song that waits for the network is not told as paused', () => {
  usePlayerStore.setState({ currentTrack: makeTrack(), isPlaying: true });
  usePlayerStore.setState({ currentTrack: makeTrack({ id: 'next' }), isPlaying: false, isPlaybackBuffering: true });
  expect(setPlayback).toHaveBeenLastCalledWith({ playing: true, positionSecs: null, buffering: true });
});

it('a paused song is paused, whatever still loads', () => {
  usePlayerStore.setState({ isPlaying: true, isPlaybackBuffering: true });
  usePlayerStore.setState({ isPlaying: false, isPlaybackBuffering: false });
  expect(setPlayback).toHaveBeenLastCalledWith({ playing: false, positionSecs: null });
});
