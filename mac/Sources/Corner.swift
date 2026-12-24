import AppKit

extension NSWindow {
    /// At the bottom right. Next to Relay's windows that are there already, if there is room.
    func toCorner(of screen: NSScreen? = .main) {
        guard let area = screen?.visibleFrame else { return }
        var place = NSRect(x: area.maxX - frame.width - 12, y: area.minY + 12, width: frame.width, height: frame.height)
        let others = NSApp.windows.filter { $0 !== self && $0.isVisible && $0.styleMask.contains(.titled) }.map(\.frame)
        for other in others.sorted(by: { $0.minX > $1.minX }) where other.intersects(place) {
            let left = other.minX - 12 - place.width
            if left >= area.minX { place.origin.x = left }
        }
        setFrameOrigin(NSPoint(x: max(area.minX, place.minX), y: max(area.minY, min(place.minY, area.maxY - frame.height))))
        if let ground = objc_getAssociatedObject(self, &Ground.key) as? Ground { ground.last = frame } else {
            objc_setAssociatedObject(self, &Ground.key, Ground(self), .OBJC_ASSOCIATION_RETAIN)
        }
    }
}

/// Keeps the lower edge of a window at the bottom of the screen where it is while its content changes, so that it grows upwards.
private final class Ground {
    static var key: UInt8 = 0
    var last: NSRect
    private var observers: [NSObjectProtocol] = []

    init(_ window: NSWindow) {
        last = window.frame
        let center = NotificationCenter.default
        observers.append(center.addObserver(forName: NSWindow.didMoveNotification, object: window, queue: nil) { [weak self, weak window] _ in
            if let self, let window, window.frame.size == self.last.size { self.last = window.frame }
        })
        observers.append(center.addObserver(forName: NSWindow.didResizeNotification, object: window, queue: nil) { [weak self, weak window] _ in
            guard let self, let window else { return }
            if !window.inLiveResize, let area = window.screen?.visibleFrame {
                let y = self.last.minY < area.minY + 80 ? self.last.minY : window.frame.minY
                window.setFrameOrigin(NSPoint(x: window.frame.minX, y: min(max(area.minY, y), area.maxY - window.frame.height)))
            }
            self.last = window.frame
        })
    }

    deinit { observers.forEach(NotificationCenter.default.removeObserver) }
}
