import CryptoKit
import Foundation

/// Sends files to a phone this Mac is not paired with, once its user has accepted them (see PROTOCOL.md). The counterpart of
/// NearbyServer. All calls here and from here are on the main thread unless they say otherwise.
final class PhoneVisit {
    struct File {
        let url: URL, name: String, size: UInt64, id = Link.random(4), key = Link.random(32)
        init(url: URL, size: UInt64) { self.url = url; self.size = size; name = FileServer.safeName(url.lastPathComponent) }
    }
    enum Problem: Error { case unreachable, declined, full, busy, locked, notConfirmed, cannotOpen(String), stopped, notSaved, lost, noNetwork(UInt8) }

    /// Both screens show the code; the user compares them and calls `confirm`.
    var onCode: (String) -> Void = { _ in }
    /// The phone's user has accepted, and the files are on their way.
    var onStart: () -> Void = {}
    /// How much of everything has arrived, and whether the connection is lost at the moment.
    var onProgress: (UInt64, Bool) -> Void = { _, _ in }
    /// Once, also after `cancel`.
    var onEnd: (Problem?) -> Void = { _ in }
    /// The phone always accepts this Mac from now on, or has forgotten it when the key is nil. On a background thread.
    var remember: (Data?) -> Void = { _ in }
    /// Without a shared network: into the phone's own, and out of it again. On a background thread.
    var join: NearbySession.Join = { _, _, _ in [] }
    var leave: () -> Void = {}
    /// How long the user has to compare the code after the phone's user has accepted, and a lost phone to come back.
    var patience = 80.0, lostPatience = 120.0

    private let files: [File], connect: () -> Way?, kept: Data?, name: String
    private let lock = NSLock(), confirmed = DispatchSemaphore(value: 0)
    private var door: Int32 = -1, over = false, session: NearbySession?, current: FileServer?, reason: Problem?

    /// A connected socket, over a network or, with `mux`, over Bluetooth.
    struct Way { let socket: Int32, mux: Mux? }

    /// `kept` is the key from an earlier time with this phone, `name` this Mac's.
    init(files: [File], kept: Data?, name: String, connect: @escaping () -> Way?) {
        self.files = files; self.kept = kept; self.name = name; self.connect = connect
    }

    func start() {
        Wire.thread { [self] in
            var problem: Problem?
            do { try run() } catch let p as Problem { problem = p } catch { problem = .lost }
            let c = lock.withLock { () -> Int32 in let c = door; door = -1; over = true; problem = reason ?? problem; return c }
            if c >= 0 { close(c) }
            DispatchQueue.main.async { self.onEnd(problem) }
        }
    }

    /// The user says that the phone shows the same code.
    func confirm() { confirmed.signal() }

    func cancel() {
        DispatchQueue.global(qos: .userInitiated).async { [self] in
            let (session, moving) = lock.withLock { (self.session, current != nil) }
            if moving { try? session?.write(Data([NearbySession.stopped])) } // so that the phone doesn't try again
            stop(.stopped)
        }
    }

    private func stop(_ why: Problem) {
        let server = lock.withLock { () -> FileServer? in
            if over { return nil }
            over = true
            reason = why
            if door >= 0 { shutdown(door, SHUT_RDWR) }
            return current
        }
        server?.cancel()
        confirmed.signal()
    }

