import CryptoKit
import Foundation

/// An encrypted connection between this Mac and a phone it is not paired with (see PROTOCOL.md). Whoever sends files makes it.
final class NearbySession {
    /// While files move: the user stopped them, a file is safe, or it could not be saved.
    static let stopped: UInt8 = 0, saved: UInt8 = 1, failed: UInt8 = 2

    /// Nil when both sides kept a key; otherwise the 6 digits that must be the same on both screens.
    let code: String?
    /// To keep if the receiver always accepts the sender.
    let keep: Data
    private let c: Int32, sendKey: SymmetricKey, receiveKey: SymmetricKey, lock = NSLock()
    private var sent: UInt64 = 0, got: UInt64 = 0

    /// `first` belongs to the side that made the connection; `kept` is nil unless both have it.
    private init(_ c: Int32, _ secret: Data, kept: Data?, first: Data, second: Data, nonces: Data, label: String) {
        let key = Link.hkdf(secret + (kept ?? Data()), salt: nonces, info: label + " v1")
        let n = SHA256.hash(data: Data((label + " code v1").utf8) + first + second + nonces).prefix(4).reduce(UInt32(0)) { $0 << 8 | UInt32($1) }
        self.c = c
        code = kept != nil ? nil : String(format: "%06u", n % 1_000_000)
        keep = Link.hkdf(key, salt: nonces, info: "relay nearby keep")
        sendKey = SymmetricKey(data: Link.hkdf(key, salt: nonces, info: "mac to phone"))
        receiveKey = SymmetricKey(data: Link.hkdf(key, salt: nonces, info: "phone to mac"))
    }

    /// Names a kept key without giving it away.
    static func id(_ kept: Data) -> Data { Data(SHA256.hash(data: Data("relay nearby id".utf8) + kept).prefix(8)) }

    /// A phone has connected. `keys` returns the key kept under an id.
    convenience init(visitor c: Int32, keys: (Data) -> Data?) throws {
        // The phone commits to its key first, so nobody in between can search for a matching code.
        let first = try NearbySession.frame(c)
        guard first.count == 44, first.prefix(4) == Data("RLY1".utf8) else { throw FileServer.Problem.badData }
        let kept = keys(Data(first[4..<12]))
        let mine = P256.KeyAgreement.PrivateKey(), pub = mine.publicKey.x963Representation, nonce = Link.random(16)
        try NearbySession.write(c, Data([kept == nil ? 0 : 1]) + pub + nonce)
        let reveal = try NearbySession.frame(c)
        guard reveal.count == 81, Data(SHA256.hash(data: reveal)) == first.suffix(32) else { throw FileServer.Problem.badData }
        let phone = Data(reveal.prefix(65))
        self.init(c, try NearbySession.secret(mine, phone), kept: kept, first: phone, second: pub, nonces: Data(reveal.suffix(16)) + nonce, label: "relay nearby")
    }

    /// This Mac has connected to a phone. `kept` is the key from an earlier time with it.
    convenience init(visiting c: Int32, kept: Data?) throws {
        let mine = P256.KeyAgreement.PrivateKey(), pub = mine.publicKey.x963Representation, nonce = Link.random(16), reveal = pub + nonce
        try NearbySession.write(c, Data("RLP1".utf8) + (kept.map(NearbySession.id) ?? Data(count: 8)) + Data(SHA256.hash(data: reveal)))
        let answer = try NearbySession.frame(c)
        guard answer.count == 82 else { throw FileServer.Problem.badData }
        let phone = Data(answer[1..<66])
        try NearbySession.write(c, reveal)
        self.init(c, try NearbySession.secret(mine, phone), kept: answer[0] == 1 ? kept : nil, first: pub, second: phone, nonces: nonce + answer.suffix(16),
                  label: "relay nearby to phone")
    }

    private static func secret(_ mine: P256.KeyAgreement.PrivateKey, _ theirs: Data) throws -> Data {
        try mine.sharedSecretFromKeyAgreement(with: .init(x963Representation: theirs)).withUnsafeBytes { Data($0) }
    }

    /// Joins a network the phone has made, and returns this Mac's addresses there. With a result other than 0 there is none.
    typealias Join = (_ result: UInt8, _ name: String, _ password: String) -> [String]

