import Foundation

/// Files on their way to one phone, for the window and the menu. Used on the main thread.
final class Delivery: ObservableObject {
    enum State: Equatable {
        case connecting
        /// A new phone: both screens show this code.
        case comparing(String)
        /// Something has to happen on the phone first, for example “Unlock Pixel 8a to start.”
        case waiting(String)
        case moving, sent, cancelled, failed(String)

        var isOver: Bool {
            switch self {
            case .sent, .cancelled, .failed: return true
            default: return false
            }
        }
    }

    let files: [URL], size: UInt64, phone: String
    @Published private(set) var state = State.connecting { didSet { if state != oldValue { onChange() } } }
    @Published private(set) var moved: UInt64 = 0
    /// The files that are already there, in bytes.
    var done: UInt64 = 0
    /// The connection is lost, and the phone is looking for this Mac again.
    @Published private(set) var lost = false
    /// What would make it faster.
    @Published var hint: String?
    var onChange: () -> Void = {}
    /// It has come further.
    var onMove: () -> Void = {}
    /// The user says that the phone shows the same code.
    var confirm: () -> Void = {}
    var cancel: () -> Void = {}

    init(files: [URL], size: UInt64, phone: String) { self.files = files; self.size = size; self.phone = phone }

    /// Once it is over, nothing that was still on its way changes that.
    func become(_ next: State) { if !isOver { state = next } }

    func progress(_ bytes: UInt64, lost: Bool = false) {
        guard !isOver else { return }
        moved = min(bytes, size)
        self.lost = lost
        if bytes > 0 { become(.moving) }
        onMove()
    }

    var part: Double { size == 0 ? state == .sent ? 1 : 0 : Double(moved) / Double(size) }

    var isOver: Bool { state.isOver }

    var what: String { files.count == 1 ? files[0].lastPathComponent : "\(files.count) files" }

    /// For the menu, for example “Sending film.mp4 to Pixel 8a: 40%”.
    var line: String {
        if case .waiting(let why) = state { return why }
        return "Sending \(what) to \(phone)" + (state == .moving ? ": \(Int(part * 100))%\(lost ? ", reconnecting" : "")" : "")
    }
}
