import { useEffect } from 'react';
import { useCarPlayBridge } from '@/features/mobileShell/ios/useCarPlayBridge';
import { useIosAudioInterruptions } from '@/features/mobileShell/ios/useIosAudioInterruptions';
import { useSiriBridge } from '@/features/mobileShell/ios/useSiriBridge';
import { useIosWidgets } from '@/features/mobileShell/ios/useIosWidgets';
import { syncLandscape } from '@/features/mobileShell/ios/iosOrientation';
import { watchMeteredNetwork } from '@/lib/network/meteredNetwork';
import { startLocalPlaybackPathRebase } from '@/features/mobileShell/ios/rebaseLocalPlaybackPaths';
import { pinFullAppVolume } from '@/features/mobileShell/utils/fullAppVolume';
import { watchInfiniteQueue } from '@/features/mobileShell/utils/infiniteQueueWatch';
import { sendOwedPlaysOnReturn } from '@/features/mobileShell/utils/owedPlaysOnReturn';
import { recheckServersOnReturn } from '@/features/mobileShell/utils/serverRecheck';
import { keepLibraryOnServerAddress } from '@/features/mobileShell/utils/libraryFollowsAddress';
import { watchIosNetworkChanges } from '@/features/mobileShell/ios/iosNetworkChange';
import { keepScreenOnForLibraryDownloads } from '@/features/mobileShell/ios/libraryDownloadScreenOn';
import { resumeWhenCarReconnects } from '@/features/mobileShell/utils/carResume';
import { keepEqPerIosOutput } from '@/features/mobileShell/ios/iosEqOutput';
import { startNativeBars } from '@/features/mobileShell/ios/nativeBars';

/**
 * Touch shell plumbing to the native iOS side: calls / lost headphones pause the
 * player, the window starts upright (only the player may rotate), and downloads
 * learn whether the connection is mobile data. CarPlay asks here for its lists.
 * After an app update the stored hot-cache and download paths are moved onto the new
 * app container before anything checks them. The app's own volume stays at full: the
 * iPhone's buttons set the loudness. The infinite queue tops up whenever a song starts.
 * While a whole library downloads, the screen stays on (the download needs the app open).
 * With the setting on, music the car stopped carries on when CarPlay connects again, and the
 * EQ is kept per output when that is switched on. The home screen widgets learn what plays.
 * Plays the server missed are sent when the app comes back to the front. Then, and on another
 * network, the servers are asked right away; the library sync follows a changed address. From
 * iOS 26 on the tab bar and the mini player are drawn natively, in the system's Liquid Glass.
 */
export default function MobileIosBridge() {
  useIosAudioInterruptions();
  useCarPlayBridge();
  useSiriBridge();
  useIosWidgets();
  useEffect(() => { syncLandscape(); }, []);
  useEffect(() => { startLocalPlaybackPathRebase(); }, []);
  useEffect(() => { pinFullAppVolume(); }, []);
  useEffect(() => watchInfiniteQueue(), []);
  useEffect(() => sendOwedPlaysOnReturn(), []);
  useEffect(() => recheckServersOnReturn(), []);
  useEffect(() => keepLibraryOnServerAddress(), []);
  useEffect(() => watchIosNetworkChanges(), []);
  useEffect(() => keepScreenOnForLibraryDownloads(), []);
  useEffect(() => resumeWhenCarReconnects(), []);
  useEffect(() => keepEqPerIosOutput(), []);
  useEffect(() => startNativeBars(), []);
  useEffect(() => {
    let off: (() => void) | undefined;
    let unmounted = false;
    void watchMeteredNetwork().then(stop => {
      if (unmounted) stop();
      else off = stop;
    }).catch(() => {});
    return () => {
      unmounted = true;
      off?.();
    };
  }, []);
  return null;
}
