import Foundation

/// What a device tells others nearby about itself: `version 1 | channel 2 | id 8 | paired 8 | name`.
struct About {
    let channel: UInt16, id: String, paired: String?, name: String

    var bytes: Data { Data([1]) + Link.bytes(channel) + About.raw(id) + About.raw(paired ?? "") + Data(name.utf8.prefix(180)) }

    private static func raw(_ hex: String) -> Data {
        let digits = Array(hex), all = stride(from: 0, to: digits.count - 1, by: 2).compactMap { UInt8(String(digits[$0...$0 + 1]), radix: 16) }
        return all.count == 8 ? Data(all) : Data(count: 8)
    }

    init(channel: UInt16, id: String, paired: String?, name: String) { self.channel = channel; self.id = id; self.paired = paired; self.name = name }

    init?(_ d: Data) {
        let b = Data(d)
        guard b.count >= 20, b[0] == 1 else { return nil }
        channel = UInt16(Link.uint64(b[1..<3]))
        id = b[3..<11].map { String(format: "%02x", $0) }.joined()
        paired = b[11..<19].allSatisfy { $0 == 0 } ? nil : b[11..<19].map { String(format: "%02x", $0) }.joined()
        name = About.clean(String(decoding: b[19...], as: UTF8.self))
    }

    /// Anyone nearby can choose a name.
    static func clean(_ name: String) -> String {
        let bad = CharacterSet.controlCharacters.union(CharacterSet(charactersIn: "\u{202A}\u{202B}\u{202C}\u{202D}\u{202E}\u{2066}\u{2067}\u{2068}\u{2069}"))
        let good = String(name.unicodeScalars.map { bad.contains($0) ? " " : Character($0) }).trimmingCharacters(in: .whitespaces)
        return good.isEmpty ? "Phone" : String(good.prefix(60))
    }
}
