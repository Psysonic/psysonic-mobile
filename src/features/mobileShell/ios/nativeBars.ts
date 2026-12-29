import { useEffect, useSyncExternalStore, type RefObject } from 'react';
import { emit, listen } from '@tauri-apps/api/event';
import { getPlaybackProgressSnapshot, subscribePlaybackProgress } from '@/features/playback';
import { IS_IOS } from '@/lib/util/platform';
import {
  controlsMoving, findControls, hideWebControls, runControl, type NativeControl,
} from './nativeControls';
import { closeMenus, guardMenus, openMenus } from './openMenus';

/**
 * The phone layout's tab bar and mini player in the system's Liquid Glass (iOS 26 and later):
 * UIKit views over the web view (`src-tauri/ios/bars/GlassBars.swift`, carried by
 * `src-tauri/src/ios/bars.rs`). The web bars stay mounted and stay in charge: they publish what
 * they show and what their buttons do, and a tap on a native control runs exactly that. They
 * only turn invisible while the native side reports `bars:shown`, so they are the fallback below
 * iOS 26, and what shows under a sheet: native views lie above every web element, so the native
 * bars go away whenever anything covers the web ones. Under a menu only those it touches do;
 * the others stay, without taking touches.
 *
 * The floating buttons (pinned page headers, the full-screen player's controls) work the same
 * way without publishing anything: `nativeControls.ts` finds them in the page.
 */

export interface NativeTabsView {
  tabs: ReadonlyArray<{ id: string; label: string }>;
  active: string | null;
  /** `''` is a plain dot, `null` no badge. */
  badge: string | null;
  badgeLabel: string | null;
}

export interface NativePlayerView {
  title: string;
  subtitle: string;
  subtitleAccent: boolean;
  playing: boolean;
  radio: boolean;
  openLabel: string;
  toggleLabel: string;
  /** The button behind play/pause; a guest in an Orbit session and a radio station have none. */
  extra: { kind: 'next' | 'hub'; label: string; active: boolean } | null;
}

type Actions = Record<string, () => void>;

interface Part<View> {
  view: View;
  actions: Actions;
  element: HTMLElement | null;
}

/** On `<html>` while the native bars are on screen (`mobile-ios.css` hides the web ones). */
export const NATIVE_BARS_ATTR = 'data-native-bars';

/** Sheets and dialogs dim the whole page, also where they leave the bars uncovered. */
const OVERLAYS = ['.mobile-sheet-backdrop', '.modal-overlay', '[aria-modal="true"]'].join(',');

/** Room a menu keeps to a native button: it fades in from a few pixels lower. */
const MENU_MARGIN = 8;

/** Position changes below this are not visible on a 300 px line. */
const PROGRESS_STEP = 0.002;

let tabs: Part<NativeTabsView> | null = null;
let player: Part<NativePlayerView> | null = null;
let shown = false;
let running = false;
let frame = 0;
let lastSent = '';
let lastOrder = 0;
let controls: NativeControl[] = [];
let controlsHeld = false;
let scrollEnd: ReturnType<typeof setTimeout> | undefined;
let lastProgress = -1;
const shownListeners = new Set<() => void>();

function setShown(next: boolean): void {
  if (next === shown) return;
  shown = next;
  document.documentElement.toggleAttribute(NATIVE_BARS_ATTR, next);
  shownListeners.forEach(notify => notify());
}

/** `#rrggbb` of any CSS colour; the theme's accent may be written in any colour space. */
function hexColor(css: string): string | null {
  const context = document.createElement('canvas').getContext('2d', { willReadFrequently: true });
  if (!context || !css) return null;
  context.fillStyle = css;
  context.fillRect(0, 0, 1, 1);
  const [r, g, b] = context.getImageData(0, 0, 1, 1).data;
  return `#${[r, g, b].map(part => part.toString(16).padStart(2, '0')).join('')}`;
}

