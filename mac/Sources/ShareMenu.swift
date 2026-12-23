import AppKit

/// Relay's place in the Mac's Share menu, next to AirDrop. macOS finds it by itself but leaves it switched off until the
/// user wants it.
enum ShareMenu {
    private static let id = "dev.clipbridge.mac.share"
    /// False only when macOS knows Relay's part of the Share menu and it is switched off.
    private(set) static var isOn = true

    /// Looks again in the background; `done` runs on the main thread.
    static func refresh(_ done: @escaping () -> Void = {}) {
        run(["-m", "-i", id]) { answer in
            // “+” is on and “-” is off, both chosen by the user. Without a mark nobody has chosen yet.
            isOn = !answer.contains(id) || answer.trimmingCharacters(in: .whitespaces).hasPrefix("+")
            done()
        }
    }

    /// Does what ticking Relay under “Edit Extensions…” does, and opens that page if it did not work.
    static func turnOn(_ done: @escaping () -> Void = {}) {
        run(["-e", "use", "-i", id]) { _ in
            refresh {
                if !isOn, let page = URL(string: "x-apple.systempreferences:com.apple.ExtensionsPreferences?extensionPointIdentifier=com.apple.share-services") {
                    NSWorkspace.shared.open(page)
                }
                log.notice("in the Share menu: \(isOn)")
                done()
            }
        }
    }

    private static func run(_ arguments: [String], _ done: @escaping (String) -> Void) {
        DispatchQueue.global(qos: .userInitiated).async {
            let p = Process(), out = Pipe()
            p.executableURL = URL(fileURLWithPath: "/usr/bin/pluginkit")
            p.arguments = arguments
            p.standardOutput = out
            p.standardError = FileHandle.nullDevice
            var answer = ""
            if (try? p.run()) != nil {
                answer = String(decoding: out.fileHandleForReading.readDataToEndOfFile(), as: UTF8.self)
                p.waitUntilExit()
            }
            DispatchQueue.main.async { done(answer) }
        }
    }
}
