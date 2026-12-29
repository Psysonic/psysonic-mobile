//! CarPlay scene. CarPlay shows Apple's templates, not the web layer, but the web layer
//! owns the content: every list is requested from it (`carplay:list`) and answered
//! with `carplay:list-result`, so the lists use the same local-first library helpers,
//! scopes and translations as the phone pages. Tapping a playable row asks the web
//! layer to play it (`carplay:play`) and opens CarPlay's now-playing screen, which
//! reads MPNowPlayingInfoCenter / MPRemoteCommandCenter like the lock screen does.
//!
//! Rows carry the path of their cover on disk; covers the web layer still has to
//! download follow as `carplay:list-images`. The now-playing screen gets up-next and
//! album/artist buttons (lists `queue` / `current`) and our shuffle, repeat and heart
//! buttons, which send `carplay:command` and redraw from `carplay:state`.
//!
//! A section with `more` is a row of covers (`CPListImageRowItem`) whose title opens the
//! full list; rows without a cover can show a symbol (`icon`).
//!
//! On a cold start from the car the web layer may not listen yet: requests wait here
//! and are sent again when it reports `carplay:ready`. When the car connects first, its
//! scene also starts the app (`ios::scene::start_app_from_car`): tao otherwise only starts
//! on the phone scene, so Psysonic never ran behind the car (it asked to be opened on the
//! iPhone until build 127 started it this way).

use std::cell::{Cell, RefCell};
use std::collections::HashMap;
use std::ptr::NonNull;
use std::sync::OnceLock;

use block2::{Block, RcBlock};
use objc2::rc::{Allocated, Retained};
use objc2::runtime::{AnyClass, AnyObject, Bool, NSObject};
use objc2::{class, define_class, ffi, msg_send, ClassType, MainThreadMarker, MainThreadOnly};
use objc2_foundation::NSString;
use tauri::{AppHandle, Emitter, Listener};

#[path = "carplay_stack.rs"]
mod stack;
use stack::StackStep;

/// Session role of a CarPlay scene (`CPTemplateApplicationSceneSessionRoleApplication`).
pub(crate) const ROLE_CARPLAY: &str = "CPTemplateApplicationSceneSessionRoleApplication";

/// The list the web layer answers with the tab bar's tabs.
const NODE_TABS: &str = "tabs";
/// `CPListItemAccessoryTypeDisclosureIndicator`.
const ACCESSORY_DISCLOSURE: isize = 1;
/// CarPlay shows at most this many tabs for an audio app.
const MAX_TABS: usize = 4;

#[link(name = "CarPlay", kind = "framework")]
unsafe extern "C" {
    /// Most images one `CPListImageRowItem` takes.
    static CPMaximumNumberOfGridImages: usize;
}

/// `MPShuffleTypeOff` / `MPShuffleTypeItems`.
const SHUFFLE_OFF: isize = 0;
const SHUFFLE_ITEMS: isize = 1;
/// `MPRepeatTypeOff` / `MPRepeatTypeOne` / `MPRepeatTypeAll`.
const REPEAT_OFF: isize = 0;
const REPEAT_ONE: isize = 1;
const REPEAT_ALL: isize = 2;
/// `MPRemoteCommandHandlerStatusSuccess` (MediaPlayer SDK, `MPRemoteCommand.h`).
const COMMAND_SUCCESS: isize = 0;

static APP: OnceLock<AppHandle> = OnceLock::new();

thread_local! {
    /// The connected car's interface controller; CarPlay only keeps it while we do.
    static INTERFACE_CONTROLLER: RefCell<Option<Retained<AnyObject>>> = const { RefCell::new(None) };
    /// Lists waiting for the web layer: request id → (node, template to fill).
    static PENDING: RefCell<HashMap<u64, (String, Retained<AnyObject>)>> = RefCell::new(HashMap::new());
    static NEXT_REQUEST: Cell<u64> = const { Cell::new(1) };
    /// Rows of answered lists by request id, so late covers find their row. Only lists still
    /// on screen (a tab or a template on the stack) are kept.
    static SHOWN: RefCell<HashMap<u64, (Retained<AnyObject>, Vec<ShownSection>)>> = RefCell::new(HashMap::new());
    /// The tab bar's lists by node, so the web layer can have one refilled (`carplay:refresh`).
    static TABS: RefCell<Vec<(String, Retained<AnyObject>)>> = const { RefCell::new(Vec::new()) };
    /// Lists pushed onto the stack, by node, so opening the same list again goes back to it.
    static OPENED: RefCell<Vec<(String, Retained<AnyObject>)>> = const { RefCell::new(Vec::new()) };
    /// The audio session was told about this car connection (`audio_session::car_connected`).
    static CAR_AUDIO_STARTED: Cell<bool> = const { Cell::new(false) };
    /// A push or pop is animating. The stack CarPlay reports does not show it yet, so a
    /// second tap meanwhile pushed past the depth CarPlay allows; taps wait for it.
    static STACK_BUSY: Cell<bool> = const { Cell::new(false) };
    /// What the now-playing buttons show, as last reported by the web layer.
    static STATE: RefCell<NowPlayingState> = RefCell::new(NowPlayingState::default());
    /// Observer for the now-playing template's up-next and album/artist buttons.
    static NOW_PLAYING_OBSERVER: RefCell<Option<Retained<NowPlayingObserver>>> = const { RefCell::new(None) };
    /// The shuffle / repeat remote commands are enabled and have their target (done once).
    static MODE_COMMANDS_READY: Cell<bool> = const { Cell::new(false) };
    /// The heart and ∞ states the now-playing buttons were last built with; rebuilding them
    /// on every shuffle / repeat change made the buttons flash twice.
    static BUTTONS_BUILT: Cell<Option<(bool, bool)>> = const { Cell::new(None) };
}

/// The rows of one shown section, kept so covers that arrive later find their place.
enum ShownSection {
    Rows(Vec<Retained<AnyObject>>),
    /// A row of covers: the row and the images it shows, in order. From iOS 26 each cover is
    /// an element with its own title and subtitle (`elements`); before that only images.
    Covers {
        row: Retained<AnyObject>,
        images: Vec<Retained<AnyObject>>,
        elements: Option<Vec<Retained<AnyObject>>>,
    },
}

#[derive(Clone, serde::Serialize)]
#[serde(rename_all = "camelCase")]
struct ListRequest {
    request_id: u64,
    node: String,
}

#[derive(Clone, serde::Serialize)]
struct PlayRequest {
    node: String,
}

#[derive(Clone, serde::Serialize)]
struct CommandRequest {
    action: &'static str,
}

