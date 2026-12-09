import { useCastQueueView } from './castQueueView';
vi.mock('@/lib/api/subsonicStreamUrl', async importOriginal => ({
  ...await importOriginal<typeof import('@/lib/api/subsonicStreamUrl')>(),
  buildOriginalStreamUrlForServer: vi.fn((_server: string, id: string) => `http://media.test/original?id=${id}`),
}));
import { useAuthStore } from '@/store/authStore';
import { savePlayQueue } from '@/lib/api/subsonicPlayQueue';
vi.mock('@/lib/api/subsonicPlayQueue', async importOriginal => ({
  ...await importOriginal<typeof import('@/lib/api/subsonicPlayQueue')>(),
  savePlayQueue: vi.fn(),
}));
import { useCastCover } from './castCover';
vi.mock('@/lib/api/audio', async importOriginal => ({
  ...await importOriginal<typeof import('@/lib/api/audio')>(),
  audioPause: vi.fn(async () => {}),
}));
import { hubArtwork, hubBrowse, hubPlayableTracks, useHubStore } from '@/features/hub';
vi.mock('@/features/hub/hubServerKeys', async importOriginal => ({
  ...await importOriginal<typeof import('@/features/hub/hubServerKeys')>(),
  currentServerKeys: vi.fn(async () => ['server-key']),
}));
vi.mock('@/features/hub/hubLibrary', async importOriginal => ({
  ...await importOriginal<typeof import('@/features/hub/hubLibrary')>(),
  hubBrowse: vi.fn(), hubArtwork: vi.fn(), hubPlayableTracks: vi.fn(),
}));
import { expect, it, vi } from 'vitest';
import { buildInfiniteQueueCandidates, usePlayerStore } from '@/features/playback';
vi.mock('@/features/playback/utils/playback/buildInfiniteQueueCandidates', () => ({
  buildInfiniteQueueCandidates: vi.fn(),
}));
import { makeTrack, seedQueue } from '@/test/helpers/factories';
import { castCommand } from './googleCast';
import { castIdOf, startCastHub } from './castHub';

it('loads adjacent tracks on the receiver without advancing the phone queue', async () => {
  vi.useFakeTimers();
  seedQueue([makeTrack({ id: 'one', title: 'First' }), makeTrack({ id: 'two', title: 'Second' })]);
  const bridge = {
    getState: () => JSON.stringify({ status: 'connected', routeId: 'nest' }),
    scan: vi.fn(), select: vi.fn(), refresh: vi.fn(), load: vi.fn(), control: vi.fn(), endSession: vi.fn(),
  };
  window.PsysonicGoogleCast = bridge;
  const stop = startCastHub();
  try {
    vi.advanceTimersByTime(1500);
    expect(bridge.load.mock.lastCall?.[0]).toContain('id=one');
    const beforeFinish = bridge.load.mock.calls.length;
    const finished = { status: 'connected', routeId: 'nest', contentId: bridge.load.mock.lastCall?.[0], finished: true };
    window.dispatchEvent(new CustomEvent('psysonic:google-cast', { detail: finished }));
    window.dispatchEvent(new CustomEvent('psysonic:google-cast', { detail: finished }));
    expect(bridge.load.mock.calls.length).toBe(beforeFinish + 1);
    expect(bridge.load.mock.lastCall?.[0]).toContain('id=two');
    castCommand('prev');
    castCommand('next');
    expect(bridge.load.mock.lastCall?.[0]).toContain('id=two');
    castCommand('prev');
    expect(bridge.load.mock.lastCall?.[0]).toContain('id=one');
    expect(usePlayerStore.getState().currentTrack?.id).toBe('one');
    const album = [makeTrack({ id: 'new-first' }), makeTrack({ id: 'new-second' })];
    usePlayerStore.getState().playTrack(album[0], album);
    expect(bridge.load.mock.lastCall?.[0]).toContain('id=new-first');
    castCommand('next');
    expect(bridge.load.mock.lastCall?.[0]).toContain('id=new-second');
    expect(usePlayerStore.getState().currentTrack?.id).toBe('one');

    const single = makeTrack({ id: 'single', albumId: 'complete' });
    vi.mocked(hubPlayableTracks).mockResolvedValue([album[0], single, album[1]]);
    usePlayerStore.getState().playTrack(single, [single]);
    castCommand('next');
    await vi.advanceTimersByTimeAsync(0);
    expect(bridge.load.mock.lastCall?.[0]).toContain('id=new-second');
    castCommand('prev');
    expect(bridge.load.mock.lastCall?.[0]).toContain('id=single');

  } finally {
    stop?.();
    delete window.PsysonicGoogleCast;
    vi.useRealTimers();
  }
});

