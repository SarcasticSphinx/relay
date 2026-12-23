import CryptoKit
import Foundation

/// One file over direct connections from the phone (see PROTOCOL.md). The Mac listens and the phone connects, whichever way
/// the file goes. The key came over an encrypted link, so nobody else on the network can take part.
///
/// A lost connection does not end the transfer: the phone connects again and both carry on where they were. A large file from
/// the phone comes in several parts at once, each over its own connection, because that is faster over Wi-Fi.
///
/// Plain sockets, because the Network framework reached only a third of their speed over Wi-Fi.
final class FileServer {
    /// The largest block, and the one to start with: over a slow connection, small ones show better how far it is.
    static let chunk = 128 * 1024, first = 16 * 1024
    /// In the number of parts: whoever receives says how far it is.
    private static let tells: UInt8 = 0x80
    private static let soFar: UInt8 = 1, done: UInt8 = 2
    enum Job { case send(FileHandle), receive(FileHandle, save: () throws -> Void) }
    enum Problem: Error { case badData, lost, cancelled, cannotListen }

    /// These are called on background threads, and `onEnd` exactly once.
    var onProgress: (UInt64) -> Void = { _ in }
    var onEnd: (Error?) -> Void = { _ in }
    /// No connection is left, and the phone has to find this Mac again. Repeated while that lasts.
    var onLost: () -> Void = {}
    /// Nothing listens any more. After the end, because the phone may ask for the last answer again.
    var onClosed: () -> Void = {}
    /// How long the phone has to come back, in seconds.
    var patience = 120.0

    private final class Part {
        let from: UInt64, size: UInt64, turn = DispatchSemaphore(value: 1)
        /// `there` is how much of what moved has certainly arrived.
        var moved: UInt64 = 0, there: UInt64 = 0, connection: Int32 = -1, complete = false, told = false
        init(from: UInt64, size: UInt64) { self.from = from; self.size = size }
    }

    let id: Data
    private let key: Data, size: UInt64, job: Job, given: (Int32, UInt16)?
    private let lock = NSLock()
    private var parts: [Part] = [], strangers = 0
    private var hasStarted = false, ended = false, failed = false, alive = Date()

    /// `listener` is one that is used for several files in a row; it stays open.
    init(id: Data, key: Data, size: UInt64, job: Job, listener: (Int32, UInt16)? = nil) {
        self.id = id; self.key = key; self.size = size; self.job = job; given = listener
    }

    /// True once the phone has connected and proved that it has the key.
    var started: Bool { lock.withLock { hasStarted } }

    func cancel() { end(Problem.cancelled) }

    /// The phone said over another way that it has the whole file.
    func confirmed() {
        lock.withLock { for p in parts { p.told = true } }
        end(nil)
    }

    private func end(_ problem: Error?) {
        let first = lock.withLock { () -> Bool in
            if ended { return false }
            ended = true
            failed = problem != nil
            alive = Date()
            if failed { for p in parts where p.connection >= 0 { shutdown(p.connection, SHUT_RDWR) } }
            return true
        }
        if first { onEnd(problem) }
    }

    func listen(ready: @escaping (UInt16) -> Void) {
        Wire.thread { [self] in
            defer { onClosed() }
            guard let (listener, port) = given ?? Wire.listen(both: true) else { return end(Problem.cannotListen) }
            // Keeps macOS from slowing Relay down in the background, or going to sleep, in the middle of a file.
            var activity: NSObjectProtocol?
            var lastTold = Date()
            ready(port)
            while true {
                let (over, away, quiet) = lock.withLock { () -> (Bool, Bool, Double) in
                    let quiet = Date().timeIntervalSince(alive)
                    // After the end, a phone that missed the last answer may ask for it again.
                    let answered = failed || parts.allSatisfy(\.told) || quiet > 5
                    return (ended && answered, (hasStarted || given != nil) && !ended && parts.allSatisfy { $0.connection < 0 }, quiet)
                }
                if over { break }
                if started, activity == nil {
                    activity = ProcessInfo.processInfo.beginActivity(options: .userInitiated, reason: "Sending or receiving a file")
                }
                if away {
                    if quiet > patience { end(Problem.lost); break }
                    if quiet > 1, Date().timeIntervalSince(lastTold) > 3 { lastTold = Date(); onLost() }
                }
                var p = pollfd(fd: listener, events: Int16(POLLIN), revents: 0)
                guard poll(&p, 1, 100) > 0 else { continue }
                // With a shared listener, a connection after the end is for the next file.
                if given != nil, lock.withLock({ ended && (failed || parts.allSatisfy(\.told)) }) { break }
                let c = accept(listener, nil, nil)
                guard c >= 0 else { continue }
                guard Wire.isNear(c) else { close(c); continue }
                guard lock.withLock({ if strangers >= 12 { return false }; strangers += 1; return true }) else { close(c); continue }
                Wire.thread { [self] in
                    greet(c)
                    close(c)
                }
            }
            if given == nil { close(listener) }
            if let activity { ProcessInfo.processInfo.endActivity(activity) }
        }
    }

