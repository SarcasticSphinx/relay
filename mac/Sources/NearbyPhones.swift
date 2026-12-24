import AppKit
import CryptoKit
import dnssd
import SwiftUI

/// Files from other people's phones: shows this Mac to phones on the same network, and asks the user before anything arrives.
final class NearbyPhones {
    private let server = NearbyServer(), air = AirHost()
    private var name = "Mac", paired: Data?, service: DNSServiceRef?
    private var panel: NSPanel?
    var cards = Cards()
    private var arriving: [(request: NearbyServer.Request, line: String)] = []

    var isOn: Bool {
        get { UserDefaults.standard.object(forKey: "receiveNearby") as? Bool ?? true }
        set { UserDefaults.standard.set(newValue, forKey: "receiveNearby"); restart() }
    }

    init() {
        server.knownKey = { KeptPhones.senders.key($0.hex) }
        server.remember = { KeptPhones.senders.keep($1, name: $2, for: $0.hex) }
        server.hasRoom = { FileSharing.hasRoom(for: $0) }
        server.create = { id in
            let fm = FileManager.default, folder = FileSharing.folder
            // Left behind if Relay was closed in the middle of a file.
            for old in (try? fm.contentsOfDirectory(atPath: folder.path)) ?? []
            where old.range(of: "^\\.relay-n[0-9a-f]{8}\\.part$", options: .regularExpression) != nil {
                let url = folder.appendingPathComponent(old), changed = (try? fm.attributesOfItem(atPath: url.path))?[.modificationDate] as? Date
                if let changed, Date().timeIntervalSince(changed) > 3600 { try? fm.removeItem(at: url) }
            }
            let file = folder.appendingPathComponent(".relay-n\(id.hex).part")
            guard fm.createFile(atPath: file.path, contents: nil, attributes: [.posixPermissions: 0o600]) else { throw CocoaError(.fileWriteUnknown) }
            return file
        }
        server.keep = { try FileSharing.keep($0, as: $1) }
        server.join = { result, name, password in result == 0 ? DirectNetwork.shared.visit(name, password) : [] }
        server.leave = { DirectNetwork.shared.endVisit() }
        air.onVisitor = { [weak self] mux, from in self?.server.welcome(mux, from) }
        server.onRequest = { [weak self] in self?.ask($0) }
        server.onArriving = { [weak self] request in
            self?.followKnown(request)
        }
    }

    // MARK: Being found

    /// `pairedWith` lets this Mac's own phone recognize it in the list.
    func announce(as name: String, pairedWith key: Data?) {
        self.name = name
        paired = key
        restart()
    }

    /// The user opened Relay. For a while, phones without a shared network can find this Mac, too.
    func opened() {
        guard isOn else { return }
        air.show(for: 600) { [weak self] channel in
            About(channel: channel, id: KeptPhones.ownId, paired: self?.paired.map { NearbyPhones.tag("relay nearby paired", $0) }, name: self?.name ?? "Mac")
        }
    }

    /// While Android looks for this Mac to link the two, nothing else may be sent out.
    func hold(_ on: Bool) { air.paused = on }

    private func restart() {
        if !isOn { air.hide() }
        if let service { DNSServiceRefDeallocate(service) }
        service = nil
        server.stop()
        guard isOn, let port = server.start() else { return }
        var text = Data()
        func put(_ s: String) { text.append(UInt8(s.utf8.count)); text.append(contentsOf: s.utf8) }
        put("id=\(KeptPhones.ownId)")
        if let paired { put("p=\(NearbyPhones.tag("relay nearby paired", paired))") }
        var shown = name
        while shown.utf8.count > 63 { shown.removeLast() } // the longest name the network allows
        let problem = text.withUnsafeBytes {
            DNSServiceRegister(&service, 0, 0, shown, "_relay-share._tcp", nil, nil, port.bigEndian, UInt16($0.count), $0.baseAddress, { _, _, error, _, _, _, _ in
                log.notice("shown to nearby phones: \(error == kDNSServiceErr_NoError ? "yes" : "no, \(error)", privacy: .public)")
            }, nil)
        }
        guard problem == kDNSServiceErr_NoError, let service else { return log.error("can't be shown to nearby phones: \(problem)") }
        DNSServiceSetDispatchQueue(service, .main)
    }

    /// Tells a paired phone and Mac apart from others, and nobody else can link the two.
    static func tag(_ what: String, _ key: Data) -> String { Data(SHA256.hash(data: Data(what.utf8) + key).prefix(8)).hex }

    var remembersPhones: Bool { !KeptPhones.senders.isEmpty }
    func forgetPhones() { KeptPhones.senders.forget() }

    // MARK: Files on their way

    /// For the menu.
    var activity: [String] { arriving.map(\.line) }
    func cancelAll() { arriving.forEach { cards.drop($0.request); $0.request.cancel() } }

