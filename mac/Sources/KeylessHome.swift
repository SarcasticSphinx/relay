import SwiftUI

/// Keyless in Relay's panel: its switch, what it still needs, and everything else behind one button.
struct KeylessHome: View {
    struct Now: Equatable {
        var on = false, ready = false, failed = false, percent = 0
        /// What the user still has to allow.
        var needsMicrophone = false, needsTyping = false
        var key = HoldKeyWatch.Key.rightOption, speak = "auto", roman = false, sign = "ch", spoken = true, brief = false, near = true
        /// What was heard, and how the user writes it.
        var learned: [[String]] = []
    }
    enum Action { case toggle, again, microphone, typing, remove, forget(String), wish(String, Any) }

    let now: Now, act: (Action) -> Void

    var body: some View {
        HStack {
            icon("mic")
            VStack(alignment: .leading, spacing: 1) {
                Text("Keyless")
                Text(says).font(.subheadline).foregroundStyle(.secondary).monospacedDigit().lineLimit(1)
            }
            Spacer()
            if now.on || now.ready { options }
            Toggle("Keyless", isOn: Binding(get: { now.on }, set: { if $0 != now.on { act(.toggle) } })).labelsHidden().toggleStyle(.switch).controlSize(.mini)
                .accessibilityHint(says)
        }
        if now.on, now.failed { needs("Language pack didn’t arrive", "Check your internet", "arrow.down.circle", "Try Again", .again) }
        if now.on, now.needsMicrophone { needs("Allow the microphone", "So Keyless can hear you", "mic.slash", "Allow…", .microphone) }
        else if now.on, now.needsTyping { needs("Choose apps to type in", "Until then, paste with ⌘V", "keyboard", "Choose…", .typing) }
    }

    private var says: String {
        if !now.on { return "Speak instead of typing" }
        if !now.ready { return now.failed ? "Not ready" : "Getting ready, \(now.percent)%" }
        return "Hold \(now.key.name) and speak"
    }

    private var options: some View {
        Menu {
            pick("Key", Keyless.Wish.key, now.key.rawValue, HoldKeyWatch.Key.allCases.map { ($0.rawValue, $0.name.capitalizedFirst) })
            pick("Language", Keyless.Wish.speak, now.speak, [("auto", "Bangla and English"), ("bn", "Bangla"), ("en", "English")])
            if now.speak != "en" {
                Divider()
                check("Bangla in English Letters", Keyless.Wish.roman, now.roman)
                if now.roman {
                    pick("Spelling", Keyless.Wish.sign, now.sign, [("ch", "korchi, hocche, accha"), ("s", "korsi, hosse, assa"), ("c", "korci, hocce, acca")])
                    check("Everyday Words: hoise, bolse", Keyless.Wish.spoken, now.spoken)
                    check("Short Words: amr, onk, vlo", Keyless.Wish.brief, now.brief)
                }
            }
            Divider()
            check("Ignore Quieter Voices", Keyless.Wish.near, now.near)
            Button("Choose Apps to Type In…") { act(.typing) }
            if !now.learned.isEmpty {
                Menu("Forget a Learned Word") { ForEach(now.learned, id: \.self) { w in Button("\(w[0]) → \(w[1])") { act(.forget(w[0])) } } }
            }
            if !now.on { Divider(); Button("Remove Language Pack") { act(.remove) } }
        } label: { Image(systemName: "slider.horizontal.3") }
            .menuStyle(.button).menuIndicator(.hidden).buttonStyle(Round()).fixedSize().help("Keyless options").accessibilityLabel("Keyless options")
    }

    private func pick(_ title: String, _ wish: String, _ now: String, _ all: [(String, String)]) -> some View {
        Picker(title, selection: Binding(get: { now }, set: { act(.wish(wish, $0)) })) { ForEach(all, id: \.0) { Text($0.1).tag($0.0) } }.pickerStyle(.menu)
    }
    private func check(_ title: String, _ wish: String, _ on: Bool) -> some View { Toggle(title, isOn: Binding(get: { on }, set: { act(.wish(wish, $0)) })) }

    private func needs(_ title: String, _ about: String, _ picture: String, _ button: String, _ action: Action) -> some View {
        HStack {
            icon(picture)
            VStack(alignment: .leading, spacing: 1) { Text(title); Text(about).font(.subheadline).foregroundStyle(.secondary) }
            Spacer()
            Button(button) { act(action) }.buttonBorderShape(.capsule)
        }
    }
    private func icon(_ name: String) -> some View { Image(systemName: name).symbolRenderingMode(.monochrome).font(.system(size: 16)).foregroundStyle(.tint).frame(width: 24).accessibilityHidden(true) }
}

extension HoldKeyWatch.Key { var name: String { switch self { case .rightOption: "right Option"; case .rightCommand: "right Command"; case .globe: "fn" } } }
