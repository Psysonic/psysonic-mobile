//! iOS keeps an app's audio running behind the lock screen only when its audio
//! session uses the playback category (plus `UIBackgroundModes: audio` in
//! Info.plist). The default category silences the app when the screen locks.
//!
//! Calls, Siri and alarms interrupt that session, and unplugged headphones or a
//! lost Bluetooth device change its route. iOS does not pause the player for us,
//! so both reach the web layer as events (`ios-audio:interruption`,
//! `ios-audio:route-lost`) and the touch shell pauses / resumes the player.
//! A newly available output (CarPlay plugged in, headphones connected) can leave
//! the running output stalled on the old route, so the engine reopens it the way
//! it does after a system resume: the track carries on where it was.
//!
//! An interruption can begin without ever ending (seen 02.11. right after Bluetooth headphones
//! went back into their case): iOS has turned the session off, and everything plays into
//! silence. Pressing play then asks for the session again (`ios-audio:reactivate`), as Apple
//! expects an app to do.
//!
//! When the media server restarts (`AVAudioSessionMediaServicesWereResetNotification`), every
//! audio object of the app is gone, the session's category included. Apple's guidance
//! (QA1749) is to set the session up again and recreate the audio objects, so the category is
//! set again, the session activated and the engine's output reopened.
//!
//! The web layer also learns which output plays (`ios-audio:output`, answered again on
//! `ios-audio:output-request`), to keep the EQ per device.

use std::ptr::NonNull;
use std::sync::atomic::{AtomicBool, Ordering};

use block2::RcBlock;
use objc2_avf_audio::{
    AVAudioSession, AVAudioSessionCategoryPlayback, AVAudioSessionInterruptionNotification,
    AVAudioSessionInterruptionOptionKey, AVAudioSessionInterruptionTypeKey,
    AVAudioSessionMediaServicesWereResetNotification, AVAudioSessionPortBluetoothA2DP,
    AVAudioSessionPortBluetoothHFP, AVAudioSessionPortBluetoothLE,
    AVAudioSessionPortBuiltInReceiver, AVAudioSessionPortBuiltInSpeaker,
    AVAudioSessionPortCarAudio, AVAudioSessionPortHeadphones, AVAudioSessionPortLineOut,
    AVAudioSessionPortUSBAudio, AVAudioSessionRouteChangeNotification,
    AVAudioSessionRouteChangeReasonKey, AVAudioSessionSetActiveOptions,
};
use objc2_foundation::{NSNotification, NSNotificationCenter, NSNumber, NSString};
use tauri::{AppHandle, Emitter, Listener};

/// `AVAudioSessionInterruptionTypeBegan` (ended is 0).
const INTERRUPTION_BEGAN: usize = 1;
/// `AVAudioSessionInterruptionOptionShouldResume`.
const OPTION_SHOULD_RESUME: usize = 1;
/// `AVAudioSessionRouteChangeReasonNewDeviceAvailable`: CarPlay or headphones connected.
const ROUTE_NEW_DEVICE_AVAILABLE: usize = 1;
/// `AVAudioSessionRouteChangeReasonOldDeviceUnavailable`: headphones unplugged, Bluetooth gone.
const ROUTE_OLD_DEVICE_UNAVAILABLE: usize = 2;

/// Whether the last activation went through. The app can be started in the background by
/// CarPlay, where activating fails (`'!int'`: cannot interrupt others); playback then runs
/// silently until something activates the session again.
static SESSION_ACTIVE: AtomicBool = AtomicBool::new(false);

/// The session is wanted: the engine's output is open (music plays or is paused for a while)
/// or the web layer asked for it. Until then nothing activates it: an active, non-mixable
/// session stops other apps' audio, and it was active from process start (opening the app or
/// connecting CarPlay stopped a podcast in another app).
static SESSION_WANTED: AtomicBool = AtomicBool::new(false);

/// The app handle for retries started from the engine's hooks.
static APP: std::sync::OnceLock<AppHandle> = std::sync::OnceLock::new();

/// At process start: the category only, so the first activation plays through the lock screen.
pub(crate) fn prepare_playback() {
    // SAFETY: AVAudioSession is a process-wide singleton; the category may be set from any thread.
    let result = unsafe {
        let session = AVAudioSession::sharedInstance();
        match AVAudioSessionCategoryPlayback {
            Some(category) => session
                .setCategory_error(category)
                .map_err(|e| format!("{e:?}")),
            None => Err("playback category unavailable".to_string()),
        }
    };
    if let Err(e) = result {
        crate::app_eprintln!("[audio] iOS audio session category failed: {e}");
    }
}

