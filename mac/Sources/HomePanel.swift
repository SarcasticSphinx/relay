import SwiftUI

/// What the panel under the menu bar icon shows, and what its buttons do.
final class HomeModel: ObservableObject {
    struct Now: Equatable {
        var paired = false, connected = false, ringing = false, charging = false
        var name = "", battery: Int?
        /// What is wrong with Bluetooth, if anything.
        var trouble: String?
        var again = false
        var sending: [String] = [], receiving: [String] = []
        var pictures = false, picturesRefused = false, nearby = false, login = false, remembers = false
        var clipboardAllowed = true, inShareMenu = true
        var keyless = KeylessHome.Now()
    }
    enum Action { case pair, bluetooth, ring, downloads, choose, stopSending, stopReceiving, clipboard, shareMenu, pictures, nearby, login, forget, guide, quit
        case keyless(KeylessHome.Action)
    }

    @Published var now = Now()
    var act: (Action) -> Void = { _ in }
}

/// What drops down from Relay's icon, laid out like the panels of Wi-Fi and AirDrop.
struct HomeView: View {
    @ObservedObject var model: HomeModel
    private var now: HomeModel.Now { model.now }

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            head
            if needsHelp || !now.sending.isEmpty || !now.receiving.isEmpty {
                Divider()
                help
                if !now.sending.isEmpty { running(now.sending, "arrow.up.circle", "Stop sending", .stopSending) }
                if !now.receiving.isEmpty { running(now.receiving, "arrow.down.circle", "Stop receiving", .stopReceiving) }
            }
            Divider()
            VStack(spacing: 6) {
                Button { model.act(.choose) } label: { Text("Send Files…").frame(maxWidth: .infinity) }
                    .buttonStyle(.borderedProminent).buttonBorderShape(.capsule).controlSize(.large)
                Text("Or drop them on Relay’s icon").font(.subheadline).foregroundStyle(.secondary)
            }
            .padding(.vertical, 2)
            Divider()
            if now.paired { toggle("Screenshots", now.picturesRefused ? "Allow folder access first" : "Copy to your phone", "camera.viewfinder", now.pictures, .pictures) }
            toggle("Receive", "From phones nearby", "dot.radiowaves.left.and.right", now.nearby, .nearby)
                .help("Phones with Relay on your Wi-Fi can ask to send you files. Without shared Wi-Fi they can find this Mac for 10 minutes after you open Relay.")
            KeylessHome(now: now.keyless) { model.act(.keyless($0)) }
            toggle("Open at login", nil, "power", now.login, .login)
            Divider()
            Line("Quit Relay") { model.act(.quit) }
        }
        .padding(EdgeInsets(top: 14, leading: 14, bottom: 8, trailing: 14))
        .frame(width: 320)
        .fixedSize()
        .environment(\.controlActiveState, .key) // the panel opens without bringing Relay to the front, which would leave its switches grey
    }

    private var head: some View {
        HStack(spacing: 2) {
            VStack(alignment: .leading, spacing: 1) {
                Text(now.paired ? now.name : "Relay").font(.headline).lineLimit(1)
                Text(status).font(.subheadline).foregroundStyle(.secondary).lineLimit(1).monospacedDigit()
            }
            Spacer(minLength: 8)
            if now.battery != nil { round(now.ringing ? "Stop ringing" : "Ring phone", now.ringing ? "bell.slash" : "bell", .ring) }
            round("Downloads", "folder", .downloads)
            Menu {
                Button(now.paired ? "Pair Another Phone…" : "Pair a Phone…") { model.act(.pair) }
                if now.remembers { Button("Forget Accepted Phones") { model.act(.forget) } }
                if !now.inShareMenu { Button("Add to Share Menu") { model.act(.shareMenu) } }
                Divider()
                Button("How to Connect") { model.act(.guide) }
            } label: { Image(systemName: "ellipsis") }
                .menuStyle(.button).menuIndicator(.hidden).buttonStyle(Round()).fixedSize().help("More").accessibilityLabel("More")
        }
    }

    private var status: String {
        if now.trouble != nil { return "Not connected" }
        if now.connected { return now.ringing ? "Ringing" : now.battery.map { "Connected, \($0)%\(now.charging ? ", charging" : "")" } ?? "Connected" }
        return !now.paired ? "No phone yet" : now.again ? "Needs pairing again" : "Not nearby"
    }

    // MARK: What needs the user

    private var asksForClipboard: Bool { now.paired && !now.clipboardAllowed }
    private var needsHelp: Bool { now.trouble != nil || !now.paired || now.again || asksForClipboard }

    @ViewBuilder private var help: some View {
        if let trouble = now.trouble {
            row(trouble, "Turn it on to connect", "exclamationmark.triangle", "Settings…", .bluetooth)
        } else if !now.paired || now.again {
            row(now.paired ? "Pair your phone again" : "Pair your phone", "Copy on one, paste on the other", "smartphone", "Pair…", .pair)
        }
        if asksForClipboard { row("Allow clipboard access", "So macOS stops asking", "doc.on.clipboard", "Allow…", .clipboard) }
    }

    // MARK: Rows

    private func row(_ title: String, _ about: String, _ picture: String, _ button: String, _ action: HomeModel.Action) -> some View {
        HStack {
            label(title, about, picture)
            Spacer()
            Button(button) { model.act(action) }.buttonBorderShape(.capsule)
        }
    }

    private func running(_ lines: [String], _ picture: String, _ stop: String, _ action: HomeModel.Action) -> some View {
        HStack {
            icon(picture)
            VStack(alignment: .leading, spacing: 2) { ForEach(Array(lines.enumerated()), id: \.offset) { Text($1).monospacedDigit().contentTransition(.numericText()).lineLimit(2) } }
                .animation(.default, value: lines)
            Spacer()
            Button(stop, systemImage: "xmark.circle.fill") { model.act(action) }.labelStyle(.iconOnly).buttonStyle(.plain).foregroundStyle(.secondary).help(stop)
        }
    }

    private func toggle(_ title: String, _ about: String?, _ picture: String, _ on: Bool, _ action: HomeModel.Action) -> some View {
        HStack {
            label(title, about, picture).accessibilityHidden(true)
            Spacer()
            Toggle(title, isOn: Binding(get: { on }, set: { if $0 != on { model.act(action) } })).labelsHidden().toggleStyle(.switch).controlSize(.mini)
        }
    }

    private func label(_ title: String, _ about: String?, _ picture: String) -> some View {
        HStack {
            icon(picture)
            VStack(alignment: .leading, spacing: 1) {
                Text(title)
                if let about { Text(about).font(.subheadline).foregroundStyle(.secondary) }
            }
        }
    }

    private func round(_ title: String, _ picture: String, _ action: HomeModel.Action) -> some View {
        Button { model.act(action) } label: { Image(systemName: picture) }.buttonStyle(Round()).help(title).accessibilityLabel(title)
    }

    private func icon(_ name: String) -> some View { Image(systemName: name).symbolRenderingMode(.monochrome).font(.system(size: 16)).foregroundStyle(.tint).frame(width: 24).accessibilityHidden(true) }
}

