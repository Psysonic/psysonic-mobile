import { useHubStatsStore } from '@/features/hub';
import { isNameExcluded, useScrobbleExclusionStore } from '@/store/scrobbleExclusionStore';

type Args = Record<string, unknown>;

/** Settings › Hub › "Scrobble here": what the phone's card shows (`HubStatsCard`). */
export function tvHubScrobbleState() {
  const { enabled, problem, waiting, progress, question } = useHubStatsStore.getState();
  return {
    on: enabled,
    problem: problem ?? '',
    waiting,
    rejected: progress?.rejected ?? 0,
    /** Earlier listens the user is asked about, 0 while there is no question. */
    question: question?.count ?? 0,
  };
}

export function tvHubScrobble(args: Args) {
  useHubStatsStore.getState().setEnabled(args.on === true);
  return tvHubScrobbleState();
}

/** Whether the listens from before go to the hub too. */
export function tvHubScrobbleAnswer(args: Args) {
  useHubStatsStore.getState().answer(args.takeOver === true);
  return tvHubScrobbleState();
}

/** The artists whose plays go to no scrobble service and not to the hub. */
export function tvExcludedArtists() {
  const { artists, alsoOnServer } = useScrobbleExclusionStore.getState();
  return { artists: [...artists].sort((a, b) => a.localeCompare(b)), alsoOnServer };
}

export const tvIsExcluded = (args: Args): boolean =>
  isNameExcluded(useScrobbleExclusionStore.getState().artists, String(args.name ?? ''));

export function tvSetExcluded(args: Args) {
  useScrobbleExclusionStore.getState().setExcluded(String(args.name ?? ''), args.excluded === true);
  return tvExcludedArtists();
}

/** Whether the music server does not count them either. */
export function tvSetExcludedOnServer(args: Args) {
  useScrobbleExclusionStore.getState().setAlsoOnServer(args.on === true);
  return tvExcludedArtists();
}
