/**
 * Keeps the car's lists answered. A car waits about ten seconds for a list and then shows an
 * empty screen (Android Auto) or its loading text for good (CarPlay). Every request therefore
 * gets an answer before that: the list, else the last one shown under that node, else a text.
 * A list that arrives after its answer is kept and reported, so the car asks for it again.
 */
import type { CarPlayList } from './carListTypes';

/** Below Android Auto's ten seconds, with room for the covers and the way to the car. */
export const LIST_ANSWER_LIMIT_MS = 7000;
/** Lists that become ready close together are reported in one go. */
const CHANGED_DELAY_MS = 1000;
/** Lists kept in case a reload fails, oldest out first. */
const KEPT_LISTS = 60;

interface KeptList {
  list: CarPlayList;
  /** Arrived after the car had its answer: the next request takes it as it is. */
  late: boolean;
}
const kept = new Map<string, KeptList>();
/** Lists the car did not get in full, to be offered again when the server is back. */
const failedNodes = new Set<string>();

const listeners = new Set<(nodes: string[]) => void>();
const changedNodes = new Set<string>();
let changedTimer: ReturnType<typeof setTimeout> | undefined;

/** Calls `listener` with the nodes of lists the car should ask for again. */
export function onCarListsChanged(listener: (nodes: string[]) => void): () => void {
  listeners.add(listener);
  return () => { listeners.delete(listener); };
}

export function reportCarListChanged(node: string): void {
  changedNodes.add(node);
  changedTimer ??= setTimeout(() => {
    changedTimer = undefined;
    const nodes = [...changedNodes];
    changedNodes.clear();
    listeners.forEach(listener => listener(nodes));
  }, CHANGED_DELAY_MS);
}

/** Marks a list as incomplete for want of the server (`reportFailedCarLists`). */
export function noteCarListFailed(node: string): void {
  failedNodes.add(node);
}

/** The server is back: the car asks again for the lists it did not get. */
export function reportFailedCarLists(): void {
  failedNodes.forEach(reportCarListChanged);
  failedNodes.clear();
}

function keepList(key: string, list: CarPlayList, late: boolean): void {
  kept.delete(key);
  if (list.sections.length === 0) return;
  kept.set(key, { list, late });
  if (kept.size > KEPT_LISTS) kept.delete(kept.keys().next().value!);
}

/** Resolves with `null` once `ms` are over and `promise` is still pending. */
export function withinTime<T>(promise: Promise<T>, ms: number): Promise<T | null> {
  return new Promise((resolve, reject) => {
    const timer = setTimeout(() => resolve(null), ms);
    promise.then(resolve, reject).finally(() => clearTimeout(timer));
  });
}

interface CarListRequest {
  node: string;
  /** The server and libraries shown; a kept list only stands in for the same ones. */
  scope: string;
  /** False for lists about the moment (queue, playing album): an old one would be wrong. */
  keep: boolean;
  load: () => Promise<CarPlayList>;
  /** The answer when there is no list to show. */
  failed: () => CarPlayList;
}

export async function answerCarList({ node, scope, keep, load, failed }: CarListRequest): Promise<CarPlayList> {
  const key = `${scope} ${node}`;
  const before = keep ? kept.get(key) : undefined;
  if (before?.late) {
    before.late = false;
    return before.list;
  }
  failedNodes.delete(node);
  const loading = load();
  const list = await withinTime(loading, LIST_ANSWER_LIMIT_MS).catch(() => undefined);
  if (list) {
    if (keep) keepList(key, list, false);
    return list;
  }
  if (list === null && keep) {
    void loading.then(late => {
      keepList(key, late, true);
      if (late.sections.length > 0) reportCarListChanged(node);
    }, () => {});
  }
  noteCarListFailed(node);
  return before?.list ?? failed();
}

export function _resetCarListAnswersForTest(): void {
  kept.clear();
  failedNodes.clear();
  changedNodes.clear();
  clearTimeout(changedTimer);
  changedTimer = undefined;
}
