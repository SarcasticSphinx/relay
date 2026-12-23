import AppKit
import QuickLookThumbnailing
import SwiftUI

/// The window behind Share > Relay. Like AirDrop's, it shows the phones that can take the files, and a click on one sends
/// them: the paired phone first, then others with Relay on the same network, whose users are asked. Closing the window
/// does not stop files that are on their way.
final class Sender {
    /// The paired phone; nil when there is none.
    var ownPhone: () -> (name: String, key: Data, connected: Bool)? = { nil }
    var sendToOwnPhone: (Delivery) -> Void = { _ in }
    var macName: () -> String = { "Mac" }
    /// A problem after the window was closed.
    var tell: (String) -> Void = { _ in }

    private let browser = PhoneBrowser(), air = AirFinder()
    private var open: [Open] = []
    private var deliveries: [Delivery] = []

    private final class Open {
        let window: SendPanel, model: SendModel
        init(_ window: SendPanel, _ model: SendModel) { self.window = window; self.model = model }
    }

    init() {
        browser.onChange = { [weak self] in self?.refresh() }
        air.onChange = { [weak self] in self?.refresh() }
        air.own = { [weak self] in self?.ownTag }
    }

    /// Those on this network, and those that are only close by.
    private var phones: [PhoneBrowser.Phone] {
        var all = browser.phones, others = air.phones
        for i in all.indices { all[i].air = others.removeValue(forKey: all[i].id) }
        all += others.values.map { .init(id: $0.about.id, name: $0.about.name, paired: $0.about.paired, addresses: [], air: $0) }
        return all.sorted { ($0.name.lowercased(), $0.id) < ($1.name.lowercased(), $1.id) }
    }

    // MARK: For the menu

    var activity: [String] { deliveries.filter { !$0.isOver }.map(\.line) }
    func cancelAll() { deliveries.forEach { $0.cancel() } }

    // MARK: The window

    func send(_ urls: [URL]) {
        var files: [URL] = [], size: UInt64 = 0, folder: URL?
        for url in urls {
            let info = try? url.resourceValues(forKeys: [.isDirectoryKey, .fileSizeKey])
            if info?.isDirectory == true { folder = url } else if let bytes = info?.fileSize { files.append(url); size += UInt64(bytes) }
        }
        if let folder {
            tell("Relay can’t send folders. Compress “\(folder.lastPathComponent)” first, then send the .zip file.")
        } else if files.isEmpty, let first = urls.first { tell("Relay can’t open “\(first.lastPathComponent)”.") }
        guard !files.isEmpty else { return }
        // One that has nothing on its way makes room for the new one.
        for o in open where o.model.deliveries.values.allSatisfy(\.isOver) { o.window.close() }

        let model = SendModel(files: Array(files.prefix(1000)), size: size)
        let window = SendPanel(contentRect: .zero, styleMask: [.titled, .closable, .fullSizeContentView, .nonactivatingPanel], backing: .buffered, defer: false)
        window.title = "Send with Relay"
        // The title bar is only there to round and shade the window.
        window.titleVisibility = .hidden
        window.titlebarAppearsTransparent = true
        for b in [NSWindow.ButtonType.closeButton, .miniaturizeButton, .zoomButton] { window.standardWindowButton(b)?.isHidden = true }
        window.isMovableByWindowBackground = true
        window.level = .floating
        window.hidesOnDeactivate = false
        window.isReleasedWhenClosed = false
        window.collectionBehavior = [.moveToActiveSpace, .fullScreenAuxiliary]
        let o = Open(window, model)
        model.choose = { [weak self, weak model] in if let model { self?.choose($0, model) } }
        model.close = { [weak window] in window?.close() }
        window.onClose = { [weak self] in self?.closed(o) }
        let host = NSHostingController(rootView: SendView(model: model))
        host.safeAreaRegions = []
        window.contentViewController = host
        window.setContentSize(host.view.fittingSize)
        open.append(o)
        browser.start()
        air.start()
        refresh()
        let screen = NSScreen.screens.first { $0.frame.contains(NSEvent.mouseLocation) } ?? NSScreen.main
        if let area = screen?.visibleFrame {
            window.setFrameTopLeftPoint(NSPoint(x: area.midX - window.frame.width / 2 + CGFloat(open.count - 1) * 24,
                                                y: area.maxY - area.height * 0.2 - CGFloat(open.count - 1) * 24))
        }
        // Keys such as Escape work, while the app the files come from stays in front.
        window.makeKeyAndOrderFront(nil)
        window.orderFrontRegardless()
        DispatchQueue.main.asyncAfter(deadline: .now() + 5) { [weak model] in model?.lookedLong = true }
        log.notice("window for sending: \(files.count) files, \(size / 1024) KB")
    }

