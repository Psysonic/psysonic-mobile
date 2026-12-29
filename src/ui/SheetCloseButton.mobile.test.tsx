import { describe, expect, it, vi } from 'vitest';
import { fireEvent, screen } from '@testing-library/react';
import { renderWithProviders } from '@/test/helpers/renderWithProviders';
import SheetCloseButton from './SheetCloseButton';

describe('SheetCloseButton on iOS', () => {
  it('is an icon that VoiceOver still reads as Close', () => {
    const onClick = vi.fn();
    renderWithProviders(<SheetCloseButton onClick={onClick} />);
    const button = screen.getByRole('button', { name: 'Close' });
    expect(button).toHaveTextContent('');
    fireEvent.click(button);
    expect(onClick).toHaveBeenCalledOnce();
  });
});
