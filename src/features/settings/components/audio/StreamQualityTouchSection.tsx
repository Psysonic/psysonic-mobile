import type { TFunction } from 'i18next';
import { ChevronRight, Signal } from 'lucide-react';
import { useAuthStore } from '@/store/authStore';
import { useMeteredStreamQualityStore } from '@/store/meteredStreamQualityStore';
import SettingsSubSection from '@/features/settings/components/SettingsSubSection';
import { useMobileActionSheetStore } from '@/features/mobileShell';
import { allNormalizedAddresses, isLanUrl } from '@/lib/server/serverAddress';
import { connectBaseUrlForServer, normalizeServerBaseUrl } from '@/lib/server/serverEndpoint';
import { isNavidromeServer } from '@/lib/server/subsonicServerIdentity';
import { serverListDisplayLabel } from '@/lib/server/serverDisplayName';
import {
  STREAM_FORMAT_OPTIONS,
  STREAM_MAX_BITRATE_OPTIONS,
  sanitizeStreamMaxBitRateKbps,
  sanitizeStreamRequestFormat,
  type StreamMaxBitRateKbps,
  type StreamRequestFormat,
} from '@/lib/audio/streamQuality';

/** Choice "as above": mobile data follows the address. */
const SAME = 'same';

/**
 * Touch shell: the active server's per-address streaming cap, under Audio
 * instead of deep inside the server sheet. Writes the same per-address
 * preference the server form edits (`streamQualityByAddress` /
 * `streamFormatByAddress`); the desktop keeps its editor in the server form. The row below
 * the addresses is for metered connections, on every server.
 */
