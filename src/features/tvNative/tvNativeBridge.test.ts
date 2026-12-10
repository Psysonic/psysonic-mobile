import { afterEach, describe, expect, it, vi } from 'vitest';
import { useAuthStore } from '@/store/authStore';
import { useEqStore } from '@/store/eqStore';
import { installTvNativeBridge } from './tvNativeBridge';

const mocks = vi.hoisted(() => ({
  fetchAlbumBrowsePage: vi.fn(),
  fetchLocalArtistCatalogChunk: vi.fn(),
  loadArtistFromLibraryIndex: vi.fn(),
  resolveArtist: vi.fn(),
  resolveAlbum: vi.fn(),
  star: vi.fn(),
  unstar: vi.fn(),
}));

vi.mock('@/lib/library/albumBrowseLoad', () => ({ fetchAlbumBrowsePage: mocks.fetchAlbumBrowsePage }));
vi.mock('@/lib/library/browseTextSearch', () => ({ fetchLocalArtistCatalogChunk: mocks.fetchLocalArtistCatalogChunk }));
vi.mock('@/features/offline/utils/offlineLibraryIndexLoad', () => ({ loadArtistFromLibraryIndex: mocks.loadArtistFromLibraryIndex }));
vi.mock('@/features/offline/utils/offlineMediaResolve', () => ({ resolveAlbum: mocks.resolveAlbum, resolveArtist: mocks.resolveArtist }));
vi.mock('@/lib/api/subsonicStarRating', () => ({ star: mocks.star, unstar: mocks.unstar }));
vi.mock('@/lib/api/audio', () => ({
  audioSetEq: vi.fn(() => Promise.resolve()),
  audioSetCrossfade: vi.fn(() => Promise.resolve()),
  audioSetGapless: vi.fn(() => Promise.resolve()),
  audioSetNormalization: vi.fn(() => Promise.resolve()),
  audioUpdateReplayGain: vi.fn(() => Promise.resolve()),
}));

const album = (id: string, extra: Record<string, unknown> = {}) => ({
  id, name: `Album ${id}`, artist: 'Band', artistId: 'ar-1', coverArt: `al-${id}`, songCount: 9, duration: 2400, year: 2019, ...extra,
});

async function ask(name: string, args: Record<string, unknown>) {
  const host = fakeHost();
  window.PsysonicTvNative = host;
  const stop = installTvNativeBridge();
  window.__psysonicTv!.call('1', name, JSON.stringify(args));
  await vi.waitFor(() => expect(host.reply).toHaveBeenCalled());
  stop();
  return JSON.parse(host.reply.mock.calls[0]![1]);
}

function fakeHost() {
  return { reply: vi.fn<(id: string, json: string) => void>(), changed: vi.fn<(json: string) => void>() };
}

afterEach(() => {
  delete window.PsysonicTvNative;
  delete window.__psysonicTv;
});

