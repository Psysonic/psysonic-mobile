import { create } from 'zustand';
import { persist } from 'zustand/middleware';
import {
  sanitizeStreamMaxBitRateKbps,
  sanitizeStreamRequestFormat,
  type StreamMaxBitRateKbps,
  type StreamRequestFormat,
} from '@/lib/audio/streamQuality';

export interface MeteredStreamQuality {
  /** 0 = no bitrate cap. */
  maxBitRate: StreamMaxBitRateKbps;
  format: StreamRequestFormat;
}

interface MeteredStreamQualityStore {
  /**
   * Touch shell, Settings → Audio → Streaming quality: what to stream in while the connection
   * is metered (`@/lib/network/meteredNetwork`), whatever the address in use says. Null
   * follows the address.
   */
  quality: MeteredStreamQuality | null;
  setQuality: (quality: MeteredStreamQuality | null) => void;
}

function sanitize(value: unknown): MeteredStreamQuality | null {
  if (typeof value !== 'object' || value === null) return null;
  const { maxBitRate, format } = value as Partial<Record<keyof MeteredStreamQuality, unknown>>;
  return { maxBitRate: sanitizeStreamMaxBitRateKbps(maxBitRate), format: sanitizeStreamRequestFormat(format) };
}

export const useMeteredStreamQualityStore = create<MeteredStreamQualityStore>()(
  persist(
    set => ({
      quality: null,
      setQuality: quality => set({ quality: sanitize(quality) }),
    }),
    {
      name: 'psysonic_metered_stream_quality',
      version: 1,
      partialize: ({ quality }) => ({ quality }),
      merge: (persistedState, currentState) => ({
        ...currentState,
        quality: sanitize((persistedState as { quality?: unknown } | undefined)?.quality),
      }),
    },
  ),
);
