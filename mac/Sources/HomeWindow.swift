import SwiftUI

/// What the window behind the menu bar icon shows, and what its buttons do.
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
    }
    enum Action { case pair, bluetooth, ring, downloads, choose, stopSending, stopReceiving, clipboard, shareMenu, pictures, nearby, login, forget, guide, quit }

    @Published var now = Now()
    var act: (Action) -> Void = { _ in }
    var drop: ([URL]) -> Void = { _ in }
}

/// Relay's window, made of macOS's own parts: the phone in the title bar, and rows as in System Settings.
struct HomeView: View {
    @ObservedObject var model: HomeModel
    @State private var dropping = false
    private var now: HomeModel.Now { model.now }

    var body: some View {
        Form {
            if needsHelp || !now.sending.isEmpty || !now.receiving.isEmpty {
                Section {
                    help
                    if !now.sending.isEmpty { running(now.sending, "arrow.up.circle", "Stop sending", .stopSending) }
                    if !now.receiving.isEmpty { running(now.receiving, "arrow.down.circle", "Stop receiving", .stopReceiving) }
                }
            }
            Section {
                VStack(spacing: 10) {
                    Image(systemName: "arrow.up.doc").font(.system(size: 30, weight: .light)).foregroundStyle(.tint).symbolEffect(.bounce, value: dropping).accessibilityHidden(true)
                    Text(dropping ? "Let go to send" : "Drop files here to send them").foregroundStyle(.secondary)
                    Button("Choose Files…") { model.act(.choose) }.buttonStyle(.borderedProminent).buttonBorderShape(.capsule).controlSize(.large)
                }
                .frame(maxWidth: .infinity).padding(.vertical, 16)
            }
            .listRowBackground(dropping ? Color.accentColor.opacity(0.15) : nil)
            .animation(.easeOut(duration: 0.15), value: dropping)
            Section {
                if now.paired { toggle("Screenshots", now.picturesRefused ? "Allow folder access first" : "Copy to your phone", "camera.viewfinder", now.pictures, .pictures) }
                toggle("Receive", "From phones nearby", "dot.radiowaves.left.and.right", now.nearby, .nearby)
                    .help("Phones with Relay on your Wi-Fi can ask to send you files. Without shared Wi-Fi they can find this Mac for 10 minutes after you open Relay.")
                toggle("Open at login", nil, "power", now.login, .login)
            }
            Section {
                HStack {
                    Text("Closing this window keeps Relay running").font(.subheadline).foregroundStyle(.secondary)
                    Spacer()
                    Button("Quit Relay") { model.act(.quit) }.buttonBorderShape(.capsule)
                }
            }
        }
        .formStyle(.grouped).scrollDisabled(true)
        .navigationTitle(now.paired ? now.name : "Relay").navigationSubtitle(status)
        .toolbar {
            ToolbarItemGroup(placement: .primaryAction) {
                Button(now.ringing ? "Stop ringing" : "Ring phone", systemImage: now.ringing ? "bell.slash" : "bell") { model.act(.ring) }
                    .disabled(now.battery == nil)
                    .help(now.battery == nil ? "Only while your phone is connected" : now.ringing ? "Stop ringing" : "Ring phone")
                Button("Downloads", systemImage: "folder") { model.act(.downloads) }.help("Downloads")
            }
            ToolbarItem(placement: .primaryAction) {
                Menu("More", systemImage: "ellipsis") {
                    Button(now.paired ? "Pair Another Phone…" : "Pair a Phone…") { model.act(.pair) }
                    if now.remembers { Button("Forget Accepted Phones") { model.act(.forget) } }
                    if !now.inShareMenu { Button("Add to Share Menu") { model.act(.shareMenu) } }
                    Divider()
                    Button("How to Connect") { model.act(.guide) }
                }
                .menuIndicator(.hidden).help("More")
            }
        }
        .frame(width: 400)
        .fixedSize(horizontal: false, vertical: true)
        .dropDestination(for: URL.self) { urls, _ in
            let files = urls.filter(\.isFileURL)
            if !files.isEmpty { model.drop(files) }
            return !files.isEmpty
        } isTargeted: { dropping = $0 }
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
            row(trouble, "Relay reaches your phone over Bluetooth", "exclamationmark.triangle", "Open Settings", .bluetooth)
        } else if !now.paired || now.again {
            row(now.paired ? "Pair your phone again" : "Pair your phone", "Copy on one, paste on the other", "smartphone", "Pair…", .pair)
        }
        if asksForClipboard { row("Allow clipboard access", "So that macOS doesn’t ask each time", "doc.on.clipboard", "Allow…", .clipboard) }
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

    private func icon(_ name: String) -> some View { Image(systemName: name).symbolRenderingMode(.monochrome).font(.system(size: 16)).foregroundStyle(.tint).frame(width: 24).accessibilityHidden(true) }
}

/// Relay's window. It looks after what changes only while it is open.
final class HomeWindow: NSObject, NSWindowDelegate {
    let model = HomeModel()
    private let look: () -> HomeModel.Now
    private var window: NSWindow?, timer: Timer?

    init(look: @escaping () -> HomeModel.Now) { self.look = look }

    func show() {
        refresh()
        if window == nil {
            let content = NSHostingController(rootView: HomeView(model: model))
            content.sizingOptions = .preferredContentSize // the window grows and shrinks with its rows
            content.sceneBridgingOptions = [.title, .toolbars]
            let w = NSWindow(contentRect: .zero, styleMask: [.titled, .closable, .miniaturizable, .fullSizeContentView], backing: .buffered, defer: false)
            w.contentViewController = content
            w.toolbarStyle = .unified
            w.isReleasedWhenClosed = false
            w.collectionBehavior = .moveToActiveSpace
            w.delegate = self
            w.setContentSize(content.view.fittingSize)
            window = w
        }
        if timer == nil {
            let t = Timer(timeInterval: 0.5, repeats: true) { [weak self] _ in self?.refresh() }
            t.tolerance = 0.1
            RunLoop.main.add(t, forMode: .common)
            timer = t
        }
        if let window, !window.isVisible, !window.isMiniaturized { window.toCorner() }
        NSApp.activate()
        window?.makeKeyAndOrderFront(nil)
    }

    func refresh() {
        let now = look()
        if model.now != now { model.now = now }
    }

    func windowWillClose(_ notification: Notification) {
        timer?.invalidate()
        timer = nil
    }
}
