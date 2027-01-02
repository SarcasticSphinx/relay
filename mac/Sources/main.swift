import AppKit
import os
import ServiceManagement
import SwiftUI

final class PairingModel: ObservableObject {
    enum Phase { case waiting, compare(String), confirming, done }
    @Published var phase = Phase.waiting
    var answer: (Bool) -> Void = { _ in }
    var close: () -> Void = {}
    var showGuide: () -> Void = {}
    /// What is left to do once the phone is paired.
    @Published var inShareMenu = true
    @Published var clipboardAllowed = true
    var addToShareMenu: () -> Void = {}
    var allowClipboard: () -> Void = {}
}

struct PairingView: View {
    @ObservedObject var model: PairingModel
    @State private var bounced = false

    var body: some View {
        VStack(spacing: 10) {
            switch model.phase {
            case .waiting:
                phone
                title("Looking for your phone")
                about("Open Relay on it and follow its steps.")
                ProgressView().controlSize(.small).padding(.top, 6)
                Button("How to Connect") { model.showGuide() }.padding(.top, 8)
            case .compare(let code):
                title("Same code on your phone?")
                Text(code.prefix(3) + " " + code.suffix(3)).font(.system(size: 44, weight: .medium)).monospacedDigit().textSelection(.enabled)
                about("Confirm on both.")
                HStack(spacing: 8) {
                    Button("No") { model.answer(false) }
                    Button("Yes, It Matches") { model.answer(true) }.buttonStyle(.borderedProminent).keyboardShortcut(.defaultAction)
                }.padding(.top, 8)
            case .confirming:
                phone
                title("Now confirm on your phone")
                ProgressView().controlSize(.small).padding(.top, 6)
            case .done:
                Image(systemName: "checkmark.circle.fill").font(.system(size: 48)).foregroundStyle(.green).symbolEffect(.bounce, value: bounced).onAppear { bounced = true }.accessibilityHidden(true)
                title("Connected")
                about("Copy on one, paste on the other.\nRelay’s icon is in the menu bar.")
                if !model.clipboardAllowed { Button("Always Allow the Clipboard…") { model.allowClipboard() } }
                if !model.inShareMenu { Button("Add Relay to the Share Menu") { model.addToShareMenu() } }
                Button("Done") { model.close() }.buttonStyle(.borderedProminent).keyboardShortcut(.defaultAction)
            }
        }
        .buttonBorderShape(.capsule).controlSize(.large)
        .multilineTextAlignment(.center)
        .fixedSize(horizontal: false, vertical: true)
        .padding(EdgeInsets(top: 8, leading: 28, bottom: 24, trailing: 28))
        .appearing(step)
        .frame(width: 400, height: 320)
    }

    private var step: Int {
        switch model.phase { case .waiting: 0; case .compare: 1; case .confirming: 2; case .done: 3 }
    }
    private var phone: some View { Image(systemName: "smartphone").symbolRenderingMode(.monochrome).font(.system(size: 44, weight: .light)).foregroundStyle(.tint).padding(.bottom, 4).accessibilityHidden(true) }
    private func title(_ words: String) -> some View { Text(words).font(.title2.weight(.semibold)) }
    private func about(_ words: String) -> some View { Text(words).foregroundStyle(.secondary) }
}

extension View {
    /// What a window says next glides in. The old words are gone at once, so the two never lie over each other.
    func appearing(_ step: Int) -> some View { modifier(Appearing(step: step, shown: step)) }
}

private struct Appearing: ViewModifier {
    let step: Int
    @State var shown: Int
    @Environment(\.accessibilityReduceMotion) private var still
    func body(content: Content) -> some View {
        content
            .opacity(shown == step ? 1 : 0).offset(y: shown == step || still ? 0 : 8)
            .onChange(of: step) { withAnimation(.easeOut(duration: 0.25)) { shown = step } }
    }
}

/// Lengths and states only, never the copied text.
let log = Logger(subsystem: "dev.clipbridge.mac", category: "sync")

/// The pairing key, readable only by this user account. The folder keeps the app's first name so existing pairings stay valid.
enum KeyFile {
    static let url = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        .appendingPathComponent("ClipBridge/pairing.key")
    static func load() -> Data? { (try? Data(contentsOf: url)).flatMap { $0.count == 32 ? $0 : nil } }
    static func save(_ key: Data?) {
        let fm = FileManager.default
        try? fm.removeItem(at: url)
        guard let key else { return }
        try? fm.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true,
                                attributes: [.posixPermissions: 0o700])
        fm.createFile(atPath: url.path, contents: key, attributes: [.posixPermissions: 0o600])
    }
}

