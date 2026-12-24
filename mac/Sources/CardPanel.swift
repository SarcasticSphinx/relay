import AppKit
import SwiftUI

/// Shows the card for files on their way at the top of the screen. Its shape and movements are those of
/// android/src/dev/relayapp/Popup.java and of the card in windows/ui/ui.html.
final class CardPanel: NSObject {
    private let cards: Cards, face = CardFace()
    private var panel: NSPanel?, link: CADisplayLink?, timer: Timer?
    private var moves: [WritableKeyPath<CardFace.Shape, Double>: Move] = [:]
    private var last = 0.0, closing = false, pointed = false, stays: TimeInterval?
    private var still: Bool { NSWorkspace.shared.accessibilityDisplayShouldReduceMotion }

    private struct Move { let from: Double, to: Double, length: Double, ease: (Double) -> Double, at: Double, then: () -> Void }

    init(_ cards: Cards) {
        self.cards = cards
        super.init()
        cards.onChange = { [weak self] in self?.update() }
        face.away = { [weak self] in self?.leave() }
        face.open = { [weak self] in self?.use { NSWorkspace.shared.open($0[0]) } }
        face.show = { [weak self] in self?.use { NSWorkspace.shared.activateFileViewerSelecting($0) } }
        face.pull = { [weak self] in self?.pull($0) }
        face.release = { [weak self] in self?.release($0) }
    }

    private func use(_ what: ([URL]) -> Void) {
        guard !closing, let files = cards.card?.files, !files.isEmpty else { return }
        what(files)
        leave()
    }

    // MARK: What it says

    private func update() {
        guard let card = cards.card, card.phase != .gone else { return leave() }
        if panel == nil {
            if card.aside { return }
            show()
        }
        if card.id != face.card?.id {
            face.shape.shown = card.phase == .arrived ? 1 : 0 // one that is there already has nothing left to tell with its bar
            face.shape.grown = 0
            face.done = false
            moves[\.grown] = nil
            stay(nil)
            if closing || face.shape.open == 0 { closing = false; move(\.open, to: 1, 0.7, opening) }
            if card.phase == .moving { announce("\(card.to == nil ? "Receiving" : "Sending") \(card.name)") }
        }
        let was = face.card
        face.card = card
        if card.phase == .problem, was?.id != card.id { stay(6); announce(card.name) }
        run()
    }

    /// The files are there: the check mark appears, and the card opens further to show what to do with those that arrived.
    private func celebrate() {
        guard let card = face.card else { return }
        face.done = true
        announce("\(card.name). \(card.to.map { "Sent to \($0)" } ?? "Saved to Downloads")")
        guard card.to == nil else { return stay(3.5) }
        move(\.grown, to: 1, 0.6, opening, after: 0.12)
        stay(10)
    }

    private func announce(_ words: String) {
        NSAccessibility.post(element: NSApp as Any, notification: .announcementRequested,
                             userInfo: [.announcement: words, .priority: NSAccessibilityPriorityLevel.medium.rawValue])
    }

    /// Nothing closes under the pointer.
    private func stay(_ seconds: TimeInterval?) {
        timer?.invalidate()
        timer = nil
        stays = seconds
        guard let seconds, !pointed else { return }
        let t = Timer(timeInterval: seconds, repeats: false) { [weak self] _ in self?.leave() }
        RunLoop.main.add(t, forMode: .common)
        timer = t
    }

    private func point(_ over: Bool) {
        guard over != pointed else { return }
        pointed = over
        face.pointed = over
        if over { timer?.invalidate(); timer = nil } else if stays != nil, !closing { stay(5) }
    }

    private func leave() {
        guard panel != nil, !closing else { return }
        closing = true
        cards.putAway()
        stay(nil)
        move(\.open, to: 0, 0.46, { 1 - pow(1 - $0, 2) * (1 + 0.6 * $0) }) { [weak self] in if self?.closing == true { self?.hide() } }
    }

    // MARK: The window

