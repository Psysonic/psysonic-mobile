import { open } from '@tauri-apps/plugin-shell';
import { fireEvent, render, waitFor } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { invokeMock, onInvoke } from '@/test/mocks/tauri';
import { sanitizedHtmlLinkProps } from '@/lib/dom/sanitizedHtmlLinks';

beforeEach(() => vi.mocked(open).mockClear());

describe('sanitizedHtmlLinkProps (touch shell)', () => {
  it('opens a bio link through the native path: the plugin JS open cannot start its helper on iOS', async () => {
    onInvoke('open_external_url', () => null);
    const view = render(
      <div
        dangerouslySetInnerHTML={{ __html: 'Read <a href="https://www.example.org/music/Band">more</a>' }}
        {...sanitizedHtmlLinkProps}
      />,
    );

    const notCancelled = fireEvent.click(view.getByText('more'));

    expect(notCancelled).toBe(false);
    await waitFor(() =>
      expect(invokeMock).toHaveBeenCalledWith('open_external_url', { url: 'https://www.example.org/music/Band' }),
    );
    expect(open).not.toHaveBeenCalled();
  });
});