it('answers library requests and publishes Up next as the selected receiver', async () => {
  // The receiver's castId is a real SHA-256: it settles outside the fake clock, and on a busy
  // machine later than any timer step. Slowed down here, so the test has to wait for the
  // hello itself.
  const realSetTimeout = globalThis.setTimeout;
  const digest = crypto.subtle.digest.bind(crypto.subtle);
  const slowDigest = vi.spyOn(crypto.subtle, 'digest').mockImplementation(async (algorithm, data) => {
    await new Promise(resolve => realSetTimeout(resolve, 20));
    return digest(algorithm, data);
  });
  vi.useFakeTimers();
  const original = useHubStore.getState();
  const { activeServerId: originalServer, infiniteQueueEnabled } = useAuthStore.getState();
  useAuthStore.setState({ activeServerId: 'cast-server' });
  const messages: Record<string, unknown>[] = [];
  let helloSent = () => {};
  const hello = new Promise<void>(resolve => { helloSent = resolve; });
  class Socket {
    static OPEN = 1;
    static connections: Socket[] = [];
    readyState = 1;
    onmessage?: (event: {data: string}) => Promise<void>;
    onopen?: () => void;
    constructor() { Socket.connections.push(this); }
    send(text: string) {
      const message = JSON.parse(text);
      messages.push(message);
      if (message.t === 'hello') helloSent();
    }
    close() {}
  }
  vi.stubGlobal('WebSocket', Socket);
  let contentId = '';
  const bridge = {
    getState: () => JSON.stringify({ status: 'connected', routeId: 'nest', routes: [{ id: 'nest', name: 'Bedroom', deviceId: '0123456789abcdef0123456789abcdef' }], contentId, position: 12, playing: true }),
    scan: vi.fn(), discover: vi.fn(), select: vi.fn(), refresh: vi.fn(), load: vi.fn((url: string, _title: string, _position: number, _artist: string, _album: string, _artwork: string, _duration: number, _contentType: string) => { contentId = url; }), control: vi.fn(), endSession: vi.fn(),
  };
  window.PsysonicGoogleCast = bridge;
  useHubStore.setState({ enabled: true, joined: true, status: 'connected', url: 'http://hub.test', token: 'test' });
  vi.mocked(hubArtwork).mockResolvedValue({ mime: 'image/png', data: 'test-cover' });
  seedQueue([makeTrack({ id: 'one', coverArt: 'album-cover' }), makeTrack({ id: 'two' })]);
  const stop = startCastHub();
  try {
    vi.advanceTimersByTime(1500);
    const socket = Socket.connections[0];
    expect(bridge.discover).toHaveBeenCalledWith(true);
    socket.onopen?.();
    await hello;
    expect(messages).toContainEqual(expect.objectContaining({ t: 'hello', groupCapable: false, server: ['server-key'], castId: '3eb1bd439947eb762998e566ccc2e099' }));
    const result = { albums: [{ id: 'album', name: 'Test album' }] };
    vi.mocked(hubBrowse).mockResolvedValue(result);
    await socket.onmessage?.({ data: JSON.stringify({ t: 'browse', rid: 'request1', req: { kind: 'albums' } }) });
    expect(messages).toContainEqual({ t: 'browse-result', rid: 'request1', result });
    vi.advanceTimersByTime(1500);
    for (let click = 0; click < 3; click++) {
      await socket.onmessage?.({ data: JSON.stringify({ t: 'takeover', state: { trackId: 'one' } }) });
      vi.advanceTimersByTime(1500);
    }
    await vi.advanceTimersByTimeAsync(1500);
    await Promise.resolve();
    expect(bridge.load).toHaveBeenCalledWith(
      expect.stringContaining('id=one'), expect.any(String), expect.any(Number),
      'Test Artist', 'Test Album', expect.stringMatching(/getCoverArt\.view\?id=album-cover&size=2000&/), expect.any(Number), 'audio/mpeg',
    );
    expect(messages).toContainEqual({ t: 'cover', trackId: 'one', mime: 'image/png', data: 'test-cover' });
    expect(useCastCover.getState()).toEqual({ contentId, url: 'data:image/png;base64,test-cover' });
    expect(Socket.connections).toHaveLength(1);
    const replacement = [makeTrack({ id: 'album-first' }), makeTrack({ id: 'album-second' })];
    usePlayerStore.getState().playTrack(replacement[0], replacement);
    vi.advanceTimersByTime(1500);
    expect(useCastQueueView.getState().queue).toMatchObject({ tracks: replacement, index: 0 });
    useCastQueueView.getState().queue?.playIndex(1);
    vi.advanceTimersByTime(1500);
    expect(useCastQueueView.getState().queue?.index).toBe(1);
    const nextAlbum = [makeTrack({ id: 'queued-first' }), makeTrack({ id: 'queued-second' })];
    usePlayerStore.getState().enqueue([makeTrack({ id: 'later' })]);
    usePlayerStore.getState().playNext(nextAlbum);
    vi.advanceTimersByTime(1500);
    expect(useCastQueueView.getState().queue?.tracks.map(track => track.id))
      .toEqual(['album-first', 'album-second', 'queued-first', 'queued-second', 'later']);
    expect(useCastQueueView.getState().queue?.index).toBe(1);
    useAuthStore.setState({ infiniteQueueEnabled: true });
    const standalone = makeTrack({ id: 'standalone', suffix: 'flac' });
    vi.mocked(buildInfiniteQueueCandidates).mockResolvedValue([makeTrack({ id: 'suggested' })]);
    usePlayerStore.getState().playTrack(standalone, [standalone]);
    expect(bridge.load.mock.lastCall?.[0]).toBe('http://media.test/original?id=standalone');
    expect(bridge.load.mock.lastCall?.[7]).toBe('audio/flac');
    castCommand('next');
    await vi.advanceTimersByTimeAsync(1500);
    expect(bridge.load.mock.lastCall?.[0]).toContain('id=suggested');
    expect(useCastQueueView.getState().queue?.tracks.map(track => track.id))
      .toEqual(['standalone', 'suggested']);
    const originalTracks = [makeTrack({ id: 'one' }), makeTrack({ id: 'two' })];
    usePlayerStore.getState().playTrack(originalTracks[0], originalTracks);
    vi.advanceTimersByTime(1500);
    vi.mocked(savePlayQueue).mockRejectedValueOnce(new Error('save failed'));
    await socket.onmessage?.({ data: JSON.stringify({ t: 'yield' }) });
    expect(messages).toContainEqual({ t: 'yielded', ok: false, reason: 'queue_save_failed' });
    expect(bridge.endSession).not.toHaveBeenCalled();
    await socket.onmessage?.({ data: JSON.stringify({ t: 'yield' }) });
    expect(savePlayQueue).toHaveBeenLastCalledWith(['one', 'two'], 'one', 12000, 'cast-server');
    expect(messages).toContainEqual({ t: 'yielded', ok: true });
    expect(bridge.endSession).toHaveBeenCalledOnce();

    expect(messages).toContainEqual(expect.objectContaining({ t: 'queue', queue: expect.objectContaining({ total: 2, index: 0 }) }));
  } finally {
    slowDigest.mockRestore();
    stop?.();
    delete window.PsysonicGoogleCast;
    useHubStore.setState(original);
    useAuthStore.setState({ activeServerId: originalServer, infiniteQueueEnabled });
    vi.unstubAllGlobals();
    vi.useRealTimers();
  }
});

