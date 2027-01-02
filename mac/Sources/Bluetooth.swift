import CoreBluetooth
import Foundation

/// Finds the phone over Bluetooth LE, stays connected, and reconnects on its own.
final class Bluetooth: NSObject, CBCentralManagerDelegate, CBPeripheralDelegate {
    static let service = CBUUID(string: "7B1E0001-5C0A-4B7E-9D43-C11BB21D6E01")
    static let rx = CBUUID(string: "7B1E0002-5C0A-4B7E-9D43-C11BB21D6E01")
    static let tx = CBUUID(string: "7B1E0003-5C0A-4B7E-9D43-C11BB21D6E01")

    var onReady: () -> Void = {}
    var onMessage: (Data) -> Void = { _ in }
    var onDisconnected: () -> Void = {}
    var onPowerChanged: () -> Void = {}
    /// Everything handed over so far is sent.
    var onRoom: () -> Void = {}

    private var central: CBCentralManager!
    private var phone: CBPeripheral?
    private var rxCharacteristic: CBCharacteristic?
    private(set) var ready = false
    private var frames = Frames()
    private var outgoing: [Data] = []
    private var writing = false
    private var watchdog: Timer?
    /// When something last came from the phone.
    private var heard = Date.distantPast
    private var rescan: Timer?
    /// macOS may still hold a request to connect that was never withdrawn.
    private var stale = false
    /// Phones nearby that also have Relay but belong to another computer, and since when that is known.
    private var strangers: [UUID: Date] = [:]

    func start() {
        central = CBCentralManager(delegate: self, queue: .main)
        rescan = Timer.scheduledTimer(withTimeInterval: 60, repeats: true) { [weak self] _ in self?.scan() }
        rescan?.tolerance = 10
    }

    var problem: String? {
        switch central?.state {
        case .unauthorized: return "Bluetooth permission is off"
        case .poweredOff: return "Bluetooth is off"
        case .unsupported: return "Bluetooth is not available"
        default: return nil
        }
    }

    func scan() {
        guard central.state == .poweredOn, phone == nil else { return }
        if stale { return renew() }
        central.stopScan()
        central.scanForPeripherals(withServices: [Bluetooth.service])
    }

    /// Whenever the Mac sleeps, Bluetooth is off for apps. macOS then takes no cancellation but keeps the request to connect, and
    /// the phone has a new address by the next time. After about 25 of them macOS refuses every new one. Only a new manager clears them.
    private func renew() {
        stale = false
        central.delegate = nil
        central = CBCentralManager(delegate: self, queue: .main) // scans as soon as it is ready
    }

    func send(_ message: Data) {
        guard ready, let phone else { return }
        let size = min(phone.maximumWriteValueLength(for: .withoutResponse), 500)
        outgoing += Frames.split(message, packetSize: size)
        pump()
    }

    private func pump() {
        while !writing, ready, let phone, let rxCharacteristic, let packet = outgoing.first {
            // The phone answers only the last packet of a message, which is much faster for pictures.
            let last = (packet.first ?? 2) & 2 != 0
            if last || !rxCharacteristic.properties.contains(.writeWithoutResponse) {
                writing = true
                watch(seconds: 15)
                phone.writeValue(packet, for: rxCharacteristic, type: .withResponse)
            } else {
                guard phone.canSendWriteWithoutResponse else { return watch(seconds: 15) }
                phone.writeValue(packet, for: rxCharacteristic, type: .withoutResponse)
            }
            outgoing.removeFirst()
        }
    }

    /// Drops a connection that has stopped responding; losing it starts a new scan. While a lot comes from the phone, its answer can be late.
    private func watch(seconds: TimeInterval) {
        watchdog?.invalidate()
        watchdog = Timer.scheduledTimer(withTimeInterval: seconds, repeats: false) { [weak self] _ in
            guard let self else { return }
            if self.ready, Date().timeIntervalSince(self.heard) < 5 { return self.watch(seconds: 5) }
            log.notice("the phone doesn't respond over Bluetooth")
            self.drop()
        }
    }

