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

    /// True while this Mac has an address in the paired phone's network.
    var isJoined: Bool { joined && !visiting && DirectNetwork.address() != nil }

    func join(_ name: String, _ password: String, done: @escaping (Bool) -> Void) {
        guard !visiting else { return done(false) }
        if isJoined, name == self.name { return done(true) }
        enter(name, password, done)
    }

    /// The network of a phone that is not the paired one. Returns this Mac's addresses there. Waits, so not on the main thread.
    func visit(_ name: String, _ password: String) -> [String] {
        guard name.hasPrefix("DIRECT-"), name.utf8.count <= 32, (8...63).contains(password.utf8.count) else { return [] }
        let done = DispatchSemaphore(value: 0)
        var ok = false
        DispatchQueue.main.async { [self] in
            guard !joined else { done.signal(); return }
            visiting = true
            enter(name, password) { ok = $0; done.signal() }
        }
        done.wait()
        return ok ? DirectNetwork.address().map { [$0] } ?? [] : []
    }

    /// The phone's files are through.
    func endVisit() { DispatchQueue.main.async { if self.visiting { self.leave() } } }

    private func enter(_ name: String, _ password: String, _ done: @escaping (Bool) -> Void) {
        self.name = name
        queue.async { [self] in
            let start = Date()
            var on = false
            let ok = connect(name, password, &on)
            log.notice("the phone's network: \(ok ? "joined" : "not joined", privacy: .public) after \(Int(Date().timeIntervalSince(start) * 1000)) ms")
            DispatchQueue.main.async { [self] in
                turnedOn = turnedOn || on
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
        queue.async { DirectNetwork.goBack(off, from: old) }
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

    private func connect(_ name: String, _ password: String, _ on: inout Bool) -> Bool {
        guard let wifi = CWWiFiClient.shared().interface() else { return false }
        if !wifi.powerOn() {
            do { try wifi.setPower(true) } catch { return false }
            on = true
        }
        // CoreWLAN lets an app join a network only if it knows where the Mac is. macOS's own tool needs no such permission.
        let end = Date().addingTimeInterval(16), port = wifi.interfaceName ?? "en0"
        while Date() < end {
            let start = Date(), answer = DirectNetwork.tool("-setairportnetwork", port, name, password)
            log.notice("joining the phone's network: \(answer.isEmpty ? "done" : answer.replacingOccurrences(of: name, with: "it"), privacy: .public) after \(Int(Date().timeIntervalSince(start) * 1000)) ms")
            // A network that has just appeared may take more than one look.
            guard answer.isEmpty else { Thread.sleep(forTimeInterval: 0.3); continue }
            let patience = Date().addingTimeInterval(8)
            while Date() < patience {
                if DirectNetwork.address() != nil { return true }
                Thread.sleep(forTimeInterval: 0.05)
            }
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