    private func derive(_ what: String, _ more: Data = Data()) -> Data { Link.hkdf(key, salt: id + more, info: "relay file " + what) }

    /// Anyone on the network can connect, so nothing happens until the first bytes prove it is the phone:
    /// `nonce 8 | part 1 | parts 1 | offset 8 | proof 32`. The answer is `offset 8 | proof 32`.
    private func greet(_ c: Int32) {
        Wire.prepare(c, seconds: 5)
        let hello = try? Wire.read(c, 50)
        lock.withLock { strangers -= 1 }
        guard let hello, HMAC<SHA256>.isValidAuthenticationCode(hello.suffix(32), authenticating: hello.prefix(18), using: SymmetricKey(data: derive("hello")))
        else { return }
        let nonce = Data(hello.prefix(8)), index = Int(hello[8]), count = Int(hello[9] & ~FileServer.tells), tells = hello[9] & FileServer.tells != 0, offset = Link.uint64(hello[10..<18])
        let part = lock.withLock { () -> Part? in
            if parts.isEmpty, (1...8).contains(count) { parts = FileServer.split(size, count).map { Part(from: $0, size: $1) } }
            guard !failed, parts.count == count, index < count else { return nil }
            // The phone gave up on the earlier connection of this part, even if this Mac has not noticed.
            if parts[index].connection >= 0 { shutdown(parts[index].connection, SHUT_RDWR) }
            return parts[index]
        }
        guard let part else { return }
        part.turn.wait()
        defer { part.turn.signal() }
        guard lock.withLock({
            if failed { return false }
            part.connection = c
            hasStarted = true
            alive = Date()
            return true
        }) else { return }
        defer { lock.withLock { part.connection = -1 } }
        Wire.limit(c, seconds: 10) // when nothing moves for that long, the phone connects again
        let own = nonce + Data([UInt8(index)])
        do {
            if case .send = job, count != 1 || offset > size { throw Problem.badData }
            if case .receive = job {} else { part.moved = offset; part.there = offset }
            let at = Link.bytes(part.moved)
            try Wire.write(c, at + Data(HMAC<SHA256>.authenticationCode(for: nonce + at, using: SymmetricKey(data: derive("reply")))))
            switch job {
            case .send(let file): try send(file, part, c, own, tells)
            case .receive(let file, let save): try receive(file, part, c, own, tells, save)
            }
        } catch Problem.lost {
            lock.withLock { alive = Date() }
        } catch { end(error) }
    }

    /// Where each part starts and how long it is. All but the last are whole blocks.
    static func split(_ size: UInt64, _ count: Int) -> [(UInt64, UInt64)] {
        let block = UInt64(chunk), each = (size / UInt64(count) + block - 1) / block * block
        return (0..<UInt64(count)).map { n in
            let from = min(size, n * each)
            return (from, n == UInt64(count) - 1 ? size - from : min(size, from + each) - from)
        }
    }

    private func moved(_ part: Part, _ bytes: UInt64, there: UInt64) {
        let all = lock.withLock { () -> UInt64 in
            part.moved = bytes
            part.there = min(bytes, max(part.there, there))
            alive = Date()
            return parts.reduce(0) { $0 + $1.there }
        }
        onProgress(all)
    }

