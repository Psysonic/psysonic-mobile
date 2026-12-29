import { beforeEach, describe, expect, it, vi } from 'vitest';
import { act } from '@testing-library/react';
import { renderWithProviders } from '@/test/helpers/renderWithProviders';
import { resetAllStores } from '@/test/helpers/storeReset';
import { makeTrack, seedQueue } from '@/test/helpers/factories';
import { registerDefaultCoverInvokeHandlers } from '@/test/mocks/tauri';
import { dispatchTouch } from '@/test/helpers/touch';
import { holdNativeControls } from '../ios/nativeBars';
import MobilePlayer from './MobilePlayer';

vi.mock('../ios/nativeBars', async original => ({
  ...await original<typeof import('../ios/nativeBars')>(),
  holdNativeControls: vi.fn(),
}));

const held = () => vi.mocked(holdNativeControls).mock.lastCall?.[0];

describe('MobilePlayer: native buttons while a finger pulls it down', () => {
  beforeEach(() => {
    resetAllStores();
    registerDefaultCoverInvokeHandlers();
    seedQueue([makeTrack({ title: 'Track One' })]);
  });

  it.each(['touchend', 'touchcancel'] as const)('stay away through every turn of the finger, until %s', end => {
    const { container } = renderWithProviders(<MobilePlayer />, { route: '/now-playing' });
    const player = container.querySelector('.mobile-player') as HTMLElement;
    const to = (y: number) => act(() => { dispatchTouch(player, 'touchmove', { x: 200, y }); });
    act(() => { dispatchTouch(player, 'touchstart', { x: 200, y: 200 }); });
    expect(held()).toBe(false);
    to(260);
    expect(held()).toBe(true);
    to(200);
    to(150);
    expect(player.style.transform).toBe('');
    expect(held()).toBe(true);
    to(280);
    expect(held()).toBe(true);
    to(230);
    act(() => { dispatchTouch(player, end, { x: 200, y: 230 }); });
    expect(player.style.transform).toBe('');
    expect(held()).toBe(false);
  });
});
