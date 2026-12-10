import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { Track } from '@/lib/media/trackTypes';

const platform = vi.hoisted(() => ({ mobile: false }));

vi.mock('@/lib/util/platform', async importOriginal => ({
  ...(await importOriginal<object>()),
  get IS_MOBILE_SHELL() { return platform.mobile; },
}));
vi.mock('@/lib/api/audio', async importOriginal => ({
  ...(await importOriginal<object>()),
  audioSetVolume: vi.fn(async () => {}),
  audioPause: vi.fn(async () => {}),
}));
vi.mock('./hubServerKeys', () => ({ currentServerKeys: () => Promise.resolve(['key']), currentServerName: () => undefined }));
vi.mock('@/lib/api/subsonicPlayQueue', () => ({
  getPlayQueueForServer: vi.fn(async () => ({ songs: [] })),
  savePlayQueue: vi.fn(async () => undefined),
}));
vi.mock('@/features/playback/store/pausedRestorePrepare', () => ({ preparePausedRestoreOnStartup: vi.fn() }));
vi.mock('@/lib/network/subsonicNetworkGuard', () => ({ isSubsonicServerReachable: () => true }));
vi.mock('@/features/playback/utils/playback/playbackServer', async importOriginal => ({
  ...(await importOriginal<object>()),
  getPlaybackServerId: () => 'srv',
  playbackProfileIdForTrack: () => 'srv',
  filterQueueRefsForPlaybackServer: <T>(refs: T[]) => refs,
}));

import { usePlayerStore } from '@/features/playback/store/playerStore';
import { useAuthStore } from '@/store/authStore';
import { resetAllStores } from '@/test/helpers/storeReset';
import { startHubClient } from './hubClient';
import { useHubStore } from './hubStore';

class FakeSocket {
  static OPEN = 1;
  static all: FakeSocket[] = [];
  readyState = 0;
  sent: Record<string, unknown>[] = [];
  onopen: (() => void) | null = null;
  onmessage: ((e: { data: unknown }) => void) | null = null;
  onclose: ((e: { code: number }) => void) | null = null;
  onerror: (() => void) | null = null;
  constructor(public url: string) {
    FakeSocket.all.push(this);
  }
  send(data: string) {
    this.sent.push(JSON.parse(data));
  }
  close() {
    this.readyState = 3;
  }
  open() {
    this.readyState = 1;
    this.onopen?.();
  }
  receive(m: unknown) {
    this.onmessage?.({ data: JSON.stringify(m) });
  }
}

const latest = () => FakeSocket.all[FakeSocket.all.length - 1];
const flush = () => vi.advanceTimersByTimeAsync(0);
const track = (id: string): Track => ({ id, title: id, artist: 'A', album: 'X', albumId: 'X', duration: 100, serverId: 'srv' });
const living = { id: 'living', name: 'Living room', kind: 'desktop', active: true };

describe('hub volume on phones and TVs', () => {
  let stop: () => void;

  /** A connected client; `follower` makes it play along in a group led by "living". */
  async function connect(follower: boolean) {
    useHubStore.setState({ enabled: true, url: 'http://hub.local:5533', token: 'tok', deviceId: 'me', joined: true });
    stop = startHubClient();
    latest().open();
    await flush();
    const me = { id: 'me', name: 'Me', kind: 'phone', active: !follower, follower };
    latest().receive({ t: 'welcome', devices: follower ? [living, me] : [me] });
    await flush();
    latest().receive({ t: 'devices', devices: follower ? [living, me] : [me] });
    await flush();
  }

  beforeEach(() => {
    vi.useFakeTimers();
    resetAllStores();
    FakeSocket.all = [];
    vi.stubGlobal('WebSocket', FakeSocket);
    useAuthStore.setState({ activeServerId: 'srv' });
    usePlayerStore.setState({
      queueItems: [{ serverId: 'srv', trackId: 'a' }],
      queueIndex: 0,
      currentTrack: track('a'),
      isPlaying: false,
      volume: 1,
    });
  });
  afterEach(() => {
    stop();
    platform.mobile = false;
    vi.unstubAllGlobals();
    vi.useRealTimers();
  });

  it('a phone ignores volume commands from the hub', async () => {
    platform.mobile = true;
    await connect(false);
    latest().receive({ t: 'command', action: 'volume', args: { volume: 0.2 } });
    await flush();
    expect(usePlayerStore.getState().volume).toBe(1);
  });

  it('the desktop still follows volume commands', async () => {
    await connect(false);
    latest().receive({ t: 'command', action: 'volume', args: { volume: 0.2 } });
    await flush();
    expect(usePlayerStore.getState().volume).toBe(0.2);
  });

  it('a phone playing along in a group keeps its own volume', async () => {
    platform.mobile = true;
    await connect(true);
    latest().receive({ t: 'state', state: { from: 'living', trackId: 'a', playing: false, positionSec: 0, volume: 0.3 } });
    await flush();
    expect(usePlayerStore.getState().volume).toBe(1);
  });

  it('a desktop playing along in a group takes the leader volume', async () => {
    await connect(true);
    latest().receive({ t: 'state', state: { from: 'living', trackId: 'a', playing: false, positionSec: 0, volume: 0.3 } });
    await flush();
    expect(usePlayerStore.getState().volume).toBe(0.3);
  });
});
