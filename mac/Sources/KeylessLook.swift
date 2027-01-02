import AppKit

/// Shows that Keyless listens: a line that gets thicker from below with the voice. Never any words. Main thread only.
final class KeylessLook: NSObject {
    enum Place: String, CaseIterable { case notch, ring, icon }
    var place = Place.notch { didSet { if place != oldValue { end() } } }

    private weak var button: NSStatusBarButton?
    private var panel: Panel?, link: CADisplayLink?, shown: Place?
    private var on = false, loud: CGFloat = 0, amount: CGFloat = 0, voice: CGFloat = 0, time = 0.0, last: CFTimeInterval = 0

    init(_ button: NSStatusBarButton?) { self.button = button }

    /// The screen with a camera in its edge, and where that is in it, measured from the top left.
    static var notch: (screen: NSScreen, from: CGFloat, to: CGFloat, height: CGFloat)? {
        for s in NSScreen.screens { if let l = s.auxiliaryTopLeftArea, let r = s.auxiliaryTopRightArea, s.safeAreaInsets.top > 0 { return (s, l.width, s.frame.width - r.width, s.safeAreaInsets.top) } }
        return nil
    }

    /// The icon is moving.
    var isIcon: Bool { shown == .icon }

    func listen(_ now: Bool) {
        on = now
        if now { begin() } else { loud = 0 }
        DropPanel.line = now && shown == .notch ? 18 : 0
    }
    func hear(_ v: Float) { loud = CGFloat(v) }

