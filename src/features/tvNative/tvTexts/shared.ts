import i18n from '@/lib/i18n';

/**
 * Texts the TV takes from the app's own language files, so the same setting has the same name
 * on every device. TV key → key there; counted ones come in every plural form of the language.
 */
const SHARED: Record<string, string> = {
  scrobbleHere: 'musicNetwork.scrobbleHere',
  scrobbleHereNote: 'musicNetwork.hub.desc',
  hubOutdated: 'musicNetwork.hub.outdated',
  hubNoDataDir: 'musicNetwork.hub.noDataDir',
  hubRejected: 'musicNetwork.hub.rejected',
  takeOverTitle: 'musicNetwork.hub.takeOverTitle',
  takeOver: 'musicNetwork.hub.takeOver',
  fromNowOn: 'musicNetwork.hub.fromNowOn',
  excludedTitle: 'musicNetwork.excluded.title',
  excludedServer: 'musicNetwork.excluded.server',
  excludedServerNote: 'musicNetwork.excluded.serverDesc',
  dontScrobble: 'contextMenu.dontScrobble',
  dontScrobbleDone: 'contextMenu.dontScrobbleDone',
  scrobbleAgain: 'contextMenu.scrobbleAgain',
  scrobbleAgainDone: 'contextMenu.scrobbleAgainDone',
};
const SHARED_COUNTED: Record<string, string> = {
  takeOverText: 'musicNetwork.hub.takeOverText',
  owedPlays: 'musicNetwork.owedPlays',
};
const FORMS = ['one', 'two', 'few', 'many', 'other'];

/** As written in the language file, placeholders included: the native side fills them in. */
export function sharedTexts(lang: string): Record<string, string> {
  const texts: Record<string, string> = {};
  const take = (key: string, path: string) => {
    const text: unknown = i18n.getResource(lang, 'translation', path);
    if (typeof text === 'string') texts[key] = text;
  };
  for (const [key, path] of Object.entries(SHARED)) take(key, path);
  for (const [key, path] of Object.entries(SHARED_COUNTED)) {
    for (const form of FORMS) take(`${key}_${form}`, `${path}_${form}`);
  }
  return texts;
}
