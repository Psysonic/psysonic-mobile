import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { act, screen, waitFor } from '@testing-library/react';
import { emit } from '@tauri-apps/api/event';
import { useLocation } from 'react-router';
import { renderWithProviders } from '@/test/helpers/renderWithProviders';
import { resetAllStores } from '@/test/helpers/storeReset';
import { makeTrack, seedQueue } from '@/test/helpers/factories';
import { emitTauriEvent, registerDefaultCoverInvokeHandlers } from '@/test/mocks/tauri';
import { usePlayerStore } from '@/features/playback';
import { OPEN_SEARCH_EVENT } from '@/lib/dom/openSearch';
import { MOBILE_BARS_ATTR } from '../hooks/useCollapseBarsOnScroll';
import MobileMiniPlayer from '../components/MobileMiniPlayer';
import MobileTabBar from '../components/MobileTabBar';
import { NATIVE_BARS_ATTR, startNativeBars } from './nativeBars';

interface State {
  visible: boolean;
  folded: boolean;
  inert: boolean;
  tabs: Array<{ id: string; label: string }>;
  active: string | null;
  player: { title: string; playing: boolean; extra: { kind: string } | null } | null;
}

const states = () => vi.mocked(emit).mock.calls
  .filter(([event]) => event === 'bars:state')
  .map(([, state]) => state as State);
const last = () => states()[states().length - 1];
const root = document.documentElement;

function Location() {
  return <div data-testid="location">{useLocation().pathname}</div>;
}

let stop: () => void = () => {};

function renderBars() {
  const view = renderWithProviders(<><MobileMiniPlayer /><MobileTabBar /><Location /></>, { route: '/' });
  stop = startNativeBars();
  return view;
}

/** The native side answers that its bars are on screen. */
async function nativeReady() {
  await waitFor(() => expect(last()?.visible).toBe(true));
  act(() => emitTauriEvent('bars:shown', { bars: true, controls: [] }));
}