    private func closed(_ o: Open) {
        guard open.contains(where: { $0 === o }) else { return }
        open.removeAll { $0 === o }
        if open.isEmpty { browser.stop(); air.stop() }
        // Nothing starts behind the user's back.
        for d in o.model.deliveries.values {
            switch d.state {
            case .connecting, .comparing: d.cancel()
            default: break
            }
        }
    }

    private var ownTag: String? { ownPhone().map { NearbyPhones.tag("relay nearby paired phone", $0.key) } }
    private var seen = 0

    /// The paired phone came or went, or another one did.
    func refresh() {
        guard !open.isEmpty else { return }
        let own = ownPhone(), tag = ownTag
        var all: [SendModel.Device] = []
        if let own { all.append(.init(id: SendModel.own, name: own.name.capitalizedFirst, detail: own.connected ? "Your phone" : "Not connected", enabled: own.connected, phone: nil)) }
        for p in phones where tag == nil || p.paired != tag {
            all.append(.init(id: p.id, name: p.name, detail: KeptPhones.receivers.key(p.id) == nil ? "Nearby" : "Always accepts", enabled: true, phone: p))
        }
        let others = all.count - (own == nil ? 0 : 1)
        if others != seen { log.notice("other phones nearby: \(others)") }
        seen = others
        for o in open { o.model.show(all) }
    }

    // MARK: Sending

    private func choose(_ device: SendModel.Device, _ model: SendModel) {
        let delivery = Delivery(files: model.files, size: model.size, phone: device.name)
        delivery.onChange = { [weak self, weak delivery, weak model] in if let delivery { self?.changed(delivery, model) } }
        model.deliveries[device.id] = delivery
        model.shown = device.id
        deliveries.append(delivery)
        if let phone = device.phone { visit(phone, delivery) } else { sendToOwnPhone(delivery) }
    }

    private func visit(_ phone: PhoneBrowser.Phone, _ delivery: Delivery) {
        let files = delivery.files.map { PhoneVisit.File(url: $0, size: UInt64((try? $0.resourceValues(forKeys: [.fileSizeKey]).fileSize) ?? 0)) }
        let visit = PhoneVisit(files: files, kept: KeptPhones.receivers.key(phone.id), name: macName()) { [air] in
            if let c = Wire.connect(to: phone.addresses) { return .init(socket: c, mux: nil) }
            guard let device = phone.air, let mux = air.call(device) else { return nil }
            return .init(socket: mux.talk, mux: mux)
        }
        let name = phone.name, started = Date()
        visit.remember = { KeptPhones.receivers.keep($0, name: name, for: phone.id) }
        visit.join = { result, network, password in
            let addresses = result == 0 ? DirectNetwork.shared.visit(network, password) : []
            if addresses.isEmpty { DispatchQueue.main.async { delivery.hint = Sender.advice(result, name) } }
            return addresses
        }
        visit.leave = { DirectNetwork.shared.endVisit() }
        visit.onCode = { delivery.become(.comparing($0)) }
        visit.onStart = { delivery.become(.moving) }
        visit.onProgress = { delivery.progress($0, lost: $1) }
        visit.onEnd = { problem in
            log.notice("files to another phone: \(problem == nil ? "sent" : "not sent", privacy: .public), \(delivery.size / 1024) KB in \(Int(Date().timeIntervalSince(started) * 1000)) ms")
            guard !delivery.isOver else { return }
            guard let problem else { delivery.progress(delivery.size); delivery.become(.sent); return }
            delivery.become(.failed(Sender.words(problem, name, delivery.moved > 0)))
        }
        delivery.confirm = {
            delivery.become(.waiting("Waiting for \(name). \(files.count == 1 ? "The file has" : "The files have") to be accepted there."))
            visit.confirm()
        }
        delivery.cancel = {
            guard !delivery.isOver else { return }
            delivery.become(.cancelled)
            visit.cancel()
        }
        visit.start()
    }

