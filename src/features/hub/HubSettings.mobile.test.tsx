import { open } from '@tauri-apps/plugin-shell';
import userEvent from '@testing-library/user-event';
import { waitFor } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { invokeMock, onInvoke } from '@/test/mocks/tauri';
import { renderWithProviders } from '@/test/helpers/renderWithProviders';
import { resetAllStores } from '@/test/helpers/storeReset';
import { HUB_INSTALL_GUIDE_URL, HubSettings } from './HubSettings';

describe('HubSettings (touch shell)', () => {
  beforeEach(() => {
    resetAllStores();
    vi.mocked(open).mockClear();
  });

  it('opens the installation guide through the native path: the plugin JS open cannot start its helper on iOS', async () => {
    onInvoke('open_external_url', () => null);
    const user = userEvent.setup();
    const view = renderWithProviders(<HubSettings />);

    await user.click(view.getByRole('button', { name: /Installation guide/ }));

    await waitFor(() =>
      expect(invokeMock).toHaveBeenCalledWith('open_external_url', { url: HUB_INSTALL_GUIDE_URL }),
    );
    expect(open).not.toHaveBeenCalled();
  });
});
