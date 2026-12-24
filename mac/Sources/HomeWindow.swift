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
        var pictures = false, nearby = false, login = false, remembers = false
        var clipboardAllowed = true, inShareMenu = true
    }
    enum Action { case pair, bluetooth, ring, downloads, choose, stopSending, stopReceiving, clipboard, shareMenu, pictures, nearby, login, forget, guide }

    @Published var now = Now()
    var act: (Action) -> Void = { _ in }
    var drop: ([URL]) -> Void = { _ in }
}

/// The tiles of the Android app's first page, for the Mac.
struct HomeView: View {
    @ObservedObject var model: HomeModel
    @State private var dropping = false
    private var now: HomeModel.Now { model.now }

    var body: some View {
        VStack(spacing: 8) {
            phone
            HStack(spacing: 8) {
                quick(.ring, .orange, now.ringing ? "Stop ringing" : "Ring phone", .ring, strong: now.ringing)
                    .disabled(now.battery == nil).opacity(now.battery == nil ? 0.45 : 1)
                    .help(now.battery == nil ? "Only while your phone is connected" : "")
                quick(.folder, .blue, "Downloads", .downloads)
            }
            rows(current)
            HStack(spacing: 8) {
                files
                VStack(spacing: 8) {
                    if now.paired { toggle(.pictures, .yellow, "Pictures", "Copy to your phone", now.pictures, .pictures) }
                    toggle(.nearby, .violet, "Receive", "From phones nearby", now.nearby, .nearby)
                        .help("Phones with Relay on your Wi-Fi can ask to send you files. Without shared Wi-Fi they can find this Mac for 10 minutes after you open Relay.")
                }
            }
            .fixedSize(horizontal: false, vertical: true)
            rows(settings)
            HStack(spacing: 8) {
                low(.add, now.paired ? "Pair another" : "Pair a phone", .pair)
                low(.help, "Help", .guide)
            }
        }
        .foregroundStyle(Color.title)
        .padding(EdgeInsets(top: 6, leading: 16, bottom: 16, trailing: 16))
        .frame(width: 380)
        .fixedSize(horizontal: false, vertical: true)
        .background(Color.page)
        .dropDestination(for: URL.self) { urls, _ in
            let files = urls.filter(\.isFileURL)
            if !files.isEmpty { model.drop(files) }
            return !files.isEmpty
        } isTargeted: { dropping = $0 }
        .animation(.easeOut(duration: 0.2), value: dropping)
        .animation(.easeOut(duration: 0.25), value: now.connected)
    }

    // MARK: The phone

    /// Clicking the phone does what helps, and nothing when all is well.
    private var remedy: HomeModel.Action? { now.trouble != nil ? .bluetooth : !now.paired || now.again ? .pair : nil }

    private var status: String {
        if let trouble = now.trouble { return trouble }
        if now.connected {
            guard let battery = now.battery else { return "Connected" }
            return now.ringing ? "Ringing" : "\(battery)%\(now.charging ? ", charging" : "")"
        }
        return !now.paired ? "Click to pair" : now.again ? "Needs pairing again" : "Not nearby"
    }

    @ViewBuilder private var phone: some View {
        let label = HStack(spacing: 16) {
            RoundIcon(icon: .phone, hue: .cyan, size: 56, colors: now.connected ? (.onMain, .main) : nil)
            VStack(alignment: .leading, spacing: 2) {
                Text(now.paired ? now.name : "No phone yet").font(.system(size: 18, weight: .medium)).lineLimit(1)
                Text(status).font(.system(size: 13)).monospacedDigit().foregroundStyle(now.connected ? Color.onMain : .summary)
            }
            Spacer(minLength: 0)
        }
        .foregroundStyle(now.connected ? Color.onMain : .title)
        .padding(.horizontal, 20).frame(height: 96)
        .accessibilityElement(children: .combine)
        let ground = now.connected ? Color.main : .card
        if let remedy {
            Button { model.act(remedy) } label: { label }.buttonStyle(TileStyle(ground: ground))
        } else {
            label.background(ground, in: RoundedRectangle(cornerRadius: 22, style: .continuous))
        }
    }

