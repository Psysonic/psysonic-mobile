import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

const serverName = vi.hoisted(() => ({ value: undefined as string | undefined }));
vi.mock('@/features/hub/hubServerKeys', () => ({
  currentServerKeys: vi.fn(async () => ['k1']),
  currentServerName: () => serverName.value,
}));
vi.mock('@/features/hub/hubLibrary', () => ({
  hubArtwork: vi.fn(async () => null),
  hubBrowse: vi.fn(async () => ({ albums: [] })),
  hubPlayableTracks: vi.fn(async () => []),
  readHubBrowseRequest: vi.fn((r: unknown) => r),
}));

import { useHubStore } from '@/features/hub/hubStore';
import { useAuthStore } from '@/store/authStore';
import { installTvHubLink, tvHubPlayOn, tvHubRemoteCommand, tvHubTransfer } from './tvHubLink';

class FakeSocket {
  static OPEN = 1;
  static last: FakeSocket | null = null;
  readyState = 0;
  sent: Record<string, unknown>[] = [];
  onopen: (() => void) | null = null;
  onmessage: ((ev: { data: string }) => void) | null = null;
  onclose: ((ev: { code: number }) => void) | null = null;
  onerror: (() => void) | null = null;
  constructor(public url: string) { FakeSocket.last = this; }
  send(data: string) { this.sent.push(JSON.parse(data)); }
  close() { /* test */ }
  open() { this.readyState = 1; this.onopen?.(); }
  receive(msg: unknown) { this.onmessage?.({ data: JSON.stringify(msg) }); }
}

const tick = () => new Promise(r => setTimeout(r, 0));

/** Two music servers: the TV and a desktop on the first, a phone and a laptop on the second. */
const TWO_ROOMS = {
  t: 'welcome',
  room: 'r1',
  rooms: [{ id: 'r2', name: 'Audiobooks', active: 'phone-1' }, { id: 'r1', name: 'Collection', active: null }],
  devices: [
    { id: 'phone-1', name: 'Phone', kind: 'phone', active: true, room: 'r2', server: ['k2'] },
    { id: 'laptop-1', name: 'Laptop', kind: 'desktop', active: false, room: 'r2', server: ['k2'] },
    { id: 'desk-1', name: 'Desktop', kind: 'desktop', active: false, room: 'r1', server: ['k1'] },
    { id: 'tv-1', name: 'Psysonic TV', kind: 'tv', active: false, room: 'r1', server: ['k1'] },
  ],
};

