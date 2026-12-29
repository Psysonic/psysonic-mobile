import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { dispatchTouch } from '@/test/helpers/touch';
import { guardMenus } from './openMenus';

const at = { x: 10, y: 10 };
const pointer = (target: Element, type = 'pointerdown') =>
  target.dispatchEvent(new PointerEvent(type, { bubbles: true, cancelable: true, pointerType: 'touch' }));

/** What a finger sends, in WebKit's order. Returns the `touchstart`. */
function press(target: Element): Event {
  pointer(target);
  return dispatchTouch(target, 'touchstart', at);
}

function lift(target: Element): void {
  pointer(target, 'pointerup');
  dispatchTouch(target, 'touchend', at);
}

describe('a touch beside an open menu', () => {
  const reached = vi.fn();
  let track: HTMLElement;
  let menu: HTMLElement;
  let item: HTMLElement;
  const close = (event: Event) => { if (!menu.contains(event.target as Node)) { menu.remove(); guardMenus(false); } };

  beforeEach(() => {
    reached.mockClear();
    document.body.innerHTML = '<div id="track"></div><div class="context-menu"><p></p></div>';
    track = document.getElementById('track')!;
    menu = document.querySelector('.context-menu')!;
    item = menu.querySelector('p')!;
    for (const type of ['pointerdown', 'touchstart', 'touchmove', 'touchend']) track.addEventListener(type, reached);
    guardMenus(true);
  });

  afterEach(() => {
    lift(document.body);
    guardMenus(false);
    document.removeEventListener('mousedown', close);
    document.removeEventListener('pointerdown', close);
    document.body.innerHTML = '';
  });

  it.each(['mousedown', 'pointerdown'])('closes a menu that waits for %s, and nothing beneath hears of it', type => {
    document.addEventListener(type, close);
    const start = press(track);
    expect(menu.isConnected).toBe(false);
    // No click, no scrolling, no long press.
    expect(start.defaultPrevented).toBe(true);
    const move = dispatchTouch(track, 'touchmove', { x: 10, y: 200 });
    expect(move.defaultPrevented).toBe(true);
    lift(track);
    expect(reached).not.toHaveBeenCalled();
  });

  it('the next touch is the page\'s again', () => {
    document.addEventListener('mousedown', close);
    press(track);
    lift(track);
    expect(press(track).defaultPrevented).toBe(false);
    expect(reached).toHaveBeenCalledTimes(2);
  });

  it('leaves the menu\'s own entries alone', () => {
    const picked = vi.fn();
    item.addEventListener('touchstart', picked);
    expect(press(item).defaultPrevented).toBe(false);
    expect(picked).toHaveBeenCalledOnce();
    expect(menu.isConnected).toBe(true);
  });

  it('lists that are part of the page are no menus', () => {
    menu.className = 'orbit-participants-pop orbit-pop--inline';
    menu.setAttribute('role', 'menu');
    expect(press(track).defaultPrevented).toBe(false);
    expect(reached).toHaveBeenCalled();
  });

  it('a mouse keeps its own way', () => {
    track.dispatchEvent(new PointerEvent('pointerdown', { bubbles: true, pointerType: 'mouse' }));
    expect(reached).toHaveBeenCalledOnce();
  });
});