describe('native bars', () => {
  beforeEach(() => {
    resetAllStores();
    registerDefaultCoverInvokeHandlers();
    vi.mocked(emit).mockClear();
  });

  afterEach(() => {
    stop();
    document.querySelectorAll('.mobile-sheet-backdrop').forEach(node => node.remove());
    root.removeAttribute(MOBILE_BARS_ATTR);
    root.removeAttribute('data-mobile-selecting');
  });

  it('tells the native side the five tabs and what plays', async () => {
    seedQueue([makeTrack({ title: 'Track One' })]);
    renderBars();
    await waitFor(() => expect(last()).toMatchObject({
      visible: true,
      folded: false,
      active: 'mainstage',
      player: { title: 'Track One', extra: { kind: 'next' } },
    }));
    expect(last().tabs.map(tab => tab.id)).toEqual(['mainstage', 'library', 'orbit', 'playlists', 'search']);
  });

  it('the web bars stay until the native ones are on screen, then VoiceOver skips them', async () => {
    const { container } = renderBars();
    await waitFor(() => expect(last()?.visible).toBe(true));
    expect(root).not.toHaveAttribute(NATIVE_BARS_ATTR);
    expect(container.querySelector('.mobile-tabbar')).not.toHaveAttribute('aria-hidden');
    act(() => emitTauriEvent('bars:shown', { bars: false, controls: [] }));
    expect(root).not.toHaveAttribute(NATIVE_BARS_ATTR);
    act(() => emitTauriEvent('bars:shown', { bars: true, controls: [] }));
    expect(root).toHaveAttribute(NATIVE_BARS_ATTR);
    expect(container.querySelector('.mobile-tabbar')).toHaveAttribute('aria-hidden', 'true');
  });

  it('a native tap runs what the web button runs', async () => {
    seedQueue([makeTrack({ title: 'Track One' })]);
    const togglePlay = vi.fn();
    const next = vi.fn();
    usePlayerStore.setState({ togglePlay, next });
    const search = vi.fn();
    window.addEventListener(OPEN_SEARCH_EVENT, search);
    renderBars();
    await nativeReady();

    act(() => emitTauriEvent('bars:action', 'player:toggle'));
    expect(togglePlay).toHaveBeenCalledOnce();
    act(() => emitTauriEvent('bars:action', 'player:next'));
    expect(next).toHaveBeenCalledOnce();
    act(() => emitTauriEvent('bars:action', 'tab:search'));
    expect(search).toHaveBeenCalledOnce();
    act(() => emitTauriEvent('bars:action', 'tab:library'));
    expect(screen.getByTestId('location')).toHaveTextContent('/library');
    act(() => emitTauriEvent('bars:action', 'player:open'));
    expect(screen.getByTestId('location')).toHaveTextContent('/now-playing');
    window.removeEventListener(OPEN_SEARCH_EVENT, search);
  });

  it('a native tap that comes just after a menu opened only closes the menu', async () => {
    renderBars();
    await nativeReady();
    const menu = document.createElement('div');
    menu.className = 'context-menu';
    document.body.append(menu);
    const close = vi.fn(() => menu.remove());
    document.addEventListener('mousedown', close, { once: true });
    act(() => emitTauriEvent('bars:action', 'control:up:c1'));
    expect(close).not.toHaveBeenCalled();
    act(() => emitTauriEvent('bars:action', 'tab:library'));
    expect(close).toHaveBeenCalledOnce();
    expect(screen.getByTestId('location')).toHaveTextContent(/^\/$/);
    act(() => emitTauriEvent('bars:action', 'tab:library'));
    expect(screen.getByTestId('location')).toHaveTextContent('/library');
  });

  it('takes the places of the native tabs for the web ones', async () => {
    const { container } = renderBars();
    await waitFor(() => expect(last()?.visible).toBe(true));
    const nav = container.querySelector<HTMLElement>('.mobile-tabbar__tabs')!;
    act(() => emitTauriEvent('bars:shown', { bars: true, controls: [], tabs: [] }));
    expect(nav).not.toHaveAttribute('data-native-places');
    act(() => emitTauriEvent('bars:shown', { bars: true, controls: [], tabs: [25, 95, 100, 84, 164, 84, 229, 84, 293, 84] }));
    expect(nav).toHaveAttribute('data-native-places');
    expect(nav.style.getPropertyValue('--tab-1-left')).toBe('25px');
    expect(nav.style.getPropertyValue('--tab-5-width')).toBe('84px');
  });

  it('folded, a tap on the circle brings the tabs back and stays on the page', async () => {
    renderBars();
    await nativeReady();
    act(() => root.setAttribute(MOBILE_BARS_ATTR, 'collapsed'));
    await waitFor(() => expect(last().folded).toBe(true));
    act(() => emitTauriEvent('bars:action', 'tab:library'));
    expect(screen.getByTestId('location')).toHaveTextContent(/^\/$/);
    expect(root).not.toHaveAttribute(MOBILE_BARS_ATTR);
  });

  it('a sheet or a selection sends them away, and closing it brings them back', async () => {
    renderBars();
    await nativeReady();
    const sheet = document.createElement('div');
    sheet.className = 'mobile-sheet-backdrop';
    document.body.append(sheet);
    await waitFor(() => expect(last().visible).toBe(false));
    expect(root).not.toHaveAttribute(NATIVE_BARS_ATTR);
    // A late answer from before the sheet must not hide the web bars under it.
    act(() => emitTauriEvent('bars:shown', { bars: true, controls: [] }));
    expect(root).not.toHaveAttribute(NATIVE_BARS_ATTR);
    sheet.remove();
    await waitFor(() => expect(last().visible).toBe(true));
    root.setAttribute('data-mobile-selecting', '');
    await waitFor(() => expect(last().visible).toBe(false));
  });

  it('the web bars sliding over each other while they fold do not count as covered', async () => {
    seedQueue([makeTrack({ title: 'Track One' })]);
    renderBars();
    await nativeReady();
    const box = vi.spyOn(HTMLElement.prototype, 'getBoundingClientRect')
      .mockReturnValue(new DOMRect(21, 800, 360, 50));
    const player = document.querySelector('.mobile-miniplayer')!;
    const before = document.elementFromPoint;
    document.elementFromPoint = () => player;
    act(() => root.setAttribute(MOBILE_BARS_ATTR, 'collapsed'));
    await waitFor(() => expect(last().folded).toBe(true));
    expect(last().visible).toBe(true);
    expect(root).toHaveAttribute(NATIVE_BARS_ATTR);
    // Anything else over them does.
    document.elementFromPoint = () => document.body;
    window.dispatchEvent(new Event('resize'));
    await waitFor(() => expect(last().visible).toBe(false));
    document.elementFromPoint = before;
    box.mockRestore();
  });

  it('a menu on the bars sends them away, one beside them does not', async () => {
    const { container } = renderBars();
    await nativeReady();
    const bar = container.querySelector<HTMLElement>('.mobile-tabbar__tabs')!;
    bar.getBoundingClientRect = () => new DOMRect(21, 800, 360, 60);
    const before = document.elementFromPoint;
    document.elementFromPoint = () => bar;
    const menu = document.createElement('div');
    menu.className = 'context-menu';
    menu.getBoundingClientRect = () => new DOMRect(100, 200, 286, 400);
    document.body.append(menu);
    await waitFor(() => expect(last()).toMatchObject({ inert: true, visible: true }));
    menu.getBoundingClientRect = () => new DOMRect(100, 420, 286, 400);
    menu.style.top = '420px';
    await waitFor(() => expect(last().visible).toBe(false));
    menu.remove();
    await waitFor(() => expect(last()).toMatchObject({ inert: false, visible: true }));
    document.elementFromPoint = before;
  });

  it('pages without the tab bar (player, login) have no native bars', async () => {
    const { unmount } = renderBars();
    await nativeReady();
    unmount();
    await waitFor(() => expect(last().visible).toBe(false));
  });
});
