import { useEffect, useSyncExternalStore, type RefObject } from 'react';
import { emit, listen } from '@tauri-apps/api/event';
import { getPlaybackProgressSnapshot, subscribePlaybackProgress } from '@/features/playback';
import { IS_IOS } from '@/lib/util/platform';

/**
 * The phone layout's tab bar and mini player in the system's Liquid Glass (iOS 26 and later):
 * UIKit views over the web view (`src-tauri/ios/bars/GlassBars.swift`, carried by
 * `src-tauri/src/ios/bars.rs`). The web bars stay mounted and stay in charge: they publish what
 * they show and what their buttons do, and a tap on a native control runs exactly that. They
 * only turn invisible while the native side reports `bars:shown`, so they are the fallback below
 * iOS 26, and what shows under a sheet: native views lie above every web element, so the native
 * bars go away whenever anything covers the web ones.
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

/** Open menus and dialogs that may leave the bars uncovered: a tap beside them must close them. */
const OVERLAYS = [
  '.mobile-sheet-backdrop',
  '.modal-overlay',
  '.context-menu',
  '[role="menu"]',
  '[role="listbox"]',
  '[aria-modal="true"]',
].join(',');

/** Position changes below this are not visible on a 300 px line. */
const PROGRESS_STEP = 0.002;

let tabs: Part<NativeTabsView> | null = null;
let player: Part<NativePlayerView> | null = null;
let shown = false;
let running = false;
let frame = 0;
let lastSent = '';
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

function themeColors(): { accent: string; dark: boolean } {
  const style = getComputedStyle(document.documentElement);
  const css = style.getPropertyValue('--accent').trim();
  let accent = accents.get(css);
  if (accent === undefined) {
    accent = hexColor(css) ?? '#007aff';
    accents.set(css, accent);
  }
  return { accent, dark: style.colorScheme !== 'light' };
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

function flush(): void {
  frame = 0;
  if (!running) return;
  const root = document.documentElement;
  const visible = !!tabs
    && !root.hasAttribute('data-mobile-selecting')
    && !overlayOpen()
    && uncovered(tabs)
    && uncovered(player);
  // The web bars are back at once; they go again when the native ones report they are there.
  if (!visible) setShown(false);
  const text = JSON.stringify({
    visible,
    folded: root.getAttribute('data-mobile-bars') === 'collapsed',
    ...themeColors(),
    tabs: tabs?.view.tabs ?? [],
    active: tabs?.view.active ?? null,
    badge: tabs?.view.badge ?? null,
    badgeLabel: tabs?.view.badgeLabel ?? null,
    player: player ? { ...player.view, cover: coverSource(player.element) } : null,
  });
  if (text === lastSent) return;
  lastSent = text;
  void emit('bars:state', JSON.parse(text)).catch(() => {});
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

function runAction(action: string): void {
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
    keep(await listen<boolean>('bars:shown', ({ payload }) => {
      setShown(payload && lastSent.startsWith('{"visible":true'));
    }));
    schedule();
  })().catch(() => {});

  // Overlays come and go anywhere in the page; fold, selection and theme are on `<html>`.
  const nodes = new MutationObserver(schedule);
  nodes.observe(document.body, { childList: true, subtree: true });
  const root = new MutationObserver(schedule);
  root.observe(document.documentElement, { attributes: true });
  // Covers arrive after the title; load events do not bubble.
  document.addEventListener('load', schedule, true);
  window.addEventListener('resize', schedule);
  const offProgress = subscribePlaybackProgress(sendProgress);
  sendProgress();
  schedule();

  return () => {
    running = false;
    cancelAnimationFrame(frame);
    frame = 0;
    nodes.disconnect();
    root.disconnect();
    document.removeEventListener('load', schedule, true);
    window.removeEventListener('resize', schedule);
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
