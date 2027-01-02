import AppKit

/// A key that is only ever held with others, on its own: held down it listens until it is let go, and a short press starts and the next one stops.
/// Any other key meanwhile means that it was for a shortcut.
struct HoldKey {
    enum Act { case start, stop, forget }
    /// Shorter than this is a press.
    static let short: TimeInterval = 0.35
    private(set) var listening = false
    private var since: TimeInterval?, began = false

    /// The key itself went down or up.
    mutating func key(down: Bool, others: Bool, at: TimeInterval) -> Act? {
        if down {
            guard since == nil, !others else { return nil }
            since = at
            began = !listening
            if !listening { listening = true; return .start }
            return nil
        }
        guard let from = since else { return nil }
        since = nil
        guard listening else { return nil }
        if began, at - from < HoldKey.short { return nil } // goes on until the next press
        listening = false
        return .stop
    }

    /// Any other key. Escape always ends it without typing.
    mutating func other(escape: Bool) -> Act? {
        guard listening, since != nil || escape else { return nil }
        listening = false
        since = nil
        return .forget
    }

    mutating func reset() { self = HoldKey() }
}

/// Watches the whole Mac for that key. That needs no permission: macOS tells every app about keys like Option, and how often others were pressed, but
/// not which ones.
final class HoldKeyWatch {
    enum Key: String, CaseIterable {
        case rightOption, rightCommand, globe
        var code: UInt16 { switch self { case .rightOption: 61; case .rightCommand: 54; case .globe: 63 } }
        /// The bit macOS sets for just this key, not for its twin on the left.
        var bit: UInt { switch self { case .rightOption: 0x40; case .rightCommand: 0x10; case .globe: NSEvent.ModifierFlags.function.rawValue } }
        var kind: NSEvent.ModifierFlags { switch self { case .rightOption: .option; case .rightCommand: .command; case .globe: .function } }
    }
    var key: Key
    var act: (HoldKey.Act) -> Void = { _ in }
    private var state = HoldKey(), watchers: [Any] = [], timer: Timer?, pressed: UInt32 = 0

    init(_ key: Key) { self.key = key }

    func start() {
        guard watchers.isEmpty else { return }
        if let w = NSEvent.addGlobalMonitorForEvents(matching: .flagsChanged, handler: { [weak self] in self?.see($0) }) { watchers.append(w) }
        if let w = NSEvent.addLocalMonitorForEvents(matching: .flagsChanged, handler: { [weak self] in self?.see($0); return $0 }) { watchers.append(w) }
    }
    func stop() { watchers.forEach(NSEvent.removeMonitor); watchers = []; ended() }
    /// Listening ended by itself.
    func ended() { state.reset(); timer?.invalidate(); timer = nil }

    /// How often the user has pressed any key or clicked. What Relay types doesn't count.
    static var presses: UInt32 { [CGEventType.keyDown, .leftMouseDown].reduce(0) { $0 &+ CGEventSource.counterForEventType(.hidSystemState, eventType: $1) } }

    private func see(_ e: NSEvent) {
        guard e.keyCode == key.code else { return }
        let others = !e.modifierFlags.intersection([.command, .option, .control, .shift]).subtracting(key.kind).isEmpty
        tell(state.key(down: e.modifierFlags.rawValue & key.bit != 0, others: others, at: e.timestamp))
    }

    /// While it listens, it looks whether another key goes down.
    private func look() {
        let now = HoldKeyWatch.presses, escape = CGEventSource.keyState(.hidSystemState, key: 53)
        defer { pressed = now }
        if escape || now != pressed { tell(state.other(escape: escape)) }
    }

    private func tell(_ a: HoldKey.Act?) {
        guard let a else { return }
        if a == .start {
            pressed = HoldKeyWatch.presses
            timer?.invalidate()
            timer = .scheduledTimer(withTimeInterval: 0.03, repeats: true) { [weak self] _ in self?.look() }
        } else { timer?.invalidate(); timer = nil }
        act(a)
    }
}
