import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { act, renderHook } from '@testing-library/react';
import { letterAtTop, useLetterInView } from '@/features/artist/hooks/useLetterInView';

/** A scroller whose view starts 200 px down the screen, with rows of 64 px. */
function scroller(letters: string[]) {
  const el = document.createElement('div');
  el.getBoundingClientRect = () => ({ top: 200 }) as DOMRect;
  letters.forEach((letter, i) => {
    const row = document.createElement('div');
    row.setAttribute('data-letter', letter);
    row.getBoundingClientRect = vi.fn(() => ({ bottom: 200 + (i + 1) * 64 - el.scrollTop }) as DOMRect);
    el.append(row);
  });
  return el;
}

describe('letterAtTop', () => {
  it('is none at the very top', () => {
    expect(letterAtTop(scroller(['A', 'B']))).toBeNull();
  });

  it('is the letter of the first row still in view', () => {
    const el = scroller(['A', 'A', 'B', 'C']);
    el.scrollTop = 70;
    expect(letterAtTop(el)).toBe('A');
    el.scrollTop = 130;
    expect(letterAtTop(el)).toBe('B');
  });

  it('skips a row of which only the gap below it is left', () => {
    const el = scroller(['A', 'B']);
    el.scrollTop = 64 - 20;
    expect(letterAtTop(el)).toBe('B');
  });
});

describe('useLetterInView', () => {
  beforeEach(() => { vi.useFakeTimers(); });
  afterEach(() => { vi.useRealTimers(); });

  it('follows the list, reading it once for a burst of scroll events', () => {
    const el = scroller(['A', 'B', 'C']);
    const { result } = renderHook(() => useLetterInView(el, true));
    act(() => { vi.advanceTimersByTime(100); });
    expect(result.current).toBeNull();

    const read = vi.mocked(el.children[0].getBoundingClientRect);
    read.mockClear();
    el.scrollTop = 140;
    for (let i = 0; i < 5; i++) el.dispatchEvent(new Event('scroll'));
    act(() => { vi.advanceTimersByTime(100); });
    expect(result.current).toBe('C');
    expect(read).toHaveBeenCalledTimes(1);
  });

  it('shows no letter while a filter is on', () => {
    const el = scroller(['A', 'B']);
    el.scrollTop = 70;
    const { result, rerender } = renderHook(({ on }) => useLetterInView(el, on), { initialProps: { on: true } });
    act(() => { vi.advanceTimersByTime(100); });
    expect(result.current).toBe('B');
    rerender({ on: false });
    expect(result.current).toBeNull();
  });
});