    private func run() throws {
        guard let way = connect() else { throw Problem.unreachable }
        let c = way.socket
        defer { if way.mux != nil { leave() } }
        guard lock.withLock({ if over { return false }; door = c; return true }) else { close(c); throw Problem.stopped }
        Wire.prepare(c, seconds: 10)
        let session = try NearbySession(visiting: c, kept: kept)
        if let code = session.code { DispatchQueue.main.async { self.onCode(code) } } else { confirmed.signal() }
        let size = files.reduce(0) { $0 + $1.size }
        try session.write(Link.bytes(UInt16(files.count)) + Link.bytes(size) + Data(name.utf8.prefix(180)))
        Wire.limit(c, seconds: 75) // the phone's user may need a minute
        let answer = try session.read().first
        switch answer {
        case NearbyServer.Answer.accept.rawValue, NearbyServer.Answer.always.rawValue: break
        case NearbyServer.Answer.full.rawValue: throw Problem.full
        case NearbyServer.Answer.busy.rawValue: throw Problem.busy
        case NearbyServer.Answer.locked.rawValue: throw Problem.locked
        default: throw Problem.declined
        }
        guard confirmed.wait(timeout: .now() + patience) == .success else { throw Problem.notConfirmed }
        guard !lock.withLock({ over }) else { throw Problem.stopped }
        // The phone connects here for the files.
        guard let place = Wire.listen(both: true) else { throw Problem.lost }
        defer { close(place.0) }
        for f in files { try session.write(f.id + Link.bytes(f.size) + f.key + Data(f.name.utf8)) }
        // Never over Bluetooth, which is far too slow for files.
        if let why = try session.tell(place.1, over: way.mux, join: join) {
            try? session.write(Data([NearbySession.stopped]))
            throw Problem.noNetwork(why)
        }
        if answer == NearbyServer.Answer.always.rawValue { remember(session.keep) } else if session.code != nil { remember(nil) }
        DispatchQueue.main.async { self.onStart() }
        Wire.limit(c, seconds: 0)
        lock.withLock { self.session = session }
        Wire.thread { [self] in listen(to: session) }
        var before: UInt64 = 0
        for f in files {
            try send(f, before, place)
            before += f.size
        }
    }

    /// What the phone says while files move. Silence only means that this connection was lost.
    private func listen(to session: NearbySession) {
        while let message = try? session.read() {
            switch message.first {
            case NearbySession.stopped: return stop(.stopped)
            case NearbySession.failed: return stop(.notSaved)
            case NearbySession.saved:
                let server = lock.withLock { current }
                if let server, server.id == message.dropFirst() { server.confirmed() }
            default: break
            }
        }
    }

    private func send(_ f: File, _ before: UInt64, _ place: (Int32, UInt16)) throws {
        guard let handle = try? FileHandle(forReadingFrom: f.url) else {
            try? session?.write(Data([NearbySession.stopped]))
            throw Problem.cannotOpen(f.name)
        }
        defer { try? handle.close() }
        let server = FileServer(id: f.id, key: f.key, size: f.size, job: .send(handle), listener: place)
        server.patience = lostPatience
        var shown = Date.distantPast, moved: UInt64 = 0
        let state = NSLock()
        server.onProgress = { [weak self] n in
            guard state.withLock({ moved = n; if Date().timeIntervalSince(shown) < 0.05 { return false }; shown = Date(); return true }) else { return }
            DispatchQueue.main.async { self?.onProgress(before + n, false) }
        }
        server.onLost = { [weak self] in
            let n = state.withLock { moved }
            DispatchQueue.main.async { self?.onProgress(before + n, true) }
        }
        let closed = DispatchSemaphore(value: 0)
        var problem: Error?
        server.onEnd = { problem = $0 }
        server.onClosed = { closed.signal() }
        guard lock.withLock({ if over { return false }; current = server; return true }) else { throw Problem.stopped }
        server.listen { _ in }
        closed.wait()
        if case FileServer.Problem.badData? = problem {
            try? session?.write(Data([NearbySession.stopped]))
            throw Problem.cannotOpen(f.name)
        }
        if problem != nil { throw Problem.lost }
        DispatchQueue.main.async { self.onProgress(before + f.size, false) }
    }
}

extension Wire {
    /// Connects to the first of these addresses that answers.
    static func connect(to addresses: [sockaddr_in], seconds: Int = 4) -> Int32? {
        for address in addresses {
            let c = socket(AF_INET, SOCK_STREAM, 0)
            guard c >= 0 else { return nil }
            let flags = fcntl(c, F_GETFL)
            _ = fcntl(c, F_SETFL, flags | O_NONBLOCK)
            var to = address
            let now = withUnsafePointer(to: &to) { $0.withMemoryRebound(to: sockaddr.self, capacity: 1) { Darwin.connect(c, $0, socklen_t(MemoryLayout<sockaddr_in>.size)) } }
            var p = pollfd(fd: c, events: Int16(POLLOUT), revents: 0), problem: Int32 = 0, length = socklen_t(MemoryLayout<Int32>.size)
            if now == 0 || errno == EINPROGRESS && poll(&p, 1, Int32(seconds * 1000)) > 0 && getsockopt(c, SOL_SOCKET, SO_ERROR, &problem, &length) == 0 && problem == 0 {
                _ = fcntl(c, F_SETFL, flags)
                return c
            }
            close(c)
        }
        return nil
    }
}