#[derive(Clone, Default, serde::Deserialize)]
#[serde(rename_all = "camelCase")]
struct NowPlayingState {
    shuffle: bool,
    /// `off` / `all` / `one`.
    repeat: String,
    starred: bool,
    /// The infinite queue is on.
    #[serde(default)]
    infinite: bool,
    up_next_title: String,
    album_title: String,
    /// The text of a list that gets no answer.
    #[serde(default)]
    no_answer_text: String,
}

#[derive(serde::Deserialize)]
#[serde(rename_all = "camelCase")]
struct ImageUpdates {
    request_id: u64,
    images: Vec<ImageUpdate>,
}

#[derive(serde::Deserialize)]
struct ImageUpdate {
    section: usize,
    row: usize,
    image: String,
}

#[derive(serde::Deserialize)]
#[serde(rename_all = "camelCase")]
struct ListResult {
    request_id: u64,
    /// The web layer could not load the list; `empty_text` says why.
    #[serde(default)]
    failed: bool,
    #[serde(default)]
    sections: Vec<Section>,
    /// Shown when the list is empty (nothing downloaded, offline, …).
    empty_text: Option<String>,
}

#[derive(serde::Deserialize)]
struct Section {
    header: Option<String>,
    items: Vec<Item>,
    /// Set on a row of covers: the node its title opens.
    more: Option<String>,
}

#[derive(serde::Deserialize)]
#[serde(rename_all = "camelCase")]
struct Item {
    /// What a tap opens (`browse`) or plays: an opaque id the web layer understands.
    node: String,
    title: String,
    subtitle: Option<String>,
    browse: bool,
    /// Absolute path of the cover on disk.
    image: Option<String>,
    /// Symbol shown when there is no cover (`CarPlayIcon` in the web layer).
    icon: Option<String>,
}

define_class!(
    #[unsafe(super(NSObject))]
    #[thread_kind = MainThreadOnly]
    #[name = "PsysonicCarPlaySceneDelegate"]
    struct CarPlaySceneDelegate;

    impl CarPlaySceneDelegate {
        /// Comes before `didConnectInterfaceController`. A car-only start has no phone
        /// scene, so this is the only scene that can start the app.
        #[unsafe(method(scene:willConnectToSession:options:))]
        fn will_connect(&self, scene: &AnyObject, session: &AnyObject, options: &AnyObject) {
            crate::ios::scene::start_app_from_car(scene, session, options);
        }

        #[unsafe(method(templateApplicationScene:didConnectInterfaceController:))]
        fn did_connect(&self, _scene: &AnyObject, controller: &AnyObject) {
            crate::app_eprintln!("[carplay] connected");
            let retained =
                unsafe { Retained::retain(controller as *const AnyObject as *mut AnyObject) };
            INTERFACE_CONTROLLER.with(|slot| *slot.borrow_mut() = retained);
            STACK_BUSY.with(|busy| busy.set(false));
            notify_car_connected();
            if let Some(app) = APP.get() {
                // The web layer keeps the EQ out while a car is connected (eqStore `carActive`).
                let _ = app.emit("carplay:connection", true);
            }
            // SAFETY: main thread (UIKit callback), controller is a live CPInterfaceController.
            unsafe {
                setup_now_playing();
                show_loading_root(controller);
            }
        }

        #[unsafe(method(templateApplicationScene:didDisconnectInterfaceController:))]
        fn did_disconnect(&self, _scene: &AnyObject, _controller: &AnyObject) {
            crate::app_eprintln!("[carplay] disconnected");
            if let Some(app) = APP.get() {
                let _ = app.emit("carplay:connection", false);
            }
            INTERFACE_CONTROLLER.with(|slot| slot.borrow_mut().take());
            // A screen change cut off by the disconnect may never report its end; the flag
            // then swallowed every tap of the next drive.
            STACK_BUSY.with(|busy| busy.set(false));
            CAR_AUDIO_STARTED.with(|started| started.set(false));
            PENDING.with(|pending| pending.borrow_mut().clear());
            SHOWN.with(|shown| shown.borrow_mut().clear());
            TABS.with(|tabs| tabs.borrow_mut().clear());
            OPENED.with(|opened| opened.borrow_mut().clear());
        }
    }
);

define_class!(
    #[unsafe(super(NSObject))]
    #[thread_kind = MainThreadOnly]
    #[name = "PsysonicCarPlayNowPlayingObserver"]
    struct NowPlayingObserver;

    impl NowPlayingObserver {
        #[unsafe(method(nowPlayingTemplateUpNextButtonTapped:))]
        fn up_next_tapped(&self, _template: &AnyObject) {
            let title = STATE.with(|state| state.borrow().up_next_title.clone());
            // SAFETY: CarPlay calls template observers on the main thread.
            unsafe { open_list("queue", &title) };
        }

        #[unsafe(method(nowPlayingTemplateAlbumArtistButtonTapped:))]
        fn album_artist_tapped(&self, _template: &AnyObject) {
            let title = STATE.with(|state| state.borrow().album_title.clone());
            // SAFETY: as above.
            unsafe { open_list("current", &title) };
        }
    }
);

/// The scene delegate class for the CarPlay scene configuration; registers it (and its
/// protocol conformance, which CarPlay may check) on first use.
pub(crate) fn delegate_class() -> &'static AnyClass {
    let class = CarPlaySceneDelegate::class();
    for protocol in [c"UISceneDelegate", c"CPTemplateApplicationSceneDelegate"] {
        // SAFETY: plain runtime lookups; adding an already present protocol is a no-op.
        unsafe {
            let protocol = ffi::objc_getProtocol(protocol.as_ptr());
            if !protocol.is_null() {
                ffi::class_addProtocol(class as *const AnyClass as *mut AnyClass, protocol);
            }
        }
    }
    class
}