final class AppController: NSObject, NSApplicationDelegate, NSWindowDelegate, NSMenuDelegate, LinkHost {
    private let files = FileSharing()
    private let dropTarget = DropTarget()
    private let nearby = NearbyPhones()
    private let sender = Sender()
    private let cards = Cards()
    private lazy var cardPanel = CardPanel(cards)
    private let bluetooth = Bluetooth()
    private let clipboard = Clipboard()
    private let keyless = Keyless(KeylessPacks(KeyFile.url.deletingLastPathComponent().appendingPathComponent("keyless")), lists: Bundle.main.resourceURL!.appendingPathComponent("keyless"))
    private let note = KeylessNote()
    private var typing = (at: Date.distantPast, may: false)
    private lazy var keylessLook = KeylessLook(statusItem.button)
    private let screenshots = Screenshots()
    private var screenshotsRefused = false
    private let beacon = Beacon()
    private lazy var link = Link(host: self)
    private let model = PairingModel()
    private var window: NSWindow?
    private var guideWindow: NSWindow?
    private var statusItem: NSStatusItem!
    private var pairingTimer: Timer?
    private var needsPairingAgain = false
    private var phone: (battery: Int, charging: Bool, ringing: Bool)?

    var pairingKey: Data? = KeyFile.load() {
        didSet {
            KeyFile.save(pairingKey)
            clipboard.enabled = pairingKey != nil
            UserDefaults.standard.removeObject(forKey: "phoneName")
            nearby.announce(as: deviceName, pairedWith: pairingKey)
        }
    }

    func applicationDidFinishLaunching(_ notification: Notification) {
        statusItem = NSStatusBar.system.statusItem(withLength: NSStatusItem.squareLength)
        statusItem.button?.target = self
        statusItem.button?.action = #selector(iconClicked)
        statusItem.button?.sendAction(on: [.leftMouseUp, .rightMouseUp])
        NSApp.mainMenu = shortcuts

        startKeyless()
        bluetooth.onReady = { [weak self] in self?.connected() }
        bluetooth.onMessage = { [weak self] in self?.link.onMessage($0) }
        bluetooth.onDisconnected = { [weak self] in self?.link.disconnected(); self?.files.disconnected() }
        bluetooth.onRoom = { [weak self] in _ = self?.link.sendMore() }
        files.send = { [weak self] type, body in self?.link.sendFileMessage(type, body) ?? false }
        files.phoneName = { [weak self] in self?.savedPhoneName ?? "your phone" }
        sender.ownPhone = { [weak self] in
            guard let self, let key = self.pairingKey else { return nil }
            return (self.savedPhoneName, key, self.link.secure)
        }
        sender.sendToOwnPhone = { [weak self] in self?.files.send($0) }
        _ = cardPanel
        beacon.alone = { [weak self] in self?.nearby.hold($0) }
        nearby.cards = cards
        files.onArriving = { [cards] in cards.start($0, $1, $2) }
        files.onMoved = { [cards] in cards.move($0, $1, $2, lost: $3) }
        files.onSaved = { [cards] in cards.arrived($0, $1, [$2]) }
        files.onFailed = { [cards] in if let problem = $1 { cards.fail($0, problem) } else { cards.drop($0) } }
        sender.follow = { [cards] in cards.follow($0) }
        sender.macName = { [weak self] in self?.deviceName ?? "Mac" }
        sender.tell = { [weak self] in self?.tell($0) }
        dropTarget.onDrop = { [weak self] in self?.sender.send($0) }
        dropTarget.attach(to: statusItem)
        NSApp.servicesProvider = self
        NSUpdateDynamicServices()
        ShareMenu.refresh()
        bluetooth.onPowerChanged = { [weak self] in self?.stateChanged() }
        clipboard.onCopy = { [weak self] text in
            log.notice("copied on Mac: \(text.count) characters")
            self?.link.localCopy(text)
        }
        clipboard.onPicture = { [weak self] picture in
            log.notice("picture copied on Mac: \(picture.count / 1024) KB")
            self?.link.localPicture(picture)
        }
        screenshots.onPicture = { [weak self] picture in
            guard let self, self.pairingKey != nil else { return }
            log.notice("new screenshot: \(picture.count / 1024) KB")
            self.link.localPicture(picture)
        }
        screenshots.onRefused = { [weak self] in
            guard let self else { return }
            log.notice("macOS doesn't let Relay see the folder with screenshots")
            self.clipboard.pictures = false
            // Not for the first time: macOS won't ask again, so only its settings help.
            if self.screenshotsRefused { NSWorkspace.shared.open(URL(string: "x-apple.systempreferences:com.apple.preference.security?Privacy_FilesAndFolders")!) }
            self.screenshotsRefused = true
            self.home.refresh()
        }
        screenshots.watch(clipboard.pictures)
        clipboard.enabled = pairingKey != nil
        clipboard.start()
        bluetooth.start()
        NSWorkspace.shared.notificationCenter.addObserver(forName: NSWorkspace.didWakeNotification, object: nil,
                                                          queue: .main) { [weak self] _ in self?.bluetooth.scan() }
        stateChanged()
        nearby.announce(as: deviceName, pairedWith: pairingKey)
        keepLoginItem()
        if pairingKey == nil { showPairing() }
    }

