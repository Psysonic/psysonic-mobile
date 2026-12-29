import { useRef } from 'react';
import { useLocation, useNavigate } from 'react-router';
import { useTranslation } from 'react-i18next';
import { Atom, Disc3, Library, ListMusic, Orbit as OrbitIcon, Search } from 'lucide-react';
import { IS_IOS } from '@/lib/util/platform';
import { requestOpenSearch } from '@/lib/dom/openSearch';
import { APP_MAIN_SCROLL_VIEWPORT_ID } from '@/constants/appScroll';
import { MOBILE_TAB_ROOTS, type MobileTabId } from '@/features/mobileShell/utils/mobileTabs';
import { useMobileActiveTab, useRecordMobileTab } from '@/features/mobileShell/hooks/useMobileActiveTab';
import { barsFolded, unfoldBars, useCollapseBarsOnScroll } from '@/features/mobileShell/hooks/useCollapseBarsOnScroll';
import { useOrbitPendingApprovalCount, useOrbitStore } from '@/features/orbit';
import { forgetSearchReturn } from '@/features/mobileShell/utils/searchReturn';
import { useNativeTabs } from '@/features/mobileShell/ios/nativeBars';

const TABS: ReadonlyArray<{ id: MobileTabId; icon: typeof Disc3; labelKey: string }> = [
  { id: 'mainstage', icon: Disc3, labelKey: 'sidebar.mainstage' },
  { id: 'library', icon: Library, labelKey: 'sidebar.library' },
  // iOS: like its native twin (`GlassBars.swift`).
  { id: 'orbit', icon: IS_IOS ? Atom : OrbitIcon, labelKey: 'orbit.triggerLabel' },
  { id: 'playlists', icon: ListMusic, labelKey: 'sidebar.playlists' },
];

/**
 * Floating glass tab bar with the round search button beside it. While the page
 * scrolls down it folds to a single Mainstage button (its first tab), with the
 * player bar moving in between it and the search button; a tap on that button
 * unfolds the tabs again. The search itself is `MobileSearchHost`. From iOS 26 on the
 * system's own glass tab bar takes its place on screen (`ios/nativeBars.ts`).
 */
export default function MobileTabBar() {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const { pathname } = useLocation();
  useRecordMobileTab();
  const active = useMobileActiveTab();
  const orbitLive = useOrbitStore(s => s.role !== null && s.phase === 'active');
  // Host: guest suggestions waiting for approval, shown on the tab wherever you are.
  const pendingApprovals = useOrbitPendingApprovalCount();
  useCollapseBarsOnScroll();

  const openTab = (id: MobileTabId) => {
    if (barsFolded()) {
      unfoldBars();
      return;
    }
    forgetSearchReturn();
    const root = MOBILE_TAB_ROOTS[id];
    if (pathname === root) {
      document.getElementById(APP_MAIN_SCROLL_VIEWPORT_ID)?.scrollTo({ top: 0, behavior: 'smooth' });
      return;
    }
    navigate(root);
  };

  const badgeCount = pendingApprovals > 99 ? '99+' : String(pendingApprovals);
  const tabsRef = useRef<HTMLElement>(null);
  const native = useNativeTabs(
    {
      tabs: [...TABS.map(({ id, labelKey }) => ({ id, label: t(labelKey) })), { id: 'search', label: t('search.title') }],
      active,
      badge: !orbitLive ? null : pendingApprovals > 0 ? badgeCount : '',
      badgeLabel: !orbitLive ? null : pendingApprovals > 0 ? `${pendingApprovals} ${t('orbit.approvalTitle')}` : t('orbit.guestLive'),
    },
    {
      ...Object.fromEntries(TABS.map(({ id }) => [`tab:${id}`, () => openTab(id)])),
      // Folded, the circle only brings the tabs back; the search is not one of them.
      'tab:search': () => { requestOpenSearch(); },
    },
    tabsRef,
  );

  return (
    <div className="mobile-tabbar" aria-hidden={native || undefined} data-visualizer-overlay-exempt="shell">
      <nav ref={tabsRef} className="mobile-tabbar__tabs mobile-glass">
        {TABS.map(({ id, icon: Icon, labelKey }) => (
          <button
            key={id}
            type="button"
            className={`mobile-tabbar__tab${active === id ? ' is-active' : ''}${id === 'orbit' && orbitLive ? ' is-live' : ''}`}
            aria-current={active === id ? 'page' : undefined}
            onClick={() => openTab(id)}
          >
            <Icon size={23} strokeWidth={1.8} aria-hidden="true" />
            <span>{t(labelKey)}</span>
            {/* A session is running: the Orbit tab is its room. */}
            {id === 'orbit' && orbitLive && (pendingApprovals > 0 ? (
              <>
                <span className="mobile-tabbar__badge" aria-hidden="true">{badgeCount}</span>
                <span className="mobile-visually-hidden">{`${pendingApprovals} ${t('orbit.approvalTitle')}`}</span>
              </>
            ) : (
              <>
                <span className="mobile-tabbar__live-dot" aria-hidden="true" />
                <span className="mobile-visually-hidden">{t('orbit.guestLive')}</span>
              </>
            ))}
          </button>
        ))}
        {/* Search is the fifth tab: it opens the search overlay over the current page. */}
        <button
          type="button"
          className="mobile-tabbar__tab mobile-tabbar__search"
          onClick={() => requestOpenSearch()}
        >
          <Search size={23} strokeWidth={1.8} aria-hidden="true" />
          <span>{t('search.title')}</span>
        </button>
      </nav>
    </div>
  );
}