it('derives the hub castId from the Cast device ID', async () => {
  expect(await castIdOf('0123456789abcdef0123456789abcdef')).toBe('3eb1bd439947eb762998e566ccc2e099');
  expect(await castIdOf(undefined)).toBeUndefined();
});

it('leaves the hub with the receiver when the Cast session ends, so no device stays active', async () => {
  vi.useFakeTimers();
  const original = useHubStore.getState();
  const messages: unknown[] = [];
  class Socket {
    static OPEN = 1;
    static connections: Socket[] = [];
    readyState = 1;
    closed = false;
    onmessage?: (event: {data: string}) => Promise<void>;
    onopen?: () => void;
    onclose?: () => void;
    constructor() { Socket.connections.push(this); }
    send(text: string) { messages.push(JSON.parse(text)); }
    close() { this.closed = true; this.onclose?.(); }
  }
  vi.stubGlobal('WebSocket', Socket);
  let state: Record<string, unknown> = { status: 'connected', routeId: 'nest', routes: [{ id: 'nest', name: 'Bedroom' }], playing: true };
  const bridge = {
    getState: () => JSON.stringify(state),
    scan: vi.fn(), discover: vi.fn(), select: vi.fn(), refresh: vi.fn(), load: vi.fn(), control: vi.fn(), endSession: vi.fn(),
  };
  window.PsysonicGoogleCast = bridge;
  useHubStore.setState({ enabled: true, joined: true, status: 'connected', url: 'http://hub.test', token: 'test' });
  seedQueue([makeTrack({ id: 'one' })]);
  const stop = startCastHub();
  try {
    vi.advanceTimersByTime(1500);
    const first = Socket.connections[0];
    state = { status: 'disconnected', routes: [{ id: 'nest', name: 'Bedroom' }] };
    vi.advanceTimersByTime(1500);
    expect(messages).toContainEqual({ t: 'cast-ended' });
    expect(first.closed).toBe(true);
    // The receiver is still on the network: it comes back as a fresh, inactive device.
    vi.advanceTimersByTime(1500);
    expect(Socket.connections).toHaveLength(2);
    expect(Socket.connections[1].closed).toBe(false);
  } finally {
    stop?.();
    delete window.PsysonicGoogleCast;
    useHubStore.setState(original);
    vi.unstubAllGlobals();
    vi.useRealTimers();
  }
});