/// Hooks the web layer up: its answers fill the lists, and `carplay:ready` (sent when it
/// starts listening) flushes the requests made before it was there.
pub(crate) fn listen(app: &AppHandle) {
    if APP.set(app.clone()).is_err() {
        return;
    }
    let results = app.clone();
    app.listen_any("carplay:list-result", move |event| {
        let result = match serde_json::from_str::<ListResult>(event.payload()) {
            Ok(result) => result,
            Err(error) => {
                crate::app_eprintln!("[carplay] unreadable list result: {error}");
                return;
            }
        };
        let _ = results.run_on_main_thread(move || {
            // SAFETY: main thread; templates in PENDING are live CarPlay templates.
            unsafe { apply_result(result) };
        });
    });
    let images = app.clone();
    app.listen_any("carplay:list-images", move |event| {
        let Ok(updates) = serde_json::from_str::<ImageUpdates>(event.payload()) else {
            return;
        };
        let _ = images.run_on_main_thread(move || {
            // SAFETY: main thread; rows in SHOWN are live CPListItems.
            unsafe { apply_images(updates) };
        });
    });
    // A tap that started nothing (an empty mix, a song no longer queued): the now-playing
    // screen it opened goes again instead of showing the old song as if it played.
    let failed = app.clone();
    app.listen_any("carplay:play-failed", move |_| {
        // SAFETY: on the main thread, where the interface controller lives.
        let _ = failed.run_on_main_thread(|| unsafe { leave_now_playing() });
    });
    let refresh = app.clone();
    app.listen_any("carplay:refresh", move |event| {
        let Ok(request) = serde_json::from_str::<RefreshRequest>(event.payload()) else {
            return;
        };
        let _ = refresh.run_on_main_thread(move || refresh_lists(&request.nodes));
    });
    let state = app.clone();
    app.listen_any("carplay:state", move |event| {
        let Ok(next) = serde_json::from_str::<NowPlayingState>(event.payload()) else {
            return;
        };
        let _ = state.run_on_main_thread(move || {
            STATE.with(|slot| *slot.borrow_mut() = next);
            if INTERFACE_CONTROLLER.with(|slot| slot.borrow().is_some()) {
                // SAFETY: main thread.
                unsafe { update_now_playing_buttons() };
            }
        });
    });
    let ready = app.clone();
    app.listen_any("carplay:ready", move |_| {
        let _ = ready.run_on_main_thread(|| {
            // Lists already shown: the web layer was restarted during the drive. Its lists are
            // new, so the car gets the tabs and the opened lists anew.
            let mut shown: Vec<String> = Vec::new();
            for lists in [&TABS, &OPENED] {
                lists.with(|lists| {
                    shown.extend(lists.borrow().iter().map(|(node, _)| node.clone()));
                });
            }
            refresh_lists(&shown);
            resend_pending();
            // A car start connects before the web layer listens: tell it now.
            let connected = INTERFACE_CONTROLLER.with(|slot| slot.borrow().is_some());
            if let Some(app) = APP.get() {
                let _ = app.emit("carplay:connection", connected);
            }
        });
    });
    // Requests made before the app handle existed (CarPlay connected first), and the audio
    // session, which the connection could not prepare without the handle.
    let _ = app.run_on_main_thread(|| {
        resend_pending();
        notify_car_connected();
    });
}

/// Prepares the audio session for the connected car, once per connection. On a cold start from
/// the car the scene connects before `listen` has the app handle, so `listen` calls this again;
/// without it the first song from the car could start in an inactive session.
///
/// Main thread.
fn notify_car_connected() {
    let Some(app) = APP.get() else { return };
    if INTERFACE_CONTROLLER.with(|slot| slot.borrow().is_none()) {
        return;
    }
    if CAR_AUDIO_STARTED.with(|started| started.replace(true)) {
        return;
    }
    crate::ios::audio_session::car_connected(app);
}

fn resend_pending() {
    PENDING.with(|pending| {
        for (request_id, (node, _)) in pending.borrow().iter() {
            send_list_request(*request_id, node);
        }
    });
}

fn send_list_request(request_id: u64, node: &str) {
    if let Some(app) = APP.get() {
        let _ = app.emit(
            "carplay:list",
            ListRequest {
                request_id,
                node: node.to_string(),
            },
        );
    }
}

/// An unanswered request is sent once more after this (the event also wakes a web layer iOS
/// put to sleep) and says so after `NO_ANSWER_AFTER`. The web layer itself answers within
/// seven seconds, so this only speaks up when it does not run.
const ASK_AGAIN_AFTER: std::time::Duration = std::time::Duration::from_secs(4);
const NO_ANSWER_AFTER: std::time::Duration = std::time::Duration::from_secs(12);

/// Watches over a request until it is answered. It stays pending after the text: an answer
/// that still comes fills the list.
fn watch_request(app: &AppHandle, request_id: u64) {
    let app = app.clone();
    std::thread::spawn(move || {
        std::thread::sleep(ASK_AGAIN_AFTER);
        let _ = app.run_on_main_thread(move || {
            let waiting = PENDING.with(|pending| {
                pending
                    .borrow()
                    .get(&request_id)
                    .map(|(node, _)| node.clone())
            });
            if let Some(node) = waiting {
                crate::app_eprintln!("[carplay] no answer for {node} yet, asking again");
                send_list_request(request_id, &node);
            }
        });
        std::thread::sleep(NO_ANSWER_AFTER - ASK_AGAIN_AFTER);
        let _ = app.run_on_main_thread(move || {
            let waiting = PENDING.with(|pending| pending.borrow().get(&request_id).cloned());
            if let Some((node, template)) = waiting {
                crate::app_eprintln!("[carplay] no answer for {node}");
                // SAFETY: main thread; templates in PENDING are live CPListTemplates.
                unsafe { set_empty_text(&template, &no_answer_text()) };
            }
        });
    });
}

fn no_answer_text() -> String {
    let text = STATE.with(|state| state.borrow().no_answer_text.clone());
    if text.is_empty() {
        "Psysonic is not responding".to_string()
    } else {
        text
    }
}

#[derive(serde::Deserialize)]
struct RefreshRequest {
    nodes: Vec<String>,
}

/// Refills the tabs and opened lists showing `nodes`: CarPlay keeps a list's rows until they are
/// replaced, so the Start tab built before the queue was back never got its resume row (car
/// test 21.10.), and a list that was ready too late never appeared.
fn refresh_lists(nodes: &[String]) {
    // SAFETY: main thread, as every caller.
    let live = unsafe { live_templates() };
    let mut stale: Vec<(String, Retained<AnyObject>)> = Vec::new();
    for lists in [&TABS, &OPENED] {
        lists.with(|lists| {
            stale.extend(
                lists
                    .borrow()
                    .iter()
                    .filter(|(node, list)| {
                        nodes.contains(node) && live.iter().any(|live| same(live, list))
                    })
                    .cloned(),
            );
        });
    }
    for (node, template) in stale {
        request_list(&node, template);
    }
}

/// Asks the web layer for `node`; the answer fills `template`. A newer request for the same
/// template replaces an older one still waiting: whichever answer came last used to win, so a
/// slow Start list built before the queue was back could overwrite the one with the resume row.
fn request_list(node: &str, template: Retained<AnyObject>) {
    let request_id = NEXT_REQUEST.with(|next| {
        let id = next.get();
        next.set(id + 1);
        id
    });
    PENDING.with(|pending| {
        let mut pending = pending.borrow_mut();
        pending.retain(|_, (_, waiting)| !same(waiting, &template));
        pending.insert(request_id, (node.to_string(), template));
    });
    send_list_request(request_id, node);
    if let Some(app) = APP.get() {
        watch_request(app, request_id);
    }
}

fn ns(text: &str) -> Retained<NSString> {
    NSString::from_str(text)
}

