import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { act, waitFor } from '@testing-library/react';
import { emit } from '@tauri-apps/api/event';
import { ChevronDown, ChevronLeft, Heart, Pause } from 'lucide-react';
import { renderWithProviders } from '@/test/helpers/renderWithProviders';
import { emitTauriEvent } from '@/test/mocks/tauri';
import { holdNativeControls, startNativeBars } from './nativeBars';
import { NATIVE_CONTROL_ATTR, type NativeControl } from './nativeControls';

interface State { order: number; inert: boolean; controls: NativeControl[] }
const states = () => vi.mocked(emit).mock.calls
  .filter(([event]) => event === 'bars:state').map(([, state]) => state as State);
const last = (): NativeControl[] => states().slice(-1)[0]?.controls ?? [];
const symbols = () => last().map(control => control.symbol);

/** The native side answers that it shows everything it was asked for. */
const answer = (ids = last().map(control => control.id)) => {
  act(() => emitTauriEvent('bars:shown', { bars: false, controls: ids }));
};

const back = vi.fn();
const press = vi.fn();
const release = vi.fn();
let stop: () => void = () => {};
let covering: Element | null = null;

function show(ui: React.ReactElement) {
  const view = renderWithProviders(ui);
  stop = startNativeBars();
  return view;
}

const Header = ({ scrolls = false, liked = false, ring = false }) => (
  <div className="app-shell" data-layout="narrow">
    <div data-testid="scroller" style={{ overflowY: 'auto' }}>
      <div style={{ position: scrolls ? 'static' : 'sticky' }}>
        <button type="button" className="mobile-round-btn" aria-label="Back" onClick={back} onPointerDown={press} onPointerUp={release}>
          <ChevronLeft />
        </button>
        <button type="button" className={`mobile-round-btn${liked ? ' is-active' : ''}`} aria-label="Love">
          <Heart fill={liked ? 'currentColor' : 'none'} />
        </button>
        {ring && <button type="button" className="mobile-round-btn" aria-label="Loading"><svg className="ring" /></button>}
      </div>
    </div>
  </div>
);

const web = (label: string) => document.querySelector<HTMLElement>(`[aria-label="${label}"]`)!;

