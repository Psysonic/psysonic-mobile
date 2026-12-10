import { useAuthStore } from '@/store/authStore';
import {
  MAX_HUB_FRAME_CHARS,
  currentServerKeys,
  currentServerName,
  deviceCompatible,
  hubArtwork,
  hubBrowse,
  hubPlayableTracks,
  inOwnRoom,
  readHubBrowseRequest,
  readHubDevices,
  readHubFrame,
  readHubRemoteState,
  readHubRoomId,
  readHubRooms,
  toHubWsUrl,
  useHubStore,
  type HubDevice,
  type HubRemoteState,
  type HubRoom,
} from '@/features/hub';
import type { Track } from '@/lib/media/trackTypes';
import { tvNativeHost } from './tvNativeHost';

/**
 * The TV as a device of the hub (psysonic-hub docs/PROTOCOL.md). The app's own hub client
 * reads the web player, which plays nothing on a TV; here the native player reports its
 * state (`hubReport`) and gets the hub's commands through `PsysonicTvNative.hub`. The device
 * token stays on this side and is never logged.
 */

const PROTOCOL = 1;
const HEARTBEAT_MS = 5_000;
const PING_MS = 25_000;
/** Nothing from the hub for this long (two unanswered pings): the connection is dead. */
const DEAD_AFTER_MS = 2 * PING_MS + 10_000;
const BACKOFF_MS = [1_000, 2_000, 5_000, 10_000, 30_000];
/** Tracks before the current one in the queue window (as the app sends it). */
const QUEUE_BEFORE = 20;
const QUEUE_MAX = 300;

type Args = Record<string, unknown>;
type Send = (msg: Record<string, unknown>) => void;

export interface TvHubTrack {
  id: string;
  title?: string;
  artist?: string;
  album?: string;
  albumId?: string | null;
  artistId?: string | null;
  coverArt?: string | null;
  durationSec?: number;
}

/** What the native player last reported. */
interface Report {
  track: TvHubTrack | null;
  positionSec: number;
  playing: boolean;
  index: number;
  queue: TvHubTrack[];
}

let report: Report = { track: null, positionSec: 0, playing: false, index: -1, queue: [] };
let reportAt = 0;
let sendFn: Send | null = null;
let lastStateKey = '';
let lastQueueJson = '';

/** A device of the hub as "Wiedergeben auf" lists it (kinds the app's own list does not know). */
export interface TvPlayOnDevice {
  id: string;
  name: string;
  kind: string;
  active: boolean;
  castFrom?: string;
  server?: string[];
  /** The player's room: one music server + account (psysonic-hub docs/PROTOCOL.md, "Rooms"). */
  room?: string;
}

/** How long a handoff may take before the list says it did not work. */
const TRANSFER_TIMEOUT_MS = 15_000;

let playOnDevices: TvPlayOnDevice[] = [];
/** The hub's devices as the app reads them, for the room rules shared with the app (hubRooms.ts). */
let hubDevices: HubDevice[] = [];
/** The hub's rooms in its order; empty from a hub without rooms. */
let hubRooms: HubRoom[] = [];
/** This TV's room as the welcome named it. */
let ownRoomId: string | null = null;
let remote: HubRemoteState | null = null;
let connected = false;
let transfer: { to: string; failed?: string } | null = null;
let transferTimer: ReturnType<typeof setTimeout> | undefined;

function readPlayOnDevices(raw: unknown): TvPlayOnDevice[] {
  if (!Array.isArray(raw)) return [];
  return raw.flatMap(entry => {
    if (!entry || typeof entry !== 'object') return [];
    const d = entry as Record<string, unknown>;
    if (typeof d.id !== 'string' || !d.id) return [];
    const kind = typeof d.kind === 'string' ? d.kind : 'desktop';
    if (kind === 'web') return []; // remotes cannot play
    return [{
      id: d.id,
      name: typeof d.name === 'string' ? d.name.slice(0, 80) : '',
      kind,
      active: d.active === true,
      ...(typeof d.castFrom === 'string' && d.castFrom ? { castFrom: d.castFrom.slice(0, 60) } : {}),
      ...(Array.isArray(d.server) ? { server: d.server.filter((k): k is string => typeof k === 'string').slice(0, 4) } : {}),
      ...(typeof d.room === 'string' && d.room ? { room: d.room.slice(0, 80) } : {}),
    }];
  }).slice(0, 32);
}

