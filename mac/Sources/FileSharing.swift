import AppKit

/// Sends files to the phone and saves the phone's in Downloads, without asking. Files go straight over the network.
/// Without a shared one, the phone makes one that this Mac joins (see DirectNetwork), and what is left goes over Bluetooth. Used on the main thread.
final class FileSharing {
    /// Smaller files are there sooner over Bluetooth than a network of their own would be.
    static let small: UInt64 = 128 << 10
    enum Result { static let received: UInt8 = 1, failed: UInt8 = 2, noNetwork: UInt8 = 3, locked: UInt8 = 4, full: UInt8 = 5, cancelled: UInt8 = 6, waiting: UInt8 = 7 }
    /// Left free on the disk after a file has arrived.
    static let spare: Int64 = 200 << 20

    /// Sends a message to the phone; false when it is not connected.
    var send: (UInt8, Data) -> Bool = { _, _ in false }
    var phoneName: () -> String = { "your phone" }

    private final class Outgoing {
        let url: URL, name: String, size: UInt64, id = Link.random(4), key = Link.random(32), started = Date()
        /// What it belongs to, and how much of that was sent before it.
        let delivery: Delivery, before: UInt64
        var server: FileServer?
        /// Over Bluetooth.
        var slow: FileHandle?, at: UInt64 = 0
        /// What has arrived there, as far as this Mac knows.
        var moved: UInt64 = 0 { didSet { delivery.progress(before + moved) } }
        /// How often the phone was asked for a network of its own, and has been looking for this Mac in vain.
        var rescues = 0, searches = 0
        /// The phone is locked or busy and starts by itself later, or makes a network.
        var waiting = false
        /// Tells the phone again where this Mac listens.
        var again: () -> Void = {}
        init(url: URL, size: UInt64, delivery: Delivery, before: UInt64) { self.url = url; self.size = size; self.delivery = delivery; self.before = before; name = FileServer.safeName(url.lastPathComponent) }
    }

    private final class Incoming {
        let id: Data, name: String, size: UInt64, started = Date()
        var server: FileServer?, temporary: URL?, file: FileHandle?, got: UInt64 = 0, moved: UInt64 = 0, lost = false, rescues = 0, searches = 0
        /// Where it is now, and whether it was cancelled on the phone.
        var saved: URL?, cancelled = false
        /// Tells the phone again where this Mac listens.
        var again: () -> Void = {}
        init(id: Data, name: String, size: UInt64) { self.id = id; self.name = name; self.size = size }
    }

    private var queue: [(url: URL, delivery: Delivery)] = []
    private var outgoing: Outgoing?, incoming: Incoming?
    private let disk = DispatchQueue(label: "relay.disk")
    private let direct = DirectNetwork.shared
    /// Waiting for the phone to say that it has made a network. The number tells one question from the next.
    private var asked: (number: Int, id: Data, then: (Bool) -> Void)?
    private var questions = 0, idle = 0
    /// Why the phone can't make one, if its user can change that.
    private var hint: String?

    /// For the menu, for example “Receiving film.mp4: 40%”.
    var activity: [String] {
        incoming.map { ["Receiving \($0.name): \($0.size == 0 ? 0 : $0.moved * 100 / $0.size)%\($0.lost ? ", reconnecting" : "")"] } ?? []
    }

    /// For the card. The first value stands for the file.
    var onArriving: (_ file: AnyObject, _ name: String, _ size: UInt64) -> Void = { _, _, _ in }
    var onMoved: (_ file: AnyObject, _ name: String, _ moved: UInt64, _ lost: Bool) -> Void = { _, _, _, _ in }
    var onSaved: (_ file: AnyObject, _ size: UInt64, _ url: URL) -> Void = { _, _, _ in }
    /// Without a problem to tell if it was cancelled.
    var onFailed: (_ file: AnyObject, _ problem: String?) -> Void = { _, _ in }
    private func tell(_ i: Incoming) { if incoming === i { onMoved(i, i.name, i.moved, i.lost) } }

    func cancelReceiving() {
        if let i = incoming { finish(i, ok: false, result: Result.cancelled) }
    }

    // MARK: Mac to phone

    func send(_ delivery: Delivery) {
        delivery.cancel = { [weak self, weak delivery] in
            guard let self, let delivery, !delivery.isOver else { return }
            delivery.become(.cancelled)
            self.queue.removeAll { $0.delivery === delivery }
            if let o = self.outgoing, o.delivery === delivery { self.finish(o, problem: nil, ok: false, result: Result.cancelled) }
        }
        queue += delivery.files.map { ($0, delivery) }
        next()
    }

