import SwiftUI

/// The colours, icons and buttons of Relay's own windows: those of the Android and the Windows app (windows/ui/ui.html).
extension Color {
    init(light: UInt32, dark: UInt32) {
        self.init(nsColor: NSColor(name: nil) { look in
            let v = look.bestMatch(from: [.aqua, .darkAqua]) == .darkAqua ? dark : light
            return NSColor(srgbRed: CGFloat(v >> 16) / 255, green: CGFloat(v >> 8 & 255) / 255, blue: CGFloat(v & 255) / 255, alpha: 1)
        })
    }

    static let page = Color(light: 0xEDEDF6, dark: 0x17191F)
    static let card = Color(light: 0xFAF8FE, dark: 0x292C34)
    static let title = Color(light: 0x30323A, dark: 0xE4E5F0)
    static let summary = Color(light: 0x5D5F68, dark: 0xA9AAB5)
    static let main = Color(light: 0x4C5E8B, dark: 0xB8C6EE)
    static let onMain = Color(light: 0xF9F8FF, dark: 0x323F60)
    static let second = Color(light: 0xDCE2F9, dark: 0x353B4D)
    static let onSecond = Color(light: 0x4B5164, dark: 0xB8BFD5)
    static let track = Color(light: 0xE1E2ED, dark: 0x23262E)
    static let outline = Color(light: 0x787A84, dark: 0x73757F)
}

/// Google Sans Flex, the font of the Android and the Windows app. macOS's own steps in for letters it doesn't have.
extension Font {
    private static let faces: (latin: [NSFontDescriptor], more: [NSFontDescriptor]) = {
        func load(_ name: String) -> [NSFontDescriptor] {
            guard let url = Bundle.main.url(forResource: name, withExtension: "woff2") else { return [] }
            CTFontManagerRegisterFontsForURL(url as CFURL, .process, nil)
            return CTFontManagerCreateFontDescriptorsFromURL(url as CFURL) as? [NSFontDescriptor] ?? []
        }
        return (load("font-latin"), load("font-latin-ext"))
    }()

    static func relay(_ size: CGFloat, _ weight: Font.Weight = .regular) -> Font {
        let face = weight == .medium ? "-Medium" : weight == .semibold ? "-SemiBold" : "-Regular"
        func find(_ all: [NSFontDescriptor]) -> NSFontDescriptor? { all.first { $0.postscriptName?.hasSuffix(face) == true } }
        guard let latin = find(faces.latin), let font = NSFont(descriptor: latin.addingAttributes([.cascadeList: [find(faces.more)].compactMap { $0 }]), size: size)
        else { return .system(size: size, weight: weight) }
        return Font(font)
    }
}

/// A round picture's colours, the same in light and dark.
enum Hue {
    case blue, green, orange, cyan, violet, yellow
    var colors: (Color, Color) {
        switch self {
        case .blue: (Color(light: 0xA1C9FF, dark: 0xA1C9FF), Color(light: 0x04409F, dark: 0x04409F))
        case .green: (Color(light: 0x80DA88, dark: 0x80DA88), Color(light: 0x00522C, dark: 0x00522C))
        case .orange: (Color(light: 0xFFB683, dark: 0xFFB683), Color(light: 0x753403, dark: 0x753403))
        case .cyan: (Color(light: 0x67D4FF, dark: 0x67D4FF), Color(light: 0x004D68, dark: 0x004D68))
        case .violet: (Color(light: 0xC3C0FF, dark: 0xC3C0FF), Color(light: 0x3A2F9E, dark: 0x3A2F9E))
        case .yellow: (Color(light: 0xF5D060, dark: 0xF5D060), Color(light: 0x5A4300, dark: 0x5A4300))
        }
    }
}

/// The Android app's own pictures (android/res/drawable): lines, then filled parts.
enum Icon: String {
    case phone, pictures, ring, files, sending, folder, nearby, start, shield, forget, add, help, check, close, share

    private static let body = "M8.6,3h6.8a2.2,2.2 0 0 1 2.2,2.2v13.6a2.2,2.2 0 0 1 -2.2,2.2H8.6a2.2,2.2 0 0 1 -2.2,-2.2V5.2a2.2,2.2 0 0 1 2.2,-2.2z"
    private static let round = "M3.5,12a8.5,8.5 0 1 1 17,0a8.5,8.5 0 1 1 -17,0z"