    /// The last word before the files: where the phone connects for them. Over Bluetooth that is this Mac's place in the
    /// phone's own network. Without one there is no place, and the answer says why; phones with Relay 2.8 or older then use the same channel.
    @discardableResult func tell(_ port: UInt16, over mux: Mux?, join: Join) throws -> UInt8? {
        guard let mux else { try write(Link.bytes(port)); return nil }
        mux.lead(to: port)
        Wire.limit(c, seconds: 30) // the phone needs a moment to make it
        let word = try read(), lines = String(decoding: word.dropFirst(), as: UTF8.self).split(separator: "\n").map(String.init)
        let made = word.first == 0 && lines.count == 2
        let result = made ? 0 : max(word.first ?? 3, 1), addresses = join(result, made ? lines[0] : "", made ? lines[1] : "")
        try write(Link.bytes(port) + Data(addresses.joined(separator: ",").utf8))
        return addresses.isEmpty ? (made ? 3 : result) : nil
    }

    /// From one thread at a time.
    func read() throws -> Data {
        let sealed = try NearbySession.frame(c)
        guard sealed.count > 16 else { throw FileServer.Problem.badData }
        let box = try AES.GCM.SealedBox(nonce: Link.nonce(got), ciphertext: sealed.dropLast(16), tag: sealed.suffix(16))
        got += 1
        return try AES.GCM.open(box, using: receiveKey)
    }

    func write(_ data: Data) throws {
        try lock.withLock {
            let box = try AES.GCM.seal(data, using: sendKey, nonce: Link.nonce(sent))
            sent += 1
            try NearbySession.write(c, box.ciphertext + box.tag)
        }
    }

    private static func frame(_ c: Int32) throws -> Data {
        let n = Int(Link.uint64(try Wire.read(c, 2)))
        guard n > 0, n <= 2048 else { throw FileServer.Problem.badData }
        return try Wire.read(c, n)
    }

    private static func write(_ c: Int32, _ data: Data) throws {
        try Wire.write(c, Data([UInt8(data.count >> 8), UInt8(data.count & 255)]) + data)
    }
}

/// Files from phones this Mac is not paired with, over the shared network (see PROTOCOL.md). A new phone is only listened to
/// once the user has accepted it; one that is always accepted proves itself with a key both kept.
final class NearbyServer {
    enum Answer: UInt8 { case accept = 1, always = 2, decline = 3, full = 4, busy = 5, locked = 6 }

    /// A phone that wants to send something. All calls here and from here are on the main thread.
    final class Request {
        let phone: String, code: String, count: Int, size: UInt64
        /// The user's answer; only the first counts.
        var answer: (Answer) -> Void = { _ in }
        var onProgress: (_ name: String, _ moved: UInt64) -> Void = { _, _ in }
        /// Stops files that are on their way.
        var cancel: () -> Void = {}
        /// The saved files, and whether that was all of them.
        var onEnd: (_ files: [URL], _ complete: Bool) -> Void = { _, _ in }
        fileprivate init(phone: String, code: String, count: Int, size: UInt64) {
            self.phone = phone; self.code = code; self.count = count; self.size = size
        }
    }

    /// Asks the user about a phone that is not always accepted. On the main thread.
    var onRequest: (Request) -> Void = { _ in }
    /// A phone that is always accepted starts sending. On the main thread.
    var onArriving: (Request) -> Void = { _ in }
    // These run on background threads.
    var knownKey: (_ id: Data) -> Data? = { _ in nil }
    var remember: (_ id: Data, _ key: Data, _ phone: String) -> Void = { _, _, _ in }
    /// Where files go: starts one, and gives it its name once it is complete.
    var hasRoom: (UInt64) -> Bool = { _ in true }
    var create: (_ id: Data) throws -> URL = { _ in throw CocoaError(.fileWriteUnknown) }
    var keep: (_ temporary: URL, _ name: String) throws -> URL = { u, _ in u }
    /// For phones that came over Bluetooth: into their network, and out of it again.
    var join: NearbySession.Join = { _, _, _ in [] }
    var leave: () -> Void = {}

