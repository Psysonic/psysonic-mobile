import { CONTRIBUTORS, MAINTAINERS } from '@/config/settingsCredits';

/**
 * Who develops Psysonic, for the TV's Settings › Info: the maintainers by their GitHub names
 * and how many others contributed code (the same list the desktop's System tab shows).
 */
export function tvCredits(): { maintainers: string[]; contributors: number } {
  const maintainers: string[] = MAINTAINERS.map(m => m.github);
  const known = new Set(maintainers.map(name => name.toLowerCase()));
  const contributors = CONTRIBUTORS.filter(c => !known.has(c.github.toLowerCase())).length;
  return { maintainers, contributors };
}