/// Engine hook: the output stream is about to open (stream thread).
pub(crate) fn output_opening() {
    SESSION_WANTED.store(true, Ordering::Relaxed);
    if SESSION_ACTIVE.load(Ordering::Relaxed) || activate_playback() {
        return;
    }
    // Started in the background by CarPlay: keep trying, it reopens once through.
    if let Some(app) = APP.get() {
        retry_activation(app);
    }
}

/// Engine hook: the idle output was released. The session goes too, and other apps are told
/// they may play again.
pub(crate) fn output_released() {
    SESSION_WANTED.store(false, Ordering::Relaxed);
    if !SESSION_ACTIVE.swap(false, Ordering::Relaxed) {
        return;
    }
    // SAFETY: as in `activate_playback`.
    let result = unsafe {
        AVAudioSession::sharedInstance().setActive_withOptions_error(
            false,
            AVAudioSessionSetActiveOptions::NotifyOthersOnDeactivation,
        )
    };
    if let Err(e) = result {
        crate::app_eprintln!("[audio] iOS audio session deactivation failed: {e:?}");
    }
}

/// Activates the session again, with pauses, until iOS lets it through, then reopens the
/// output the way a system resume does (the engine may have opened it while inactive).
/// Does nothing while the session is active.
pub(crate) fn retry_activation(app: &AppHandle) {
    if !SESSION_WANTED.load(Ordering::Relaxed) {
        return;
    }
    if SESSION_ACTIVE.load(Ordering::Relaxed) || RETRY_RUNNING.swap(true, Ordering::Relaxed) {
        return;
    }
    let app = app.clone();
    tauri::async_runtime::spawn(async move {
        // For as long as music is wanted: the session is refused until the other app lets go of
        // it (a long call, the assistant), and giving up left the car silent for the whole drive.
        let pauses = [0u64, 1, 2, 4, 8].into_iter().chain(std::iter::repeat(15));
        for pause_s in pauses {
            if pause_s > 0 {
                tokio::time::sleep(std::time::Duration::from_secs(pause_s)).await;
            }
            if !SESSION_WANTED.load(Ordering::Relaxed) {
                break;
            }
            if SESSION_ACTIVE.load(Ordering::Relaxed) || activate_playback() {
                crate::app_eprintln!("[audio] iOS audio session active again");
                if crate::audio::debounce_allow_resume_reopen() {
                    crate::audio::reopen_audio_after_system_resume(&app).await;
                }
                break;
            }
        }
        RETRY_RUNNING.store(false, Ordering::Relaxed);
    });
}

static RETRY_RUNNING: AtomicBool = AtomicBool::new(false);

/// CarPlay connected. Reconnecting while the app runs does not always post a route change
/// (seen 20.10.: CarPlay back, no notification, tracks played into silence), so the output
/// is not left to the route-change handler: once the route has settled, activate the
/// session and reopen the output on whatever route is current now.
pub(crate) fn car_connected(app: &AppHandle) {
    let app = app.clone();
    tauri::async_runtime::spawn(async move {
        tokio::time::sleep(std::time::Duration::from_millis(1500)).await;
        // Nothing playing: the car starts playback itself, which opens the output.
        if !SESSION_WANTED.load(Ordering::Relaxed) {
            return;
        }
        let active = activate_playback();
        crate::app_eprintln!(
            "[audio] CarPlay connected: session active={} outputs={}",
            active,
            current_outputs()
        );
        if !active {
            // Started in the background by CarPlay: keep trying, it reopens once through.
            retry_activation(&app);
            return;
        }
        if crate::audio::debounce_allow_resume_reopen() {
            crate::audio::reopen_audio_after_system_resume(&app).await;
        }
    });
}

/// The media server restarted: the old output stream is dead and the session lost its
/// category. Set it up again and reopen the output on the current route. Not debounced: a
/// reopen a moment earlier ran against the dead server.
fn media_services_reset(app: &AppHandle) {
    SESSION_ACTIVE.store(false, Ordering::Relaxed);
    prepare_playback();
    if !SESSION_WANTED.load(Ordering::Relaxed) {
        let _ = app.emit("ios-audio:output", current_output());
        return;
    }
    let active = activate_playback();
    crate::app_eprintln!(
        "[audio] iOS media services were reset: session active={} outputs={}",
        active,
        current_outputs()
    );
    let _ = app.emit("ios-audio:output", current_output());
    if !active {
        // Keeps trying and reopens once the session is through.
        retry_activation(app);
        return;
    }
    // Stamp the debounce so a route change right after does not reopen a second time.
    let _ = crate::audio::debounce_allow_resume_reopen();
    let app = app.clone();
    tauri::async_runtime::spawn(async move {
        crate::audio::reopen_audio_after_system_resume(&app).await;
    });
}

