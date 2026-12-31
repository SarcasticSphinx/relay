import CoreBluetooth
import Foundation

/// Bluetooth between this Mac and phones it is not paired with, for when they share no network (see PROTOCOL.md): being
/// found, finding, and one channel that carries everything until there is something faster.
enum Air {
    static let phones = CBUUID(string: "7B1E0005-5C0A-4B7E-9D43-C11BB21D6E01"), macs = CBUUID(string: "7B1E0006-5C0A-4B7E-9D43-C11BB21D6E01")
    static let about = CBUUID(string: "7B1E0007-5C0A-4B7E-9D43-C11BB21D6E01")
}

/// A Bluetooth channel as a plain stream of bytes. Its streams live on a thread of their own.
final class BluetoothChannel: NSObject, StreamDelegate, ByteChannel {
    private static let most = 32 << 10
    private let channel: CBL2CAPChannel, state = NSCondition(), onEnd: () -> Void
    private var loop: CFRunLoop?, came = Data(), leaving = Data(), over = false

    init(_ channel: CBL2CAPChannel, onEnd: @escaping () -> Void = {}) {
        self.channel = channel
        self.onEnd = onEnd
        super.init()
        Wire.thread { [self] in
            guard let input = channel.inputStream, let output = channel.outputStream else { return end() }
            state.withLock { loop = CFRunLoopGetCurrent() }
            for s in [input, output] as [Stream] {
                s.delegate = self
                s.schedule(in: .current, forMode: .default)
                s.open()
            }
            while state.withLock({ !over || !leaving.isEmpty && output.streamStatus == .open }) { RunLoop.current.run(mode: .default, before: Date().addingTimeInterval(1)) }
            for s in [input, output] as [Stream] {
                s.delegate = nil
                s.close()
                s.remove(from: .current, forMode: .default)
            }
            onEnd()
        }
    }

    func stream(_ s: Stream, handle event: Stream.Event) {
        switch event {
        case .hasBytesAvailable: take()
        case .hasSpaceAvailable: give()
        case .endEncountered, .errorOccurred:
            state.withLock { leaving = Data() }
            end()
        default: break
        }
    }

    /// On the streams' thread. Stops while nobody reads, so that the phone waits, too.
    private func take() {
        guard let input = channel.inputStream else { return }
        var bytes = [UInt8](repeating: 0, count: 4096)
        while state.withLock({ came.count < BluetoothChannel.most }), input.hasBytesAvailable {
            let n = input.read(&bytes, maxLength: bytes.count)
            guard n > 0 else { return end() }
            state.withLock { came.append(contentsOf: bytes[0..<n]); state.broadcast() }
        }
    }

    private func give() {
        guard let output = channel.outputStream else { return }
        while output.hasSpaceAvailable {
            let next = state.withLock { Data(leaving.prefix(4096)) }
            guard !next.isEmpty else { return }
            let n = next.withUnsafeBytes { output.write($0.bindMemory(to: UInt8.self).baseAddress!, maxLength: next.count) }
            guard n > 0 else {
                state.withLock { leaving = Data() }
                return end()
            }
            state.withLock { leaving = Data(leaving.dropFirst(n)); state.broadcast() }
        }
    }

    private func onLoop(_ work: @escaping () -> Void) {
        guard let loop = state.withLock({ loop }) else { return }
        CFRunLoopPerformBlock(loop, CFRunLoopMode.defaultMode.rawValue, work)
        CFRunLoopWakeUp(loop)
    }

    func read() -> Data? {
        let data = state.withLock { () -> Data? in
            while came.isEmpty, !over { state.wait() }
            defer { came = Data() }
            return came.isEmpty ? nil : came
        }
        if data != nil { onLoop { self.take() } }
        return data
    }

    func write(_ data: Data) -> Bool {
        let ok = state.withLock { () -> Bool in
            while leaving.count >= BluetoothChannel.most / 2, !over { state.wait() }
            if !over { leaving.append(data) }
            return !over
        }
        if ok { onLoop { self.give() } }
        return ok
    }

    func close() { end() }

    private func end() {
        state.withLock { over = true; state.broadcast() }
        onLoop {}
    }
}

/// Lets phones nearby find this Mac and call it, for a while after the user opened Relay's menu: anybody close by could see it.
final class AirHost: NSObject, CBPeripheralManagerDelegate {
    var onVisitor: (Mux, UInt32) -> Void = { _, _ in }
    private var manager: CBPeripheralManager?, about: ((UInt16) -> About)?, timeout: Timer?, channel: CBL2CAPPSM?, visitors = 0, wanted = false
    /// While the Mac has something else to send out.
    var paused = false { didSet { if paused != oldValue { advertise() } } }

