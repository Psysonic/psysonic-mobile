import { toHubWsUrl, useHubStore } from '@/features/hub';
import { tvHubScrobbleState } from './tvScrobble';

type Args = Record<string, unknown>;

/**
 * Quick Connect for the TV (psysonic-hub docs/PROTOCOL.md, "Quick Connect"): the TV asks the hub
 * for a six-digit code, shows it, and polls until someone signed in confirms it. The secret and
 * the token stay on this side; the native screens only ever see the code and the outcome.
 */
let pending: { address: string; base: string; secret: string; name: string } | null = null;

/** The hub's http(s) origin for an address as typed (`192.168.1.5:5533`, `https://hub.example`). */
export function tvHubHttpBase(address: string): string | null {
  const ws = toHubWsUrl(address);
  if (!ws) return null;
  const u = new URL(ws);
  u.protocol = u.protocol === 'wss:' ? 'https:' : 'http:';
  return `${u.protocol}//${u.host}`;
}

/** `482913` → `482 913`, as the protocol says the TV shows it. */
export function tvHubFormatCode(code: string): string {
  const digits = code.replace(/\D/g, '');
  return digits.length === 6 ? `${digits.slice(0, 3)} ${digits.slice(3)}` : digits;
}

function hostOf(address: string): string {
  const base = tvHubHttpBase(address);
  return base ? base.replace(/^https?:\/\//, '') : address;
}

/** What the settings show: signed in or not, the hub's host, the name and the live connection. */
export function tvHubState() {
  const s = useHubStore.getState();
  const signedIn = s.enabled && !!s.url && !!s.token;
  return {
    signedIn,
    host: s.url ? hostOf(s.url) : '',
    deviceName: s.deviceName,
    status: s.status,
    devices: s.devices.length,
    scrobble: tvHubScrobbleState(),
  };
}

async function post(url: string, body: unknown): Promise<Response> {
  return fetch(url, { method: 'POST', headers: { 'content-type': 'application/json' }, body: JSON.stringify(body) });
}

/** Asks the hub at `address` for a code. Answers the code to show, or an error word. */
export async function tvHubStart(args: Args) {
  const address = String(args.address ?? '').trim();
  const name = String(args.name ?? '').trim() || useHubStore.getState().deviceName;
  const base = tvHubHttpBase(address);
  if (!base) return { error: 'bad_address' };
  let res: Response;
  try {
    res = await post(`${base}/quick-connect/start`, { name });
  } catch {
    return { error: 'unreachable' };
  }
  if (res.status === 429) return { error: 'too_many' };
  if (!res.ok) return { error: 'failed' };
  const j = await res.json() as { code?: string; secret?: string; expiresIn?: number; interval?: number };
  if (!j.code || !j.secret) return { error: 'failed' };
  pending = { address, base, secret: j.secret, name };
  return {
    code: tvHubFormatCode(j.code),
    expiresIn: j.expiresIn ?? 300,
    interval: j.interval ?? 2,
    host: hostOf(address),
    name,
  };
}

/** One poll. On `approved` the hub address, token and name are saved and the hub switched on. */
export async function tvHubPoll() {
  const p = pending;
  if (!p) return { status: 'none' };
  let res: Response;
  try {
    res = await post(`${p.base}/quick-connect/poll`, { secret: p.secret });
  } catch {
    return { status: 'pending' };
  }
  if (res.status === 404) {
    if (pending === p) pending = null;
    return { status: 'expired' };
  }
  if (!res.ok) return { status: 'pending' };
  const j = await res.json() as { status?: string; token?: string };
  if (j.status === 'approved' && j.token) {
    if (pending === p) pending = null;
    const hub = useHubStore.getState();
    hub.setUrl(p.address);
    hub.setToken(j.token);
    hub.setDeviceName(p.name);
    hub.setJoined(true);
    hub.setEnabled(true);
    return { status: 'approved' };
  }
  return { status: 'pending' };
}

/** Leaves the waiting code alone on the hub (it runs out by itself) and forgets it here. */
export function tvHubCancel() {
  pending = null;
  return { ok: true };
}

/** Signs the TV out of the hub: the token is dropped, a new code signs it in again. */
export function tvHubSignOut() {
  pending = null;
  const hub = useHubStore.getState();
  hub.setEnabled(false);
  hub.setToken('');
  return tvHubState();
}