describe('installTvNativeBridge', () => {
  it('does nothing outside the TV build (no native host)', () => {
    const stop = installTvNativeBridge();
    expect(window.__psysonicTv).toBeUndefined();
    stop();
  });

  it('sends the state at once and answers calls through the host', async () => {
    const host = fakeHost();
    window.PsysonicTvNative = host;
    const stop = installTvNativeBridge();
    expect(host.changed).toHaveBeenCalledTimes(1);
    const first = JSON.parse(host.changed.mock.calls[0]![0]);
    expect(first).toHaveProperty('loggedIn');
    expect(Array.isArray(first.servers)).toBe(true);

    window.__psysonicTv!.call('7', 'state', '{}');
    await vi.waitFor(() => expect(host.reply).toHaveBeenCalled());
    const [id, json] = host.reply.mock.calls[0]!;
    expect(id).toBe('7');
    expect(JSON.parse(json)).toMatchObject({ ok: true, value: { servers: expect.any(Array) } });
    stop();
    expect(window.__psysonicTv).toBeUndefined();
  });

  it('answers an unknown call with an error instead of hanging', async () => {
    const host = fakeHost();
    window.PsysonicTvNative = host;
    const stop = installTvNativeBridge();
    window.__psysonicTv!.call('8', 'nope', '{}');
    await vi.waitFor(() => expect(host.reply).toHaveBeenCalled());
    expect(JSON.parse(host.reply.mock.calls[0]![1])).toMatchObject({ ok: false });
    stop();
  });

  it('does not reach the object prototype by name', async () => {
    for (const name of ['constructor', 'toString', '__proto__', 'hasOwnProperty']) {
      const host = fakeHost();
      window.PsysonicTvNative = host;
      const stop = installTvNativeBridge();
      window.__psysonicTv!.call('p', name, '{}');
      await vi.waitFor(() => expect(host.reply).toHaveBeenCalled());
      expect(JSON.parse(host.reply.mock.calls[0]![1])).toMatchObject({ ok: false, error: `unknown call: ${name}` });
      stop();
    }
  });

  it('turns a failed sign-in into ok: false without storing a server', async () => {
    const host = fakeHost();
    window.PsysonicTvNative = host;
    const stop = installTvNativeBridge();
    window.__psysonicTv!.call('9', 'login', JSON.stringify({ url: '', username: '' }));
    await vi.waitFor(() => expect(host.reply).toHaveBeenCalled());
    expect(JSON.parse(host.reply.mock.calls[0]![1])).toMatchObject({ ok: true, value: { ok: false } });
    stop();
  });
});

describe('library calls', () => {
  afterEach(() => vi.clearAllMocks());

  it('albums: the A–Z catalog page in the TV shape, with the offset passed on', async () => {
    mocks.fetchAlbumBrowsePage.mockResolvedValue({ albums: [album('1', { originalYear: 1987, starred: '2026-01-01' })], hasMore: true });
    const answer = await ask('albums', { serverId: 's1', offset: 60, size: 60 });
    expect(mocks.fetchAlbumBrowsePage).toHaveBeenCalledWith('s1', expect.any(Boolean), expect.objectContaining({ sort: 'alphabeticalByName' }), 60, 60);
    expect(answer.value).toEqual({
      albums: [{ id: '1', name: 'Album 1', artist: 'Band', artistId: 'ar-1', coverArt: 'al-1', songCount: 9, duration: 2400, year: 1987, starred: true, serverId: null }],
      hasMore: true,
    });
  });

  it('artists: an empty index answers an empty page instead of failing', async () => {
    mocks.fetchLocalArtistCatalogChunk.mockResolvedValue(null);
    const answer = await ask('artists', { serverId: 's1' });
    expect(answer).toEqual({ ok: true, value: { artists: [], hasMore: false } });
  });

  it('artist: the server first (resolver), never the index on its own', async () => {
    mocks.resolveArtist.mockResolvedValue({ artist: { id: 'ar-1', name: 'Band' }, albums: [album('1'), album('2')] });
    const answer = await ask('artist', { serverId: 's1', artistId: 'ar-1' });
    expect(mocks.resolveArtist).toHaveBeenCalledWith('s1', 'ar-1');
    expect(mocks.loadArtistFromLibraryIndex).not.toHaveBeenCalled();
    expect(answer.value.name).toBe('Band');
    expect(answer.value.albums.map((a: { id: string }) => a.id)).toEqual(['1', '2']);
  });

  it('artist: none when the resolver finds nothing', async () => {
    mocks.resolveArtist.mockResolvedValue(null);
    expect((await ask('artist', { serverId: 's1', artistId: 'ar-x' })).value).toBeNull();
  });

  it('setAlbumStarred: goes through star / unstar with the server', async () => {
    await ask('setAlbumStarred', { serverId: 's1', albumId: 'al-9', starred: true });
    expect(mocks.star).toHaveBeenCalledWith('al-9', 'album', { serverId: 's1' });
    await ask('setAlbumStarred', { serverId: 's1', albumId: 'al-9', starred: false });
    expect(mocks.unstar).toHaveBeenCalledWith('al-9', 'album', { serverId: 's1' });
  });
});

