import { describe, expect, it, vi } from 'vitest';

vi.mock('@/lib/util/platform', () => ({ IS_MOBILE_SHELL: true, IS_ANDROID: false }));

import { localCopyOfPicked } from '@/lib/util/exportFile';

describe('picked files on iOS', () => {
  it('turns the file address the picker hands out into a path', async () => {
    await expect(localCopyOfPicked('file:///private/var/tmp/My%20Theme%20%C3%BC.zip'))
      .resolves.toBe('/private/var/tmp/My Theme ü.zip');
  });

  it('leaves a path alone, also one with a percent sign', async () => {
    await expect(localCopyOfPicked('/private/var/tmp/100%25.zip')).resolves.toBe('/private/var/tmp/100%25.zip');
  });
});
