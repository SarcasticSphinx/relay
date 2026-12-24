import Foundation

/// A two-way stream of bytes that is not a socket, such as a Bluetooth channel.
protocol ByteChannel: AnyObject {
    /// Waits for at least one byte. Nil at the end.
    func read() -> Data?
    /// Waits until there is room. False at the end.
    func write(_ data: Data) -> Bool
    func close()
}

/// Several connections over a single one that is not a network (see PROTOCOL.md): what a phone and this Mac say to each other,
/// and files if there is no faster way. Each one ends in an ordinary socket, so that everything else works as over Wi-Fi.
final class Mux {
    private static let packet = 4 << 10, waiting = Int32(16 << 10)

    /// The first connection, for the talk. All others end with it. Whoever uses it closes it.
    let talk: Int32
    private let channel: ByteChannel, lock = NSLock(), writing = NSLock()
    /// This side's ends, by number.
    private var open: [UInt8: Int32] = [:]
    private var last: UInt8 = 0, over = false, port: UInt16?
    /// Numbers before `last` that nothing has come from yet: when several start at once, a later one can be quicker.
    private var late: Set<UInt8> = []

    init?(_ channel: ByteChannel) {
        var pair: [Int32] = [-1, -1]
        guard socketpair(AF_UNIX, SOCK_STREAM, 0, &pair) == 0 else { return nil }
        self.channel = channel
        talk = pair[0]
        open[0] = pair[1]
        let ours = pair[1]
        Wire.set(ours, SOL_SOCKET, SO_NOSIGPIPE, Int32(1))
        Wire.thread { self.write(0, ours) }
        Wire.thread { self.read() }
    }

    /// The phone's connections for files lead to this port of this Mac, and to no other. Nil: nowhere.
    func lead(to port: UInt16?) { lock.withLock { self.port = port } }

    /// From one socket to the channel.
    private func write(_ n: UInt8, _ c: Int32) {
        var bytes = [UInt8](repeating: 0, count: Mux.packet)
        while true {
            let count = recv(c, &bytes, Mux.packet, 0)
            if count < 0, errno == EINTR { continue }
            guard count > 0, send(n, Data(bytes[0..<count])) else { break }
        }
        let told = lock.withLock { () -> Bool in
            defer { if open[n] == c { open[n] = nil } }
            return open[n] != c
        }
        if !told { _ = send(n, Data()) }
        Darwin.close(c)
        guard n == 0 else { return }
        // The phone hangs up once it has heard that. Closing at once could lose the last words.
        for _ in 0..<20 where !told && !lock.withLock({ over }) { Thread.sleep(forTimeInterval: 0.1) }
        close()
    }

    private func send(_ n: UInt8, _ data: Data) -> Bool {
        writing.withLock { channel.write(Data([n]) + Link.bytes(UInt16(data.count)) + data) }
    }

    /// From the channel to the sockets.
    private func read() {
        var came = Data()
        reading: while let more = channel.read() {
            came.append(more)
            while came.count >= 3 {
                let n = came[came.startIndex], count = Int(came[came.startIndex + 1]) << 8 | Int(came[came.startIndex + 2])
                guard came.count >= 3 + count else { break }
                let data = Data(came.dropFirst(3).prefix(count))
                came = Data(came.dropFirst(3 + count))
                deliver(n, data)
                if n == 0, count == 0 { break reading }
            }
        }
        close()
    }

    private func deliver(_ n: UInt8, _ data: Data) {
        if data.isEmpty {
            // Held so that nobody closes it, and another one gets its number, in between.
            return lock.withLock {
                if let c = open.removeValue(forKey: n) { shutdown(c, SHUT_WR) } else { _ = isNew(n) }
            }
        }
        guard let c = lock.withLock({ open[n] }) ?? join(n) else { return }
        try? Wire.write(c, data)
    }

    /// True once for each connection. With the lock held.
    private func isNew(_ n: UInt8) -> Bool {
        guard n > 0 else { return false }
        if late.remove(n) != nil { return true }
        // The numbers go round, so one that is a little further on is new, and any other is old.
        guard (1...16).contains((Int(n) - Int(last) + 255) % 255) else { return false }
        while last % 255 + 1 != n { last = last % 255 + 1; late.insert(last) }
        last = n
        return true
    }

    /// The phone's next connection for a file.
    private func join(_ n: UInt8) -> Int32? {
        guard let port = lock.withLock({ () -> UInt16? in
            isNew(n) ? port : nil // or the rest of one that has ended
        }) else { return nil }
        let c = socket(AF_INET, SOCK_STREAM, 0)
        guard c >= 0 else { return nil }
        Wire.prepare(c, seconds: 0)
        // Small, because what waits in between looks as if it had arrived.
        Wire.set(c, SOL_SOCKET, SO_RCVBUF, Mux.waiting)
        var to = sockaddr_in()
        to.sin_family = sa_family_t(AF_INET)
        to.sin_port = port.bigEndian
        to.sin_addr.s_addr = inet_addr("127.0.0.1")
        guard withUnsafePointer(to: &to, { $0.withMemoryRebound(to: sockaddr.self, capacity: 1) { connect(c, $0, socklen_t(MemoryLayout<sockaddr_in>.size)) } }) == 0,
              lock.withLock({ if over { return false }; open[n] = c; return true })
        else {
            Darwin.close(c)
            _ = send(n, Data())
            return nil
        }
        Wire.thread { self.write(n, c) }
        return c
    }

    func close() {
        let first = lock.withLock { () -> Bool in
            if over { return false }
            over = true
            for c in open.values { shutdown(c, SHUT_RDWR) }
            return true
        }
        if first { channel.close() }
    }
}
