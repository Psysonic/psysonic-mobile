import { useCastCover } from '../android/castCover';
import { useCallback, useEffect, useRef, useState, useSyncExternalStore, type CSSProperties } from 'react';
import { useNavigate } from 'react-router';
import { useTranslation } from 'react-i18next';
import { useCastModes, useCastQueueView } from '../android/castQueueView';
import { castCommand, googleCast, useCastState, type GoogleCastState } from '@/features/mobileShell/android/googleCast';
import {
  Cast, ChevronDown, ChevronUp, Heart, List, ListMusic, MessageSquareQuote, MicVocal, Moon, MoreHorizontal, Music, Pause, Play, Radio, SlidersHorizontal,
  Repeat, Repeat1, Shuffle, SkipBack, SkipForward, Sunrise,
} from 'lucide-react';
import {
  getPlaybackProgressSnapshot,
  PlaybackDelayModal,
  PlaybackScheduleBadge,
  queueSongStar,
  subscribePlaybackProgress,
  TrackArtistLinks,
  usePlaybackDelayPress,
  usePlaybackLibraryNavigate,
  usePlaybackScheduleRemaining,
  usePlayerStore,
} from '@/features/playback';
import { usePlaybackCoverArt } from '@/cover/usePlaybackCoverArt';
import { usePlaybackTrackCoverRef } from '@/cover/useLibraryCoverRef';
import { useCachedUrl } from '@/ui/CachedImage';
import { CoverArtImage } from '@/cover/CoverArtImage';
import { radioCoverRef } from '@/cover/ref';
import PsysonicLogo from '@/ui/PsysonicLogo';
import TouchMarquee from './TouchMarquee';
import { useCoverAccentColor } from '@/features/nowPlaying';
import { LyricsPane } from '@/features/lyrics';
import { WaveformSeek } from '@/features/waveform';
import { effectiveAudioFormat } from '@/lib/media/streamFormat';
import { formatTrackTime } from '@/lib/format/formatDuration';
import { ownedOverrideValue } from '@/lib/util/ownedEntityKey';
import { prepareTransientUiOpen } from '@/lib/dom/transientUi';
import MobileSheet from '@/features/mobileShell/components/MobileSheet';
import { allowLandscape } from '@/features/mobileShell/utils/landscape';
import { isOrbitGuestFollowingHost, useOrbitStore } from '@/features/orbit';
import MobileQueueSheet from '@/features/mobileShell/components/MobileQueueSheet';
import MobileAudioOptionsSheet from '@/features/mobileShell/components/MobileAudioOptionsSheet';
import MobileEqSheet from '@/features/mobileShell/components/MobileEqSheet';
import { eqActive, useEqStore } from '@/store/eqStore';
import { useViewPlaying, useViewRepeat, useViewShuffle, useViewTrack } from '@/features/hub';
import MobileHubButton from '@/features/mobileShell/components/MobileHubButton';
import { holdNativeControls } from '@/features/mobileShell/ios/nativeBars';
import { usePlayerPanel } from '@/features/mobileShell/ios/usePlayerPanel';
import { IS_IOS } from '@/lib/util/platform';

/** iOS: like their native twins (`ios/nativeControls.ts`). */
const LyricsIcon = IS_IOS ? MessageSquareQuote : MicVocal;
const QueueIcon = IS_IOS ? List : ListMusic;

/** Height of the seek area, plain bar or waveform alike (px). */
const SEEK_SLOT_PX = 32;

/** Finger travel before a downward swipe takes over. */
const SWIPE_START_PX = 12;
/** Swipe distance that closes the player on release. */
const SWIPE_CLOSE_PX = 120;
/** Sideways swipe across the cover that skips on release (left: next, right: previous). */
const SWIPE_SKIP_PX = 70;

function usePlaybackProgress() {
  return useSyncExternalStore(
    onStoreChange => subscribePlaybackProgress(() => onStoreChange()),
    getPlaybackProgressSnapshot,
    getPlaybackProgressSnapshot,
  );
}

/**
 * Seek bar with drag preview; the seek is sent once on release. Once the
 * track's waveform is analysed, the desktop waveform seekbar (in the user's
 * seekbar style) replaces the plain bar.
 */