    /// Why files go over Bluetooth, and what would be faster. The number is what the phone said about a network of its own.
    static func advice(_ result: UInt8, _ phone: String) -> String {
        switch result {
        case 1: return "To send much faster, turn on “Fast without shared Wi-Fi” in Relay on \(phone)."
        case 2: return "To send much faster, turn on Wi-Fi on \(phone)."
        case 4: return "To send much faster, connect this Mac to \(phone)’s hotspot, or turn the hotspot off."
        default: return "Sending over Bluetooth, which is slow."
        }
    }

    private static func words(_ p: PhoneVisit.Problem, _ phone: String, _ began: Bool) -> String {
        switch p {
        case .unreachable: return "Couldn’t reach \(phone). Open Relay on it and try again."
        case .declined: return "\(phone) didn’t accept."
        case .full: return "There isn’t enough space on \(phone)."
        case .busy: return "\(phone) is busy. Try again in a moment."
        case .locked: return "Unlock \(phone) and try again."
        case .notConfirmed: return "The code wasn’t confirmed, so nothing was sent."
        case .cannotOpen(let file): return "Relay couldn’t read “\(file)”."
        case .stopped: return "\(phone) stopped the transfer."
        case .notSaved: return "\(phone) couldn’t save the file."
        case .lost: return began ? "The connection to \(phone) was lost. Try again." : "Couldn’t send to \(phone). Try again."
        }
    }

    private func changed(_ d: Delivery, _ model: SendModel?) {
        model?.update(d)
        guard d.isOver else { return }
        // Not yet, because the list is being looked through while it is cancelled as a whole.
        DispatchQueue.main.async { self.deliveries.removeAll { $0 === d } }
        let o = open.first { $0.model === model }
        if case .failed(let why) = d.state, o == nil { tell(why) }
        if d.state == .sent, let o { closeSoon(o) }
    }

    /// Once everything has arrived, unless the user may want to click another phone.
    private func closeSoon(_ o: Open) {
        DispatchQueue.main.asyncAfter(deadline: .now() + 2.2) { [weak self] in
            guard let self, self.open.contains(where: { $0 === o }), o.model.deliveries.values.allSatisfy({ $0.state == .sent }) else { return }
            let more = o.model.devices.contains { $0.enabled && o.model.deliveries[$0.id] == nil }
            if more, o.window.frame.contains(NSEvent.mouseLocation) { self.closeSoon(o); return }
            NSAnimationContext.runAnimationGroup { $0.duration = 0.25; o.window.animator().alphaValue = 0 } completionHandler: { o.window.close() }
        }
    }
}

/// Takes keys without bringing Relay to the front.
final class SendPanel: NSPanel {
    var onClose: () -> Void = {}
    override var canBecomeKey: Bool { true }
    override func cancelOperation(_ sender: Any?) { close() }
    override func close() {
        super.close()
        onClose()
    }
}

final class SendModel: ObservableObject {
    static let own = "own"
    struct Device: Identifiable {
        let id: String, name: String, detail: String, enabled: Bool
        /// Nil for the paired phone.
        let phone: PhoneBrowser.Phone?
    }

    let files: [URL], size: UInt64
    @Published var devices: [Device] = []
    /// By device; the latest one for each.
    @Published var deliveries: [String: Delivery] = [:]
    /// The device the text at the bottom is about.
    @Published var shown: String?
    @Published var lookedLong = false
    var choose: (Device) -> Void = { _ in }
    var close: () -> Void = {}

