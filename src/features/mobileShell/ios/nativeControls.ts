/**
 * The floating buttons `nativeBars.ts` hands to the native side: round buttons in a header that
 * stays while the page scrolls, and the controls of the full-screen player. They are found in
 * the page, not published by their components: the web button keeps its place and its handlers,
 * a native tap presses it. A button that scrolls away stays web (a native one would trail
 * behind), and so does one whose icon has no symbol here (a running download's ring, the sleep
 * timer on the play button).
 */

export interface NativeControl {
  id: string;
  symbol: string;
  label: string;
  x: number;
  y: number;
  width: number;
  height: number;
  /** `round`: its own glass; `prominent`: in the accent colour; `plain`: on its group's glass. */
  style: 'round' | 'prominent' | 'plain';
  /** Buttons that share one piece of glass. */
  group: string | null;
  active: boolean;
  disabled: boolean;
}

/** On a web button while its native twin is on screen (`mobile-ios.css` hides it). */
export const NATIVE_CONTROL_ATTR = 'data-native-control';

const HEADER = '.app-shell[data-layout="narrow"]:not([data-mobile-player])';
const CONTROLS = [
  `${HEADER} :is(.mobile-round-btn:not(.mobile-round-btn--flag), .mobile-back-pill, .mobile-browse-header__top .btn)`,
  '.mobile-player :is(.mobile-player__close, .mobile-player__play, .mobile-player__options-btn, .mobile-footer-btn)',
].join(',');

/**
 * lucide class → SF Symbol, and the one for a filled icon. The two swap places when a menu or a
 * sheet opens, so they should look alike: some icons are others on iOS (`IS_IOS`) for that.
 */
const SYMBOLS: Record<string, string | [string, string]> = {
  'chevron-left': 'chevron.backward',
  'chevron-down': 'chevron.down',
  'chevron-up': 'chevron.up',
  heart: ['heart', 'heart.fill'],
  ellipsis: 'ellipsis',
  'arrow-down': 'arrow.down',
  check: 'checkmark',
  pencil: 'pencil',
  plus: 'plus',
  'layout-grid': 'square.grid.2x2',
  'arrow-down-up': 'arrow.up.arrow.down',
  play: 'play.fill',
  pause: 'pause.fill',
  'message-square-quote': 'quote.bubble',
  'monitor-speaker': 'hifispeaker.and.homepod',
  'sliders-horizontal': 'slider.horizontal.3',
  list: 'list.bullet',
};

const ids = new WeakMap<Element, string>();
const hidden = new Set<HTMLElement>();
let lastId = 0;
let moving = false;

function idOf(element: Element): string {
  let id = ids.get(element);
  if (!id) {
    lastId += 1;
    id = `c${lastId}`;
    ids.set(element, id);
  }
  return id;
}

function symbolOf(button: HTMLElement): string | null {
  const icons = button.querySelectorAll('svg');
  if (icons.length !== 1) return null;
  for (const name of icons[0].classList) {
    const symbol = SYMBOLS[name.replace(/^lucide-/, '')];
    if (symbol) return typeof symbol === 'string' ? symbol : symbol[icons[0].getAttribute('fill') === 'none' ? 0 : 1];
  }
  return null;
}

/** Whether the button keeps its place while the page scrolls. */
function pinned(button: HTMLElement): boolean {
  for (let node = button.parentElement; node && node !== document.body; node = node.parentElement) {
    const { position, overflowY } = getComputedStyle(node);
    if (position === 'sticky' || position === 'fixed') return true;
    if ((overflowY === 'auto' || overflowY === 'scroll') && node.scrollHeight > node.clientHeight + 1) return false;
  }
  return true;
}

/** Elements that are on their way somewhere: what they contain has no place yet. */
function animatedElements(): Element[] {
  return (document.getAnimations?.() ?? []).flatMap(animation => {
    const effect = animation.effect as KeyframeEffect | null;
    const endless = effect?.getComputedTiming().endTime === Infinity;
    return animation.playState === 'running' && !endless && effect?.target ? [effect.target] : [];
  });
}

/** Whether the last look left out buttons that were still moving. */
export function controlsMoving(): boolean {
  return moving;
}

export function findControls(): NativeControl[] {
  moving = false;
  const buttons = [...document.querySelectorAll<HTMLButtonElement>(CONTROLS)];
  if (buttons.length === 0) return [];
  const animated = animatedElements();
  return buttons.flatMap((button): NativeControl[] => {
    const symbol = symbolOf(button);
    if (!symbol || !pinned(button)) return [];
    if (animated.some(element => element !== button && element.contains(button))) {
      moving = true;
      return [];
    }
    const rect = button.getBoundingClientRect();
    if (rect.width === 0 || rect.height === 0) return [];
    const top = document.elementFromPoint(rect.left + rect.width / 2, rect.top + rect.height / 2);
    if (!top || !button.contains(top)) return [];
    const footer = button.classList.contains('mobile-footer-btn');
    return [{
      id: idOf(button),
      symbol,
      label: button.getAttribute('aria-label') || button.textContent?.trim() || '',
      x: rect.left,
      y: rect.top,
      width: rect.width,
      height: rect.height,
      style: footer ? 'plain' : button.classList.contains('mobile-player__play') ? 'prominent' : 'round',
      group: footer ? 'footer' : null,
      active: button.classList.contains('is-active'),
      disabled: button.disabled,
    }];
  });
}

function buttonOf(id: string): HTMLButtonElement | undefined {
  return [...document.querySelectorAll<HTMLButtonElement>(CONTROLS)].find(button => ids.get(button) === id);
}

/**
 * Shows every web button again that is no longer among `controls`; with `shown`, hides those the
 * native side has on screen.
 */
export function hideWebControls(controls: readonly NativeControl[], shown: ReadonlySet<string> | null): void {
  const current = new Set(controls.map(control => control.id));
  for (const button of hidden) {
    if (current.has(idOf(button)) && button.isConnected && (!shown || shown.has(idOf(button)))) continue;
    button.removeAttribute(NATIVE_CONTROL_ATTR);
    button.removeAttribute('aria-hidden');
    hidden.delete(button);
  }
  if (!shown) return;
  for (const id of shown) {
    const button = current.has(id) ? buttonOf(id) : undefined;
    if (!button || hidden.has(button)) continue;
    button.setAttribute(NATIVE_CONTROL_ATTR, '');
    button.setAttribute('aria-hidden', 'true');
    hidden.add(button);
  }
}

/**
 * Runs `control:<down|up|tap>:<id>` on the web button (a long press is a `down` that lasts), and
 * `control:swipe`, a finger that pulls the player down from one of its buttons.
 */
export function runControl(action: string): boolean {
  const [kind, step, id] = action.split(':');
  if (kind !== 'control') return false;
  if (step === 'swipe') {
    document.querySelector<HTMLElement>('.mobile-player__close')?.click();
    return true;
  }
  const button = buttonOf(id);
  if (!button || button.disabled) return true;
  if (step === 'tap') {
    button.click();
    return true;
  }
  const rect = button.getBoundingClientRect();
  button.dispatchEvent(new PointerEvent(step === 'down' ? 'pointerdown' : 'pointerup', {
    bubbles: true,
    cancelable: true,
    pointerType: 'touch',
    isPrimary: true,
    clientX: rect.left + rect.width / 2,
    clientY: rect.top + rect.height / 2,
  }));
  return true;
}
