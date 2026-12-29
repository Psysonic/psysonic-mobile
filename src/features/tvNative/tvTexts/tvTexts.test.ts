import { describe, expect, it } from 'vitest';
import { SUPPORTED_LANGUAGE_CODES } from '@/lib/i18n';
import { de } from './de';
import { TV_TEXTS, tvDeviceLanguage, tvTexts } from './index';

const PLURAL = /_(zero|one|two|few|many|other)$/;
const base = (key: string) => key.replace(PLURAL, '');
const placeholders = (text: string) => [...text.matchAll(/\{\{(\w+)\}\}/g)].map(m => m[1]).sort();

const plainKeys = Object.keys(de).filter(k => !PLURAL.test(k));
const pluralBases = [...new Set(Object.keys(de).filter(k => PLURAL.test(k)).map(base))];

describe('TV texts', () => {
  it('ship one file for every app language', () => {
    expect(Object.keys(TV_TEXTS).sort()).toEqual([...SUPPORTED_LANGUAGE_CODES].sort());
  });

  for (const [lang, texts] of Object.entries(TV_TEXTS)) {
    describe(lang, () => {
      it('has every text of the German reference and nothing else', () => {
        for (const key of plainKeys) expect(texts[key], `${lang}.${key}`).toBeTruthy();
        for (const b of pluralBases) expect(texts[`${b}_other`], `${lang}.${b}_other`).toBeTruthy();
        const known = new Set([...plainKeys, ...pluralBases]);
        for (const key of Object.keys(texts)) expect(known.has(base(key)), `${lang}.${key}`).toBe(true);
      });

      it('keeps the placeholders', () => {
        for (const [key, text] of Object.entries(texts)) {
          const ref = de[key as keyof typeof de] ?? de[`${base(key)}_other` as keyof typeof de];
          expect(placeholders(text), `${lang}.${key}`).toEqual(placeholders(ref));
        }
      });
    });
  }

  it('takes the scrobbling texts from the app in every language', () => {
    for (const lang of Object.keys(TV_TEXTS)) {
      const { texts } = tvTexts(lang);
      for (const key of ['scrobbleHere', 'takeOverTitle', 'takeOverText_other', 'owedPlays_other', 'dontScrobble', 'excludedTitle']) {
        expect(texts[key], `${lang}.${key}`).toBeTruthy();
      }
    }
    expect(tvTexts('de').texts.scrobbleHere).toBe('Hierhin scrobbeln');
    expect(tvTexts('ru').texts.takeOverText_few).toBeTruthy();
  });

  it('falls back to English for an unknown language', () => {
    expect(tvTexts('xx').lang).toBe('en');
    expect(tvTexts('de').texts.loginTitle).toBe('Mit Server verbinden');
  });

  it('takes the first device language the app ships', () => {
    expect(tvDeviceLanguage(['de-DE', 'en-US'])).toBe('de');
    expect(tvDeviceLanguage(['pt-BR', 'fr-FR'])).toBe('fr');
    expect(tvDeviceLanguage(['nn-NO'])).toBe('nb');
    expect(tvDeviceLanguage(['zh-Hans-CN'])).toBe('zh');
    expect(tvDeviceLanguage(['pt-PT'])).toBe('en');
  });
});
