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
    /// Its Bluetooth connection.
    var ownDevice: () -> UUID? = { nil }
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
        air.own = { [weak self] in self?.ownDevice() }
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
        let window = SendPanel(contentRect: .zero, styleMask: [.titled, .closable, .nonactivatingPanel], backing: .buffered, defer: false)
        window.title = "Send with Relay"
        window.level = .floating
        window.hidesOnDeactivate = false
        window.isReleasedWhenClosed = false
        window.collectionBehavior = [.moveToActiveSpace, .fullScreenAuxiliary]
        let o = Open(window, model)
        model.choose = { [weak self, weak model] in if let model { self?.choose($0, model) } }
        model.close = { [weak window] in window?.close() }
        window.onClose = { [weak self] in self?.closed(o) }
        let host = NSHostingController(rootView: SendView(model: model))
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

    private var seen = 0

    /// The paired phone came or went, or another one did.
    func refresh() {
        guard !open.isEmpty else { return }
        let own = ownPhone(), tag = own.map { NearbyPhones.tag("relay nearby paired phone", $0.key) }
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
        model?.objectWillChange.send()
        guard d.isOver else { return }
        // Not yet, because the list is being looked through while it is cancelled as a whole.
        DispatchQueue.main.async { self.deliveries.removeAll { $0 === d } }
        let o = open.first { $0.model === model }
        if case .failed(let why) = d.state, o == nil { tell(why) }
        if d.state == .sent, let o { closeSoon(o) }
    }

    /// Once everything has arrived, unless the user is still busy with the window.
    private func closeSoon(_ o: Open) {
        DispatchQueue.main.asyncAfter(deadline: .now() + 3) { [weak self] in
            guard let self, self.open.contains(where: { $0 === o }), o.model.deliveries.values.allSatisfy({ $0.state == .sent }) else { return }
            if o.window.frame.contains(NSEvent.mouseLocation) { self.closeSoon(o) } else { o.window.close() }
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

    init(files: [URL], size: UInt64) { self.files = files; self.size = size }

    /// A phone stays in the list while files go to it, also when it is locked and no longer shows itself.
    func show(_ all: [Device]) {
        let gone = devices.filter { old in deliveries[old.id].map { !$0.isOver } ?? false && !all.contains { $0.id == old.id } }
        devices = all + gone
        if let shown, !devices.contains(where: { $0.id == shown }) { self.shown = nil }
    }

    var name: String { files.count == 1 ? files[0].lastPathComponent : "\(files.count) files" }
    static func bytes(_ n: UInt64) -> String { ByteCountFormatter.string(fromByteCount: Int64(clamping: n), countStyle: .file) }
}

struct SendView: View {
    @ObservedObject var model: SendModel

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            HStack(spacing: 12) {
                Thumbnail(url: model.files[0]).accessibilityHidden(true)
                VStack(alignment: .leading, spacing: 2) {
                    Text(model.name).font(.headline).lineLimit(1).truncationMode(.middle)
                    Text(SendModel.bytes(model.size)).foregroundStyle(.secondary)
                }
            }
            .padding(16)
            Divider()
            devices
            Divider()
            footer.padding(16)
        }
        .frame(width: 440)
        .fixedSize(horizontal: false, vertical: true)
    }

    @ViewBuilder private var devices: some View {
        let rows = stride(from: 0, to: model.devices.count, by: 4).map { Array(model.devices[$0..<min($0 + 4, model.devices.count)]) }
        let all = VStack(spacing: 16) {
            ForEach(rows, id: \.first!.id) { row in
                HStack(alignment: .top, spacing: 0) {
                    ForEach(row) { d in DeviceButton(device: d, delivery: model.deliveries[d.id]) { model.choose(d) } }
                }
            }
        }
        .frame(maxWidth: .infinity)
        .padding(.vertical, 16)
        if model.devices.isEmpty {
            ProgressView().controlSize(.small).frame(maxWidth: .infinity, minHeight: 148)
        } else if rows.count > 2 {
            ScrollView { all }.frame(height: 330)
        } else {
            all
        }
    }

    @ViewBuilder private var footer: some View {
        if let id = model.shown, let delivery = model.deliveries[id] {
            DeliveryFooter(delivery: delivery, close: model.close)
        } else {
            Text(hint).foregroundStyle(.secondary).frame(maxWidth: .infinity, minHeight: 32, alignment: .leading)
        }
    }

    private var hint: String {
        if model.devices.contains(where: { $0.phone != nil }) { return "Click a phone to send. Other phones ask before anything arrives." }
        let own = model.devices.contains(where: \.enabled) ? "Click your phone to send. " : ""
        return own + (model.lookedLong ? "To send to another phone, open Relay on it. No shared Wi-Fi is needed." : "Looking for other phones with Relay…")
    }
}

