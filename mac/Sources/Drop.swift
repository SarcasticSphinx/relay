import AppKit

/// A drop that comes out of the camera's edge, opens up, and flows back by itself: for files on their way, and for what Keyless learned. This is where it is
/// on its way, all of it told by the time since it began to come or to go.
struct Drop {
    /// Half as high as it is once it is open, and how round its corners are then.
    var high: CGFloat = 19, corner: CGFloat = 19
    /// How round it is when it begins and on its way, and how far the edge reaches after it.
    var least: CGFloat = 5, small: CGFloat = 13, hold: CGFloat = 26
    /// How deep under the edge it hangs, and how far it is pulled away from there.
    var under: CGFloat = 12, pulled: CGFloat = 0
    var time = 0.0
    private(set) var leaves = false
    /// Half as wide as it was, and as it will be, for a new text in the same one; since when.
    private var was: CGFloat = 0, half: CGFloat = 0, changed = -9.0

    mutating func goes(to half: CGFloat) {
        if self.half == 0 { was = half } else { (was, changed) = (width, time) }
        self.half = half
    }
    mutating func leave() { (time, leaves, changed, was) = (0, true, -9, half) }
    mutating func jump() { time = 9 }
    var still: Bool { time > (leaves ? 0.5 : max(1.1, changed + 0.4)) }

    private func ease(_ from: Double, _ until: Double) -> CGFloat { let u = CGFloat(max(0, min(1, (time - from) / (until - from)))); return u * u * (3 - 2 * u) }
    /// Up to 1 and back to 0.
    private func bump(_ from: Double, _ until: Double) -> CGFloat { sin(.pi * CGFloat(max(0, min(1, (time - from) / (until - from))))) }
    private var width: CGFloat { was + (half - was) * ease(changed, changed + 0.3) }

    /// From 0 for a round drop to 1 when it is open; a little more in between, as it swings.
    private var open: CGFloat {
        if leaves { return 1 - ease(0.03, 0.22) }
        let t = CGFloat(time - 0.36), a: CGFloat = 13, b: CGFloat = 14
        return t <= 0 ? 0 : 1 - exp(-a * t) * (cos(b * t) + a / b * sin(b * t))
    }
    var words: CGFloat { leaves ? 1 - ease(0, 0.07) : ease(0.5, 0.68) * ease(changed + 0.12, changed + 0.3) }
    var shade: CGFloat { leaves ? 1 - ease(0, 0.12) : ease(0.44, 0.68) }
    /// Half its height now.
    private var tall: CGFloat { leaves ? high + (small - high) * ease(0.03, 0.22) : least + (small - least) * ease(0, 0.22) + (high - small) * ease(0.34, 0.54) }
    private var side: CGFloat { max(0, (width - corner) * open) }
    /// How deep its lowest point is.
    var low: CGFloat { max(0, deep + tall) }
    /// How strongly the edge still holds it.
    private var held: CGFloat { hold * (leaves ? ease(0.14, 0.28) : 1 - ease(0.3, 0.46)) }
    /// How deep its middle is.
    var deep: CGFloat {
        let rest = under + high + pulled
        if leaves { let u = CGFloat(max(0, min(1, (time - 0.15) / 0.33))), end = -hold - small; return rest + (end - rest) * u * u }
        let start = -hold - least
        return start + (rest - start) * ease(-0.06, 0.42) + 3.5 * bump(0.38, 0.62) - 1.2 * bump(0.62, 0.84)
    }
    /// Longer while it falls, and flatter when it stops.
    private var long: CGFloat { leaves ? 1 + 0.16 * bump(0.18, 0.44) : 1 + 0.16 * bump(0.2, 0.42) - 0.1 * bump(0.4, 0.56) }

