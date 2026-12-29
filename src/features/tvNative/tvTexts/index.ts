import i18n, { normalizeLanguageCode, SUPPORTED_LANGUAGE_CODES } from '@/lib/i18n';
import { bg } from './bg';
import { de } from './de';
import { el } from './el';
import { en } from './en';
import { es } from './es';
import { fr } from './fr';
import { hu } from './hu';
import { it } from './it';
import { ja } from './ja';
import { nb } from './nb';
import { nl } from './nl';
import { pl } from './pl';
import { ro } from './ro';
import { ru } from './ru';
import { sharedTexts } from './shared';
import { uk } from './uk';
import { zh } from './zh';

/** The TV screens' texts per app language; keys and placeholders follow `de.ts`. */
export const TV_TEXTS: Record<string, Record<string, string>> = {
  bg, de, el, en, es, fr, hu, it, ja, nb, nl, pl, ro, ru, uk, zh,
};

/** What the native screens get: the language and its texts, English where one is missing. */
export function tvTexts(lang: string): { lang: string; texts: Record<string, string> } {
  const code = TV_TEXTS[lang] ? lang : 'en';
  return { lang: code, texts: { ...sharedTexts('en'), ...sharedTexts(code), ...TV_TEXTS.en, ...TV_TEXTS[code] } };
}

/** The TV's own language choice; until one exists, the device language decides. */
const TV_LANGUAGE_KEY = 'psysonic_tv_language';

/** First of the device's languages the app ships (`nn`/`no` count as Norwegian), or English. */
export function tvDeviceLanguage(languages: readonly string[]): string {
  for (const tag of languages) {
    const base = tag.toLowerCase().split(/[-_]/)[0];
    const code = base === 'no' || base === 'nn' ? 'nb' : base;
    if (SUPPORTED_LANGUAGE_CODES.includes(code)) return code;
  }
  return 'en';
}

function savedTvLanguage(): string | null {
  try {
    return normalizeLanguageCode(localStorage.getItem(TV_LANGUAGE_KEY));
  } catch {
    return null;
  }
}

/** Puts the app in the TV's language: a saved TV choice, else the device language. */
export function applyTvLanguage(): void {
  const lang = savedTvLanguage() ?? tvDeviceLanguage(navigator.languages?.length ? navigator.languages : [navigator.language]);
  if (i18n.language !== lang) void i18n.changeLanguage(lang);
}

/** The language choice as the TV settings show it: "" is the system language. */
export function tvLanguageState(): { current: string; languages: { code: string; name: string }[] } {
  const languages = Object.keys(TV_TEXTS)
    .map(code => ({ code, name: i18n.t(`settings.language${code.charAt(0).toUpperCase()}${code.slice(1)}`) }))
    .sort((a, b) => a.name.localeCompare(b.name));
  return { current: savedTvLanguage() ?? '', languages };
}

/** [code]: one of the TV's languages, or "" for the system language. */
export function setTvLanguage(args: { code?: unknown }): ReturnType<typeof tvLanguageState> {
  const code = typeof args.code === 'string' ? args.code : '';
  try {
    if (code && TV_TEXTS[code]) localStorage.setItem(TV_LANGUAGE_KEY, code);
    else localStorage.removeItem(TV_LANGUAGE_KEY);
  } catch {
    // Storage blocked: the choice holds until the app restarts.
  }
  if (code && TV_TEXTS[code]) {
    if (i18n.language !== code) void i18n.changeLanguage(code);
  } else {
    applyTvLanguage();
  }
  return tvLanguageState();
}