function Scrubber({ duration, formatLabel, cast }: { cast?: GoogleCastState; duration: number; formatLabel: string | null }) {
  const { t } = useTranslation();
  const localSeek = usePlayerStore(s => s.seek);
  const seekDisabled = !!cast && (!cast.canSeek || duration <= 0);
  const seek = (fraction: number) => {
    if (seekDisabled) return;
    if (cast) castCommand('seek', fraction * duration);
    else localSeek(fraction);
  };
  const currentTrackId = usePlayerStore(s => s.currentTrack?.id);
  const hasWaveform = usePlayerStore(s => (s.waveformBins?.length ?? 0) > 0);
  const local = usePlaybackProgress();
  const currentTime = cast ? cast.position ?? 0 : local.currentTime;
  const progress = cast ? currentTime / (duration || 1) : local.progress;
  const barRef = useRef<HTMLDivElement>(null);
  const [preview, setPreview] = useState<number | null>(null);
  const draggingRef = useRef(false);

  useEffect(() => {
    // React Compiler set-state-in-effect rule: a track change cancels a drag preview.
    // eslint-disable-next-line react-hooks/set-state-in-effect
    setPreview(null);
    draggingRef.current = false;
  }, [currentTrackId, cast?.contentId, seekDisabled]);

  const fractionAt = (clientX: number) => {
    const rect = barRef.current?.getBoundingClientRect();
    if (!rect || rect.width === 0) return 0;
    return Math.max(0, Math.min(1, (clientX - rect.left) / rect.width));
  };

  const shown = preview ?? progress;
  const shownTime = preview !== null && duration > 0 ? preview * duration : currentTime;

  return (
    <div className="mobile-player__scrubber">
      {/* Fixed-height slot: the cover keeps its size when the waveform arrives. */}
      <div className="mobile-player__seek-slot">
      {hasWaveform && !cast ? (
        <div
          className="mobile-player__waveform"
          role="slider"
          tabIndex={0}
          aria-label={t('player.seek')}
          aria-valuemin={0}
          aria-valuemax={Math.round(duration)}
          aria-valuenow={Math.round(currentTime)}
          aria-valuetext={formatTrackTime(currentTime)}
          onKeyDown={e => {
            if (duration <= 0) return;
            const step = 5 / duration;
            if (e.key === 'ArrowRight') seek(Math.min(1, progress + step));
            if (e.key === 'ArrowLeft') seek(Math.max(0, progress - step));
          }}
        >
          <WaveformSeek trackId={currentTrackId} height={SEEK_SLOT_PX} touch />
        </div>
      ) : (
      <div
        ref={barRef}
        className={`mobile-player__bar${preview !== null ? ' is-dragging' : ''}`}
        role="slider"
        tabIndex={0}
        aria-label={t('player.seek')}
        aria-valuemin={0}
        aria-valuemax={Math.round(duration)}
        aria-disabled={seekDisabled || undefined}
        aria-valuenow={Math.round(shownTime)}
        aria-valuetext={formatTrackTime(shownTime)}
        onPointerDown={e => {
          if (seekDisabled) return;
          draggingRef.current = true;
          e.currentTarget.setPointerCapture(e.pointerId);
          setPreview(fractionAt(e.clientX));
        }}
        onPointerMove={e => { if (draggingRef.current) setPreview(fractionAt(e.clientX)); }}
        onPointerUp={e => {
          if (!draggingRef.current) return;
          draggingRef.current = false;
          const fraction = fractionAt(e.clientX);
          setPreview(null);
          seek(fraction);
        }}
        onPointerCancel={() => { draggingRef.current = false; setPreview(null); }}
        onKeyDown={e => {
          if (duration <= 0) return;
          const step = 5 / duration;
          if (e.key === 'ArrowRight') seek(Math.min(1, progress + step));
          if (e.key === 'ArrowLeft') seek(Math.max(0, progress - step));
        }}
      >
        <span className="mobile-player__bar-track" aria-hidden="true">
          <span className="mobile-player__bar-fill" style={{ transform: `scaleX(${shown})` }} />
        </span>
      </div>
      )}
      </div>
      <div className="mobile-player__times">
        <span>{formatTrackTime(shownTime)}</span>
        {formatLabel && <span className="mobile-player__format">{formatLabel}</span>}
        <span>-{formatTrackTime(Math.max(0, duration - shownTime))}</span>
      </div>
    </div>
  );
}