    /// How long the user has to answer, in seconds.
    var patience = 60.0
    /// How long a phone whose connection was lost has to come back.
    var lostPatience = 60.0
    private let lock = NSLock()
    private var running = 0, guests = 0, asking = false
    private var declined: [UInt32: Date] = [:]

    /// Starts listening and returns the port; an earlier start ends.
    func start() -> UInt16? {
        guard let (listener, port) = Wire.listen() else { return nil }
        let turn = lock.withLock { running += 1; return running }
        Wire.thread { [weak self] in
            while let self, self.lock.withLock({ self.running == turn }) {
                var p = pollfd(fd: listener, events: Int16(POLLIN), revents: 0)
                guard poll(&p, 1, 300) > 0 else { continue }
                var from = sockaddr_in(), length = socklen_t(MemoryLayout<sockaddr_in>.size)
                let c = withUnsafeMutablePointer(to: &from) { $0.withMemoryRebound(to: sockaddr.self, capacity: 1) { accept(listener, $0, &length) } }
                guard c >= 0 else { continue }
                guard self.lock.withLock({ if self.guests >= 4 { return false }; self.guests += 1; return true }) else { close(c); continue }
                let address = from.sin_addr.s_addr
                Wire.thread {
                    let door = Door(c)
                    self.serve(c, address, door)
                    door.close()
                    self.lock.withLock { self.guests -= 1 }
                }
            }
            close(listener)
        }
        return port
    }

    func stop() { lock.withLock { running += 1 } }

    /// A phone has come over Bluetooth. `address` tells it apart from others.
    func welcome(_ mux: Mux, _ address: UInt32) {
        guard lock.withLock({ if guests >= 4 { return false }; guests += 1; return true }) else { close(mux.talk); return }
        Wire.thread { [self] in
            let door = Door(mux.talk)
            serve(mux.talk, address, door, mux)
            door.close()
            lock.withLock { guests -= 1 }
        }
    }

    // MARK: One connection

    /// A connection that another thread can end while it is open.
    private final class Door {
        private let lock = NSLock()
        private var c: Int32
        init(_ c: Int32) { self.c = c }
        func end() { lock.withLock { if c >= 0 { shutdown(c, SHUT_RDWR) } } }
        func close() { lock.withLock { Darwin.close(c); c = -1 } }
    }

    private func serve(_ c: Int32, _ address: UInt32, _ door: Door, _ mux: Mux? = nil) {
        Wire.prepare(c, seconds: 10)
        do {
            var known = false
            let session = try NearbySession(visitor: c) { id in
                let key = knownKey(id)
                known = key != nil
                return key
            }
            // Reading this also proves that a known phone has the kept key.
            let offer = try session.read()
            guard offer.count > 10 else { return }
            let name = FileServer.safeName(String(decoding: offer.dropFirst(10), as: UTF8.self))
            let request = Request(phone: String(name.prefix(60)), code: session.code ?? "",
                                  count: Int(Link.uint64(offer.prefix(2))), size: Link.uint64(offer[2..<10]))
            guard (1...1000).contains(request.count) else { return }
            request.cancel = { door.end() }
            if !hasRoom(request.size) { return try session.write(Data([Answer.full.rawValue])) }
            let answer = known ? .accept : ask(request, c, address)
            guard answer == .accept || answer == .always else { return try session.write(Data([answer.rawValue])) }
            if known { DispatchQueue.main.async { self.onArriving(request) } }
            let (files, complete) = (try? take(c, request, answer, known, session, door, mux)) ?? ([], false)
            if mux != nil { leave() }
            DispatchQueue.main.async { request.onEnd(files, complete) }
        } catch {}
    }

    /// After the user's yes: the names of the files, then the files.
    private func take(_ c: Int32, _ request: Request, _ answer: Answer, _ known: Bool, _ session: NearbySession, _ door: Door, _ mux: Mux?) throws -> ([URL], Bool) {
        try session.write(Data([answer.rawValue]))
        // A new phone's user compares the code before the names of the files come.
        Wire.limit(c, seconds: known ? 30 : 90)
        var headers: [Data] = []
        for _ in 0..<request.count {
            headers.append(try session.read())
            Wire.limit(c, seconds: 10)
        }
        if answer == .always { remember(NearbySession.id(session.keep), session.keep, request.phone) }
        guard let place = Wire.listen(both: true) else { return ([], false) }
        defer { close(place.0) }
        try session.tell(place.1, over: mux, join: join)
        return receive(c, request, headers, place, session, door)
    }

