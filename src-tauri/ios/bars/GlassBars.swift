// ⚠️ iOS territory, app target only (`patch-gen.mjs`).
//
// The phone layout's tab bar and mini player, and the floating buttons of its pages and of the
// full-screen player, in the system's own Liquid Glass (iOS 26 and later), drawn over the web view. The web layer decides everything: what they show, when
// they fold and when they are hidden (`src/features/mobileShell/ios/nativeBars.ts`); a tap
// goes back there and runs the same code as a tap on the web bars. Rust carries both ways
// (`src-tauri/src/ios/bars.rs`).
//
// Public API only: the app goes through App Store review.

import UIKit

/// What the web layer sends (`bars:state`).
struct GlassBarsState: Decodable, Equatable {
    struct Tab: Decodable, Equatable {
        let id: String
        let label: String
    }

    struct Player: Decodable, Equatable {
        /// `next`, `hub` or nothing: the button behind play/pause.
        struct Extra: Decodable, Equatable {
            let kind: String
            let label: String
            let active: Bool
        }

        let title: String
        let subtitle: String
        let subtitleAccent: Bool
        let playing: Bool
        let radio: Bool
        /// File path, or a `data:` URL for covers that are not on disk.
        let cover: String?
        let openLabel: String
        let toggleLabel: String
        let extra: Extra?
    }

    /// A floating button (`nativeControls.ts`): the web one's place in the page, and its look.
    struct Control: Decodable, Equatable {
        enum Style: String, Decodable { case round, prominent, plain }

        let id: String
        let symbol: String
        let label: String
        let x: CGFloat
        let y: CGFloat
        let width: CGFloat
        let height: CGFloat
        let style: Style
        /// Buttons with the same name share one piece of glass.
        let group: String?
        let active: Bool
        let disabled: Bool

        var frame: CGRect { CGRect(x: x, y: y, width: width, height: height) }

        /// The same button of the next page: it stays on screen instead of blinking.
        func replaces(_ other: Control) -> Bool {
            symbol == other.symbol && frame == other.frame && style == other.style && group == other.group
        }
    }

    /// Rises with every state: one that arrives late is out of date.
    let order: Double
    let visible: Bool
    let folded: Bool
    /// A menu is open beside them: they stay, but every touch goes to the page, which closes it.
    let inert: Bool
    let dark: Bool
    /// `#rrggbb`
    let accent: String
    /// `#rrggbb`, for an icon on the accent colour.
    let onAccent: String
    /// `#rrggbb`, what glass looks like over the page.
    let surface: String
    /// The page's width: while the phone turns, places measured before do not fit.
    let width: CGFloat
    let controls: [Control]
    let tabs: [Tab]
    let active: String?
    /// Orbit: guests waiting for approval ("3"), or empty for a running session's plain dot.
    let badge: String?
    let badgeLabel: String?
    let player: Player?
}

/// Rust looks this class up at run time (`bars.rs`): the Rust library is also linked on its
/// own, without the app's Swift code.
@objc(PsysonicGlassBars)
final class PsysonicGlassBars: NSObject {
    // Called from any thread. Through the main queue and not through Tauri's event loop: that
    // one stands still while the page scrolls, which is when the bars fold.

    /// Shows `json`, then answers what is now on screen; the web layer hides its own only then.
    @objc(apply:) static func apply(_ json: String) {
        DispatchQueue.main.async {
            guard let shown = show(json) else { return }
            let tabs = shown.tabs.map { "\($0)" }.joined(separator: ",")
            shown.controls.joined(separator: ",").withCString { controls in
                tabs.withCString { psysonic_bars_shown(shown.bars, controls, $0) }
            }
        }
    }

    @objc static func setProgress(_ progress: Double) {
        guard #available(iOS 26.0, *) else { return }
        DispatchQueue.main.async { GlassBarsView.current?.player.progress = progress }
    }

    /// The page is gone (a reload): nobody would answer a tap.
    @objc static func hide() {
        DispatchQueue.main.async {
            newest = 0
            remove()
        }
    }

    @MainActor private static var newest = 0.0