/// What happens with the phone that was clicked last.
private struct DeliveryFooter: View {
    @ObservedObject var delivery: Delivery
    let close: () -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            if case .comparing(let code) = delivery.state {
                Text("Does \(delivery.phone) show this code?").font(.headline)
                Text(code.prefix(3) + " " + code.suffix(3)).font(.system(size: 34, weight: .semibold, design: .monospaced))
                    .frame(maxWidth: .infinity).accessibilityLabel(code.map(String.init).joined(separator: " "))
                Text("Only send if it’s the same. The phone has to accept, too.").foregroundStyle(.secondary)
            }
            HStack(spacing: 8) {
                VStack(alignment: .leading, spacing: 2) {
                    if let text { Text(text).foregroundStyle(failed ? .primary : .secondary).monospacedDigit().fixedSize(horizontal: false, vertical: true) }
                    if let hint = delivery.hint, !delivery.isOver { Text(hint).font(.callout).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true) }
                }
                Spacer(minLength: 8)
                if case .comparing = delivery.state {
                    Button("Cancel") { delivery.cancel() }
                    Button("Send") { delivery.confirm() }.keyboardShortcut(.defaultAction).buttonStyle(.borderedProminent)
                } else if delivery.isOver {
                    Button("Done") { close() }.keyboardShortcut(.defaultAction)
                } else {
                    Button("Cancel") { delivery.cancel() }
                }
            }
            .frame(minHeight: 32)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    private var failed: Bool { if case .failed = delivery.state { return true } else { return false } }

    private var text: String? {
        switch delivery.state {
        case .connecting: return "Connecting to \(delivery.phone)…"
        case .comparing: return nil
        case .waiting(let what): return what
        case .moving: return (delivery.lost ? "Reconnecting… " : "") + "\(SendModel.bytes(delivery.moved)) of \(SendModel.bytes(delivery.size))"
        case .sent: return "Sent to \(delivery.phone)."
        case .cancelled: return "Cancelled. Click a phone to send."
        case .failed(let why): return why
        }
    }
}

private struct DeviceButton: View {
    let device: SendModel.Device, delivery: Delivery?, choose: () -> Void

    var body: some View {
        if let delivery { Watched(device: device, delivery: delivery, choose: choose) } else { Face(device: device, state: nil, part: 0, choose: choose) }
    }

    private struct Watched: View {
        let device: SendModel.Device
        @ObservedObject var delivery: Delivery
        let choose: () -> Void
        /// The values themselves, because SwiftUI only draws a face again when one of them is another.
        var body: some View { Face(device: device, state: delivery.state, part: delivery.part, choose: choose) }
    }

    private struct Face: View {
        let device: SendModel.Device, state: Delivery.State?, part: Double, choose: () -> Void
        private var busy: Bool { state.map { !$0.isOver } ?? false }