describe('tvHubLink with several music servers (hub rooms)', () => {
  let stop: () => void = () => {};
  beforeEach(() => {
    vi.stubGlobal('WebSocket', FakeSocket);
    (window as unknown as { PsysonicTvNative: unknown }).PsysonicTvNative = { hub: vi.fn() };
    serverName.value = undefined;
    useHubStore.setState({ enabled: true, url: 'hub.local:5533', token: 'secret-token', deviceId: 'tv-1', deviceName: 'Psysonic TV' });
  });
  afterEach(() => {
    stop();
    vi.unstubAllGlobals();
  });

  const connect = async (welcome: unknown = TWO_ROOMS) => {
    stop = installTvHubLink();
    const sock = FakeSocket.last!;
    sock.open();
    await tick();
    sock.receive(welcome);
    return sock;
  };

  it('says hello with the name the user gave the music server, and without one when there is none', async () => {
    serverName.value = 'Collection';
    let sock = await connect();
    expect(sock.sent[0]).toMatchObject({ t: 'hello', kind: 'tv', server: ['k1'], serverName: 'Collection' });
    stop();

    serverName.value = undefined;
    sock = await connect();
    expect(sock.sent[0]).not.toHaveProperty('serverName');
  });

  it('tells the hub when only the server name changed', async () => {
    vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] });
    try {
      serverName.value = 'Collection';
      stop = installTvHubLink();
      const sock = FakeSocket.last!;
      sock.open();
      await vi.runAllTimersAsync();
      sock.receive(TWO_ROOMS);
      serverName.value = 'Records';
      useAuthStore.setState({ servers: [...useAuthStore.getState().servers] });
      await vi.runAllTimersAsync();
      expect(sock.sent.filter(m => m.t === 'server')).toEqual([{ t: 'server', server: ['k1'], serverName: 'Records' }]);
    } finally {
      vi.useRealTimers();
    }
  });

  it('groups "Wiedergeben auf" by music server: its own first with the TV on top, the other one shown but not playable', async () => {
    await connect();
    const { devices } = tvHubPlayOn();
    expect(devices.map(d => d.id)).toEqual(['tv-1', 'desk-1', 'phone-1', 'laptop-1']);
    expect(devices.map(d => [d.groupStart, d.groupName])).toEqual([
      [true, 'Collection'], [false, 'Collection'], [true, 'Audiobooks'], [false, 'Audiobooks'],
    ]);
    expect(devices.map(d => d.elsewhere)).toEqual([false, false, true, true]);
    // Another server's player keeps its own state; it is not "blocked" by this room's server check.
    expect(devices.find(d => d.id === 'phone-1')).toMatchObject({ active: true, blocked: false });
  });

  it('numbers rooms whose names repeat, and leaves an unnamed one to the TV text', async () => {
    await connect({
      ...TWO_ROOMS,
      rooms: [{ id: 'r1', active: null }, { id: 'r2', name: 'Collection', n: 2, active: 'phone-1' }],
    });
    const heads = tvHubPlayOn().devices.filter(d => d.groupStart).map(d => [d.groupName, d.groupN]);
    expect(heads).toEqual([[null, null], ['Collection', 2]]);
  });

  it('a hub with one music server shows the list as before, without headings', async () => {
    await connect({
      t: 'welcome',
      room: 'r1',
      rooms: [{ id: 'r1', name: 'Collection', active: null }],
      devices: TWO_ROOMS.devices.filter(d => d.room === 'r1'),
    });
    const { devices } = tvHubPlayOn();
    expect(devices.map(d => d.id)).toEqual(['tv-1', 'desk-1']);
    expect(devices.every(d => !d.groupStart && d.groupName === null && !d.elsewhere)).toBe(true);
  });

  it('a player on another server neither drives the "Jetzt läuft" bar nor takes the remote buttons', async () => {
    const sock = await connect();
    sock.receive({ t: 'state', state: { from: 'phone-1', title: 'Song', artist: 'Band', playing: true } });
    const playOn = tvHubPlayOn();
    expect(playOn.activeName).toBeNull();
    expect(playOn.remote).toBeNull();

    const before = sock.sent.length;
    expect(tvHubRemoteCommand({ action: 'toggle' })).toEqual({ ok: false });
    expect(sock.sent.length).toBe(before);
  });

  it('the player of its own server still drives the bar while another server plays too', async () => {
    const sock = await connect({
      ...TWO_ROOMS,
      devices: TWO_ROOMS.devices.map(d => (d.id === 'desk-1' ? { ...d, active: true } : d)),
    });
    sock.receive({ t: 'state', state: { from: 'desk-1', title: 'Song', artist: 'Band', playing: true } });
    expect(tvHubPlayOn().activeName).toBe('Desktop');
    expect(tvHubRemoteCommand({ action: 'next' })).toEqual({ ok: true });
    expect(sock.sent[sock.sent.length - 1]).toEqual({ t: 'command', to: 'desk-1', action: 'next', args: null });
  });

  it('does not hand playback to a player of another server', async () => {
    const sock = await connect();
    const before = sock.sent.length;
    expect(tvHubTransfer({ to: 'laptop-1' })).toEqual({ ok: false });
    expect(sock.sent.length).toBe(before);
    expect(tvHubTransfer({ to: 'desk-1' })).toEqual({ ok: true });
  });
});