/**
 * Whether a player plays for this TV's music server. Each server (room) plays on its own: a
 * player of another one is listed, never mirrored, controlled or handed playback to.
 */
function inTvRoom(d: Pick<TvPlayOnDevice, 'room'>): boolean {
  return inOwnRoom({ devices: hubDevices, deviceId: useHubStore.getState().deviceId, room: ownRoomId }, d);
}

/** The player of this TV's room that plays, this TV included. */
function activeHere(): TvPlayOnDevice | undefined {
  return playOnDevices.find(d => d.active && inTvRoom(d));
}

/**
 * The list in sheet order: with several music servers this TV's own first (the TV on top), then
 * the others in the hub's order; with one server the TV first, then the rest as the hub sent them.
 */
function orderedPlayOn(self: string): Array<TvPlayOnDevice & { group: HubRoom | null }> {
  const selfFirst = (list: TvPlayOnDevice[]) => [...list].sort((a, b) => (a.id === self ? -1 : b.id === self ? 1 : 0));
  if (hubRooms.length < 2) return selfFirst(playOnDevices).map(d => ({ ...d, group: null }));
  const ownId = playOnDevices.find(d => d.id === self)?.room ?? ownRoomId;
  const own = hubRooms.find(r => r.id === ownId) ?? { id: ownId ?? '', active: null };
  const out: Array<TvPlayOnDevice & { group: HubRoom | null }> = selfFirst(playOnDevices.filter(inTvRoom)).map(d => ({ ...d, group: own }));
  for (const room of hubRooms) {
    if (room.id === own.id) continue;
    out.push(...playOnDevices.filter(d => d.room === room.id && !inTvRoom(d)).map(d => ({ ...d, group: room })));
  }
  // A player whose room the list does not name yet still shows, at the end.
  const shown = new Set(out.map(d => d.id));
  out.push(...playOnDevices.filter(d => !shown.has(d.id)).map(d => ({ ...d, group: null })));
  return out;
}

/**
 * The list for the player's "Wiedergeben auf" sheet: the TV first, then the others; with several
 * music servers one group each (`groupStart` opens one, under the name the user gave the server).
 */
export function tvHubPlayOn() {
  const { deviceId: self, serverCheck } = useHubStore.getState();
  const active = activeHere();
  const source = active ?? playOnDevices.find(d => d.id === self);
  let lastGroup: string | null = null;
  const devices = orderedPlayOn(self).map(d => {
    const elsewhere = !inTvRoom(d);
    const groupStart = d.group !== null && d.group.id !== lastGroup;
    lastGroup = d.group?.id ?? null;
    return {
      id: d.id,
      name: d.name,
      kind: d.kind,
      active: d.active,
      self: d.id === self,
      castFrom: d.castFrom ?? null,
      // Another server's player is not picked by design; "blocked" stays the server check within a room.
      blocked: !elsewhere && !d.active && !deviceCompatible(source, d, serverCheck !== false),
      elsewhere,
      groupStart,
      groupName: d.group?.name ?? null,
      groupN: d.group?.n ?? null,
    };
  });
  const elsewhere = active && active.id !== self ? active : null;
  return {
    connected,
    devices,
    activeName: elsewhere ? elsewhere.name : null,
    transfer: transfer ? { to: transfer.to, failed: transfer.failed ?? null } : null,
    // What the playing device reported, for the album page's "Jetzt läuft" bar as a remote.
    remote: elsewhere && remote?.from === elsewhere.id
      ? { title: remote.title ?? '', artist: remote.artist ?? '', playing: remote.playing === true }
      : null,
  };
}

/** Tells the native side that the list changed (devices, the playing one, a handoff). */
function playOnChanged() {
  toNative({ action: 'playOn', state: tvHubPlayOn() });
}