    /// The phone under the pointer.
    @Published private(set) var pointedAt: String?
    /// Files that are to be seen flying into a phone.
    struct Flight: Identifiable {
        let id = UUID()
        let device: String
    }
    @Published private(set) var flights: [Flight] = []
    struct Picture { let image: NSImage, isIcon: Bool }
    @Published private(set) var picture: Picture

    init(files: [URL], size: UInt64) {
        self.files = files
        self.size = size
        _picture = Published(initialValue: Picture(image: NSWorkspace.shared.icon(forFile: files[0].path), isIcon: true))
        let wish = QLThumbnailGenerator.Request(fileAt: files[0], size: CGSize(width: 88, height: 108), scale: 2, representationTypes: .thumbnail)
        QLThumbnailGenerator.shared.generateBestRepresentation(for: wish) { [weak self] found, _ in
            if let found { DispatchQueue.main.async { self?.picture = Picture(image: found.nsImage, isIcon: false) } }
        }
    }

    var busy: Bool { deliveries.values.contains { !$0.isOver } }
    /// The files are with a phone, or on their way there.
    var away: Bool { deliveries.values.contains { $0.state == .moving || $0.state == .sent } }

    func point(_ id: String, _ over: Bool) {
        if over { pointedAt = id } else if pointedAt == id { pointedAt = nil }
    }

    /// A delivery has come further.
    func update(_ d: Delivery) {
        objectWillChange.send()
        guard d.state == .moving, let id = deliveries.first(where: { $0.value === d })?.key else { return }
        let flight = Flight(device: id)
        flights.append(flight)
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.7) { [weak self] in self?.flights.removeAll { $0.id == flight.id } }
    }

    /// A phone stays in the list while files go to it, also when it is locked and no longer shows itself.
    func show(_ all: [Device]) {
        let gone = devices.filter { old in deliveries[old.id].map { !$0.isOver } ?? false && !all.contains { $0.id == old.id } }
        devices = all + gone
        if let shown, !devices.contains(where: { $0.id == shown }) { self.shown = nil }
    }

    var name: String { files.count == 1 ? files[0].lastPathComponent : "\(files.count) files" }
    static func bytes(_ n: UInt64) -> String { ByteCountFormatter.string(fromByteCount: Int64(clamping: n), countStyle: .file) }
}

/// The files on the left, the phones on the right. A click on a phone sends the files over, and its screen fills up as they arrive.
struct SendView: View {
    @ObservedObject var model: SendModel
    @Environment(\.accessibilityReduceMotion) private var still
    @Environment(\.colorScheme) private var scheme

    var body: some View {
        VStack(spacing: 0) {
            HStack { CloseButton(action: model.close); Spacer() }
            stage.padding(.top, 2)
            footer.padding(.top, 18)
        }
        .padding(EdgeInsets(top: 14, leading: 16, bottom: 18, trailing: 16))
        .frame(width: 440)
        .fixedSize(horizontal: false, vertical: true)
        .overlayPreferenceValue(Places.self) { places in
            GeometryReader { area in
                ForEach(still ? [] : model.flights) { f in
                    if let from = places["files"], let to = places[f.device] {
                        Flight(picture: model.picture, from: area[from], to: area[to]).id(f.id)
                    }
                }
            }
            .allowsHitTesting(false).accessibilityHidden(true)
        }
        .background(scheme == .dark ? Color(red: 0.11, green: 0.114, blue: 0.133) : Color(red: 0.984, green: 0.984, blue: 0.992))
    }

