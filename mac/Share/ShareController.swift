import AppKit
import UniformTypeIdentifiers

/// “Relay” in the Mac's Share menu. It shows nothing: it opens the files with Relay, which sends them. macOS runs it in a
/// sandbox, where it can read only what the user is sharing.
@objc(ShareController)
final class ShareController: NSViewController {
    override func loadView() { view = NSView(frame: NSRect(x: 0, y: 0, width: 1, height: 1)) }

    override func beginRequest(with context: NSExtensionContext) {
        super.beginRequest(with: context)
        let items = context.inputItems.compactMap { $0 as? NSExtensionItem }.flatMap { $0.attachments ?? [] }
        Task { @MainActor in
            ShareController.removeOldCopies()
            var urls: [URL] = []
            for item in items {
                if let url = await ShareController.file(item) { urls.append(url) }
            }
            do {
                guard !urls.isEmpty else { throw CocoaError(.fileReadUnknown) }
                // …/Relay.app/Contents/PlugIns/Share.appex
                let app = Bundle.main.bundleURL.deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
                let how = NSWorkspace.OpenConfiguration()
                how.activates = false
                _ = try await NSWorkspace.shared.open(urls, withApplicationAt: app, configuration: how)
                context.completeRequest(returningItems: nil)
            } catch {
                NSLog("Relay could not share: %@", error.localizedDescription)
                context.cancelRequest(withError: error)
            }
        }
    }

    /// The file itself, or a copy of something that is not a file yet, such as a picture from Photos.
    private static func file(_ item: NSItemProvider) async -> URL? {
        if item.hasItemConformingToTypeIdentifier(UTType.fileURL.identifier) {
            let url: URL? = await withCheckedContinuation { done in
                _ = item.loadObject(ofClass: URL.self) { url, _ in done.resume(returning: url) }
            }
            if let url, url.isFileURL { return url }
        }
        guard let type = item.registeredTypeIdentifiers.first(where: { UTType($0)?.conforms(to: .data) == true }) else { return nil }
        return await withCheckedContinuation { done in
            _ = item.loadFileRepresentation(forTypeIdentifier: type) { url, _ in
                // The original disappears when this block ends.
                let folder = copies.appendingPathComponent(UUID().uuidString)
                let copy = url.map { folder.appendingPathComponent($0.lastPathComponent) }
                do {
                    try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
                    if let url, let copy { try FileManager.default.copyItem(at: url, to: copy) }
                    done.resume(returning: copy)
                } catch { done.resume(returning: nil) }
            }
        }
    }

    private static let copies = FileManager.default.temporaryDirectory.appendingPathComponent("Shared")

    private static func removeOldCopies() {
        let files = FileManager.default
        for old in (try? files.contentsOfDirectory(at: copies, includingPropertiesForKeys: [.creationDateKey])) ?? [] {
            let made = try? old.resourceValues(forKeys: [.creationDateKey]).creationDate
            if (made ?? .distantPast).timeIntervalSinceNow < -86400 { try? files.removeItem(at: old) }
        }
    }
}