it('selects the receiver again on a second takeover for the same route (hub retry)', async () => {
  vi.useFakeTimers();
  const original = useHubStore.getState();
  const messages: Record<string, unknown>[] = [];
  class Socket {
    static OPEN = 1;
    static connections: Socket[] = [];
    readyState = 1;
    onmessage?: (event: {data: string}) => Promise<void>;
    onopen?: () => void;
    constructor() { Socket.connections.push(this); }
    send(text: string) { messages.push(JSON.parse(text)); }
    close() {}
  }
  vi.stubGlobal('WebSocket', Socket);
  // The session the first takeover started ended before it connected: nothing is cast.
  const state = { status: 'disconnected', routes: [{ id: 'nest', name: 'Bedroom' }] };
  const bridge = {
    getState: () => JSON.stringify(state),
    scan: vi.fn(), discover: vi.fn(), select: vi.fn(), refresh: vi.fn(), load: vi.fn(), control: vi.fn(), endSession: vi.fn(),
  };
  window.PsysonicGoogleCast = bridge;
  useHubStore.setState({ enabled: true, joined: true, status: 'connected', url: 'http://hub.test', token: 'test' });
  seedQueue([makeTrack({ id: 'one' }), makeTrack({ id: 'two' })]);
  const stop = startCastHub();
  try {
    vi.advanceTimersByTime(1500);
    const socket = Socket.connections[0];
    const takeover = (ageMs: number) => socket.onmessage?.({ data: JSON.stringify({ t: 'takeover', ageMs, state: { trackId: 'one', positionSec: 30 } }) });
    await takeover(0);
    expect(bridge.select).toHaveBeenCalledTimes(1);
    // No `playing: true` within 8 s: the hub sends the same takeover once more.
    vi.advanceTimersByTime(8000);
    await takeover(8000);
    expect(bridge.select).toHaveBeenCalledTimes(2);
    expect(bridge.select).toHaveBeenLastCalledWith('nest');
    expect(messages).not.toContainEqual(expect.objectContaining({ t: 'takeover-failed' }));
  } finally {
    stop?.();
    delete window.PsysonicGoogleCast;
    useHubStore.setState(original);
    vi.unstubAllGlobals();
    vi.useRealTimers();
  }
});