    /// Its outline and that of the edge it hangs on, which is at `top`, from the bottom left. The edge and the drop flow into each other where they are
    /// close: it is as far from both of them together as from one alone.
    func path(_ x: CGFloat, _ top: CGFloat) -> CGPath {
        let p = CGMutablePath(), r = min(tall, corner), straight = tall - r, k = held, c = deep, l = long
        /// Half the width at this depth, without what it has opened; nothing where there is no drop.
        func half(_ y: CGFloat) -> CGFloat {
            let near = y < k ? pow(k.squareRoot() - y.squareRoot(), 2) : 0, v = max(0, abs(y - c) - straight) / l, s = (r + near) * (r + near) - v * v
            return s > 0 ? s.squareRoot() / l.squareRoot() : 0
        }
        let low = max(c + straight + r * l, k) + 1, steps = 240
        var from: CGFloat?
        for i in 0...steps {
            let y = low * CGFloat(i) / CGFloat(steps), there = half(y) > 0
            if there, from == nil { from = i == 0 ? 0 : edge(half, y - low / CGFloat(steps), y) }
            if let a = from, !there {
                add(p, x, top, a, edge(half, y, y - low / CGFloat(steps)), half)
                from = nil
            }
        }
        return p
    }
    /// Where it begins, between a depth without and one with it.
    private func edge(_ half: (CGFloat) -> CGFloat, _ without: CGFloat, _ with: CGFloat) -> CGFloat {
        var (a, b) = (without, with)
        for _ in 0..<12 { let m = (a + b) / 2; if half(m) > 0 { b = m } else { a = m } }
        return b
    }
    private func add(_ p: CGMutablePath, _ x: CGFloat, _ top: CGFloat, _ from: CGFloat, _ until: CGFloat, _ half: (CGFloat) -> CGFloat) {
        // Closer together at both ends, where it is the roundest.
        let all = (0...56).map { i in let y = (from + until) / 2 - (until - from) / 2 * cos(.pi * CGFloat(i) / 56); return CGPoint(x: half(y) + side, y: y) }
        p.addLines(between: all.map { CGPoint(x: x + $0.x, y: top - $0.y) } + all.reversed().map { CGPoint(x: x - $0.x, y: top - $0.y) })
        p.closeSubpath()
    }
}

/// A window over everything, the menu bar as well, with nothing of its own.
class ClearPanel: NSPanel {
    init() {
        super.init(contentRect: .zero, styleMask: [.borderless, .nonactivatingPanel], backing: .buffered, defer: true)
        (isOpaque, backgroundColor, hasShadow, hidesOnDeactivate, isReleasedWhenClosed) = (false, .clear, false, false, false)
        level = NSWindow.Level(rawValue: NSWindow.Level.statusBar.rawValue + 1)
        collectionBehavior = [.canJoinAllSpaces, .fullScreenAuxiliary, .stationary, .ignoresCycle]
    }
    override func constrainFrameRect(_ r: NSRect, to s: NSScreen?) -> NSRect { r }
}

/// The window that a drop is in; every click goes through it. Main thread only.
final class DropPanel: ClearPanel {
    var drop: Drop
    /// With every new picture: how long after the last one. Returns whether more is to come than what the drop does by itself.
    var moves: (Double) -> Bool = { _ in false }
    /// It is to go, and it has flown back.
    private(set) var leaving = false
    var gone: () -> Void = {}

    /// How far the line around the camera reaches down while Keyless listens; what hangs there makes room for it.
    static var line: CGFloat = 0 { didSet { if line != oldValue { all.forEach { $0.run() } } } }
    /// Those on the screen. Each comes out of the edge of the one before it.
    static var all: [DropPanel] = []
    private let first: Bool, black = CAShapeLayer()
    private var link: CADisplayLink?, last: CFTimeInterval = 0
    /// The camera's edge, from the top of the screen, and the menu bar that has to be passed where there is no camera; the edge it comes out of now.
    private(set) var home: CGFloat = 0
    private var bar: CGFloat = 0, edge: CGFloat = 0
    private static let size = CGSize(width: 640, height: 340)

    init(_ drop: Drop, first: Bool) {
        (self.drop, self.first) = (drop, first)
        super.init()
        ignoresMouseEvents = true
        let v = NSView()
        v.wantsLayer = true
        contentView = v
        black.fillColor = .black
        (black.shadowColor, black.shadowRadius, black.shadowOffset) = (.black, 12, CGSize(width: 0, height: -4))
        add(black)
    }

