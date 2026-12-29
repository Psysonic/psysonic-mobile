import { X } from 'lucide-react';
import { useTranslation } from 'react-i18next';
import { IS_IOS } from '@/lib/util/platform';

/** Closes a touch sheet: a round glass X as in iOS sheets on the iPhone, a labelled button on Android. */
export default function SheetCloseButton({ onClick }: { onClick: () => void }) {
  const { t } = useTranslation();
  if (IS_IOS) {
    return (
      <button type="button" className="mobile-round-btn" onClick={onClick} aria-label={t('common.close')}>
        <X size={22} strokeWidth={2.2} aria-hidden="true" />
      </button>
    );
  }
  return (
    <button type="button" className="mobile-pill-btn" onClick={onClick}>
      {t('common.close')}
    </button>
  );
}