describe('native floating buttons', () => {
  const elementFromPoint = document.elementFromPoint;

  beforeEach(() => {
    vi.clearAllMocks();
    covering = null;
    // jsdom has no layout: every button gets a place of its own, and is on top there.
    vi.spyOn(HTMLElement.prototype, 'getBoundingClientRect').mockImplementation(function rect(this: HTMLElement) {
      return new DOMRect([...document.querySelectorAll('button')].indexOf(this as HTMLButtonElement) * 50, 60, 44, 44);
    });
    document.elementFromPoint = x => covering ?? document.querySelectorAll('button')[Math.floor(x / 50)];
    vi.spyOn(HTMLElement.prototype, 'scrollHeight', 'get').mockReturnValue(2000);
    vi.spyOn(HTMLElement.prototype, 'clientHeight', 'get').mockReturnValue(700);
  });

  afterEach(() => {
    stop();
    vi.restoreAllMocks();
    document.elementFromPoint = elementFromPoint;
  });

  it('hands over the pinned buttons and hides each web one only when its twin is there', async () => {
    show(<Header />);
    await waitFor(() => expect(symbols()).toEqual(['chevron.backward', 'heart']));
    expect(last()[0]).toMatchObject({ label: 'Back', x: 0, y: 60, width: 44, style: 'round', active: false });
    expect(web('Back')).not.toHaveAttribute(NATIVE_CONTROL_ATTR);
    answer([last()[0].id]);
    expect(web('Back')).toHaveAttribute(NATIVE_CONTROL_ATTR);
    expect(web('Back')).toHaveAttribute('aria-hidden', 'true');
    expect(web('Love')).not.toHaveAttribute(NATIVE_CONTROL_ATTR);
  });

  it('leaves buttons that scroll with the page, and icons without a symbol, to the web', async () => {
    const { rerender } = show(<Header ring />);
    await waitFor(() => expect(symbols()).toEqual(['chevron.backward', 'heart']));
    answer();
    rerender(<Header scrolls />);
    window.dispatchEvent(new Event('resize'));
    await waitFor(() => expect(last()).toEqual([]));
    expect(web('Back')).not.toHaveAttribute(NATIVE_CONTROL_ATTR);
    expect(web('Back')).not.toHaveAttribute('aria-hidden');
  });

  it('a native touch presses, releases and clicks the web button', async () => {
    show(<Header />);
    await waitFor(() => expect(last()).toHaveLength(2));
    const { id } = last()[0];
    act(() => emitTauriEvent('bars:action', `control:down:${id}`));
    expect(press).toHaveBeenCalledOnce();
    act(() => emitTauriEvent('bars:action', `control:up:${id}`));
    act(() => emitTauriEvent('bars:action', `control:tap:${id}`));
    expect(release).toHaveBeenCalledOnce();
    expect(back).toHaveBeenCalledOnce();
  });

  it('follows a button that turns active', async () => {
    const { rerender } = show(<Header />);
    await waitFor(() => expect(symbols()).toContain('heart'));
    rerender(<Header liked />);
    await waitFor(() => expect(last()[1]).toMatchObject({ symbol: 'heart.fill', active: true }));
  });

  it('gives way to a sheet and to anything else that covers a button', async () => {
    show(<Header />);
    await waitFor(() => expect(last()).toHaveLength(2));
    answer();
    const sheet = document.createElement('div');
    sheet.className = 'mobile-sheet-backdrop';
    document.body.append(sheet);
    await waitFor(() => expect(last()).toEqual([]));
    expect(web('Back')).not.toHaveAttribute(NATIVE_CONTROL_ATTR);
    // A late answer from before the sheet hides nothing.
    act(() => emitTauriEvent('bars:shown', { bars: false, controls: ['c1', 'c2', 'c3'] }));
    expect(web('Back')).not.toHaveAttribute(NATIVE_CONTROL_ATTR);
    sheet.remove();
    await waitFor(() => expect(last()).toHaveLength(2));
    covering = document.body;
    window.dispatchEvent(new Event('resize'));
    await waitFor(() => expect(last()).toEqual([]));
  });

  it('under a menu only the buttons it lies on go; the others stay without taking touches', async () => {
    show(<Header />);
    await waitFor(() => expect(last()).toHaveLength(2));
    answer();
    expect(states().slice(-1)[0].inert).toBe(false);
    const menu = document.createElement('div');
    menu.className = 'context-menu';
    // Over the second button (x 50 to 94), well clear of the first.
    menu.getBoundingClientRect = () => new DOMRect(70, 60, 200, 300);
    document.body.append(menu);
    await waitFor(() => expect(symbols()).toEqual(['chevron.backward']));
    expect(states().slice(-1)[0].inert).toBe(true);
    expect(web('Back')).toHaveAttribute(NATIVE_CONTROL_ATTR);
    expect(web('Love')).not.toHaveAttribute(NATIVE_CONTROL_ATTR);
    // It finds its place late.
    menu.getBoundingClientRect = () => new DOMRect(70, 300, 200, 300);
    menu.style.top = '300px';
    await waitFor(() => expect(last()).toHaveLength(2));
    menu.remove();
    await waitFor(() => expect(states().slice(-1)[0].inert).toBe(false));
  });

  it('the player: accent play button, one glass for the footer; web again while a finger pulls it', async () => {
    const close = vi.fn();
    show(
      <div className="mobile-player" style={{ position: 'fixed' }}>
        <button type="button" className="mobile-player__close" aria-label="Close" onClick={close}><ChevronDown /></button>
        <button type="button" className="mobile-player__play" aria-label="Pause"><Pause fill="currentColor" /></button>
        <button type="button" className="mobile-footer-btn" aria-label="Love" disabled><Heart fill="none" /></button>
      </div>,
    );
    await waitFor(() => expect(last()).toHaveLength(3));
    expect(last().map(({ style, group, disabled }) => [style, group, disabled])).toEqual([
      ['round', null, false], ['prominent', null, false], ['plain', 'footer', true],
    ]);
    answer();
    const before = states().length;
    act(() => { holdNativeControls(false); holdNativeControls(true); });
    expect(last()).toEqual([]);
    // One message for the change, and each numbered: they may overtake each other on the way.
    expect(states()).toHaveLength(before + 1);
    const order = states().map(state => state.order);
    expect(order).toEqual([...new Set(order)].sort((a, b) => a - b));
    expect(web('Pause')).not.toHaveAttribute(NATIVE_CONTROL_ATTR);
    act(() => holdNativeControls(false));
    expect(last()).toHaveLength(3);
    act(() => emitTauriEvent('bars:action', 'control:swipe'));
    expect(close).toHaveBeenCalledOnce();
  });
});