    /// Files from the Share menu.
    func application(_ application: NSApplication, open urls: [URL]) {
        log.notice("files from the Share menu: \(urls.count)")
        sender.send(urls)
    }

    func applicationWillTerminate(_ notification: Notification) { files.quit() }

    /// Opening the app again from Applications or Spotlight: carry on pairing if that is under way, otherwise show the panel.
    func applicationShouldHandleReopen(_ sender: NSApplication, hasVisibleWindows: Bool) -> Bool {
        if pairing { showPairing() } else { showHome() }
        return false
    }

    private var pairing: Bool { window != nil }

    private func connected() {
        log.notice("Bluetooth connected, paired: \(self.pairingKey != nil)")
        if pairing { tryPairing() } else { link.startSession() }
        stateChanged()
    }

    // MARK: Pairing window

    /// What the “Connected” screen still offers. Also checked when the user comes back from System Settings.
    private func updateRemaining() {
        model.clipboardAllowed = clipboard.alwaysAllowed
        ShareMenu.refresh { [weak self] in self?.model.inShareMenu = ShareMenu.isOn }
    }

    func applicationDidBecomeActive(_ notification: Notification) {
        if pairing { updateRemaining() }
        home.refresh()
    }

    private func showPairing() {
        if window == nil {
            let w = NSWindow(contentRect: .zero, styleMask: [.titled, .closable], backing: .buffered, defer: false)
            w.title = "Pair with phone"
            w.titleVisibility = .hidden
            w.titlebarAppearsTransparent = true
            w.contentView = NSHostingView(rootView: PairingView(model: model))
            w.isReleasedWhenClosed = false
            w.setContentSize(NSSize(width: 400, height: 320))
            w.toCorner()
            w.delegate = self
            window = w
        }
        switch model.phase {
        case .compare, .confirming: break
        default: model.phase = .waiting
        }
        model.showGuide = { [weak self] in self?.showGuide() }
        model.addToShareMenu = { [weak self] in self?.addToShareMenu() }
        model.allowClipboard = { [weak self] in self?.openClipboardSettings() }
        updateRemaining()
        model.close = { [weak self] in self?.window?.close() }
        model.answer = { [weak self] matches in
            self?.model.phase = matches ? .confirming : .waiting
            self?.link.confirmPairing(matches: matches)
        }
        bluetooth.welcomeAll()
        pairingTimer?.invalidate()
        pairingTimer = Timer.scheduledTimer(withTimeInterval: 4, repeats: true) { [weak self] _ in self?.tryPairing() }
        tryPairing()
        NSApp.activate()
        window?.makeKeyAndOrderFront(nil)
    }

    private func showGuide() {
        if guideWindow == nil {
            let w = NSWindow(contentRect: .zero, styleMask: [.titled, .closable, .resizable], backing: .buffered, defer: false)
            w.title = "How to connect"
            w.contentView = NSHostingView(rootView: GuideView())
            w.isReleasedWhenClosed = false
            w.setContentSize(NSSize(width: 640, height: 640))
            w.contentMinSize = NSSize(width: 560, height: 320)
            guideWindow = w
        }
        if let guideWindow, !guideWindow.isVisible, !guideWindow.isMiniaturized { guideWindow.toCorner() }
        NSApp.activate()
        guideWindow?.makeKeyAndOrderFront(nil)
    }

    private func tryPairing() {
        if case .waiting = model.phase, pairing, bluetooth.ready { link.startPairing() }
    }

