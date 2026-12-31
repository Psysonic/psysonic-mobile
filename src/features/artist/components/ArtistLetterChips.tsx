import { useEffect, useRef } from 'react';
import { useTranslation } from 'react-i18next';
import { ALL_SENTINEL, ALPHABET, OTHER_BUCKET } from '@/features/artist/utils/artistsHelpers';
import { useLetterInView } from '@/features/artist/hooks/useLetterInView';

interface Props {
  /** The chosen filter; `ALL_SENTINEL` for none. */
  letterFilter: string;
  onSelect: (letter: string) => void;
  /** The element the artists scroll in. */
  scrollEl: HTMLElement | null;
}

/** After the finger left the row, before it follows the list again. */
const ROW_REST_MS = 1500;

/**
 * Touch: the letters as one swipeable row. A tap filters. Without a filter the row marks the
 * letter that the list has scrolled to and keeps it in view; that is only a mark, so the
 * announced state (`aria-pressed`) stays with the filter.
 */
export default function ArtistLetterChips({ letterFilter, onSelect, scrollEl }: Props) {
  const { t } = useTranslation();
  const rowRef = useRef<HTMLDivElement>(null);
  const restUntilRef = useRef(0);
  const following = letterFilter === ALL_SENTINEL;
  const inView = useLetterInView(scrollEl, following);
  const marked = inView ?? letterFilter;

  const movedRef = useRef(false);
  useEffect(() => {
    const row = rowRef.current;
    if (!row || !following) return;
    // Nothing to bring back before the list has scrolled for the first time.
    if (inView === null && !movedRef.current) return;
    movedRef.current = inView !== null;
    if (performance.now() < restUntilRef.current) return;
    const chip = row.querySelector<HTMLElement>('.btn-sort-active');
    if (!chip) return;
    const rowBox = row.getBoundingClientRect();
    const chipBox = chip.getBoundingClientRect();
    row.scrollTo?.({
      left: row.scrollLeft + (chipBox.left + chipBox.width / 2) - (rowBox.left + rowBox.width / 2),
      behavior: window.matchMedia?.('(prefers-reduced-motion: reduce)').matches ? 'auto' : 'smooth',
    });
  }, [inView, following]);

  return (
    <div
      ref={rowRef}
      className="mobile-chip-row mobile-chip-row--letters"
      onTouchStart={() => { restUntilRef.current = Infinity; }}
      onTouchEnd={() => { restUntilRef.current = performance.now() + ROW_REST_MS; }}
      onTouchCancel={() => { restUntilRef.current = performance.now() + ROW_REST_MS; }}
    >
      {ALPHABET.map(l => (
        <button
          key={l}
          type="button"
          onClick={() => onSelect(l)}
          className={`btn btn-surface${marked === l ? ' btn-sort-active' : ''}`}
          aria-pressed={letterFilter === l}
        >
          {l === ALL_SENTINEL ? t('artists.all') : l === OTHER_BUCKET ? t('artists.other') : l}
        </button>
      ))}
    </div>
  );
}