/// A picture that gets a round ground under the pointer.
struct Round: ButtonStyle {
    @State private var over = false
    func makeBody(configuration: Configuration) -> some View {
        configuration.label.font(.system(size: 14, weight: .medium)).frame(width: 30, height: 30)
            .background(.primary.opacity(configuration.isPressed ? 0.18 : over ? 0.1 : 0), in: .circle)
            .contentShape(.circle).onHover { over = $0 }
    }
}

/// The last line, which lights up under the pointer as in a menu.
private struct Line: View {
    let title: String, act: () -> Void
    @State private var over = false
    init(_ title: String, act: @escaping () -> Void) { self.title = title; self.act = act }
    var body: some View {
        Button(action: act) {
            Text(title).frame(maxWidth: .infinity, alignment: .leading).padding(.horizontal, 8).frame(height: 26)
                .background(.primary.opacity(over ? 0.1 : 0), in: .rect(cornerRadius: 7)).contentShape(.rect)
        }
        .buttonStyle(.plain).onHover { over = $0 }.padding(.horizontal, -8).padding(.top, -4)
    }
}

/// Relay's panel. It hangs under the icon, goes away with a click anywhere else, and looks after what changes only while it is open.
final class HomePanel: NSObject {
    let model = HomeModel()
    private let look: () -> HomeModel.Now
    private weak var icon: NSStatusBarButton?
    private var panel: Panel?, content: NSView?, timer: Timer?, watchers: [Any] = []
    private(set) var isOpen = false

    init(under icon: NSStatusBarButton?, look: @escaping () -> HomeModel.Now) { self.icon = icon; self.look = look }

    /// It takes the keyboard without bringing Relay to the front.
    private final class Panel: NSPanel {
        var leave: () -> Void = {}
        override var canBecomeKey: Bool { true }
        override func cancelOperation(_ sender: Any?) { leave() }
        override func performClose(_ sender: Any?) { leave() }
    }

    func show() {
        refresh()
        let panel = self.panel ?? make()
        self.panel = panel
        guard !isOpen else { return }
        isOpen = true
        fit()
        NSAnimationContext.runAnimationGroup { $0.duration = 0; panel.animator().alphaValue = 1 } // it may still be on its way out
        panel.makeKeyAndOrderFront(nil)
        DispatchQueue.main.async { if self.isOpen { self.fit(); self.icon?.highlight(true) } } // the click that opened it takes the light away
        let t = Timer(timeInterval: 0.5, repeats: true) { [weak self] _ in self?.refresh() }
        t.tolerance = 0.1
        RunLoop.main.add(t, forMode: .common)
        timer = t
        watch()
    }