    private var stage: some View {
        HStack(alignment: .top, spacing: model.devices.count > 1 ? 10 : 20) {
            VStack(spacing: 12) {
                FileCard(picture: model.picture, count: model.files.count)
                    .opacity(!model.away ? 1 : scheme == .dark ? 0.3 : 0.45).animation(.easeOut(duration: 0.3), value: model.away)
                    .anchorPreference(key: Places.self, value: .bounds) { ["files": $0] }
                    .frame(height: PhoneFace.size.height)
                    .offset(x: model.pointedAt == nil || still ? 0 : 7)
                    .animation(.spring(response: 0.35, dampingFraction: 0.7), value: model.pointedAt)
                Caption(name: model.name, detail: SendModel.bytes(model.size))
            }
            .frame(width: 104)
            .accessibilityElement(children: .combine)
            Trail(running: model.busy || !model.devices.contains(where: \.enabled)).frame(height: PhoneFace.size.height)
            if model.devices.isEmpty {
                PhoneFace(name: nil).opacity(0.3).frame(width: 96).accessibilityLabel("Looking for phones")
            } else if model.devices.count > 2 {
                // The next phone fades out at the edge, so that it's clear there are more.
                ScrollView(.horizontal) { phones.padding(.top, 6).padding(.trailing, 16) }.scrollIndicators(.never)
                    .mask(LinearGradient(stops: [.init(color: .black, location: 0.86), .init(color: .clear, location: 1)], startPoint: .leading, endPoint: .trailing))
                    .padding(EdgeInsets(top: -6, leading: 0, bottom: 0, trailing: -16))
            } else {
                phones
            }
        }
        .frame(maxWidth: .infinity)
    }

    private var phones: some View {
        HStack(alignment: .top, spacing: 4) {
            ForEach(model.devices) { d in
                DeviceButton(device: d, delivery: model.deliveries[d.id], point: { model.point(d.id, $0) }) { model.choose(d) }
            }
        }
    }

    @ViewBuilder private var footer: some View {
        if let id = model.shown, let delivery = model.deliveries[id] {
            DeliveryFooter(delivery: delivery)
        } else {
            Text(hint).foregroundStyle(.secondary).multilineTextAlignment(.center).frame(maxWidth: .infinity, minHeight: 30)
        }
    }

    private var hint: String {
        if model.devices.contains(where: { $0.phone != nil }) { return "Choose a phone. Other people’s phones ask first." }
        if model.devices.contains(where: \.enabled) { return "Click your phone to send" }
        return model.lookedLong ? "Open Relay on a phone to find it here. No shared Wi-Fi is needed." : "Looking for phones…"
    }
}

/// Where the files and the phones' screens are, for files that fly from one to the other.
private struct Places: PreferenceKey {
    static let defaultValue: [String: Anchor<CGRect>] = [:]
    static func reduce(value: inout [String: Anchor<CGRect>], nextValue: () -> [String: Anchor<CGRect>]) { value.merge(nextValue()) { $1 } }
}

private struct Caption: View {
    let name: String, detail: String
    var body: some View {
        VStack(spacing: 2) {
            Text(name).fontWeight(.medium).lineLimit(1).truncationMode(.middle).help(name)
            Text(detail).font(.callout).foregroundStyle(.secondary).lineLimit(1)
        }
    }
}

private struct CloseButton: View {
    let action: () -> Void
    @State private var over = false
    var body: some View {
        Button(action: action) {
            Image(systemName: "xmark").font(.system(size: 10, weight: .bold)).foregroundStyle(over ? .primary : .secondary)
                .frame(width: 26, height: 26).background(.primary.opacity(over ? 0.14 : 0.07), in: Circle()).contentShape(Circle())
        }
        .buttonStyle(.plain).onHover { over = $0 }.accessibilityLabel("Close")
    }
}

/// A picture of the file, or its icon. Several files are a small pile.
private struct FileCard: View {
    let picture: SendModel.Picture, count: Int
    var body: some View {
        ZStack {
            if count > 1 {
                ForEach([8.0, 4.0], id: \.self) { angle in
                    sheet.fill(.background).overlay(sheet.fill(.primary.opacity(angle == 8 ? 0.16 : 0.1))).overlay(sheet.strokeBorder(.primary.opacity(0.15), lineWidth: 0.5))
                        .frame(width: 74, height: 96).rotationEffect(.degrees(angle))
                }
            }
            Image(nsImage: picture.image).resizable().scaledToFit()
                .clipShape(RoundedRectangle(cornerRadius: picture.isIcon ? 0 : 7, style: .continuous))
                .overlay { if !picture.isIcon { sheet.strokeBorder(.primary.opacity(0.2), lineWidth: 0.5) } }
                .shadow(color: .black.opacity(picture.isIcon ? 0 : 0.14), radius: 5, y: 2)
                .frame(maxWidth: 88, maxHeight: 108)
        }
    }
    private var sheet: RoundedRectangle { RoundedRectangle(cornerRadius: 7, style: .continuous) }
}