/** Full-screen player for `/now-playing` in the touch shell. */
/**
 * Receiver volume. While the thumb moves (and briefly after), the slider shows its own value:
 * the receiver reports back with a delay, and following those reports made the thumb jump.
 * Changes go out at most every 150 ms, the last one always.
 */
function CastVolume({ volume, label }: { volume: number; label: string }) {
  const [local, setLocal] = useState<number | null>(null);
  const sendTimer = useRef<ReturnType<typeof setTimeout> | undefined>(undefined);
  const lastSent = useRef(0);
  const pending = useRef<number | null>(null);
  const holdUntil = useRef(0);
  useEffect(() => () => clearTimeout(sendTimer.current), []);
  useEffect(() => {
    if (local === null) return;
    if (Math.abs(volume - local) < 0.02 || Date.now() > holdUntil.current) { setLocal(null); return; }
    const release = setTimeout(() => setLocal(null), holdUntil.current - Date.now());
    return () => clearTimeout(release);
  }, [volume, local]);
  const flush = () => {
    sendTimer.current = undefined;
    if (pending.current === null) return;
    castCommand('volume', pending.current);
    pending.current = null;
    lastSent.current = Date.now();
  };
  const change = (value: number) => {
    setLocal(value);
    holdUntil.current = Date.now() + 2000;
    pending.current = value;
    if (sendTimer.current) return;
    const wait = Math.max(0, 150 - (Date.now() - lastSent.current));
    if (wait === 0) flush();
    else sendTimer.current = setTimeout(flush, wait);
  };
  return (
    <label className="mobile-cast-volume">
      {label}
      <input aria-label={label} type="range" min="0" max="1" step="0.01"
        value={local ?? volume} onChange={event => change(Number(event.target.value))} />
    </label>
  );
}

