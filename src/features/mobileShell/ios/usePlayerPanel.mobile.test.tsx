import { afterEach, describe, expect, it, vi } from 'vitest';
import { useRef } from 'react';
import { act, render } from '@testing-library/react';
import { usePlayerPanel } from './usePlayerPanel';

function Player({ present }: { present: boolean }) {
  const column = useRef<HTMLDivElement>(null);
  const title = useRef<HTMLDivElement>(null);
  usePlayerPanel(column, title, present);
  return <div ref={column} data-testid="column"><div ref={title} data-testid="title" /></div>;
}

const vars = () => ['top', 'left', 'right']
  .map(side => document.documentElement.style.getPropertyValue(`--player-panel-${side}`));

describe('the panel for sheets over the sideways player', () => {
  afterEach(() => vi.restoreAllMocks());

  it('follows the right column from below the title, and goes with the player', () => {
    let left = 438;
    vi.spyOn(window, 'innerWidth', 'get').mockReturnValue(852);
    vi.spyOn(HTMLElement.prototype, 'getBoundingClientRect').mockImplementation(function rect(this: HTMLElement) {
      return this.dataset.testid === 'title' ? new DOMRect(left, 60, 355, 55) : new DOMRect(left, 54, 355, 318);
    });
    const { rerender, unmount } = render(<Player present />);
    expect(vars()).toEqual(['115px', '438px', '59px']);
    // Turned the other way round.
    left = 400;
    act(() => { window.dispatchEvent(new Event('resize')); });
    expect(vars()).toEqual(['115px', '400px', '97px']);
    rerender(<Player present={false} />);
    expect(vars()).toEqual(['', '', '']);
    unmount();
  });
});