    /// `about` describes this Mac, given the channel phones call.
    func show(for seconds: TimeInterval, _ about: @escaping (UInt16) -> About) {
        self.about = about
        wanted = true
        timeout?.invalidate()
        timeout = Timer.scheduledTimer(withTimeInterval: seconds, repeats: false) { [weak self] _ in self?.hide() }
        if manager == nil { manager = CBPeripheralManager(delegate: self, queue: .main) }
    }

    /// Those already here stay.
    func hide() {
        wanted = false
        timeout?.invalidate()
        manager?.stopAdvertising()
        tidy()
    }

    private func tidy() {
        guard !wanted, visitors == 0 else { return }
        if let channel { manager?.unpublishL2CAPChannel(channel) }
        manager = nil
        channel = nil
    }

    func peripheralManagerDidUpdateState(_ p: CBPeripheralManager) {
        channel = nil
        if p.state == .poweredOn { p.publishL2CAPChannel(withEncryption: false) } // the talk is encrypted by itself
    }

    func peripheralManager(_ p: CBPeripheralManager, didPublishL2CAPChannel channel: CBL2CAPPSM, error: Error?) {
        guard error == nil, let about else { return log.error("can't be called over Bluetooth: \(error?.localizedDescription ?? "", privacy: .public)") }
        self.channel = channel
        let s = CBMutableService(type: Air.macs, primary: true)
        s.characteristics = [CBMutableCharacteristic(type: Air.about, properties: .read, value: about(channel).bytes, permissions: .readable)]
        p.removeAllServices()
        p.add(s)
    }

    func peripheralManager(_ p: CBPeripheralManager, didAdd service: CBService, error: Error?) {
        advertise()
    }

    private func advertise() {
        guard let manager, manager.state == .poweredOn, wanted, channel != nil else { return }
        if paused { manager.stopAdvertising() } else { manager.startAdvertising([CBAdvertisementDataServiceUUIDsKey: [Air.macs]]) }
    }

    func peripheralManagerDidStartAdvertising(_ p: CBPeripheralManager, error: Error?) {
        log.notice("can be found over Bluetooth: \(error == nil)")
    }

    func peripheralManager(_ p: CBPeripheralManager, didOpen channel: CBL2CAPChannel?, error: Error?) {
        guard let channel else { return }
        visitors += 1
        let stream = BluetoothChannel(channel) { DispatchQueue.main.async { self.visitors -= 1; self.tidy() } }
        guard let mux = Mux(stream) else { return stream.close() }
        onVisitor(mux, UInt32(truncatingIfNeeded: channel.peer?.identifier.hashValue ?? 0))
    }
}

/// Finds phones that can be found right now, and calls them. Used on the main thread unless it says otherwise.
final class AirFinder: NSObject, CBCentralManagerDelegate, CBPeripheralDelegate {
    final class Phone {
        let about: About, device: CBPeripheral
        init(_ about: About, _ device: CBPeripheral) { self.about = about; self.device = device }
    }

    var onChange: () -> Void = {}
    private(set) var phones: [String: Phone] = [:]
    private var central: CBCentralManager?, looking = false
    /// The connections stay open while phones are looked for, so that a call goes through at once.
    private var near: [UUID: CBPeripheral] = [:], tries: [UUID: Int] = [:]
    /// What the paired phone says about itself. It is left alone, because a second connection only disturbs the one it has.
    var own: () -> String? = { nil }
    private var calls: [UUID: Call] = [:]

    private final class Call {
        let channel: UInt16, done = DispatchSemaphore(value: 0)
        var way: Mux?, tries = 0
        init(_ channel: UInt16) { self.channel = channel }
    }

    func start() {
        looking = true
        if central == nil { central = CBCentralManager(delegate: self, queue: .main) } else { scan() }
    }

    func stop() {
        looking = false
        if central?.state == .poweredOn { central?.stopScan() }
        let all = near.values.filter { calls[$0.identifier] == nil }
        near = [:]
        for d in all { central?.cancelPeripheralConnection(d) }
        tries = [:]
        phones = [:]
        // Requests from before the Mac slept end only with their manager.
        if calls.isEmpty { central = nil }
    }

    private func scan() {
        guard looking, let central, central.state == .poweredOn else { return }
        central.scanForPeripherals(withServices: [Air.phones])
    }