    /// Shows the request to the user and waits. One at a time, and not again right after a no.
    private func ask(_ request: Request, _ c: Int32, _ address: UInt32) -> Answer {
        guard lock.withLock({
            if asking || Date().timeIntervalSince(declined[address] ?? .distantPast) < 30 { return false }
            asking = true
            return true
        }) else { return .busy }
        defer { lock.withLock { asking = false } }
        let answered = DispatchSemaphore(value: 0)
        var answer: Answer?
        DispatchQueue.main.async {
            request.answer = { a in
                guard answer == nil else { return }
                answer = a
                answered.signal()
            }
            self.onRequest(request)
        }
        let end = Date().addingTimeInterval(patience)
        while answered.wait(timeout: .now() + 0.3) == .timedOut {
            var byte: UInt8 = 0
            let left = recv(c, &byte, 1, MSG_PEEK | MSG_DONTWAIT) == 0 // the phone's user gave up
            guard left || Date() > end else { continue }
            DispatchQueue.main.async {
                request.answer(.decline)
                request.onEnd([], false)
            }
            return .decline
        }
        if answer == .decline { lock.withLock { declined[address] = Date() } }
        return answer ?? .decline
    }

    /// The files come one after the other, each over connections of its own that may be lost and made again.
    private func receive(_ c: Int32, _ request: Request, _ headers: [Data], _ place: (Int32, UInt16), _ session: NearbySession, _ door: Door) -> ([URL], Bool) {
        let state = NSLock()
        var stopped = false, current: FileServer?, files: [URL] = [], before: UInt64 = 0
        func stop() {
            let server = state.withLock { () -> FileServer? in stopped = true; return current }
            server?.cancel()
        }
        DispatchQueue.main.async {
            request.cancel = {
                DispatchQueue.global().async {
                    if !state.withLock({ stopped }) { try? session.write(Data([NearbySession.stopped])) } // so that the phone doesn't try again
                    stop()
                }
            }
        }
        // The phone says so when its user cancels. Silence only means that the connection was lost.
        Wire.limit(c, seconds: 0)
        Wire.thread {
            if let message = try? session.read(), message == Data([NearbySession.stopped]) { stop() }
        }
        defer { door.end() }
        for header in headers {
            guard header.count > 44 else { return (files, false) }
            let id = Data(header.prefix(4)), size = Link.uint64(header[4..<12]), key = Data(header[12..<44])
            let name = FileServer.safeName(String(decoding: header.dropFirst(44), as: UTF8.self))
            // No more than the user agreed to.
            guard size <= request.size - before, let temporary = try? create(id), let file = try? FileHandle(forWritingTo: temporary) else { return (files, false) }
            var saved: URL?, shown = Date.distantPast
            let server = FileServer(id: id, key: key, size: size, job: .receive(file, save: { [self] in
                try file.close()
                saved = try keep(temporary, name)
            }), listener: place)
            server.patience = lostPatience
            let sofar = before
            server.onProgress = { moved in
                guard state.withLock({ if Date().timeIntervalSince(shown) < 0.1 { return false }; shown = Date(); return true }) else { return }
                DispatchQueue.main.async { request.onProgress(name, sofar + moved) }
            }
            // Until then the phone may still ask for the last answer, and the next file needs the same port.
            let closed = DispatchSemaphore(value: 0)
            var good = false
            server.onEnd = { good = $0 == nil }
            server.onClosed = { closed.signal() }
            if state.withLock({ if !stopped { current = server }; return stopped }) { try? FileManager.default.removeItem(at: temporary); return (files, false) }
            server.listen { _ in }
            closed.wait()
            guard good, let saved else {
                try? file.close()
                try? FileManager.default.removeItem(at: temporary)
                return (files, false)
            }
            files.append(saved)
            before += size
        }
        return (files, true)
    }
}
