import CoreWLAN
import Foundation

/// The phone's own Wi-Fi network, for when it shares no other with this Mac. This Mac joins it for files and then goes back to
/// its usual one. Used on the main thread.
final class DirectNetwork {
    static let shared = DirectNetwork()
    private let queue = DispatchQueue(label: "relay.wifi", qos: .userInitiated)
    /// The network this Mac is in or on its way to.
    private var name: String?
    private var joined: Bool { name != nil }
    /// It belongs to a phone that is not the paired one.
    private var visiting = false
    /// Wi-Fi was off, and is turned off again afterwards.
    private var turnedOn = false
    /// This Mac's address there that is ready at once. macOS takes two more seconds for the usual kind.
    private(set) var quick: String?
    /// macOS's tool is still at work. Used on the queue.
    private let joining = DispatchGroup()

    /// True while this Mac has an address in the paired phone's network.
    var isJoined: Bool { joined && !visiting && (quick != nil || DirectNetwork.address() != nil) }

    func join(_ name: String, _ password: String, done: @escaping (Bool) -> Void) {
        guard !visiting else { return done(false) }
        if isJoined, name == self.name { return done(true) }
        enter(name, password, done)
    }

    /// The network of a phone that is not the paired one. Returns this Mac's addresses there. Waits, so not on the main thread.
    func visit(_ name: String, _ password: String) -> [String] {
        guard name.hasPrefix("DIRECT-"), name.utf8.count <= 32, (8...63).contains(password.utf8.count) else { return [] }
        let done = DispatchSemaphore(value: 0)
        var places: [String] = []
        DispatchQueue.main.async { [self] in
            guard !joined else { done.signal(); return }
            visiting = true
            enter(name, password) { [self] ok in
                if ok { places = [quick, DirectNetwork.address()].compactMap { $0 } }
                done.signal()
            }
        }
        done.wait()
        return places
    }

    /// The phone's files are through.
    func endVisit() { DispatchQueue.main.async { if self.visiting { self.leave() } } }

    private func enter(_ name: String, _ password: String, _ done: @escaping (Bool) -> Void) {
        self.name = name
        queue.async { [self] in
            let start = Date()
            var on = false, fast: String?
            let ok = connect(name, password, &on, &fast)
            log.notice("the phone's network: \(ok ? "joined" : "not joined", privacy: .public) after \(Int(Date().timeIntervalSince(start) * 1000)) ms")
            DispatchQueue.main.async { [self] in
                turnedOn = turnedOn || on
                if ok, self.name == name { quick = fast }
                if !ok { leave() }
                done(ok)
            }
        }
    }

    /// Back to the usual network, which macOS chooses by itself.
    func leave() {
        guard joined else { return }
        let old = name ?? "", off = turnedOn
        name = nil
        visiting = false
        turnedOn = false
        quick = nil
        queue.async { [self] in
            _ = joining.wait(timeout: .now() + 10)
            DirectNetwork.goBack(off, from: old)
        }
    }

    /// The same, for when Relay is about to quit.
    func leaveNow() {
        leave()
        queue.sync {}
    }

    private static func goBack(_ off: Bool, from name: String) {
        guard let wifi = CWWiFiClient.shared().interface() else { return }
        wifi.disassociate()
        do {
            try wifi.setPower(false)
            tool("-removepreferredwirelessnetwork", wifi.interfaceName ?? "en0", name) // or macOS might join it again by itself
            if !off { try wifi.setPower(true) }
        } catch { log.error("Wi-Fi: \(error.localizedDescription, privacy: .public)") }
    }

    private func connect(_ name: String, _ password: String, _ on: inout Bool, _ quick: inout String?) -> Bool {
        guard let wifi = CWWiFiClient.shared().interface() else { return false }
        if !wifi.powerOn() {
            do { try wifi.setPower(true) } catch { return false }
            on = true
        }
        // CoreWLAN lets an app join a network only if it knows where the Mac is. macOS's own tool needs no such permission.
        let end = Date().addingTimeInterval(16), port = wifi.interfaceName ?? "en0"
        while Date() < end {
            let start = Date(), before = Neighbor.address(on: port), lock = NSLock()
            var said: String?, patience = end.addingTimeInterval(8)
            _ = joining.wait(timeout: .now() + 10)
            joining.enter()
            Wire.thread { [joining] in
                let answer = DirectNetwork.tool("-setairportnetwork", port, name, password)
                log.notice("joining the phone's network: \(answer.isEmpty ? "done" : answer.replacingOccurrences(of: name, with: "it"), privacy: .public) after \(Int(Date().timeIntervalSince(start) * 1000)) ms")
                lock.withLock { said = answer }
                joining.leave()
            }
            while Date() < patience {
                let answer = lock.withLock { said }
                if let answer {
                    if !answer.isEmpty { break }
                    if DirectNetwork.address() != nil { return true }
                    patience = min(patience, Date().addingTimeInterval(8))
                }
                // This Mac has another address in every network, so a new one means that it has arrived, before the tool says so.
                if let now = Neighbor.address(on: port), answer != nil || before != nil && now != before, Neighbor.answers(to: now, on: port) {
                    quick = now
                    return true
                }
                Thread.sleep(forTimeInterval: 0.05)
            }
            // A network that has just appeared may take more than one look.
            Thread.sleep(forTimeInterval: 0.3)
        }
        return false
    }

