import md5 from 'md5';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { useMeteredStreamQualityStore } from '@/store/meteredStreamQualityStore';

vi.mock('@/lib/util/platform', async importOriginal => ({ ...(await importOriginal<object>()), IS_ANDROID: true }));
vi.mock('@/features/mobileShell/car/carplayContent', () => ({ carPlayMixItem: () => ({ node: 'random' }) }));

const { buildCarAccess, buildCarFiles, installAndroidAutoAccess } = await import('./androidAutoAccess');
const { useAuthStore } = await import('@/store/authStore');
const { useLocalPlaybackStore } = await import('@/store/localPlaybackStore');

const profile = {
  id: 'profile-1', name: 'Home', url: 'https://home.example', alternateUrl: 'http://192.168.0.10:4533',
  username: 'user', password: 'open sesame',
  customHeaders: [{ name: 'X-Gate', value: 'pass' }], customHeadersApplyTo: 'public' as const,
};

const saved = { access: [] as string[], files: [] as string[] };

beforeEach(() => {
  vi.useFakeTimers();
  saved.access = [];
  saved.files = [];
  (window as unknown as { PsysonicAndroidMedia: object }).PsysonicAndroidMedia = {
    saveCarAccess: (json: string) => { saved.access.push(json); },
    saveCarFiles: (json: string) => { saved.files.push(json); },
  };
  useAuthStore.setState({
    servers: [profile], activeServerId: profile.id, isLoggedIn: true,
    libraryBrowseServerIds: [profile.id], libraryBrowseSelectionByServer: { [profile.id]: ['lib2', 'lib1'] },
    subsonicServerIdentityByServer: { [profile.id]: { type: 'navidrome' } },
    streamQualityByAddress: { 'https://home.example': 192 }, streamFormatByAddress: { 'https://home.example': 'opus' },
  } as never);
  useLocalPlaybackStore.setState({ entries: {} });
});

afterEach(() => { vi.useRealTimers(); });

describe('buildCarAccess', () => {
  it('names both addresses with their quality and headers, and the chosen libraries in order', () => {
    const access = buildCarAccess()!;

    expect(access.anchor).toBe('home.example');
    expect(access.scopes).toEqual([
      { serverId: 'home.example', libraryId: 'lib2' },
      { serverId: 'home.example', libraryId: 'lib1' },
    ]);
    const [server] = access.servers;
    expect([server.id, server.key]).toEqual(['profile-1', 'home.example']);
    const byRest = Object.fromEntries(server.addresses.map(({ rest, ...address }) => [rest, address]));
    expect(byRest).toEqual({
      'http://192.168.0.10:4533/rest': { headers: {}, maxBitRate: 0, format: 'auto' },
      'https://home.example/rest': { headers: { 'X-Gate': 'pass' }, maxBitRate: 192, format: 'opus' },
    });
  });

  it('names the quality for mobile data beside it, for Navidrome only', () => {
    useMeteredStreamQualityStore.setState({ quality: { maxBitRate: 96, format: 'opus' } });
    const metered = () => buildCarAccess()!.servers[0].addresses.map(address => address.metered);
    expect(metered()).toEqual([{ maxBitRate: 96, format: 'opus' }, { maxBitRate: 96, format: 'opus' }]);
    useAuthStore.setState({ subsonicServerIdentityByServer: {} });
    expect(metered()).toEqual([undefined, undefined]);
    useMeteredStreamQualityStore.setState({ quality: null });
  });

  it('carries a token, never the password', () => {
    const access = buildCarAccess()!;

    expect(JSON.stringify(access)).not.toContain('open sesame');
    const [server] = access.servers;
    expect(server.token).toBe(md5(`open sesame${server.salt}`));
  });

  it('is empty when logged out', () => {
    useAuthStore.setState({ isLoggedIn: false });
    expect(buildCarAccess()).toBeNull();
  });
});

describe('buildCarFiles', () => {
  it('lists downloads, not songs that are only cached', () => {
    const entry = (trackId: string, tier: string) => ({
      serverIndexKey: 'home.example', trackId, tier, localPath: `/music/${trackId}.flac`,
    });
    useLocalPlaybackStore.setState({
      entries: { a: entry('t1', 'library'), b: entry('t2', 'ephemeral'), c: entry('t3', 'favorite-auto') } as never,
    });

    expect(buildCarFiles()).toEqual({ 'home.example': { t1: '/music/t1.flac', t3: '/music/t3.flac' } });
  });
});

describe('installAndroidAutoAccess', () => {
  it('saves again only when something the car needs changed', () => {
    const off = installAndroidAutoAccess();
    vi.runAllTimers();
    expect(saved.access).toHaveLength(1);

    useAuthStore.setState({ infiniteQueueEnabled: !useAuthStore.getState().infiniteQueueEnabled });
    vi.runAllTimers();
    expect(saved.access).toHaveLength(1);

    useAuthStore.setState({ libraryBrowseSelectionByServer: { [profile.id]: ['lib1'] } });
    vi.runAllTimers();
    expect(saved.access).toHaveLength(2);
    off();
  });

  it('saves both files again when the active server changed, which cleared them', () => {
    const other = { ...profile, id: 'profile-2', url: 'https://other.example', alternateUrl: undefined };
    useAuthStore.setState({ servers: [profile, other] as never });
    const off = installAndroidAutoAccess();
    vi.runAllTimers();
    useAuthStore.setState({ activeServerId: other.id });
    vi.runAllTimers();
    expect([saved.access.length, saved.files.length]).toEqual([2, 2]);
    off();
  });

  it('saves the same login again after a logout, which cleared the file', () => {
    const off = installAndroidAutoAccess();
    vi.runAllTimers();
    useAuthStore.setState({ isLoggedIn: false });
    vi.runAllTimers();
    useAuthStore.setState({ isLoggedIn: true });
    vi.runAllTimers();
    expect(saved.access).toHaveLength(2);
    off();
  });
});
