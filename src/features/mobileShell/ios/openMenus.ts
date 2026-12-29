/**
 * Menus and choice lists that lie over the page, and the iOS rule for a touch beside one: it
 * closes the menu and does nothing else. The menus themselves close on `mousedown` or
 * `pointerdown` anywhere outside, on every platform, and what was touched reacts as well.
 */

/** Orbit shows two of its lists in the page itself: those never close. */
const MENUS = [
  ':is(.context-menu, .genre-filter-popover, [role="menu"], [role="listbox"])',
  ':not(.orbit-pop--inline, .orbit-account-picker__list)',
].join('');

export function openMenus(): HTMLElement[] {
  return [...document.querySelectorAll<HTMLElement>(MENUS)]
    .filter(element => element.checkVisibility?.() ?? true);
}

/** Everything a touch sends; `touchstart` prevented also keeps the page from scrolling. */
const TOUCH_EVENTS = [
  'pointerdown', 'pointermove', 'pointerup', 'pointercancel',
  'touchstart', 'touchmove', 'touchend', 'touchcancel',
] as const;
const LISTENER = { capture: true, passive: false } as const;

let listening = false;
let wanted = false;
/** From a touch beside a menu until its last finger is up, also when the menu is long gone. */
let swallowing = false;
let closing = false;

/** What the menus listen for, from an element that no control and no page handler sits on. */
export function closeMenus(): void {
  closing = true;
  try {
    const root = document.documentElement;
    root.dispatchEvent(new PointerEvent('pointerdown', { bubbles: true, pointerType: 'touch' }));
    root.dispatchEvent(new MouseEvent('mousedown', { bubbles: true }));
  } finally {
    closing = false;
  }
}

function onTouch(event: Event): void {
  if (closing || (event as PointerEvent).pointerType === 'mouse') return;
  if (event.type === 'pointerdown' && !swallowing) {
    const menus = openMenus();
    const target = event.target as Node | null;
    if (menus.length === 0 || menus.some(menu => menu.contains(target))) return;
    swallowing = true;
    closeMenus();
  }
  if (!swallowing) return;
  event.stopImmediatePropagation();
  if (event.cancelable) event.preventDefault();
  const ended = event.type === 'touchend' || event.type === 'touchcancel';
  if (ended && (event as TouchEvent).touches.length === 0) {
    swallowing = false;
    update();
  }
}

function update(): void {
  const listen = wanted || swallowing;
  if (listen === listening) return;
  listening = listen;
  for (const type of TOUCH_EVENTS) {
    if (listen) window.addEventListener(type, onTouch, LISTENER);
    else window.removeEventListener(type, onTouch, LISTENER);
  }
}

/** Listens only while a menu is open: a page that may cancel touches scrolls less smoothly. */
export function guardMenus(open: boolean): void {
  wanted = open;
  update();
}