/// The same Objective-C object.
fn same(a: &AnyObject, b: &AnyObject) -> bool {
    std::ptr::eq(a, b)
}

/// The templates on the controller's stack, root first.
///
/// # Safety
/// Main thread; `controller` is a CPInterfaceController.
unsafe fn stack_templates(controller: &AnyObject) -> Vec<Retained<AnyObject>> {
    let templates: Option<Retained<AnyObject>> = msg_send![controller, templates];
    let Some(templates) = templates else {
        return Vec::new();
    };
    let count: usize = msg_send![&*templates, count];
    (0..count)
        .filter_map(|index| {
            let template: Option<Retained<AnyObject>> =
                msg_send![&*templates, objectAtIndex: index];
            template
        })
        .collect()
}

/// Templates the car can show right now: the tabs' lists and everything on the stack.
///
/// # Safety
/// Main thread.
unsafe fn live_templates() -> Vec<Retained<AnyObject>> {
    let mut live: Vec<Retained<AnyObject>> = TABS.with(|tabs| {
        tabs.borrow()
            .iter()
            .map(|(_, template)| template.clone())
            .collect()
    });
    if let Some(controller) = INTERFACE_CONTROLLER.with(|slot| slot.borrow().clone()) {
        live.extend(stack_templates(&controller));
    }
    live
}

/// A completion block for the stack calls: logs a refused push or pop, and runs `then` after a
/// successful one. `show_on_stack` keeps within CarPlay's rules, since a refusal can still
/// arrive as an Objective-C exception, which aborts the app.
fn stack_completion(
    what: &'static str,
    then: Option<Box<dyn Fn()>>,
) -> RcBlock<dyn Fn(Bool, *mut AnyObject)> {
    RcBlock::new(move |done: Bool, error: *mut AnyObject| {
        STACK_BUSY.with(|busy| busy.set(false));
        if done.as_bool() {
            if let Some(then) = &then {
                then();
            }
            return;
        }
        let reason = if error.is_null() {
            String::new()
        } else {
            // SAFETY: CarPlay hands an NSError; completions run on the main thread.
            let text: Option<Retained<NSString>> =
                unsafe { msg_send![error, localizedDescription] };
            text.map(|text| text.to_string()).unwrap_or_default()
        };
        crate::app_eprintln!("[carplay] {what} refused: {reason}");
    })
}

/// # Safety
/// Main thread; `controller` is a CPInterfaceController.
unsafe fn push_template(controller: &AnyObject, template: &AnyObject) {
    STACK_BUSY.with(|busy| busy.set(true));
    let completion = stack_completion("push", None);
    let () = msg_send![
        controller,
        pushTemplate: template,
        animated: Bool::YES,
        completion: &*completion
    ];
}

/// Shows `template` within CarPlay's stack limits: goes back to it when it is on the stack
/// already (`existing`), pushes it when there is room, and otherwise replaces the top of a
/// full stack. See `carplay_stack.rs`.
///
/// # Safety
/// Main thread; `controller` is a CPInterfaceController, `stack` its templates.
unsafe fn show_on_stack(
    controller: &Retained<AnyObject>,
    template: &Retained<AnyObject>,
    stack: &[Retained<AnyObject>],
    existing: Option<usize>,
) {
    if STACK_BUSY.with(Cell::get) {
        crate::app_eprintln!("[carplay] tap during a screen change, ignored");
        return;
    }
    match stack::step(stack.len(), existing) {
        StackStep::Stay => {}
        StackStep::PopTo(index) => {
            STACK_BUSY.with(|busy| busy.set(true));
            let completion = stack_completion("pop", None);
            let () = msg_send![
                &**controller,
                popToTemplate: &*stack[index],
                animated: Bool::YES,
                completion: &*completion
            ];
        }
        StackStep::Push => push_template(controller, template),
        StackStep::PopToThenPush(index) => {
            let Some(target) = stack.get(index) else {
                return;
            };
            crate::app_eprintln!("[carplay] stack full: replacing its top");
            STACK_BUSY.with(|busy| busy.set(true));
            let (next_controller, next) = (controller.clone(), template.clone());
            let completion = stack_completion(
                "pop",
                // SAFETY: CarPlay calls completions on the main thread.
                Some(Box::new(move || unsafe {
                    push_template(&next_controller, &next)
                })),
            );
            let () = msg_send![
                &**controller,
                popToTemplate: &**target,
                animated: Bool::NO,
                completion: &*completion
            ];
        }
    }
}

/// SF Symbol for a row or tab symbol sent by the web layer.
fn symbol_name(icon: &str) -> &'static str {
    match icon {
        "home" => "house.fill",
        "library" => "square.stack.fill",
        "playlists" => "music.note.list",
        "lucky" => "sparkles",
        "shuffle" => "shuffle",
        "resume" => "play.circle.fill",
        "heart" => "heart.fill",
        "download" => "arrow.down.circle.fill",
        "radio" => "dot.radiowaves.left.and.right",
        _ => "music.note",
    }
}

/// # Safety
/// Main thread.
unsafe fn symbol_image(icon: &str) -> Option<Retained<AnyObject>> {
    msg_send![class!(UIImage), systemImageNamed: &*ns(symbol_name(icon))]
}

/// # Safety
/// Main thread.
unsafe fn file_image(path: &str) -> Option<Retained<AnyObject>> {
    msg_send![class!(UIImage), imageWithContentsOfFile: &*ns(path)]
}

/// # Safety
/// Main thread.
unsafe fn mutable_array() -> Retained<AnyObject> {
    let array: Allocated<AnyObject> = msg_send![class!(NSMutableArray), alloc];
    msg_send![array, init]
}

/// An empty list template that says "loading" until its content arrives.
///
/// # Safety
/// Main thread.
unsafe fn loading_list(title: &str, loading_text: &str) -> Retained<AnyObject> {
    let sections = mutable_array();
    let list: Allocated<AnyObject> = msg_send![class!(CPListTemplate), alloc];
    let list: Retained<AnyObject> = msg_send![
        list,
        initWithTitle: &*ns(title),
        sections: &*sections
    ];
    set_empty_text(&list, loading_text);
    list
}

/// # Safety
/// Main thread; `list` is a CPListTemplate.
unsafe fn set_empty_text(list: &AnyObject, text: &str) {
    let variants = mutable_array();
    let () = msg_send![&*variants, addObject: &*ns(text)];
    let () = msg_send![list, setEmptyViewTitleVariants: &*variants];
}

/// Until the web layer sends the tabs, the car shows one loading list.
///
/// # Safety
/// Main thread; `controller` is a live CPInterfaceController.
unsafe fn show_loading_root(controller: &AnyObject) {
    let list = loading_list("Psysonic", "…");
    let () = msg_send![
        controller,
        setRootTemplate: &*list,
        animated: Bool::NO,
        completion: std::ptr::null::<Block<dyn Fn(Bool, *mut AnyObject)>>()
    ];
    request_list(NODE_TABS, list);
}

