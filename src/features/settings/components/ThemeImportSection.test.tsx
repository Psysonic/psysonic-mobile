import { fireEvent, screen, waitFor } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { renderWithProviders } from '@/test/helpers/renderWithProviders';

const mocks = vi.hoisted(() => ({
  open: vi.fn(),
  importThemeZip: vi.fn(),
  localCopyOfPicked: vi.fn(),
}));
vi.mock('@tauri-apps/plugin-dialog', () => ({ open: mocks.open }));
vi.mock('@/generated/bindings', async importOriginal => {
  const original = await importOriginal<typeof import('@/generated/bindings')>();
  return { ...original, commands: { ...original.commands, importThemeZip: mocks.importThemeZip } };
});
vi.mock('@/lib/util/exportFile', async importOriginal => ({
  ...(await importOriginal<object>()),
  localCopyOfPicked: mocks.localCopyOfPicked,
}));

import { ThemeImportSection } from './ThemeImportSection';

describe('importing a theme from a file', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    mocks.importThemeZip.mockResolvedValue({ status: 'error', error: 'stop here' });
  });

  it('opens the copy of a picked document, not the address the phone hands out', async () => {
    mocks.open.mockResolvedValue('content://downloads/document/7');
    mocks.localCopyOfPicked.mockResolvedValue('/cache/picked-1-theme.zip');
    renderWithProviders(<ThemeImportSection />);
    fireEvent.click(screen.getByRole('button'));
    await waitFor(() => expect(mocks.importThemeZip).toHaveBeenCalledWith('/cache/picked-1-theme.zip'));
  });

  it('says so when the document cannot be read', async () => {
    mocks.open.mockResolvedValue('content://downloads/document/7');
    mocks.localCopyOfPicked.mockRejectedValue(new Error('cannot open'));
    renderWithProviders(<ThemeImportSection />);
    fireEvent.click(screen.getByRole('button'));
    expect(await screen.findByRole('alert')).toBeInTheDocument();
    expect(mocks.importThemeZip).not.toHaveBeenCalled();
  });
});
