import { invoke } from '@tauri-apps/api/core';
import { mprisSetMetadata, mprisSetPlayback, mprisSetVolume } from '@/lib/api/mpris';
import { resolvePlaybackCoverScope } from '@/cover/ref';
import { resolveTrackCoverRefFromLibrary } from '@/cover/resolveEntryLibrary';
import { coverArtUrlForMpris, radioCoverUrlForMpris } from '@/cover/integrations/mpris';
import { usePlayerStore } from '@/features/playback/store/playerStore';
import { getPlaybackProgressSnapshot, subscribePlaybackProgress } from '@/features/playback/store/playbackProgress';
import { ownedEntityKey } from '@/lib/util/ownedEntityKey';
import { IS_MOBILE_SHELL } from '@/lib/util/platform';
import { playbackWanted } from '@/features/playback/store/playbackWanted';

/**
 * MPRIS / OS media-controls sync. Whenever the current track, playback state,
 * or volume changes, pushes updates to the Rust souvlaki MediaControls so the
 * OS media overlay stays accurate. Returns a cleanup function.
 */
export function setupMprisSync(): () => void {
  let prevTrackId: string | null = null;
  let prevRadioKey: string | null = null;
  let prevIsPlaying: boolean | null = null;
  let prevVolume = usePlayerStore.getState().volume;
  let lastMprisPositionUpdate = 0;
  /** Position last told to the OS while paused; a seek away from it is told again. */
  let pausedPositionSent: number | null = null;
  /** Mobile: whether the song told last was waiting for data. */
  let prevBuffering = false;

  mprisSetVolume(prevVolume).catch(() => {});

  const unsubMpris = usePlayerStore.subscribe((state) => {
    const { currentTrack, currentRadio, volume } = state;
    const isPlaying = playbackWanted(state);
    const buffering = IS_MOBILE_SHELL && isPlaying && !currentRadio && state.isPlaybackBuffering;

    if (volume !== prevVolume) {
      prevVolume = volume;
      mprisSetVolume(volume).catch(() => {});
    }

    // Update metadata when track changes
    if (currentTrack && currentTrack.id !== prevTrackId) {
      prevTrackId = currentTrack.id;
      prevRadioKey = null;
      const title = currentTrack.title;
      const artist = currentTrack.artist;
      const album = currentTrack.album;
      const durationSecs = currentTrack.duration;
      const trackId = currentTrack.id;
      // The title goes out at once: it waited for the cover before and was missing on the
      // lock screen, Bluetooth and CarPlay whenever no cover was found or the lookup failed.
      const push = (coverUrl: string | undefined) => mprisSetMetadata({
        title,
        artist,
        album,
        coverUrl,
        durationSecs,
      }).catch(() => {});
      void push(undefined);
      if (currentTrack.coverArt && currentTrack.albumId) {
        resolveTrackCoverRefFromLibrary(
          {
            id: currentTrack.id,
            albumId: currentTrack.albumId,
            coverArt: currentTrack.coverArt,
            discNumber: (currentTrack as { discNumber?: number }).discNumber,
          },
          resolvePlaybackCoverScope(),
        )
          .then(ref => (ref ? coverArtUrlForMpris(ref) : null))
          .then(coverUrl => {
            // The cover resolves late: a skip meanwhile must not show the old title again.
            if (!coverUrl || usePlayerStore.getState().currentTrack?.id !== trackId) return;
            return push(coverUrl);
          })
          .catch(() => {});
      }
    }

    // Update metadata when a radio station starts (initial push — station name as title).
    // ICY StreamTitle updates are forwarded by the radio:metadata listener below.
    const currentRadioKey = currentRadio ? ownedEntityKey(currentRadio) : null;
    if (currentRadio && currentRadioKey !== prevRadioKey) {
      prevRadioKey = currentRadioKey;
      prevTrackId = null;
      const push = (coverUrl: string | null) => mprisSetMetadata({
        title: currentRadio.name,
        artist: null,
        album: null,
        coverUrl,
        durationSecs: null,
      }).catch(() => {});
      if (IS_MOBILE_SHELL) {
        const radioKey = currentRadioKey;
        void radioCoverUrlForMpris(currentRadio).then(coverUrl => {
          const now = usePlayerStore.getState().currentRadio;
          if (now && ownedEntityKey(now) === radioKey) void push(coverUrl);
        });
      } else {
        void push(null);
      }
    }

    // Update playback state on play/pause change (use live snapshot — persisted
    // store currentTime is intentionally coarse between commits).
    const playbackChanged = isPlaying !== prevIsPlaying;
    if (playbackChanged || buffering !== prevBuffering) {
      prevBuffering = buffering;
      prevIsPlaying = isPlaying;
      lastMprisPositionUpdate = Date.now();
      const pos = getPlaybackProgressSnapshot().currentTime;
      pausedPositionSent = isPlaying ? null : pos;
      mprisSetPlayback({
        playing: isPlaying,
        positionSecs: pos > 0 ? pos : null,
        ...(buffering ? { buffering } : {}),
      }).catch(() => {});
      if (playbackChanged) invoke('update_taskbar_icon', { isPlaying }).catch(() => {});
      return;
    }
  });
  const unsubMprisProgress = subscribePlaybackProgress(({ currentTime }) => {
    const state = usePlayerStore.getState();
    if (state.currentRadio) return;
    const isPlaying = playbackWanted(state);
    if (!isPlaying) {
      // A seek while paused: the lock screen's bar jumped back to where the pause began.
      if (pausedPositionSent !== null && Math.abs(currentTime - pausedPositionSent) < 1) return;
      pausedPositionSent = currentTime;
      mprisSetPlayback({ playing: false, positionSecs: currentTime }).catch(() => {});
      return;
    }
    pausedPositionSent = null;
    if (Date.now() - lastMprisPositionUpdate < 1500) return;
    lastMprisPositionUpdate = Date.now();
    mprisSetPlayback({
      playing: true,
      positionSecs: currentTime,
      ...(prevBuffering ? { buffering: true } : {}),
    }).catch(() => {});
  });

  return () => {
    unsubMpris();
    unsubMprisProgress();
  };
}