const accents = new Map<string, string>();

function themeColor(css: string, fallback: string): string {
  let color = accents.get(css);
  if (color === undefined) {
    color = hexColor(css) ?? fallback;
    accents.set(css, color);
  }
  return color;
}

/** `share` of `over` on `under`, all `#rrggbb`. */
function mixColors(over: string, under: string, share: number): string {
  const part = (color: string, at: number) => parseInt(color.slice(at, at + 2), 16);
  return `#${[1, 3, 5].map(at => Math.round(part(over, at) * share + part(under, at) * (1 - share))
    .toString(16).padStart(2, '0')).join('')}`;
}

function themeColors(): { accent: string; onAccent: string; surface: string; dark: boolean } {
  const style = getComputedStyle(document.documentElement);
  const dark = style.colorScheme !== 'light';
  const page = themeColor(style.getPropertyValue('--bg-app').trim(), dark ? '#000000' : '#ffffff');
  const text = themeColor(style.getPropertyValue('--text-primary').trim(), '#ffffff');
  return {
    accent: themeColor(style.getPropertyValue('--accent').trim(), '#007aff'),
    onAccent: themeColor(style.getPropertyValue('--text-on-accent').trim(), '#ffffff'),
    // As `--mobile-glass-bg` in `mobile-ios.css`.
    surface: dark ? mixColors(text, page, 0.18) : mixColors('#ffffff', page, 0.4),
    dark,
  };
}

const ASSET_URL = /^asset:\/\/localhost\//;
let copiedCover: { src: string; data: string | null } | null = null;

/**
 * The cover the web bar shows: its file when it is one of the cover cache, otherwise a small
 * copy of the picture (`null` when the page may not read it).
 */