/// # Safety
/// Main thread; templates in PENDING are live CarPlay templates.
unsafe fn apply_result(result: ListResult) {
    let Some((node, template)) =
        PENDING.with(|pending| pending.borrow_mut().remove(&result.request_id))
    else {
        return; // superseded or disconnected
    };
    if node == NODE_TABS {
        show_tabs(&result);
        return;
    }
    if result.failed && shows_rows(&template) {
        crate::app_eprintln!("[carplay] {node} not loaded, keeping its rows");
        return;
    }
    let (sections, rows) = build_sections(&result.sections);
    let () = msg_send![&*template, updateSections: &*sections];
    // Covers still on their way belong to lists on screen: the tabs (requested first, so an
    // oldest-first eviction dropped them after ~48 lists) and the stack. An older answer for
    // this template is replaced.
    let live = live_templates();
    SHOWN.with(|shown| {
        let mut shown = shown.borrow_mut();
        shown.retain(|_, (kept, _)| {
            let kept: &AnyObject = kept;
            !same(kept, &template) && live.iter().any(|live| same(live, kept))
        });
        shown.insert(result.request_id, (template.clone(), rows));
    });
    if result
        .sections
        .iter()
        .all(|section| section.items.is_empty())
    {
        let text = result.empty_text.clone().unwrap_or_else(no_answer_text);
        set_empty_text(&template, &text);
    }
}

/// `template` is filled right now: a reload that failed must not empty it.
fn shows_rows(template: &AnyObject) -> bool {
    SHOWN.with(|shown| {
        shown
            .borrow()
            .values()
            .any(|(kept, sections)| same(kept, template) && !sections.is_empty())
    })
}

/// The tab bar: one list per tab, each filled on its own.
///
/// # Safety
/// Main thread.
unsafe fn show_tabs(result: &ListResult) {
    let Some(controller) = INTERFACE_CONTROLLER.with(|slot| slot.borrow().clone()) else {
        return;
    };
    let loading = result.empty_text.as_deref().unwrap_or("…");
    let templates = mutable_array();
    let mut shown_tabs = Vec::new();
    let tabs = result
        .sections
        .iter()
        .flat_map(|section| section.items.iter());
    for tab in tabs.take(MAX_TABS) {
        let list = loading_list(&tab.title, loading);
        let () = msg_send![&*list, setTabTitle: &*ns(&tab.title)];
        match symbol_image(tab.icon.as_deref().unwrap_or_default()) {
            Some(image) => {
                let () = msg_send![&*list, setTabImage: &*image];
            }
            None => {
                crate::app_eprintln!("[carplay] tab {} has no symbol ({:?})", tab.node, tab.icon)
            }
        }
        let () = msg_send![&*templates, addObject: &*list];
        shown_tabs.push((tab.node.clone(), list.clone()));
        request_list(&tab.node, list);
    }
    crate::app_eprintln!("[carplay] tabs shown: {}", shown_tabs.len());
    TABS.with(|slot| *slot.borrow_mut() = shown_tabs);
    let tab_bar: Allocated<AnyObject> = msg_send![class!(CPTabBarTemplate), alloc];
    let tab_bar: Retained<AnyObject> = msg_send![tab_bar, initWithTemplates: &*templates];
    let () = msg_send![
        &*controller,
        setRootTemplate: &*tab_bar,
        animated: Bool::NO,
        completion: std::ptr::null::<Block<dyn Fn(Bool, *mut AnyObject)>>()
    ];
}

/// CPListSections for the web layer's sections, cut to CarPlay's item limit.
///
/// # Safety
/// Main thread.
unsafe fn build_sections(sections: &[Section]) -> (Retained<AnyObject>, Vec<ShownSection>) {
    let max_items: usize = msg_send![class!(CPListTemplate), maximumItemCount];
    let max_sections: usize = msg_send![class!(CPListTemplate), maximumSectionCount];
    let mut budget = max_items;
    let out = mutable_array();
    let mut kept = Vec::new();
    for section in sections.iter().take(max_sections) {
        if budget == 0 {
            break;
        }
        let items = mutable_array();
        let mut header = section.header.as_deref().map(ns);
        if let Some(more) = section.more.as_deref() {
            let title = section.header.clone().unwrap_or_default();
            let (row, images, elements) = cover_row(&title, more, &section.items);
            let () = msg_send![&*items, addObject: &*row];
            kept.push(ShownSection::Covers {
                row,
                images,
                elements,
            });
            budget -= 1;
            header = None; // the row carries the title
        } else {
            let mut section_rows = Vec::new();
            for item in section.items.iter().take(budget) {
                let row = list_item(item);
                let () = msg_send![&*items, addObject: &*row];
                section_rows.push(row);
            }
            kept.push(ShownSection::Rows(section_rows));
            budget = budget.saturating_sub(section.items.len());
        }
        let header_ptr: *const NSString = header
            .as_deref()
            .map_or(std::ptr::null(), |h| h as *const NSString);
        let list_section: Allocated<AnyObject> = msg_send![class!(CPListSection), alloc];
        let list_section: Retained<AnyObject> = msg_send![
            list_section,
            initWithItems: &*items,
            header: header_ptr,
            sectionIndexTitle: std::ptr::null::<NSString>()
        ];
        let () = msg_send![&*out, addObject: &*list_section];
    }
    (out, kept)
}

/// # Safety
/// Main thread; `row` is a CPListItem.
unsafe fn set_row_image(row: &AnyObject, path: &str) {
    if let Some(image) = file_image(path) {
        let () = msg_send![row, setImage: &*image];
    }
}

/// # Safety
/// Main thread.
unsafe fn image_array(images: &[Retained<AnyObject>]) -> Retained<AnyObject> {
    let array = mutable_array();
    for image in images {
        let () = msg_send![&*array, addObject: &**image];
    }
    array
}