/** The state another device reported; this TV's own reports come back from the hub only as its own `from`. */
function takeRemoteState(raw: unknown) {
  const next = readHubRemoteState(raw);
  const own = next?.from === useHubStore.getState().deviceId;
  const key = (s: HubRemoteState | null) => (s ? `${s.from}|${s.trackId ?? ''}|${s.title ?? ''}|${s.playing === true}` : '');
  const before = key(remote);
  remote = own ? null : next;
  // Every few seconds a playing device repeats its state: the bar only changes with song or play/pause.
  if (key(remote) !== before) playOnChanged();
}

const REMOTE_ACTIONS = new Set(['toggle', 'next', 'prev']);

/**
 * A button of the "Jetzt läuft" bar while another device plays: the command goes to that device
 * through the hub, like from the phone; this TV does not take the music over.
 */
export function tvHubRemoteCommand(args: Args) {
  const action = typeof args.action === 'string' ? args.action : '';
  const self = useHubStore.getState().deviceId;
  const playing = activeHere();
  const to = playing && playing.id !== self ? playing.id : undefined;
  if (!REMOTE_ACTIONS.has(action) || !to || !sendFn) return { ok: false };
  sendFn({ t: 'command', to, action, args: null });
  // The bar shows the press at once; the device's next state confirms or corrects it.
  if (action === 'toggle' && remote?.from === to) {
    remote = { ...remote, playing: remote.playing !== true };
    playOnChanged();
  }
  return { ok: true };
}

function endTransfer(failed?: string) {
  clearTimeout(transferTimer);
  transfer = failed && transfer ? { to: transfer.to, failed } : null;
  playOnChanged();
}

function resetPlayOn() {
  connected = false;
  playOnDevices = [];
  hubDevices = [];
  hubRooms = [];
  ownRoomId = null;
  remote = null;
  clearTimeout(transferTimer);
  transfer = null;
  playOnChanged();
}

/** Moves playback to another device (or back to the TV). Done once the hub names it the playing one. */
export function tvHubTransfer(args: Args) {
  const to = String(args.to ?? '');
  if (!to || !sendFn) return { ok: false };
  // Music does not move between servers: a player of another one is never a target.
  const target = playOnDevices.find(d => d.id === to);
  if (target && !inTvRoom(target)) return { ok: false };
  sendFn({ t: 'transfer', to });
  clearTimeout(transferTimer);
  transfer = { to };
  transferTimer = setTimeout(() => endTransfer('timeout'), TRANSFER_TIMEOUT_MS);
  playOnChanged();
  return { ok: true };
}

/** A command for the native player. Without the native host (tests, desktop) it goes nowhere. */
function toNative(msg: Record<string, unknown>) {
  tvNativeHost()?.hub?.(JSON.stringify(msg));
}

function stateMessage() {
  const t = report.track;
  // The position moves on while nothing is reported: the hub shows it as it is now.
  const elapsed = report.playing && reportAt ? (Date.now() - reportAt) / 1000 : 0;
  return {
    t: 'state',
    state: {
      trackId: t?.id,
      title: t?.title,
      artist: t?.artist,
      album: t?.album,
      albumId: t?.albumId ?? undefined,
      artistId: t?.artistId ?? undefined,
      coverArt: t?.coverArt ?? undefined,
      durationSec: t?.durationSec,
      // Not past the song's end: the next report may come late (the song ends, the next loads).
      positionSec: Math.max(0, t?.durationSec && t.durationSec > 0
        ? Math.min(t.durationSec, report.positionSec + elapsed)
        : report.positionSec + elapsed),
      playing: report.playing,
      volume: 1,
      shuffle: false,
      repeat: 'off',
    },
  };
}

/** The part of the queue a remote shows, positions absolute (as `hubQueueWindow` makes it). */
export function tvHubQueueWindow(queue: TvHubTrack[], index: number) {
  const total = queue.length;
  const current = total === 0 ? -1 : Math.min(Math.max(0, index), total - 1);
  const offset = Math.max(0, Math.min(current - QUEUE_BEFORE, total - QUEUE_MAX));
  return {
    index: current,
    offset,
    total,
    tracks: queue.slice(offset, offset + QUEUE_MAX).map(q => ({
      id: q.id,
      title: q.title,
      artist: q.artist,
      album: q.album,
      albumId: q.albumId ?? undefined,
      artistId: q.artistId ?? undefined,
      coverArt: q.coverArt ?? undefined,
      durationSec: q.durationSec,
    })),
  };
}

