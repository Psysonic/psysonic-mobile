import { beforeEach, describe, expect, it, vi } from 'vitest';
import { fireEvent, screen } from '@testing-library/react';
import { renderWithProviders } from '@/test/helpers/renderWithProviders';
import { resetAllStores } from '@/test/helpers/storeReset';
import type { InternetRadioStation } from '@/lib/api/subsonicTypes';
import { RadioStationRow } from '@/features/favorites/components/RadioFavorites';

const station: InternetRadioStation = {
  id: 'st-1', name: 'Station', streamUrl: 'https://radio.test/live', serverId: 'srv-1',
};

function renderRow(onAir: boolean) {
  const onPlay = vi.fn();
  const onUnfavorite = vi.fn();
  renderWithProviders(
    <RadioStationRow
      title="Radio Stations"
      stations={[station]}
      currentRadio={onAir ? station : null}
      isPlaying={onAir}
      onPlay={onPlay}
      onUnfavorite={onUnfavorite}
    />,
  );
  return { onPlay, onUnfavorite };
}

describe('RadioStationRow (touch shell)', () => {
  beforeEach(() => resetAllStores());

  // The hover overlay is hidden by the touch styles, so the tile needs its own target.
  it.each([
    { onAir: false, label: 'Play station: Station' },
    { onAir: true, label: 'Stop station: Station' },
  ])('the tile itself is the button "$label"', ({ onAir, label }) => {
    const { onPlay, onUnfavorite } = renderRow(onAir);
    const tile = screen.getByRole('button', { name: label });
    expect(tile.closest('.album-card-play-overlay')).toBeNull();
    fireEvent.click(tile);
    expect(onPlay).toHaveBeenCalledExactlyOnceWith(station);
    expect(onUnfavorite).not.toHaveBeenCalled();
  });

  it('the heart removes the favorite and starts nothing', () => {
    const { onPlay, onUnfavorite } = renderRow(false);
    fireEvent.click(screen.getByRole('button', { name: 'Remove from favorites' }));
    expect(onUnfavorite).toHaveBeenCalledExactlyOnceWith(station);
    expect(onPlay).not.toHaveBeenCalled();
  });
});