export function StreamQualityTouchSection({ t }: { t: TFunction }) {
  const servers = useAuthStore(s => s.servers);
  const server = useAuthStore(s => s.getActiveServer());
  const identity = useAuthStore(s => (server ? s.subsonicServerIdentityByServer[server.id] : undefined));
  const qualityByAddress = useAuthStore(s => s.streamQualityByAddress);
  const formatByAddress = useAuthStore(s => s.streamFormatByAddress);
  const setQuality = useAuthStore(s => s.setStreamQualityForAddress);
  const setFormat = useAuthStore(s => s.setStreamFormatForAddress);
  const metered = useMeteredStreamQualityStore(s => s.quality);
  const setMetered = useMeteredStreamQualityStore(s => s.setQuality);

  if (!server) return null;
  const addresses = allNormalizedAddresses(server);
  if (addresses.length === 0) return null;
  const navidrome = isNavidromeServer(identity);
  const connected = normalizeServerBaseUrl(connectBaseUrlForServer(server));

  const qualityLabel = (kbps: StreamMaxBitRateKbps) => (kbps === 0
    ? t('settings.streamQualityOriginal')
    : t('settings.streamQualityKbps', { kbps }));
  const formatLabel = (format: StreamRequestFormat) => (format === 'auto'
    ? t('settings.streamFormatAuto')
    : format.toUpperCase());
  const valueLabel = (kbps: StreamMaxBitRateKbps, format: StreamRequestFormat) =>
    (kbps === 0 ? qualityLabel(0) : `${qualityLabel(kbps)} · ${formatLabel(format)}`);
  const addressLabel = (address: string) =>
    valueLabel(qualityByAddress[address] ?? 0, formatByAddress[address] ?? 'auto');

  const askFormat = async (message: string, current: StreamRequestFormat) => {
    const choice = await useMobileActionSheetStore.getState().request({
      title: t('settings.streamFormatLabel'),
      message,
      actions: STREAM_FORMAT_OPTIONS.map(format => ({
        id: format,
        label: formatLabel(format),
        primary: format === current,
      })),
    });
    return choice === null ? null : sanitizeStreamRequestFormat(choice);
  };
  const qualityActions = (current: StreamMaxBitRateKbps | null) => STREAM_MAX_BITRATE_OPTIONS.map(kbps => ({
    id: String(kbps),
    label: qualityLabel(kbps),
    primary: kbps === current,
  }));

  const pick = async (address: string) => {
    const kbpsChoice = await useMobileActionSheetStore.getState().request({
      title: t('settings.streamQualityTitle'),
      message: address,
      actions: qualityActions(qualityByAddress[address] ?? 0),
    });
    if (kbpsChoice === null) return;
    const kbps = sanitizeStreamMaxBitRateKbps(Number(kbpsChoice));
    setQuality(address, kbps);
    // "Original" hides the format choice, so clear it too: Navidrome transcodes to a `format`
    // even without `maxBitRate`, and a format kept from before would still be sent.
    if (kbps === 0) {
      setFormat(address, 'auto');
      return;
    }
    const format = await askFormat(address, formatByAddress[address] ?? 'auto');
    if (format !== null) setFormat(address, format);
  };

  const pickMetered = async () => {
    const message = t('settings.streamQualityTouchMobileData');
    const choice = await useMobileActionSheetStore.getState().request({
      title: t('settings.streamQualityTitle'),
      message,
      actions: [
        { id: SAME, label: t('settings.streamQualityTouchSame'), primary: metered === null },
        ...qualityActions(metered?.maxBitRate ?? null),
      ],
    });
    if (choice === null) return;
    if (choice === SAME) {
      setMetered(null);
      return;
    }
    const maxBitRate = sanitizeStreamMaxBitRateKbps(Number(choice));
    // As for an address: without a cap no format is asked for.
    const before = metered?.format ?? 'auto';
    setMetered({ maxBitRate, format: maxBitRate === 0 ? 'auto' : before });
    if (maxBitRate === 0) return;
    const format = await askFormat(message, before);
    if (format !== null) setMetered({ maxBitRate, format });
  };

  return (
    <SettingsSubSection title={t('settings.streamQualityTitle')} icon={<Signal size={16} />}>
      <div className="touch-cache" data-settings-search={t('settings.streamQualityTitle')}>
        <div className="touch-cache__block">
          <div className="touch-cache__title">{serverListDisplayLabel(server, servers)}</div>
          <div className="mobile-list-group">
            {addresses.map(address => (
              <button
                key={address}
                type="button"
                className="mobile-list-row mobile-list-row--wrap"
                disabled={!navidrome}
                onClick={() => void pick(address)}
              >
                <span className="mobile-list-row__text">
                  <span className="mobile-list-row__label">
                    {isLanUrl(address) ? t('settings.streamQualityTouchHome') : t('settings.streamQualityTouchInternet')}
                  </span>
                  <span className="mobile-list-row__sub">
                    {address === connected ? `${address} · ${t('settings.streamQualityTouchConnected')}` : address}
                  </span>
                </span>
                <span className="mobile-list-row__detail">{navidrome ? addressLabel(address) : qualityLabel(0)}</span>
                {navidrome && <ChevronRight size={16} className="mobile-list-row__chevron" aria-hidden />}
              </button>
            ))}
            <button
              type="button"
              className="mobile-list-row mobile-list-row--wrap"
              disabled={!navidrome}
              onClick={() => void pickMetered()}
            >
              <span className="mobile-list-row__text">
                <span className="mobile-list-row__label">{t('settings.streamQualityTouchMobileData')}</span>
              </span>
              <span className="mobile-list-row__detail">
                {navidrome && metered
                  ? valueLabel(metered.maxBitRate, metered.format)
                  : t('settings.streamQualityTouchSame')}
              </span>
              {navidrome && <ChevronRight size={16} className="mobile-list-row__chevron" aria-hidden />}
            </button>
          </div>
          <p className="touch-cache__footer">
            {navidrome ? t('settings.streamQualityTouchFooter') : t('settings.streamQualityTouchNavidromeOnly')}
          </p>
        </div>
      </div>
    </SettingsSubSection>
  );
}