/// A row of covers titled `title`: a cover opens or plays its item, the title opens `more`.
/// Covers not on disk yet show a symbol until `apply_images` swaps them in. iOS 26 and later
/// get `CPListImageRowItemRowElement`s (cover, title and artist, the current API); older
/// systems the plain image row (`initWithText:images:`, deprecated since iOS 26).
///
/// # Safety
/// Main thread.
#[allow(clippy::type_complexity)]
unsafe fn cover_row(
    title: &str,
    more: &str,
    items: &[Item],
) -> (
    Retained<AnyObject>,
    Vec<Retained<AnyObject>>,
    Option<Vec<Retained<AnyObject>>>,
) {
    // A global constant, not a class method: messaging the class for it raised an
    // Objective-C exception, which aborted the app when the first row was built.
    let max_images = CPMaximumNumberOfGridImages;
    let shown: Vec<&Item> = items.iter().take(max_images).collect();
    let images: Vec<Retained<AnyObject>> = shown
        .iter()
        .filter_map(|item| {
            item.image
                .as_deref()
                .and_then(|path| file_image(path))
                .or_else(|| symbol_image(item.icon.as_deref().unwrap_or_default()))
        })
        .collect();
    let row: Allocated<AnyObject> = msg_send![class!(CPListImageRowItem), alloc];
    let (row, elements): (Retained<AnyObject>, _) =
        match AnyClass::get(c"CPListImageRowItemRowElement") {
            Some(element_class) => {
                let elements: Vec<Retained<AnyObject>> = shown
                    .iter()
                    .zip(&images)
                    .map(|(item, image)| {
                        let subtitle = item.subtitle.as_deref().map(ns);
                        let subtitle_ptr: *const NSString = subtitle
                            .as_deref()
                            .map_or(std::ptr::null(), |s| s as *const NSString);
                        let element: Allocated<AnyObject> = msg_send![element_class, alloc];
                        msg_send![
                            element,
                            initWithImage: &**image,
                            title: &*ns(&item.title),
                            subtitle: subtitle_ptr
                        ]
                    })
                    .collect();
                let row: Retained<AnyObject> = msg_send![
                    row,
                    initWithText: &*ns(title),
                    elements: &*image_array(&elements),
                    allowsMultipleLines: Bool::NO
                ];
                (row, Some(elements))
            }
            None => {
                let row: Retained<AnyObject> = msg_send![
                    row,
                    initWithText: &*ns(title),
                    images: &*image_array(&images)
                ];
                (row, None)
            }
        };

    let targets: Vec<(String, String, bool)> = shown
        .iter()
        .map(|item| (item.node.clone(), item.title.clone(), item.browse))
        .collect();
    let on_image: RcBlock<dyn Fn(NonNull<AnyObject>, isize, NonNull<Block<dyn Fn()>>)> =
        RcBlock::new(
            move |_row: NonNull<AnyObject>, index: isize, done: NonNull<Block<dyn Fn()>>| {
                // SAFETY: CarPlay calls list handlers on the main thread.
                unsafe {
                    if let Some((node, title, browse)) = usize::try_from(index)
                        .ok()
                        .and_then(|index| targets.get(index))
                    {
                        if *browse {
                            open_list(node, title);
                        } else {
                            play(node);
                        }
                    }
                    done.as_ref().call(());
                }
            },
        );
    let () = msg_send![&*row, setListImageRowHandler: &*on_image];

    let more = more.to_string();
    let title = title.to_string();
    let on_title: RcBlock<dyn Fn(NonNull<AnyObject>, NonNull<Block<dyn Fn()>>)> = RcBlock::new(
        move |_row: NonNull<AnyObject>, done: NonNull<Block<dyn Fn()>>| {
            // SAFETY: as above.
            unsafe {
                open_list(&more, &title);
                done.as_ref().call(());
            }
        },
    );
    let () = msg_send![&*row, setHandler: &*on_title];
    (row, images, elements)
}

/// Covers downloaded after their list was shown.
///
/// # Safety
/// Main thread; rows in SHOWN are live CPListItems.
unsafe fn apply_images(updates: ImageUpdates) {
    SHOWN.with(|shown| {
        let mut shown = shown.borrow_mut();
        let Some((template, sections)) = shown.get_mut(&updates.request_id) else {
            crate::app_eprintln!(
                "[carplay] {} late covers for a list no longer shown",
                updates.images.len()
            );
            return;
        };
        crate::app_eprintln!("[carplay] late covers: {}", updates.images.len());
        let mut changed_cover_rows = Vec::new();
        for update in &updates.images {
            match sections.get_mut(update.section) {
                Some(ShownSection::Rows(rows)) => {
                    if let Some(row) = rows.get(update.row) {
                        set_row_image(row, &update.image);
                    }
                }
                Some(ShownSection::Covers {
                    images, elements, ..
                }) => {
                    if let (Some(slot), Some(image)) =
                        (images.get_mut(update.row), file_image(&update.image))
                    {
                        match elements.as_ref().and_then(|e| e.get(update.row)) {
                            // An element shows its new image itself.
                            Some(element) => {
                                let () = msg_send![&**element, setImage: &*image];
                            }
                            None => changed_cover_rows.push(update.section),
                        }
                        *slot = image;
                    }
                }
                None => {}
            }
        }
        changed_cover_rows.dedup();
        for index in changed_cover_rows {
            if let Some(ShownSection::Covers { row, images, .. }) = sections.get(index) {
                let () = msg_send![&**row, updateImages: &*image_array(images)];
            }
        }
        // A shown list kept its old pictures until it was opened again (car test 21.10.):
        // handing the template its own sections makes CarPlay redraw them.
        let current: Retained<AnyObject> = msg_send![&**template, sections];
        let () = msg_send![&**template, updateSections: &*current];
    });
}

/// # Safety
/// Main thread.
unsafe fn list_item(item: &Item) -> Retained<AnyObject> {
    let subtitle = item.subtitle.as_deref().map(ns);
    let subtitle_ptr: *const NSString = subtitle
        .as_deref()
        .map_or(std::ptr::null(), |s| s as *const NSString);
    let row: Allocated<AnyObject> = msg_send![class!(CPListItem), alloc];
    let row: Retained<AnyObject> = msg_send![
        row,
        initWithText: &*ns(&item.title),
        detailText: subtitle_ptr
    ];
    if item.browse {
        let () = msg_send![&*row, setAccessoryType: ACCESSORY_DISCLOSURE];
    }
    if let Some(path) = item.image.as_deref() {
        set_row_image(&row, path);
    } else if let Some(image) = item.icon.as_deref().and_then(|icon| symbol_image(icon)) {
        let () = msg_send![&*row, setImage: &*image];
    }
    let node = item.node.clone();
    let title = item.title.clone();
    let browse = item.browse;
    let on_select: RcBlock<dyn Fn(NonNull<AnyObject>, NonNull<Block<dyn Fn()>>)> = RcBlock::new(
        move |_row: NonNull<AnyObject>, done: NonNull<Block<dyn Fn()>>| {
            // SAFETY: CarPlay calls list handlers on the main thread.
            unsafe {
                if browse {
                    open_list(&node, &title);
                } else {
                    play(&node);
                }
                // CarPlay hands a valid completion block that must be called once.
                done.as_ref().call(());
            }
        },
    );
    let () = msg_send![&*row, setHandler: &*on_select];
    row
}

