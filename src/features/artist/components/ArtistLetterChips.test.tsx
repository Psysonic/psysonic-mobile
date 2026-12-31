import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { act, screen } from '@testing-library/react';
import { renderWithProviders } from '@/test/helpers/renderWithProviders';
import ArtistLetterChips from '@/features/artist/components/ArtistLetterChips';

function scrollerAt(letter: string) {
  const el = document.createElement('div');
  const row = document.createElement('div');
  row.setAttribute('data-letter', letter);
  row.getBoundingClientRect = () => ({ bottom: 100 }) as DOMRect;
  el.append(row);
  el.scrollTop = 500;
  return el;
}

const isMarked = (name: string) => screen.getByRole('button', { name }).classList.contains('btn-sort-active');

describe('ArtistLetterChips', () => {
  beforeEach(() => { vi.useFakeTimers(); });
  afterEach(() => { vi.useRealTimers(); });

  it('marks the letter in view without choosing it as the filter', () => {
    const onSelect = vi.fn();
    renderWithProviders(<ArtistLetterChips letterFilter="ALL" onSelect={onSelect} scrollEl={scrollerAt('B')} />);
    act(() => { vi.advanceTimersByTime(100); });

    expect(isMarked('B')).toBe(true);
    expect(isMarked('All')).toBe(false);
    expect(screen.getByRole('button', { name: 'All' })).toHaveAttribute('aria-pressed', 'true');
    expect(screen.getByRole('button', { name: 'B' })).toHaveAttribute('aria-pressed', 'false');
    expect(onSelect).not.toHaveBeenCalled();
  });

  it('keeps the chosen letter marked while it filters', () => {
    renderWithProviders(<ArtistLetterChips letterFilter="M" onSelect={vi.fn()} scrollEl={scrollerAt('B')} />);
    act(() => { vi.advanceTimersByTime(100); });

    expect(isMarked('M')).toBe(true);
    expect(isMarked('B')).toBe(false);
  });

  it('filters on a tap', () => {
    const onSelect = vi.fn();
    renderWithProviders(<ArtistLetterChips letterFilter="ALL" onSelect={onSelect} scrollEl={null} />);
    act(() => { screen.getByRole('button', { name: 'C' }).click(); });
    expect(onSelect).toHaveBeenCalledWith('C');
  });
});