    func centralManagerDidUpdateState(_ c: CBCentralManager) {
        if c.state == .poweredOn { return scan() }
        near = [:]
        phones = [:]
        onChange()
    }

    func centralManager(_ c: CBCentralManager, didDiscover d: CBPeripheral, advertisementData: [String: Any], rssi: NSNumber) {
        guard near[d.identifier] == nil else { return }
        // Two bytes for “no company”, then whose phone it is.
        let extra = advertisementData[CBAdvertisementDataManufacturerDataKey] as? Data ?? Data()
        if let own = own(), extra.count == 6, own.hasPrefix(extra.suffix(4).hex) { return }
        ask(d)
    }

    private func ask(_ d: CBPeripheral) {
        near[d.identifier] = d
        d.delegate = self
        central?.connect(d)
    }

    func centralManager(_ c: CBCentralManager, didConnect d: CBPeripheral) {
        if let call = calls[d.identifier] { d.openL2CAPChannel(call.channel) } else { d.discoverServices([Air.phones]) }
    }

    func centralManager(_ c: CBCentralManager, didFailToConnect d: CBPeripheral, error: Error?) { gone(d) }
    func centralManager(_ c: CBCentralManager, didDisconnectPeripheral d: CBPeripheral, error: Error?) { gone(d) }

    private func gone(_ d: CBPeripheral) {
        if let call = calls[d.identifier], call.way == nil {
            call.tries += 1
            if call.tries < 3 { central?.connect(d) } else { call.done.signal() }
            return
        }
        guard near.removeValue(forKey: d.identifier) != nil, looking else { return }
        let known = phones.count
        phones = phones.filter { $0.value.device.identifier != d.identifier }
        if phones.count != known { onChange() }
        tries[d.identifier, default: 0] += 1
        if tries[d.identifier]! < 5 { ask(d) } // connects whenever the phone is there again
    }

    func peripheral(_ d: CBPeripheral, didDiscoverServices error: Error?) {
        guard let s = d.services?.first(where: { $0.uuid == Air.phones }) else { central?.cancelPeripheralConnection(d); return }
        d.discoverCharacteristics([Air.about], for: s)
    }

    func peripheral(_ d: CBPeripheral, didDiscoverCharacteristicsFor s: CBService, error: Error?) {
        guard let c = s.characteristics?.first(where: { $0.uuid == Air.about }) else { central?.cancelPeripheralConnection(d); return }
        d.readValue(for: c)
    }

    func peripheral(_ d: CBPeripheral, didUpdateValueFor c: CBCharacteristic, error: Error?) {
        guard near[d.identifier] != nil else { return }
        guard let value = c.value, let about = About(value) else { central?.cancelPeripheralConnection(d); return }
        // A phone that was opened again has another channel.
        phones = phones.filter { $0.value.device.identifier != d.identifier }
        phones[about.id] = Phone(about, d)
        onChange()
    }

    /// Calls a phone that was found. Waits, so not on the main thread. Nil when it does not answer.
    func call(_ phone: Phone) -> Mux? {
        let call = Call(phone.about.channel), id = phone.device.identifier
        DispatchQueue.main.async { [self] in
            guard let central, central.state == .poweredOn, calls[id] == nil else { call.done.signal(); return }
            calls[id] = call
            phone.device.delegate = self
            if phone.device.state == .connected { phone.device.openL2CAPChannel(call.channel) } else { central.connect(phone.device) }
        }
        _ = call.done.wait(timeout: .now() + 12)
        return DispatchQueue.main.sync { [self] in
            if call.way == nil, calls[id] === call { hangUp(phone.device) }
            return call.way
        }
    }

    private func hangUp(_ d: CBPeripheral) {
        calls[d.identifier] = nil
        // While phones are looked for, it is asked again, because it may have another channel by now.
        central?.cancelPeripheralConnection(d)
    }

    func peripheral(_ d: CBPeripheral, didOpen channel: CBL2CAPChannel?, error: Error?) {
        guard let call = calls[d.identifier], call.way == nil else { return }
        if let channel {
            call.way = Mux(BluetoothChannel(channel) { DispatchQueue.main.async { if self.calls[d.identifier] === call { self.hangUp(d) } } })
            log.notice("a phone answers over Bluetooth")
        } else { log.error("calling a phone over Bluetooth: \(error?.localizedDescription ?? "", privacy: .public)") }
        call.done.signal()
    }
}