    private func send(_ file: FileHandle, _ part: Part, _ c: Int32, _ own: Data, _ tells: Bool) throws {
        let key = SymmetricKey(data: derive("data", own))
        var sent = part.moved, there = sent, counter: UInt64 = 0, block = FileServer.first
        try file.seek(toOffset: sent)
        repeat {
            try autoreleasepool {
                let want = Int(min(UInt64(block), size - sent))
                let data = want == 0 ? Data() : try file.read(upToCount: want) ?? Data()
                guard data.count == want else { throw Problem.badData }
                sent += UInt64(want)
                let box = try AES.GCM.seal(Data([sent == size ? 1 : 0]) + data, using: key, nonce: Link.nonce(counter))
                counter += 1
                let since = Date()
                try Wire.write(c, Link.bytes(UInt32(box.ciphertext.count + 16)) + box.ciphertext + box.tag)
                let took = Date().timeIntervalSince(since)
                if took < 0.03 { block = min(FileServer.chunk, block * 2) } else if took > 0.25 { block = max(FileServer.first, block / 2) }
                if !tells { there = sent }
                while tells, let answer = Wire.waiting(c, 9) {
                    guard answer[0] == FileServer.soFar else { throw Problem.badData }
                    there = Link.uint64(answer.dropFirst())
                }
                moved(part, sent, there: there)
            }
        } while sent < size
        Wire.limit(c, seconds: 30) // the phone is saving
        while tells, case let what = try Wire.read(c, 1)[0], what != FileServer.done {
            guard what == FileServer.soFar else { throw Problem.badData }
            moved(part, sent, there: Link.uint64(try Wire.read(c, 8)))
        }
        guard try Wire.read(c, 32) == derive("done", own) else { throw Problem.badData }
        lock.withLock { part.told = true }
        end(nil)
    }

    private func receive(_ file: FileHandle, _ part: Part, _ c: Int32, _ own: Data, _ tells: Bool, _ save: () throws -> Void) throws {
        let key = SymmetricKey(data: derive("data", own))
        var got = part.moved, counter: UInt64 = 0, last = false, told = Date.distantPast
        while !last {
            try autoreleasepool {
                let n = Int(Link.uint64(try Wire.read(c, 4)))
                guard n >= 17, n <= FileServer.chunk + 17 else { throw Problem.badData }
                let sealed = try Wire.read(c, n)
                let box = try AES.GCM.SealedBox(nonce: Link.nonce(counter), ciphertext: sealed.dropLast(16), tag: sealed.suffix(16))
                let plain = try AES.GCM.open(box, using: key)
                counter += 1
                last = plain.first == 1
                let end = got + UInt64(plain.count - 1)
                guard end <= part.size, !last || end == part.size else { throw Problem.badData }
                if plain.count > 1 { try Wire.store(plain.dropFirst(), in: file.fileDescriptor, at: part.from + got) }
                got = end
                moved(part, got, there: got)
                if tells, !last, Date().timeIntervalSince(told) > 0.05 {
                    told = Date()
                    try Wire.write(c, Data([FileServer.soFar]) + Link.bytes(got))
                }
            }
        }
        // Whoever completes the last part saves the file, before telling the phone.
        let whole = lock.withLock { () -> Bool in
            let already = part.complete
            part.complete = true
            return !already && parts.allSatisfy(\.complete)
        }
        if whole {
            try save()
            end(nil)
        }
        try Wire.write(c, (tells ? Data([FileServer.done]) : Data()) + derive("done", own))
        lock.withLock { part.told = true }
    }

    /// A file name that can't point anywhere else or hide itself.
    static func safeName(_ s: String) -> String {
        let bad = CharacterSet.controlCharacters.union(CharacterSet(charactersIn: "/:\\\u{202A}\u{202B}\u{202C}\u{202D}\u{202E}\u{2066}\u{2067}\u{2068}\u{2069}"))
        var name = String(s.unicodeScalars.map { bad.contains($0) ? "_" : Character($0) })
        name = String(name.drop { $0 == "." || $0.isWhitespace }).trimmingCharacters(in: .whitespaces)
        guard name.count > 120 else { return name.isEmpty ? "File" : name }
        let end = (name as NSString).pathExtension
        return end.isEmpty || end.count > 11 ? String(name.prefix(120)) : String(name.prefix(119 - end.count)) + "." + end
    }
}

/// Plain sockets.
enum Wire {
    static func thread(_ work: @escaping () -> Void) {
        let t = Thread(block: work)
        t.qualityOfService = .userInitiated
        t.start()
    }

    /// A listening socket on a free port, for IPv4 or for `both` kinds of addresses.
    static func listen(both: Bool = false) -> (Int32, UInt16)? {
        if both { return listenToBoth() }
        let listener = socket(AF_INET, SOCK_STREAM, 0)
        guard listener >= 0 else { return nil }
        var address = sockaddr_in(), length = socklen_t(MemoryLayout<sockaddr_in>.size)
        address.sin_family = sa_family_t(AF_INET)
        let ok = withUnsafeMutablePointer(to: &address) {
            $0.withMemoryRebound(to: sockaddr.self, capacity: 1) {
                bind(listener, $0, length) == 0 && Darwin.listen(listener, 8) == 0 && getsockname(listener, $0, &length) == 0
            }
        }
        guard ok else { close(listener); return nil }
        return (listener, UInt16(bigEndian: address.sin_port))
    }