    /// A layer that only ever moves with the drop.
    func add(_ l: CALayer) {
        l.actions = ["path": NSNull(), "shadowPath": NSNull(), "shadowOpacity": NSNull(), "opacity": NSNull(), "contents": NSNull(), "position": NSNull(), "bounds": NSNull(), "transform": NSNull()]
        contentView?.layer?.addSublayer(l)
    }

    /// Lets it fall out of the edge of this screen.
    func come(on screen: NSScreen) {
        let n = KeylessLook.notch.flatMap { $0.screen == screen ? $0 : nil }, f = screen.frame
        DropPanel.all.insert(self, at: first ? 0 : DropPanel.all.count)
        // Without a camera in it, out of the edge of the screen and over its menu bar.
        put(n.map { f.minX + ($0.from + $0.to) / 2 } ?? f.midX, f.maxY, n?.height ?? 0, n == nil ? max(24, f.maxY - screen.visibleFrame.maxY) : 0, screen.backingScaleFactor)
        orderFrontRegardless()
        run()
    }
    func put(_ x: CGFloat, _ top: CGFloat, _ edge: CGFloat, _ bar: CGFloat, _ scale: CGFloat) {
        (home, self.bar) = (edge.rounded(), bar)
        setFrame(NSRect(x: (x - DropPanel.size.width / 2).rounded(), y: top - DropPanel.size.height, width: DropPanel.size.width, height: DropPanel.size.height), display: false)
        (self.edge, drop.under) = place
        contentView?.layer?.sublayers?.forEach { $0.contentsScale = scale }
    }

    /// Lets it flow back, once it has opened.
    func leave() {
        leaving = true
        run()
    }
    func run() {
        if DropPanel.still { drop.jump() }
        guard link == nil else { return }
        last = CACurrentMediaTime()
        link = contentView?.displayLink(target: self, selector: #selector(tick))
        link?.add(to: .main, forMode: .common)
        step(0)
    }

    /// The user wants nothing to move.
    static var still: Bool { NSWorkspace.shared.accessibilityDisplayShouldReduceMotion }

    /// As often as the screen shows a new picture.
    @objc private func tick() {
        let now = CACurrentMediaTime(), passed = min(0.05, now - last)
        last = now
        drop.time += passed
        if leaving, !drop.leaves, drop.time > 0.7 { drop.leave() }
        guard !step(passed), drop.still, drop.leaves || !leaving else { return }
        link?.invalidate()
        link = nil
        guard drop.leaves else { return }
        orderOut(nil)
        DropPanel.all.removeAll { $0 === self }
        withExtendedLifetime(self) { gone() }
    }

    /// Returns whether there is more to come.
    @discardableResult func step(_ passed: Double) -> Bool {
        let to = place, part = DropPanel.still ? 1 : 1 - exp(-passed * 16)
        edge += (to.edge - edge) * part
        drop.under += (to.under - drop.under) * part
        let near = abs(to.edge - edge) + abs(to.under - drop.under) < 0.2
        if near { (edge, drop.under) = to }
        let more = moves(passed)
        let p = drop.path(frame.width / 2, top)
        (black.path, black.shadowPath) = (p, p)
        black.shadowOpacity = Float(0.3 * drop.shade)
        if let i = DropPanel.all.firstIndex(where: { $0 === self }) { DropPanel.all[(i + 1)...].filter { $0.place != ($0.edge, $0.drop.under) }.forEach { $0.run() } }
        return more || !near
    }
    /// Where the edge is now, in the window.
    var top: CGFloat { frame.height - edge }

    /// The edge it comes out of, and how deep under that it hangs: under what is there already.
    private var place: (edge: CGFloat, under: CGFloat) {
        let above = DropPanel.all.prefix { $0 !== self }.filter { $0.frame == frame }.map(\.reach).max() ?? 0
        return above > 0 ? (above, 12) : (home, 12 + bar + (bar == 0 ? DropPanel.line : 0))
    }
    /// How far down it reaches from the top of the screen; while it comes, where it will.
    private var reach: CGFloat { edge + (drop.leaves ? drop.low : drop.under + 2 * drop.high) }
}
