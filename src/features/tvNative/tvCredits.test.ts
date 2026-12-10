import { describe, expect, it } from 'vitest';
import { CONTRIBUTORS, MAINTAINERS } from '@/config/settingsCredits';
import { tvCredits } from './tvCredits';

describe('tvCredits', () => {
  it('names the maintainers in their order', () => {
    expect(tvCredits().maintainers).toEqual(MAINTAINERS.map(m => m.github));
  });

  it('counts the contributors without the maintainers', () => {
    const maintainers = new Set(MAINTAINERS.map(m => m.github.toLowerCase()));
    const others = CONTRIBUTORS.filter(c => !maintainers.has(c.github.toLowerCase())).length;
    expect(tvCredits().contributors).toBe(others);
    // The maintainers are in the contributor list as well; they are not counted twice.
    expect(tvCredits().contributors).toBeLessThan(CONTRIBUTORS.length);
  });
});