function sendStateIfChanged(force = false) {
  const key = `${report.track?.id ?? ''}|${report.playing}`;
  if (!force && key === lastStateKey) return;
  lastStateKey = key;
  sendFn?.(stateMessage());
}

function sendQueueIfChanged() {
  const queue = tvHubQueueWindow(report.queue, report.index);
  const json = JSON.stringify(queue);
  if (json === lastQueueJson) return;
  lastQueueJson = json;
  sendFn?.({ t: 'queue', queue });
}

/**
 * The native player's state: on a new song, play/pause, a seek and every few seconds while it
 * plays. `queue` comes along only when the queue itself changed.
 */
export function tvHubReport(args: Args) {
  const track = (args.track && typeof args.track === 'object') ? args.track as TvHubTrack : null;
  const queue = Array.isArray(args.queue) ? args.queue as TvHubTrack[] : null;
  const seeked = args.seeked === true;
  report = {
    track,
    positionSec: Number(args.positionSec) || 0,
    playing: args.playing === true,
    index: typeof args.index === 'number' ? args.index : report.index,
    queue: queue ?? report.queue,
  };
  reportAt = Date.now();
  sendStateIfChanged(seeked);
  sendQueueIfChanged();
  return { ok: true };
}

/** The native player answered a `yield`: paused, queue saved (or not). */
export function tvHubYielded(args: Args) {
  sendFn?.({ t: 'yielded', to: args.to, ok: args.ok !== false, ...(args.reason ? { reason: args.reason } : {}) });
  return { ok: true };
}

/** The native player could not load the queue it was handed. */
export function tvHubTakeoverFailed(args: Args) {
  sendFn?.({ t: 'takeover-failed', reason: String(args.reason ?? 'queue_unavailable') });
  return { ok: true };
}

/** A song in the shape the native queue reads (`tvSongOf`). */
export function tvSongFromTrack(t: Track) {
  return {
    id: t.id,
    title: t.title,
    artist: t.artist ?? '',
    album: t.album ?? '',
    albumId: t.albumId || null,
    coverArt: t.coverArt ?? null,
    duration: t.duration ?? 0,
    suffix: t.suffix ?? null,
    track: t.track ?? null,
    starred: false,
    gainTrack: t.replayGainTrackDb ?? null,
    gainAlbum: t.replayGainAlbumDb ?? null,
    gainPeak: t.replayGainPeak ?? null,
    serverId: t.serverId ?? null,
    artistId: t.artistId ?? null,
  };
}

/** Commands the native player carries out itself. `volume` never comes: the hub drops it for a TV. */
const NATIVE_ACTIONS = new Set(['play', 'pause', 'toggle', 'next', 'prev', 'seek', 'playIndex']);

async function onCommand(action: string, args: Args) {
  if (NATIVE_ACTIONS.has(action)) {
    // The action last: an `action` inside the hub's args must not replace it.
    toNative({ ...args, action });
    return;
  }
  if (action === 'playItem') {
    const mode = args.mode === 'next' || args.mode === 'add' ? args.mode : 'play';
    const tracks = await hubPlayableTracks(args.kind, args.id).catch(() => [] as Track[]);
    if (tracks.length === 0) return;
    const index = typeof args.index === 'number' ? args.index : 0;
    toNative({ action: 'playItem', mode, index, songs: tracks.map(tvSongFromTrack) });
  }
}

async function answerBrowse(send: Send, rid: unknown, raw: unknown) {
  const req = readHubBrowseRequest(raw);
  if (!req) return send({ t: 'browse-result', rid, error: 'bad_request' });
  try {
    send({ t: 'browse-result', rid, result: await hubBrowse(req) });
  } catch {
    send({ t: 'browse-result', rid, error: 'lookup_failed' });
  }
}

async function answerArt(send: Send, rid: unknown, coverArt: unknown, size: unknown) {
  const art = await hubArtwork(coverArt, size);
  send(art ? { t: 'art', rid, ...art } : { t: 'art', rid });
}

/**
 * Keeps the TV connected while it is signed in to the hub; reconnects after a drop and when
 * the sign-in changes. Returns the stop function.
 */