    private func next() {
        guard outgoing == nil, !queue.isEmpty else { return }
        let (url, delivery) = queue.removeFirst()
        guard let size = try? url.resourceValues(forKeys: [.fileSizeKey]).fileSize, let file = try? FileHandle(forReadingFrom: url) else {
            queue.removeAll { $0.delivery === delivery }
            delivery.become(.failed("Relay can’t open “\(url.lastPathComponent)”."))
            return next()
        }
        let o = Outgoing(url: url, size: UInt64(size), delivery: delivery, before: delivery.done)
        outgoing = o
        let server = FileServer(id: o.id, key: o.key, size: o.size, job: .send(file))
        o.server = server
        server.onProgress = { [weak self, weak o] n in DispatchQueue.main.async { if let o, self?.outgoing === o { o.moved = n; o.searches = 0 } } }
        server.onEnd = { [weak self] problem in
            try? file.close()
            DispatchQueue.main.async {
                guard let self, o.slow == nil else { return }
                if problem == nil { return self.finish(o, problem: nil, ok: true) }
                // The phone's own reason, for example that it was cancelled there, may still be on its way.
                DispatchQueue.main.asyncAfter(deadline: .now() + 1.5) { self.finish(o, problem: "“\(o.name)” wasn’t sent. Try again.", ok: false) }
            }
        }
        server.listen { [weak self] port in
            // This Mac's address may have changed, for example on another network.
            server.onLost = { DispatchQueue.main.async {
                guard let self, self.outgoing === o else { return }
                o.delivery.progress(o.before + o.moved, lost: true)
                _ = self.send(Link.Inner.place, o.id + FileSharing.place(port))
                o.searches += 1
                if o.searches == 3, o.rescues < 3 {
                    o.rescues += 1
                    self.connectDirectly(o.id) { _ in o.searches = 0; if self.outgoing === o { _ = self.send(Link.Inner.place, o.id + FileSharing.place(port)) } }
                }
            } }
            DispatchQueue.main.async {
                guard let self, self.outgoing === o else { return }
                let offer = o.id + Link.bytes(o.size) + o.key + Data(o.name.utf8)
                guard self.send(Link.Inner.file, offer), self.send(Link.Inner.place, o.id + FileSharing.place(port)) else {
                    return self.finish(o, problem: "\(self.phoneName().capitalizedFirst) isn’t connected. Try again when it’s nearby.", ok: false)
                }
                o.again = { _ = self.send(Link.Inner.place, o.id + FileSharing.place(port)) }
                self.expectStart(o)
            }
        }
    }

    private func expectStart(_ o: Outgoing) {
        o.waiting = false
        DispatchQueue.main.asyncAfter(deadline: .now() + 30) { [weak self] in
            guard let self, self.outgoing === o, o.server?.started != true, o.slow == nil, !o.waiting else { return }
            self.finish(o, problem: "\(self.phoneName().capitalizedFirst) didn’t answer. Try again.", ok: false)
        }
    }

    /// The phone can't reach this Mac.
    private func unreachable(_ o: Outgoing) {
        guard o.size > FileSharing.small, o.rescues == 0 else { return overBluetooth(o) }
        o.rescues = 1
        o.waiting = true
        o.delivery.become(.waiting("Connecting directly to \(phoneName())…"))
        connectDirectly(o.id) { [weak self] ok in
            guard let self, self.outgoing === o else { return }
            guard ok else { return self.overBluetooth(o) }
            o.again()
            self.expectStart(o)
        }
    }

    private func overBluetooth(_ o: Outgoing) {
        guard o.slow == nil else { return }
        guard let file = try? FileHandle(forReadingFrom: o.url) else {
            return finish(o, problem: "Relay can’t open “\(o.name)”.", ok: false)
        }
        o.slow = file
        o.delivery.hint = o.size > FileSharing.small ? hint ?? "Sending over Bluetooth, which is slow." : nil
        o.server?.cancel()
        if o.size == 0 { _ = send(Link.Inner.filePart, o.id) } else { sendMore() }
    }

    /// Over Bluetooth: the next part. Called whenever there is room.
    func sendMore() {
        guard let o = outgoing, let file = o.slow else { return }
        if o.at > o.moved { o.moved = o.at } // there is room because it has left
        guard o.at < o.size else { return }
        let want = Int(min(UInt64(Link.partBytes), o.size - o.at))
        guard let part = try? file.read(upToCount: want), part.count == want, send(Link.Inner.filePart, o.id + part) else {
            return finish(o, problem: "“\(o.name)” wasn’t sent. Try again.", ok: false)
        }
        o.at += UInt64(want)
    }

