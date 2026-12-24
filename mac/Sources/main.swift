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

    var body: some View {
        VStack(spacing: 16) {
            switch model.phase {
            case .waiting:
                ProgressView()
                Text("Looking for your phone").font(.title2.bold())
                Text("Open Relay on your phone, follow its steps, and keep it open nearby.")
                Button("How to connect…") { model.showGuide() }
            case .compare(let code):
                Text("Does your phone show this code?").font(.title2.bold())
                Text(code.prefix(3) + " " + code.suffix(3)).font(.system(size: 44, weight: .semibold, design: .monospaced))
                Text("If it matches, confirm here and on your phone.")
                HStack {
                    Button("It’s different") { model.answer(false) }
                    Button("It matches") { model.answer(true) }.keyboardShortcut(.defaultAction)
                }
            case .confirming:
                ProgressView()
                Text("Now confirm on your phone").font(.title2.bold())
            case .done:
                Image(systemName: "checkmark.circle.fill").font(.system(size: 44)).foregroundStyle(.green)
                Text("Connected").font(.title2.bold())
                Text("Copy on one device and paste on the other. You don’t need to open Relay again.")
                if !model.clipboardAllowed {
                    Button("Always allow the clipboard…") { model.allowClipboard() }
                }
                if !model.inShareMenu {
                    Button("Add Relay to the Share menu") { model.addToShareMenu() }
                }
                Button("Done") { model.close() }.keyboardShortcut(.defaultAction)
            }
        }
        .multilineTextAlignment(.center)
        .fixedSize(horizontal: false, vertical: true)
        .padding(28)
        .frame(width: 400, height: 300)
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
    private let bluetooth = Bluetooth()
    private let clipboard = Clipboard()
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
        let menu = NSMenu()
        menu.delegate = self
        statusItem.menu = menu

        bluetooth.onReady = { [weak self] in self?.connected() }
        bluetooth.onMessage = { [weak self] in self?.link.onMessage($0) }
        bluetooth.onDisconnected = { [weak self] in self?.link.disconnected(); self?.files.disconnected() }
        bluetooth.onRoom = { [weak self] in if self?.link.sendMore() == false { self?.files.sendMore() } }
        files.send = { [weak self] type, body in self?.link.sendFileMessage(type, body) ?? false }
        files.phoneName = { [weak self] in self?.savedPhoneName ?? "your phone" }
        sender.ownPhone = { [weak self] in
            guard let self, let key = self.pairingKey else { return nil }
            return (self.savedPhoneName, key, self.link.secure)
        }
        sender.sendToOwnPhone = { [weak self] in self?.files.send($0) }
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

    /// Opening the app again from Applications or Spotlight: pair if needed, otherwise show the menu.
    func applicationWillTerminate(_ notification: Notification) { files.quit() }

    func applicationShouldHandleReopen(_ sender: NSApplication, hasVisibleWindows: Bool) -> Bool {
        if pairingKey == nil || pairing { showPairing() } else { statusItem.button?.performClick(nil) }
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

    func applicationDidBecomeActive(_ notification: Notification) { if pairing { updateRemaining() } }

    @objc private func showPairing() {
        if window == nil {
            let w = NSWindow(contentRect: .zero, styleMask: [.titled, .closable], backing: .buffered, defer: false)
            w.title = "Pair with phone"
            w.contentView = NSHostingView(rootView: PairingView(model: model))
            w.isReleasedWhenClosed = false
            w.setContentSize(NSSize(width: 400, height: 300))
            w.center()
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
        pairingTimer?.invalidate()
        pairingTimer = Timer.scheduledTimer(withTimeInterval: 4, repeats: true) { [weak self] _ in self?.tryPairing() }
        tryPairing()
        NSApp.activate()
        window?.makeKeyAndOrderFront(nil)
    }

    @objc private func showGuide() {
        if guideWindow == nil {
            let w = NSWindow(contentRect: .zero, styleMask: [.titled, .closable, .resizable], backing: .buffered, defer: false)
            w.title = "How to connect"
            w.contentView = NSHostingView(rootView: GuideView())
            w.isReleasedWhenClosed = false
            w.setContentSize(NSSize(width: 640, height: 640))
            w.contentMinSize = NSSize(width: 560, height: 320)
            w.center()
            guideWindow = w
        }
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
        if let menu = statusItem.menu, menuOpen { menuNeedsUpdate(menu) }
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
        retrySession(after: pairing ? 2 : 30)
    }

    func authenticationFailed() {
        needsPairingAgain = true
        retrySession(after: 30)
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
        statusItem.button?.image = Logo.menuBar
        statusItem.button?.setAccessibilityLabel("Relay: \(status)")
        statusItem.button?.appearsDisabled = !link.secure
        sender.refresh()
    }

    private var status: String {
        if let problem = bluetooth.problem { return problem }
        if link.secure { return "Connected to \(savedPhoneName)" }
        if pairingKey == nil { return "Not paired" }
        return needsPairingAgain ? "\(savedPhoneName.capitalizedFirst) needs pairing again" : "\(savedPhoneName.capitalizedFirst) isn’t nearby"
    }

    // MARK: Menu

    private var menuOpen = false
    func menuWillOpen(_ menu: NSMenu) { menuOpen = true; nearby.opened() }
    func menuDidClose(_ menu: NSMenu) { menuOpen = false; ShareMenu.refresh() }

    func menuNeedsUpdate(_ menu: NSMenu) {
        menu.removeAllItems()
        menu.addItem(withTitle: status, action: nil, keyEquivalent: "")
        if link.secure, let phone {
            menu.addItem(withTitle: "Battery: \(phone.battery)%\(phone.charging ? ", charging" : "")", action: nil, keyEquivalent: "")
            add(menu, phone.ringing ? "Stop ringing" : "Ring \(savedPhoneName)", #selector(toggleRing))
        }
        for line in sender.activity { menu.addItem(withTitle: line, action: nil, keyEquivalent: "") }
        if !sender.activity.isEmpty { add(menu, "Stop sending", #selector(cancelSending)) }
        for line in files.activity + nearby.activity { menu.addItem(withTitle: line, action: nil, keyEquivalent: "") }
        if !(files.activity + nearby.activity).isEmpty { add(menu, "Stop receiving", #selector(cancelReceiving)) }
        add(menu, "Send files…", #selector(chooseFiles))
        if !ShareMenu.isOn { add(menu, "Add to Share menu", #selector(addToShareMenu)) }
        if pairingKey != nil, !clipboard.alwaysAllowed {
            add(menu, "Allow clipboard access…", #selector(openClipboardSettings))
        }
        menu.addItem(.separator())
        add(menu, pairingKey == nil ? "Pair with phone…" : "Pair with a different phone…", #selector(showPairing))
        add(menu, "How to connect…", #selector(showGuide))
        menu.addItem(.separator())
        let receive = add(menu, "Receive from other phones", #selector(toggleNearby))
        receive.state = nearby.isOn ? .on : .off
        receive.toolTip = "Phones with Relay on your Wi-Fi can ask to send you files. Without shared Wi-Fi they can find this Mac for 10 minutes after you open this menu."
        if nearby.remembersPhones { add(menu, "Forget always accepted phones", #selector(forgetNearby)) }
        if pairingKey != nil {
            let pictures = add(menu, "Copy pictures to your phone", #selector(togglePictures))
            pictures.state = clipboard.pictures ? .on : .off
            pictures.toolTip = "Screenshots and pictures you copy here can then be pasted on your phone. Text always can."
        }
        let login = add(menu, "Open at login", #selector(toggleLogin))
        login.state = SMAppService.mainApp.status == .enabled ? .on : .off
        menu.addItem(.separator())
        menu.addItem(withTitle: "Quit Relay", action: #selector(NSApplication.terminate(_:)), keyEquivalent: "q")
    }

    @discardableResult
    private func add(_ menu: NSMenu, _ title: String, _ action: Selector) -> NSMenuItem {
        let item = NSMenuItem(title: title, action: action, keyEquivalent: "")
        item.target = self
        menu.addItem(item)
        return item
    }

    @objc private func addToShareMenu() { ShareMenu.turnOn { [weak self] in self?.model.inShareMenu = ShareMenu.isOn } }

    @objc private func cancelSending() { sender.cancelAll() }
    @objc private func cancelReceiving() { files.cancelReceiving(); nearby.cancelAll() }
    @objc private func toggleNearby() { nearby.isOn.toggle() }
    @objc private func togglePictures() { clipboard.pictures.toggle() }
    @objc private func forgetNearby() { nearby.forgetPhones() }

    @objc private func chooseFiles() {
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

    @objc private func toggleRing() { link.ring(!(phone?.ringing ?? false)) }

    @objc private func openClipboardSettings() {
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

    @objc private func toggleLogin() {
        let app = SMAppService.mainApp
        if app.status == .enabled { try? app.unregister() } else { try? app.register() }
    }
}

let app = NSApplication.shared
let controller = AppController()
app.delegate = controller
app.setActivationPolicy(.accessory)
app.run()