export default function MobilePlayer() {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const navigatePlaybackLibrary = usePlaybackLibraryNavigate();
  // While another device plays through the hub, the player shows and controls that device.
  const currentTrack = useViewTrack();
  // Phones: the player is the one screen that may turn sideways.
  useEffect(() => {
    allowLandscape(true);
    return () => allowLandscape(false);
  }, []);
  const currentRadio = usePlayerStore(s => s.currentRadio);
  // An Orbit guest follows the host; skipping would only stop the local player.
  const guestFollowsHost = useOrbitStore(s => isOrbitGuestFollowingHost(s.role, s.phase));
  const skipLockedTitle = guestFollowsHost ? t('settings.transitionsHostControlled') : undefined;
  const resolvedStreamFormat = usePlayerStore(s => s.resolvedStreamFormat);
  const castState = useCastState();
  const casting = castState.status === 'connected';
  const castLoading = castState.status === 'connecting';
  const castDuration = useCastQueueView(s => s.queue?.tracks[s.queue.index]?.duration);
  const viewedPlaying = useViewPlaying();
  const isPlaying = casting ? !!castState.playing : viewedPlaying;
  const localToggle = usePlayerStore(s => s.togglePlay);
  const togglePlay = () => casting ? castCommand('toggle') : localToggle();
  const localnext = usePlayerStore(s => s.next);
  const next = () => casting ? castCommand('next') : localnext();
  const localprevious = usePlayerStore(s => s.previous);
  const previous = () => casting ? castCommand('prev') : localprevious();
  const localRepeat = useViewRepeat();
  const castRepeat = useCastModes(s => s.repeat);
  const repeatMode = casting ? (['off', 'all', 'one'] as const)[castRepeat] : localRepeat;
  const toggleRepeat = usePlayerStore(s => s.toggleRepeat);
  const localShuffle = useViewShuffle();
  const castShuffle = useCastModes(s => s.shuffle);
  const shuffleMode = casting ? castShuffle : localShuffle;
  const toggleShuffleMode = usePlayerStore(s => s.toggleShuffleMode);
  const starredOverrides = usePlayerStore(s => s.starredOverrides);
  const openContextMenu = usePlayerStore(s => s.openContextMenu);
  const { delayModalOpen, setDelayModalOpen, playPauseBind } = usePlaybackDelayPress(togglePlay);
  const scheduleRemaining = usePlaybackScheduleRemaining();
  const transportRef = useRef<HTMLDivElement>(null);
  const bodyRef = useRef<HTMLDivElement>(null);
  const metaRef = useRef<HTMLDivElement>(null);
  const playSlotRef = useRef<HTMLSpanElement>(null);
  const moreWasOpenRef = useRef(false);
  const [sheet, setSheet] = useState<'queue' | 'lyrics' | 'audio' | 'eq' | 'cast' | null>(null);
  const eqOn = useEqStore(eqActive);



  useEffect(() => {
    if (sheet !== 'cast') return;
    window.PsysonicGoogleCast?.scan(true);
    return () => window.PsysonicGoogleCast?.scan(false);
  }, [sheet]);
  // Swipe down anywhere (outside the seek bar and chip row) closes the player; sideways
  // across the cover skips, as in most players.
  const swipeRef = useRef<{
    x: number; y: number; axis: 'down' | 'side' | null; onCover: boolean; dy: number; dx: number;
  } | null>(null);
  const [swipeY, setSwipeY] = useState(0);
  const [coverX, setCoverX] = useState(0);
  // iOS draws the buttons natively: from the start of a pull (`onTouchMove`) until the player is
  // back in its place, the web ones do.
  // Only the end of the touch lets go: the finger may go back up and pull again.
  const [pulling, setPulling] = useState(false);
  useEffect(() => { holdNativeControls(pulling); }, [pulling]);
  useEffect(() => () => holdNativeControls(false), []);

  const coverRef = usePlaybackTrackCoverRef(currentTrack ?? undefined);
  const { src, cacheKey } = usePlaybackCoverArt(coverRef, 800, {
    // Playback arms the cover chain (see MobilePlayerView): an album playing
    // without a page visit has only the backfill ladder otherwise.
    ensureOpts: {
      artistName: currentTrack?.artist ?? '',
      albumTitle: currentTrack?.album ?? '',
      allowExternalAlbum: true,
    },
  });
  const resolvedCover = useCachedUrl(src, cacheKey);
  const receiverCover = useCastCover(s => s.contentId === castState.contentId ? s.url : undefined);
  const cover = (casting ? receiverCover : undefined) ?? currentTrack?.directCoverArtUrl ?? resolvedCover;
  const accent = useCoverAccentColor(cover);

  const isStarred = currentTrack
    ? (ownedOverrideValue(starredOverrides, currentTrack) ?? !!currentTrack.starred)
    : false;
  const toggleStar = useCallback(() => {
    if (!currentTrack) return;
    queueSongStar(currentTrack.id, !isStarred, currentTrack.serverId);
  }, [currentTrack, isStarred]);

  const close = () => {
    const idx = (window.history.state as { idx?: number } | null)?.idx ?? 0;
    if (idx > 0) navigate(-1);
    else navigate('/', { replace: true });
  };

  const format = currentTrack ? effectiveAudioFormat(currentTrack, resolvedStreamFormat) : null;
  const formatLabel = format
    ? [format.formatLabel, format.bitRate ? `${format.bitRateIsCap ? '≤' : ''}${format.bitRate} kbps` : null]
      .filter(Boolean).join(' · ') || null
    : null;

  const style = {
    '--mobile-player-tint': accent === '0,0,0' ? 'var(--accent-dim)' : `rgba(${accent}, 0.42)`,
  } as CSSProperties;

  const title = casting && castState.title ? castState.title : currentRadio ? currentRadio.name : currentTrack?.title;

  usePlayerPanel(bodyRef, metaRef, !!title);

  const onTouchStart = (e: React.TouchEvent<HTMLDivElement>) => {
    const target = e.target as Element;
    // Touches inside the queue/lyrics sheets bubble here through the portal.
    if (!e.currentTarget.contains(target)) return;
    if (target.closest('[role="slider"], input, .mobile-chips')) return;
    const touch = e.touches[0];
    const onCover = !!target.closest('.mobile-player__cover') && !currentRadio && !guestFollowsHost;
    swipeRef.current = { x: touch.clientX, y: touch.clientY, axis: null, onCover, dy: 0, dx: 0 };
  };
  const onTouchMove = (e: React.TouchEvent<HTMLDivElement>) => {
    const swipe = swipeRef.current;
    if (!swipe) return;
    const touch = e.touches[0];
    const dy = touch.clientY - swipe.y;
    const dx = touch.clientX - swipe.x;
    if (!swipe.axis) {
      if (dy > SWIPE_START_PX && dy > Math.abs(dx)) {
        swipe.axis = 'down';
        holdNativeControls(true);
        setPulling(true);
      } else if (swipe.onCover && Math.abs(dx) > SWIPE_START_PX && Math.abs(dx) > Math.abs(dy)) swipe.axis = 'side';
      else if (Math.abs(dx) > SWIPE_START_PX || dy < -SWIPE_START_PX) {
        swipeRef.current = null;
        return;
      }
    }
    if (swipe.axis === 'down') {
      swipe.dy = Math.max(0, dy);
      setSwipeY(swipe.dy);
    } else if (swipe.axis === 'side') {
      swipe.dx = dx;
      setCoverX(dx);
    }
  };
  const onTouchEnd = () => {
    const swipe = swipeRef.current;
    swipeRef.current = null;
    // The ref, not state: the last move may not have rendered yet.
    if (swipe?.axis === 'down' && swipe.dy > SWIPE_CLOSE_PX) close();
    else {
      setSwipeY(0);
      setPulling(false);
    }
    if (swipe?.axis === 'side') {
      if (swipe.dx <= -SWIPE_SKIP_PX) next();
      else if (swipe.dx >= SWIPE_SKIP_PX) previous();
    }
    setCoverX(0);
  };

  return (
    <div
      className="mobile-player"
      style={swipeY > 0 ? { ...style, transform: `translateY(${swipeY}px)`, transition: 'none' } : style}
      onTouchStart={onTouchStart}
      onTouchMove={onTouchMove}
      onTouchEnd={onTouchEnd}
      onTouchCancel={onTouchEnd}
    >
      <div className="mobile-player__top">
        <button type="button" className="mobile-player__close" onClick={close} aria-label={t('common.back')}>
          <ChevronDown size={30} strokeWidth={2} aria-hidden="true" />
        </button>
        <PsysonicLogo className="mobile-player__logo" gradientIdSuffix="mobile-player" />
      </div>

      {!title ? (
        <div className="mobile-player__empty">
          <Music size={56} aria-hidden="true" />
          <p>{t('nowPlaying.nothingPlaying')}</p>
        </div>
      ) : (
        <>
          <div className="mobile-player__cover-area">
            <div
              className="mobile-player__cover"
              style={coverX !== 0 ? { transform: `translateX(${coverX}px)`, opacity: Math.max(0.4, 1 - Math.abs(coverX) / 400), transition: 'none' } : undefined}
            >
              {currentRadio?.coverArt
                ? <CoverArtImage coverRef={radioCoverRef(currentRadio)} displayCssPx={320} alt="" />
                : !currentRadio && cover
                ? <img src={cover} alt="" />
                : <span className="mobile-player__cover-fallback">
                    {currentRadio ? <Radio size={72} aria-hidden="true" /> : <Music size={72} aria-hidden="true" />}
                  </span>}
            </div>
          </div>

          <div className="mobile-player__body" ref={bodyRef}>
            <div className="mobile-player__meta" ref={metaRef}>
              <div className="mobile-player__meta-text">
                <TouchMarquee className="mobile-player__title" measureKey={title}>{title}</TouchMarquee>
                <TouchMarquee className="mobile-player__artist" measureKey={currentTrack?.id}>
                  {currentTrack && !currentRadio
                    ? <TrackArtistLinks track={currentTrack} onNavigate={navigatePlaybackLibrary} />
                    : t('sidebar.radio')}
                </TouchMarquee>
              </div>
            </div>

            {!currentRadio && <Scrubber cast={casting || castLoading ? castState : undefined} duration={casting ? castState.duration || castDuration || 0 : currentTrack?.duration || 0} formatLabel={formatLabel} />}

            {casting && <CastVolume volume={castState.volume ?? 1} label={t('player.volume')} />}
            <div className="mobile-player__transport" ref={transportRef}>
              <button
                type="button"
                className={`mobile-icon-btn mobile-icon-btn--small${shuffleMode ? ' is-active' : ''}`}
                onClick={() => { if (!casting) return toggleShuffleMode(); castCommand('shuffle', Number(!castShuffle)); }}
                aria-pressed={shuffleMode}
                aria-label={t('player.shuffle')}
                disabled={!!currentRadio}
              >
                <Shuffle size={22} aria-hidden="true" />
              </button>
              <button
                type="button"
                className="mobile-icon-btn mobile-icon-btn--large"
                onClick={() => previous()}
                aria-label={t('player.prev')}
                title={skipLockedTitle}
                disabled={(!casting && !!currentRadio) || guestFollowsHost}
              >
                <SkipBack size={36} fill="currentColor" aria-hidden="true" />
              </button>
              <span className="playback-transport-play-wrap" ref={playSlotRef}>
                <PlaybackScheduleBadge layoutAnchorRef={playSlotRef} />
                <button
                  type="button"
                  className="mobile-player__play"
                  {...playPauseBind}
                  aria-label={isPlaying ? t('player.pause') : t('common.play')}
                >
                  {scheduleRemaining != null ? (
                    <span className={`player-btn-schedule-stack player-btn-schedule-stack--${scheduleRemaining.mode} player-btn-schedule-stack--mobile`}>
                      {scheduleRemaining.mode === 'pause'
                        ? <Moon size={13} strokeWidth={2.5} aria-hidden="true" />
                        : <Sunrise size={13} strokeWidth={2.5} aria-hidden="true" />}
                      <span className="player-btn-schedule-time player-btn-schedule-time--mobile">{scheduleRemaining.remaining}</span>
                    </span>
                  ) : isPlaying
                    ? <Pause size={28} fill="currentColor" aria-hidden="true" />
                    : <Play size={28} fill="currentColor" aria-hidden="true" />}
                </button>
              </span>
              <button
                type="button"
                className="mobile-icon-btn mobile-icon-btn--large"
                onClick={() => next()}
                aria-label={t('player.next')}
                title={skipLockedTitle}
                disabled={(!casting && !!currentRadio) || guestFollowsHost}
              >
                <SkipForward size={36} fill="currentColor" aria-hidden="true" />
              </button>
              <button
                type="button"
                className={`mobile-icon-btn mobile-icon-btn--small${repeatMode !== 'off' ? ' is-active' : ''}`}
                onClick={() => { if (!casting) return toggleRepeat(); castCommand('repeat', (castRepeat + 1) % 3); }}
                aria-pressed={repeatMode !== 'off'}
                aria-label={t('player.repeat')}
                disabled={!!currentRadio}
              >
                {repeatMode === 'one' ? <Repeat1 size={22} aria-hidden="true" /> : <Repeat size={22} aria-hidden="true" />}
              </button>
            </div>

            {/* Transitions and normalization slide up from this arrow (an options sheet over the player). */}
            <div className="mobile-player__modes">
              <button
                type="button"
                className="mobile-player__options-btn"
                aria-label={t('settings.tabAudio')}
                aria-haspopup="dialog"
                onClick={() => setSheet('audio')}
              >
                <ChevronUp size={28} strokeWidth={2.4} aria-hidden="true" />
              </button>
            </div>

            {/* Icon-only; the names are the buttons' accessible labels. */}
            <div className="mobile-player__footer">
              <button
                type="button"
                className={`mobile-footer-btn${isStarred ? ' is-active' : ''}`}
                onClick={toggleStar}
                aria-pressed={isStarred}
                aria-label={isStarred ? t('contextMenu.unfavorite') : t('contextMenu.favorite')}
                disabled={!currentTrack || !!currentRadio}
              >
                <Heart size={22} fill={isStarred ? 'currentColor' : 'none'} aria-hidden="true" />
              </button>
              <button
                type="button"
                className="mobile-footer-btn"
                onClick={() => setSheet('lyrics')}
                aria-label={t('player.lyrics')}
                disabled={!!currentRadio}
              >
                <LyricsIcon size={22} aria-hidden="true" />
              </button>
              <MobileHubButton className="mobile-footer-btn" />
              <button
                type="button"
                className={`mobile-footer-btn${eqOn ? ' is-active' : ''}`}
                onClick={() => setSheet('eq')}
                aria-label={t('settings.eqTitle')}
              >
                <SlidersHorizontal size={22} aria-hidden="true" />
              </button>
              <button
                type="button"
                className="mobile-footer-btn"
                onClick={() => setSheet('queue')}
                aria-label={t('queue.title')}
              >
                <QueueIcon size={22} aria-hidden="true" />
              </button>
              {googleCast.isAvailable() && (
                <button
                  type="button"
                  className={`mobile-footer-btn${casting ? ' is-casting' : ''}`}
                  onClick={() => setSheet('cast')}
                  aria-haspopup="dialog"
                  aria-label={t('cast.title')}
                >
                  <Cast size={22} aria-hidden="true" />
                </button>
              )}
              <button
                type="button"
                className="mobile-footer-btn"
                aria-label={t('player.moreOptions')}
                aria-haspopup="menu"
                disabled={!currentTrack || !!currentRadio}
                // The menu closes on mousedown, which lands before this click:
                // note on pointerdown whether it was open, so a second tap closes it.
                onPointerDown={() => { moreWasOpenRef.current = usePlayerStore.getState().contextMenu.isOpen; }}
                onClick={e => {
                  if (moreWasOpenRef.current) { moreWasOpenRef.current = false; return; }
                  if (!currentTrack) return;
                  prepareTransientUiOpen();
                  const r = e.currentTarget.getBoundingClientRect();
                  openContextMenu(r.right, r.top, currentTrack, 'song', undefined, undefined, undefined, undefined, true, undefined, undefined, true, true);
                }}
              >
                <MoreHorizontal size={22} aria-hidden="true" />
              </button>

            </div>
          </div>
        </>
      )}

      {sheet === 'cast' && (
        <MobileSheet title={t('cast.title')} onClose={() => setSheet(null)}>
          {castState.status === 'error' && <p role="alert">{t(
            castState.message === 'connect_failed' ? 'cast.connectFailed'
              : castState.message === 'receiver_gone' ? 'cast.receiverGone' : 'cast.unavailable')}</p>}
          {castState.status !== 'error' && !castState.routes?.length && <p>{t('cast.searching')}</p>}
          {castState.routes?.map(route => (
            <button type="button" className={`hub-device-row mobile-cast-row${casting && route.id === castState.routeId ? ' is-selected' : ''}`}
              aria-pressed={casting && route.id === castState.routeId} key={route.id}
              onClick={() => { window.PsysonicGoogleCast?.select(route.id); setSheet(null); }}>
              <Cast size={18} /> {route.name}
            </button>
          ))}
          {castState.status === 'connected' && <button type="button" onClick={() => googleCast.endSession()}>{t('cast.disconnect')}</button>}
        </MobileSheet>
      )}
      {sheet === 'queue' && <MobileQueueSheet onClose={() => setSheet(null)} />}
      {sheet === 'audio' && <MobileAudioOptionsSheet radio={!!currentRadio} onClose={() => setSheet(null)} />}
      {sheet === 'eq' && <MobileEqSheet onClose={() => setSheet(null)} />}
      {sheet === 'lyrics' && (
        <MobileSheet title={t('player.lyrics')} onClose={() => setSheet(null)} className="mobile-sheet--tall">
          <LyricsPane currentTrack={currentTrack} />
        </MobileSheet>
      )}
      <PlaybackDelayModal open={delayModalOpen} onClose={() => setDelayModalOpen(false)} anchorRef={transportRef} />
    </div>
  );
}