    private func show() {
        let p = NSPanel(contentRect: NSRect(origin: .zero, size: CardFace.area), styleMask: [.borderless, .nonactivatingPanel], backing: .buffered, defer: false)
        p.level = .floating
        p.isOpaque = false
        p.backgroundColor = .clear
        p.hasShadow = false
        p.hidesOnDeactivate = false
        p.isReleasedWhenClosed = false
        p.collectionBehavior = [.canJoinAllSpaces, .fullScreenAuxiliary, .ignoresCycle]
        p.setAccessibilityTitle("Relay")
        let ground = Ground(rootView: CardView(face: face))
        ground.sizingOptions = []
        ground.safeAreaRegions = []
        ground.point = { [weak self] place in
            guard let self else { return }
            self.point(place.map { self.face.shape.frame.contains($0) } ?? false)
        }
        p.contentView = ground
        if let area = NSScreen.main?.visibleFrame {
            p.setFrame(NSRect(x: (area.midX - CardFace.area.width / 2).rounded(), y: area.maxY - CardFace.area.height, width: CardFace.area.width, height: CardFace.area.height), display: false)
        }
        face.shape = .init()
        face.card = nil
        closing = false
        panel = p
        p.orderFrontRegardless()
    }

    private func hide() {
        link?.invalidate()
        link = nil
        moves = [:]
        panel?.close()
        panel = nil
        pointed = false
        face.pointed = false
        face.card = nil
        cards.left()
    }

    /// Hears about the pointer although the card is never in front, and lets the first click count.
    private final class Ground: NSHostingView<CardView> {
        var point: (CGPoint?) -> Void = { _ in }
        private var tracking: NSTrackingArea?
        override func acceptsFirstMouse(for event: NSEvent?) -> Bool { true }
        override func updateTrackingAreas() {
            super.updateTrackingAreas()
            if let tracking { removeTrackingArea(tracking) }
            let t = NSTrackingArea(rect: .zero, options: [.activeAlways, .mouseEnteredAndExited, .mouseMoved, .inVisibleRect], owner: self)
            addTrackingArea(t)
            tracking = t
        }
        private func tell(_ e: NSEvent) {
            let p = convert(e.locationInWindow, from: nil)
            point(isFlipped ? p : CGPoint(x: p.x, y: bounds.height - p.y))
        }
        override func mouseEntered(with e: NSEvent) { super.mouseEntered(with: e); tell(e) }
        override func mouseMoved(with e: NSEvent) { super.mouseMoved(with: e); tell(e) }
        override func mouseExited(with e: NSEvent) { super.mouseExited(with: e); point(nil) }
    }

    // MARK: Movement

    /// A soft spring that goes about 2% too far.
    private let opening: (Double) -> Double = { t in t >= 1 ? 1 : 1 - exp(-7.2 * t) * (cos(5.8 * t) + 7.2 / 5.8 * sin(5.8 * t)) }

    private func move(_ what: WritableKeyPath<CardFace.Shape, Double>, to: Double, _ length: Double, _ ease: @escaping (Double) -> Double,
                      after wait: Double = 0, then: @escaping () -> Void = {}) {
        moves[what] = Move(from: face.shape[keyPath: what], to: to, length: still ? 0.001 : length, ease: ease, at: CACurrentMediaTime() + wait, then: then)
        run()
    }

    private func run() {
        guard link == nil, let view = panel?.contentView else { return }
        last = CACurrentMediaTime()
        let l = view.displayLink(target: self, selector: #selector(step))
        l.add(to: .main, forMode: .common)
        link = l
    }

    @objc private func step() {
        let now = CACurrentMediaTime(), passed = min(0.064, max(0, now - last))
        last = now
        var over: [() -> Void] = [], shape = face.shape
        for (what, m) in moves {
            let t = min(1, max(0, (now - m.at) / m.length))
            shape[keyPath: what] = m.from + (m.to - m.from) * m.ease(t)
            if t >= 1 { moves[what] = nil; over.append(m.then) }
        }
        shape.closing = closing
        var full = false, waits = false
        if let card = face.card, card.phase != .problem, !face.done {
            let target = card.phase == .arrived ? 1 : card.size == 0 ? 0 : min(1, Double(card.moved) / Double(card.size))
            if shape.open > 0.6 {
                shape.shown += (target - shape.shown) * (still ? 1 : 1 - exp(-passed / 0.09))
                if abs(target - shape.shown) < 0.0005 { shape.shown = target }
                if card.phase == .arrived, shape.shown > 0.995 { shape.shown = 1; full = true }
            }
            waits = !closing && !full && (shape.shown != target || card.phase == .arrived)
        }
        if shape != face.shape { face.shape = shape }
        if full, !closing { celebrate() }
        over.forEach { $0() }
        if moves.isEmpty, !waits { link?.invalidate(); link = nil }
    }

    // MARK: Pulling it up puts it away, as on the phone

    private func pull(_ y: Double) {
        guard !closing else { return }
        moves[\.drag] = nil
        face.shape.drag = y < 0 ? y : 14 * tanh(y / 90)
    }

    /// The speed is in points per second, upwards.
    private func release(_ speed: Double) {
        guard !closing else { return }
        let drag = face.shape.drag
        if drag < 0, speed > 300 || drag < -32 && speed > -150 { leave() } else { move(\.drag, to: 0, 0.4, opening) }
    }
}

final class CardFace: ObservableObject {
    static let wide = 400.0, low = 100.0, more = 34.0, area = CGSize(width: 416, height: 150)