    // MARK: A network of the phone's own

    /// The two share no network, or lost the one they had. Tells whether they are now on the phone's.
    private func connectDirectly(_ id: Data, then: @escaping (Bool) -> Void) {
        questions += 1
        let number = questions
        guard asked == nil, send(Link.Inner.network, id + [1]) else { return then(false) }
        asked = (number, id, then)
        DispatchQueue.main.asyncAfter(deadline: .now() + 14) { [weak self] in
            guard let self, self.asked?.number == number else { return }
            self.asked = nil
            then(false)
        }
    }

    /// `id | result`, and with result 0 also the network's name and password on two lines.
    private func network(_ id: Data, _ p: Data) {
        guard let a = asked, a.id == id, let result = p.first else { return }
        asked = nil
        hint = result == 0 ? nil : Sender.advice(result, phoneName())
        let lines = String(decoding: p.dropFirst(), as: UTF8.self).split(separator: "\n").map(String.init)
        guard result == 0, lines.count == 2 else {
            log.notice("the phone's network: result \(result)")
            return a.then(false)
        }
        direct.join(lines[0], lines[1]) { [weak self] ok in
            if !ok { self?.endDirect() }
            a.then(ok)
        }
    }

    /// Both go back to their usual networks once nothing has followed for a moment.
    private func leaveSoon() {
        idle += 1
        let turn = idle
        guard outgoing == nil, incoming == nil else { return }
        DispatchQueue.main.asyncAfter(deadline: .now() + 6) { [weak self] in
            guard let self, self.idle == turn, self.outgoing == nil, self.incoming == nil, self.direct.isJoined else { return }
            self.direct.leave()
            self.endDirect()
        }
    }

    /// The phone's own network is no longer needed.
    private func endDirect() { _ = send(Link.Inner.network, Data(count: 5)) }

    /// Relay is about to quit.
    func quit() { direct.leaveNow() }

    private func finish(_ o: Outgoing, problem: String?, ok: Bool, result: UInt8 = Result.failed) {
        guard outgoing === o else { return }
        outgoing = nil
        defer { leaveSoon() }
        try? o.slow?.close()
        log.notice("file to phone: \(ok ? "sent" : "not sent", privacy: .public), \(o.size / 1024) KB in \(Int(Date().timeIntervalSince(o.started) * 1000)) ms\(o.slow == nil ? "" : " over Bluetooth", privacy: .public)")
        if ok {
            o.delivery.done += o.size
            o.delivery.progress(o.delivery.done)
            if !queue.contains(where: { $0.delivery === o.delivery }) { o.delivery.become(.sent) }
        } else {
            o.server?.cancel()
            _ = send(Link.Inner.fileResult, o.id + [result])
            // What stopped this file would stop the others, too.
            queue.removeAll { $0.delivery === o.delivery }
            o.delivery.become(.failed(problem ?? "It was cancelled on \(phoneName())."))
        }
        next()
    }

    // MARK: Phone to Mac

    private func offered(_ p: Data) {
        let id = Data(p[0..<4]), size = Link.uint64(p[4..<12]), key = Data(p[12..<44])
        if let old = incoming { finish(old, ok: false) }
        let i = Incoming(id: id, name: FileServer.safeName(String(decoding: p.dropFirst(44), as: UTF8.self)), size: size)
        incoming = i
        onArriving(i, i.name, i.size)
        // macOS may ask about the Downloads folder here, and waits for the answer.
        disk.async { [weak self] in
            let folder = FileSharing.folder
            // Left behind if Relay was closed in the middle of a file. Only one arrives at a time.
            for old in (try? FileManager.default.contentsOfDirectory(atPath: folder.path)) ?? []
            where old.range(of: "^\\.relay-[0-9a-f]{8}\\.part$", options: .regularExpression) != nil {
                try? FileManager.default.removeItem(at: folder.appendingPathComponent(old))
            }
            if !FileSharing.hasRoom(for: size) {
                DispatchQueue.main.async { if let self, self.incoming === i { self.finish(i, ok: false, result: Result.full) } }
                return
            }
            let temporary = folder.appendingPathComponent(".relay-\(id.hex).part")
            let made = FileManager.default.createFile(atPath: temporary.path, contents: nil, attributes: [.posixPermissions: 0o600])
            let file = made ? try? FileHandle(forWritingTo: temporary) : nil
            DispatchQueue.main.async {
                guard let self, self.incoming === i else { try? FileManager.default.removeItem(at: temporary); return }
                guard let file else { log.error("can't save in Downloads"); return self.finish(i, ok: false) }
                i.temporary = temporary
                i.file = file
                self.listen(for: i, key: key)
            }
        }
    }

