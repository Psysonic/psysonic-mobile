import { useEffect } from 'react';
import { installAndroidAuto } from '@/features/mobileShell/android/androidAuto';
import { installAndroidAutoAccess } from '@/features/mobileShell/android/androidAutoAccess';
import { installAndroidAutoSnapshot } from '@/features/mobileShell/android/androidAutoSnapshot';
import { installAndroidBack } from '@/features/mobileShell/android/androidBack';
import { installAndroidMediaCommands } from '@/features/mobileShell/android/androidMedia';
import { installAndroidSystemBars } from '@/features/mobileShell/android/androidSystemBars';
import { watchAndroidMeteredNetwork } from '@/features/mobileShell/android/androidNetwork';
import { pinFullAppVolume } from '@/features/mobileShell/utils/fullAppVolume';
import { watchInfiniteQueue } from '@/features/mobileShell/utils/infiniteQueueWatch';
import { sendOwedPlaysOnReturn } from '@/features/mobileShell/utils/owedPlaysOnReturn';
import { recheckServersOnReturn } from '@/features/mobileShell/utils/serverRecheck';
import { keepLibraryOnServerAddress } from '@/features/mobileShell/utils/libraryFollowsAddress';
import { installAndroidAlarm, retireAndroidAlarms } from '@/features/mobileShell/alarm/androidAlarm';
import { ANDROID_ALARM_AVAILABLE } from '@/features/mobileShell/alarm/alarmAvailability';
import { keepAwakeForLibraryDownloads } from '@/features/mobileShell/android/libraryDownloadKeepAwake';
import AlarmRingingScreen from '@/features/mobileShell/alarm/AlarmRingingScreen';
import { watchKeepScreenOnSetting } from '@/features/mobileShell/store/mobileScreenStore';
import { androidSetKeepScreenOn } from '@/lib/api/androidMediaHost';
import { keepEqOutOfAndroidAuto } from '@/features/mobileShell/android/androidCarEq';
import { resumeWhenCarReconnects } from '@/features/mobileShell/utils/carResume';
import { keepEqPerAndroidOutput } from '@/features/mobileShell/android/androidEqOutput';
import { installAndroidWidgets } from '@/features/mobileShell/android/androidWidgets';

/**
 * Touch shell plumbing to the native Android side, the counterpart of `ios/MobileIosBridge`.
 * Mounted only in the Android build. Keeps the app's own volume at full (the phone's
 * buttons set the loudness) and routes the lock screen / notification / headset buttons
 * into the player, answers Android Auto, lets the back key close sheets and menus first, and
 * tops up the infinite queue whenever a song starts, keeps a whole-library download running in the background,
 * keeps the screen on when the setting asks for it, keeps the EQ out while Android Auto is connected,
 * with the setting on carries on music the car stopped when Android Auto connects again, and
 * keeps the EQ per output when that is switched on, and feeds the home screen widgets and
 * Quick Settings tiles.
 * Plays the server missed are sent when the app comes back to the front. Then, and on another
 * network, the servers are asked right away; the library sync follows a changed address.
 * Also the music alarm and its ringing screen.
 */
export default function MobileAndroidBridge() {
  useEffect(() => { pinFullAppVolume(); }, []);
  useEffect(() => installAndroidMediaCommands(), []);
  useEffect(() => installAndroidSystemBars(), []);
  useEffect(() => watchAndroidMeteredNetwork(), []);
  useEffect(() => installAndroidAuto(), []);
  useEffect(() => installAndroidAutoSnapshot(), []);
  useEffect(() => installAndroidAutoAccess(), []);
  useEffect(() => installAndroidBack(), []);
  useEffect(() => watchInfiniteQueue(), []);
  useEffect(() => sendOwedPlaysOnReturn(), []);
  useEffect(() => recheckServersOnReturn(), []);
  useEffect(() => keepLibraryOnServerAddress(), []);
  // The alarm is off for now (alarmAvailability); alarms an older build set are withdrawn.
  useEffect(() => (ANDROID_ALARM_AVAILABLE ? installAndroidAlarm() : retireAndroidAlarms()), []);
  useEffect(() => keepAwakeForLibraryDownloads(), []);
  useEffect(() => watchKeepScreenOnSetting(androidSetKeepScreenOn), []);
  useEffect(() => keepEqOutOfAndroidAuto(), []);
  useEffect(() => resumeWhenCarReconnects(), []);
  useEffect(() => keepEqPerAndroidOutput(), []);
  useEffect(() => installAndroidWidgets(), []);
  return ANDROID_ALARM_AVAILABLE ? <AlarmRingingScreen /> : null;
}