    /// `nil` for a state that a newer one has overtaken.
    @MainActor
    private static func show(_ json: String) -> (bars: Bool, controls: [String], tabs: [CGFloat])? {
        guard #available(iOS 26.0, *) else { return (false, [], []) }
        let windows = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.flatMap(\.windows)
        guard let state = try? JSONDecoder().decode(GlassBarsState.self, from: Data(json.utf8)),
              let host = windows.lazy.compactMap({ $0.rootViewController?.view }).first
        else {
            remove()
            return (false, [], [])
        }
        guard state.order > newest else { return nil }
        newest = state.order
        let view = GlassBarsView.attached(to: host)
        return (view.show(state), view.controls.show(state, pageWidth: view.bounds.width), view.tabPlaces)
    }

    @MainActor
    private static func remove() {
        guard #available(iOS 26.0, *) else { return }
        GlassBarsView.current?.removeFromSuperview()
        GlassBarsView.current = nil
    }

    static func send(_ action: String) {
        action.withCString { psysonic_bars_action($0) }
    }
}

/// The symbols of the tabs and the floating buttons, all in one weight.
@available(iOS 26.0, *)
@MainActor
enum GlassSymbol {
    /// Finer than the system's own tab symbols; `.light` gets lost over covers. One step heavier
    /// with the system's Bold Text.
    static var weight: UIImage.SymbolWeight { UIAccessibility.isBoldTextEnabled ? .medium : .regular }

    static func image(_ name: String, size: CGFloat) -> UIImage? {
        UIImage(systemName: name, withConfiguration: UIImage.SymbolConfiguration(pointSize: size, weight: weight, scale: .medium))
    }
}

/// The transparent layer over the web view. Only the bars and the buttons take touches.
@available(iOS 26.0, *)
@MainActor
final class GlassBarsView: UIView, UITabBarDelegate {
    static weak var current: GlassBarsView?

    static func attached(to host: UIView) -> GlassBarsView {
        if let current, current.superview === host {
            host.bringSubviewToFront(current)
            return current
        }
        current?.removeFromSuperview()
        let view = GlassBarsView(frame: host.bounds)
        view.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        host.addSubview(view)
        current = view
        return view
    }

    // The same measures as the web bars (`mobile-ios.css`), so page spacers fit both.
    private enum Metric {
        static let inset: CGFloat = 21
        static let gap: CGFloat = 8
        static let tabs: CGFloat = 60
        static let bar: CGFloat = 50
    }

    /// Outlines, also for the current tab: the accent and the system's capsule mark it. The point
    /// sizes even out what the symbols fill of theirs.
    private static let symbols: [String: (name: String, size: CGFloat)] = [
        "mainstage": ("opticaldisc", 21),
        "library": ("books.vertical", 19.5),
        "orbit": ("atom", 20),
        "playlists": ("music.note.list", 20.5),
        "search": ("magnifyingglass", 21),
    ]

    private static func symbol(_ tab: String) -> UIImage? {
        let symbol = symbols[tab] ?? ("circle", 21)
        return GlassSymbol.image(symbol.name, size: symbol.size)
    }

    /// Orbit's symbol while a session runs: a small dot at its upper right. The system's badge
    /// without a number is a disc of a third of the symbol, lying on it. Part of the picture, so
    /// it moves with the symbol; that takes fixed colours instead of the bar's tint.
    private static func liveOrbit(_ color: UIColor, dot: UIColor) -> UIImage? {
        guard let symbol = symbol("orbit")?.withTintColor(color, renderingMode: .alwaysOriginal) else { return nil }
        let diameter: CGFloat = 6.5
        // The same margin on both sides: the symbol stays in the middle of its tab.
        let margin = CGSize(width: diameter - 1, height: 2)
        let size = CGSize(width: symbol.size.width + 2 * margin.width, height: symbol.size.height + 2 * margin.height)
        return UIGraphicsImageRenderer(size: size).image { _ in
            symbol.draw(at: CGPoint(x: margin.width, y: margin.height))
            dot.setFill()
            UIBezierPath(ovalIn: CGRect(x: size.width - diameter, y: 0, width: diameter, height: diameter)).fill()
        }.withRenderingMode(.alwaysOriginal)
    }