    private func listen(for i: Incoming, key: Data) {
        guard let file = i.file, let temporary = i.temporary else { return }
        let server = FileServer(id: i.id, key: key, size: i.size, job: .receive(file, save: {
            try file.close()
            i.saved = try FileSharing.keep(temporary, as: i.name)
        }))
        i.server = server
        server.onProgress = { [weak self, weak i] n in DispatchQueue.main.async {
            guard let i else { return }
            i.moved = n
            i.lost = false
            i.searches = 0
            self?.tell(i)
        } }
        server.onEnd = { [weak self] problem in
            DispatchQueue.main.async { if i.got == 0 { self?.finish(i, ok: problem == nil) } }
        }
        server.listen { [weak self] port in
            func tell() { if self?.incoming === i { _ = self?.send(Link.Inner.place, i.id + FileSharing.place(port)) } }
            server.onLost = { DispatchQueue.main.async {
                i.lost = true
                self?.tell(i)
                tell()
                i.searches += 1
                guard let self, self.incoming === i, i.searches == 3, i.rescues < 3 else { return }
                i.rescues += 1
                self.connectDirectly(i.id) { _ in i.searches = 0; tell() }
            } }
            DispatchQueue.main.async { i.again = tell; tell() }
        }
    }

    /// The phone can't reach this Mac and waits for a network, or for the word to use Bluetooth.
    private func unreachable(_ i: Incoming) {
        func bluetooth() { _ = send(Link.Inner.fileResult, i.id + [Result.noNetwork]) }
        guard i.rescues == 0 else { return bluetooth() }
        i.rescues = 1
        connectDirectly(i.id) { [weak self] ok in
            guard self?.incoming === i else { return }
            if ok { i.again() } else { bluetooth() }
        }
    }

    /// The phone could not connect directly, so the file comes in parts over Bluetooth.
    private func part(_ i: Incoming, _ bytes: Data) {
        guard let file = i.file, let temporary = i.temporary else { return }
        i.got += UInt64(bytes.count)
        i.moved = i.got
        tell(i)
        do {
            guard i.got <= i.size else { throw FileServer.Problem.badData }
            try file.write(contentsOf: bytes)
            guard i.got == i.size else { return }
            try file.close()
            i.saved = try FileSharing.keep(temporary, as: i.name)
            _ = send(Link.Inner.fileResult, i.id + [Result.received])
            finish(i, ok: true)
        } catch { finish(i, ok: false) }
    }

    private func finish(_ i: Incoming, ok: Bool, result: UInt8 = Result.failed) {
        guard incoming === i else { return }
        incoming = nil
        defer { leaveSoon() }
        log.notice("file from phone: \(ok ? "saved" : "failed", privacy: .public), \(i.size / 1024) KB in \(Int(Date().timeIntervalSince(i.started) * 1000)) ms\(i.got > 0 ? " over Bluetooth" : "", privacy: .public)")
        // Also after a direct transfer, in case the connection broke just before the phone heard it.
        if i.got == 0 || !ok { _ = send(Link.Inner.fileResult, i.id + [ok ? Result.received : result]) }
        if !ok { i.server?.cancel() }
        if !ok {
            try? i.file?.close()
            if let t = i.temporary { try? FileManager.default.removeItem(at: t) }
        }
        if ok, let saved = i.saved { onSaved(i, i.size, saved) } else {
            onFailed(i, i.cancelled || result == Result.cancelled ? nil : result == Result.full
                ? "There isn’t enough space on this Mac for “\(i.name)”." : "Couldn’t receive “\(i.name)”. Try again.")
        }
    }

    static var folder: URL { FileManager.default.urls(for: .downloadsDirectory, in: .userDomainMask)[0] }

    static func hasRoom(for size: UInt64) -> Bool {
        let free = try? folder.resourceValues(forKeys: [.volumeAvailableCapacityForImportantUsageKey]).volumeAvailableCapacityForImportantUsage
        return free.map { Int64(clamping: size) <= $0 - spare } ?? true
    }