        var body: some View {
            Button { if !busy { choose() } } label: {
                VStack(spacing: 4) {
                    ZStack {
                        Circle().fill((device.phone == nil ? Color.blue : .purple).gradient).frame(width: 64, height: 64)
                        PhoneShape().stroke(.white, style: .init(lineWidth: 2.5, lineCap: .round, lineJoin: .round)).frame(width: 20, height: 34)
                        ring
                    }
                    .frame(width: 80, height: 80)
                    .overlay(alignment: .bottomTrailing) { badge }
                    Text(device.name).lineLimit(2).multilineTextAlignment(.center)
                    Text(detail).font(.caption).foregroundStyle(.secondary).monospacedDigit().lineLimit(1)
                }
                .frame(width: 96)
                .contentShape(Rectangle())
            }
            .buttonStyle(Press())
            .opacity(device.enabled || busy ? 1 : 0.45)
            .disabled(!device.enabled && !busy)
            .accessibilityElement(children: .ignore)
            .accessibilityAddTraits(.isButton)
            .accessibilityLabel("\(device.name), \(detail)")
            .accessibilityAction { if !busy, device.enabled { choose() } }
        }

        @ViewBuilder private var ring: some View {
            if busy {
                Circle().stroke(.quaternary, lineWidth: 4).frame(width: 76, height: 76)
                if state == .moving {
                    Circle().trim(from: 0, to: part).stroke(.blue, style: .init(lineWidth: 4, lineCap: .round))
                        .rotationEffect(.degrees(-90)).frame(width: 76, height: 76).animation(.linear(duration: 0.15), value: part)
                } else { Turning() }
            }
        }

        @ViewBuilder private var badge: some View {
            switch state {
            case .sent: Image(systemName: "checkmark.circle.fill").font(.system(size: 22)).foregroundStyle(.white, .green)
            case .failed: Image(systemName: "exclamationmark.circle.fill").font(.system(size: 22)).foregroundStyle(.white, .orange)
            default: EmptyView()
            }
        }

        private var detail: String {
            switch state {
            case .connecting: return "Connecting…"
            case .comparing: return "Compare codes"
            case .waiting: return "Waiting…"
            case .moving: return "\(Int(part * 100))%"
            case .sent: return "Sent"
            case .failed: return "Not sent"
            case .cancelled, nil: return device.detail
            }
        }
    }

    private struct Press: ButtonStyle {
        func makeBody(configuration: Configuration) -> some View {
            configuration.label.scaleEffect(configuration.isPressed ? 0.95 : 1).animation(.easeOut(duration: 0.12), value: configuration.isPressed)
        }
    }

    /// While there is nothing to measure yet.
    private struct Turning: View {
        @Environment(\.accessibilityReduceMotion) private var still
        @State private var on = false
        var body: some View {
            Circle().trim(from: 0, to: 0.25).stroke(.blue, style: .init(lineWidth: 4, lineCap: .round)).frame(width: 76, height: 76)
                .rotationEffect(.degrees(on ? 270 : -90))
                .animation(still ? nil : .linear(duration: 1).repeatForever(autoreverses: false), value: on)
                .onAppear { on = !still }
        }
    }
}

/// A plain phone with its camera.
private struct PhoneShape: Shape {
    func path(in r: CGRect) -> Path {
        var p = Path(roundedRect: r, cornerRadius: r.width * 0.24)
        p.addEllipse(in: CGRect(x: r.midX - 0.6, y: r.minY + r.height * 0.13, width: 1.2, height: 1.2))
        return p
    }
}

/// A small picture of the file, or its icon.
private struct Thumbnail: View {
    let url: URL
    @State private var picture: NSImage?

    var body: some View {
        Image(nsImage: picture ?? NSWorkspace.shared.icon(forFile: url.path)).resizable().scaledToFit().frame(width: 44, height: 44)
            .task {
                let wish = QLThumbnailGenerator.Request(fileAt: url, size: CGSize(width: 44, height: 44), scale: 2, representationTypes: .thumbnail)
                picture = try? await QLThumbnailGenerator.shared.generateBestRepresentation(for: wish).nsImage
            }
    }
}
