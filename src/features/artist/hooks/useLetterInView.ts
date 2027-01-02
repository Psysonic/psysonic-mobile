import { useEffect, useState } from 'react';

/** Attribute on the rows and tiles of the artists page: the letter they are listed under. */
export const LETTER_ATTR = 'data-letter';

/** Close to the top the page shows its beginning, not a letter. */
const TOP_PX = 8;
/** What must still be in view of a row for it to count: more than the gap below a letter's last one. */
const MIN_VISIBLE_PX = 28;
/** Often enough to follow a finger, seldom enough to stay out of the way of the scrolling. */
const UPDATE_MS = 80;

/** The letter of the topmost row in view; `null` at the very top. */
export function letterAtTop(scrollEl: HTMLElement): string | null {
  if (scrollEl.scrollTop <= TOP_PX) return null;
  const top = scrollEl.getBoundingClientRect().top;
  // Only the rows around the view are in the document, in their order.
  for (const el of scrollEl.querySelectorAll<HTMLElement>(`[${LETTER_ATTR}]`)) {
    if (el.getBoundingClientRect().bottom - top >= MIN_VISIBLE_PX) return el.getAttribute(LETTER_ATTR);
  }
  return null;
}

/**
 * Follows the list while it scrolls. Lives in the component that shows the letter, so the page
 * itself does not render on scroll, and a change of letter is the only thing that renders at all.
 */
export function useLetterInView(scrollEl: HTMLElement | null, enabled: boolean): string | null {
  const [letter, setLetter] = useState<string | null>(null);

  useEffect(() => {
    if (!scrollEl || !enabled) return;
    let timer: number | null = null;
    const update = () => {
      timer = null;
      setLetter(letterAtTop(scrollEl));
    };
    const onScroll = () => { timer ??= window.setTimeout(update, UPDATE_MS); };
    onScroll();
    scrollEl.addEventListener('scroll', onScroll, { passive: true });
    return () => {
      scrollEl.removeEventListener('scroll', onScroll);
      if (timer !== null) window.clearTimeout(timer);
    };
  }, [scrollEl, enabled]);

  return enabled ? letter : null;
}