    /// Gives a finished file its name, or “name 2” if that is taken, and marks it as coming from elsewhere, as AirDrop does.
    @discardableResult static func keep(_ temporary: URL, as name: String) throws -> URL {
        let folder = temporary.deletingLastPathComponent(), whole = name as NSString
        var from = temporary
        var marks = URLResourceValues()
        marks.quarantineProperties = [kLSQuarantineTypeKey as String: kLSQuarantineTypeOtherDownload, kLSQuarantineAgentNameKey as String: "Relay"]
        try from.setResourceValues(marks)
        for n in 1...999 {
            let ending = whole.pathExtension.isEmpty ? "" : "." + whole.pathExtension
            let to = folder.appendingPathComponent(n == 1 ? name : "\(whole.deletingPathExtension) \(n)\(ending)")
            if FileManager.default.fileExists(atPath: to.path) { continue }
            do { try FileManager.default.moveItem(at: temporary, to: to) } catch CocoaError.fileWriteFileExists { continue }
            try? FileManager.default.setAttributes([.posixPermissions: 0o644], ofItemAtPath: to.path)
            // The Downloads stack in the Dock bounces, as for any other download.
            DistributedNotificationCenter.default().post(name: .init("com.apple.DownloadFileFinished"), object: to.path)
            return to
        }
        throw FileServer.Problem.badData
    }

    // MARK: Messages from the phone

    func onMessage(_ type: UInt8, _ body: Data) {
        let p = Data(body)
        guard p.count >= 4 else { return }
        let id = Data(p.prefix(4))
        switch type {
        case Link.Inner.file where p.count >= 44: offered(p)
        case Link.Inner.filePart:
            if let i = incoming, i.id == id, i.server?.started != true { part(i, p.dropFirst(4)) }
        case Link.Inner.networkIs where p.count >= 5: network(id, p.dropFirst(4))
        case Link.Inner.fileResult where p.count == 5:
            if let o = outgoing, o.id == id {
                switch p[4] {
                case Result.received: if o.slow != nil { finish(o, problem: nil, ok: true) } else { o.server?.confirmed() }
                case Result.locked:
                    o.waiting = true
                    o.delivery.become(.waiting("Unlock \(phoneName()) to start."))
                    log.notice("the phone is locked; the file waits")
                case Result.waiting:
                    o.waiting = true
                    o.delivery.become(.waiting("\(phoneName().capitalizedFirst) is receiving something else first."))
                case Result.noNetwork where o.slow == nil: unreachable(o)
                case Result.full: finish(o, problem: "\(phoneName().capitalizedFirst) doesn’t have enough space for “\(o.name)”.", ok: false)
                case Result.cancelled: finish(o, problem: nil, ok: false)
                case Result.failed: finish(o, problem: "\(phoneName().capitalizedFirst) couldn’t save “\(o.name)”.", ok: false)
                default: break
                }
            }
            if let i = incoming, i.id == id, p[4] == Result.noNetwork { unreachable(i) }
            if let i = incoming, i.id == id, [Result.failed, Result.cancelled].contains(p[4]) { i.cancelled = p[4] == Result.cancelled; finish(i, ok: false) }
        default: break
        }
    }

    /// Bluetooth is gone. A direct transfer that has started carries on without it.
    func disconnected() {
        if let o = outgoing, o.server?.started != true || o.slow != nil { finish(o, problem: "“\(o.name)” wasn’t sent. Try again.", ok: false) }
        if let i = incoming, i.server?.started != true { finish(i, ok: false) }
    }

    /// Where the phone can reach this Mac: the port and its addresses on real networks, not VPNs.
    private static func place(_ port: UInt16) -> Data {
        Link.bytes(port) + Data(((DirectNetwork.shared.quick.map { [$0] } ?? []) + addresses()).prefix(4).joined(separator: ",").utf8)
    }

    static func addresses() -> [String] {
        var found: [String] = [], first: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&first) == 0 else { return [] }
        defer { freeifaddrs(first) }
        for i in sequence(first: first!, next: { $0.pointee.ifa_next }) {
            let name = String(cString: i.pointee.ifa_name), flags = Int32(i.pointee.ifa_flags)
            guard name.hasPrefix("en") || name.hasPrefix("bridge"), flags & IFF_UP != 0, flags & IFF_RUNNING != 0,
                  let a = i.pointee.ifa_addr, a.pointee.sa_family == UInt8(AF_INET) else { continue }
            var text = [CChar](repeating: 0, count: Int(NI_MAXHOST))
            if getnameinfo(a, socklen_t(a.pointee.sa_len), &text, socklen_t(text.count), nil, 0, NI_NUMERICHOST) == 0 {
                let address = String(cString: text)
                if !address.hasPrefix("169.254."), !address.hasPrefix("127.") { found.append(address) }
            }
        }
        return found
    }
}
