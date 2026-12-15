import { getMusicNetworkRuntime } from '@/music-network';

/**
 * Last.fm on the TV: it signs in through a page of its own in a browser. The TV shows that
 * page's address as a QR code, the phone opens it, and the sign-in flow asks Last.fm until the
 * access is granted. The session key stays on this side; the native screens only ever see the
 * address, the user name and the outcome.
 */

/** Finding the phone and the Last.fm password takes longer than a browser on the same screen. */
export const TV_LASTFM_WAIT_MS = 30 * 60_000;

/** The sign-in page being waited for. It outlives the settings page: the phone may confirm later. */
let waitingUrl = '';
let starting: Promise<void> | null = null;
let failed = false;

const accounts = () => getMusicNetworkRuntime().listAccounts().filter(a => a.presetId === 'lastfm');

/** What the settings show. `url` is empty until Last.fm handed out a sign-in. */
export function tvLastfmState() {
  const account = accounts()[0];
  return {
    connected: !!account,
    user: account?.username ?? '',
    reconnect: !!account?.sessionError,
    url: account ? '' : waitingUrl,
    failed: !account && failed,
  };
}

function askForSignIn(): Promise<void> {
  failed = false;
  return new Promise(resolve => {
    void getMusicNetworkRuntime().connect('lastfm', {
      authTimeoutMs: TV_LASTFM_WAIT_MS,
      openExternal: async url => {
        waitingUrl = url;
        resolve();
      },
    }).catch(() => {
      // Without an address Last.fm did not answer. With one the wait ran out: the screen asks anew.
      if (!waitingUrl) failed = true;
    }).finally(() => {
      waitingUrl = '';
      resolve();
    });
  });
}

/** Asks Last.fm for a sign-in; one that is already waiting is shown again. */
export async function tvLastfmStart() {
  if (!accounts().length && !waitingUrl) {
    starting ??= askForSignIn().finally(() => { starting = null; });
    await starting;
  }
  return tvLastfmState();
}

/** Songs no longer go to Last.fm; a new code connects it again. */
export function tvLastfmDisconnect() {
  for (const account of accounts()) getMusicNetworkRuntime().disconnect(account.id);
  return tvLastfmState();
}
