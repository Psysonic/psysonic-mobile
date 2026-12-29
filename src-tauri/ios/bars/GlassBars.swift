// ⚠️ iOS territory, app target only (`patch-gen.mjs`).
//
// The phone layout's tab bar and mini player in the system's own Liquid Glass (iOS 26 and
// later), drawn over the web view. The web layer decides everything: what they show, when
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

    let visible: Bool
    let folded: Bool
    let dark: Bool
    /// `#rrggbb`
    let accent: String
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

    /// Shows `json`, then answers whether the bars are now on screen; the web layer hides its
    /// own only then.
    @objc(apply:) static func apply(_ json: String) {
        DispatchQueue.main.async { psysonic_bars_shown(show(json)) }
    }

    @objc static func setProgress(_ progress: Double) {
        guard #available(iOS 26.0, *) else { return }
        DispatchQueue.main.async { GlassBarsView.current?.player.progress = progress }
    }

    /// The page is gone (a reload): nobody would answer a tap.
    @objc static func hide() {
        DispatchQueue.main.async { remove() }
    }

    @MainActor
    private static func show(_ json: String) -> Bool {
        guard #available(iOS 26.0, *) else { return false }
        let windows = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.flatMap(\.windows)
        guard let state = try? JSONDecoder().decode(GlassBarsState.self, from: Data(json.utf8)),
              let host = windows.lazy.compactMap({ $0.rootViewController?.view }).first
        else {
            remove()
            return false
        }
        return GlassBarsView.attached(to: host).show(state)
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

/// The transparent layer over the web view. Only the bars take touches.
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

    private static let symbols: [String: (String, String)] = [
        "mainstage": ("opticaldisc", "opticaldisc.fill"),
        "library": ("books.vertical", "books.vertical.fill"),
        "orbit": ("atom", "atom"),
        "playlists": ("music.note.list", "music.note.list"),
        "search": ("magnifyingglass", "magnifyingglass"),
    ]

    /// Its glass shapes flow into each other when they come close (folding).
    private let container: UIVisualEffectView = {
        let effect = UIGlassContainerEffect()
        effect.spacing = 6
        return UIVisualEffectView(effect: effect)
    }()
    private let tabBar = UITabBar()
    private let foldedTab = FoldedTabView()
    let player = GlassPlayerView()

    private var state: GlassBarsState?
    private var shown = false
    private var keyboardUp = false

    override init(frame: CGRect) {
        super.init(frame: frame)
        backgroundColor = .clear
        alpha = 0
        container.contentView.addSubview(foldedTab)
        container.contentView.addSubview(player)
        addSubview(container)
        tabBar.delegate = self
        addSubview(tabBar)

        let center = NotificationCenter.default
        center.addObserver(self, selector: #selector(keyboardShows), name: UIResponder.keyboardWillShowNotification, object: nil)
        center.addObserver(self, selector: #selector(keyboardHides), name: UIResponder.keyboardWillHideNotification, object: nil)
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) { fatalError("not from a nib") }

    // MARK: State

    func show(_ next: GlassBarsState) -> Bool {
        let last = state
        state = next
        overrideUserInterfaceStyle = next.dark ? .dark : .light
        let accent = UIColor(hex: next.accent) ?? .tintColor
        tintColor = accent
        tabBar.tintColor = accent

        if last?.tabs != next.tabs {
            tabBar.items = next.tabs.enumerated().map { index, tab in
                let (plain, selected) = Self.symbols[tab.id] ?? ("circle", "circle.fill")
                return UITabBarItem(title: tab.label, image: UIImage(systemName: plain), selectedImage: UIImage(systemName: selected)).tagged(index)
            }
        }
        if let index = next.tabs.firstIndex(where: { $0.id == "orbit" }), let item = tabBar.items?[index] {
            item.badgeColor = accent
            item.badgeValue = next.badge
            item.accessibilityValue = next.badgeLabel
        }
        selectActiveTab()

        if let current = next.tabs.first(where: { $0.id == next.active }) ?? next.tabs.first {
            foldedTab.show(symbol: (Self.symbols[current.id] ?? ("circle", "circle")).1, label: current.label, tab: current.id, accent: accent)
        }
        if let content = next.player { player.show(content, accent: accent) }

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

    private func updateVisibility() {
        let show = (state?.visible ?? false) && !keyboardUp
        guard show != shown else { return }
        shown = show
        accessibilityElementsHidden = !show
        isUserInteractionEnabled = show
        UIView.animate(withDuration: show ? 0.12 : 0.15, delay: 0, options: [.beginFromCurrentState]) {
            self.alpha = show ? 1 : 0
        }
    }

    @objc private func keyboardShows() { keyboardUp = true; updateVisibility() }
    @objc private func keyboardHides() { keyboardUp = false; updateVisibility() }

    // MARK: Layout

    override func layoutSubviews() {
        super.layoutSubviews()
        container.frame = bounds
        arrange(animated: false, folding: false)
    }

    override func safeAreaInsetsDidChange() {
        super.safeAreaInsetsDidChange()
        setNeedsLayout()
    }

    private func arrange(animated: Bool, folding: Bool) {
        guard let state else { return }
        let folded = state.folded && state.player != nil
        let bottom = bounds.height - max(12, safeAreaInsets.bottom - 13)
        let width = bounds.width - 2 * Metric.inset

        let changes = {
            self.tabBar.frame = CGRect(x: 0, y: bottom - Metric.tabs, width: self.bounds.width, height: self.bounds.height - bottom + Metric.tabs)
            self.tabBar.alpha = folded ? 0 : 1
            self.foldedTab.frame = CGRect(x: Metric.inset, y: bottom - Metric.bar, width: Metric.bar, height: Metric.bar)
            self.foldedTab.isShown = folded
            let left = folded ? Metric.inset + Metric.bar + Metric.gap : Metric.inset
            let playerBottom = folded ? bottom : bottom - Metric.tabs - Metric.gap
            self.player.frame = CGRect(x: left, y: playerBottom - Metric.bar, width: width - (left - Metric.inset), height: Metric.bar)
            self.player.layoutIfNeeded()
        }
        player.isHidden = state.player == nil
        tabBar.isUserInteractionEnabled = !folded
        foldedTab.isUserInteractionEnabled = folded
        exposeElements(folded: folded)

        if animated && folding && !UIAccessibility.isReduceMotionEnabled {
            UIView.animate(springDuration: 0.42, bounce: 0.14, options: [.beginFromCurrentState, .allowUserInteraction], animations: changes)
        } else if !animated || folding {
            UIView.performWithoutAnimation(changes)
        }
    }

    /// What VoiceOver reads, in this order; it is told when folding moves or swaps them.
    private func exposeElements(folded: Bool) {
        let playing = player.isHidden ? [] : player.elements
        let elements: [UIView] = folded ? [foldedTab.button] + playing : playing + [tabBar]
        guard elements != accessibilityElements as? [UIView] else { return }
        accessibilityElements = elements
        if shown { UIAccessibility.post(notification: .layoutChanged, argument: nil) }
    }

    // MARK: Touches

    /// Everything beside the bars belongs to the page below.
    override func hitTest(_ point: CGPoint, with event: UIEvent?) -> UIView? {
        guard shown else { return nil }
        for bar in [player, foldedTab] as [UIView] where !bar.isHidden && bar.isUserInteractionEnabled {
            let inside = convert(point, to: bar)
            if bar.bounds.contains(inside) { return bar.hitTest(inside, with: event) ?? bar }
        }
        if tabBar.isUserInteractionEnabled {
            let area = CGRect(x: Metric.inset, y: tabBar.frame.minY, width: bounds.width - 2 * Metric.inset, height: Metric.tabs)
            if area.contains(point) { return tabBar.hitTest(convert(point, to: tabBar), with: event) }
        }
        return nil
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

    func show(symbol: String, label: String, tab: String, accent: UIColor) {
        self.tab = tab
        button.setImage(UIImage(systemName: symbol, withConfiguration: UIImage.SymbolConfiguration(pointSize: 19, weight: .medium)), for: .normal)
        button.tintColor = accent
        button.accessibilityLabel = label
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

    /// For VoiceOver, in reading order.
    var elements: [UIView] { extra.isHidden ? [open, toggle] : [open, toggle, extra] }

    var progress: Double = 0 {
        didSet { layoutProgress() }
    }

    init() {
        let glass = UIGlassEffect(style: .regular)
        glass.isInteractive = true
        super.init(effect: glass)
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

    @objc private func swipedUp() { PsysonicGlassBars.send("player:open") }

    func show(_ next: GlassBarsState.Player, accent: UIColor) {
        content = next
        title.text = next.title
        subtitle.text = next.subtitle
        subtitle.textColor = next.subtitleAccent ? accent : .secondaryLabel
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

private extension UITabBarItem {
    func tagged(_ tag: Int) -> UITabBarItem {
        self.tag = tag
        return self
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