    /// Files from a phone that is always accepted have a card.
    private func followKnown(_ r: NearbyServer.Request) {
        let name = r.count == 1 ? "A file from \(r.phone)" : "\(r.count) files from \(r.phone)"
        cards.start(r, name, r.size)
        follow(r) { [weak self] file, part in
            self?.cards.move(r, r.count == 1 && !file.isEmpty ? file : name, UInt64(part * Double(r.size)), lost: false)
        } end: { [weak self] files, complete in
            log.notice("files from a known phone: \(files.count), all: \(complete)")
            if complete, !files.isEmpty { self?.cards.arrived(r, r.size, files) } else {
                self?.cards.fail(r, "The transfer from \(r.phone) stopped." + (files.isEmpty ? "" : " \(files.count) of \(r.count) files are in your Downloads."))
            }
        }
    }

    private func follow(_ request: NearbyServer.Request, progress: @escaping (String, Double) -> Void, end: @escaping ([URL], Bool) -> Void) {
        arriving.append((request, "Receiving from \(request.phone)"))
        request.onProgress = { [weak self] name, moved in
            let part = request.size == 0 ? 1 : Double(moved) / Double(request.size)
            if let self, let i = self.arriving.firstIndex(where: { $0.request === request }) {
                self.arriving[i].line = "Receiving \(name) from \(request.phone): \(Int(part * 100))%"
            }
            progress(name, part)
        }
        request.onEnd = { [weak self] files, complete in
            self?.arriving.removeAll { $0.request === request }
            end(files, complete)
        }
    }

    // MARK: Asking

    private func ask(_ request: NearbyServer.Request) {
        log.notice("a phone wants to send \(request.count) files, \(request.size / 1024) KB")
        let model = RequestModel(request)
        model.answer = { [weak self] accepted in
            guard accepted else {
                request.answer(.decline)
                self?.hide()
                return
            }
            model.phase = .receiving(0)
            self?.follow(request) { model.phase = .receiving($1) } end: { files, complete in
                log.notice("files from another phone: \(files.count), all: \(complete)")
                model.phase = complete ? .done(files) : .stopped(files)
                if self?.model !== model { self?.cards.arrived(request, request.size, files) } // its window was put away
                if complete { DispatchQueue.main.asyncAfter(deadline: .now() + 20) { if self?.model === model { self?.hide() } } }
            }
            request.answer(model.always ? .always : .accept)
        }
        // The phone's user gave up, or nobody answered here.
        request.onEnd = { [weak self] _, _ in if self?.model === model { self?.hide() } }
        model.close = { [weak self] in self?.hide() }
        show(model)
        NSSound(named: "Glass")?.play()
    }

    private weak var model: RequestModel?

    /// In the corner like a notification, without taking the keyboard from the app in front.
    private func show(_ model: RequestModel) {
        hide()
        self.model = model
        let p = NSPanel(contentRect: .zero, styleMask: [.titled, .fullSizeContentView, .nonactivatingPanel], backing: .buffered, defer: false)
        p.titleVisibility = .hidden
        p.titlebarAppearsTransparent = true
        p.isMovableByWindowBackground = true
        p.level = .floating
        p.hidesOnDeactivate = false
        p.isReleasedWhenClosed = false
        p.collectionBehavior = [.canJoinAllSpaces, .fullScreenAuxiliary]
        p.title = "Relay"
        let host = NSHostingView(rootView: RequestView(model: model))
        host.safeAreaRegions = [] // the title bar is only there to round and shade the window
        p.contentView = host
        p.setContentSize(host.fittingSize)
        p.toCorner()
        panel = p
        p.orderFrontRegardless()
    }

    private func hide() {
        panel?.close()
        panel = nil
        model = nil
    }
}

final class RequestModel: ObservableObject {
    enum Phase { case asking, receiving(Double), done([URL]), stopped([URL]) }
    @Published var phase = Phase.asking
    @Published var always = false
    let request: NearbyServer.Request
    var answer: (Bool) -> Void = { _ in }
    var close: () -> Void = {}
    init(_ request: NearbyServer.Request) { self.request = request }

    var what: String { (request.count == 1 ? "a file" : "\(request.count) files") + " (\(size))" }
    var size: String { ByteCountFormatter.string(fromByteCount: Int64(clamping: request.size), countStyle: .file) }
}

struct RequestView: View {
    @ObservedObject var model: RequestModel
    private var phone: String { model.request.phone }
    private var step: Int {
        switch model.phase { case .asking: 0; case .receiving: 1; case .done: 2; case .stopped: 3 }
    }

