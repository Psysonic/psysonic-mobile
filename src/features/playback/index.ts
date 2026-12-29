/**
 * Playback feature public surface. Cross-feature consumers import from here
 * (not deep module paths) so the dependency-cruiser layering guard stays green.
 * Kept intentionally small — extend as other features need a symbol.
 */
export { usePlayerStore } from './store/playerStore';
export { previewInputFromSong, usePreviewStore } from './store/previewStore';
export { resolveTrackArtistRefs } from './utils/playback/trackArtistRefs';
export { seedQueueResolver } from './store/queueTrackResolver';
export { resolveQueueTrack } from './store/queueTrackView';
export { setContextMenuInterceptor, type ContextMenuRequest } from './store/contextMenuInterceptor';
export { queueSongStar } from './store/pendingStarSync';
export { BulkTrackRating } from './components/BulkTrackRating';
export { getPlaybackProgressSnapshot, subscribePlaybackProgress } from './store/playbackProgress';
export type { PlaybackProgressSnapshot } from './store/playbackProgress';
export { getSmoothPlaybackTime, subscribeSmoothPlaybackTime } from './store/playbackProgressSmooth';
export {
  playbackCacheKeyForTrack,
  playbackCoverArtForAlbum,
  playbackProfileIdForTrack,
} from './utils/playback/playbackServer';
export { useVolumeToggle } from './hooks/useVolumeToggle';
export { useTrackPlayStats } from './hooks/useTrackPlayStats';
export { usePlaybackLibraryNavigate } from './hooks/usePlaybackLibraryNavigate';
export { useDebouncedBuffering } from './hooks/useDebouncedBuffering';
export { TrackArtistLinks } from './components/TrackArtistLinks';
export { ScrobbleActionButton } from './components/playerBar/ScrobbleStatus';
/** Visualizer tap and reactive availability for internet radio. */
export {
  getRadioSpectrumAnalyser,
  getRadioSpectrumAvailability,
  subscribeRadioSpectrumAvailability,
} from './utils/audio/radioEqGraph';
export { sameQueueTrack } from './utils/playback/queueIdentity';
export { queueTrackIdsForServerProfile } from './utils/playback/trackServerScope';
export { playTimelineFromHere } from './utils/playTimelineHistoryTrack';
export { enqueueAndPlay } from './utils/playback/playSong';
export { shuffleTracks } from './utils/playback/shuffleTracks';
export { NowPlayingMarker } from './components/NowPlayingMarker';
export { useIsNowPlaying } from './hooks/useIsNowPlaying';
export { withQueueSource, type QueueSource } from './store/pendingQueueSource';
export { fetchGenreCatalog, fetchScopedGenreCatalog } from './utils/playback/genreBrowsePlayback';
export { onNaturalTrackEnd } from './store/naturalTrackEnd';
export { playListFromPosition } from './utils/playback/playListFromPosition';
export { skipToNextAlbum, skipToPreviousAlbum } from './store/albumSkip';
export { albumSkipTooltip } from './utils/albumSkipTooltip';
export { usePlayQueueSyncSettingsStore } from './store/playQueueSyncSettingsStore';
/** Transition mode, playback delay and schedule: used by the touch shell's player. */
export { getTransitionMode, setTransitionMode, type TransitionMode } from './utils/playback/playbackTransition';
export { usePlaybackDelayPress } from './hooks/usePlaybackDelayPress';
export { default as PlaybackDelayModal } from './components/PlaybackDelayModal';
export { default as PlaybackScheduleBadge } from './components/PlaybackScheduleBadge';
export { usePlaybackScheduleRemaining } from './utils/playbackScheduleFormat';
/** Song Info content (data + rows), shared by the desktop modal and the touch shell's sheet. */
export { useSongInfoData } from './hooks/useSongInfoData';
export { default as SongInfoRows } from './components/SongInfoRows';
/** Touch shell: lock screen, car lists, Android Auto snapshot, infinite queue on gapless. */
export { topUpInfiniteQueueAhead } from './store/nextAction';
export { RADIO_STARTING_EVENT } from './store/radioPlayer';
export { playbackWanted } from './store/playbackWanted';
export { usePlaybackAlternativeStore } from './store/playbackAlternativeStore';
export { fetchGenreTracksForPlayback } from './utils/playback/genreBrowsePlayback';
export { resolvePlaybackUrl } from './utils/playback/resolvePlaybackUrl';
export { rememberPlayStats, submitTrackScrobble } from './store/submitTrackScrobble';
export { retryOwedServerPlays, setupOwedServerPlays } from './store/owedServerPlays';
export { useOwedServerPlaysStore } from './store/owedServerPlaysStore';
export { startupQueueSettled } from './store/startupQueueSettled';
export { preparePausedRestoreOnStartup } from './store/pausedRestorePrepare';
export { setIsAudioPaused } from './store/engineState';
export { toQueueItemRefs } from './store/queueItemRef';
export { setSeekFallbackVisualTarget } from './store/seekFallbackState';
export { bindQueueServerId } from './utils/playback/playbackServer';
export { drawCurve, EQ_CURVE_GEOMETRY } from './utils/audio/eqCurve';
// For features that play on or control another device (the hub client): the routing hook for
// player actions and the one interface into the queue sync and engine state. Nothing else of
// playback's internals is exported for them.
export {
  ROUTED_QUEUE_ACTIONS,
  ROUTED_TRANSPORT_ACTIONS,
  setPlaybackRouter,
  type PlaybackRouter,
  type RoutedPlaybackAction,
} from './store/playbackRouting';
export { getLocalPlaybackActions, remotePlayback, type RemotePlayback } from './remotePlaybackPort';
export { getQueueTracksView } from './store/queueTrackView';
export { usePlayerBarAnchoredPopover } from './hooks/usePlayerBarAnchoredPopover';
export { emitPlaySessionRecorded, onPlaySessionRecorded } from './store/playSessionRecorded';

export { addToCastQueue, registerCastQueueAdd, registerCastTrackSelection, selectCastTrack } from './store/castTrackSelection';

export { applyMappedQueue } from './store/applyServerPlayQueue';

export { buildInfiniteQueueCandidates } from './utils/playback/buildInfiniteQueueCandidates';
export { queueTrackIdentityKey } from './utils/playback/queueIdentity';

/** Android TV build: the native TV screens' web side (`features/tvNative`). */
export { markStartupQueueSettled } from './store/startupQueueSettled';
export { playRadioStream, stopRadio } from './store/radioPlayer';
export { analysisTrackRef } from './store/analysisTrackRef';
export {
  autodjJsTriggerAtSec,
  computeAutodjJsOverlap,
  shouldJsDriveAutodjTransition,
} from './utils/playback/autodjAutoAdvance';
export {
  fetchRandomMixSongsUntilFull,
  filterSongsForLuckyMixRatings,
  filterTopArtistsForMixRatings,
  getMixMinRatingsConfigFromAuth,
} from './utils/mixRatingFilter';
