import { useCastCover } from '../android/castCover';
import { castCommand, useCastState } from '../android/googleCast';
import { useRef, useSyncExternalStore } from 'react';
import { useNavigate } from 'react-router';
import { useTranslation } from 'react-i18next';
import { FastForward, Music, Pause, Play, Radio, SkipForward } from 'lucide-react';
import { IS_IOS } from '@/lib/util/platform';
import { getPlaybackProgressSnapshot, subscribePlaybackProgress, usePlayerStore } from '@/features/playback';
import { isOrbitGuestFollowingHost, useOrbitStore } from '@/features/orbit';
import { usePlaybackCoverArt } from '@/cover/usePlaybackCoverArt';
import { usePlaybackTrackCoverRef } from '@/cover/useLibraryCoverRef';
import { useCachedUrl } from '@/ui/CachedImage';
import { CoverArtImage } from '@/cover/CoverArtImage';
import { radioCoverRef } from '@/cover/ref';
import { useHubRemote, useViewPlaying, useViewTrack } from '@/features/hub';
import MobileHubButton from './MobileHubButton';
import { useMobileHubSetUp } from '@/features/mobileShell/hooks/useMobileHubSetUp';
import { useNativePlayer } from '@/features/mobileShell/ios/nativeBars';

/** iOS: like its native twin (`GlassBars.swift`). */
const NextIcon = IS_IOS ? FastForward : SkipForward;

function MiniProgress() {
  const progress = useSyncExternalStore(
    onStoreChange => subscribePlaybackProgress(() => onStoreChange()),
    () => getPlaybackProgressSnapshot().progress,
    () => getPlaybackProgressSnapshot().progress,
  );
  return (
    <span className="mobile-miniplayer__progress" aria-hidden="true">
      <span style={{ transform: `scaleX(${Math.max(0, Math.min(1, progress))})` }} />
    </span>
  );
}

/** Upward finger travel on the mini player that opens the full player. */
const SWIPE_OPEN_PX = 30;

/**
 * Floating mini player above the tab bar; tapping it or swiping it up opens the full player.
 * From iOS 26 on a bar in the system's own glass takes its place on screen (`ios/nativeBars.ts`).
 */