    func close() {
        guard isOpen else { return }
        isOpen = false
        timer?.invalidate()
        timer = nil
        watchers.forEach { NSEvent.removeMonitor($0) }
        watchers = []
        NotificationCenter.default.removeObserver(self)
        NSWorkspace.shared.notificationCenter.removeObserver(self)
        icon?.highlight(false)
        NSAnimationContext.runAnimationGroup { $0.duration = 0.12; panel?.animator().alphaValue = 0 } completionHandler: { [weak self] in
            if let self, !self.isOpen { self.panel?.orderOut(nil) }
        }
    }

    func refresh() {
        let now = look()
        if model.now != now { model.now = now }
        if isOpen { DispatchQueue.main.async { self.fit() } }
    }

    private func fit() {
        guard let content else { return }
        content.layoutSubtreeIfNeeded()
        place(content.fittingSize)
    }

    private func make() -> Panel {
        let p = Panel(contentRect: .zero, styleMask: [.borderless, .nonactivatingPanel], backing: .buffered, defer: false)
        p.leave = { [weak self] in self?.close() }
        p.level = .popUpMenu
        p.isOpaque = false
        p.backgroundColor = .clear
        p.hasShadow = true
        p.hidesOnDeactivate = false
        p.isReleasedWhenClosed = false
        p.collectionBehavior = [.canJoinAllSpaces, .fullScreenAuxiliary, .ignoresCycle]
        p.setAccessibilityTitle("Relay")
        let ground = NSVisualEffectView()
        ground.material = .popover
        ground.state = .active
        ground.maskImage = HomePanel.shape
        let content = NSHostingView(rootView: HomeView(model: model))
        content.sizingOptions = .intrinsicContentSize
        content.translatesAutoresizingMaskIntoConstraints = false
        ground.addSubview(content)
        NSLayoutConstraint.activate([content.topAnchor.constraint(equalTo: ground.topAnchor), content.leadingAnchor.constraint(equalTo: ground.leadingAnchor),
                                     ground.trailingAnchor.constraint(equalTo: content.trailingAnchor), ground.bottomAnchor.constraint(equalTo: content.bottomAnchor).low])
        p.contentView = ground
        self.content = content
        return p
    }

    /// Under the icon, and always wholly on the screen. It grows downwards.
    private func place(_ size: CGSize) {
        guard let panel else { return }
        let under = icon?.window?.frame, screen = icon?.window?.screen ?? .main
        guard let area = screen?.visibleFrame else { return }
        let left = (under?.minX ?? area.maxX) - 6, top = min(area.maxY, under?.minY ?? area.maxY) - 5
        let place = NSRect(x: max(area.minX + 8, min(left, area.maxX - size.width - 8)), y: top - size.height, width: size.width, height: size.height)
        guard place != panel.frame else { return }
        panel.setFrame(place, display: true)
        panel.invalidateShadow()
    }

    private func watch() {
        if let w = NSEvent.addGlobalMonitorForEvents(matching: [.leftMouseDown, .rightMouseDown, .otherMouseDown], handler: { [weak self] _ in
            // The icon closes it by itself.
            if self?.icon?.window?.frame.contains(NSEvent.mouseLocation) != true { self?.close() }
        }) { watchers.append(w) }
        NSWorkspace.shared.notificationCenter.addObserver(self, selector: #selector(switched), name: NSWorkspace.didActivateApplicationNotification, object: nil)
        NSWorkspace.shared.notificationCenter.addObserver(self, selector: #selector(left), name: NSWorkspace.activeSpaceDidChangeNotification, object: nil)
        NotificationCenter.default.addObserver(self, selector: #selector(another), name: NSWindow.didBecomeKeyNotification, object: nil)
    }

    @objc private func left() { close() }
    /// To another app. Opened from Applications, Relay itself comes to the front.
    @objc private func switched(_ n: Notification) { if n.userInfo?[NSWorkspace.applicationUserInfoKey] as? NSRunningApplication != .current { close() } }
    @objc private func another(_ n: Notification) { if n.object as? NSWindow !== panel { close() } }

    private static let shape: NSImage = {
        let r: CGFloat = 18, side = r * 2 + 1
        let i = NSImage(size: NSSize(width: side, height: side), flipped: false) { NSBezierPath(roundedRect: $0, xRadius: r, yRadius: r).fill(); return true }
        i.capInsets = NSEdgeInsets(top: r, left: r, bottom: r, right: r)
        i.resizingMode = .stretch
        return i
    }()
}

private extension NSLayoutConstraint {
    /// For the moment between new rows and the panel's new size.
    var low: NSLayoutConstraint { priority = .defaultLow; return self }
}
