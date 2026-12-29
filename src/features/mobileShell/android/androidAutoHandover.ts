/**
 * ⚠️ Android territory. The app takes over from the car's own player
 * (`src-tauri/android/PsysonicCarPlayer.kt`), which plays while Psysonic is closed: its queue or
 * station, the position, and the songs it played, to scrobble. The car player holds still from
 * then on and is let go once the app is heard; if the app does not get the music going, the car
 * player carries on. So neither do both play nor does the music end.
 */
import {
  bindQueueServerId,
  getPlaybackProgressSnapshot,
  playbackCacheKeyForTrack,
  preparePausedRestoreOnStartup,
  seedQueueResolver,
  setIsAudioPaused,
  setSeekFallbackVisualTarget,
  startupQueueSettled,
  submitTrackScrobble,
  subscribePlaybackProgress,
  toQueueItemRefs,
  usePlayerStore,
} from '@/features/playback';
import { useAuthStore } from '@/store/authStore';
import { frontendDebugLog } from '@/lib/api/debugLog';
import type { Track } from '@/lib/media/trackTypes';

interface CarHandoverHost {
  /** Holds the car player and returns what it played (`CarHandover`), or '' for nothing. */
  takeCarPlayer?(): string;
  /** `taken`: the app plays, the car player goes. Otherwise it plays on. */
  finishCarHandover?(taken: boolean): void;
}

function host(): CarHandoverHost | undefined {
  return (window as unknown as { PsysonicAndroidMedia?: CarHandoverHost }).PsysonicAndroidMedia;
}

/** A queue the car player played: the app plays on from the same spot and scrobbles what it heard. */
export interface CarHandover {
  tracks: Track[];
  index: number;
  positionSecs: number;
  playing: boolean;
  played: Array<{ track: Track; startedAtMs: number }>;
  /** A station played instead of a queue. */
  station?: { id: string; name: string; url: string };
}

/** The car player's queue reaches the app's player once that track is playing. */
const HANDOVER_START_TIMEOUT_MS = 15000;
/** A startup restore that never finishes must not keep the car player going for good. */
const HANDOVER_WAIT_LIMIT_MS = 30000;

export function applyCarHandover(handover: CarHandover): void {
  for (const { track, startedAtMs } of handover.played) {
    submitTrackScrobble(track, playbackCacheKeyForTrack(track), startedAtMs);
  }
  if (handover.station) {
    const { id, name, url } = handover.station;
    if (handover.playing) usePlayerStore.getState().playRadio({ id, name, streamUrl: url });
    return;
  }
  const target = handover.tracks[handover.index];
  if (!target) return;
  const atSeconds = handover.positionSecs > 1 ? handover.positionSecs : 0;
  const player = usePlayerStore.getState();
  const serverId = target.serverId ?? useAuthStore.getState().activeServerId;
  const oneServer = !!serverId && handover.tracks.every(track => (track.serverId ?? serverId) === serverId);
  if (!player.isPlaying && oneServer) {
    // As the app's own restored queue: the engine loads the song at its spot. `playTrack` moves
    // there only after the start, which a stream that just opened refuses; it started over then.
    seedQueueResolver(serverId, handover.tracks);
    bindQueueServerId(serverId);
    const queueItems = toQueueItemRefs(serverId, handover.tracks);
    usePlayerStore.setState({ queueItems, queueIndex: handover.index, currentTrack: target, currentTime: atSeconds });
    if (handover.playing) {
      // The engine may hold the song restored at the app's start.
      setIsAudioPaused(false);
      usePlayerStore.getState().resume();
    } else {
      preparePausedRestoreOnStartup(target, queueItems, handover.index, atSeconds);
    }
    return;
  }
  // The start position rides on the seek target, which `playTrack` starts the track at.
  setSeekFallbackVisualTarget(atSeconds > 0 ? { trackId: target.id, seconds: atSeconds, setAtMs: Date.now() } : null);
  player.playTrack(target, handover.tracks, true, false, handover.index);
  if (handover.playing) return;
  const startedAt = Date.now();
  const off = usePlayerStore.subscribe(state => {
    if (Date.now() - startedAt > HANDOVER_START_TIMEOUT_MS) {
      off();
      return;
    }
    if (!state.isPlaying || state.currentTrack?.id !== target.id) return;
    off();
    state.pause();
  });
}

/** Whether the app is heard with what it took over, within the time it has. */
function appIsHeard(handover: CarHandover): Promise<boolean> {
  const targetId = handover.tracks[handover.index]?.id;
  return new Promise(resolve => {
    let lastTime: number | null = null;
    const check = () => {
      const { isPlaying, currentTrack, currentRadio } = usePlayerStore.getState();
      if (!isPlaying) return;
      // A station reports no progress; anything else playing by now is the listener's own pick.
      if (currentRadio || currentTrack?.id !== targetId) {
        if (currentRadio || currentTrack) done(true);
        return;
      }
      const { currentTime, buffering } = getPlaybackProgressSnapshot();
      if (buffering) return;
      if (lastTime !== null && currentTime > lastTime) done(true);
      else lastTime = currentTime;
    };
    const offProgress = subscribePlaybackProgress(check);
    const offPlayer = usePlayerStore.subscribe(check);
    const timer = setTimeout(() => done(false), HANDOVER_START_TIMEOUT_MS);
    const done = (heard: boolean) => {
      offProgress();
      offPlayer();
      clearTimeout(timer);
      resolve(heard);
    };
  });
}

export function takeOverCarPlayer(): void {
  const json = host()?.takeCarPlayer?.() ?? '';
  if (!json) return;
  const handover = JSON.parse(json) as CarHandover;
  const waitForSound = handover.playing && (handover.tracks.length > 0 || !!handover.station);
  frontendDebugLog('car', JSON.stringify({ step: 'handover', playing: handover.playing }));
  try {
    applyCarHandover(handover);
  } catch (e) {
    host()?.finishCarHandover?.(false);
    throw e;
  }
  if (!waitForSound) {
    host()?.finishCarHandover?.(true);
    return;
  }
  void appIsHeard(handover).then(heard => {
    frontendDebugLog('car', JSON.stringify({ step: 'handover', heard }));
    if (!heard) usePlayerStore.getState().pause();
    host()?.finishCarHandover?.(heard);
  });
}

/**
 * Takes over once the app's own startup queue restore is through (it would replace the queue
 * otherwise). Returns the cleanup.
 */
export function takeOverCarPlayerAfterStart(): () => void {
  let disposed = false;
  void Promise.race([startupQueueSettled, new Promise(resolve => setTimeout(resolve, HANDOVER_WAIT_LIMIT_MS))])
    .then(() => { if (!disposed) takeOverCarPlayer(); })
    .catch(e => frontendDebugLog('car', JSON.stringify({ step: 'handover', error: String(e) })));
  return () => { disposed = true; };
}
