import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { answerCarList, onCarListsChanged, reportFailedCarLists, _resetCarListAnswersForTest, LIST_ANSWER_LIMIT_MS } from './carListAnswers';
import type { CarPlayList } from './carListTypes';

const list = (title: string): CarPlayList => ({ sections: [{ items: [{ node: 'album|srv|a', title, browse: true }] }] });
const failed: CarPlayList = { sections: [], failed: true, emptyText: 'no answer' };
const answer = (node: string, load: () => Promise<CarPlayList>, scope = 'srv') =>
  answerCarList({ node, scope, keep: true, load, failed: () => failed });

describe('answerCarList', () => {
  beforeEach(() => {
    vi.useFakeTimers();
    _resetCarListAnswersForTest();
  });
  afterEach(() => vi.useRealTimers());

  it('answers with a text when loading fails', async () => {
    expect(await answer('albums', async () => { throw new Error('offline'); })).toBe(failed);
  });

  it('answers with a text before the car gives up on a list that hangs', async () => {
    const pending = answer('albums', () => new Promise(() => {}));
    await vi.advanceTimersByTimeAsync(LIST_ANSWER_LIMIT_MS);
    expect(await pending).toBe(failed);
    expect(LIST_ANSWER_LIMIT_MS).toBeLessThan(10_000);
  });

  it('shows the list it had when a reload fails, but not one of another library', async () => {
    await answer('albums', async () => list('Record'));
    const fail = async () => { throw new Error('offline'); };
    expect((await answer('albums', fail)).sections[0].items[0].title).toBe('Record');
    expect(await answer('albums', fail, 'other')).toBe(failed);
  });

  it('a late list is reported once and handed out on the next request without loading again', async () => {
    const changed = vi.fn();
    const off = onCarListsChanged(changed);
    let finish!: (value: CarPlayList) => void;
    const pending = answer('albums', () => new Promise(resolve => { finish = resolve; }));
    await vi.advanceTimersByTimeAsync(LIST_ANSWER_LIMIT_MS);
    await pending;
    finish(list('Late'));
    await vi.advanceTimersByTimeAsync(2000);
    expect(changed).toHaveBeenCalledExactlyOnceWith(['albums']);

    const load = vi.fn(async () => list('Fresh'));
    expect((await answer('albums', load)).sections[0].items[0].title).toBe('Late');
    expect(load).not.toHaveBeenCalled();
    expect((await answer('albums', load)).sections[0].items[0].title).toBe('Fresh');
    off();
  });

  it('asks for the lists that failed again once the server is back', async () => {
    const changed = vi.fn();
    const off = onCarListsChanged(changed);
    const fail = async () => { throw new Error('offline'); };
    await answer('radio', fail);
    await answer('albums', fail);
    await answer('albums', async () => list('Record'));
    reportFailedCarLists();
    await vi.advanceTimersByTimeAsync(2000);
    expect(changed).toHaveBeenCalledExactlyOnceWith(['radio']);
    off();
  });
});