    /// Hangs up, and looks for another phone than this one for a while.
    func leave() {
        guard let phone else { return }
        log.notice("this phone isn't paired with this Mac; looking for another one")
        strangers = strangers.filter { Date().timeIntervalSince($0.value) < 300 }
        strangers[phone.identifier] = Date()
        drop()
    }

    /// Any phone will do again, because one is about to be paired.
    func welcomeAll() {
        guard !strangers.isEmpty else { return }
        strangers = [:]
        scan()
    }

    func drop() {
        guard let phone else { return }
        central.cancelPeripheralConnection(phone)
        lost()
    }

    private func lost() {
        watchdog?.invalidate()
        phone?.delegate = nil
        phone = nil
        rxCharacteristic = nil
        ready = false
        writing = false
        outgoing = []
        frames.reset()
        onDisconnected()
        DispatchQueue.main.asyncAfter(deadline: .now() + 1) { [weak self] in self?.scan() }
    }

    func centralManagerDidUpdateState(_ central: CBCentralManager) {
        if central.state == .poweredOn { scan() } else if phone != nil {
            stale = true
            lost()
        }
        onPowerChanged()
    }

    func centralManager(_ central: CBCentralManager, didDiscover peripheral: CBPeripheral,
                        advertisementData: [String: Any], rssi: NSNumber) {
        guard phone == nil else { return }
        if let since = strangers[peripheral.identifier], Date().timeIntervalSince(since) < 300 { return }
        phone = peripheral
        peripheral.delegate = self
        central.stopScan()
        watch(seconds: 15)
        central.connect(peripheral)
    }

    func centralManager(_ central: CBCentralManager, didConnect peripheral: CBPeripheral) {
        peripheral.discoverServices([Bluetooth.service])
    }

    func centralManager(_ central: CBCentralManager, didFailToConnect peripheral: CBPeripheral, error: Error?) {
        guard peripheral == phone else { return }
        log.error("can't connect over Bluetooth: \(error?.localizedDescription ?? "", privacy: .public)")
        stale = true
        lost()
    }

    func centralManager(_ central: CBCentralManager, didDisconnectPeripheral peripheral: CBPeripheral, error: Error?) {
        if peripheral == phone { lost() }
    }

    func peripheral(_ peripheral: CBPeripheral, didDiscoverServices error: Error?) {
        guard let s = peripheral.services?.first(where: { $0.uuid == Bluetooth.service }) else { return drop() }
        peripheral.discoverCharacteristics([Bluetooth.rx, Bluetooth.tx], for: s)
    }

    func peripheral(_ peripheral: CBPeripheral, didDiscoverCharacteristicsFor service: CBService, error: Error?) {
        guard let r = service.characteristics?.first(where: { $0.uuid == Bluetooth.rx }),
              let t = service.characteristics?.first(where: { $0.uuid == Bluetooth.tx }) else { return drop() }
        rxCharacteristic = r
        peripheral.setNotifyValue(true, for: t)
    }

    func peripheral(_ peripheral: CBPeripheral, didUpdateNotificationStateFor c: CBCharacteristic, error: Error?) {
        guard error == nil, c.isNotifying else { return drop() }
        watchdog?.invalidate()
        ready = true
        onReady()
    }

    func peripheral(_ peripheral: CBPeripheral, didUpdateValueFor c: CBCharacteristic, error: Error?) {
        heard = Date()
        guard error == nil, let value = c.value, let message = frames.add(value) else { return }
        onMessage(message)
    }

    func peripheral(_ peripheral: CBPeripheral, didWriteValueFor c: CBCharacteristic, error: Error?) {
        guard error == nil else { return drop() }
        watchdog?.invalidate()
        writing = false
        if outgoing.isEmpty { onRoom() }
        pump()
    }

    func peripheralIsReady(toSendWriteWithoutResponse peripheral: CBPeripheral) { pump() }

    /// Opening Relay on the phone adds a service for other people's devices, which leaves this connection as it is.
    /// If this one is the last in the phone's list, macOS still counts it as changed, because its end is open. Since 2.8.1 it never is.
    func peripheral(_ peripheral: CBPeripheral, didModifyServices invalidated: [CBService]) {
        if invalidated.contains(where: { $0.uuid == Bluetooth.service }) { drop() }
    }
}
