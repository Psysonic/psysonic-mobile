import { describe, expect, it } from 'vitest';
import { TV_TEXTS } from './index';

// Settings, Info and the welcome sheet: one line where one is enough, nothing the page
// already shows twice, and no hint that points at the wrong group.
describe('TV settings texts', () => {
  for (const [lang, texts] of Object.entries(TV_TEXTS)) {
    describe(lang, () => {
      it('sends "lyrics off" to the lyrics group', () => {
        expect(texts.lyricsOff.endsWith(`› ${texts.groupLyrics}`), `${lang}.lyricsOff`).toBe(true);
      });

      it('has no notes the tabs and the choice column made redundant', () => {
        for (const key of ['hubInfoRowNote', 'backdropRowNote', 'aboutRow', 'aboutRowNote', 'introCompanion', 'introManage']) {
          expect(texts[key], `${lang}.${key}`).toBeUndefined();
        }
      });

      it('keeps the licence note and the welcome text short', () => {
        expect(texts.aboutLicenseNote.length, `${lang}.aboutLicenseNote`).toBeLessThanOrEqual(24);
        expect(texts.introListen.length, `${lang}.introListen`).toBeLessThanOrEqual(200);
      });
    });
  }

  it('says that signing out stops the music, as it does', () => {
    expect(TV_TEXTS.de.logoutQuestion).toBe('Die Wiedergabe stoppt.');
    expect(TV_TEXTS.en.logoutQuestion).toBe('Playback stops.');
  });
});