pub(crate) fn activate_playback() -> bool {
    // SAFETY: AVAudioSession is a process-wide singleton; category and
    // activation calls are allowed from any thread.
    let result = unsafe {
        let session = AVAudioSession::sharedInstance();
        match AVAudioSessionCategoryPlayback {
            Some(category) => session
                .setCategory_error(category)
                .and_then(|()| session.setActive_error(true))
                .map_err(|e| format!("{e:?}")),
            None => Err("playback category unavailable".to_string()),
        }
    };
    SESSION_ACTIVE.store(result.is_ok(), Ordering::Relaxed);
    if let Err(e) = &result {
        crate::app_eprintln!("[audio] iOS audio session setup failed: {e}");
    }
    result.is_ok()
}

#[derive(Clone, serde::Serialize)]
#[serde(rename_all = "camelCase")]
struct InterruptionPayload {
    began: bool,
    should_resume: bool,
}

/// Forwards session interruptions and lost / new output routes to the web layer.
/// The observers live as long as the app.
pub(crate) fn observe_interruptions(app: &AppHandle) {
    let _ = APP.set(app.clone());
    // An activation by the engine may have failed before the app handle existed.
    retry_activation(app);
    let output_app = app.clone();
    app.listen_any("ios-audio:output-request", move |_| {
        let _ = output_app.emit("ios-audio:output", current_output());
    });
    let reactivate_app = app.clone();
    app.listen_any("ios-audio:reactivate", move |_| {
        // Only on this request: a station's own audio also reports as an interruption, and a
        // route change must not take the session back from it.
        SESSION_ACTIVE.store(false, Ordering::Relaxed);
        SESSION_WANTED.store(true, Ordering::Relaxed);
        retry_activation(&reactivate_app);
    });
    let center = NSNotificationCenter::defaultCenter();

    let interruption_app = app.clone();
    let on_interruption: RcBlock<dyn Fn(NonNull<NSNotification>)> =
        RcBlock::new(move |note: NonNull<NSNotification>| {
            // SAFETY: the notification centre hands us a live notification for the call.
            let note = unsafe { note.as_ref() };
            // SAFETY: the keys are immutable framework constants.
            let (type_key, option_key) = unsafe {
                (
                    AVAudioSessionInterruptionTypeKey,
                    AVAudioSessionInterruptionOptionKey,
                )
            };
            let began = number_for(note, type_key) == Some(INTERRUPTION_BEGAN);
            let should_resume = number_for(note, option_key)
                .is_some_and(|options| options & OPTION_SHOULD_RESUME != 0);
            crate::app_eprintln!(
                "[audio] iOS interruption {} should_resume={} outputs={}",
                if began { "began" } else { "ended" },
                should_resume,
                current_outputs()
            );
            if !began && SESSION_WANTED.load(Ordering::Relaxed) && !activate_playback() {
                // The session has to be active again before the player resumes; refused
                // right at the end (another app still holding it), it is tried again.
                retry_activation(&interruption_app);
            }
            let _ = interruption_app.emit(
                "ios-audio:interruption",
                InterruptionPayload {
                    began,
                    should_resume,
                },
            );
        });

    let route_app = app.clone();
    let on_route_change: RcBlock<dyn Fn(NonNull<NSNotification>)> =
        RcBlock::new(move |note: NonNull<NSNotification>| {
            // SAFETY: as above.
            let note = unsafe { note.as_ref() };
            // SAFETY: immutable framework constant.
            let reason_key = unsafe { AVAudioSessionRouteChangeReasonKey };
            let reason = number_for(note, reason_key);
            crate::app_eprintln!(
                "[audio] iOS route change reason={} outputs={}",
                reason.map_or_else(|| "?".to_string(), |r| r.to_string()),
                current_outputs()
            );
            retry_activation(&route_app);
            let _ = route_app.emit("ios-audio:output", current_output());
            match reason {
                Some(ROUTE_OLD_DEVICE_UNAVAILABLE) => {
                    let _ = route_app.emit("ios-audio:route-lost", ());
                }
                Some(ROUTE_NEW_DEVICE_AVAILABLE) => {
                    if crate::audio::debounce_allow_resume_reopen() {
                        let app = route_app.clone();
                        tauri::async_runtime::spawn(async move {
                            crate::audio::reopen_audio_after_system_resume(&app).await;
                        });
                    }
                }
                _ => {}
            }
        });

    let reset_app = app.clone();
    let on_media_services_reset: RcBlock<dyn Fn(NonNull<NSNotification>)> =
        RcBlock::new(move |_note: NonNull<NSNotification>| {
            media_services_reset(&reset_app);
        });

    // SAFETY: the names are framework constants; no object filter and no queue
    // (the blocks run on the posting thread and only emit events).
    let observers = unsafe {
        (
            center.addObserverForName_object_queue_usingBlock(
                AVAudioSessionInterruptionNotification,
                None,
                None,
                &on_interruption,
            ),
            center.addObserverForName_object_queue_usingBlock(
                AVAudioSessionRouteChangeNotification,
                None,
                None,
                &on_route_change,
            ),
            center.addObserverForName_object_queue_usingBlock(
                AVAudioSessionMediaServicesWereResetNotification,
                None,
                None,
                &on_media_services_reset,
            ),
        )
    };
    std::mem::forget(observers);
}

