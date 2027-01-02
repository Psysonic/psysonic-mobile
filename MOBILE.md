# Psysonic Mobile (iOS and Android)

This repository (`Psysonic/psysonic-mobile`) holds the Psysonic apps for iPhone/iPad and
Android. Its `main` branch is **not** part of the main Psysonic repository: Psysonic `main`
(`Psysonic/psysonic`) is merged into it at regular intervals, and the mobile apps are built from
here. Below, plain `main` means Psysonic `main`; this repository's branch is "mobile `main`".

## Where to contribute

Anyone can open a pull request. Choose the repository based on what the change affects:

- **Mobile-specific changes** go to this repository's `main`: touch layouts and gestures,
  iOS or Android integrations, and fixes for behaviour specific to mobile devices.
- **Shared features and fixes, and desktop-only changes**, go to
  [Psysonic `main`](https://github.com/Psysonic/psysonic), even if the issue was first noticed
  on mobile. Scope is determined by the behaviour affected, not by which files change.
- **Changes with both shared and mobile-specific parts** start with a PR for the shared part
  in Psysonic. If you also open a PR here for the mobile adaptation, link the upstream PR so
  reviewers can see what it depends on.

Once a change lands in Psysonic `main`, mobile maintainers bring it in through the regular
[sync PRs](#keeping-up-with-main) and adapt it for the touch UI or native integrations where
needed. Contributors do not need to submit the shared change twice.

Every change reaches mobile `main` through a pull request: one branch per topic, merged by a
maintainer. Sync PRs keep their merge commits.

## Map: whose code is where

| Area | iOS only | Android only | Shared by both apps |
|---|---|---|---|
| Native (Rust) | `src-tauri/src/ios/` | `src-tauri/src/android/` | everything else in `src-tauri/` behind `cfg(mobile)` |
| Native (Kotlin) | | `src-tauri/android/*.kt` (activity, media session, playback service, Android Auto, home screen widgets and Quick Settings tiles) | |
| Native (Swift) | `src-tauri/ios/widgets/` (home and lock screen widgets, Control Center controls), `src-tauri/ios/bars/` (tab bar, mini player and floating buttons in Liquid Glass) | | |
| Touch UI (React) | `src/features/mobileShell/ios/`, `src/styles/mobile/mobile-ios.css` | `src/features/mobileShell/android/`, `src/styles/mobile/mobile-android.css` | the rest of `src/features/mobileShell/` and code behind `IS_MOBILE_SHELL` |
| Build config | `src-tauri/tauri.ios.conf.json`, `src-tauri/Info.ios.plist`, `src-tauri/ios/patch-gen.mjs` (adds the widget extension and the native bars to the generated Xcode project) | `src-tauri/tauri.android.conf.json`, `src-tauri/android/patch-gen.mjs` (patches the generated Gradle project) | `src-tauri/tauri.conf.json` |
| CI | `.github/workflows/ios.yml`, `.github/workflows/ios-ipad-sim.yml` (layout screenshots) | `.github/workflows/android.yml`, `.github/workflows/android-lint.yml` | |

Rules of thumb:

- **iOS territory** and **Android territory** are compiled into one app only
  (`target_os = "ios"` / `"android"` in Rust, `IS_IOS` / `IS_ANDROID` in the UI). A change there
  cannot reach the other app or the desktop.
- **Shared touch code** runs in both apps. A change there must work on iOS **and** Android:
  after pushing such a change, run the `check` mode of both `ios.yml` and `android.yml`.
- **Desktop code** must not change because of the mobile apps. Mobile differences sit behind
  `IS_MOBILE_SHELL` (UI) or `cfg(mobile)` (Rust).
- **Same features on both phones.** What one app gets, the other gets too, unless the
  platform makes it impossible (CarPlay ↔ Android Auto, Siri ↔ Google Assistant).
- **Car and voice content is one code path.** `src/features/mobileShell/car/` builds the car
  lists and matches voice requests for both phones: CarPlay and Siri read it through
  `mobileShell/ios/`, Android Auto and the Google Assistant through
  `mobileShell/android/androidAuto.ts`. Test Android Auto on the PC with Google's Desktop Head
  Unit (`adb forward tcp:5277 tcp:5277`, head unit server started in the phone's Android Auto
  developer settings).
- **Android Auto works without the app.** The car starts only `PsysonicAutoService`, never the
  web view. The library's lists therefore come from Rust, app open or closed:
  `src-tauri/src/car_library/` reads the index through `LibraryStore::open_read_only` with the
  app's own queries, and makes the queue `PsysonicCarPlayer` plays. It must not need Tauri, tao
  or `ndk-context`, and the index must never be opened with Android's own SQLite (two copies of
  SQLite in one process do not see each other's locks). Playlists and stations are asked of the
  server by the service itself. Its login is the file `androidAutoAccess.ts` leaves in the app's
  storage: a token, never the password, never logged, gone with the login. The rows' node ids are
  shared with `carplayContent.ts`; change both together.

## Writing mobile code in shared files

Every line this branch adds to a file that also exists in `main` can collide with the next
change there. Keep that surface small:

- **One gate, then a separate file.** A desktop page or tab gets a single early return
  (`if (IS_MOBILE_SHELL) return <SystemTouchView … />;`) and the touch version lives in its own
  file. Avoid scattering `IS_MOBILE_SHELL ? … : …` through a desktop component.
- **Same data, same handlers.** The touch view reads the same stores and calls the same actions
  as the desktop view; only the presentation differs. Settings stay one setting, never a
  mobile copy.
- **Behaviour changes go in the register below**, with a short comment at the code that points
  here (`// Mobile: see MOBILE.md "Deliberate differences"`).
- **New strings in all 16 languages**, also for mobile-only text.

## Keeping up with `main`

`main` moves on all the time (Psychotoxical, cucadmuh, outside contributors). Small merges are
cheap; a backlog of many PRs is not. So:

1. **When:** after every merge into `main`, at the latest at the start of a working session and
   before every TestFlight build or tester APK. Measure first:
   `git fetch psysonic main && git rev-list --count $(git merge-base HEAD psysonic/main)..psysonic/main`.
2. **Trial run:** `git merge-tree --write-tree --name-only HEAD psysonic/main` lists the
   conflicts without touching the tree.
3. **Merge:** `git merge --no-ff --no-commit psysonic/main` on a branch from mobile `main`
   (`sync/main-<short sha>`), then a pull request that is merged with a merge commit, not
   squashed (the remote `psysonic` is read-only; never push to it).
4. **Resolving conflicts:** desktop behaviour from `main` wins; then put the mobile gate back on
   top. Never resolve by dropping either side wholesale. For the files in the register below,
   read the entry before resolving.
5. **Follow the new features into the touch UI.** A merge can be clean and still miss mobile:
   a new setting, column or button in a desktop component often has a touch twin in
   `mobileShell/` or a `*Mobile.tsx` / `*Touch*.tsx` file that `main` does not know about.
   For each merged PR ask: does the touch version need the same change? (Example: #1787 hid
   star ratings in `ArtistDetailHero`; the touch header `ArtistDetailHeroMobile` needed the same
   gate.)
6. **Check before committing:** `npx tsc --noEmit -p .`, ESLint on the touched files,
   `npx vitest run` **and** `npx vitest run -c vitest.mobile.config.ts`, an Android debug build
   on a phone, and the `check` mode of `ios.yml` and `android.yml` after pushing.
7. **Rust:** when `main` changes code listed under "Shared Rust" below, build for both phones;
   `cargo check` on the desktop does not compile the `cfg(mobile)` arms.

## Deliberate differences from the desktop

These are on purpose. Do not "fix" them back to the desktop behaviour, and keep them in mind
when changing the files involved. Pure layout swaps (touch components, `DesktopOnly` /
`TouchOnly` sections) are not listed; about 160 such gates exist in shared code.

### Storage and data

| What | Why | Where | Watch out |
|---|---|---|---|
| The download index (`psysonic-local-playback`, `psysonic-local-playback-collision-recovery-v1:*`) lives in IndexedDB `psysonic-large-storage`, preloaded into memory before the app mounts; writes go out in the background. A leftover localStorage copy wins at startup and is moved over. | The WebView's localStorage holds about 5.2 M characters; the index needs about 650 per track, so downloads were forgotten after about 7900 tracks. | `src/lib/util/largeStorage.ts`, `src/main.tsx` (`preloadLargeStorage`, mobile only) | Persisted stores must go through `safeStorage` / `largeAwareStorage`, never raw `localStorage`. Code that must be durable before moving on calls `flushLargeStorage()`. |
| `safeStorage` and the Navidrome canonical-ID migration default to `largeAwareStorage` (also on desktop, where it is plain localStorage); the coordinator flushes before its checkpoint. | The migration rewrites the download index. | `src/lib/util/safeStorage.ts`, `src/app/migrations/navidromeCanonical{Backup,Coordinator,Frontend}.ts` | Do not reintroduce `= localStorage` defaults when merging. |
| Lookups into the download index use indexes cached per `entries` object (`entriesForTrackId`, `pinnedGroupsCache`, `serverIndexKeySet`). | Full scans froze the UI with thousands of downloads. | `src/store/localPlaybackResolve.ts`, `src/store/localPlaybackStore.ts`, `src/features/offline/utils/offlineLocalBrowse.ts` | Always replace `entries` with a new object; mutating it in place serves stale results. |
| Backups never contain `psysonic-large-storage` or `psysonic-offline-only`. | Device-local media records and the offline switch would leave nothing playable on another device. | `src/features/settings/utils/backupRegistry.ts` (`BACKUP_EXCLUSIONS`) | Keep them when the registry is reshuffled. |
| Backup import refuses `.psyfull`, `.psylib` and `.zip` on mobile; the Android file picker has no extension filter. | Reading a whole archive as text can run a phone out of memory; Android filters by MIME type and greyed every backup out. | `src/features/settings/utils/backup.ts` | |
| Exports write into the documents folder and then offer the file; picked `content://` files are copied into the app cache first. | Mobile pickers return empty documents, SAF URIs or (iOS) `file://` URLs, not paths. | `src/lib/util/exportFile.ts` | Always use `pickExportPath` / `offerExportFile` / `localCopyOfPicked`, never `save()` / `open()` directly. |
| No new-albums image export on mobile: the New Releases button sits only in the desktop toolbar, its setting is `DesktopOnly`, and the hidden shortcut and the dialog are gated. | The export writes into a desktop download folder and opens it in a file manager; not wanted on phones. | `src/app/MainApp.tsx`, `src/features/settings/components/PersonalisationTab.tsx`, `src/features/album/pages/NewReleases.tsx` (button only in the non-touch branch) | Keep the gates when `main` changes the export entry points. |
| The offline switch is persisted and always available on mobile. | It is a real offline mode on the phone. | `src/store/devOfflineBrowseStore.ts`, `src/features/offline/utils/offlineBrowseMode.ts` | Do not re-gate it on `import.meta.env.DEV`. |

### Playback and audio

| What | Why | Where | Watch out |
|---|---|---|---|
| App volume pinned to 100 %. | The hardware buttons set loudness; the desktop default of 80 % played noticeably quieter. | `src/features/mobileShell/utils/fullAppVolume.ts` | Changes to volume semantics in the player store reach the phones. |
| Playback rate, Hi-Res and track-change notifications are always off on mobile, even when a desktop backup switched them on. | No controls for them on touch. | `src/features/playback/store/playbackRateStore.ts`, `src/features/playback/utils/audio/playbackRateHelpers.ts`, `src/lib/audio/hiResCrossfadeResample.ts`, `src/features/playback/utils/notifications/trackNotificationScheduler.ts` | Read these settings through the helpers, not from the store directly. |
| The infinite queue also tops up when a gapless song starts. | On a phone the queue ran empty because top-up only ran on "next". | `topUpInfiniteQueueAhead` in `src/features/playback/store/nextAction.ts` (exported, called from `mobileShell/utils/infiniteQueueWatch.ts`) | Fixes to the top-up belong in that function. It stays in `nextAction.ts` so the import cycles match the ones Psysonic `main` already records. |
| The play queue is pulled from the server once at startup. | A swiped-away app never flushes; in the car, Play comes right after launch. | `src/app/hooks/useIdlePlayQueuePull.ts` | |
| A page that starts while the engine plays takes the song over, place and all, and leaves the server's queue out. | iOS ends the web process on its own to save memory; the music goes on, and the new page showed it as paused. | `src/features/playback/store/reattachRunningPlayback.ts`, `src/app/MainApp.tsx`, `audio_engine_status` in `psysonic-audio` | Keep it before `reconcileStartupPlayQueues`, which would load the song anew. |
| The EQ is out while CarPlay or Android Auto is connected; the stored setting stays. | The car has its own EQ; two in a row sound wrong, and the Android Auto player with the app closed has none, so the car now sounds the same either way. A switch follows with EQ per device. | `src/store/eqStore.ts` (`carActive`, `eqActive`), `src/features/playback/utils/audio/radioEqGraph.ts`, `mobileShell/ios/useCarPlayBridge.ts`, `mobileShell/android/androidCarEq.ts` | Anything that sends the EQ to the engine or the radio graph goes through `eqActive`, not `enabled`. |
| Coming back to the front asks the active server right away and sends the plays it missed. | The page is frozen in the background; the once-a-minute retry and the connection check stand still there. | `src/features/mobileShell/utils/owedPlaysOnReturn.ts`, `retryOwedServerPlays` in `src/features/playback/store/owedServerPlays.ts` | Psysonic `main` has the same code inline in `setupOwedServerPlays`; keep the exported function when merging. |
| A server with two addresses is asked on the second one 1.5 s after the first, instead of one after the other; one address behaves as on the desktop. Another network or coming back to the front asks at once, and the library sync is bound again to the new address (never a full sync). | On the road the home address hangs until its timeout, so the public one got its turn after most of a minute. A phone changes networks all the time. | `pingStaggered` in `src/lib/server/serverEndpoint.ts`, `src/features/mobileShell/utils/serverRecheck.ts`, `src/features/mobileShell/utils/libraryFollowsAddress.ts` | Tests: `serverEndpoint.mobile.test.ts`. Would suit laptops too; if `main` takes it over, drop the gate. |
| A Music Network sign-in can show the provider's page its own way and wait longer than two minutes. | The TV shows Last.fm's page as a QR code for the phone, which takes longer than a browser on the same screen. | `openExternal` and `authTimeoutMs` in `src/music-network/runtime/MusicNetworkRuntime.ts`, `contracts/ScrobbleWire.ts` and `wires/audioscrobbler/auth/tokenPoll.ts`; used by `src/features/tvNative/tvLastfm.ts` | Both are optional; without them everything behaves as in Psysonic `main`. |
| The TV records its listens and scrobbles them to the hub with the app's own parts: `library_record_play_session`, `hubStatsSync`, the exclusion list. Only the measuring is its own. | The web player, which `playListenSession` reads, plays nothing on a TV. | `TvListen.kt` and `TvPlayer.kt` in `src-tauri/android/tv/`; `tvListens.ts`, `tvScrobble.ts` and `tvTexts/shared.ts` in `src/features/tvNative/`; `hubStatsSend` in `src/features/hub/hubStatsApi.ts` names the device `tv` | Changes to when a listen counts (`playListenSession.ts`) belong in `TvListen.kt` as well. Phones still report as `desktop`, as in Psysonic `main`. |
| A song that is still on its way counts as wanted: the button, the lock screen and the car offer Pause, and Pause ends the wait. | `isPlaying` turns true only with the first sound. In a dead spot the phone looked paused for minutes, gave up its foreground service, and Pause from the car did nothing. | `src/features/playback/store/playbackWanted.ts`; used by `mprisSync.ts`, `transportLightActions.ts`, `shortcutActionRegistry.ts`, `hub/usePlayerView.ts` | On the desktop it is `isPlaying`. |
| Android: the media session also learns when a song waits for data and when it cannot be played. | The car's screen showed the song as playing, or nothing at all; the app's own message is on the phone. | `mprisSync.ts` (`buffering`), `mobileShell/android/androidMedia.ts`, `PsysonicMedia.showError` | |
| The car counts as connected while it reads the lists and Android's `CarConnection` does not say it is gone. | The service behind the lists can outlive the drive, and the EQ stayed out. | `PsysonicRules.CarPresence`, `PsysonicMedia.kt` | |
| Lock-screen skips are ignored for an Orbit guest. | A skip would only stop the local player. | `src/app/tauriBridge/useMediaAndWindowBridge.ts` | |
| A playback error shows only the "Couldn't play" dialog; the toast with the same text appears only when no dialog shows the failure. Not gated: Psysonic `main` still shows both. | When a queue skips through several unplayable tracks, one toast per track piled up over the dialog and ran off the phone screen. The `audio_play` failure path already worked this way. | `handleAudioError` in `src/features/playback/store/audioEventHandlers.ts`; `reportPlaybackSourceFailure` in `playbackAlternativeStore.ts` returns whether the dialog shows the failure | On a conflict in `handleAudioError`, keep the toast behind `!shownInDialog`. |
| Back to the start of the song arms the seek target before it seeks. Not gated: Psysonic `main` still seeks without it. | With gapless on, the jump back to zero late in a song looked like the next song starting, and the queue moved on. | `previous()` in `src/features/playback/store/miscActions.ts` | Drop this entry once `main` has the same fix. |
| Media controls get the radio station logo from disk; the Android media session is fed from the shared MPRIS wrapper. | Lock screen, CarPlay and Android Auto only show covers from files; Android has no souvlaki backend. | `src/cover/integrations/mpris.ts`, `src/lib/api/mpris.ts`, `src/features/playback/store/audioListenerSetup/mprisSync.ts` | Call the wrapper, not `commands.mprisSet*` directly. |

### Shared Rust

| What | Why | Where | Watch out |
|---|---|---|---|
| A song that loses its connection is asked for eight times over about 40 s, in turn on the server's two addresses, and a 5xx answer counts as passing. After that it goes on asking every 8 s for as long as the dead spot lasts, but a server that keeps answering 5xx is given up after eight such answers; Pause, a skip or another song ends the wait. A song that is due while there is no connection waits the same way, one the listener picked for about 7 s. The player shows it as loading meanwhile. The desktop keeps three quick attempts on one address, and one for the start. | A tunnel, or the way from Wi-Fi to mobile data, outlasts the quick attempts, and a song that gave up went to the next one, which had no connection either; and the home address is gone for good on the road. | `StreamRetry` in `crates/psysonic-audio/src/stream/ranged_http/retry.rs`, `other_urls` in `crates/psysonic-core/src/server_http.rs`; `input_wait.rs` and `progress_task.rs` (loading), `stop_waiting_for_a_stream` in `transport_commands.rs` | `StreamRetry::quick` is the desktop's; its test pins the numbers. |
| A song that is still loading sounds only once the rest will be there in time at the pace the line shows; when it runs dry, it gathers that much again before it goes on, with more in reserve each time. In the extreme it waits for the whole song. The desktop starts at 384 KB and plays whatever is there. | On a line slower than the song every crumb was played as it came in: about 0.8 s of music, 0.3 s of silence, over and over. | `src-tauri/crates/psysonic-audio/src/stream/cushion.rs`, `stream/ranged_http/view.rs`, `preserve_worker.rs` (`pop`, `worker_main`), `play_input.rs` | `Cushion::for_playback` is the gate; without a cushion every path is the desktop's. The output callback only reads flags. Radio and previews have none. A converted song without a size gets a buffer for all of it (`converted_song_bytes`). |
| The next song is named to the engine as soon as the current one plays, with gapless and crossfade off too. It loads after the current one is there; on a quick line 75 s before its turn, on a slow one as early as possible. The gapless chain waits for that load instead of starting a second one. | Two downloads shared a slow line and starved the song that played; without gapless the next one began to load when it should sound. | `src/features/playback/store/phonePreload.ts`, `src-tauri/crates/psysonic-audio/src/preload_commands.rs` (`PhonePreload`, `wait_before_chain_fetch`), `line_is_free_for_next` in `stream/cushion.rs` | Off while the hot cache is on, which loads ahead itself. The native TV player keeps its own preload times; its hot cache asks the core for the line (next row but one). |
| The loudness and waveform analysis downloads only while neither the playing nor the next song needs the line; a download under way is dropped when a song begins to load, and begun again later. | It fetched the next songs whole beside the one that played and took half of a slow line. | `src-tauri/crates/psysonic-core/src/song_line.rs`; asked by `http_backfill/download.rs` in `psysonic-analysis` and `analysis_dispatch.rs` in `psysonic-audio`, answered by `line_is_wanted` in `stream/cushion.rs` | Wrap new large downloads in `beside_songs`. The desktop never names a watcher, so nothing waits there. |
| The TV's hot cache fetches the next songs only while neither the playing nor the next song needs the line, gives way as soon as one does and begins again later. | It began 10 s into a song and starved it on a slow line. | `TvSideLoad.kt` and `TvHotCache.kt` in `src-tauri/android/tv/`; `lineWanted` in `src-tauri/src/android/tv_bridge.rs` passes on `song_line::is_wanted` | Kotlin downloads of whole songs go through `TvSideLoad`. The gapless chain waits for a hot cache fetch of the same song that is under way. |
| The output stays open while a song waits for its first bytes. | On a slow line that took longer than the 60 s idle timer; the output was closed and the song stayed silent for good. | `loads_its_start` in `src-tauri/crates/psysonic-audio/src/stream_idle.rs` | |
| A cover that got no answer at all is not marked as failed; the desktop leaves it alone for 30 minutes. | Covers asked for in a dead spot stayed grey long after it. | `remember_failure` in `src-tauri/src/cover_cache/fetch.rs`, `ensure.rs` | An answer that says there is no cover is still marked. |
| iOS activates its audio session and Android sets up its context before the engine opens output; iOS installs scene and Siri hooks between `build()` and `run()`. | Playback must survive the lock screen; AAudio needs the activity. | `src-tauri/src/lib.rs` | Keep the `build()…run()` split (Linux has its own `run_return` branch from Psysonic `main`); do not open audio earlier in `run()`. |
| Tray, window state, shortcuts, single instance, mini player and window APIs are `cfg(desktop)`; tray commands have mobile stubs. | They do not exist on phones; the frontend calls them unconditionally. | `src-tauri/src/lib.rs`, `src-tauri/src/lib_commands/sync/tray_mobile.rs`, `lib_commands/ui/mini.rs`, `lib_commands/app_api/integration.rs` | New plugins, tray commands or window calls need a gate (and a stub), or the mobile build breaks. |
| Cover URLs for the iOS media controls are reduced to local file paths; no desktop notifications on iOS. | souvlaki's iOS backend aborts the app on remote URLs. | `src-tauri/src/lib_commands/app_api/integration.rs`, `src-tauri/Cargo.toml` | |
| External links open through the `open_external_url` command. | The JS shell `open` spawns a process, which iOS forbids. | `src/lib/api/externalLink.ts` | Never import `open` from `@tauri-apps/plugin-shell` in the UI. |
| The library index can be opened for reading only (`open_read_only`); index maintenance is skipped then. `album_name_cursor` starts the album list at a letter; `library_browse_letters` names the letters. | Android Auto reads the library while the app is closed. A car opens more than 200 artists or albums by letter. | `src-tauri/crates/psysonic-library/src/store/open.rs`, `identity/rebuild.rs`, `scope_browse/album.rs`, `scope_browse/letters.rs`; `mobileShell/car/carLetters.ts` | |
| Android reopens the audio output when the route is lost; `power_resume` is built for both phones. | Android Auto and Bluetooth disconnect AAudio and the car stayed silent. | `src-tauri/crates/psysonic-audio/src/output_lost.rs`, `engine/output_stream.rs`, `power_resume.rs` | |
| Every music volume goes through `effective_track_volume`, which multiplies by `output_headroom()` instead of the plain `MASTER_HEADROOM`. | Music stays lowered for a navigation prompt even when the output reopens meanwhile. | `src-tauri/crates/psysonic-audio/src/helpers/gain.rs`, `mix_commands.rs` (`audio_set_duck`) | Psysonic `main` uses `MASTER_HEADROOM` in the same function; keep `output_headroom()` when merging. |

### Network and downloads

| What | Why | Where | Watch out |
|---|---|---|---|
| On mobile data or a hotspot, downloads wait for Wi-Fi unless the user allows that album, playlist or artist for the session. | No mobile data without consent. | `src/features/offline/utils/meteredDownloadGate.ts`, `src/lib/network/meteredNetwork.ts`, `src/features/offline/utils/offlinePinQueue.ts` | Changes to the pin queue's slot accounting can deadlock or bypass the gate. |
| `/` and `/library` stay open while offline. | They are the phone's home screens. | `src/features/offline/utils/offlineBrowseRouting.ts` | |

### Queue and menus

| What | Why | Where | Watch out |
|---|---|---|---|
| The player's "…" menu leaves out Play now, Play next, Add to queue, the Orbit add, Favorite and Go to artist (`nowPlayingMenu`). | It is about the track that is already playing; the player has its own heart and artist links. | `src/features/mobileShell/components/MobilePlayer.tsx`, `src/features/contextMenu/components/SongContextItems.tsx` | Desktop callers never set the flag; keep it optional. |
| Queue rows reorder by their grip only, as in playlists; holding the rest of a row opens a ring of quick actions (play next, like, info, radio, remove; the middle opens the full menu); swiping left removes, right plays next, both with an undo bar. Rows have no favorite heart (the ring has like); the setting for it is desktop-only. | Hold-to-drag left no gesture for quick actions; reported by testers. | `src/features/queue/hooks/useTouchQueueReorder.ts`, `useQueueRowGestures.ts`, `useQueueTouchRowActions.ts`, `components/QueueRingMenu.tsx`, `QueueUndoBar.tsx`, `QueueList.tsx` (`touch`) | Everything is behind `QueuePanel touch`; the desktop queue is unchanged. |
| A long press on a song, album or playlist opens the ring with quick actions that follow the context; the middle opens the full menu. On track rows "Select" is a piece of the ring and starts the multi-selection. Artists keep the plain menu. | The ring is the touch shell's signature gesture; before, a long press opened a plain menu or started a selection. | `src/features/mobileShell/components/MobileTouchContextMenu.tsx`, `utils/ringItemActions.ts`, `src/features/playback/store/contextMenuInterceptor.ts` | A list gets the ring by asking for its normal menu on `contextmenu`. Rows that can be selected carry `data-ring-select`. The interceptor is only set during a touch-shell long press, so `openContextMenu` is unchanged on the desktop. |
| Favorites has its own filter field, and the Mainstage favorites rail shows a hint when there are no favorite albums. | The touch search covers the whole page and always searches everything; a rail that vanishes can leave Mainstage blank. | `src/features/favorites/components/FavoritesFilterField.tsx`, `src/features/home/components/StarredEmptyRail.tsx` | Gated with `IS_MOBILE_SHELL`. |
| A radio station tile in Favorites plays or stops with a tap anywhere on it; the heart sits on top and only removes the favorite. | The play button of the desktop tile lives in the hover overlay, which touch hides. | `src/features/favorites/components/RadioFavorites.tsx`, `src/styles/mobile/mobile-shell.css` (`.radio-fav-tap`) | Gated with `IS_MOBILE_SHELL`; the overlay is not rendered there. |

### Look

| What | Why | Where | Watch out |
|---|---|---|---|
| Both phones show the same pages in the same order and the theme's colours; shape and material differ. iOS follows iOS 26/27 (capsules, circles, inset groups, floating sheets), Android keeps the squarer block look. | Each app should feel at home on its phone. | `src/styles/mobile/mobile-ios.css`, `src/ui/SheetCloseButton.tsx` | A new rounded or glass element in `mobile-shell.css` needs a look on both phones and goes into the matching group in `mobile-ios.css`. Pseudo-elements do not work inside `:is()`. |
| From iOS 26 on, the phone layout's tab bar and mini player are UIKit views in the system's own Liquid Glass over the web view. The web bars stay mounted, only unseen: they publish what they show, a native tap runs their handlers, and they show again below iOS 26, in the sidebar layouts and whenever something covers them. | A web view cannot draw Apple's material with public API. | `src-tauri/ios/bars/GlassBars.swift`, `src-tauri/src/ios/bars.rs`, `src/features/mobileShell/ios/nativeBars.ts`, `MobileTabBar.tsx`, `MobileMiniPlayer.tsx` | Native views lie above every web element. An overlay that covers the middle of a bar sends them away by itself; a sheet or dialog that leaves the bars free must match `OVERLAYS` in `nativeBars.ts`, a menu `MENUS` in `openMenus.ts` (only the native views it lies on go, the others stay without taking touches). A touch on the native Search tab goes through to the web button under it: WebKit raises the keyboard only for a touch of its own. For that, and so that nothing jumps when they swap, the web tabs take the native ones' places (`placeTabs`). New content or buttons in the web bars need their native twin. Sizes are kept twice: `Metric` in Swift, the variables in `mobile-ios.css`. |
| From iOS 26 on, round buttons in a header that stays while the page scrolls, and the full-screen player's close, play, options and footer buttons are native glass buttons in the same layer. They are found in the page, not published: the web button keeps its place and handlers and hides only while its native twin is on screen. | Same material as the bars; a header button works without extra code. | `src/features/mobileShell/ios/nativeControls.ts`, `GlassControlsView` in `GlassBars.swift` | A button that scrolls with the page stays web, a native one would trail behind. A new icon needs its SF Symbol in `SYMBOLS`; without one the button stays web. The two should look alike, so a few icons are others on iOS (`IS_IOS`). The player's pull gesture calls `holdNativeControls` from its start until the finger is up. States are numbered (`order`), because two sent at once can arrive swapped. Symbol weight: `GlassSymbol` in Swift. |
| On iOS a touch beside an open menu only closes the menu: no tap, scroll or long press reaches what lies below. | iOS menus behave so; before, closing one could start a song. | `src/features/mobileShell/ios/openMenus.ts`, started by `nativeBars.ts` | Desktop and Android keep the menus' own outside click. A new popup needs `role="menu"`, `role="listbox"` or an entry in `MENUS`, and must close on `mousedown` or `pointerdown` on the document; a list with such a role that is part of the page must be left out there. |
| On iOS, a sheet over the player held sideways is a panel in its right column, below the title; queue, lyrics and equalizer take the column's full height. | Cover, title and close button stay visible, and the Dynamic Island covers nothing. | `src/features/mobileShell/ios/usePlayerPanel.ts`, `mobile-ios.css` | The column is measured, not set in pixels. |
| The letter row on the Artists page follows the list: the letter of the topmost artist is marked and scrolled into view; "All" at the top. Tapping a letter still filters. | On a long list the row said "All" wherever you were. | `src/features/artist/hooks/useLetterInView.ts`, `src/features/artist/components/ArtistLetterChips.tsx` | The mark is only visual: `aria-pressed` stays with the filter, so nothing is announced while scrolling. Rows and tiles carry `data-letter`. |
| Lists and menus drop the desktop's `:hover` background on touch. | A web view keeps `:hover` on what was touched last, also after a scroll: one row stayed grey. | `src/styles/mobile/mobile-shell.css` | A new row with a hover background needs an entry there; `:active` and selected states are not affected. |
| On iOS an Orbit session shows as a small dot drawn into the tab's symbol, not as a system badge. | The system badge has one size and covers the symbol. | `liveOrbit` in `src-tauri/ios/bars/GlassBars.swift` | An empty badge text means the dot, a number stays a system badge. VoiceOver reads the value in both cases. |
| Sheets on iOS have one left edge, 20 px in: title, section titles, labels and controls. | They started at three different places. | `src/styles/mobile/mobile-ios.css` | A new sheet's content brings no side padding of its own. |
| A sheet scrolls wherever the finger starts, also held sideways; pulling down closes it only from the top. The equalizer's curve keeps the finger only while the equalizer is on. | Held sideways, the end of the audio sheet and of the equalizer was out of reach. | `MobileEqSheet.tsx`, `MobileSheet.tsx`, `mobile-shell.css` | Content that takes touches itself must leave room beside it or give them back when it is off. |

### Tablets and foldables

| What | Why | Where | Watch out |
|---|---|---|---|
| The window width picks the layout: under 600 px the phone shell, 600–1023 px medium (the desktop sidebar collapsed to icons, the queue as a drawer), from 1024 px wide (sidebar, queue column, desktop player bar). It follows the window live: unfolding, turning or a Split View switches without a reload. | Tablets, unfolded foldables and an iPad Split View get the desktop's layout instead of a stretched phone. | `src/features/mobileShell/utils/shellLayout.ts`, `hooks/useShellLayout.ts`, `src/app/AppShell.tsx`, `src/styles/mobile/mobile-layouts.css` | `data-mobile` is set only in the phone layout: the desktop's small-window rules hang on it and would restyle the sidebar and player bar. |
| The sidebar layouts use the desktop `Sidebar` and `PlayerBar`. The sidebar leaves out Statistics, Help, device sync and CD burning; the bar leaves out the volume, the mini player, the desktop equalizer and the rating stars, never floats, and its cover opens the touch player. The hub button stays in sight next to the "…" menu, as in the phone's bar. A top bar takes the desktop header's place: search, server chip, the Mainstage buttons, Orbit and the queue button. | No such pages on touch; the device buttons set the volume; the touch player has its own equalizer; stars are no finger target, the track menus rate. | `src/config/navRoutes.ts` (`NOT_IN_TOUCH_SIDEBAR`), `src/features/sidebar/components/Sidebar.tsx`, `src/features/playback/store/playerBarLayoutStore.ts` (`playerBarItemVisible`), `PlayerBar.tsx`, `playerBar/PlayerOverflowMenu.tsx`, `mobileShell/components/ShellTopBar.tsx`, `ShellQueue.tsx` | Gated with `IS_MOBILE_SHELL`; the desktop is unchanged. |
| The search overlay lives in `MobileSearchHost`, opened through `requestOpenSearch()` in every layout. | The sidebar layouts have no tab bar. | `src/features/mobileShell/components/MobileSearchHost.tsx` | |
| While a cast receiver plays (Android), the sidebar layouts show the touch mini player in the player row instead of the desktop bar. | Store actions do not reach the receiver; the touch bar sends its commands. | `src/app/AppShell.tsx` | |
| Android: a phone stays upright except in the full-screen player; from 600 dp shortest width the app turns freely. The lock is worked out again on every screen change, so a foldable gets the right one folded and unfolded. | As on the iPhone and iPad; Android 16 ignores a lock on large screens anyway. | `src-tauri/android/MainActivity.kt` (`allowLandscape`, `onConfigurationChanged`), `PsysonicRules.kt` (`screenOrientation`) | Keep the line `  fun allowLandscape(allowed: Boolean) {` as it is: the TV gate in `patch-gen.mjs` matches it. |

### Settings and defaults

| What | Why | Where |
|---|---|---|
| Default font is the system font; interface scale is not applied. | Text follows the phone's settings. | `src/store/fontStore.ts`, `src/app/AppShell.tsx` |
| No fullscreen auto-open, no start-minimised, no mini-player preload, no GitHub updater; lyrics always scroll classic; track lists always show covers. | Desktop-only concepts or touch layout needs. | `useFsAutoOpen.ts`, `readStartMinimizedToTray.ts`, `MainApp.tsx`, `AppShell.tsx`, `LyricsPane.tsx`, `useTrackListCoverArtSettings.ts` |
| Streaming quality is edited under Settings → Audio, per address of the active server. | It was hidden at the bottom of the server sheet. | `src/features/settings/components/audio/StreamQualityTouchSection.tsx` (same setting as the server form) |
| Mobile data can have a streaming quality of its own, which goes before the address's while the connection is metered. | The same address serves home Wi-Fi and the road. The song playing stays as it was loaded; the next one takes the new quality. | `src/store/meteredStreamQualityStore.ts`, `streamQualityResolve.ts`; closed app in the car: `PsysonicCarPlayer.kt` as a song loads |
| Confirmations use a sheet instead of `window.confirm`. | `confirm()` is unreliable in the mobile WebView. | `src/features/settings/utils/confirmChoice.ts` |
| Lyrics size: no size setting and no size badge on mobile; lyrics always show at the default size, also when a desktop backup set another. | The desktop control is a keyboard and wheel zoom; the phone has no size buttons on the lyrics sheet (yet). | `src/features/lyrics/hooks/useLyricsAppearance.ts`, `src/features/settings/components/LyricsTab.tsx` (`DesktopOnly`) |

A setting that is read somewhere new, without going through these gates, can arrive on the
phone from a desktop backup. Check the touch side when adding one.

## Building

- iOS: `ios.yml` (`check`, `testflight`, `crashlogs`, `feedback`, `symbols`), runs on macOS in CI.
- iPad and iPhone layout: `ios-ipad-sim.yml` builds a debug app for the simulator and takes
  screenshots upright and in landscape against a throwaway local server with an invented
  library. Start it by hand or add the label `ipad-screenshots` to a pull request; the
  pictures are the run's artifact. The hooks it uses are in `src-tauri/src/ios/sim_screenshots.rs`
  (debug builds only).
- Android: `android.yml` (`check`, `apk`), runs on Linux in CI; local builds need the Android
  SDK, NDK, CMake with Ninja and JDK 17. After `npx tauri android init`, run
  `node src-tauri/android/patch-gen.mjs` before building. Build test APKs with
  `CARGO_PROFILE_DEV_OPT_LEVEL=3 CARGO_PROFILE_DEV_DEBUG=line-tables-only`: unoptimised Rust is
  too slow on a phone (the first library sync blocks every page).
- Google Play gets two app bundles of the same app (`dev.psysonic.player`), each with its own
  `versionCode` (`--config '{"bundle":{"android":{"versionCode":N}}}'`). `PSYSONIC_ANDROID_SIGNING`
  names the signing properties file (see `patch-gen.mjs`).
  - Phone: `npx tauri android build --ci --aab --target aarch64`.
  - Android TV, for Play's dedicated TV track: set `PSYSONIC_ANDROID_TV=1` for `patch-gen.mjs`
    and the build, and `PSY_MOBILE_PLATFORM=android` (without it Vite builds the iOS web bundle
    and the TV stays on the splash screen). Then
    `npx tauri android build --ci --aab --target aarch64 --target armv7 --features tv`. Play
    requires 64-bit for TV apps; many TVs and projectors run 32-bit Android. The TV track only
    accepts bundles that require `android.software.leanback`; `patch-gen.mjs` sets it to
    required for the TV build and back to optional for the phone build.
- Both workflows start by hand only (`gh workflow run <file> -f mode=…`); they run on mobile
  `main` unless `--ref` names a branch.
- Android lint: `android-lint.yml` runs on every pull request that touches `src-tauri/android/`
  (and on `main`). Findings that were there when lint came in are listed in
  `src-tauri/android/lint-baseline.xml`; any new error fails the run. Locally, after
  `patch-gen.mjs`: `./gradlew :app:lintUniversalRelease` in `src-tauri/gen/android`. Fixing an
  old finding: refresh the list with `./gradlew :app:updateLintBaselineUniversalRelease`.
- The desktop workflows that arrive with every merge of Psysonic `main` stay in the tree (deleting
  them would conflict at each merge). The ones that publish or write are switched off in this
  repository's Actions settings (`gh workflow disable`); `ci-main`, `eslint`, `frontend-tests`
  and `rust-tests` stay on and test mobile `main`.
- Car lists on the PC: `scripts/dev/car-simulator.js` puts a car screen beside the app in the
  development window. It asks for lists as Android Auto does, with switches for a slow server, no
  network and a restart of the web part. It is served by the dev server only and replaces no test
  in the car. Use a throwaway server and an identifier of its own:
  1. `PSY_CAR_SIM=1 PSY_MOBILE_SHELL=1 PSY_MOBILE_PLATFORM=android npx vite --port 1530 --strictPort`
  2. `npx tauri dev --no-watch --config '{"identifier":"dev.psysonic.carsim","build":{"devUrl":"http://localhost:1530","beforeDevCommand":""}}'`