    private static func listenToBoth() -> (Int32, UInt16)? {
        let listener = socket(AF_INET6, SOCK_STREAM, 0)
        guard listener >= 0 else { return listen() }
        set(listener, IPPROTO_IPV6, IPV6_V6ONLY, Int32(0))
        var address = sockaddr_in6(), length = socklen_t(MemoryLayout<sockaddr_in6>.size)
        address.sin6_family = sa_family_t(AF_INET6)
        let ok = withUnsafeMutablePointer(to: &address) {
            $0.withMemoryRebound(to: sockaddr.self, capacity: 1) {
                bind(listener, $0, length) == 0 && Darwin.listen(listener, 8) == 0 && getsockname(listener, $0, &length) == 0
            }
        }
        guard ok else { close(listener); return listen() }
        return (listener, UInt16(bigEndian: address.sin6_port))
    }

    /// False for an IPv6 address from outside this Mac's own network, which has no business here.
    static func isNear(_ c: Int32) -> Bool {
        var from = sockaddr_in6(), length = socklen_t(MemoryLayout<sockaddr_in6>.size)
        guard withUnsafeMutablePointer(to: &from, { $0.withMemoryRebound(to: sockaddr.self, capacity: 1) { getpeername(c, $0, &length) } }) == 0 else { return false }
        guard from.sin6_family == sa_family_t(AF_INET6) else { return true }
        let b = withUnsafeBytes(of: from.sin6_addr) { [UInt8]($0) }
        return b[0] == 0xfe && b[1] & 0xc0 == 0x80 || b.prefix(10).allSatisfy { $0 == 0 } && b[10] == 0xff && b[11] == 0xff
    }

    static func prepare(_ c: Int32, seconds: Int) {
        set(c, SOL_SOCKET, SO_NOSIGPIPE, Int32(1))
        set(c, IPPROTO_TCP, TCP_NODELAY, Int32(1))
        limit(c, seconds: seconds)
    }

    static func set<T: BitwiseCopyable>(_ c: Int32, _ level: Int32, _ option: Int32, _ value: T) {
        var v = value
        setsockopt(c, level, option, &v, socklen_t(MemoryLayout<T>.size))
    }

    static func limit(_ c: Int32, seconds: Int) {
        set(c, SOL_SOCKET, SO_RCVTIMEO, timeval(tv_sec: seconds, tv_usec: 0))
        set(c, SOL_SOCKET, SO_SNDTIMEO, timeval(tv_sec: seconds, tv_usec: 0))
    }

    static func read(_ c: Int32, _ count: Int) throws -> Data {
        var data = Data(count: count), at = 0
        while at < count {
            let n = data.withUnsafeMutableBytes { recv(c, $0.baseAddress! + at, count - at, 0) }
            if n < 0, errno == EINTR { continue }
            guard n > 0 else { throw FileServer.Problem.lost }
            at += n
        }
        return data
    }

    /// This many bytes if they have already arrived.
    static func waiting(_ c: Int32, _ count: Int) -> Data? {
        var data = Data(count: count)
        func take(_ flags: Int32) -> Bool { data.withUnsafeMutableBytes { recv(c, $0.baseAddress!, count, flags | MSG_DONTWAIT) } == count }
        return take(MSG_PEEK) && take(0) ? data : nil
    }

    static func write(_ c: Int32, _ data: Data) throws {
        var at = 0
        while at < data.count {
            let n = data.withUnsafeBytes { Darwin.send(c, $0.baseAddress! + at, data.count - at, 0) }
            if n < 0, errno == EINTR { continue }
            guard n > 0 else { throw FileServer.Problem.lost }
            at += n
        }
    }

    /// Writes at a place in a file, so that several parts can arrive at once.
    static func store(_ data: Data, in file: Int32, at offset: UInt64) throws {
        let bytes = Data(data)
        var at = 0
        while at < bytes.count {
            let n = bytes.withUnsafeBytes { pwrite(file, $0.baseAddress! + at, bytes.count - at, off_t(offset) + off_t(at)) }
            if n < 0, errno == EINTR { continue }
            guard n > 0 else { throw CocoaError(.fileWriteUnknown) }
            at += n
        }
    }
}