/// Three dots, which run towards the phones while something is on its way.
private struct Trail: View {
    let running: Bool
    @Environment(\.accessibilityReduceMotion) private var still

    var body: some View {
        TimelineView(.animation(minimumInterval: 1 / 60, paused: !running || still)) { time in
            HStack(spacing: 7) {
                ForEach(0..<3, id: \.self) { i in
                    let glow = !running ? 0 : still ? 1 : glow(time.date.timeIntervalSinceReferenceDate - Double(i) * 0.14)
                    Circle().fill(.primary.opacity(0.18 + 0.82 * glow)).frame(width: 6, height: 6)
                        .scaleEffect(1 + 0.25 * glow).offset(x: still ? 0 : 3 * glow)
                }
            }
        }
        .accessibilityHidden(true)
    }

    private func glow(_ t: Double) -> Double {
        let part = t.truncatingRemainder(dividingBy: 1)
        return part < 0.7 ? pow(sin(part / 0.7 * .pi), 2) : 0
    }
}

/// The files on their way into a phone.
private struct Flight: View {
    let picture: SendModel.Picture, from: CGRect, to: CGRect
    @State private var off = false
    private struct Pose { var part = 0.0, lift = 0.0, scale = 1.0, opacity = 1.0 }

    var body: some View {
        FileCard(picture: picture, count: 1)
            .keyframeAnimator(initialValue: Pose(), trigger: off) { card, p in
                card.scaleEffect(p.scale).opacity(p.opacity)
                    .position(x: from.midX + (to.midX - from.midX) * p.part, y: from.midY + (to.midY - from.midY) * p.part - p.lift)
            } keyframes: { _ in
                KeyframeTrack(\.part) { CubicKeyframe(1, duration: 0.55) }
                KeyframeTrack(\.lift) { CubicKeyframe(18, duration: 0.25); CubicKeyframe(0, duration: 0.3) }
                KeyframeTrack(\.scale) { CubicKeyframe(0.8, duration: 0.25); CubicKeyframe(0.4, duration: 0.3) }
                KeyframeTrack(\.opacity) { LinearKeyframe(1, duration: 0.45); LinearKeyframe(0, duration: 0.15) }
            }
            .onAppear { off = true }
    }
}

/// What happens with the phone that was clicked last.
private struct DeliveryFooter: View {
    @ObservedObject var delivery: Delivery

    var body: some View {
        VStack(spacing: 10) {
            if case .comparing(let code) = delivery.state {
                Text("Does \(delivery.phone) show this code?").font(.headline)
                Text(code.prefix(3) + " " + code.suffix(3)).font(.system(size: 32, weight: .semibold)).monospacedDigit().tracking(1)
                    .accessibilityLabel(code.map(String.init).joined(separator: " "))
                Text("Only send if it’s the same. The phone has to accept, too.").foregroundStyle(.secondary)
                HStack(spacing: 8) {
                    Button("Cancel") { delivery.cancel() }.buttonStyle(Pill())
                    Button("Send") { delivery.confirm() }.buttonStyle(Pill(main: true)).keyboardShortcut(.defaultAction)
                }
                .padding(.top, 4)
            } else {
                HStack(spacing: 12) {
                    Text(text).foregroundStyle(failed ? .primary : .secondary).monospacedDigit()
                    if !delivery.isOver { Button("Cancel") { delivery.cancel() }.buttonStyle(Pill()) }
                }
                .frame(minHeight: 30)
                if let hint = delivery.hint, !delivery.isOver { Text(hint).font(.callout).foregroundStyle(.secondary) }
            }
        }
        .multilineTextAlignment(.center)
        .fixedSize(horizontal: false, vertical: true)
        .frame(maxWidth: .infinity)
    }

