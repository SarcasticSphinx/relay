import SwiftUI

/// The guide's pictures and steps, from guide/scenes.txt and guide/steps.txt.
enum Guide {
    struct Step: Identifiable { let id: Int, scene, title, text: String }

    static let steps: [Step] = lines("steps").filter { $0.hasPrefix("mac|") }.enumerated().map { i, line in
        let p = line.components(separatedBy: "|")
        return Step(id: i + 1, scene: p[1], title: p[2], text: p[3])
    }

    static let scenes: [String: [[String]]] = {
        var all: [String: [[String]]] = [:], current = ""
        for line in lines("scenes") {
            let w = line.components(separatedBy: " ")
            if w[0].isEmpty || w[0] == "#" { continue }
            if w[0] == "def" || w[0] == "scene" { current = w[1]; all[current] = [] } else { all[current]?.append(w) }
        }
        return all
    }()

    private static func lines(_ file: String) -> [String] {
        guard let url = Bundle.main.url(forResource: file, withExtension: "txt"),
              let text = try? String(contentsOf: url, encoding: .utf8) else { return [] }
        return text.components(separatedBy: "\n")
    }
}

struct SceneView: View {
    let name: String
    @Environment(\.colorScheme) private var scheme

    var body: some View {
        Canvas { context, size in
            var c = context
            c.scaleBy(x: size.width / 320, y: size.width / 320)
            draw(Guide.scenes[name] ?? [], in: c)
        }
        .aspectRatio(320 / 180, contentMode: .fit)
        .accessibilityHidden(true) // the step's words say the same
    }

    private func draw(_ shapes: [[String]], in c: GraphicsContext) {
        for w in shapes {
            func n(_ i: Int) -> Double { Double(w[i]) ?? 0 }
            func box() -> Path { Path(roundedRect: CGRect(x: n(1), y: n(2), width: n(3), height: n(4)), cornerRadius: n(5)) }
            func pen(_ width: Double) -> StrokeStyle { StrokeStyle(lineWidth: width, lineCap: .round, lineJoin: .round) }
            switch w[0] {
            case "rect": c.fill(box(), with: .color(color(w[6])))
            case "ring": c.stroke(box(), with: .color(color(w[7])), style: pen(n(6)))
            case "dot": c.fill(Path(ellipseIn: CGRect(x: n(1) - n(3), y: n(2) - n(3), width: 2 * n(3), height: 2 * n(3))), with: .color(color(w[4])))
            case "line":
                var p = Path()
                p.addLines(stride(from: 3, to: w.count, by: 2).map { CGPoint(x: n($0), y: n($0 + 1)) })
                c.stroke(p, with: .color(color(w[2])), style: pen(n(1)))
            case "text", "left":
                c.draw(Text(w[5...].joined(separator: " ")).font(.relay(n(3), .semibold)).foregroundColor(color(w[4])),
                       at: CGPoint(x: n(1), y: n(2)), anchor: w[0] == "text" ? .center : .leading)
            case "use":
                var inner = c
                inner.translateBy(x: n(2), y: n(3))
                inner.scaleBy(x: n(4), y: n(4))
                draw(Guide.scenes[w[1]] ?? [], in: inner)
            default: break
            }
        }
    }

    private func color(_ name: String) -> Color {
        let dark = scheme == .dark
        func pick(_ light: UInt32, _ night: UInt32) -> Color {
            let v = dark ? night : light
            return Color(red: Double(v >> 16) / 255, green: Double(v >> 8 & 255) / 255, blue: Double(v & 255) / 255)
        }
        switch name {
        case "frame": return pick(0x787A84, 0x8E909A)
        case "screen": return pick(0xFAF8FE, 0x1E1F25)
        case "bar": return pick(0xDFE3F2, 0x3A3F50)
        case "ink": return pick(0x1B1C22, 0xE4E2E9)
        case "soft": return pick(0xB9BFD3, 0x646A7D)
        case "primary": return pick(0x3F5FB0, 0xB4C5FF)
        case "onprimary": return pick(0xFFFFFF, 0x12275F)
        case "brand": return pick(0x1F5EFF, 0x1F5EFF)
        case "trail": return pick(0xBCCFFF, 0xBCCFFF)
        case "trailend": return pick(0x749BFF, 0x749BFF)
        case "mark": return pick(0xE8710A, 0xFF9A4D)
        default: return .white
        }
    }
}

struct GuideView: View {
    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 12) {
                ForEach(Guide.steps) { step in
                    HStack(spacing: 20) {
                        SceneView(name: step.scene).frame(width: 224)
                        VStack(alignment: .leading, spacing: 6) {
                            Text("\(step.id). \(step.title)").font(.relay(16, .medium)).accessibilityAddTraits(.isHeader)
                            Text(step.text).font(.relay(14)).foregroundStyle(Color.summary).fixedSize(horizontal: false, vertical: true)
                        }
                        Spacer(minLength: 0)
                    }
                    .padding(16)
                    .background(Color.card, in: RoundedRectangle(cornerRadius: 24, style: .continuous))
                }
            }
            .padding(20)
        }
        .background(Color.page)
    }
}
