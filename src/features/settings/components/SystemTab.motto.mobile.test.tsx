import { screen } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { PSYSONIC_SLOGAN } from '@/config/brand';
import { renderWithProviders } from '@/test/helpers/renderWithProviders';
import { resetAuthStore } from '@/test/helpers/storeReset';
import { SystemTab } from './SystemTab';

vi.mock('@/lib/api/platformShell', () => ({
  linuxWaylandTextRenderSettingsAvailable: vi.fn(async () => false),
}));

vi.mock('@/lib/themes/themeRegistry', () => ({
  revalidateRegistry: vi.fn(async () => undefined),
}));

vi.mock('@tauri-apps/plugin-dialog', () => ({
  save: vi.fn(async () => null),
}));

describe('SystemTab About (touch shell)', () => {
  beforeEach(resetAuthStore);

  it('shows the motto above the version, in English in every language', () => {
    renderWithProviders(<SystemTab />);

    const motto = screen.getByText('Unleash Your Music');
    expect(PSYSONIC_SLOGAN).toBe('Unleash Your Music');
    expect(motto).toHaveClass('mobile-about-motto');
    const version = screen.getByText('Version');
    expect(motto.compareDocumentPosition(version) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
  });
});
