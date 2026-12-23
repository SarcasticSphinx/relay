import Foundation

/// Splits messages into Bluetooth-sized packets and joins them again. Packet = flags byte (1=first, 2=last) + data.
struct Frames {
    static let maxMessage = 1 << 20

    static func split(_ message: Data, packetSize: Int) -> [Data] {
        let bytes = [UInt8](message), room = max(1, packetSize - 1)
        var out: [Data] = [], at = 0
        repeat {
            let n = min(room, bytes.count - at)
            let flags: UInt8 = (at == 0 ? 1 : 0) | (at + n >= bytes.count ? 2 : 0)
            out.append(Data([flags] + bytes[at..<(at + n)]))
            at += n
        } while at < bytes.count
        return out
    }

    private var buffer: Data?

    /// Returns a whole message once its last packet arrives.
    mutating func add(_ packet: Data) -> Data? {
        guard let flags = packet.first else { return nil }
        if flags & 1 != 0 { buffer = Data() }
        guard let size = buffer?.count else { return nil }
        if size + packet.count - 1 > Frames.maxMessage { buffer = nil; return nil }
        buffer?.append(packet.dropFirst())
        guard flags & 2 != 0 else { return nil }
        defer { buffer = nil }
        return buffer
    }

    mutating func reset() { buffer = nil }
}