    private func begin() {
        guard link == nil else { return }
        // Without a camera in the screen, the icon.
        let to = place == .notch && KeylessLook.notch == nil ? .icon : place
        shown = to
        let view: NSView?
        if to == .icon { view = button } else {
            let p = panel ?? Panel()
            panel = p
            p.put(to)
            p.orderFrontRegardless()
            view = p.contentView
        }
        (amount, voice, last) = (0, 0, CACurrentMediaTime())
        link = view?.displayLink(target: self, selector: #selector(tick))
        link?.add(to: .main, forMode: .common)
    }

    private func end() {
        link?.invalidate()
        link = nil
        panel?.orderOut(nil)
        if shown == .icon { button?.image = Logo.menuBar }
        shown = nil
        DropPanel.line = 0
    }

    /// As often as the screen shows a new picture.
    @objc private func tick() {
        let now = CACurrentMediaTime(), d = min(0.05, now - last)
        last = now
        step(d)
        if !on, amount < 0.01 { end() } else { draw() }
    }
    func step(_ d: Double) {
        time += d
        amount += ((on ? 1 : 0) - amount) * (1 - exp(-d * 12))
        voice += (loud * (on ? 1 : 0) - voice) * (1 - exp(-d * (loud > voice ? 26 : 9)))
    }

    private func draw() {
        let still = NSWorkspace.shared.accessibilityDisplayShouldReduceMotion, t = still ? 0 : time
        if shown == .icon { button?.image = KeylessLook.icon(amount, voice, t) } else { panel?.draw(amount, voice, t) }
    }

    // MARK: Shapes

    private static func wave(_ u: CGFloat, _ t: Double, _ a: CGFloat, _ b: CGFloat) -> CGFloat { (1 + 0.45 * sin(u * a + t * 5) + 0.3 * sin(u * b - t * 7)) / 1.4 }

    /// A ring that is thicker from below the louder it is.
    static func ring(_ x: CGFloat, _ y: CGFloat, _ r: CGFloat, _ base: CGFloat, _ more: CGFloat, _ voice: CGFloat, _ t: Double) -> CGPath {
        let p = CGMutablePath()
        for side in [CGFloat(0.5), -0.5] {
            p.addLines(between: (0..<96).map { k in
                let a = CGFloat(k) / 96 * 2 * .pi, low = (1 - sin(a)) / 2, w = base + voice * more * low * wave(a, t, 2, 3), d = r + w * side
                return CGPoint(x: x + d * cos(a), y: y + d * sin(a))
            })
            p.closeSubpath()
        }
        return p
    }

    /// The camera's outline, `out` larger, with its lower edge moved by the voice. The top is at `top`.
    static func outline(_ from: CGFloat, _ to: CGFloat, _ height: CGFloat, _ top: CGFloat, _ out: CGFloat, _ voice: CGFloat, _ t: Double) -> CGPath {
        let p = CGMutablePath(), r: CGFloat = 10, low = top - height - out, width = to - from - 2 * r
        p.move(to: CGPoint(x: from - out, y: top))
        p.addLine(to: CGPoint(x: from - out, y: top - height + r))
        p.addQuadCurve(to: CGPoint(x: from + r, y: low), control: CGPoint(x: from - out, y: low))
        for k in 1..<80 {
            let u = CGFloat(k) / 80
            p.addLine(to: CGPoint(x: from + r + width * u, y: low - voice * 17 * pow(sin(.pi * u), 1.5) * wave(u, t, 11, 17)))
        }
        p.addLine(to: CGPoint(x: to - r, y: low))
        p.addQuadCurve(to: CGPoint(x: to + out, y: top - height + r), control: CGPoint(x: to + out, y: low))
        p.addLine(to: CGPoint(x: to + out, y: top))
        p.closeSubpath()
        return p
    }

    static func icon(_ amount: CGFloat, _ voice: CGFloat, _ t: Double) -> NSImage {
        let i = NSImage(size: NSSize(width: 20, height: 16), flipped: false) { b in
            guard let c = NSGraphicsContext.current?.cgContext else { return false }
            Logo.menuBar.draw(in: b, from: .zero, operation: .sourceOver, fraction: max(0, 1 - amount * 1.6))
            c.setAlpha(min(1, amount * 1.3))
            c.addPath(ring(10, 8.4, 5.4, 1.5, 2.2, voice, t))
            c.fillPath(using: .evenOdd)
            return true
        }
        i.isTemplate = true
        return i
    }

    /// Lies over everything and lets every click through.
    final class Panel: ClearPanel {
        private let black = CAShapeLayer(), white = CAShapeLayer()
        private var place = Place.notch

        override init() {
            super.init()
            ignoresMouseEvents = true
            let v = NSView()
            v.wantsLayer = true
            contentView = v
            black.fillColor = .black
            white.fillColor = .white
            white.fillRule = .evenOdd
            for l in [black, white] { l.actions = ["path": NSNull(), "opacity": NSNull()]; v.layer?.addSublayer(l) }
        }

        func put(_ place: Place) {
            self.place = place
            if place == .notch, let n = KeylessLook.notch {
                let f = n.screen.frame
                setFrame(NSRect(x: f.minX + n.from - 20, y: f.maxY - n.height - 40, width: n.to - n.from + 40, height: n.height + 40), display: false)
            } else if let v = NSScreen.main?.visibleFrame {
                setFrame(NSRect(x: v.maxX - 76, y: v.minY + 20, width: 56, height: 56), display: false)
            }
            let scale = screen?.backingScaleFactor ?? 2
            for l in [black, white] { l.contentsScale = scale; l.opacity = 0 }
        }

        func draw(_ amount: CGFloat, _ voice: CGFloat, _ t: Double) {
            let b = frame.size
            if place == .notch {
                // White on dark screens, with a black edge for the light ones.
                black.path = KeylessLook.outline(20, b.width - 20, b.height - 40, b.height, 3.4 * amount, voice, t)
                white.path = KeylessLook.outline(20, b.width - 20, b.height - 40, b.height, 2 * amount, voice, t)
            } else {
                let size = 0.8 + 0.2 * amount
                black.path = CGPath(ellipseIn: CGRect(x: b.width / 2 - 26 * size, y: b.height / 2 - 26 * size, width: 52 * size, height: 52 * size), transform: nil)
                white.path = KeylessLook.ring(b.width / 2, b.height / 2, 16 * size, 1.8, 6, voice, t)
            }
            for l in [black, white] { l.opacity = Float(min(1, amount * 1.3)) }
        }
    }
}