    // MARK: Tiles

    private func quick(_ icon: Icon, _ hue: Hue, _ words: String, _ action: HomeModel.Action, strong: Bool = false) -> some View {
        Button { model.act(action) } label: {
            HStack(spacing: 12) {
                RoundIcon(icon: icon, hue: hue)
                Text(words).font(.system(size: 14, weight: .medium)).lineLimit(1)
                Spacer(minLength: 0)
            }
            .foregroundStyle(strong ? Color.onMain : .title)
            .padding(.horizontal, 14).frame(height: 60)
        }
        .buttonStyle(TileStyle(ground: strong ? .main : .card))
    }

    private var files: some View {
        Button { model.act(.choose) } label: {
            VStack(alignment: .leading, spacing: 2) {
                RoundIcon(icon: .sending, hue: .green)
                Spacer(minLength: 12)
                Text("Files").font(.system(size: 18, weight: .medium))
                Text(dropping ? "Let go to send" : "Drop them here or click to choose").font(.system(size: 13)).foregroundStyle(dropping ? Color.onMain : .summary)
                    .multilineTextAlignment(.leading).fixedSize(horizontal: false, vertical: true)
            }
            .foregroundStyle(dropping ? Color.onMain : .title)
            .padding(14).frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .leading)
        }
        .buttonStyle(TileStyle(ground: dropping ? .main : .card))
        .frame(minHeight: 128)
    }

    private func toggle(_ icon: Icon, _ hue: Hue, _ words: String, _ about: String, _ on: Bool, _ action: HomeModel.Action) -> some View {
        Button { model.act(action) } label: {
            VStack(alignment: .leading, spacing: 2) {
                HStack { RoundIcon(icon: icon, hue: hue); Spacer(); SwitchPicture(on: on) }.padding(.bottom, 8)
                Text(words).font(.system(size: 14, weight: .medium))
                Text(about).font(.system(size: 13)).foregroundStyle(Color.summary)
            }
            .padding(14).frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        }
        .buttonStyle(TileStyle())
        .accessibilityElement(children: .combine).accessibilityAddTraits(.isToggle).accessibilityValue(on ? "On" : "Off")
    }

    private func low(_ icon: Icon, _ words: String, _ action: HomeModel.Action) -> some View {
        Button { model.act(action) } label: {
            HStack(spacing: 10) {
                IconView(icon: icon, size: 20).foregroundStyle(Color.main)
                Text(words).font(.system(size: 14, weight: .medium))
                Spacer(minLength: 0)
            }
            .padding(.horizontal, 16).frame(height: 52)
        }
        .buttonStyle(TileStyle())
    }

    // MARK: Rows that belong together

    private struct Row: Identifiable {
        let id: String, icon: Icon, hue: Hue
        var about: [String] = []
        /// A switch, or a cross that stops something.
        var on: Bool?, stops = false
        let action: HomeModel.Action
    }

    /// What needs the user or is under way.
    private var current: [Row] {
        var all: [Row] = []
        if now.paired, !now.clipboardAllowed { all.append(Row(id: "Allow clipboard access", icon: .shield, hue: .orange, about: ["So that macOS doesn’t ask each time"], action: .clipboard)) }
        if !now.sending.isEmpty { all.append(Row(id: "Sending", icon: .sending, hue: .blue, about: now.sending, stops: true, action: .stopSending)) }
        if !now.receiving.isEmpty { all.append(Row(id: "Receiving", icon: .files, hue: .green, about: now.receiving, stops: true, action: .stopReceiving)) }
        return all
    }

    private var settings: [Row] {
        var all = [Row(id: "Open at login", icon: .start, hue: .blue, on: now.login, action: .login)]
        if !now.inShareMenu { all.append(Row(id: "Add to Share menu", icon: .share, hue: .green, about: ["Next to AirDrop"], action: .shareMenu)) }
        if now.remembers { all.append(Row(id: "Forget accepted phones", icon: .forget, hue: .orange, about: ["They have to ask again"], action: .forget)) }
        return all
    }

    /// Large corners outside, small ones between them.
    @ViewBuilder private func rows(_ all: [Row]) -> some View {
        if !all.isEmpty {
            VStack(spacing: 2) {
                ForEach(all) { row in
                    let top: CGFloat = row.id == all.first?.id ? 20 : 4, bottom: CGFloat = row.id == all.last?.id ? 20 : 4
                    let style = TileStyle(corners: .init(topLeading: top, bottomLeading: bottom, bottomTrailing: bottom, topTrailing: top))
                    if row.stops {
                        HStack(spacing: 12) {
                            words(row)
                            Button { model.act(row.action) } label: { IconView(icon: .close, size: 18).foregroundStyle(Color.onSecond).frame(width: 36, height: 36) }
                                .buttonStyle(TileStyle(corners: .init(topLeading: 18, bottomLeading: 18, bottomTrailing: 18, topTrailing: 18), ground: .second))
                                .accessibilityLabel(row.action == .stopSending ? "Stop sending" : "Stop receiving")
                                .help(row.action == .stopSending ? "Stop sending" : "Stop receiving")
                        }
                        .padding(14)
                        .background(Color.card, in: UnevenRoundedRectangle(cornerRadii: style.corners, style: .continuous))
                    } else {
                        Button { model.act(row.action) } label: {
                            HStack(spacing: 12) { words(row); if let on = row.on { SwitchPicture(on: on) } }.padding(.horizontal, 14).padding(.vertical, 10).frame(minHeight: 60)
                        }
                        .buttonStyle(style)
                        .accessibilityElement(children: .combine)
                        .accessibilityAddTraits(row.on == nil ? [] : .isToggle).accessibilityValue(row.on.map { $0 ? "On" : "Off" } ?? "")
                    }
                }
            }
        }
    }

    private func words(_ row: Row) -> some View {
        HStack(spacing: 12) {
            RoundIcon(icon: row.icon, hue: row.hue)
            VStack(alignment: .leading, spacing: 1) {
                if !row.stops { Text(row.id).font(.system(size: 14, weight: .medium)) }
                ForEach(Array(row.about.enumerated()), id: \.offset) { _, line in
                    Text(line).font(.system(size: 13)).monospacedDigit().foregroundStyle(row.stops ? Color.title : .summary).lineLimit(2)
                }
            }
            Spacer(minLength: 0)
        }
    }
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
            let w = NSWindow(contentViewController: content)
            w.styleMask = [.titled, .closable, .miniaturizable]
            w.title = "Relay"
            w.titlebarAppearsTransparent = true
            w.backgroundColor = NSColor(Color.page)
            w.isReleasedWhenClosed = false
            w.collectionBehavior = .moveToActiveSpace
            w.delegate = self
            w.setContentSize(content.view.fittingSize)
            w.center()
            window = w
        }
        if timer == nil {
            let t = Timer(timeInterval: 0.5, repeats: true) { [weak self] _ in self?.refresh() }
            t.tolerance = 0.1
            RunLoop.main.add(t, forMode: .common)
            timer = t
        }
        NSApp.activate()
        window?.makeKeyAndOrderFront(nil)
    }

    func refresh() {
        let now = look()
        if model.now != now { model.now = now }
    }

    /// More rows make it longer, which must not hide its end below the screen.
    func windowDidResize(_ notification: Notification) {
        guard let window, let screen = window.screen?.visibleFrame, window.frame.minY < screen.minY else { return }
        window.setFrameOrigin(NSPoint(x: window.frame.minX, y: min(screen.minY, screen.maxY - window.frame.height)))
    }

    func windowWillClose(_ notification: Notification) {
        timer?.invalidate()
        timer = nil
    }
}
