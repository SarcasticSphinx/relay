import AppKit

/// Sends files to the phone and saves the phone's in Downloads, without asking. Files go straight over the shared network;
/// small ones go over Bluetooth when there is none. Used on the main thread.
final class FileSharing {
    static let maxBluetooth = 3 << 20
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
        var server: FileServer?, parts: Data?
        var moved: UInt64 = 0 { didSet { delivery.progress(before + moved) } }
        /// The phone is locked or busy and starts by itself later.
        var waiting = false
        init(url: URL, size: UInt64, delivery: Delivery, before: UInt64) { self.url = url; self.size = size; self.delivery = delivery; self.before = before; name = FileServer.safeName(url.lastPathComponent) }
    }

    private final class Incoming {
        let id: Data, name: String, size: UInt64, started = Date()
        var server: FileServer?, temporary: URL?, file: FileHandle?, got: UInt64 = 0, moved: UInt64 = 0, lost = false
        init(id: Data, name: String, size: UInt64) { self.id = id; self.name = name; self.size = size }
    }

    private var queue: [(url: URL, delivery: Delivery)] = []
    private var outgoing: Outgoing?, incoming: Incoming?
    private let disk = DispatchQueue(label: "relay.disk")

    /// For the menu, for example “Receiving film.mp4: 40%”.
    var activity: [String] {
        incoming.map { ["Receiving \($0.name): \($0.size == 0 ? 0 : $0.moved * 100 / $0.size)%\($0.lost ? ", waiting for Wi-Fi" : "")"] } ?? []
    }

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
        server.onProgress = { [weak self, weak o] n in DispatchQueue.main.async { if let o, self?.outgoing === o { o.moved = n } } }
        server.onEnd = { [weak self] problem in
            try? file.close()
            DispatchQueue.main.async {
                guard let self, o.parts == nil else { return }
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
            } }
            DispatchQueue.main.async {
                guard let self, self.outgoing === o else { return }
                let offer = o.id + Link.bytes(o.size) + o.key + Data(o.name.utf8)
                guard self.send(Link.Inner.file, offer), self.send(Link.Inner.place, o.id + FileSharing.place(port)) else {
                    return self.finish(o, problem: "\(self.phoneName().capitalizedFirst) isn’t connected. Try again when it’s nearby.", ok: false)
                }
                DispatchQueue.main.asyncAfter(deadline: .now() + 30) {
                    if self.outgoing === o, o.moved == 0, o.parts == nil, !o.waiting {
                        self.finish(o, problem: "\(self.phoneName().capitalizedFirst) didn’t answer. Try again.", ok: false)
                    }
                }
            }
        }
    }

    private func overBluetooth(_ o: Outgoing) {
        guard o.size <= UInt64(FileSharing.maxBluetooth) else {
            return finish(o, problem: "Connect your Mac and phone to the same Wi-Fi to send “\(o.name)”.", ok: false)
        }
        guard let all = try? Data(contentsOf: o.url), all.count == o.size else {
            return finish(o, problem: "Relay can’t open “\(o.name)”.", ok: false)
        }
        o.parts = all
        o.server?.cancel()
        if all.isEmpty { _ = send(Link.Inner.filePart, o.id) } else { sendMore() }
    }

    /// Over Bluetooth: the next part. Called whenever there is room.
    func sendMore() {
        guard let o = outgoing, let all = o.parts, o.moved < o.size else { return }
        let from = Int(o.moved), to = min(from + Link.partBytes, all.count)
        o.moved = UInt64(to)
        if !send(Link.Inner.filePart, o.id + all[from..<to]) { finish(o, problem: "“\(o.name)” wasn’t sent. Try again.", ok: false) }
    }

    private func finish(_ o: Outgoing, problem: String?, ok: Bool, result: UInt8 = Result.failed) {
        guard outgoing === o else { return }
        outgoing = nil
        log.notice("file to phone: \(ok ? "sent" : "not sent", privacy: .public), \(o.size / 1024) KB in \(Int(Date().timeIntervalSince(o.started) * 1000)) ms\(o.parts == nil ? "" : " over Bluetooth", privacy: .public)")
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
            try FileSharing.keep(temporary, as: i.name)
        }))
        i.server = server
        server.onProgress = { [weak i] n in DispatchQueue.main.async { i?.moved = n; i?.lost = false } }
        server.onEnd = { [weak self] problem in
            DispatchQueue.main.async { if i.got == 0 { self?.finish(i, ok: problem == nil) } }
        }
        server.listen { [weak self] port in
            func tell() { if self?.incoming === i { _ = self?.send(Link.Inner.place, i.id + FileSharing.place(port)) } }
            server.onLost = { DispatchQueue.main.async { i.lost = true; tell() } }
            DispatchQueue.main.async { tell() }
        }
    }

    /// The phone could not connect directly, so the file comes in parts over Bluetooth.
    private func part(_ i: Incoming, _ bytes: Data) {
        guard let file = i.file, let temporary = i.temporary else { return }
        i.got += UInt64(bytes.count)
        i.moved = i.got
        do {
            guard i.got <= i.size else { throw FileServer.Problem.badData }
            try file.write(contentsOf: bytes)
            guard i.got == i.size else { return }
            try file.close()
            try FileSharing.keep(temporary, as: i.name)
            _ = send(Link.Inner.fileResult, i.id + [Result.received])
            finish(i, ok: true)
        } catch { finish(i, ok: false) }
    }

    private func finish(_ i: Incoming, ok: Bool, result: UInt8 = Result.failed) {
        guard incoming === i else { return }
        incoming = nil
        log.notice("file from phone: \(ok ? "saved" : "failed", privacy: .public), \(i.size / 1024) KB in \(Int(Date().timeIntervalSince(i.started) * 1000)) ms\(i.got > 0 ? " over Bluetooth" : "", privacy: .public)")
        // Also after a direct transfer, in case the connection broke just before the phone heard it.
        if i.got == 0 || !ok { _ = send(Link.Inner.fileResult, i.id + [ok ? Result.received : result]) }
        if !ok { i.server?.cancel() }
        if !ok {
            try? i.file?.close()
            if let t = i.temporary { try? FileManager.default.removeItem(at: t) }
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
        case Link.Inner.fileResult where p.count == 5:
            if let o = outgoing, o.id == id {
                switch p[4] {
                case Result.received: if o.parts != nil { finish(o, problem: nil, ok: true) } else { o.server?.confirmed() }
                case Result.locked:
                    o.waiting = true
                    o.delivery.become(.waiting("Unlock \(phoneName()) to start."))
                    log.notice("the phone is locked; the file waits")
                case Result.waiting:
                    o.waiting = true
                    o.delivery.become(.waiting("\(phoneName().capitalizedFirst) is receiving something else first."))
                case Result.noNetwork where o.parts == nil: overBluetooth(o)
                case Result.full: finish(o, problem: "\(phoneName().capitalizedFirst) doesn’t have enough space for “\(o.name)”.", ok: false)
                case Result.cancelled: finish(o, problem: nil, ok: false)
                case Result.failed: finish(o, problem: "\(phoneName().capitalizedFirst) couldn’t save “\(o.name)”.", ok: false)
                default: break
                }
            }
            if let i = incoming, i.id == id, [Result.failed, Result.cancelled].contains(p[4]) { finish(i, ok: false) }
        default: break
        }
    }

    /// Bluetooth is gone. A direct transfer that has started carries on without it.
    func disconnected() {
        if let o = outgoing, o.server?.started != true || o.parts != nil { finish(o, problem: "“\(o.name)” wasn’t sent. Try again.", ok: false) }
        if let i = incoming, i.server?.started != true { finish(i, ok: false) }
    }

    /// Where the phone can reach this Mac: the port and its addresses on real networks, not VPNs.
    private static func place(_ port: UInt16) -> Data {
        var found: [String] = [], first: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&first) == 0 else { return Link.bytes(port) }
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
        return Link.bytes(port) + Data(found.prefix(4).joined(separator: ",").utf8)
    }
}
