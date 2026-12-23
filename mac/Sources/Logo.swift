import AppKit

enum Logo {
    /// A Mac's screen with a phone in front of it, as a menu bar icon that follows light and dark.
    static let menuBar: NSImage = {
        let image = NSImage(size: NSSize(width: 20, height: 16), flipped: true) { _ in
            NSColor.black.set()
            let mac = NSBezierPath()
            mac.lineWidth = 1.6
            mac.move(to: NSPoint(x: 11, y: 12.2))
            mac.appendArc(from: NSPoint(x: 1.8, y: 12.2), to: NSPoint(x: 1.8, y: 2.8), radius: 1.6)
            mac.appendArc(from: NSPoint(x: 1.8, y: 2.8), to: NSPoint(x: 15.4, y: 2.8), radius: 1.6)
            mac.appendArc(from: NSPoint(x: 15.4, y: 2.8), to: NSPoint(x: 15.4, y: 4.5), radius: 1.2)
            mac.line(to: NSPoint(x: 15.4, y: 4.5))
            mac.stroke()
            NSBezierPath(roundedRect: NSRect(x: 12.2, y: 5.7, width: 6, height: 9.3), xRadius: 1.5, yRadius: 1.5).fill()
            return true
        }
        image.isTemplate = true
        return image
    }()
}

extension String {
    var capitalizedFirst: String { prefix(1).uppercased() + dropFirst() }
}
