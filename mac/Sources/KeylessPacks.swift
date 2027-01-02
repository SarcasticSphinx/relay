import Compression
import CryptoKit
import Foundation

/// The files the model needs, the same as on the phone (Packs.java). They are fetched once, when Keyless is turned on, and used only if they are exactly
/// the ones this version of Relay was made for. Also what Keyless has learned, which stays on this Mac. Main thread only.
final class KeylessPacks {
    struct Pack { let name: String, size: Int, sha: String }
    #if arch(arm64)
    /// The large model for English, laid out the way this kind of processor calculates with it.
    static let english = "english-dot.ken", sha = "43593e8fb49d8095deef1ef23d06de2b6492c60671a9f5e6697c195fcea3582a"
    #else
    static let english = "english-pair.ken", sha = "f7d9dd820e69de0500598c05ec0ef431dd7dd097f1e0465eb0331d83108192b6"
    #endif
    static let all = [
        Pack(name: "vad.onnx", size: 2_204_103, sha: "f6f4407b41e05e277e7f5cfd9b9ae957b1dfe763c6076a934734c0b448e09b31"),
        Pack(name: "bn.tzf", size: 40_115_488, sha: "4ffebaba81f6b29ea4a17e36c7027469b582ef53bd813c640176db3418bb8d04"),
        Pack(name: english, size: 395_144_611, sha: sha),
    ]
    static let site = URL(string: "https://github.com/SarcasticSphinx/relay/releases/download/keyless-1/")!

    let folder: URL, from: URL
    private(set) var percent = 0, failed = false
    private var task: Task<Void, Never>?
    var changed: () -> Void = {}

    init(_ folder: URL, from: URL = site) { self.folder = folder; self.from = from }

    func file(_ name: String) -> URL { folder.appendingPathComponent(name) }
    private func has(_ p: Pack) -> Bool { (try? FileManager.default.attributesOfItem(atPath: file(p.name).path)[.size] as? Int) == p.size }
    /// A file gets its name only after it was checked.
    var ready: Bool { KeylessPacks.all.allSatisfy(has) }
    var fetching: Bool { task != nil }

    func fetch() {
        guard task == nil, !ready else { return }
        (failed, percent) = (false, 0)
        task = Task { @MainActor in
            do {
                try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true, attributes: [.posixPermissions: 0o700])
                let total = KeylessPacks.all.reduce(0) { $0 + $1.size }
                var before = 0
                for p in KeylessPacks.all {
                    if !has(p) { try await fetch(p) { part in self.tell(Int(100 * (Double(before) + part * Double(p.size)) / Double(total))) } }
                    before += p.size
                }
                try? FileManager.default.removeItem(at: file("en.tzf")) // what an earlier version used
            } catch {
                log.error("Keyless: no language pack: \(error.localizedDescription, privacy: .public)")
                failed = true
            }
            task = nil
            changed()
        }
        changed()
    }

    /// What it learned stays.
    func remove() { for p in KeylessPacks.all { try? FileManager.default.removeItem(at: file(p.name)) } }

    private func tell(_ now: Int) {
        guard now > percent else { return }
        percent = now
        changed()
    }

    @MainActor private func fetch(_ p: Pack, _ part: @escaping (Double) -> Void) async throws {
        let request = URLRequest(url: from.appendingPathComponent(p.name + ".gz"), timeoutInterval: 20)
        let (here, answer) = try await URLSession.shared.download(for: request, delegate: Watch { done in DispatchQueue.main.async { part(done) } })
        defer { try? FileManager.default.removeItem(at: here) }
        if let h = answer as? HTTPURLResponse, h.statusCode != 200 { throw URLError(.badServerResponse) }
        let to = file(p.name)
        try await Task.detached {
            // A piece at a time, as the largest is more than an app should have in memory.
            let part = to.appendingPathExtension("part"), from = try FileHandle(forReadingFrom: here)
            defer { try? FileManager.default.removeItem(at: part) }
            guard let head = try from.read(upToCount: 10), head.count == 10, head.starts(with: [0x1f, 0x8b, 8, 0]), FileManager.default.createFile(atPath: part.path, contents: nil)
            else { throw CocoaError(.fileReadCorruptFile) }
            let out = try FileHandle(forWritingTo: part)
            var sha = SHA256(), count = 0, left = (try FileManager.default.attributesOfItem(atPath: here.path)[.size] as? Int ?? 0) - 18
            let unzip = try OutputFilter(.decompress, using: .zlib) { d in
                guard let d else { return }
                count += d.count
                if count > p.size { throw CocoaError(.fileReadCorruptFile) }
                sha.update(data: d)
                try out.write(contentsOf: d)
            }
            while left > 0, let d = try from.read(upToCount: min(left, 1 << 18)), !d.isEmpty { left -= d.count; try unzip.write(d) }
            try unzip.finalize()
            try out.close()
            guard count == p.size, sha.finalize().map({ String(format: "%02x", $0) }).joined() == p.sha else { throw CocoaError(.fileReadCorruptFile) }
            _ = try FileManager.default.replaceItemAt(to, withItemAt: part)
        }.value
    }

    private final class Watch: NSObject, URLSessionTaskDelegate {
        let part: (Double) -> Void
        private var seen: NSKeyValueObservation?
        init(_ part: @escaping (Double) -> Void) { self.part = part }
        func urlSession(_ s: URLSession, didCreateTask t: URLSessionTask) { seen = t.progress.observe(\.fractionCompleted) { [part] p, _ in part(p.fractionCompleted) } }
    }

    // MARK: What it has learned

    private struct Kept: Codable { var words: [String: Learned.Right] = [:], names: [String: Int] = [:], details: [String: String] = [:] }
    private var kept: Kept {
        get { (try? JSONDecoder().decode(Kept.self, from: Data(contentsOf: file("learned.json")))) ?? Kept() }
        set {
            guard let d = try? JSONEncoder().encode(newValue) else { return }
            try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true, attributes: [.posixPermissions: 0o700])
            try? d.write(to: file("learned.json"), options: .atomic)
            try? FileManager.default.setAttributes([.posixPermissions: 0o600], ofItemAtPath: file("learned.json").path)
        }
    }

    func learned(_ everyday: Set<String>) -> Learned {
        let k = kept, l = Learned(everyday)
        l.words = k.words
        for (n, t) in k.names.sorted(by: { $0.key < $1.key }) { l.names.set(n, t) }
        return l
    }
    func keep(_ l: Learned) { var k = kept; (k.words, k.names) = (l.words, l.names.all); kept = k }
    var details: [String: String] { get { kept.details } set { var k = kept; k.details = newValue; kept = k } }
}
