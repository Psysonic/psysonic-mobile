import { beforeEach, describe, expect, it } from 'vitest';
import { useHubStatsStore } from '@/features/hub';
import { useScrobbleExclusionStore } from '@/store/scrobbleExclusionStore';
import { tvExcludedArtists, tvHubScrobble, tvHubScrobbleAnswer, tvHubScrobbleState, tvIsExcluded, tvSetExcluded, tvSetExcludedOnServer } from './tvScrobble';

const progress = { address: 'http://hub.test/', epoch: 'e', doneId: 0, doneStartedAt: 0, leftOut: [], rejected: 0 };

describe('scrobbling to the hub from the TV', () => {
  beforeEach(() => {
    useHubStatsStore.setState({
      enabled: false, active: false, question: null, progress: null, waiting: 0, problem: null, heldBack: [], heldBackUntilId: 0,
    });
    useScrobbleExclusionStore.setState({ artists: [], alsoOnServer: false });
  });

  it('is off until it is switched on', () => {
    expect(tvHubScrobbleState()).toEqual({ on: false, problem: '', waiting: 0, rejected: 0, question: 0 });
    tvHubScrobble({ on: true });
    expect(useHubStatsStore.getState().enabled).toBe(true);
    expect(tvHubScrobbleState().on).toBe(true);
    tvHubScrobble({ on: false });
    expect(tvHubScrobbleState().on).toBe(false);
  });

  it('shows what the hub said and what waits', () => {
    useHubStatsStore.setState({
      enabled: true, problem: 'outdated', waiting: 4, progress: { ...progress, rejected: 2 },
      question: { count: 12, untilId: 12, untilStartedAt: 99 },
    });
    expect(tvHubScrobbleState()).toEqual({ on: true, problem: 'outdated', waiting: 4, rejected: 2, question: 12 });
  });

  it('hands the answer about earlier listens on', () => {
    const question = { count: 12, untilId: 12, untilStartedAt: 99 };
    useHubStatsStore.setState({ enabled: true, progress, question });
    expect(tvHubScrobbleAnswer({ takeOver: false }).question).toBe(0);
    expect(useHubStatsStore.getState().progress).toMatchObject({ doneId: 12, leftOut: [[0, 99]] });

    useHubStatsStore.setState({ progress, question, active: false });
    tvHubScrobbleAnswer({ takeOver: true });
    expect(useHubStatsStore.getState()).toMatchObject({ active: true, progress: { doneId: 0, leftOut: [] } });
  });

  it('excludes an artist and takes them back', () => {
    tvSetExcluded({ name: 'Zweite Band', excluded: true });
    expect(tvSetExcluded({ name: 'Band', excluded: true })).toEqual({ artists: ['Band', 'Zweite Band'], alsoOnServer: false });
    expect(tvIsExcluded({ name: 'BAND' })).toBe(true);
    expect(tvSetExcluded({ name: 'Band', excluded: false }).artists).toEqual(['Zweite Band']);
    expect(tvIsExcluded({ name: 'Band' })).toBe(false);
  });

  it('leaves the music server to its own switch', () => {
    expect(tvSetExcludedOnServer({ on: true }).alsoOnServer).toBe(true);
    expect(tvExcludedArtists().alsoOnServer).toBe(true);
  });
});
