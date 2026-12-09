import { useEffect, useState } from 'react';
export type GoogleCastStatus =
  | 'disconnected'
  | 'connecting'
  | 'connected'
  | 'error';

export interface GoogleCastState {
  status: GoogleCastStatus;
  deviceName?: string;
  deviceModel?: string;
  routeId?: string;
  routes?: { id: string; name: string; deviceId?: string }[];
  playing?: boolean;
  position?: number;
  volume?: number;
  contentId?: string;
  title?: string;
  duration?: number;
  canSeek?: boolean;
  finished?: boolean;
  message?: string;
}

declare global {
  interface Window {
    PsysonicGoogleCast?: {
      select(id: string): void;
      load(url: string, title: string, position: number, artist: string, album: string, artworkUrl: string, duration: number, contentType: string): void;
      control(action: string, value: number): void;
      refresh(): void;
      scan(enabled: boolean): void;
      discover?(enabled: boolean): void;
      getState(): string;
      endSession(): void;
    };
  }
}

const EVENT_NAME = 'psysonic:google-cast';

function isAndroidCastAvailable(): boolean {
  return typeof window !== 'undefined'
    && typeof window.PsysonicGoogleCast !== 'undefined';
}

function readState(): GoogleCastState {
  if (!isAndroidCastAvailable()) {
    return { status: 'disconnected' };
  }

  try {
    return JSON.parse(
      window.PsysonicGoogleCast!.getState(),
    ) as GoogleCastState;
  } catch {
    return { status: 'disconnected' };
  }
}

export const googleCast = {
  isAvailable: isAndroidCastAvailable,

  getState: readState,

  endSession(): boolean {
    if (!isAndroidCastAvailable()) return false;

    window.PsysonicGoogleCast!.endSession();
    return true;
  },

  subscribe(
    listener: (state: GoogleCastState) => void,
  ): () => void {
    // The bridge republishes on every poll; only pass on real changes, so screens that
    // show the Cast state do not re-render while nothing is casting.
    let last = '';
    const deliver = (state: GoogleCastState) => {
      const serialized = JSON.stringify(state);
      if (serialized === last) return;
      last = serialized;
      listener(state);
    };
    const handler = (event: Event) => {
      deliver((event as CustomEvent<GoogleCastState>).detail);
    };

    window.addEventListener(EVENT_NAME, handler);

    // Immediately provide the current state.
    deliver(readState());

    return () => {
      window.removeEventListener(EVENT_NAME, handler);
    };
  },
};

export function useCastState() {
  const [state, setState] = useState(readState);
  useEffect(() => googleCast.subscribe(setState), []);
  return state;
}

export function castCommand(action: string, value = 0) {
  if (['next', 'prev', 'shuffle', 'repeat'].includes(action)) {
    window.dispatchEvent(new CustomEvent('psysonic:cast-command', { detail: { action, value } }));
  } else {
    window.PsysonicGoogleCast?.control(action, value);
  }
}