    /// Its glass shapes flow into each other when they come close (folding).
    private let container: UIVisualEffectView = {
        let effect = UIGlassContainerEffect()
        effect.spacing = 6
        return UIVisualEffectView(effect: effect)
    }()
    private let tabBar = UITabBar()
    private let foldedTab = FoldedTabView()
    let player = GlassPlayerView()
    let controls = GlassControlsView()

    private var state: GlassBarsState?
    private var shown = false
    private var keyboardUp = false

    override init(frame: CGRect) {
        super.init(frame: frame)
        backgroundColor = .clear
        for bar in bars { bar.alpha = 0 }
        container.contentView.addSubview(foldedTab)
        container.contentView.addSubview(player)
        addSubview(container)
        tabBar.delegate = self
        addSubview(tabBar)
        addSubview(controls)

        let center = NotificationCenter.default
        center.addObserver(self, selector: #selector(keyboardShows), name: UIResponder.keyboardWillShowNotification, object: nil)
        center.addObserver(self, selector: #selector(keyboardHides), name: UIResponder.keyboardWillHideNotification, object: nil)
        center.addObserver(self, selector: #selector(boldTextChanged), name: UIAccessibility.boldTextStatusDidChangeNotification, object: nil)
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) { fatalError("not from a nib") }

    @objc private func boldTextChanged() {
        guard let current = state else { return }
        state = nil
        _ = show(current)
        _ = controls.show(current, pageWidth: bounds.width)
    }

    /// What comes and goes as the bars; the buttons do so on their own.
    private var bars: [UIView] { [container, tabBar] }

    // MARK: State

    func show(_ next: GlassBarsState) -> Bool {
        let last = state
        state = next
        overrideUserInterfaceStyle = next.dark ? .dark : .light
        accessibilityElementsHidden = next.inert
        let accent = UIColor(hex: next.accent) ?? .tintColor
        tintColor = accent
        tabBar.tintColor = accent

        if last?.tabs != next.tabs {
            tabBar.items = next.tabs.enumerated().map { index, tab in
                UITabBarItem(title: tab.label, image: Self.symbol(tab.id), tag: index)
            }
        }
        if let index = next.tabs.firstIndex(where: { $0.id == "orbit" }), let item = tabBar.items?[index] {
            let live = next.badge == ""
            item.badgeColor = accent
            item.badgeValue = live ? nil : next.badge
            item.accessibilityValue = next.badgeLabel
            if last?.tabs != next.tabs || last?.badge != next.badge || last?.accent != next.accent || last?.dark != next.dark {
                item.image = live ? Self.liveOrbit(next.dark ? .white : .black, dot: accent) : Self.symbol("orbit")
                item.selectedImage = live ? Self.liveOrbit(accent, dot: accent) : nil
            }
        }
        selectActiveTab()

        if let current = next.tabs.first(where: { $0.id == next.active }) ?? next.tabs.first {
            let live = current.id == "orbit" && next.badge == ""
            foldedTab.show(
                image: live ? Self.liveOrbit(accent, dot: accent) : Self.symbol(current.id),
                label: current.label, value: current.id == "orbit" ? next.badgeLabel : nil, tab: current.id, accent: accent
            )
        }
        if let content = next.player { player.show(content, accent: accent, surface: UIColor(hex: next.surface)) }

        let animated = shown && last != nil
        arrange(animated: animated, folding: animated && last?.folded != next.folded)
        updateVisibility()
        // Also behind the keyboard: they come back with it gone, without a new state.
        return next.visible
    }

    /// Search and pages outside the tabs never stay selected.
    private func selectActiveTab() {
        guard let state else { return }
        let index = state.tabs.firstIndex { $0.id == state.active }
        tabBar.selectedItem = index.flatMap { tabBar.items?[$0] }
    }

    /// Left edge and width of each tab. The system gives long names more room, so the web bar asks:
    /// it takes over for a moment under sheets, and its search button lies under ours.
    var tabPlaces: [CGFloat] {
        tabBar.layoutIfNeeded()
        let frames = (tabBar.items ?? []).compactMap { $0.frame(in: self) }
        return frames.count == tabBar.items?.count ? frames.flatMap { [$0.minX, $0.width] } : []
    }

    private func updateVisibility() {
        let show = (state?.visible ?? false) && !keyboardUp
        guard show != shown else { return }
        shown = show
        exposeElements()
        UIView.animate(withDuration: show ? 0.12 : 0.15, delay: 0, options: [.beginFromCurrentState]) {
            for bar in self.bars { bar.alpha = show ? 1 : 0 }
            self.tabBar.alpha = show && !self.folded ? 1 : 0
        }
    }

    @objc private func keyboardShows() { keyboardUp = true; updateVisibility() }
    @objc private func keyboardHides() { keyboardUp = false; updateVisibility() }

    // MARK: Layout

    override func layoutSubviews() {
        super.layoutSubviews()
        container.frame = bounds
        controls.frame = bounds
        controls.fit(pageWidth: bounds.width)
        arrange(animated: false, folding: false)
    }

    override func safeAreaInsetsDidChange() {
        super.safeAreaInsetsDidChange()
        setNeedsLayout()
    }

    private func arrange(animated: Bool, folding: Bool) {
        guard state != nil else { return }
        let folded = folded
        let bottom = bounds.height - max(12, safeAreaInsets.bottom - 13)
        let width = bounds.width - 2 * Metric.inset

        let changes = {
            self.tabBar.frame = CGRect(x: 0, y: bottom - Metric.tabs, width: self.bounds.width, height: self.bounds.height - bottom + Metric.tabs)
            self.tabBar.alpha = folded || !self.shown ? 0 : 1
            self.foldedTab.frame = CGRect(x: Metric.inset, y: bottom - Metric.bar, width: Metric.bar, height: Metric.bar)
            self.foldedTab.isShown = folded
            let left = folded ? Metric.inset + Metric.bar + Metric.gap : Metric.inset
            let playerBottom = folded ? bottom : bottom - Metric.tabs - Metric.gap
            self.player.frame = CGRect(x: left, y: playerBottom - Metric.bar, width: width - (left - Metric.inset), height: Metric.bar)
            self.player.layoutIfNeeded()
        }
        player.isHidden = state?.player == nil
        tabBar.isUserInteractionEnabled = !folded
        foldedTab.isUserInteractionEnabled = folded
        exposeElements()

        if animated && folding && !UIAccessibility.isReduceMotionEnabled {
            UIView.animate(springDuration: 0.42, bounce: 0.14, options: [.beginFromCurrentState, .allowUserInteraction], animations: changes)
        } else if !animated || folding {
            UIView.performWithoutAnimation(changes)
        }
    }

    /// What VoiceOver reads, in this order; it is told when folding moves or swaps them.
    private func exposeElements() {
        let playing = player.isHidden ? [] : player.elements
        let bars: [UIView] = !shown ? [] : folded ? [foldedTab.button] + playing : playing + [tabBar]
        let elements = [controls] + bars
        guard elements != accessibilityElements as? [UIView] else { return }
        accessibilityElements = elements
        UIAccessibility.post(notification: .layoutChanged, argument: nil)
    }

    private var folded: Bool { state.map { $0.folded && $0.player != nil } ?? false }

    // MARK: Touches

    /// Everything beside the bars belongs to the page below.
    override func hitTest(_ point: CGPoint, with event: UIEvent?) -> UIView? {
        if state?.inert == true { return nil }
        if let button = controls.button(at: convert(point, to: controls)) { return button }
        guard shown else { return nil }
        for bar in [player, foldedTab] as [UIView] where !bar.isHidden && bar.isUserInteractionEnabled {
            let inside = convert(point, to: bar)
            if bar.bounds.contains(inside) { return bar.hitTest(inside, with: event) ?? bar }
        }
        if tabBar.isUserInteractionEnabled {
            let area = CGRect(x: Metric.inset, y: tabBar.frame.minY, width: bounds.width - 2 * Metric.inset, height: Metric.tabs)
            if area.contains(point), !isSearch(point) {
                return tabBar.hitTest(convert(point, to: tabBar), with: event)
            }
        }
        return nil
    }

    /// A touch on Search goes through to the web bar's own search button, which lies under it: the
    /// web view only raises the keyboard for a field that a touch of its own has focused.
    /// VoiceOver activates the item itself (`didSelect`).
    private func isSearch(_ point: CGPoint) -> Bool {
        guard state?.tabs.last?.id == "search", let items = tabBar.items, items.count > 1,
              let search = items[items.count - 1].frame(in: self),
              let neighbour = items[items.count - 2].frame(in: self)
        else { return false }
        return point.x > (search.midX + neighbour.midX) / 2
    }

    func tabBar(_ tabBar: UITabBar, didSelect item: UITabBarItem) {
        guard let state, state.tabs.indices.contains(item.tag) else { return }
        let id = state.tabs[item.tag].id
        PsysonicGlassBars.send("tab:\(id)")
        // The page answers with a new state; when it stays where it is (search, a page that
        // did not open), the selection goes back.
        DispatchQueue.main.asyncAfter(deadline: .now() + (id == "search" ? 0.05 : 0.7)) { [weak self] in
            self?.selectActiveTab()
        }
    }
}

/// The floating buttons, each where the page has its own.
@available(iOS 26.0, *)
@MainActor
final class GlassControlsView: UIVisualEffectView {
    private var buttons: [String: GlassControlButton] = [:]
    private var groups: [String: UIVisualEffectView] = [:]
    private var pageWidth: CGFloat = 0

    init() {
        // Less than the gap between neighbours: they only flow together when one swells.
        let effect = UIGlassContainerEffect()
        effect.spacing = 6
        super.init(effect: effect)
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) { fatalError("not from a nib") }

    /// Returns the ids of the buttons on screen.
    func show(_ state: GlassBarsState, pageWidth width: CGFloat) -> [String] {
        let accent = UIColor(hex: state.accent) ?? .tintColor
        let onAccent = UIColor(hex: state.onAccent) ?? .white
        pageWidth = state.width
        fit(pageWidth: width)

        UIView.performWithoutAnimation {
            var left = buttons.filter { id, _ in !state.controls.contains { $0.id == id } }
            var next: [String: GlassControlButton] = [:]
            for control in state.controls {
                let twin = left.first { control.replaces($0.value.control) }?.key
                let button = buttons[control.id] ?? twin.flatMap { left.removeValue(forKey: $0) } ?? GlassControlButton(control)
                button.show(control, accent: accent, onAccent: onAccent)
                next[control.id] = button
            }
            for button in left.values { button.removeFromSuperview() }
            buttons = next
            arrange(state.controls)
        }
        contentView.accessibilityElements = state.controls.compactMap { buttons[$0.id] }
        return isHidden ? [] : state.controls.map(\.id)
    }

    /// The places belong to a page of another width until the page has turned too.
    func fit(pageWidth width: CGFloat) {
        isHidden = abs(pageWidth - width) > 1
    }

    private func arrange(_ controls: [GlassBarsState.Control]) {
        let names = Set(controls.compactMap(\.group))
        for (name, glass) in groups where !names.contains(name) {
            glass.removeFromSuperview()
            groups[name] = nil
        }
        for name in names {
            let frame = controls.filter { $0.group == name }.map(\.frame).reduce(CGRect.null) { $0.union($1) }
            let glass = groups[name] ?? Self.glass()
            groups[name] = glass
            glass.frame = frame
            if glass.superview !== contentView { contentView.addSubview(glass) }
        }
        for control in controls {
            guard let button = buttons[control.id] else { continue }
            let parent = control.group.flatMap { groups[$0] }
            let host = parent?.contentView ?? contentView
            if button.superview !== host { host.addSubview(button) }
            button.frame = control.frame.offsetBy(dx: -(parent?.frame.minX ?? 0), dy: -(parent?.frame.minY ?? 0))
        }
    }

    private static func glass() -> UIVisualEffectView {
        let effect = UIGlassEffect(style: .regular)
        effect.isInteractive = true
        let view = UIVisualEffectView(effect: effect)
        view.cornerConfiguration = .capsule()
        return view
    }

    /// Beside its buttons, the glass leaves the touch to the page.
    func button(at point: CGPoint) -> UIView? {
        guard !isHidden else { return nil }
        return buttons.values.first { $0.isEnabled && $0.bounds.contains(convert(point, to: $0)) }
    }
}

@available(iOS 26.0, *)
@MainActor
private final class GlassControlButton: UIButton {
    private(set) var control: GlassBarsState.Control
    private var colors: [UIColor] = []
    private var weight: UIImage.SymbolWeight?

    init(_ control: GlassBarsState.Control) {
        self.control = control
        super.init(frame: control.frame)
        // The web button also hears the finger come and go: a long press on play is its own.
        addAction(UIAction { [weak self] _ in self?.send("down") }, for: .touchDown)
        addAction(UIAction { [weak self] _ in self?.send("up") }, for: [.touchUpInside, .touchUpOutside, .touchCancel])
        addAction(UIAction { [weak self] _ in self?.send("tap") }, for: .primaryActionTriggered)
        let pull = UISwipeGestureRecognizer(target: self, action: #selector(pulledDown))
        pull.direction = .down
        addGestureRecognizer(pull)
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) { fatalError("not from a nib") }

    private func send(_ step: String) { PsysonicGlassBars.send("control:\(step):\(control.id)") }

    @objc private func pulledDown() { PsysonicGlassBars.send("control:swipe") }

    func show(_ next: GlassBarsState.Control, accent: UIColor, onAccent: UIColor) {
        let same = configuration != nil && next.replaces(control) && next.active == control.active
            && next.disabled == control.disabled && colors == [accent, onAccent] && weight == GlassSymbol.weight
        control = next
        colors = [accent, onAccent]
        weight = GlassSymbol.weight
        accessibilityLabel = next.label
        accessibilityTraits = next.active ? [.button, .selected] : .button
        guard !same else { return }

        var look: UIButton.Configuration
        switch next.style {
        case .round: look = .glass()
        case .plain: look = .plain()
        case .prominent:
            look = .prominentGlass()
            look.baseBackgroundColor = accent
        }
        look.cornerStyle = .capsule
        look.contentInsets = .zero
        if next.style == .prominent {
            // This glass picks white by itself, too faint on a light accent.
            look.image = UIImage(systemName: next.symbol, withConfiguration: UIImage.SymbolConfiguration(pointSize: 26, weight: .medium))?
                .withTintColor(onAccent, renderingMode: .alwaysOriginal)
        } else {
            look.image = GlassSymbol.image(next.symbol, size: 20)
        }
        look.baseForegroundColor = next.active ? accent : .label
        configuration = look
        tintColor = next.style == .prominent || next.active ? accent : .label
        isEnabled = !next.disabled
    }
}

/// Folded: the current tab alone in a circle. A tap brings the tabs back.
@available(iOS 26.0, *)
@MainActor
private final class FoldedTabView: UIVisualEffectView {
    let button = UIButton(type: .system)
    private var tab = ""

    var isShown = false {
        didSet {
            effect = isShown ? Self.glass() : nil
            button.alpha = isShown ? 1 : 0
        }
    }

    private static func glass() -> UIGlassEffect {
        let glass = UIGlassEffect(style: .regular)
        glass.isInteractive = true
        return glass
    }

    init() {
        super.init(effect: nil)
        cornerConfiguration = .capsule()
        button.alpha = 0
        button.addAction(UIAction { [weak self] _ in
            guard let self else { return }
            PsysonicGlassBars.send("tab:\(tab)")
        }, for: .touchUpInside)
        contentView.addSubview(button)
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) { fatalError("not from a nib") }

    func show(image: UIImage?, label: String, value: String?, tab: String, accent: UIColor) {
        self.tab = tab
        button.setImage(image, for: .normal)
        button.tintColor = accent
        button.accessibilityLabel = label
        button.accessibilityValue = value
    }

    override func layoutSubviews() {
        super.layoutSubviews()
        button.frame = contentView.bounds
    }
}

/// The mini player: cover, title and artist open the player (also a swipe up), then
/// play/pause and the button behind it.
@available(iOS 26.0, *)
@MainActor
final class GlassPlayerView: UIVisualEffectView, UIGestureRecognizerDelegate {
    private let open = UIControl()
    private let cover = CoverView()
    private let title = UILabel()
    private let subtitle = UILabel()
    private let toggle = UIButton(type: .system)
    private let extra = UIButton(type: .system)
    private let track = UIView()
    private let bar = UIView()
    private var content: GlassBarsState.Player?
    private var loadedCover: String?
    private var tinted: UIColor?

    /// For VoiceOver, in reading order.
    var elements: [UIView] { extra.isHidden ? [open, toggle] : [open, toggle, extra] }

    var progress: Double = 0 {
        didSet { layoutProgress() }
    }

    init() {
        super.init(effect: nil)
        cornerConfiguration = .capsule()

        title.font = .systemFont(ofSize: 15, weight: .semibold)
        title.textColor = .label
        subtitle.font = .systemFont(ofSize: 12.5)
        for view in [cover, title, subtitle] {
            view.isUserInteractionEnabled = false
            open.addSubview(view)
        }
        open.isAccessibilityElement = true
        open.accessibilityTraits = .button
        open.addAction(UIAction { _ in PsysonicGlassBars.send("player:open") }, for: .touchUpInside)
        toggle.addAction(UIAction { _ in PsysonicGlassBars.send("player:toggle") }, for: .touchUpInside)
        extra.addAction(UIAction { [weak self] _ in
            guard let kind = self?.content?.extra?.kind else { return }
            PsysonicGlassBars.send("player:\(kind)")
        }, for: .touchUpInside)
        toggle.tintColor = .label
        track.backgroundColor = .quaternaryLabel
        track.layer.cornerRadius = 1
        track.clipsToBounds = true
        track.isUserInteractionEnabled = false
        track.addSubview(bar)
        for view in [open, toggle, extra, track] { contentView.addSubview(view) }

        let swipe = UISwipeGestureRecognizer(target: self, action: #selector(swipedUp))
        swipe.direction = .up
        addGestureRecognizer(swipe)
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) { fatalError("not from a nib") }

    /// Between the title and the system's secondary label, which is too faint on glass over a
    /// bright cover (about 3:1; text of this size needs 4.5:1).
    private static let secondary = UIColor { traits in
        traits.userInterfaceStyle == .dark ? UIColor(white: 1, alpha: 0.85) : UIColor(white: 0, alpha: 0.75)
    }

    @objc private func swipedUp() { PsysonicGlassBars.send("player:open") }

    /// Covers shine through the glass until even its title gets faint. Tinted with the colour the
    /// glass has over the bare page, it stays the same there and tames what differs.
    private func tint(_ color: UIColor?) {
        guard effect == nil || color != tinted else { return }
        tinted = color
        let glass = UIGlassEffect(style: .regular)
        glass.isInteractive = true
        glass.tintColor = color?.withAlphaComponent(0.8)
        effect = glass
    }

    func show(_ next: GlassBarsState.Player, accent: UIColor, surface: UIColor?) {
        tint(surface)
        content = next
        title.text = next.title
        subtitle.text = next.subtitle
        subtitle.textColor = next.subtitleAccent ? accent : Self.secondary
        bar.backgroundColor = accent
        open.accessibilityLabel = next.openLabel
        open.accessibilityValue = next.subtitle
        toggle.setImage(Self.icon(next.playing ? "pause.fill" : "play.fill", 20), for: .normal)
        toggle.accessibilityLabel = next.toggleLabel
        extra.isHidden = next.extra == nil
        if let button = next.extra {
            extra.setImage(Self.icon(button.kind == "hub" ? "hifispeaker.and.homepod" : "forward.fill", 18), for: .normal)
            extra.tintColor = button.active ? accent : .label
            extra.accessibilityLabel = button.label
        }
        showCover(next)
        setNeedsLayout()
    }

    private static func icon(_ name: String, _ size: CGFloat) -> UIImage? {
        UIImage(systemName: name, withConfiguration: UIImage.SymbolConfiguration(pointSize: size, weight: .medium))
    }

    private func showCover(_ next: GlassBarsState.Player) {
        guard let source = next.cover else {
            loadedCover = nil
            cover.show(symbol: next.radio ? "dot.radiowaves.left.and.right" : "music.note")
            return
        }
        guard source != loadedCover else { return }
        loadedCover = source
        Task.detached(priority: .userInitiated) {
            let image = Self.load(source)
            await MainActor.run { [weak self] in
                guard let self, self.loadedCover == source else { return }
                guard let image else { self.loadedCover = nil; return }
                self.cover.show(picture: image)
            }
        }
    }

    private nonisolated static func load(_ source: String) -> UIImage? {
        if source.hasPrefix("data:") {
            guard let comma = source.firstIndex(of: ","),
                  let data = Data(base64Encoded: String(source[source.index(after: comma)...]))
            else { return nil }
            return UIImage(data: data)
        }
        return UIImage(contentsOfFile: source)?.preparingThumbnail(of: CGSize(width: 102, height: 102))
    }

    override func layoutSubviews() {
        super.layoutSubviews()
        let size = contentView.bounds.size
        guard size.width > 0 else { return }
        let button: CGFloat = 44
        var right = size.width - 6
        if !extra.isHidden {
            right -= button
            extra.frame = CGRect(x: right, y: (size.height - button) / 2, width: button, height: button)
        }
        right -= button
        toggle.frame = CGRect(x: right, y: (size.height - button) / 2, width: button, height: button)
        open.frame = CGRect(x: 0, y: 0, width: right, height: size.height)
        cover.frame = CGRect(x: 12, y: (size.height - 34) / 2, width: 34, height: 34)
        let textWidth = max(0, right - 56 - 4)
        title.frame = CGRect(x: 56, y: 7, width: textWidth, height: 19)
        subtitle.frame = CGRect(x: 56, y: 26, width: textWidth, height: 16)
        track.frame = CGRect(x: 25, y: size.height - 3, width: max(0, size.width - 50), height: 2)
        layoutProgress()
    }

    private func layoutProgress() {
        bar.frame = CGRect(x: 0, y: 0, width: track.bounds.width * min(1, max(0, progress)), height: 2)
    }
}

/// The cover, or a symbol in its place. Glass draws every image view on it as a symbol in one
/// colour, so the picture is the content of a plain layer.
@available(iOS 26.0, *)
@MainActor
private final class CoverView: UIView {
    private let symbol = UIImageView()

    init() {
        super.init(frame: .zero)
        layer.cornerRadius = 8
        layer.cornerCurve = .continuous
        layer.masksToBounds = true
        layer.contentsGravity = .resizeAspectFill
        symbol.contentMode = .center
        symbol.tintColor = .secondaryLabel
        symbol.preferredSymbolConfiguration = UIImage.SymbolConfiguration(pointSize: 16)
        symbol.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        addSubview(symbol)
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) { fatalError("not from a nib") }

    func show(symbol name: String) {
        layer.contents = nil
        symbol.image = UIImage(systemName: name)
        backgroundColor = .quaternarySystemFill
    }

    func show(picture: UIImage) {
        symbol.image = nil
        backgroundColor = .clear
        layer.contents = picture.cgImage
    }
}

private extension UIColor {
    convenience init?(hex: String) {
        guard hex.count == 7, hex.hasPrefix("#"), let value = UInt32(hex.dropFirst(), radix: 16) else { return nil }
        self.init(
            red: CGFloat((value >> 16) & 0xff) / 255,
            green: CGFloat((value >> 8) & 0xff) / 255,
            blue: CGFloat(value & 0xff) / 255,
            alpha: 1
        )
    }
}