    var body: some View {
        HStack(alignment: .top, spacing: 14) {
            Image(nsImage: NSApp.applicationIconImage).resizable().frame(width: 44, height: 44).accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 10) {
                switch model.phase {
                case .asking:
                    Text("\(phone) wants to send you \(model.what)").font(.headline)
                    Text(model.request.code.prefix(3) + " " + model.request.code.suffix(3)).font(.system(size: 32, weight: .medium)).monospacedDigit()
                    Text("Accept only if the phone shows the same code.").foregroundStyle(.secondary)
                    Toggle("Always accept from this phone", isOn: $model.always)
                    HStack {
                        Spacer()
                        Button("Decline") { model.answer(false) }
                        Button("Accept") { model.answer(true) }.buttonStyle(.borderedProminent)
                    }
                case .receiving(let part):
                    Text("Receiving from \(phone)").font(.headline)
                    Bar(part: min(part, 1))
                    Text(part == 0 ? "Waiting for the phone" : "\(ByteCountFormatter.string(fromByteCount: Int64(part * Double(model.request.size)), countStyle: .file)) of \(model.size)")
                        .monospacedDigit().foregroundStyle(.secondary)
                    HStack {
                        Spacer()
                        Button("Hide") { model.close() }
                        Button("Cancel") { model.request.cancel() }
                    }
                case .done(let files):
                    Text("Received from \(phone)").font(.headline)
                    Text(files.count == 1 ? files[0].lastPathComponent : "\(files.count) files in Downloads").lineLimit(1).truncationMode(.middle).foregroundStyle(.secondary)
                    HStack {
                        Spacer()
                        Button("Show in Finder") { NSWorkspace.shared.activateFileViewerSelecting(files); model.close() }
                        Button("Done") { model.close() }.buttonStyle(.borderedProminent)
                    }
                case .stopped(let files):
                    Text("The transfer from \(phone) stopped").font(.headline)
                    Text(files.isEmpty ? "Nothing was saved." : "Saved in Downloads: \(files.count) of \(model.request.count) files.").foregroundStyle(.secondary)
                    HStack { Spacer(); Button("Done") { model.close() }.buttonStyle(.borderedProminent) }
                }
            }
            .appearing(step)
        }
        .fixedSize(horizontal: false, vertical: true)
        .buttonBorderShape(.capsule).controlSize(.large)
        .environment(\.controlActiveState, .key) // it never takes the keyboard, but Accept is to stand out
        .padding(18)
        .frame(width: 400, alignment: .leading)
    }
}

/// macOS's own turns grey in a window that isn't in front, as this one never is.
private struct Bar: View {
    let part: Double
    var body: some View {
        Capsule().fill(.quaternary).frame(height: 6)
            .overlay { GeometryReader { g in Capsule().fill(Color.accentColor).frame(width: max(6, g.size.width * part)) } }
            .animation(.linear(duration: 0.2), value: part)
            .accessibilityElement().accessibilityLabel("Progress").accessibilityValue("\(Int(part * 100))%")
    }
}

/// Keys kept with other phones, readable only by this user account.
final class KeptPhones {
    /// Phones the user chose to always accept, by the id of the key.
    static let senders = KeptPhones("nearby.plist")
    /// Phones that always accept this Mac, by the id they announce.
    static let receivers = KeptPhones("nearby-receivers.plist")

    private struct Phone: Codable { var key: Data, name: String }
    private let url: URL, lock = NSLock()
    private var phones: [String: Phone]

    private init(_ file: String) {
        url = KeyFile.url.deletingLastPathComponent().appendingPathComponent(file)
        phones = (try? PropertyListDecoder().decode([String: Phone].self, from: Data(contentsOf: url))) ?? [:]
    }

    var isEmpty: Bool { lock.withLock { phones.isEmpty } }
    func key(_ id: String) -> Data? { lock.withLock { phones[id]?.key } }
    /// Without a key it is forgotten.
    func keep(_ key: Data?, name: String, for id: String) { change { $0[id] = key.map { Phone(key: $0, name: name) } } }
    func forget() { change { $0 = [:] } }

    private func change(_ edit: (inout [String: Phone]) -> Void) {
        lock.withLock {
            edit(&phones)
            let fm = FileManager.default
            try? fm.removeItem(at: url)
            guard !phones.isEmpty, let data = try? PropertyListEncoder().encode(phones) else { return }
            try? fm.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true, attributes: [.posixPermissions: 0o700])
            fm.createFile(atPath: url.path, contents: data, attributes: [.posixPermissions: 0o600])
        }
    }

    /// Random; lets a phone recognize this Mac again under another name or address.
    static let ownId: String = {
        if let id = UserDefaults.standard.string(forKey: "nearbyId") { return id }
        let id = Link.random(8).hex
        UserDefaults.standard.set(id, forKey: "nearbyId")
        return id
    }()
}

extension Data {
    var hex: String { map { String(format: "%02x", $0) }.joined() }
}
