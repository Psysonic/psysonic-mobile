/** ⚠️ iOS territory. Follows the network changes `src-tauri/src/ios/network.rs` reports. */
import { listen } from '@tauri-apps/api/event';
import { recheckServersSoon } from '@/features/mobileShell/utils/serverRecheck';

/** Returns the cleanup. */
export function watchIosNetworkChanges(): () => void {
  let off: (() => void) | undefined;
  let stopped = false;
  void listen('ios-network:changed', recheckServersSoon).then(stop => {
    if (stopped) stop();
    else off = stop;
  }).catch(() => {});
  return () => {
    stopped = true;
    off?.();
  };
}