/// The output music plays on, for the EQ per device (`mobileEqDevice.ts`).
#[derive(Clone, serde::Serialize)]
struct OutputPayload {
    /// `speaker`, `wired`, `bluetooth`, `car`, `usb` or `other`.
    kind: &'static str,
    /// The port's name as iOS shows it (a headset's own name), empty without a route.
    name: String,
}

/// The session's first output.
fn current_output() -> OutputPayload {
    use objc2::msg_send;
    use objc2::runtime::AnyObject;
    let none = OutputPayload {
        kind: "other",
        name: String::new(),
    };
    // SAFETY: plain getters on the process-wide session; nil is checked at every step.
    unsafe {
        let session = AVAudioSession::sharedInstance();
        let route: *mut AnyObject = msg_send![&*session, currentRoute];
        if route.is_null() {
            return none;
        }
        let outputs: *mut AnyObject = msg_send![route, outputs];
        if outputs.is_null() {
            return none;
        }
        let count: usize = msg_send![outputs, count];
        if count == 0 {
            return none;
        }
        let port: *mut AnyObject = msg_send![outputs, objectAtIndex: 0usize];
        let port_type: *mut NSString = msg_send![port, portType];
        let port_name: *mut NSString = msg_send![port, portName];
        OutputPayload {
            kind: port_type.as_ref().map_or("other", port_kind),
            name: port_name
                .as_ref()
                .map(|n| n.to_string())
                .unwrap_or_default(),
        }
    }
}

fn port_kind(port_type: &NSString) -> &'static str {
    let is = |port: Option<&NSString>| port.is_some_and(|p| p.isEqualToString(port_type));
    // SAFETY: the port names are immutable framework constants.
    unsafe {
        if is(AVAudioSessionPortBuiltInSpeaker) || is(AVAudioSessionPortBuiltInReceiver) {
            "speaker"
        } else if is(AVAudioSessionPortHeadphones) || is(AVAudioSessionPortLineOut) {
            "wired"
        } else if is(AVAudioSessionPortBluetoothA2DP)
            || is(AVAudioSessionPortBluetoothLE)
            || is(AVAudioSessionPortBluetoothHFP)
        {
            "bluetooth"
        } else if is(AVAudioSessionPortCarAudio) {
            "car"
        } else if is(AVAudioSessionPortUSBAudio) {
            "usb"
        } else {
            "other"
        }
    }
}

/// Port types of the session's current outputs (e.g. `CarAudio`, `Speaker`), for the log.
fn current_outputs() -> String {
    use objc2::msg_send;
    use objc2::runtime::AnyObject;
    // SAFETY: plain getters on the process-wide session; nil is checked at every step.
    unsafe {
        let session = AVAudioSession::sharedInstance();
        let route: *mut AnyObject = msg_send![&*session, currentRoute];
        if route.is_null() {
            return "-".to_string();
        }
        let outputs: *mut AnyObject = msg_send![route, outputs];
        if outputs.is_null() {
            return "-".to_string();
        }
        let count: usize = msg_send![outputs, count];
        let mut ports = Vec::with_capacity(count);
        for index in 0..count {
            let port: *mut AnyObject = msg_send![outputs, objectAtIndex: index];
            let port_type: *mut NSString = msg_send![port, portType];
            if let Some(port_type) = port_type.as_ref() {
                ports.push(port_type.to_string());
            }
        }
        if ports.is_empty() {
            "-".to_string()
        } else {
            ports.join(",")
        }
    }
}

/// The unsigned number stored under `key` in the notification's userInfo.
fn number_for(note: &NSNotification, key: Option<&NSString>) -> Option<usize> {
    let info = note.userInfo()?;
    let value = info.objectForKey(key?.as_ref())?;
    let number = value.downcast::<NSNumber>().ok()?;
    Some(number.unsignedIntegerValue())
}