    func windowWillClose(_ notification: Notification) {
        pairingTimer?.invalidate()
        window = nil
        if case .compare = model.phase { link.confirmPairing(matches: false) }
        if case .confirming = model.phase {} else { model.phase = .waiting }
        if !link.secure, bluetooth.ready { link.startSession() }
    }

    // MARK: LinkHost

    func send(_ message: Data) { bluetooth.send(message) }
    func applyClip(_ text: String) {
        clipboard.write(text)
        log.notice("copy from phone: \(text.count) characters")
    }

    func onFileMessage(_ type: UInt8, _ body: Data) { files.onMessage(type, body) }

    func applyPicture(_ picture: Data) {
        clipboard.write(picture: picture)
        log.notice("picture from phone: \(picture.count / 1024) KB")
    }

    func pictureDelivered(bytes: Int, seconds: Double) {
        log.notice("picture delivered: \(bytes / 1024) KB in \(Int(seconds * 1000)) ms")
    }

    func applyCode(_ code: String) {
        clipboard.write(code, secret: true)
        log.notice("login code from phone")
    }

    /// As in System Settings, without the “(2)” macOS adds when another device had the same name.
    var deviceName: String {
        (Host.current().localizedName ?? "Mac").replacingOccurrences(of: #" \(\d+\)$"#, with: "", options: .regularExpression)
    }

    func phoneName(_ name: String) {
        if name != savedPhoneName { UserDefaults.standard.set(name, forKey: "phoneName") }
        stateChanged()
    }

    /// Kept so it also shows while the phone is away.
    private var savedPhoneName: String { UserDefaults.standard.string(forKey: "phoneName") ?? "your phone" }

    func beFindable(_ on: Bool) { beacon.set(on) }

    func phoneStatus(battery: Int, charging: Bool, ringing: Bool) {
        phone = (battery, charging, ringing)
        log.notice("phone battery \(battery)%, charging: \(charging), ringing: \(ringing)")
        home.refresh()
    }

    func showCode(_ code: String) {
        log.notice("pairing code shown")
        model.phase = .compare(code)
        NSApp.activate()
        window?.orderFrontRegardless()
    }

    func pairingEnded(success: Bool) {
        log.notice("pairing ended, success: \(success)")
        model.phase = success ? .done : .waiting
        if success {
            needsPairingAgain = false
            try? SMAppService.mainApp.register()
        }
    }

    func phoneNotReady() {
        if pairing, case .waiting = model.phase { return }
        needsPairingAgain = !pairing
        if pairing || link.awaitingPhone { retrySession(after: pairing ? 2 : 30) } else { leave() }
    }

    func authenticationFailed() {
        needsPairingAgain = true
        leave()
    }

    /// Someone else's phone nearby may have answered, and must not keep the Mac from its own one.
    private func leave() {
        DispatchQueue.main.async { [weak self] in // the message is still being read
            guard let self, !self.link.secure, !self.pairing else { return }
            self.bluetooth.leave()
        }
    }

    private func retrySession(after seconds: Double) {
        DispatchQueue.main.asyncAfter(deadline: .now() + seconds) { [weak self] in
            guard let self, !self.link.secure, self.bluetooth.ready else { return }
            if self.pairing, case .waiting = self.model.phase { return }
            self.link.startSession()
        }
    }

    func stateChanged() {
        if link.secure { needsPairingAgain = false; log.notice("secure connection ready") } else { phone = nil }
        if !keylessLook.isIcon { statusItem.button?.image = Logo.menuBar }
        statusItem.button?.setAccessibilityLabel("Relay: \(status)")
        statusItem.button?.appearsDisabled = !link.secure
        statusItem.button?.toolTip = status
        home.refresh()
        sender.refresh()
    }

    private var status: String {
        if let problem = bluetooth.problem { return problem }
        if link.secure { return "Connected to \(savedPhoneName)" }
        if pairingKey == nil { return "Not paired" }
        return needsPairingAgain ? "\(savedPhoneName.capitalizedFirst) needs pairing again" : "\(savedPhoneName.capitalizedFirst) isn’t nearby"
    }

    // MARK: The panel and the icon

    private lazy var home: HomePanel = {
        let home = HomePanel(under: statusItem.button) { [weak self] in self?.state ?? .init() }
        home.model.act = { [weak self] in self?.act($0) }
        return home
    }()

    private var state: HomeModel.Now {
        .init(paired: pairingKey != nil, connected: link.secure, ringing: phone?.ringing ?? false, charging: phone?.charging ?? false,
              name: savedPhoneName.capitalizedFirst, battery: link.secure ? phone?.battery : nil, trouble: bluetooth.problem, again: needsPairingAgain,
              sending: sender.activity, receiving: files.activity + nearby.activity,
              pictures: clipboard.pictures, picturesRefused: screenshotsRefused && !clipboard.pictures, nearby: nearby.isOn, login: SMAppService.mainApp.status == .enabled, remembers: nearby.remembersPhones,
              clipboardAllowed: clipboard.alwaysAllowed, inShareMenu: ShareMenu.isOn, keyless: keylessNow)
    }

    @objc private func showHome() {
        nearby.opened()
        ShareMenu.refresh { [weak self] in self?.home.refresh() }
        home.show()
    }

    private func act(_ action: HomeModel.Action) {
        // What opens something else is done with the panel.
        switch action {
        case .pair, .bluetooth, .downloads, .choose, .clipboard, .guide: home.close()
        default: break
        }
        switch action {
        case .pair: showPairing()
        case .bluetooth: NSWorkspace.shared.open(URL(string: "x-apple.systempreferences:com.apple.BluetoothSettings")!)
        case .ring: link.ring(!(phone?.ringing ?? false))
        case .downloads: NSWorkspace.shared.open(FileManager.default.urls(for: .downloadsDirectory, in: .userDomainMask)[0])
        case .choose: chooseFiles()
        case .stopSending: sender.cancelAll()
        case .stopReceiving: files.cancelReceiving(); nearby.cancelAll()
        case .clipboard: openClipboardSettings()
        case .shareMenu: addToShareMenu()
        case .pictures:
            clipboard.pictures.toggle()
            screenshots.watch(clipboard.pictures)
        case .nearby: nearby.isOn.toggle()
        case .login: toggleLogin()
        case .forget: nearby.forgetPhones()
        case .guide: showGuide()
        case .keyless(let what): act(what)
        case .quit: NSApp.terminate(nil)
        }
        home.refresh()
    }

    // MARK: Keyless

    private func startKeyless() {
        keyless.changed = { [weak self] in self?.keylessLook.listen($0 == .listening) }
        keyless.voice = { [weak self] in self?.keylessLook.hear($0) }
        keyless.says = { [note] in note.show($0, $1) }
        keyless.copy = { [clipboard] in clipboard.write($0) } // not to the phone
        keyless.packs.changed = { [weak self] in
            guard let self else { return }
            if !keyless.packs.fetching { keyless.refresh() }
            home.refresh()
        }
        keyless.refresh()
        let open = NSWorkspace.shared.runningApplications.filter { $0.activationPolicy == .regular }
        log.notice("Keyless may type in \(open.filter(Typist.allowed).count) of \(open.count) open apps, in any: \(Typist.anywhere)")
        if UserDefaults.standard.bool(forKey: Keyless.Wish.on) { keyless.packs.fetch() } // it may have been interrupted
    }

    private var keylessNow: KeylessHome.Now {
        let d = UserDefaults.standard, p = keyless.packs
        var n = KeylessHome.Now(on: d.bool(forKey: Keyless.Wish.on), ready: p.ready, failed: p.failed, percent: p.percent)
        n.needsMicrophone = KeylessMic.refused
        n.needsTyping = home.isOpen && n.on && !mayTypeSomewhere
        n.key = d.string(forKey: Keyless.Wish.key).flatMap(HoldKeyWatch.Key.init) ?? .rightOption
        n.speak = d.string(forKey: Keyless.Wish.speak) ?? "auto"
        n.roman = d.bool(forKey: Keyless.Wish.roman)
        n.sign = d.string(forKey: Keyless.Wish.sign) ?? "ch"
        n.spoken = d.object(forKey: Keyless.Wish.spoken) as? Bool ?? true
        n.brief = d.bool(forKey: Keyless.Wish.brief)
        n.near = d.object(forKey: Keyless.Wish.near) as? Bool ?? true
        n.learned = home.isOpen && n.ready ? keyless.words : []
        return n
    }

    /// Asked at most every few seconds, as the panel looks twice a second.
    private var mayTypeSomewhere: Bool {
        if -typing.at.timeIntervalSinceNow > 3 { typing = (Date(), Typist.allowedSomewhere) }
        return typing.may
    }

    private func act(_ action: KeylessHome.Action) {
        let d = UserDefaults.standard
        switch action {
        case .toggle:
            let on = !d.bool(forKey: Keyless.Wish.on)
            d.set(on, forKey: Keyless.Wish.on)
            keyless.refresh()
            guard on else { break }
            keyless.packs.fetch()
            KeylessMic.ask { [weak self] _ in self?.home.refresh() }
        case .again: keyless.packs.fetch()
        case .microphone:
            home.close()
            NSWorkspace.shared.open(URL(string: "x-apple.systempreferences:com.apple.preference.security?Privacy_Microphone")!)
        case .typing:
            home.close()
            Typist.ask() // so that Relay is in the list
            NSWorkspace.shared.open(URL(string: "x-apple.systempreferences:com.apple.preference.security?Privacy_Accessibility")!)
        case .remove: keyless.packs.remove()
        case .forget(let heard): keyless.forget(heard)
        case .wish(let name, let value):
            d.set(value, forKey: name)
            keyless.refresh()
        }
    }

    /// A click opens Relay, and another one closes it. With two fingers, or Control, there is only what every app in the menu bar has.
    @objc private func iconClicked() {
        let event = NSApp.currentEvent
        guard event?.type == .rightMouseUp || event?.modifierFlags.contains(.control) == true else { return home.isOpen ? home.close() : showHome() }
        home.close()
        let menu = NSMenu()
        menu.delegate = self
        menu.addItem(withTitle: "Open Relay", action: #selector(showHome), keyEquivalent: "").target = self
        menu.addItem(.separator())
        menu.addItem(withTitle: "Quit Relay", action: #selector(NSApplication.terminate), keyEquivalent: "q")
        statusItem.menu = menu // only while it is open, or a click would show it, too
        statusItem.button?.performClick(nil)
    }

    func menuDidClose(_ menu: NSMenu) { statusItem.menu = nil }

    /// Relay has no menus at the top of the screen, but the keys people know from there work in its windows.
    private var shortcuts: NSMenu {
        let all = NSMenu(), keys = NSMenu()
        all.addItem(withTitle: "Relay", action: nil, keyEquivalent: "").submenu = keys
        keys.addItem(withTitle: "Close", action: #selector(NSWindow.performClose), keyEquivalent: "w")
        keys.addItem(withTitle: "Minimize", action: #selector(NSWindow.performMiniaturize), keyEquivalent: "m")
        keys.addItem(withTitle: "Copy", action: #selector(NSText.copy(_:)), keyEquivalent: "c")
        keys.addItem(withTitle: "Quit Relay", action: #selector(NSApplication.terminate), keyEquivalent: "q")
        return all
    }

    private func addToShareMenu() {
        ShareMenu.turnOn { [weak self] in
            self?.model.inShareMenu = ShareMenu.isOn
            self?.home.refresh()
        }
    }

    private func chooseFiles() {
        let panel = NSOpenPanel()
        panel.allowsMultipleSelection = true
        panel.prompt = "Continue"
        panel.message = "Choose files to send"
        NSApp.activate()
        if panel.runModal() == .OK { sender.send(panel.urls) }
    }

    /// “Send with Relay” when right-clicking files in Finder.
    @objc func sendFiles(_ pasteboard: NSPasteboard, userData: String, error: AutoreleasingUnsafeMutablePointer<NSString>) {
        let urls = DropTarget.files(on: pasteboard)
        log.notice("files from Finder: \(urls.count)")
        sender.send(urls)
    }

    private func tell(_ problem: String) {
        let alert = NSAlert()
        alert.messageText = problem
        NSApp.activate()
        alert.runModal()
    }

    private func openClipboardSettings() {
        NSWorkspace.shared.open(URL(string: "x-apple.systempreferences:com.apple.preference.security?Privacy_Pasteboard")!)
    }

    /// The app moved when it was renamed, so “Open at login” is set up once more for the new place.
    private func keepLoginItem() {
        let service = SMAppService.mainApp
        log.notice("open at login: \(service.status == .enabled)")
        guard pairingKey != nil, !UserDefaults.standard.bool(forKey: "renamed") else { return }
        UserDefaults.standard.set(true, forKey: "renamed")
        if service.status != .enabled { try? service.register() }
        log.notice("open at login after rename: \(service.status == .enabled)")
    }

    private func toggleLogin() {
        let app = SMAppService.mainApp
        if app.status == .enabled { try? app.unregister() } else { try? app.register() }
    }
}

let app = NSApplication.shared
let controller = AppController()
app.delegate = controller
app.setActivationPolicy(.accessory)
app.run()
