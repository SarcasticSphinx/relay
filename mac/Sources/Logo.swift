import AppKit

enum Logo {
    /// Something moving on to its next place, with its trail behind it, as a menu bar icon that follows light and dark.
    static let menuBar: NSImage = {
        let image = NSImage(size: NSSize(width: 20, height: 16), flipped: true) { bounds in
            func disc(_ x: CGFloat, _ y: CGFloat, _ r: CGFloat) -> NSBezierPath {
                NSBezierPath(ovalIn: NSRect(x: x - r, y: y - r, width: 2 * r, height: 2 * r))
            }
            // Each disc is cut away around the one in front of it.
            func fill(_ disc: NSBezierPath, behind front: NSBezierPath) {
                NSGraphicsContext.saveGraphicsState()
                let around = NSBezierPath(rect: bounds)
                around.append(front)
                around.windingRule = .evenOdd
                around.addClip()
                disc.fill()
                NSGraphicsContext.restoreGraphicsState()
            }
            NSColor.black.set()
            fill(disc(4.5, 12.3, 2.9), behind: disc(7.9, 9.9, 5.5))
            fill(disc(7.9, 9.9, 4.3), behind: disc(12.8, 6.5, 6.9))
            disc(12.8, 6.5, 5.7).fill()
            return true
        }
        image.isTemplate = true
        return image
    }()
}

extension String {
    var capitalizedFirst: String { prefix(1).uppercased() + dropFirst() }
}