    /// The numbers that everything is drawn with.
    struct Shape: Equatable {
        var open = 0.0, grown = 0.0, shown = 0.0, drag = 0.0, closing = false

        var frame: CGRect {
            let w = 96 + (CardFace.wide - 96) * open, h = 34 + (CardFace.low + CardFace.more * grown - 34) * open
            let y = -38 + 46 * min(1, open * 1.6) + (closing ? drag * open : drag)
            return CGRect(x: (CardFace.area.width - w) / 2, y: y, width: w, height: h)
        }
        var corner: Double {
            let round = CardFace.low / 2 + (28 - CardFace.low / 2) * Shape.part(grown)
            return max(0, min(frame.height / 2, 17 + (round - 17) * min(1, open)))
        }
        var seen: Double { Shape.part(open, 0.55, 0.35) }
        var bar: Double { 1 - Shape.part(grown * 2.5) }
        var buttons: Double { Shape.part(open, 0.9, 0.1) * Shape.part(grown, 0.35, 0.5) }
        static func part(_ x: Double, _ from: Double = 0, _ all: Double = 1) -> Double { max(0, min(1, (x - from) / all)) }
    }

    @Published var shape = Shape()
    @Published var card: Card?
    @Published var done = false
    @Published var pointed = false
    var away = {}, open = {}, show = {}
    var pull: (Double) -> Void = { _ in }, release: (Double) -> Void = { _ in }
}

/// Always dark, as on the phone.
struct CardView: View {
    @ObservedObject var face: CardFace
    private var shape: CardFace.Shape { face.shape }
    private var bad: Bool { face.card?.phase == .problem }
    private let ground = Color(red: 0.122, green: 0.122, blue: 0.129), raised = Color(red: 0.231, green: 0.231, blue: 0.243)

    var body: some View {
        let frame = shape.frame, outline = RoundedRectangle(cornerRadius: shape.corner, style: .circular)
        ZStack(alignment: .topLeading) {
            outline.fill(ground)
            inside.frame(width: CardFace.wide, height: CardFace.low + CardFace.more, alignment: .topLeading)
                .opacity(shape.seen)
                .offset(x: (frame.width - CardFace.wide) / 2)
        }
        .frame(width: frame.width, height: max(0, frame.height), alignment: .topLeading)
        .clipShape(outline)
        .overlay(outline.strokeBorder(.white.opacity(0.14), lineWidth: 1))
        .contentShape(outline)
        .gesture(DragGesture(minimumDistance: 6, coordinateSpace: .global)
            .onChanged { face.pull($0.translation.height) }
            .onEnded { face.release(-$0.velocity.height) })
        .offset(x: frame.minX, y: frame.minY)
        .frame(width: CardFace.area.width, height: CardFace.area.height, alignment: .topLeading)
        .clipped()
        .environment(\.colorScheme, .dark)
        .environment(\.controlActiveState, .key) // it never takes the keyboard, but isn't to look asleep
        .accessibilityElement(children: .contain)
    }

    @ViewBuilder private var inside: some View {
        if let card = face.card {
            ZStack(alignment: .topLeading) {
                signs(card).offset(x: 26, y: bad ? 30 : 18)
                if bad {
                    Text(card.name).font(.system(size: 14, weight: .medium)).lineLimit(3)
                        .frame(width: CardFace.wide - 80 - (face.pointed ? 66 : 26), height: CardFace.low, alignment: .leading)
                        .offset(x: 80)
                } else {
                    words(card).offset(x: 80, y: 17)
                    Text("\(Int(shape.shown * 100))%").font(.system(size: 15, weight: .medium)).monospacedDigit()
                        .frame(width: 60, alignment: .trailing).offset(x: CardFace.wide - 86, y: 28)
                        .opacity(face.done || face.pointed ? 0 : 1).accessibilityHidden(true)
                    bar.offset(x: 30, y: 72)
                    if card.to == nil { choices(card).offset(x: 18, y: 72) }
                }
                Button(action: face.away) {
                    Image(systemName: "xmark").font(.system(size: 13, weight: .medium)).frame(width: 36, height: 36).background(Circle().fill(raised)).contentShape(Circle())
                }
                .buttonStyle(Press()).help("Put away").accessibilityLabel("Put away")
                .opacity(face.pointed ? 1 : 0).allowsHitTesting(face.pointed)
                .offset(x: CardFace.wide - 54, y: bad ? 32 : 20)
            }
            .foregroundStyle(.white)
            .animation(.easeOut(duration: 0.2), value: face.pointed)
            .animation(.easeOut(duration: 0.2), value: face.done)
        }
    }