    /// Runs macOS's network tool. It says nothing when all is well, and never fails otherwise.
    @discardableResult private static func tool(_ words: String...) -> String {
        let p = Process(), out = Pipe()
        p.executableURL = URL(fileURLWithPath: "/usr/sbin/networksetup")
        p.arguments = words
        p.standardOutput = out
        p.standardError = out
        do { try p.run() } catch { return "can't run" }
        let said = out.fileHandleForReading.readDataToEndOfFile()
        p.waitUntilExit()
        return String(decoding: said, as: UTF8.self).trimmingCharacters(in: .whitespacesAndNewlines)
    }

    /// This Mac's address in the phone's network. Android always uses the same range for its own.
    private static func address() -> String? { FileSharing.addresses().first { $0.hasPrefix("192.168.49.") } }
}

/// The IPv6 address that a Mac gives itself in every network, and whether anybody there answers to it.
private enum Neighbor {
    static func address(on port: String) -> String? {
        var first: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&first) == 0, let first else { return nil }
        defer { freeifaddrs(first) }
        for i in sequence(first: first, next: { $0.pointee.ifa_next }) where String(cString: i.pointee.ifa_name) == port {
            guard let a = i.pointee.ifa_addr, a.pointee.sa_family == UInt8(AF_INET6) else { continue }
            if let s = a.withMemoryRebound(to: sockaddr_in6.self, capacity: 1, { text($0.pointee.sin6_addr) }) { return s }
        }
        return nil
    }

    /// Without the number of the network that macOS hides in it. Nil for other kinds of addresses.
    private static func text(_ address: in6_addr) -> String? {
        var a = address
        withUnsafeMutableBytes(of: &a) { b in if b[0] == 0xfe, b[1] == 0x80 { b[2] = 0; b[3] = 0 } else { b[0] = 0 } }
        var s = [CChar](repeating: 0, count: Int(INET6_ADDRSTRLEN))
        guard inet_ntop(AF_INET6, &a, &s, socklen_t(s.count)) != nil else { return nil }
        let found = String(cString: s)
        return found.hasPrefix("fe80:") ? found : nil
    }

    /// Asks everybody in the network, and waits a moment for anybody else to answer.
    static func answers(to own: String, on port: String) -> Bool {
        let s = socket(AF_INET6, SOCK_DGRAM, IPPROTO_ICMPV6), index = if_nametoindex(port)
        guard s >= 0 else { return false }
        defer { close(s) }
        Wire.set(s, IPPROTO_IPV6, IPV6_MULTICAST_IF, index)
        Wire.set(s, IPPROTO_IPV6, IPV6_MULTICAST_LOOP, UInt32(0))
        Wire.set(s, SOL_SOCKET, SO_RCVTIMEO, timeval(tv_sec: 0, tv_usec: 150_000))
        var all = sockaddr_in6(), length = socklen_t(MemoryLayout<sockaddr_in6>.size)
        all.sin6_len = UInt8(length)
        all.sin6_family = sa_family_t(AF_INET6)
        all.sin6_scope_id = index
        inet_pton(AF_INET6, "ff02::1", &all.sin6_addr)
        let hello: [UInt8] = [128, 0, 0, 0, 0, 1, 0, 1] // “are you there?”
        guard withUnsafePointer(to: &all, { $0.withMemoryRebound(to: sockaddr.self, capacity: 1) { sendto(s, hello, hello.count, 0, $0, length) } }) == hello.count else { return false }
        var answer = [UInt8](repeating: 0, count: 256)
        for _ in 0..<4 {
            var from = sockaddr_in6()
            guard withUnsafeMutablePointer(to: &from, { $0.withMemoryRebound(to: sockaddr.self, capacity: 1) { recvfrom(s, &answer, answer.count, 0, $0, &length) } }) > 0 else { return false }
            if let who = text(from.sin6_addr), who != own { return true }
        }
        return false
    }
}
