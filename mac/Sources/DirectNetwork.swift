import CoreWLAN
import Foundation

/// The phone's own Wi-Fi network, for when it shares no other with this Mac. This Mac joins it for files and then goes back to
/// its usual one. Used on the main thread.
final class DirectNetwork {
    private let queue = DispatchQueue(label: "relay.wifi", qos: .userInitiated)
    private var joined = false
    /// Wi-Fi was off, and is turned off again afterwards.
    private var turnedOn = false

    /// True while this Mac has an address in the phone's network.
    var isJoined: Bool { joined && DirectNetwork.address() != nil }

    func join(_ name: String, _ password: String, done: @escaping (Bool) -> Void) {
        if isJoined { return done(true) }
        queue.async { [self] in
            let start = Date()
            var on = false
            let ok = connect(name, password, &on)
            log.notice("the phone's network: \(ok ? "joined" : "not joined", privacy: .public) after \(Int(Date().timeIntervalSince(start) * 1000)) ms")
            DispatchQueue.main.async { [self] in
                joined = true
                turnedOn = turnedOn || on
                if !ok { leave() }
                done(ok)
            }
        }
    }

    /// Back to the usual network, which macOS chooses by itself.
    func leave() {
        guard joined else { return }
        joined = false
        let off = turnedOn
        turnedOn = false
        queue.async { DirectNetwork.goBack(off) }
    }

    /// The same, for when Relay is about to quit.
    func leaveNow() {
        leave()
        queue.sync {}
    }

    private static func goBack(_ off: Bool) {
        guard let wifi = CWWiFiClient.shared().interface() else { return }
        wifi.disassociate()
        do {
            try wifi.setPower(false)
            if !off { try wifi.setPower(true) }
        } catch { log.error("Wi-Fi: \(error.localizedDescription, privacy: .public)") }
    }

    private func connect(_ name: String, _ password: String, _ on: inout Bool) -> Bool {
        guard let wifi = CWWiFiClient.shared().interface() else { return false }
        if !wifi.powerOn() {
            do { try wifi.setPower(true) } catch { return false }
            on = true
        }
        let end = Date().addingTimeInterval(15)
        while Date() < end {
            // A network that has just appeared may take more than one look.
            guard let network = try? wifi.scanForNetworks(withName: name).first else { Thread.sleep(forTimeInterval: 0.3); continue }
            do { try wifi.associate(to: network, password: password) } catch {
                log.error("joining the phone's network: \((error as NSError).code)")
                Thread.sleep(forTimeInterval: 0.5)
                continue
            }
            let patience = Date().addingTimeInterval(8)
            while Date() < patience {
                if DirectNetwork.address() != nil { return true }
                Thread.sleep(forTimeInterval: 0.1)
            }
        }
        return false
    }

    /// This Mac's address in the phone's network. Android always uses the same range for its own.
    private static func address() -> String? { FileSharing.addresses().first { $0.hasPrefix("192.168.49.") } }
}