/// # Safety
/// Main thread.
unsafe fn open_list(node: &str, title: &str) {
    crate::app_eprintln!("[carplay] open {node}");
    let Some(controller) = INTERFACE_CONTROLLER.with(|slot| slot.borrow().clone()) else {
        return;
    };
    let stack = stack_templates(&controller);
    // The same list further down (album → artist → album): go back to it and refill it.
    let existing = OPENED.with(|opened| {
        let mut opened = opened.borrow_mut();
        opened.retain(|(_, list)| stack.iter().any(|shown| same(shown, list)));
        opened
            .iter()
            .find(|(opened_node, _)| opened_node == node)
            .and_then(|(_, list)| stack.iter().position(|shown| same(shown, list)))
    });
    if let Some(index) = existing {
        let list = stack[index].clone();
        show_on_stack(&controller, &list, &stack, Some(index));
        request_list(node, list);
        return;
    }
    let list = loading_list(title, "…");
    show_on_stack(&controller, &list, &stack, None);
    OPENED.with(|opened| opened.borrow_mut().push((node.to_string(), list.clone())));
    request_list(node, list);
}

/// # Safety
/// Main thread.
unsafe fn play(node: &str) {
    if let Some(app) = APP.get() {
        let _ = app.emit(
            "carplay:play",
            PlayRequest {
                node: node.to_string(),
            },
        );
    }
    let Some(controller) = INTERFACE_CONTROLLER.with(|slot| slot.borrow().clone()) else {
        return;
    };
    let now_playing: Option<Retained<AnyObject>> =
        msg_send![class!(CPNowPlayingTemplate), sharedTemplate];
    let Some(now_playing) = now_playing else {
        return;
    };
    // Already on the stack under the list just tapped (up next → a song): go back to it;
    // pushing the same template a second time raises.
    let stack = stack_templates(&controller);
    let existing = stack.iter().position(|shown| same(shown, &now_playing));
    show_on_stack(&controller, &now_playing, &stack, existing);
}

/// # Safety
/// Main thread.
unsafe fn leave_now_playing() {
    let Some(controller) = INTERFACE_CONTROLLER.with(|slot| slot.borrow().clone()) else {
        return;
    };
    let now_playing: Option<Retained<AnyObject>> =
        msg_send![class!(CPNowPlayingTemplate), sharedTemplate];
    let Some(now_playing) = now_playing else {
        return;
    };
    let stack = stack_templates(&controller);
    if stack.len() < 2 || !stack.last().is_some_and(|top| same(top, &now_playing)) {
        return;
    }
    crate::app_eprintln!("[carplay] nothing started: leaving now playing");
    STACK_BUSY.with(|busy| busy.set(true));
    let completion = stack_completion("pop", None);
    let () = msg_send![&*controller, popTemplateAnimated: Bool::YES, completion: &*completion];
}

fn send_command(action: &'static str) {
    crate::app_eprintln!("[carplay] command {action}");
    if let Some(app) = APP.get() {
        let _ = app.emit("carplay:command", CommandRequest { action });
    }
}

/// Up-next and album/artist buttons on CarPlay's now-playing screen, plus our own
/// shuffle / repeat / heart buttons.
///
/// # Safety
/// Main thread.
unsafe fn setup_now_playing() {
    let now_playing: *mut AnyObject = msg_send![class!(CPNowPlayingTemplate), sharedTemplate];
    let () = msg_send![now_playing, setUpNextButtonEnabled: Bool::YES];
    let () = msg_send![now_playing, setAlbumArtistButtonEnabled: Bool::YES];
    let registered = NOW_PLAYING_OBSERVER.with(|slot| slot.borrow().is_some());
    if !registered {
        let class = NowPlayingObserver::class();
        let protocol = ffi::objc_getProtocol(c"CPNowPlayingTemplateObserver".as_ptr());
        if !protocol.is_null() {
            ffi::class_addProtocol(class as *const AnyClass as *mut AnyClass, protocol);
        }
        let mtm = MainThreadMarker::new_unchecked();
        let observer: Retained<NowPlayingObserver> =
            msg_send![NowPlayingObserver::alloc(mtm), init];
        let () = msg_send![now_playing, addObserver: &*observer];
        NOW_PLAYING_OBSERVER.with(|slot| *slot.borrow_mut() = Some(observer));
    }
    // A new car connection starts with default buttons.
    BUTTONS_BUILT.with(|last| last.set(None));
    update_now_playing_buttons();
}

/// CarPlay only shows the state of its shuffle and repeat buttons while the app provides the
/// matching remote commands: enabled and with a target. Setting the current mode alone leaves
/// the buttons looking off. A press from elsewhere (not CarPlay's own buttons, which call their
/// handlers) is sent on as the same command.
///
/// # Safety
/// Main thread; `center` is the shared `MPRemoteCommandCenter`.
unsafe fn ensure_mode_commands(center: *mut AnyObject) {
    if MODE_COMMANDS_READY.with(|ready| ready.replace(true)) {
        return;
    }
    let shuffle_command: *mut AnyObject = msg_send![center, changeShuffleModeCommand];
    // The event names the mode wanted ("shuffle on" from Siri): toggling instead turned an
    // already shuffled queue off.
    let on_shuffle: RcBlock<dyn Fn(NonNull<AnyObject>) -> isize> =
        RcBlock::new(|event: NonNull<AnyObject>| {
            // SAFETY: an MPChangeShuffleModeCommandEvent; handlers run on the main thread.
            let wanted: isize = unsafe { msg_send![event.as_ref(), shuffleType] };
            press_mode(ModePress::Shuffle(wanted != SHUFFLE_OFF));
            COMMAND_SUCCESS
        });
    let _target: *mut AnyObject = msg_send![shuffle_command, addTargetWithHandler: &*on_shuffle];
    let () = msg_send![shuffle_command, setEnabled: Bool::YES];

    let repeat_command: *mut AnyObject = msg_send![center, changeRepeatModeCommand];
    let on_repeat: RcBlock<dyn Fn(NonNull<AnyObject>) -> isize> =
        RcBlock::new(|event: NonNull<AnyObject>| {
            // SAFETY: an MPChangeRepeatModeCommandEvent; handlers run on the main thread.
            let wanted: isize = unsafe { msg_send![event.as_ref(), repeatType] };
            press_mode(ModePress::Repeat(requested_repeat(wanted)));
            COMMAND_SUCCESS
        });
    let _target: *mut AnyObject = msg_send![repeat_command, addTargetWithHandler: &*on_repeat];
    let () = msg_send![repeat_command, setEnabled: Bool::YES];
}