function coverSource(element: HTMLElement | null): string | null {
  const img = element?.querySelector<HTMLImageElement>('.mobile-miniplayer__cover img');
  const src = img?.currentSrc || img?.src;
  if (!img || !src) return null;
  if (ASSET_URL.test(src)) return decodeURIComponent(src.replace(ASSET_URL, '').split(/[?#]/)[0]);
  if (!img.complete || img.naturalWidth === 0) return null;
  if (copiedCover?.src === src) return copiedCover.data;
  let data: string | null = null;
  try {
    const canvas = document.createElement('canvas');
    canvas.width = 102;
    canvas.height = 102;
    canvas.getContext('2d')?.drawImage(img, 0, 0, 102, 102);
    data = canvas.toDataURL('image/png');
  } catch {
    // Another origin's picture taints the canvas: the native bar shows its note icon.
  }
  copiedCover = { src, data };
  return data;
}

/**
 * Nothing lies over the bar: the point in its middle still belongs to it, or to the other bar,
 * which slides over it while they fold.
 */
function uncovered(part: Part<unknown> | null): boolean {
  const rect = part?.element?.getBoundingClientRect();
  if (!rect || rect.width === 0 || rect.height === 0) return true;
  const top = document.elementFromPoint(rect.left + rect.width / 2, rect.top + rect.height / 2);
  return !!top && [tabs, player].some(bar => bar?.element?.contains(top));
}

function overlayOpen(): boolean {
  return [...document.querySelectorAll<HTMLElement>(OVERLAYS)]
    .some(element => element.checkVisibility?.() ?? true);
}

type Box = Pick<DOMRect, 'left' | 'top' | 'right' | 'bottom'>;

function touches(menu: Box, box: Box): boolean {
  return menu.left - MENU_MARGIN < box.right && menu.right + MENU_MARGIN > box.left
    && menu.top - MENU_MARGIN < box.bottom && menu.bottom + MENU_MARGIN > box.top;
}

/** The buttons no menu lies over; those on one piece of glass go together. */
function clearControls(found: NativeControl[], menus: readonly Box[]): NativeControl[] {
  if (menus.length === 0) return found;
  const under = found.filter(({ x, y, width, height }) => menus
    .some(menu => touches(menu, { left: x, top: y, right: x + width, bottom: y + height })));
  const groups = new Set(under.map(control => control.group).filter(group => group !== null));
  return found.filter(control => !under.includes(control) && !(control.group && groups.has(control.group)));
}

// A menu finds its place after it is in the page.
const menuPlaces = new MutationObserver(() => schedule());

function flush(): void {
  frame = 0;
  if (!running) return;
  const root = document.documentElement;
  const free = !root.hasAttribute('data-mobile-selecting') && !overlayOpen();
  const open = openMenus();
  guardMenus(open.length > 0);
  menuPlaces.disconnect();
  for (const menu of open) menuPlaces.observe(menu, { attributes: true, attributeFilter: ['style'] });
  const menus = open.map(menu => menu.getBoundingClientRect());
  const besideMenus = [tabs, player].every(part => {
    const box = part?.element?.getBoundingClientRect();
    return !box || !menus.some(menu => touches(menu, box));
  });
  const visible = free && !!tabs && besideMenus && uncovered(tabs) && uncovered(player);
  // The web bars are back at once; they go again when the native ones report they are there.
  if (!visible) setShown(false);
  controls = free && !controlsHeld ? clearControls(findControls(), menus) : [];
  hideWebControls(controls, null);
  const text = JSON.stringify({
    visible,
    folded: root.getAttribute('data-mobile-bars') === 'collapsed',
    inert: open.length > 0,
    ...themeColors(),
    tabs: tabs?.view.tabs ?? [],
    active: tabs?.view.active ?? null,
    badge: tabs?.view.badge ?? null,
    badgeLabel: tabs?.view.badgeLabel ?? null,
    player: player ? { ...player.view, cover: coverSource(player.element) } : null,
    width: window.innerWidth,
    controls,
  });
  if (text === lastSent) return;
  lastSent = text;
  // Two states sent at once may arrive the other way round: the native side keeps the newest.
  lastOrder = Math.max(lastOrder + 1, Date.now());
  void emit('bars:state', { ...JSON.parse(text), order: lastOrder }).catch(() => {});
}

function schedule(): void {
  if (running && frame === 0) frame = requestAnimationFrame(flush);
}

function sendProgress(): void {
  const { progress } = getPlaybackProgressSnapshot();
  if (Math.abs(progress - lastProgress) < PROGRESS_STEP) return;
  lastProgress = progress;
  void emit('bars:progress', progress).catch(() => {});
}

/**
 * While the player follows a finger down, its web buttons do; native ones would stay behind.
 * Does nothing where there are none.
 */
export function holdNativeControls(held: boolean): void {
  if (held === controlsHeld) return;
  controlsHeld = held;
  if (running) flush();
}

/** What the native side has on screen now: the bars, and which of the buttons. */
interface Shown {
  bars: boolean;
  controls: string[];
  /** Left edge and width of each native tab in turn; empty below iOS 26. */
  tabs?: number[];
}

let tabPlaces: readonly number[] = [];

/** Puts the web tabs where the native ones are (`mobile-ios.css`), for the moments they show. */
function placeTabs(): void {
  const nav = tabs?.element;
  if (!nav || !tabs || tabPlaces.length !== tabs.view.tabs.length * 2) return;
  const left = nav.getBoundingClientRect().left;
  nav.setAttribute('data-native-places', '');
  tabPlaces.forEach((value, i) => {
    const tab = Math.floor(i / 2) + 1;
    nav.style.setProperty(i % 2 ? `--tab-${tab}-width` : `--tab-${tab}-left`, `${i % 2 ? value : value - left}px`);
  });
}

function runAction(action: string): void {
  // Tapped in the moment before the native side knew of the menu: the tap only closes it. The
  // `up` of the very tap that opened it does nothing.
  if (openMenus().length > 0) {
    if (!/^control:(down|up):/.test(action)) closeMenus();
    return;
  }
  if (runControl(action)) return;
  (tabs?.actions[action] ?? player?.actions[action])?.();
}

/** Starts the exchange with the native side; returns the stop function. */
export function startNativeBars(): () => void {
  running = true;
  lastSent = '';
  lastProgress = -1;
  const unlisten: Array<() => void> = [];
  const keep = (off: () => void) => { if (running) unlisten.push(off); else off(); };

  void (async () => {
    keep(await listen<string>('bars:action', ({ payload }) => runAction(payload)));
    // Late answers to a state that has been replaced by "hidden" must not hide the web bars.
    keep(await listen<Shown>('bars:shown', ({ payload }) => {
      setShown(payload.bars && lastSent.startsWith('{"visible":true'));
      if (payload.tabs) tabPlaces = payload.tabs;
      placeTabs();
      hideWebControls(controls, new Set(payload.controls));
    }));
    schedule();
  })().catch(() => {});

  // Overlays come and go anywhere in the page; fold, selection and theme are on `<html>`.
  const nodes = new MutationObserver(schedule);
  nodes.observe(document.body, {
    childList: true, subtree: true, attributes: true, attributeFilter: ['class', 'disabled', 'aria-label', 'fill'],
  });
  const root = new MutationObserver(schedule);
  root.observe(document.documentElement, { attributes: true });
  // Covers arrive after the title; load events do not bubble.
  document.addEventListener('load', schedule, true);
  window.addEventListener('resize', schedule);
  // A page that slides in, or a header that settles after scrolling, has its final place then.
  const settled = () => { if (controlsMoving()) schedule(); };
  document.addEventListener('animationend', settled, true);
  document.addEventListener('transitionend', settled, true);
  const scrolled = () => { clearTimeout(scrollEnd); scrollEnd = setTimeout(schedule, 150); };
  document.addEventListener('scroll', scrolled, { capture: true, passive: true });
  const offProgress = subscribePlaybackProgress(sendProgress);
  sendProgress();
  schedule();

  return () => {
    running = false;
    cancelAnimationFrame(frame);
    frame = 0;
    nodes.disconnect();
    root.disconnect();
    menuPlaces.disconnect();
    guardMenus(false);
    document.removeEventListener('load', schedule, true);
    window.removeEventListener('resize', schedule);
    document.removeEventListener('animationend', settled, true);
    document.removeEventListener('transitionend', settled, true);
    document.removeEventListener('scroll', scrolled, { capture: true });
    clearTimeout(scrollEnd);
    controls = [];
    hideWebControls(controls, null);
    offProgress();
    unlisten.forEach(off => off());
    setShown(false);
  };
}

const subscribeShown = (notify: () => void) => {
  shownListeners.add(notify);
  return () => { shownListeners.delete(notify); };
};

/** Whether the native bars are on screen: the web ones are then hidden from VoiceOver too. */
function useNativeBarsShown(): boolean {
  return useSyncExternalStore(subscribeShown, () => shown, () => false);
}

/** The tab bar's side of it: publishes the tabs. Does nothing outside the iPhone app. */
export function useNativeTabs(view: NativeTabsView, actions: Actions, element: RefObject<HTMLElement | null>): boolean {
  useEffect(() => {
    if (!IS_IOS) return;
    tabs = { view, actions, element: element.current };
    placeTabs();
    schedule();
  });
  useEffect(() => () => { tabs = null; schedule(); }, []);
  return useNativeBarsShown();
}

/** The mini player's side; `null` while nothing plays. */
export function useNativePlayer(view: NativePlayerView | null, actions: Actions, element: RefObject<HTMLElement | null>): boolean {
  useEffect(() => {
    if (!IS_IOS) return;
    player = view && { view, actions, element: element.current };
    schedule();
  });
  useEffect(() => () => { player = null; schedule(); }, []);
  return useNativeBarsShown();
}