export default function MobileMiniPlayer() {
  const { t } = useTranslation();
  const navigate = useNavigate();
  // While another device plays through the hub, the bar shows and controls that device.
  const currentTrack = useViewTrack();
  const hubRemote = useHubRemote();
  const hubSetUp = useMobileHubSetUp();
  const currentRadio = usePlayerStore(s => s.currentRadio);
  // An Orbit guest follows the host; skipping would only stop the local player.
  const guestFollowsHost = useOrbitStore(s => isOrbitGuestFollowingHost(s.role, s.phase));
  const cast = useCastState();
  const casting = cast.status === 'connected';
  const localPlaying = useViewPlaying();
  const isPlaying = casting ? !!cast.playing : localPlaying;
  const togglePlay = usePlayerStore(s => s.togglePlay);
  const next = usePlayerStore(s => s.next);
  const swipeStartRef = useRef<{ x: number; y: number } | null>(null);

  const coverRef = usePlaybackTrackCoverRef(currentTrack ?? undefined);
  const { src, cacheKey } = usePlaybackCoverArt(coverRef, 96);
  const resolvedCover = useCachedUrl(src, cacheKey);
  const receiverCover = useCastCover(s => s.contentId === cast.contentId ? s.url : undefined);
  const cover = (casting ? receiverCover : undefined) ?? currentTrack?.directCoverArtUrl ?? resolvedCover;

  const title = casting && cast.title ? cast.title : currentRadio ? currentRadio.name : currentTrack?.title ?? '';
  const subtitle = hubRemote
    ? t('player.hubPlayingOn', { name: hubRemote.device.name })
    : currentRadio ? t('sidebar.radio') : currentTrack?.artist ?? '';
  const empty = !currentTrack && !currentRadio && !casting;
  const showNext = !hubSetUp && !currentRadio && !guestFollowsHost;
  const openPlayer = () => { navigate('/now-playing'); };
  const toggle = () => { if (casting) castCommand('toggle'); else togglePlay(); };
  const skip = () => { if (casting) castCommand('next'); else next(); };

  const barRef = useRef<HTMLDivElement>(null);
  const native = useNativePlayer(
    empty ? null : {
      title,
      subtitle,
      subtitleAccent: !!hubRemote,
      playing: isPlaying,
      radio: !!currentRadio,
      openLabel: `${t('queue.touchNowPlaying')}: ${title}`,
      toggleLabel: isPlaying ? t('player.pause') : t('common.play'),
      extra: hubSetUp
        ? {
          kind: 'hub',
          label: hubRemote ? t('player.hubPlayingOn', { name: hubRemote.device.name }) : t('player.hubPlayOnDevice'),
          active: !!hubRemote,
        }
        : showNext ? { kind: 'next', label: t('player.next'), active: false } : null,
    },
    {
      'player:open': openPlayer,
      'player:toggle': toggle,
      'player:next': skip,
      // The button owns the sheet it opens.
      'player:hub': () => { barRef.current?.querySelector<HTMLElement>('.mobile-miniplayer__hub')?.click(); },
    },
    barRef,
  );

  if (empty) return null;

  return (
    <div
      ref={barRef}
      className="mobile-miniplayer mobile-glass"
      aria-hidden={native || undefined}
      data-visualizer-overlay-exempt="shell"
      onTouchStart={e => {
        const touch = e.touches[0];
        swipeStartRef.current = touch ? { x: touch.clientX, y: touch.clientY } : null;
      }}
      onTouchMove={e => {
        const start = swipeStartRef.current;
        const touch = e.touches[0];
        if (!start || !touch) return;
        const dy = touch.clientY - start.y;
        if (dy < -SWIPE_OPEN_PX && Math.abs(dy) > Math.abs(touch.clientX - start.x)) {
          swipeStartRef.current = null;
          openPlayer();
        }
      }}
      onTouchEnd={() => { swipeStartRef.current = null; }}
    >
      <button
        type="button"
        className="mobile-miniplayer__open"
        onClick={openPlayer}
        aria-label={`${t('queue.touchNowPlaying')}: ${title}`}
      >
        <span className="mobile-miniplayer__cover">
          {currentRadio?.coverArt
            ? <CoverArtImage coverRef={radioCoverRef(currentRadio)} displayCssPx={48} surface="dense" alt="" />
            : !currentRadio && cover
            ? <img src={cover} alt="" />
            : currentRadio ? <Radio size={22} aria-hidden="true" /> : <Music size={22} aria-hidden="true" />}
        </span>
        <span className="mobile-miniplayer__text">
          <span className="mobile-miniplayer__title">{title}</span>
          <span className={`mobile-miniplayer__subtitle${hubRemote ? ' is-hub' : ''}`}>{subtitle}</span>
        </span>
      </button>
      <button
        type="button"
        className="mobile-icon-btn"
        onClick={toggle}
        aria-label={isPlaying ? t('player.pause') : t('common.play')}
      >
        {isPlaying
          ? <Pause size={24} fill="currentColor" aria-hidden="true" />
          : <Play size={24} fill="currentColor" aria-hidden="true" />}
      </button>
      {/* With a hub set up, the hub button takes the place of Next. */}
      {hubSetUp && <MobileHubButton className="mobile-icon-btn mobile-miniplayer__hub" />}
      {showNext && (
        <button
          type="button"
          className="mobile-icon-btn mobile-miniplayer__next"
          onClick={skip}
          aria-label={t('player.next')}
        >
          <NextIcon size={24} fill="currentColor" aria-hidden="true" />
        </button>
      )}
      <MiniProgress />
    </div>
  );
}
