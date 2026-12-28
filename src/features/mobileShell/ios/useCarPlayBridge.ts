import { useEffect } from 'react';
import { emit, listen } from '@tauri-apps/api/event';
import { usePlayerStore } from '@/features/playback';
import { useAuthStore } from '@/store/authStore';
import { useEqStore } from '@/store/eqStore';
import { frontendDebugLog } from '@/lib/api/debugLog';
import {
  carPlayCommand,
  carPlayList,
  carPlayListFailed,
  carPlayPlay,
  carPlayState,
  watchCarSongTabs,
  type CarPlayState,
} from '@/features/mobileShell/car/carplayContent';

interface ListRequest {
  requestId: number;
  node: string;
}

interface PlayRequest {
  node: string;
}

interface CommandRequest {
  action: string;
}

const sameState = (a: CarPlayState, b: CarPlayState) =>
  a.shuffle === b.shuffle && a.repeat === b.repeat && a.starred === b.starred && a.infinite === b.infinite && a.hasTrack === b.hasTrack
  && a.upNextTitle === b.upNextTitle && a.albumTitle === b.albumTitle;

/** Requests being answered: the native side sends one again when its answer takes long. */
const answering = new Set<number>();

async function answerList({ requestId, node }: ListRequest): Promise<void> {
  if (answering.has(requestId)) return;
  answering.add(requestId);
  const startedAt = performance.now();
  const { refreshCovers, ...sent } = await carPlayList(node)
    .catch(carPlayListFailed)
    .finally(() => answering.delete(requestId));
  frontendDebugLog('car', JSON.stringify({
    step: 'list', node, ms: Math.round(performance.now() - startedAt), failed: !!sent.failed,
    rows: sent.sections.reduce((sum, section) => sum + section.items.length, 0),
  }));
  await emit('carplay:list-result', { requestId, ...sent });
  if (!refreshCovers) return;
  await refreshCovers(images => { void emit('carplay:list-images', { requestId, images }); }).catch(() => {});
}

/**
 * iOS CarPlay: the native scene (`src-tauri/src/ios/carplay.rs`) shows Apple's templates and asks
 * this layer for every list (`carplay:list`), play (`carplay:play`) and now-playing
 * button (`carplay:command`). Covers missing on disk follow the list
 * (`carplay:list-images`); the buttons' state is pushed as it changes
 * (`carplay:state`). Once listening it reports `carplay:ready`, so requests made
 * during a cold start from the car are sent again, along with whether a car is
 * connected (`carplay:connection`, which keeps the EQ out while it is).
 */
export function useCarPlayBridge(): void {
  useEffect(() => {
    let cancelled = false;
    const unlisten: Array<() => void> = [];
    let lastState = carPlayState();

    const setup = async () => {
      const offList = await listen<ListRequest>('carplay:list', ({ payload }) => {
        void answerList(payload);
      });
      if (cancelled) { offList(); return; }
      unlisten.push(offList);

      const offPlay = await listen<PlayRequest>('carplay:play', ({ payload }) => {
        const before = usePlayerStore.getState();
        void carPlayPlay(payload.node).catch(() => {}).then(() => {
          // CarPlay opened its now-playing screen with the tap; nothing started, it goes again.
          const after = usePlayerStore.getState();
          const started = after.currentTrack !== before.currentTrack
            || after.currentRadio !== before.currentRadio
            || (after.isPlaying && !before.isPlaying);
          if (!started && !after.isPlaying) void emit('carplay:play-failed');
        });
      });
      if (cancelled) { offPlay(); return; }
      unlisten.push(offPlay);

      const offCommand = await listen<CommandRequest>('carplay:command', ({ payload }) => {
        carPlayCommand(payload.action);
      });
      if (cancelled) { offCommand(); return; }
      unlisten.push(offCommand);

      // The car has its own EQ: ours stays out while CarPlay is connected.
      const offConnection = await listen<boolean>('carplay:connection', ({ payload }) => {
        useEqStore.getState().setCarActive(payload === true);
      });
      if (cancelled) { offConnection(); return; }
      unlisten.push(offConnection);

      const pushState = () => {
        const next = carPlayState();
        if (sameState(next, lastState)) return;
        lastState = next;
        void emit('carplay:state', next);
      };
      unlisten.push(usePlayerStore.subscribe(pushState));
      unlisten.push(useAuthStore.subscribe(pushState));
      unlisten.push(watchCarSongTabs(nodes => { void emit('carplay:refresh', { nodes }); }));

      await emit('carplay:state', lastState);
      await emit('carplay:ready');
    };
    void setup();

    return () => {
      cancelled = true;
      unlisten.forEach(off => off());
    };
  }, []);
}
