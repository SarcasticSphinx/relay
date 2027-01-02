import AppKit

/// What Keyless learned, or why it can't listen, in a drop out of the camera's edge. Main thread only.
final class KeylessNote: NSObject {
    private var panel: DropPanel?, timer: Timer?
    private let text = CALayer()
    /// What to show once the last one has gone back.
    private var next: (String, String)?

    func show(_ what: String, _ words: String) {
        NSAccessibility.post(element: NSApp as Any, notification: .announcementRequested, userInfo: [.announcement: words.isEmpty ? what : what + ": " + words, .priority: NSAccessibilityPriorityLevel.medium.rawValue])
        if let panel, panel.leaving { next = (what, words); return }
        timer?.invalidate()
        if panel == nil {
            guard let screen = NSScreen.main else { return }
            panel = new()
            panel?.come(on: screen)
        }
        panel?.drop.goes(to: write(what, words))
        panel?.run()
        timer = .scheduledTimer(withTimeInterval: words.isEmpty ? 4.5 : 6.5, repeats: false) { [weak self] _ in self?.panel?.leave() }
    }

    func new() -> DropPanel {
        let p = DropPanel(Drop(), first: false)
        p.add(text)
        p.moves = { [text, unowned p] _ in
            text.opacity = Float(p.drop.words)
            text.position = CGPoint(x: p.frame.width / 2, y: p.top - p.drop.deep)
            return false
        }
        p.gone = { [weak self] in
            self?.panel = nil
            if let (what, words) = self?.next {
                self?.next = nil
                self?.show(what, words)
            }
        }
        return p
    }

    /// Returns half of the width it needs.
    func write(_ what: String, _ words: String) -> CGFloat {
        let all = NSMutableAttributedString(string: what, attributes: [.font: NSFont.systemFont(ofSize: 13, weight: .medium), .foregroundColor: words.isEmpty ? NSColor.white : NSColor(white: 1, alpha: 0.64)])
        if !words.isEmpty { all.append(NSAttributedString(string: "   " + words, attributes: [.font: NSFont.systemFont(ofSize: 13, weight: .semibold), .foregroundColor: NSColor.white])) }
        let line = NSMutableParagraphStyle(), size = all.size(), width = min(2 * ceil(size.width / 2), 500), high = 2 * ceil(size.height / 2)
        line.lineBreakMode = .byTruncatingTail
        all.addAttribute(.paragraphStyle, value: line, range: NSRange(location: 0, length: all.length))
        text.contents = NSImage(size: NSSize(width: width, height: high), flipped: false) { all.draw(with: $0, options: [.usesLineFragmentOrigin, .truncatesLastVisibleLine]); return true }.layerContents(forContentsScale: text.contentsScale)
        text.bounds = CGRect(x: 0, y: 0, width: width, height: high)
        return width / 2 + 20
    }
}
