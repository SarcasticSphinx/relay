import AppKit
import Carbon.HIToolbox

/// Types into the app in front, as a keyboard would. macOS allows that for the apps the user chose for Relay, or for all of them.
enum Typist {
    /// On every key press of its own.
    static let sign: Int64 = 0x52454c4159
    /// Since macOS 27.3 it can be asked about a single app; before, there is only all or nothing.
    private static let single: String? = dlsym(UnsafeMutableRawPointer(bitPattern: -2), "kAXTrustedCheckOptionTargetBundleIdentifier").map { $0.assumingMemoryBound(to: CFString.self).pointee as String }
    /// Also true when the user chose only some apps, so it says nothing about the one in front.
    static var anywhere: Bool { AXIsProcessTrusted() }
    static func allowed(in app: NSRunningApplication?) -> Bool {
        guard let single else { return anywhere }
        guard let id = app?.bundleIdentifier else { return false }
        return AXIsProcessTrustedWithOptions([single: id] as CFDictionary)
    }
    /// Whether the user has chosen any of the apps that are open.
    static var allowedSomewhere: Bool { anywhere || single != nil && NSWorkspace.shared.runningApplications.contains { $0.activationPolicy == .regular && allowed(in: $0) } }
    /// macOS asks by itself, once.
    static func ask() { AXIsProcessTrustedWithOptions([kAXTrustedCheckOptionPrompt.takeUnretainedValue() as String: true] as CFDictionary) }
    /// A password field is in use, or a terminal that is set to keep its keys to itself.
    static var secret: Bool { IsSecureEventInputEnabled() }

    /// The text in pieces that fit into one key press, none of them cut inside a letter.
    static func pieces(_ text: String) -> [[UInt16]] {
        var all: [[UInt16]] = [], now: [UInt16] = []
        for c in text {
            let u = Array(String(c).utf16)
            if now.count + u.count > 20, !now.isEmpty { all.append(now); now = [] }
            now += u
        }
        return now.isEmpty ? all : all + [now]
    }

    /// Never a Return: in a chat it would send the message, and in a terminal run it.
    static func plain(_ text: String) -> String {
        String(String.UnicodeScalarView(text.replacingOccurrences(of: "\n", with: " ").unicodeScalars.filter { $0.properties.generalCategory != .control }))
    }

    static func type(_ text: String, post: (CGEvent) -> Void) { for p in pieces(plain(text)) { press(0, p, post) } }
    static func type(_ text: String, into app: NSRunningApplication?) { type(text, post: way(app)) }

    /// Takes away so many letters before the cursor.
    static func back(_ letters: Int, post: (CGEvent) -> Void) { for _ in 0..<letters { press(CGKeyCode(kVK_Delete), [0x7f], post) } }
    static func back(_ letters: Int, in app: NSRunningApplication?) { back(letters, post: way(app)) }

    /// Presses a key that gives these signs, whatever language the keyboard is set to.
    private static func press(_ key: CGKeyCode, _ signs: [UInt16], _ post: (CGEvent) -> Void) {
        let source = CGEventSource(stateID: .privateState)
        for down in [true, false] {
            guard let e = CGEvent(keyboardEventSource: source, virtualKey: key, keyDown: down) else { return }
            e.setIntegerValueField(.eventSourceUserData, value: sign)
            e.flags = [] // the shortcut may still be held down
            e.keyboardSetUnicodeString(stringLength: signs.count, unicodeString: signs)
            post(e)
        }
    }

    private static func way(_ app: NSRunningApplication?) -> (CGEvent) -> Void {
        if anywhere { return { $0.post(tap: .cgSessionEventTap) } }
        return { if let app { $0.postToPid(app.processIdentifier) } }
    }

    // MARK: The field

    private static func focused() -> AXUIElement? {
        guard let app = NSWorkspace.shared.frontmostApplication, allowed(in: app) else { return nil }
        let all = anywhere ? AXUIElementCreateSystemWide() : AXUIElementCreateApplication(app.processIdentifier)
        AXUIElementSetMessagingTimeout(all, 0.3)
        var e: CFTypeRef?
        guard AXUIElementCopyAttributeValue(all, kAXFocusedUIElementAttribute as CFString, &e) == .success, let e, CFGetTypeID(e) == AXUIElementGetTypeID() else { return nil }
        AXUIElementSetMessagingTimeout(e as! AXUIElement, 0.3)
        return (e as! AXUIElement)
    }

    /// Web pages, and the many apps that are made like one, tell about their fields only once somebody has asked what they are, as Voice Control does.
    static func wake(_ app: NSRunningApplication?) {
        guard let app, allowed(in: app) else { return }
        DispatchQueue.global(qos: .userInitiated).async {
            let e = AXUIElementCreateApplication(app.processIdentifier)
            var v: CFTypeRef?
            AXUIElementSetMessagingTimeout(e, 1)
            // The app itself first and then the page in it, as each of them tells only when it is asked.
            for a in [kAXRoleAttribute, kAXFocusedUIElementAttribute] { AXUIElementCopyAttributeValue(e, a as CFString, &v) }
        }
    }

    enum Place { case field, nowhere, unclear }

    /// Whether there is a field to type into. Some apps don't tell, and web pages not always.
    static func place() -> Place {
        guard let e = focused() else { return .unclear }
        if caret(e) != nil { return .field }
        var v: CFTypeRef?
        guard AXUIElementCopyAttributeValue(e, kAXRoleAttribute as CFString, &v) == .success, let role = v as? String else { return .unclear }
        if [kAXTextFieldRole, kAXTextAreaRole, kAXComboBoxRole].contains(role) { return .field }
        return ["AXWebArea", kAXGroupRole, kAXUnknownRole].contains(role) ? .unclear : .nowhere
    }

    private static func caret(_ e: AXUIElement) -> Int? {
        var v: CFTypeRef?, r = CFRange()
        guard AXUIElementCopyAttributeValue(e, kAXSelectedTextRangeAttribute as CFString, &v) == .success, let v, CFGetTypeID(v) == AXValueGetTypeID(), AXValueGetValue(v as! AXValue, .cfRange, &r) else { return nil }
        return r.location
    }

    /// What is in the field around the cursor, at most 2000 letters to each side; nil where an app doesn't tell.
    static func around() -> (text: String, caret: Int, all: Int)? {
        guard let e = focused(), let at = caret(e) else { return nil }
        var v: CFTypeRef?
        guard AXUIElementCopyAttributeValue(e, kAXValueAttribute as CFString, &v) == .success, let all = v as? NSString, at <= all.length else { return nil }
        let from = max(0, at - 2000), to = min(all.length, at + 2000)
        return (all.substring(with: NSRange(location: from, length: to - from)), at - from, all.length)
    }
}
