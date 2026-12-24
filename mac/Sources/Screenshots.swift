import AppKit
import UniformTypeIdentifiers

/// Notices new screenshots in the folder where macOS saves them. Only a file that macOS marked as a screenshot is ever opened.
final class Screenshots: NSObject {
    /// A new one, already made smaller.
    var onPicture: (Data) -> Void = { _ in }
    /// macOS doesn't let Relay see the folder.
    var onRefused: () -> Void = {}
    private(set) var on = false

    private static let place = "location"
    private let settings: UserDefaults?
    private var source: DispatchSourceFileSystemObject?
    private let work = DispatchQueue(label: "screenshots", qos: .utility)
    /// When the newest one that is known was made. Used only on `work`.
    private var newest = Date.distantFuture

    init(settings: UserDefaults? = UserDefaults(suiteName: "com.apple.screencapture")) {
        self.settings = settings
        super.init()
        settings?.addObserver(self, forKeyPath: Screenshots.place, context: nil)
    }

    deinit { settings?.removeObserver(self, forKeyPath: Screenshots.place) }

    /// The user chose another folder for screenshots.
    override func observeValue(forKeyPath keyPath: String?, of object: Any?, change: [NSKeyValueChangeKey: Any]?, context: UnsafeMutableRawPointer?) {
        DispatchQueue.main.async { if self.on { self.start() } }
    }

    private var folder: URL {
        if let path = settings?.string(forKey: Screenshots.place) {
            let url = URL(fileURLWithPath: (path as NSString).expandingTildeInPath, isDirectory: true)
            if (try? url.resourceValues(forKeys: [.isDirectoryKey]))?.isDirectory == true { return url }
        }
        return FileManager.default.urls(for: .desktopDirectory, in: .userDomainMask)[0]
    }

    func watch(_ wanted: Bool) {
        guard wanted != on else { return }
        on = wanted
        if on { start() } else { stop() }
    }

    private func stop() {
        source?.cancel()
        source = nil
    }

    private func start() {
        stop()
        let folder = folder
        work.async {
            self.newest = Date()
            // The first look makes macOS ask the user, and waits for the answer.
            let allowed = (try? FileManager.default.contentsOfDirectory(atPath: folder.path)) != nil
            let file = allowed ? open(folder.path, O_EVTONLY) : -1
            DispatchQueue.main.async {
                guard file >= 0 else {
                    if self.on { self.on = false; self.onRefused() }
                    return
                }
                guard self.on, self.source == nil else { close(file); return }
                let s = DispatchSource.makeFileSystemObjectSource(fileDescriptor: file, eventMask: .write, queue: self.work)
                s.setEventHandler { [weak self] in
                    // The second look is for a file that wasn't finished at the first.
                    for wait in [0.3, 1.5] { self?.work.asyncAfter(deadline: .now() + wait) { self?.look(in: folder) } }
                }
                s.setCancelHandler { close(file) }
                self.source = s
                s.resume()
            }
        }
    }

    private func look(in folder: URL) {
        let keys: Set<URLResourceKey> = [.creationDateKey, .contentTypeKey]
        let all = (try? FileManager.default.contentsOfDirectory(at: folder, includingPropertiesForKeys: Array(keys), options: .skipsHiddenFiles)) ?? []
        var found: (url: URL, made: Date)?
        for url in all {
            guard let about = try? url.resourceValues(forKeys: keys), let made = about.creationDate, made > found?.made ?? newest,
                  about.contentType?.conforms(to: .image) == true,
                  getxattr(url.path, "com.apple.metadata:kMDItemIsScreenCapture", nil, 0, 0, 0) > 0 else { continue }
            found = (url, made)
        }
        guard let found, let data = try? Data(contentsOf: found.url), let small = Pictures.shrink(data) else { return }
        newest = found.made
        DispatchQueue.main.async { if self.on { self.onPicture(small) } }
    }
}