describe('settings calls', () => {
  const off = [{ id: 'server', enabled: false }, { id: 'lrclib', enabled: false }, { id: 'netease', enabled: false }] as const;

  it('lyrics: each source on or off, the order kept', async () => {
    useAuthStore.getState().setLyricsSources(off.map(source => ({ ...source })));
    expect((await ask('settings', {})).value.lyricsSources).toEqual(off);
    expect((await ask('settings', {})).value.credits.maintainers).toEqual(['Psychotoxical', 'cucadmuh']);

    await ask('setLyricsSource', { id: 'server', enabled: true });
    const answer = await ask('setLyricsSource', { id: 'netease', enabled: true });
    const expected = [{ id: 'server', enabled: true }, { id: 'lrclib', enabled: false }, { id: 'netease', enabled: true }];
    expect(answer.value.lyricsSources).toEqual(expected);
    expect(useAuthStore.getState().lyricsSources).toEqual(expected);
  });

  it('lyrics: an unknown source changes nothing', async () => {
    useAuthStore.getState().setLyricsSources(off.map(source => ({ ...source })));
    await ask('setLyricsSource', { id: 'elsewhere', enabled: true });
    expect(useAuthStore.getState().lyricsSources).toEqual(off);
  });

  it('transitions: one choice, crossfade length kept within 1–12 s', async () => {
    let answer = await ask('setTransition', { mode: 'gapless' });
    expect(answer.value).toMatchObject({ transition: 'gapless' });
    expect(useAuthStore.getState()).toMatchObject({ gaplessEnabled: true, crossfadeEnabled: false });

    answer = await ask('setTransition', { mode: 'crossfade', secs: 40 });
    expect(answer.value).toMatchObject({ transition: 'crossfade', crossfadeSecs: 12 });
    expect(useAuthStore.getState()).toMatchObject({ gaplessEnabled: false, crossfadeEnabled: true });

    answer = await ask('setTransition', { mode: 'autodj' });
    expect(answer.value).toMatchObject({ transition: 'autodj' });
    expect(useAuthStore.getState()).toMatchObject({ gaplessEnabled: false, crossfadeEnabled: true, crossfadeTrimSilence: true });

    answer = await ask('setTransition', { mode: 'off' });
    expect(answer.value).toMatchObject({ transition: 'off', crossfadeSecs: 12 });
    expect(useAuthStore.getState()).toMatchObject({ crossfadeEnabled: false, crossfadeTrimSilence: false });
  });

  it('levelling: ReplayGain per track, album or automatic, or off', async () => {
    let answer = await ask('setLevelling', { mode: 'album' });
    expect(answer.value).toMatchObject({ levelling: 'album' });
    expect(useAuthStore.getState()).toMatchObject({ normalizationEngine: 'replaygain', replayGainEnabled: true, replayGainMode: 'album' });

    answer = await ask('setLevelling', { mode: 'off' });
    expect(answer.value).toMatchObject({ levelling: 'off' });
    expect(useAuthStore.getState()).toMatchObject({ normalizationEngine: 'off', replayGainEnabled: false });
  });

  it('equalizer: a preset and the switch', async () => {
    let answer = await ask('setEq', { preset: 'Rock', enabled: true });
    expect(answer.value).toMatchObject({ eqEnabled: true, eqPreset: 'Rock' });
    expect(answer.value.eqPresets).toContain('Flat');
    expect(useEqStore.getState().gains).toEqual([4, 3, 1, 0, -1, -1, 1, 3, 4, 4]);

    answer = await ask('setEq', { enabled: false });
    expect(answer.value).toMatchObject({ eqEnabled: false, eqPreset: 'Rock' });
  });
});
