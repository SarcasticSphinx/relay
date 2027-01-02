import Foundation

/// The lists of words Keyless needs, which are in the app; see android/keyless/lists.
enum KeylessLists {
    /// A file packed by gzip without a name inside, so its own head is always 10 bytes and its tail 8.
    static func read(_ file: URL) -> Data? {
        guard let d = try? Data(contentsOf: file), d.count > 18, d[0] == 0x1f, d[1] == 0x8b, d[3] == 0 else { return nil }
        return try? (Data(d[10..<(d.count - 8)]) as NSData).decompressed(using: .zlib) as Data
    }
}
