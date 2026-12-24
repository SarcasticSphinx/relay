import AppKit

/// Watches the Mac clipboard. macOS has no copy event, so this checks a counter and reads only when it changes.
final class Clipboard {
    var onCopy: (String) -> Void = { _ in }
    /// A copied picture, already made smaller.
    var onPicture: (Data) -> Void = { _ in }
    var enabled = false { didSet { if enabled != oldValue { seen = board.changeCount } } }

    /// Whether screenshots and copied pictures go to the phone as well. Off until the user turns it on: most are only for this Mac.
    var pictures: Bool {
        get { UserDefaults.standard.bool(forKey: "copiedPictures") }
        set { UserDefaults.standard.set(newValue, forKey: "copiedPictures") }
    }

    private let board = NSPasteboard.general
    private var seen = NSPasteboard.general.changeCount
    private var timer: Timer?

    /// Markers password managers and similar apps put on copies that should not be shared or stored.
    private static let hidden = ["org.nspasteboard.ConcealedType", "org.nspasteboard.TransientType"]
        .map { NSPasteboard.PasteboardType($0) }

    func start() {
        let t = Timer(timeInterval: 0.4, repeats: true) { [weak self] _ in self?.check() }
        t.tolerance = 0.1
        RunLoop.main.add(t, forMode: .common)
        timer = t
    }

    private func check() {
        guard enabled, board.changeCount != seen else { return }
        seen = board.changeCount
        let types = board.types ?? []
        guard !types.contains(where: Clipboard.hidden.contains) else { return }
        if types.contains(.string) {
            if let text = board.string(forType: .string) { onCopy(text) }
        } else if pictures, !types.contains(.fileURL), let type = types.first(where: { $0 == .png || $0 == .tiff }),
                  let picture = board.data(forType: type) {
            let count = seen
            DispatchQueue.global(qos: .userInitiated).async {
                guard let small = Pictures.shrink(picture) else { return }
                DispatchQueue.main.async { if self.seen == count { self.onPicture(small) } }
            }
        }
    }

    /// Puts a picture from the phone on the clipboard, unless something newer was copied meanwhile.
    func write(picture: Data) {
        let count = board.changeCount
        DispatchQueue.global(qos: .userInitiated).async {
            guard let (png, tiff) = Pictures.expand(picture) else { return }
            DispatchQueue.main.async {
                guard self.board.changeCount == count else { return }
                self.board.clearContents()
                self.board.setData(png, forType: .png)
                self.board.setData(tiff, forType: .tiff)
                self.seen = self.board.changeCount
            }
        }
    }

    /// `secret` asks clipboard history apps not to keep the text.
    func write(_ text: String, secret: Bool = false) {
        board.clearContents()
        board.setString(text, forType: .string)
        if secret { board.setString("", forType: Clipboard.hidden[0]) }
        seen = board.changeCount
    }

    /// False when macOS asks about, or blocks, reading the clipboard.
    var alwaysAllowed: Bool {
        if #available(macOS 15.4, *) { return board.accessBehavior == .alwaysAllow }
        return true
    }
}
