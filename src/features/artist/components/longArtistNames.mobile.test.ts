import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';

/** jsdom has no layout: this keeps the rule the fixed row height of the virtual list relies on. */
describe('very long artist names', () => {
  const css = readFileSync('src/styles/mobile/mobile-shell.css', 'utf8');
  it('take one line in the artist rows', () => {
    const rule = /\.artist-row :is\(\.artist-name, \.artist-meta\) \{([^}]*)\}/.exec(css)?.[1] ?? '';
    expect(rule).toContain('white-space: nowrap');
    expect(rule).toContain('text-overflow: ellipsis');
  });
  it('take several on the artist page', () => {
    expect(/\.mobile-artist__name--long \{([^}]*)\}/.exec(css)?.[1]).toContain('white-space: normal');
  });
});
