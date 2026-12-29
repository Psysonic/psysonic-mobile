/**
 * ⚠️ Android territory. Which copy of the car's lists (`androidAutoSnapshot.ts`) is kept: a
 * poorer one never replaces a fuller one of the same login, and one of another login goes.
 */
import md5 from 'md5';
import type { ServerProfile } from '@/store/authStoreTypes';

/** The login the saved copy belongs to (`carServersKey`). */
const SAVED_KEY = 'psysonic-car-copy';

/** The part of a copy (`CarSnapshot`) that decides whether it is worth keeping. */
interface CopyContents {
  plays: object;
  stations: object;
  incomplete: boolean;
}

type ServerLogin = Pick<ServerProfile, 'id' | 'url' | 'alternateUrl' | 'username' | 'password'>;

/** The logins the copy's stream addresses are made of, as a fingerprint; '' when logged out. */
export function carServersKey(auth: {
  isLoggedIn: boolean;
  activeServerId: string | null;
  servers: readonly ServerLogin[];
}): string {
  if (!auth.isLoggedIn || !auth.activeServerId) return '';
  return md5(JSON.stringify([
    auth.activeServerId,
    auth.servers.map(s => [s.id, s.url, s.alternateUrl ?? '', s.username, s.password]),
  ]));
}

export function savedCarCopyKey(): string {
  return localStorage.getItem(SAVED_KEY) ?? '';
}

export function noteCarCopySaved(key: string): void {
  localStorage.setItem(SAVED_KEY, key);
}

export function forgetCarCopy(): void {
  localStorage.removeItem(SAVED_KEY);
}

/** Built while the server was away, a copy has gaps, or nothing to play at all. */
export function carCopyWorthSaving(copy: CopyContents, key: string): boolean {
  if (Object.keys(copy.plays).length === 0 && Object.keys(copy.stations).length === 0) return false;
  return !copy.incomplete || savedCarCopyKey() !== key;
}
