import CoreBluetooth

/// Lets the phone find this Mac for a moment, so Android can link the two as companion devices. Accepts no connections' data.
final class Beacon: NSObject, CBPeripheralManagerDelegate {
    static let service = CBUUID(string: "7B1E0004-5C0A-4B7E-9D43-C11BB21D6E01")
    private var manager: CBPeripheralManager?
    private var timeout: Timer?
    /// Two of these addresses don't fit in what a Mac sends out at once, and Android can't see the one left out.
    var alone: (Bool) -> Void = { _ in }

    func set(_ on: Bool) {
        timeout?.invalidate()
        manager?.stopAdvertising()
        manager = nil
        alone(on)
        guard on else { return }
        manager = CBPeripheralManager(delegate: self, queue: .main)
        timeout = Timer.scheduledTimer(withTimeInterval: 120, repeats: false) { [weak self] _ in self?.set(false) }
    }

    func peripheralManagerDidUpdateState(_ p: CBPeripheralManager) {
        guard p.state == .poweredOn else { return }
        p.startAdvertising([CBAdvertisementDataServiceUUIDsKey: [Beacon.service], CBAdvertisementDataLocalNameKey: "Mac"])
    }

    func peripheralManagerDidStartAdvertising(_ p: CBPeripheralManager, error: Error?) {
        log.notice("findable by phone: \(error == nil)")
    }
}
