import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

vi.mock('@/features/hub/hubServerKeys', () => ({ currentServerKeys: vi.fn(async () => ['k1']), currentServerName: () => undefined }));
vi.mock('@/features/hub/hubLibrary', () => ({
  hubArtwork: vi.fn(async () => null),
  hubBrowse: vi.fn(async () => ({ albums: [] })),
  hubPlayableTracks: vi.fn(async () => [{ id: 's1', title: 'Song', artist: 'Band', album: 'Album', albumId: 'a1', duration: 200 }]),
  readHubBrowseRequest: vi.fn((r: unknown) => r),
}));

import { useHubStore } from '@/features/hub/hubStore';
import { useAuthStore } from '@/store/authStore';
import { currentServerKeys } from '@/features/hub/hubServerKeys';
import { installTvHubLink, tvHubPlayOn, tvHubQueueWindow, tvHubRemoteCommand, tvHubReport, tvHubTransfer, tvHubYielded } from './tvHubLink';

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
/** What reached the native player, without the "Wiedergeben auf" list updates. */
const commands = (fn: ReturnType<typeof vi.fn>) =>
  fn.mock.calls.map(c => JSON.parse(c[0] as string)).filter((m: { action: string }) => m.action !== 'playOn');

describe('tvHubLink', () => {
  const native = vi.fn();
  let stop: () => void = () => {};
  beforeEach(() => {
    vi.stubGlobal('WebSocket', FakeSocket);
    (window as unknown as { PsysonicTvNative: unknown }).PsysonicTvNative = { hub: native };
    native.mockReset();
    useHubStore.setState({ enabled: true, url: 'hub.local:5533', token: 'secret-token', deviceId: 'tv-1', deviceName: 'Psysonic TV' });
  });
  afterEach(() => {
    stop();
    vi.unstubAllGlobals();
  });

  it('says hello as a tv with the server keys', async () => {
    stop = installTvHubLink();
    const sock = FakeSocket.last!;
    expect(sock.url).toBe('ws://hub.local:5533/ws');
    sock.open();
    await tick();
    expect(sock.sent[0]).toEqual({ t: 'hello', v: 1, token: 'secret-token', deviceId: 'tv-1', name: 'Psysonic TV', kind: 'tv', server: ['k1'] });
  });

  it('sends state and the queue window after welcome, and again when the song changes', async () => {
    stop = installTvHubLink();
    const sock = FakeSocket.last!;
    sock.open();
    await tick();
    tvHubReport({ track: { id: 't1', title: 'One', durationSec: 100 }, positionSec: 5, playing: true, index: 0, queue: [{ id: 't1' }, { id: 't2' }] });
    sock.receive({ t: 'welcome', devices: [{ id: 'tv-1', name: 'Psysonic TV', kind: 'tv', active: false }] });
    expect(useHubStore.getState().status).toBe('connected');
    const state = sock.sent.find(m => m.t === 'state') as { state: Record<string, unknown> };
    expect(state.state).toMatchObject({ trackId: 't1', playing: true, volume: 1 });
    expect(sock.sent.find(m => m.t === 'queue')).toMatchObject({ queue: { index: 0, offset: 0, total: 2 } });

    const before = sock.sent.length;
    tvHubReport({ track: { id: 't2' }, positionSec: 0, playing: true, index: 1 });
    expect(sock.sent.slice(before).map(m => m.t)).toEqual(['state', 'queue']);
  });

  it('passes player commands to the native player and resolves playItem into songs', async () => {
    stop = installTvHubLink();
    const sock = FakeSocket.last!;
    sock.open();
    await tick();
    sock.receive({ t: 'welcome', devices: [] });
    sock.receive({ t: 'command', action: 'seek', args: { positionSec: 42 } });
    expect(commands(native)[0]).toEqual({ action: 'seek', positionSec: 42 });
    sock.receive({ t: 'command', action: 'playItem', args: { kind: 'album', id: 'a1', mode: 'next' } });
    await tick();
    const item = commands(native)[1];
    expect(item).toMatchObject({ action: 'playItem', mode: 'next', songs: [{ id: 's1', duration: 200 }] });
  });

  it('an action inside the args cannot turn a player command into another one', async () => {
    stop = installTvHubLink();
    const sock = FakeSocket.last!;
    sock.open();
    await tick();
    sock.receive({ t: 'welcome', devices: [] });
    sock.receive({ t: 'command', action: 'pause', args: { action: 'takeover', from: 'x' } });
    expect(commands(native)[0]).toMatchObject({ action: 'pause' });
  });

  it('a connection that stopped answering is dropped and built anew', async () => {
    vi.useFakeTimers();
    try {
      stop = installTvHubLink();
      const sock = FakeSocket.last!;
      sock.open();
      await vi.advanceTimersByTimeAsync(0);
      sock.receive({ t: 'welcome', devices: [] });
      // No pong, nothing at all: after a few pings the link gives up on this socket.
      await vi.advanceTimersByTimeAsync(80_000);
      expect(FakeSocket.last).not.toBe(sock);
    } finally {
      vi.useRealTimers();
    }
  });

  it('the network coming back connects at once instead of after the backoff', async () => {
    vi.useFakeTimers();
    try {
      stop = installTvHubLink();
      // Several drops in a row: the wait has grown to its 30 s.
      for (let i = 0; i < 5; i++) {
        const s = FakeSocket.last!;
        s.onclose?.({ code: 1006 });
        await vi.advanceTimersByTimeAsync(10_000);
      }
      const waiting = FakeSocket.last!;
      waiting.onclose?.({ code: 1006 });
      window.dispatchEvent(new Event('online'));
      await vi.advanceTimersByTimeAsync(500);
      expect(FakeSocket.last).not.toBe(waiting);
    } finally {
      vi.useRealTimers();
    }
  });

  it('a takeover hands the hub position and its age to the native player', async () => {
    stop = installTvHubLink();
    const sock = FakeSocket.last!;
    sock.open();
    await tick();
    sock.receive({ t: 'welcome', devices: [] });
    sock.receive({ t: 'takeover', from: 'desk-1', fresh: false, ageMs: 1500, state: { trackId: 't7', positionSec: 81.5, playing: true } });
    expect(commands(native)[0]).toEqual({
      action: 'takeover', from: 'desk-1', fresh: false, trackId: 't7', positionSec: 81.5, playing: true, ageMs: 1500,
    });
  });

  it('the reported position never runs past the end of the song', async () => {
    vi.useFakeTimers();
    try {
      stop = installTvHubLink();
      const sock = FakeSocket.last!;
      sock.open();
      await vi.advanceTimersByTimeAsync(0);
      tvHubReport({ track: { id: 't1', title: 'One', durationSec: 100 }, positionSec: 95, playing: true, index: 0, queue: [{ id: 't1' }] });
      sock.receive({ t: 'welcome', devices: [] });
      // The heartbeat sends the state again while it plays; no new report for 20 s.
      await vi.advanceTimersByTimeAsync(20_000);
      const states = sock.sent.filter(m => m.t === 'state') as { state: { positionSec: number } }[];
      expect(states.length).toBeGreaterThan(1);
      expect(Math.max(...states.map(s => s.state.positionSec))).toBeLessThanOrEqual(100);
    } finally {
      vi.useRealTimers();
    }
  });

  it('a connection that answers its pings stays', async () => {
    vi.useFakeTimers();
    try {
      stop = installTvHubLink();
      const sock = FakeSocket.last!;
      sock.open();
      await vi.advanceTimersByTimeAsync(0);
      sock.receive({ t: 'welcome', devices: [] });
      for (let i = 0; i < 6; i++) {
        await vi.advanceTimersByTimeAsync(25_000);
        sock.receive({ t: 'pong' });
      }
      expect(FakeSocket.last).toBe(sock);
    } finally {
      vi.useRealTimers();
    }
  });

  it('a yield goes to the native player, its answer back to the hub', async () => {
    stop = installTvHubLink();
    const sock = FakeSocket.last!;
    sock.open();
    await tick();
    sock.receive({ t: 'welcome', devices: [] });
    sock.receive({ t: 'yield', to: 'desk-1' });
    expect(commands(native)[0]).toEqual({ action: 'yield', to: 'desk-1' });
    tvHubYielded({ to: 'desk-1', ok: true });
    expect(sock.sent[sock.sent.length - 1]).toEqual({ t: 'yielded', to: 'desk-1', ok: true });
  });

  it('a pause from the hub still reaches the native player while a yield is open', async () => {
    stop = installTvHubLink();
    const sock = FakeSocket.last!;
    sock.open();
    await tick();
    sock.receive({ t: 'welcome', devices: [] });
    sock.receive({ t: 'yield', to: 'desk-1' });
    sock.receive({ t: 'command', from: 'hub', action: 'pause' });
    expect(commands(native).map(m => m.action)).toEqual(['yield', 'pause']);
  });

  it('tells the hub the new server keys when the active server changes', async () => {
    vi.useFakeTimers();
    try {
      stop = installTvHubLink();
      const sock = FakeSocket.last!;
      sock.open();
      await vi.advanceTimersByTimeAsync(0);
      sock.receive({ t: 'welcome', devices: [] });
      vi.mocked(currentServerKeys).mockResolvedValueOnce(['k2']);
      useAuthStore.setState({ activeServerId: 'other-server' });
      await vi.advanceTimersByTimeAsync(400);
      expect(sock.sent[sock.sent.length - 1]).toEqual({ t: 'server', server: ['k2'] });
    } finally {
      vi.useRealTimers();
    }
  });

  it('lists the players for "Wiedergeben auf": the TV first, another server greyed out', async () => {
    stop = installTvHubLink();
    const sock = FakeSocket.last!;
    sock.open();
    await tick();
    sock.receive({ t: 'welcome', devices: [
      { id: 'desk-1', name: 'PC', kind: 'desktop', active: true, server: ['k1'] },
      { id: 'web-1', name: 'Hub', kind: 'web', active: false },
      { id: 'tv-1', name: 'Psysonic TV', kind: 'tv', active: false, server: ['k1'] },
      { id: 'cast-1', name: 'Kitchen', kind: 'phone', active: false, castFrom: 'Phone', server: ['k9'] },
    ] });
    const list = tvHubPlayOn();
    expect(list.connected).toBe(true);
    expect(list.activeName).toBe('PC');
    expect(list.devices.map(d => [d.id, d.self, d.blocked])).toEqual([
      ['tv-1', true, false], ['desk-1', false, false], ['cast-1', false, true],
    ]);
    expect(list.devices[2].castFrom).toBe('Phone');
    const last = commands(vi.mocked(native)).length;
    expect(last).toBe(0);
    expect(JSON.parse(native.mock.calls[native.mock.calls.length - 1][0]).action).toBe('playOn');
  });

  it('shows what another device plays, and updates the bar only when song or play/pause change', async () => {
    stop = installTvHubLink();
    const sock = FakeSocket.last!;
    sock.open();
    await tick();
    const devices = [{ id: 'tv-1', name: 'TV', kind: 'tv', active: false }, { id: 'phone-1', name: 'Phone', kind: 'phone', active: true }];
    sock.receive({ t: 'welcome', devices, state: { from: 'phone-1', trackId: 's1', title: 'Song', artist: 'Band', playing: true } });
    expect(tvHubPlayOn().remote).toEqual({ title: 'Song', artist: 'Band', playing: true });

    const lists = () => native.mock.calls.filter(c => JSON.parse(c[0] as string).action === 'playOn').length;
    const before = lists();
    sock.receive({ t: 'state', state: { from: 'phone-1', trackId: 's1', title: 'Song', artist: 'Band', playing: true, positionSec: 40 } });
    expect(lists()).toBe(before);
    sock.receive({ t: 'state', state: { from: 'phone-1', trackId: 's1', title: 'Song', artist: 'Band', playing: false } });
    expect(lists()).toBe(before + 1);
    expect(tvHubPlayOn().remote?.playing).toBe(false);
  });

  it('shows no remote bar while the TV itself plays or the state is from a device that does not play', async () => {
    stop = installTvHubLink();
    const sock = FakeSocket.last!;
    sock.open();
    await tick();
    sock.receive({ t: 'welcome', devices: [{ id: 'tv-1', name: 'TV', kind: 'tv', active: true }, { id: 'phone-1', name: 'Phone', kind: 'phone', active: false }] });
    sock.receive({ t: 'state', state: { from: 'phone-1', title: 'Old', playing: false } });
    expect(tvHubPlayOn().remote).toBeNull();
    sock.receive({ t: 'state', state: { from: 'tv-1', title: 'Mine', playing: true } });
    expect(tvHubPlayOn().remote).toBeNull();
  });

  it('remote buttons send the command to the playing device without taking the music over', async () => {
    stop = installTvHubLink();
    const sock = FakeSocket.last!;
    sock.open();
    await tick();
    sock.receive({ t: 'welcome', devices: [{ id: 'tv-1', name: 'TV', kind: 'tv', active: false }, { id: 'phone-1', name: 'Phone', kind: 'phone', active: true }],
      state: { from: 'phone-1', title: 'Song', playing: true } });
    expect(tvHubRemoteCommand({ action: 'toggle' })).toEqual({ ok: true });
    expect(sock.sent[sock.sent.length - 1]).toEqual({ t: 'command', to: 'phone-1', action: 'toggle', args: null });
    expect(tvHubPlayOn().remote?.playing).toBe(false);
    tvHubRemoteCommand({ action: 'next' });
    tvHubRemoteCommand({ action: 'prev' });
    expect(sock.sent.slice(-2).map(m => m.action)).toEqual(['next', 'prev']);
    expect(sock.sent.some(m => m.t === 'transfer')).toBe(false);

    const sent = sock.sent.length;
    expect(tvHubRemoteCommand({ action: 'volume' })).toEqual({ ok: false });
    expect(sock.sent.length).toBe(sent);
  });

  it('remote buttons do nothing while nothing plays elsewhere', async () => {
    stop = installTvHubLink();
    const sock = FakeSocket.last!;
    sock.open();
    await tick();
    sock.receive({ t: 'welcome', devices: [{ id: 'tv-1', name: 'TV', kind: 'tv', active: true }] });
    const sent = sock.sent.length;
    expect(tvHubRemoteCommand({ action: 'toggle' })).toEqual({ ok: false });
    expect(sock.sent.length).toBe(sent);
  });

  it('a pick asks the hub to hand over; done once the target plays, or a reason when it fails', async () => {
    stop = installTvHubLink();
    const sock = FakeSocket.last!;
    sock.open();
    await tick();
    sock.receive({ t: 'welcome', devices: [{ id: 'tv-1', name: 'TV', kind: 'tv', active: true }, { id: 'desk-1', name: 'PC', kind: 'desktop', active: false }] });
    expect(tvHubTransfer({ to: 'desk-1' })).toEqual({ ok: true });
    expect(sock.sent[sock.sent.length - 1]).toEqual({ t: 'transfer', to: 'desk-1' });
    expect(tvHubPlayOn().transfer).toEqual({ to: 'desk-1', failed: null });
    sock.receive({ t: 'devices', devices: [{ id: 'tv-1', name: 'TV', kind: 'tv', active: false }, { id: 'desk-1', name: 'PC', kind: 'desktop', active: true }] });
    expect(tvHubPlayOn().transfer).toBeNull();
    expect(tvHubPlayOn().activeName).toBe('PC');

    tvHubTransfer({ to: 'tv-1' });
    sock.receive({ t: 'transfer-failed', to: 'tv-1', reason: 'server_mismatch' });
    expect(tvHubPlayOn().transfer).toEqual({ to: 'tv-1', failed: 'server_mismatch' });
  });

  it('a handover that arrives after its timeout no longer shows as failed', async () => {
    vi.useFakeTimers();
    try {
      stop = installTvHubLink();
      const sock = FakeSocket.last!;
      sock.open();
      await vi.advanceTimersByTimeAsync(0);
      sock.receive({ t: 'welcome', devices: [{ id: 'tv-1', name: 'TV', kind: 'tv', active: true }, { id: 'desk-1', name: 'PC', kind: 'desktop', active: false }] });
      tvHubTransfer({ to: 'desk-1' });
      await vi.advanceTimersByTimeAsync(60_000);
      expect(tvHubPlayOn().transfer).toEqual({ to: 'desk-1', failed: 'timeout' });
      // The PC took over after all.
      sock.receive({ t: 'devices', devices: [{ id: 'tv-1', name: 'TV', kind: 'tv', active: false }, { id: 'desk-1', name: 'PC', kind: 'desktop', active: true }] });
      expect(tvHubPlayOn().transfer).toBeNull();
      expect(tvHubPlayOn().activeName).toBe('PC');
    } finally {
      vi.useRealTimers();
    }
  });

  it('a new sign-in that sets its fields one by one opens one connection', async () => {
    vi.useFakeTimers();
    try {
      // Signed in before; the code page signs the TV in again (as tvHub.ts does it).
      useHubStore.setState({ enabled: true, url: 'old.local:5533', token: 'old-token', deviceName: 'Old' });
      stop = installTvHubLink();
      await vi.advanceTimersByTimeAsync(0);
      const opened: string[] = [];
      class CountingSocket extends FakeSocket { constructor(url: string) { super(url); opened.push(url); } }
      vi.stubGlobal('WebSocket', CountingSocket);
      const hub = useHubStore.getState();
      hub.setUrl('hub.local:5533');
      hub.setToken('secret-token');
      hub.setDeviceName('Psysonic TV');
      hub.setJoined(true);
      hub.setEnabled(true);
      await vi.advanceTimersByTimeAsync(1_000);
      expect(opened).toEqual(['ws://hub.local:5533/ws']);
    } finally {
      vi.useRealTimers();
    }
  });

  it('does not connect without a sign-in', () => {
    FakeSocket.last = null;
    useHubStore.setState({ enabled: false, token: '' });
    stop = installTvHubLink();
    expect(FakeSocket.last).toBeNull();
    expect(useHubStore.getState().status).toBe('off');
  });

  it('keeps absolute positions in the queue window', () => {
    const queue = Array.from({ length: 400 }, (_, i) => ({ id: `t${i}` }));
    const w = tvHubQueueWindow(queue, 250);
    expect(w).toMatchObject({ index: 250, offset: 100, total: 400 });
    expect(w.tracks).toHaveLength(300);
  });
});
