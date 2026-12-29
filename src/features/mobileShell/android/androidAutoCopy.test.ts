import { beforeEach, describe, expect, it } from 'vitest';
import type { CarSnapshot } from './androidAutoSnapshot';
import { carCopyWorthSaving, carServersKey, forgetCarCopy, noteCarCopySaved } from './androidAutoCopy';

const copy = (over: Partial<CarSnapshot> = {}): CarSnapshot => ({
  v: 1, savedAt: 1, hint: { title: '', subtitle: '' }, incomplete: false,
  lists: { tabs: { sections: [] } }, plays: { random: [{} as never] }, stations: {}, ...over,
});

describe('which copy is kept for the car', () => {
  beforeEach(() => { localStorage.clear(); });

  it('saves a full copy', () => {
    expect(carCopyWorthSaving(copy(), 'a')).toBe(true);
  });

  it('never saves one that plays nothing', () => {
    expect(carCopyWorthSaving(copy({ plays: {} }), 'a')).toBe(false);
  });

  it('keeps the earlier one of the same server when lists are missing', () => {
    noteCarCopySaved('a');
    expect(carCopyWorthSaving(copy({ incomplete: true }), 'a')).toBe(false);
    // None yet, or one of another server: some lists beat none.
    expect(carCopyWorthSaving(copy({ incomplete: true }), 'b')).toBe(true);
    forgetCarCopy();
    expect(carCopyWorthSaving(copy({ incomplete: true }), 'a')).toBe(true);
  });

  it('belongs to one login: another server, address or user makes it stale', () => {
    const state = (over: object = {}, active = 'a') => ({
      isLoggedIn: true,
      activeServerId: active,
      servers: [{ id: 'a', name: 'A', url: 'http://one', username: 'u', password: 'p', ...over }],
    });
    const key = carServersKey(state());
    expect(carServersKey(state({ name: 'Renamed' }))).toBe(key);
    expect(carServersKey(state({}, 'b'))).not.toBe(key);
    expect(carServersKey(state({ username: 'v' }))).not.toBe(key);
    expect(carServersKey(state({ password: 'q' }))).not.toBe(key);
    expect(carServersKey({ ...state(), isLoggedIn: false })).toBe('');
    // The key is written to storage: no password in it.
    expect(carServersKey(state({ password: 'hunter2' }))).not.toContain('hunter2');
  });
});
