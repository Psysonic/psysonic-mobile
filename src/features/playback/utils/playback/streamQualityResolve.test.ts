import { beforeEach, describe, expect, it } from 'vitest';
import { effectiveStreamCapKbps, effectiveStreamFormat } from '@/features/playback/utils/playback/streamQualityResolve';
import { useMeteredNetworkStore } from '@/lib/network/meteredNetwork';
import { useAuthStore } from '@/store/authStore';
import { useMeteredStreamQualityStore } from '@/store/meteredStreamQualityStore';
import { resetAuthStore } from '@/test/helpers/storeReset';

const ADDRESS = 'https://music.example.com';
const quality = () => [effectiveStreamCapKbps('srv'), effectiveStreamFormat('srv')];

beforeEach(() => {
  resetAuthStore();
  useMeteredNetworkStore.setState({ metered: false });
  useMeteredStreamQualityStore.setState({ quality: null });
  useAuthStore.setState({
    servers: [{ id: 'srv', name: 'Server', url: ADDRESS, username: 'user', password: 'x' }],
    activeServerId: 'srv',
    subsonicServerIdentityByServer: { srv: { type: 'navidrome', serverVersion: '0.58.0', openSubsonic: true } },
    streamQualityByAddress: { [ADDRESS]: 256 },
    streamFormatByAddress: { [ADDRESS]: 'mp3' },
  });
});

describe('streaming quality on mobile data', () => {
  it('follows the address until a quality for mobile data is chosen', () => {
    useMeteredNetworkStore.setState({ metered: true });
    expect(quality()).toEqual([256, 'mp3']);
  });

  it('goes before the address on a metered connection only', () => {
    useMeteredStreamQualityStore.getState().setQuality({ maxBitRate: 96, format: 'opus' });
    expect(quality()).toEqual([256, 'mp3']);
    useMeteredNetworkStore.setState({ metered: true });
    expect(quality()).toEqual([96, 'opus']);
    useMeteredNetworkStore.setState({ metered: false });
    expect(quality()).toEqual([256, 'mp3']);
  });

  it('can stream the original although the address is capped', () => {
    useMeteredNetworkStore.setState({ metered: true });
    useMeteredStreamQualityStore.getState().setQuality({ maxBitRate: 0, format: 'auto' });
    expect(quality()).toEqual([0, 'auto']);
  });

  it('asks nothing of a server that is not Navidrome', () => {
    useAuthStore.setState({ subsonicServerIdentityByServer: {} });
    useMeteredNetworkStore.setState({ metered: true });
    useMeteredStreamQualityStore.getState().setQuality({ maxBitRate: 96, format: 'opus' });
    expect(quality()).toEqual([0, 'auto']);
  });
});