    private var failed: Bool { if case .failed = delivery.state { return true } else { return false } }

    private var text: String {
        switch delivery.state {
        case .connecting: return "Connecting…"
        case .comparing: return ""
        case .waiting(let what): return what
        case .moving: return delivery.lost ? "Reconnecting…" : "\(SendModel.bytes(delivery.moved)) of \(SendModel.bytes(delivery.size))"
        case .sent: return "Sent"
        case .cancelled: return "Cancelled"
        case .failed(let why): return why
        }
    }
}

private struct Pill: ButtonStyle {
    var main = false
    func makeBody(configuration: Configuration) -> some View {
        configuration.label.fontWeight(.medium).foregroundStyle(main ? .white : .primary).padding(.horizontal, main ? 20 : 14).frame(height: 30)
            .background(main ? Color.relay : .primary.opacity(0.08), in: Capsule()).opacity(configuration.isPressed ? 0.7 : 1).contentShape(Capsule())
    }
}

private struct DeviceButton: View {
    let device: SendModel.Device, delivery: Delivery?, point: (Bool) -> Void, choose: () -> Void

    var body: some View {
        if let delivery { Watched(device: device, delivery: delivery, point: point, choose: choose) } else {
            Choice(device: device, state: nil, part: 0, point: point, choose: choose)
        }
    }

    private struct Watched: View {
        let device: SendModel.Device
        @ObservedObject var delivery: Delivery
        let point: (Bool) -> Void, choose: () -> Void
        /// The values themselves, because SwiftUI only draws a phone again when one of them is another.
        var body: some View { Choice(device: device, state: delivery.state, part: delivery.part, point: point, choose: choose) }
    }

    private struct Choice: View {
        let device: SendModel.Device, state: Delivery.State?, part: Double, point: (Bool) -> Void, choose: () -> Void
        @State private var over = false
        @Environment(\.accessibilityReduceMotion) private var still
        private var busy: Bool { state.map { !$0.isOver } ?? false }
        /// Those that have the files don't get them twice by accident.
        private var open: Bool { device.enabled && !busy && state != .sent }

        var body: some View {
            Button { if open { choose() } } label: {
                VStack(spacing: 12) {
                    PhoneFace(name: device.id, state: state, part: part, inviting: over && open)
                        .offset(y: over && open && !still ? -4 : 0)
                        .animation(.spring(response: 0.3, dampingFraction: 0.65), value: over && open)
                    Caption(name: device.name, detail: detail)
                }
                .frame(width: 96)
                .contentShape(Rectangle())
            }
            .buttonStyle(Press())
            .opacity(device.enabled || state != nil ? 1 : 0.45)
            .disabled(!device.enabled && !busy)
            .onHover { over = $0; point($0 && open) }
            .onChange(of: open) { point(over && open) }
            .accessibilityElement(children: .ignore)
            .accessibilityAddTraits(.isButton)
            .accessibilityLabel("\(device.name), \(spoken)")
            .accessibilityAction { if open { choose() } }
        }

        private var detail: String {
            switch state {
            case .comparing: return "Compare codes"
            case .waiting: return "Waiting…"
            case .failed: return "Not sent"
            default: return device.detail
            }
        }

        private var spoken: String {
            switch state {
            case .connecting: return "Connecting"
            case .moving: return "\(Int(part * 100))%"
            case .sent: return "Sent"
            default: return detail
            }
        }
    }

    private struct Press: ButtonStyle {
        func makeBody(configuration: Configuration) -> some View {
            configuration.label.scaleEffect(configuration.isPressed ? 0.97 : 1).animation(.easeOut(duration: 0.12), value: configuration.isPressed)
        }
    }
}