export function installTvHubLink(): () => void {
  let ws: WebSocket | null = null;
  let stopped = false;
  let attempt = 0;
  let retry: ReturnType<typeof setTimeout> | undefined;
  let heartbeat: ReturnType<typeof setInterval> | undefined;
  let ping: ReturnType<typeof setInterval> | undefined;
  /** When the hub was last heard from (any message, `pong` included). */
  let lastHeard = 0;
  /** The server keys the hub last got (hello or `server`). */
  let lastServerKeys = '';
  const setRuntime = useHubStore.getState().setRuntime;

  const teardown = () => {
    clearTimeout(retry);
    clearInterval(heartbeat);
    clearInterval(ping);
    sendFn = null;
    if (ws) {
      ws.onopen = ws.onmessage = ws.onclose = ws.onerror = null;
      try { ws.close(); } catch { /* already closed */ }
      ws = null;
    }
  };

  const connect = () => {
    teardown();
    const { enabled, url, token, deviceId, deviceName } = useHubStore.getState();
    const wsUrl = toHubWsUrl(url);
    if (stopped || !enabled || !wsUrl || !token) {
      setRuntime({ status: 'off', devices: [], rooms: [], room: null });
      return;
    }
    setRuntime({ status: 'connecting' });
    const sock = new WebSocket(wsUrl);
    ws = sock;
    const send: Send = msg => { if (sock.readyState === WebSocket.OPEN) sock.send(JSON.stringify(msg)); };

    sock.onopen = () => {
      void currentServerKeys().then(server => {
        if (ws !== sock) return;
        // The hub names this server's room after it; an address or user name is never sent.
        const serverName = currentServerName();
        lastServerKeys = JSON.stringify([server, serverName]);
        send({ t: 'hello', v: PROTOCOL, token, deviceId, name: deviceName, kind: 'tv', server, ...(serverName ? { serverName } : {}) });
      });
    };

    sock.onmessage = ev => {
      lastHeard = Date.now();
      const m = readHubFrame(ev.data);
      if (!m) {
        if (typeof ev.data === 'string' && ev.data.length > MAX_HUB_FRAME_CHARS) console.error('[psysonic-tv-hub] dropped an oversized message');
        return;
      }
      const args = (typeof m.args === 'object' && m.args !== null && !Array.isArray(m.args)) ? m.args as Args : {};
      try {
        switch (m.t) {
          case 'welcome':
            attempt = 0;
            sendFn = send;
            connected = true;
            playOnDevices = readPlayOnDevices(m.devices);
            hubDevices = readHubDevices(m.devices);
            hubRooms = readHubRooms(m.rooms);
            ownRoomId = readHubRoomId(m.room);
            remote = null;
            takeRemoteState(m.state);
            playOnChanged();
            setRuntime({ status: 'connected', devices: hubDevices, rooms: hubRooms, room: ownRoomId, serverCheck: m.serverCheck !== false });
            lastStateKey = '';
            lastQueueJson = '';
            sendStateIfChanged(true);
            sendQueueIfChanged();
            clearInterval(heartbeat);
            heartbeat = setInterval(() => { if (report.playing) sendStateIfChanged(true); }, HEARTBEAT_MS);
            clearInterval(ping);
            ping = setInterval(() => {
              // The hub answers every ping. Nothing heard for two rounds: the connection is
              // dead without a close (a router dropped it, Wi-Fi changed), so it is rebuilt.
              if (Date.now() - lastHeard > DEAD_AFTER_MS) return lost(sock, 1006);
              send({ t: 'ping' });
            }, PING_MS);
            break;
          case 'devices':
            hubDevices = readHubDevices(m.devices);
            hubRooms = readHubRooms(m.rooms);
            setRuntime({ devices: hubDevices, rooms: hubRooms });
            playOnDevices = readPlayOnDevices(m.devices);
            // The target plays: done, also after a timeout (a slow device took over after all).
            if (transfer && playOnDevices.some(d => d.id === transfer?.to && d.active)) endTransfer();
            else playOnChanged();
            break;
          case 'state':
            takeRemoteState(m.state);
            break;
          case 'transfer-failed':
            if (transfer && transfer.to === m.to) endTransfer(String(m.reason ?? 'failed').slice(0, 40));
            break;
          case 'command':
            void onCommand(String(m.action ?? ''), args);
            break;
          case 'yield':
            toNative({ action: 'yield', to: m.to });
            break;
          case 'takeover':
            {
              // Where the other device stopped and how long ago: the server only has its last save.
              const st = (typeof m.state === 'object' && m.state !== null ? m.state : {}) as Record<string, unknown>;
              toNative({
                action: 'takeover',
                from: m.from,
                fresh: m.fresh === true,
                trackId: typeof st.trackId === 'string' ? st.trackId : null,
                positionSec: typeof st.positionSec === 'number' && Number.isFinite(st.positionSec) ? st.positionSec : null,
                playing: st.playing === true,
                ageMs: typeof m.ageMs === 'number' && Number.isFinite(m.ageMs) ? m.ageMs : 0,
              });
            }
            break;
          case 'browse':
            void answerBrowse(send, m.rid, m.req);
            break;
          case 'art-request':
            void answerArt(send, m.rid, m.coverArt, m.size);
            break;
        }
      } catch {
        // One message this side cannot handle must not end the handling of the later ones.
      }
    };

    sock.onclose = ev => lost(sock, ev.code);
    sock.onerror = () => { /* onclose retries */ };
  };

  /** [sock] closed (or went silent): status, and a new attempt unless the hub refused this TV. */
  const lost = (sock: WebSocket, code: number) => {
    if (stopped || ws !== sock) return;
    resetPlayOn();
    clearInterval(heartbeat);
    clearInterval(ping);
    sendFn = null;
    // A silent socket may never fire its own close: it is let go here.
    sock.onopen = sock.onmessage = sock.onclose = sock.onerror = null;
    try { sock.close(); } catch { /* already closed */ }
    ws = null;
    if (code === 4005) return setRuntime({ status: 'unauthorized', devices: [], rooms: [], room: null });
    if (code === 4004) return setRuntime({ status: 'incompatible', devices: [], rooms: [], room: null });
    setRuntime({ status: 'error', devices: [], rooms: [], room: null });
    const refused = code === 4011 || code === 4010;
    retry = setTimeout(connect, refused ? 60_000 : BACKOFF_MS[Math.min(attempt++, BACKOFF_MS.length - 1)]);
  };

  // Another music server or account on the TV: the hub compares server keys before a handoff.
  let serverTimer: ReturnType<typeof setTimeout> | undefined;
  const unsubServer = useAuthStore.subscribe((s, prev) => {
    if (s.activeServerId === prev.activeServerId && s.servers === prev.servers) return;
    clearTimeout(serverTimer);
    serverTimer = setTimeout(() => {
      void currentServerKeys().then(server => {
        const serverName = currentServerName();
        const json = JSON.stringify([server, serverName]);
        if (json === lastServerKeys || !sendFn) return;
        lastServerKeys = json;
        sendFn({ t: 'server', server, ...(serverName ? { serverName } : {}) });
      });
    }, 300);
  });

  // A sign-in sets address, token, name and switch one after another: one connection for all
  // of them, not one per field (three in a row before, the first with the old token).
  let settingsTimer: ReturnType<typeof setTimeout> | undefined;
  const unsub = useHubStore.subscribe((s, prev) => {
    if (s.enabled !== prev.enabled || s.url !== prev.url || s.token !== prev.token || s.deviceName !== prev.deviceName) {
      clearTimeout(settingsTimer);
      settingsTimer = setTimeout(() => {
        attempt = 0;
        connect();
      }, 50);
    }
  });
  // The network is back (Wi-Fi reconnected after a sleep): try now, not after the backoff,
  // which had grown to 30 s by then.
  const onOnline = () => {
    if (stopped || ws) return;
    attempt = 0;
    connect();
  };
  window.addEventListener('online', onOnline);
  connect();

  return () => {
    stopped = true;
    window.removeEventListener('online', onOnline);
    clearTimeout(settingsTimer);
    unsub();
    unsubServer();
    clearTimeout(serverTimer);
    teardown();
    resetPlayOn();
    setRuntime({ status: 'off', devices: [], rooms: [], room: null });
  };
}
