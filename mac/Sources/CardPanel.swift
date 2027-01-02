import AppKit
import SwiftUI

/// Shows the card for files on their way, in a drop out of the camera's edge. What is on it is the same as on the cards of
/// android/src/dev/relayapp/Popup.java and windows/ui/ui.html.
final class CardPanel: NSObject {
    private let cards: Cards, face = CardFace()
    /// The black drop, and what is on it once it is open.
    private var panel: DropPanel?, front: NSPanel?, timer: Timer?
    private var moves: [WritableKeyPath<CardFace.Shape, Double>: Move] = [:]
    /// On its way back, and whether there is another card to show after that.
    private var closing = false, again = false
    private var pointed = false, stays: TimeInterval?

    private struct Move { let from: Double, to: Double, length: Double, ease: (Double) -> Double, at: Double }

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
        if closing { again = card.id != face.card?.id; return }
        if panel == nil {
            if card.aside { return }
            show()
        }
        guard panel != nil else { return }
        if card.id != face.card?.id {
            face.shape.shown = card.phase == .arrived ? 1 : 0 // one that is there already has nothing left to tell with its bar
            face.done = false
            if face.shape.grown > 0 { move(\.grown, to: 0, 0.3, { $0 * $0 * (3 - 2 * $0) }) } else { moves[\.grown] = nil }
            stay(nil)
            if card.phase == .moving { announce("\(card.to == nil ? "Receiving" : "Sending") \(card.name)") }
        }
        let was = face.card
        face.card = card
        if card.phase == .problem, was?.id != card.id { stay(6); announce(card.name) }
        panel?.run()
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
        moves = [:]
        panel?.leave()
    }

    // MARK: The window

    private func show() {
        guard let screen = NSScreen.main ?? NSScreen.screens.first else { return }
        face.shape = .init()
        face.card = nil
        let p = CardPanel.drop()
        p.moves = { [weak self] in self?.step($0) ?? false }
        p.gone = { [weak self] in self?.hide() }
        panel = p
        p.come(on: screen)

        let ground = Ground(rootView: CardView(face: face)), f = ClearPanel()
        ground.sizingOptions = []
        ground.safeAreaRegions = []
        ground.point = { [weak self] place in
            guard let self else { return }
            self.point(place.map { self.face.shape.seen > 0 && self.face.shape.frame.contains($0) } ?? false)
        }
        f.contentView = ground
        f.setAccessibilityTitle("Relay")
        f.setFrame(NSRect(x: p.frame.midX - CardFace.area.width / 2, y: p.frame.maxY - p.home - CardFace.area.height, width: CardFace.area.width, height: CardFace.area.height), display: false)
        f.orderFrontRegardless()
        front = f
    }
    static func drop() -> DropPanel {
        var d = Drop()
        (d.high, d.corner, d.least, d.small, d.hold) = (CardFace.low / 2, CardFace.low / 2, 6, 16, 30)
        d.goes(to: CardFace.wide / 2)
        return DropPanel(d, first: true)
    }

    private func hide() {
        moves = [:]
        front?.close()
        (front, panel) = (nil, nil)
        (pointed, closing) = (false, false)
        face.pointed = false
        face.card = nil
        let more = again && cards.card?.phase != .gone
        again = false
        if more { update() } else { cards.left() }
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

    private func move(_ what: WritableKeyPath<CardFace.Shape, Double>, to: Double, _ length: Double, _ ease: @escaping (Double) -> Double, after wait: Double = 0) {
        moves[what] = Move(from: face.shape[keyPath: what], to: to, length: DropPanel.still ? 0.001 : length, ease: ease, at: CACurrentMediaTime() + wait)
        panel?.run()
    }

    /// With every new picture. Returns whether more is to come.
    private func step(_ passed: Double) -> Bool {
        guard let panel else { return false }
        let now = CACurrentMediaTime()
        var shape = face.shape
        for (what, m) in moves {
            let t = min(1, max(0, (now - m.at) / m.length))
            shape[keyPath: what] = m.from + (m.to - m.from) * m.ease(t)
            if t >= 1 { moves[what] = nil }
        }
        shape.lie(on: &panel.drop)
        var full = false, waits = false
        if let card = face.card, card.phase != .problem, !face.done {
            let target = card.phase == .arrived ? 1 : card.size == 0 ? 0 : min(1, Double(card.moved) / Double(card.size))
            if shape.seen > 0.3 {
                shape.shown += (target - shape.shown) * (DropPanel.still ? 1 : 1 - exp(-passed / 0.09))
                if abs(target - shape.shown) < 0.0005 { shape.shown = target }
                if card.phase == .arrived, shape.shown > 0.995 { shape.shown = 1; full = true }
            }
            waits = !closing && !full && (shape.shown != target || card.phase == .arrived)
        }
        if shape != face.shape { face.shape = shape }
        if full, !closing { celebrate() }
        return !moves.isEmpty || waits
    }

    // MARK: Pulling it up puts it away, as on the phone

    private func pull(_ y: Double) {
        guard !closing else { return }
        moves[\.pulled] = nil
        face.shape.pulled = y < 0 ? y : 14 * tanh(y / 90)
        panel?.step(0)
    }

    /// The speed is in points per second, upwards.
    private func release(_ speed: Double) {
        guard !closing else { return }
        let pulled = face.shape.pulled
        if pulled < 0, speed > 300 || pulled < -32 && speed > -150 { leave() } else { move(\.pulled, to: 0, 0.4, opening) }
    }
}

final class CardFace: ObservableObject {
    static let wide = 400.0, low = 100.0, more = 34.0, area = CGSize(width: 400, height: 210)

    /// The numbers that everything is drawn with.
    struct Shape: Equatable {
        /// How much of the file is there, how far it has opened to show what to do with it, and how far it is pulled.
        var shown = 0.0, grown = 0.0, pulled = 0.0
        /// How well everything on it can be seen, and where its top is.
        private(set) var seen = 0.0, top = 0.0

        /// Gives the drop its size, and goes where it is.
        mutating func lie(on d: inout Drop) {
            (d.high, d.corner, d.pulled) = (high / 2, corner, pulled)
            (seen, top) = (d.words, d.deep - high / 2)
        }
        private var high: Double { CardFace.low + CardFace.more * grown }
        var frame: CGRect { CGRect(x: 0, y: top, width: CardFace.wide, height: high) }
        var corner: Double { CardFace.low / 2 + (28 - CardFace.low / 2) * Shape.part(grown) }
        var bar: Double { 1 - Shape.part(grown * 2.5) }
        var buttons: Double { Shape.part(grown, 0.35, 0.5) }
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
    private let raised = Color(red: 0.2, green: 0.2, blue: 0.21)

    var body: some View {
        let outline = RoundedRectangle(cornerRadius: shape.corner, style: .circular).inset(by: 1)
        ZStack(alignment: .topLeading) {
            if shape.seen == 1 { Color.black } // as black as the drop under it; so the clicks are for the card
            inside
        }
        .frame(width: CardFace.wide, height: shape.frame.height, alignment: .topLeading)
        .clipShape(outline)
        .contentShape(outline)
        .gesture(DragGesture(minimumDistance: 6, coordinateSpace: .global)
            .onChanged { face.pull($0.translation.height) }
            .onEnded { face.release(-$0.velocity.height) })
        .opacity(shape.seen)
        .offset(y: shape.top)
        .frame(width: CardFace.area.width, height: CardFace.area.height, alignment: .top)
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
