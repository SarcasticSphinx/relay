import Foundation

/// The pop-up for files on their way, like the one of the Android app and of Relay for Windows. Putting it away doesn't stop
/// the files; it comes back once they are there. Used on the main thread.
struct Card: Equatable {
    enum Phase { case moving, arrived, problem, gone }
    let id: Int
    var phase: Phase, name: String, size: UInt64
    var moved: UInt64 = 0, lost = false, aside = false, files: [URL] = []
    /// The phone that gets the files; nil for files that arrive.
    var to: String?
}

final class Cards {
    private(set) var card: Card?
    /// Stands for the files of the card.
    private var key: AnyObject?
    private var count = 0
    /// Those that have had a card and may still be on their way.
    private var carded: Set<ObjectIdentifier> = []
    /// There is another card, or something else happened to it.
    var onChange: () -> Void = {}

    private func new(_ key: AnyObject, _ phase: Card.Phase, _ name: String, _ size: UInt64, to: String? = nil) {
        count += 1
        self.key = key
        card = Card(id: count, phase: phase, name: name, size: size, to: to)
    }

    private func has(_ key: AnyObject) -> Bool { self.key === key && card?.phase == .moving }

    func start(_ key: AnyObject, _ name: String, _ size: UInt64, to: String? = nil) {
        new(key, .moving, name, size, to: to)
        onChange()
    }

    func move(_ key: AnyObject, _ name: String, _ moved: UInt64, lost: Bool) {
        guard has(key) else { return }
        card?.name = name
        card?.moved = moved
        card?.lost = lost
        onChange()
    }

    func arrived(_ key: AnyObject, _ size: UInt64, _ files: [URL]) {
        guard let first = files.first else { return }
        if !has(key) || card?.aside == true { new(key, .arrived, "", size) }
        card?.files = files
        there(files.count == 1 ? first.lastPathComponent : "\(files.count) files")
    }

    private func there(_ name: String) {
        guard let size = card?.size else { return }
        card?.phase = .arrived
        card?.name = name
        card?.moved = size
        card?.lost = false
        onChange()
    }

    /// Says what went wrong, but not about files that were cancelled. False if there was no card to say it.
    @discardableResult func fail(_ key: AnyObject, _ problem: String) -> Bool {
        guard has(key) else { return false }
        new(key, .problem, problem, 0)
        onChange()
        return true
    }

    func drop(_ key: AnyObject) {
        guard has(key) else { return }
        card?.phase = .gone
        onChange()
    }

    /// The user puts it away.
    func putAway() { if card?.phase == .moving { card?.aside = true } }

    /// The card is no longer on the screen.
    func left() {
        if card?.phase == .moving { card?.aside = true } else { card = nil; key = nil }
    }

    /// Files that go to a phone. False if it failed and no card says so.
    func follow(_ d: Delivery) -> Bool {
        let me = ObjectIdentifier(d)
        if d.isOver { carded.remove(me) }
        switch d.state {
        case .moving:
            if carded.insert(me).inserted { start(d, d.what, d.size, to: d.phone) }
            move(d, d.what, d.moved, lost: d.lost)
        case .sent:
            if !has(d), let card, card.phase == .moving, !card.aside { return true } // other files are on their way there
            if !has(d) || card?.aside == true { new(d, .arrived, d.what, d.size, to: d.phone) }
            there(d.what)
        case .cancelled: drop(d)
        case .failed(let why): return fail(d, why)
        default: break
        }
        return true
    }
}
