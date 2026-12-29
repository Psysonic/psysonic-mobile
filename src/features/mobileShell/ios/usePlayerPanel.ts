import { useLayoutEffect, type RefObject } from 'react';
import { IS_IOS } from '@/lib/util/platform';

const VARS = ['top', 'left', 'right'].map(side => `--player-panel-${side}`);

/**
 * Where a sheet opens over the player held sideways: its right column, from below the title
 * (`mobile-ios.css`, "Sheets over the sideways player"). Measured, so it fits every iPhone, with
 * the Dynamic Island on either side.
 */
export function usePlayerPanel(column: RefObject<HTMLElement | null>, title: RefObject<HTMLElement | null>, present: boolean): void {
  useLayoutEffect(() => {
    const columnElement = column.current;
    const titleElement = title.current;
    if (!IS_IOS || !present || !columnElement || !titleElement) return undefined;
    const root = document.documentElement;
    const measure = () => {
      const box = columnElement.getBoundingClientRect();
      const below = titleElement.getBoundingClientRect().bottom;
      root.style.setProperty(VARS[0], `${Math.round(below)}px`);
      root.style.setProperty(VARS[1], `${Math.round(box.left)}px`);
      root.style.setProperty(VARS[2], `${Math.round(window.innerWidth - box.right)}px`);
    };
    measure();
    const sizes = new ResizeObserver(measure);
    sizes.observe(columnElement);
    sizes.observe(titleElement);
    window.addEventListener('resize', measure);
    return () => {
      sizes.disconnect();
      window.removeEventListener('resize', measure);
      for (const name of VARS) root.style.removeProperty(name);
    };
  }, [column, title, present]);
}