/// A phone, whose screen shows how far the files are.
private struct PhoneFace: View {
    static let size = CGSize(width: 64, height: 132)
    /// Where files fly to; nil for a phone that isn't there yet.
    let name: String?
    var state: Delivery.State?, part = 0.0, inviting = false
    @Environment(\.accessibilityReduceMotion) private var still
    @Environment(\.colorScheme) private var scheme

    private var metal: Color { scheme == .dark ? Color(white: inviting ? 1 : 0.86) : Color(white: inviting ? 0.08 : 0.2) }
    private var full: Double { state == .sent ? 1 : state == .moving ? part : 0 }
    private var preparing: Bool {
        switch state {
        case .connecting, .comparing, .waiting: return true
        default: return false
        }
    }

    var body: some View {
        RoundedRectangle(cornerRadius: 17, style: .continuous).strokeBorder(metal, lineWidth: 2.5)
            .background(alignment: .topTrailing) { buttons }
            .overlay { screen.padding(5) }
            .frame(width: Self.size.width, height: Self.size.height)
            .phaseAnimator([1, 1.05, 1], trigger: state == .sent) { phone, scale in phone.scaleEffect(still || state != .sent ? 1 : scale) }
            .anchorPreference(key: Places.self, value: .bounds) { place in name.map { [$0: place] } ?? [:] }
    }

    private var buttons: some View {
        VStack(spacing: 7) {
            ForEach([12.0, 24.0], id: \.self) { h in
                UnevenRoundedRectangle(cornerRadii: .init(bottomTrailing: 2, topTrailing: 2)).fill(metal).frame(width: 3, height: h)
            }
        }
        .offset(x: 3, y: 30)
    }

    private var screen: some View {
        ZStack {
            Color(red: 0.043, green: 0.047, blue: 0.063)
            if preparing { Breath() }
            GeometryReader { g in
                Color.relay.offset(y: g.size.height * (1 - full))
                    .animation(state == .sent ? .easeInOut(duration: 0.4) : .linear(duration: 0.2), value: full)
            }
            content.foregroundStyle(.white)
            Circle().fill(Color(white: 0.86)).frame(width: 6, height: 6).frame(maxHeight: .infinity, alignment: .top).padding(.top, 6)
        }
        .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
        .accessibilityHidden(true)
    }

    @ViewBuilder private var content: some View {
        switch state {
        case .moving: Text("\(Int(part * 100))%").font(.system(size: 15, weight: .medium)).monospacedDigit()
        case .sent: Tick()
        case .failed where !inviting: Image(systemName: "exclamationmark").font(.system(size: 20, weight: .semibold))
        case nil, .cancelled, .failed:
            Image(systemName: "arrow.right").font(.system(size: 18, weight: .semibold))
                .opacity(inviting ? 1 : 0).offset(x: inviting || still ? 0 : -8).animation(.easeOut(duration: 0.22), value: inviting)
        default: EmptyView()
        }
    }

    /// While there is nothing to measure yet.
    private struct Breath: View {
        @Environment(\.accessibilityReduceMotion) private var still
        var body: some View {
            TimelineView(.animation(minimumInterval: 1 / 30, paused: still)) { time in
                Color.relay.opacity(still ? 0.3 : 0.24 - 0.16 * cos(time.date.timeIntervalSinceReferenceDate * .pi * 1.4))
            }
        }
    }

    private struct Tick: View {
        @Environment(\.accessibilityReduceMotion) private var still
        @State private var drawn = false
        var body: some View {
            Path { p in p.move(to: .init(x: 1, y: 10)); p.addLine(to: .init(x: 7.5, y: 16.5)); p.addLine(to: .init(x: 20, y: 3)) }
                .trim(from: 0, to: drawn || still ? 1 : 0).stroke(style: .init(lineWidth: 3, lineCap: .round, lineJoin: .round))
                .frame(width: 21, height: 18)
                .onAppear { withAnimation(.easeOut(duration: 0.3).delay(0.3)) { drawn = true } }
        }
    }
}

extension Color {
    /// The logo's blue.
    static let relay = Color(red: 31 / 255, green: 94 / 255, blue: 1)
}