/// Rebuilds the shuffle / repeat / heart buttons for the current state.
///
/// # Safety
/// Main thread.
unsafe fn update_now_playing_buttons() {
    let state = STATE.with(|slot| slot.borrow().clone());
    crate::app_eprintln!(
        "[carplay] state shuffle={} repeat={} starred={}",
        state.shuffle,
        state.repeat,
        state.starred
    );
    let built = (state.starred, state.infinite);
    if BUTTONS_BUILT.with(|last| last.replace(Some(built))) != Some(built) {
        rebuild_now_playing_buttons(state.starred, state.infinite);
    }

    apply_modes(state.shuffle, &state.repeat);
}

/// CarPlay draws the shuffle / repeat buttons from the remote command centre's modes.
///
/// # Safety
/// Main thread.
unsafe fn apply_modes(shuffle: bool, repeat: &str) {
    let center: *mut AnyObject = msg_send![class!(MPRemoteCommandCenter), sharedCommandCenter];
    ensure_mode_commands(center);
    let shuffle_command: *mut AnyObject = msg_send![center, changeShuffleModeCommand];
    let shuffle_type = if shuffle { SHUFFLE_ITEMS } else { SHUFFLE_OFF };
    let () = msg_send![shuffle_command, setCurrentShuffleType: shuffle_type];
    let repeat_command: *mut AnyObject = msg_send![center, changeRepeatModeCommand];
    let repeat_type = match repeat {
        "one" => REPEAT_ONE,
        "all" => REPEAT_ALL,
        _ => REPEAT_OFF,
    };
    let () = msg_send![repeat_command, setCurrentRepeatType: repeat_type];
}

/// The mode a repeat press leads to; the player cycles off → all → one → off.
fn next_repeat(repeat: &str) -> &'static str {
    match repeat {
        "off" | "" => "all",
        "all" => "one",
        _ => "off",
    }
}

/// The web layer's repeat mode for an `MPRepeatType`.
fn requested_repeat(repeat_type: isize) -> &'static str {
    match repeat_type {
        REPEAT_ONE => "one",
        REPEAT_ALL => "all",
        _ => "off",
    }
}

/// A shuffle or repeat press: CarPlay's own buttons toggle, remote commands (Siri, other
/// controls) name the mode they want.
#[derive(Clone, Copy)]
enum ModePress {
    ToggleShuffle,
    ToggleRepeat,
    Shuffle(bool),
    Repeat(&'static str),
}

/// A press on the shuffle or repeat button. CarPlay flips the button at once and then reads
/// the remote command centre, which still held the old mode until the web layer answered:
/// the button flashed on, off, on. Show the expected mode right away; the web layer's state
/// confirms it, and if it leaves the mode alone (an Orbit guest, say) the real one returns.
///
/// Main thread (CarPlay button and remote-command handlers).
fn press_mode(press: ModePress) {
    let state = STATE.with(|slot| slot.borrow().clone());
    let (shuffle, repeat, action) = match press {
        ModePress::ToggleShuffle => (!state.shuffle, state.repeat.as_str(), "shuffle"),
        ModePress::ToggleRepeat => (state.shuffle, next_repeat(&state.repeat), "repeat"),
        ModePress::Shuffle(on) => (
            on,
            state.repeat.as_str(),
            if on { "shuffle-on" } else { "shuffle-off" },
        ),
        ModePress::Repeat(mode) => (
            state.shuffle,
            mode,
            match mode {
                "one" => "repeat-one",
                "all" => "repeat-all",
                _ => "repeat-off",
            },
        ),
    };
    // SAFETY: the handlers run on the main thread.
    unsafe { apply_modes(shuffle, repeat) };
    send_command(action);
    if let Some(app) = APP.get() {
        let app = app.clone();
        std::thread::spawn(move || {
            std::thread::sleep(std::time::Duration::from_millis(1500));
            let _ = app.run_on_main_thread(|| {
                let state = STATE.with(|slot| slot.borrow().clone());
                // SAFETY: main thread.
                unsafe { apply_modes(state.shuffle, &state.repeat) };
            });
        });
    }
}

/// The shuffle / repeat / heart / ∞ buttons themselves; the heart and ∞ change with the state.
///
/// # Safety
/// Main thread.
unsafe fn rebuild_now_playing_buttons(starred: bool, infinite: bool) {
    let now_playing: *mut AnyObject = msg_send![class!(CPNowPlayingTemplate), sharedTemplate];
    let buttons = mutable_array();

    let on_shuffle: RcBlock<dyn Fn(NonNull<AnyObject>)> =
        RcBlock::new(|_button: NonNull<AnyObject>| press_mode(ModePress::ToggleShuffle));
    let shuffle: Allocated<AnyObject> = msg_send![class!(CPNowPlayingShuffleButton), alloc];
    let shuffle: Retained<AnyObject> = msg_send![shuffle, initWithHandler: &*on_shuffle];
    let () = msg_send![&*buttons, addObject: &*shuffle];

    let on_repeat: RcBlock<dyn Fn(NonNull<AnyObject>)> =
        RcBlock::new(|_button: NonNull<AnyObject>| press_mode(ModePress::ToggleRepeat));
    let repeat: Allocated<AnyObject> = msg_send![class!(CPNowPlayingRepeatButton), alloc];
    let repeat: Retained<AnyObject> = msg_send![repeat, initWithHandler: &*on_repeat];
    let () = msg_send![&*buttons, addObject: &*repeat];

    let heart_symbol = if starred { "heart.fill" } else { "heart" };
    let heart_image: *mut AnyObject =
        msg_send![class!(UIImage), systemImageNamed: &*ns(heart_symbol)];
    if !heart_image.is_null() {
        let on_heart: RcBlock<dyn Fn(NonNull<AnyObject>)> =
            RcBlock::new(|_button: NonNull<AnyObject>| send_command("star"));
        let heart: Allocated<AnyObject> = msg_send![class!(CPNowPlayingImageButton), alloc];
        let heart: Retained<AnyObject> =
            msg_send![heart, initWithImage: heart_image, handler: &*on_heart];
        let () = msg_send![&*buttons, addObject: &*heart];
    }

    let infinity_image: *mut AnyObject =
        msg_send![class!(UIImage), systemImageNamed: &*ns("infinity")];
    if !infinity_image.is_null() {
        let on_infinite: RcBlock<dyn Fn(NonNull<AnyObject>)> =
            RcBlock::new(|_button: NonNull<AnyObject>| send_command("infinite"));
        let button: Allocated<AnyObject> = msg_send![class!(CPNowPlayingImageButton), alloc];
        let button: Retained<AnyObject> =
            msg_send![button, initWithImage: infinity_image, handler: &*on_infinite];
        // Highlighted while the infinite queue is on.
        let () = msg_send![&*button, setSelected: Bool::new(infinite)];
        let () = msg_send![&*buttons, addObject: &*button];
    }
    let () = msg_send![now_playing, updateNowPlayingButtons: &*buttons];
}