    private var paths: (lines: String, filled: String) {
        switch self {
        case .phone: (Icon.body, "M10.95,6.2a1.05,1.05 0 1 1 2.1,0a1.05,1.05 0 1 1 -2.1,0z")
        case .pictures: (Icon.body + "M9.8,10V8.2h1.8M14.2,14v1.8h-1.8", "")
        case .ring: ("M9.6,3.6h4.8a1.8,1.8 0 0 1 1.8,1.8v13.2a1.8,1.8 0 0 1 -1.8,1.8H9.6a1.8,1.8 0 0 1 -1.8,-1.8V5.4a1.8,1.8 0 0 1 1.8,-1.8zM4.4,9.2v5.6M19.6,9.2v5.6", "")
        case .files: ("M12,4v10.6M7.4,10.2l4.6,4.6l4.6,-4.6M5,19.4h14", "")
        case .sending: ("M12,15V4.4M7.4,8.8l4.6,-4.6l4.6,4.6M5,19.4h14", "")
        case .folder: ("M5.4,5.4h4.2l2.2,2.4h6.8a2,2 0 0 1 2,2v7.4a2,2 0 0 1 -2,2H5.4a2,2 0 0 1 -2,-2V7.4a2,2 0 0 1 2,-2z", "")
        case .nearby: ("M8.7,15.3a4.7,4.7 0 1 1 6.6,0M5.9,18.1a8.6,8.6 0 1 1 12.2,0", "M10.3,12a1.7,1.7 0 1 1 3.4,0a1.7,1.7 0 1 1 -3.4,0z")
        case .start: ("M6.6,5h10.8a1.8,1.8 0 0 1 1.8,1.8V15.2H4.8V6.8a1.8,1.8 0 0 1 1.8,-1.8zM2.8,18.9h18.4", "")
        case .shield: ("M12,3.6l6.8,2.6v5.2c0,4.2 -2.8,7.3 -6.8,9c-4,-1.7 -6.8,-4.8 -6.8,-9V6.2zM9.2,12l2,2l3.6,-3.8", "")
        case .forget: (Icon.round + "M9.2,9.2l5.6,5.6M14.8,9.2l-5.6,5.6", "")
        case .add: ("M12,5.2v13.6M5.2,12h13.6", "")
        case .help: (Icon.round + "M9.7,9.8a2.4,2.4 0 1 1 3.6,2.1c-0.9,0.5 -1.3,0.9 -1.3,1.8", "M10.95,16.4a1.05,1.05 0 1 1 2.1,0a1.05,1.05 0 1 1 -2.1,0z")
        case .check: ("M5.2,12.6l4.4,4.4l9.2,-9.6", "")
        case .close: ("M6.8,6.8l10.4,10.4M17.2,6.8l-10.4,10.4", "")
        case .share: ("M12,14V3.8M8.2,7.4l3.8,-3.8l3.8,3.8M8,10.4H6.8a1.8,1.8 0 0 0 -1.8,1.8v6a1.8,1.8 0 0 0 1.8,1.8h10.4a1.8,1.8 0 0 0 1.8,-1.8v-6a1.8,1.8 0 0 0 -1.8,-1.8H16", "")
        }
    }

    private static var drawn: [Icon: NSImage] = [:]
    var image: NSImage {
        if let image = Icon.drawn[self] { return image }
        let svg = #"<svg xmlns="http://www.w3.org/2000/svg" width="24" height="24" viewBox="0 0 24 24"><path d="\#(paths.lines)" fill="none" stroke="black" stroke-width="\#(self == .check || self == .close ? 2.2 : 1.8)" stroke-linecap="round" stroke-linejoin="round"/>\#(paths.filled.isEmpty ? "" : #"<path d="\#(paths.filled)" fill="black"/>"#)</svg>"#
        let image = NSImage(data: Data(svg.utf8)) ?? NSImage()
        image.isTemplate = true
        Icon.drawn[self] = image
        return image
    }
}

struct IconView: View {
    let icon: Icon
    var size: CGFloat = 22
    var body: some View { Image(nsImage: icon.image).resizable().frame(width: size, height: size).accessibilityHidden(true) }
}

struct RoundIcon: View {
    let icon: Icon, hue: Hue
    var size: CGFloat = 36
    /// Other colours than those of its hue.
    var colors: (Color, Color)?
    var body: some View {
        let (ground, ink) = colors ?? hue.colors
        IconView(icon: icon, size: size * 0.58).foregroundStyle(ink).frame(width: size, height: size).background(ground, in: Circle())
    }
}

/// A switch with a check mark when on and a cross when off. The tile or row around it is what one clicks.
struct SwitchPicture: View {
    let on: Bool
    var body: some View {
        Capsule().fill(on ? Color.main : .outline)
            .overlay(Capsule().fill(on ? Color.main : .track).padding(2))
            .frame(width: 44, height: 27)
            .overlay(alignment: on ? .trailing : .leading) {
                IconView(icon: on ? .check : .close, size: 13).foregroundStyle(on ? Color.main : .track)
                    .frame(width: 19, height: 19).background(on ? Color.onMain : .outline, in: Circle()).padding(4)
            }
            .animation(.spring(duration: 0.3, bounce: 0.25), value: on)
            .accessibilityHidden(true)
    }
}

/// Hovering and pressing tint, and pressing tightens the corners.
struct TileStyle: ButtonStyle {
    var corners = RectangleCornerRadii(topLeading: 22, bottomLeading: 22, bottomTrailing: 22, topTrailing: 22)
    var ground = Color.card
    func makeBody(configuration: Configuration) -> some View { Tile(configuration: configuration, corners: corners, ground: ground) }

    private struct Tile: View {
        let configuration: Configuration, corners: RectangleCornerRadii, ground: Color
        @State private var over = false
        @Environment(\.isEnabled) private var enabled
        var body: some View {
            let shape = UnevenRoundedRectangle(cornerRadii: configuration.isPressed ? tight : corners, style: .continuous)
            configuration.label
                .background { shape.fill(ground).overlay(shape.fill(Color.title.opacity(!enabled ? 0 : configuration.isPressed ? 0.12 : over ? 0.05 : 0))) }
                .contentShape(shape)
                .onHover { over = $0 }
                .animation(.easeOut(duration: 0.18), value: configuration.isPressed)
                .animation(.easeOut(duration: 0.15), value: over)
        }
        private var tight: RectangleCornerRadii {
            func t(_ r: CGFloat) -> CGFloat { r > 14 ? 14 : r }
            return .init(topLeading: t(corners.topLeading), bottomLeading: t(corners.bottomLeading), bottomTrailing: t(corners.bottomTrailing), topTrailing: t(corners.topTrailing))
        }
    }
}

struct PillStyle: ButtonStyle {
    var strong = false
    func makeBody(configuration: Configuration) -> some View {
        configuration.label.font(.relay(16, .medium)).padding(.horizontal, 22).frame(minHeight: 40)
            .foregroundStyle(strong ? Color.onMain : .onSecond)
            .background(strong ? Color.main : .second, in: Capsule()).contentShape(Capsule())
            .opacity(configuration.isPressed ? 0.75 : 1)
    }
}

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