    private func signs(_ card: Card) -> some View {
        ZStack {
            sign(card.to == nil ? "arrow.down" : "arrow.up", .accentColor)
            sign("checkmark", .green).scaleEffect(face.done ? 1 : 0)
            sign("exclamationmark", .red).scaleEffect(bad ? 1 : 0)
        }
        .animation(.spring(response: 0.4, dampingFraction: 0.6), value: face.done)
        .animation(.spring(response: 0.4, dampingFraction: 0.6), value: bad)
        .accessibilityHidden(true)
    }

    private func sign(_ name: String, _ color: Color) -> some View {
        Image(systemName: name).font(.system(size: 17, weight: .semibold)).frame(width: 40, height: 40).background(Circle().fill(color))
    }

    private func words(_ card: Card) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(card.name).font(.system(size: 15, weight: .medium)).truncationMode(.middle).frame(height: 21)
            Text(detail(card)).font(.system(size: 13)).monospacedDigit().foregroundStyle(.white.opacity(0.72)).truncationMode(.tail).frame(height: 18)
        }
        .lineLimit(1)
        .frame(width: CardFace.wide - 80 - (face.done && !face.pointed ? 26 : face.done ? 66 : 82), alignment: .leading)
    }

    private func detail(_ card: Card) -> String {
        if face.done { return "\(SendModel.bytes(card.size)) · \(card.to.map { "Sent to \($0)" } ?? "Saved to Downloads")" }
        return "\(card.lost ? "Reconnecting…" : card.to == nil ? "Receiving" : "Sending") · \(CardView.sizes(shape.shown * Double(card.size), Double(card.size)))"
    }

    /// “84 / 200 MB”; both in the unit of the whole file.
    static func sizes(_ moved: Double, _ all: Double) -> String {
        let (unit, name, places) = all < 1e3 ? (1, "B", 0) : all < 1e6 ? (1e3, "KB", 0) : all < 1e7 ? (1e6, "MB", 1) : all < 1e9 ? (1e6, "MB", 0) : (1e9, "GB", 2)
        func number(_ n: Double) -> String { (n / unit).formatted(.number.precision(.fractionLength(places))) }
        return "\(number(moved)) / \(number(all)) \(name)"
    }

    private var bar: some View {
        let all = CardFace.wide - 60, filled = 6 + (all - 6) * shape.shown
        return ZStack(alignment: .leading) {
            Capsule(style: .circular).fill(face.done ? Color.green : .accentColor).frame(width: filled, height: 6)
            if filled + 10 < all { Capsule(style: .circular).fill(raised).frame(width: all - filled - 4, height: 6).offset(x: filled + 4) }
        }
        .frame(width: all, height: 6, alignment: .leading)
        .opacity(shape.bar)
        .accessibilityElement().accessibilityLabel("Progress").accessibilityValue("\(Int(shape.shown * 100))%")
    }

    private func choices(_ card: Card) -> some View {
        HStack(spacing: 8) {
            if card.files.count < 2 { choice("Open", .accentColor, face.open) }
            choice("Show in Finder", raised, face.show)
        }
        .frame(width: CardFace.wide - 36)
        .offset(y: 10 * (1 - CardFace.Shape.part(shape.grown)))
        .opacity(shape.buttons)
        .allowsHitTesting(shape.buttons > 0.5)
        .accessibilityHidden(shape.buttons == 0)
    }

    private func choice(_ words: String, _ color: Color, _ act: @escaping () -> Void) -> some View {
        Button(action: act) {
            Text(words).font(.system(size: 14, weight: .medium)).frame(maxWidth: .infinity).frame(height: 44).background(Capsule(style: .circular).fill(color)).contentShape(Capsule(style: .circular))
        }
        .buttonStyle(Press())
    }

    private struct Press: ButtonStyle {
        func makeBody(configuration: Configuration) -> some View {
            configuration.label.brightness(configuration.isPressed ? -0.08 : 0).scaleEffect(configuration.isPressed ? 0.97 : 1)
                .animation(.easeOut(duration: 0.12), value: configuration.isPressed)
        }
    }
}
