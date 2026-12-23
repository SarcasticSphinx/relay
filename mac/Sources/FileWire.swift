import CryptoKit
import Foundation

/// One file over a direct connection from the phone (see PROTOCOL.md). The Mac listens and the phone connects, whichever
/// way the file goes. The key came over the encrypted Bluetooth link, so nobody else on the network can take part.
///
/// Plain sockets, because the Network framework reached only a third of their speed over Wi-Fi.
final class FileServer {
    static let chunk = 128 * 1024
    enum Job { case send(FileHandle), receive(FileHandle, save: () throws -> Void) }
    enum Problem: Error { case badData, lost, cancelled, cannotListen }

    /// Both are called on a background thread, and `onEnd` exactly once.
    var onProgress: (UInt64) -> Void = { _ in }
    var onEnd: (Error?) -> Void = { _ in }

    private let id: Data, key: Data, size: UInt64, job: Job
    private let lock = NSLock()
    private var connection: Int32 = -1, hasStarted = false, cancelled = false, strangers = 0

    init(id: Data, key: Data, size: UInt64, job: Job) {
        self.id = id; self.key = key; self.size = size; self.job = job
    }

    /// True once the phone has connected and proved that it has the key.
    var started: Bool { lock.withLock { hasStarted } }

    private func derive(_ what: String) -> Data { Link.hkdf(key, salt: id, info: "relay file " + what) }

    func cancel() {
        lock.withLock {
            cancelled = true
            if connection >= 0 { shutdown(connection, SHUT_RDWR) }
        }
    }

    func listen(ready: @escaping (UInt16) -> Void) {
        thread { [self] in
            let listener = socket(AF_INET, SOCK_STREAM, 0)
            var address = sockaddr_in(), length = socklen_t(MemoryLayout<sockaddr_in>.size)
            address.sin_family = sa_family_t(AF_INET)
            let ok = withUnsafeMutablePointer(to: &address) {
                $0.withMemoryRebound(to: sockaddr.self, capacity: 1) {
                    bind(listener, $0, length) == 0 && Darwin.listen(listener, 8) == 0 && getsockname(listener, $0, &length) == 0
                }
            }
            guard listener >= 0, ok else {
                if listener >= 0 { close(listener) }
                return onEnd(Problem.cannotListen)
            }
            ready(UInt16(bigEndian: address.sin_port))
            while !lock.withLock({ hasStarted || cancelled }) {
                var p = pollfd(fd: listener, events: Int16(POLLIN), revents: 0)
                guard poll(&p, 1, 200) > 0 else { continue }
                let c = accept(listener, nil, nil)
                guard c >= 0 else { continue }
                if lock.withLock({ strangers >= 8 }) { close(c); continue }
                lock.withLock { strangers += 1 }
                thread { [self] in greet(c) }
            }
            close(listener)
            if !started { onEnd(Problem.cancelled) }
        }
    }

    private func thread(_ work: @escaping () -> Void) {
        let t = Thread(block: work)
        t.qualityOfService = .userInitiated
        t.start()
    }

    /// Anyone on the network can connect, so nothing happens until the first bytes prove it is the phone.
    private func greet(_ c: Int32) {
        set(c, SOL_SOCKET, SO_NOSIGPIPE, Int32(1))
        set(c, IPPROTO_TCP, TCP_NODELAY, Int32(1))
        limit(c, seconds: 5)
        let secret = SymmetricKey(data: key)
        let known = (try? read(c, 32)).map {
            HMAC<SHA256>.isValidAuthenticationCode(HMAC<SHA256>.authenticationCode(for: derive("token"), using: secret), authenticating: $0, using: secret)
        } ?? false
        let first = lock.withLock { () -> Bool in
            strangers -= 1
            guard known, !hasStarted, !cancelled else { return false }
            hasStarted = true
            connection = c
            return true
        }
        guard first else { close(c); return }
        limit(c, seconds: 30) // gives up when nothing moves for that long
        // Keeps macOS from slowing Relay down in the background, or going to sleep, in the middle of a file.
        let activity = ProcessInfo.processInfo.beginActivity(options: .userInitiated, reason: "Sending or receiving a file")
        var problem: Error?
        do {
            switch job {
            case .send(let file): try send(file, c)
            case .receive(let file, let save): try receive(file, c, save)
            }
        } catch { problem = error }
        ProcessInfo.processInfo.endActivity(activity)
        lock.withLock { connection = -1 }
        close(c)
        onEnd(problem)
    }

    private func send(_ file: FileHandle, _ c: Int32) throws {
        let key = SymmetricKey(data: derive("data"))
        var sent: UInt64 = 0, counter: UInt64 = 0
        repeat {
            try autoreleasepool {
                let want = Int(min(UInt64(FileServer.chunk), size - sent))
                let data = want == 0 ? Data() : try file.read(upToCount: want) ?? Data()
                guard data.count == want else { throw Problem.badData }
                sent += UInt64(want)
                let box = try AES.GCM.seal(Data([sent == size ? 1 : 0]) + data, using: key, nonce: Link.nonce(counter))
                counter += 1
                try write(c, Link.bytes(UInt32(box.ciphertext.count + 16)) + box.ciphertext + box.tag)
                onProgress(sent)
            }
        } while sent < size
        guard try read(c, 32) == derive("done") else { throw Problem.lost }
    }

    private func receive(_ file: FileHandle, _ c: Int32, _ save: () throws -> Void) throws {
        let key = SymmetricKey(data: derive("data"))
        var got: UInt64 = 0, counter: UInt64 = 0, last = false
        while !last {
            try autoreleasepool {
                let n = Int(Link.uint64(try read(c, 4)))
                guard n >= 17, n <= FileServer.chunk + 17 else { throw Problem.badData }
                let sealed = try read(c, n)
                let box = try AES.GCM.SealedBox(nonce: Link.nonce(counter), ciphertext: sealed.dropLast(16), tag: sealed.suffix(16))
                let plain = try AES.GCM.open(box, using: key)
                counter += 1
                got += UInt64(plain.count - 1)
                last = plain.first == 1
                guard got <= size, !last || got == size else { throw Problem.badData }
                try file.write(contentsOf: plain.dropFirst())
                onProgress(got)
            }
        }
        try save()
        try write(c, derive("done"))
    }

    // MARK: Sockets

    private func set<T: BitwiseCopyable>(_ c: Int32, _ level: Int32, _ option: Int32, _ value: T) {
        var v = value
        setsockopt(c, level, option, &v, socklen_t(MemoryLayout<T>.size))
    }

    private func limit(_ c: Int32, seconds: Int) {
        set(c, SOL_SOCKET, SO_RCVTIMEO, timeval(tv_sec: seconds, tv_usec: 0))
        set(c, SOL_SOCKET, SO_SNDTIMEO, timeval(tv_sec: seconds, tv_usec: 0))
    }

    private func read(_ c: Int32, _ count: Int) throws -> Data {
        var data = Data(count: count), at = 0
        while at < count {
            let n = data.withUnsafeMutableBytes { recv(c, $0.baseAddress! + at, count - at, 0) }
            if n < 0, errno == EINTR { continue }
            guard n > 0 else { throw Problem.lost }
            at += n
        }
        return data
    }

    private func write(_ c: Int32, _ data: Data) throws {
        var at = 0
        while at < data.count {
            let n = data.withUnsafeBytes { Darwin.send(c, $0.baseAddress! + at, data.count - at, 0) }
            if n < 0, errno == EINTR { continue }
            guard n > 0 else { throw Problem.lost }
            at += n
        }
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
