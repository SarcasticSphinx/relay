import AppKit

/// Lets files be dropped on the menu bar icon.
final class DropTarget: NSObject, NSWindowDelegate, NSDraggingDestination {
    var onDrop: ([URL]) -> Void = { _ in }
    private weak var button: NSStatusBarButton?

    /// The icon has a small window of its own, which passes drags on to its delegate.
    func attach(to item: NSStatusItem) {
        button = item.button
        item.button?.window?.registerForDraggedTypes([.fileURL])
        item.button?.window?.delegate = self
    }

    static func files(on pasteboard: NSPasteboard) -> [URL] {
        pasteboard.readObjects(forClasses: [NSURL.self], options: [.urlReadingFileURLsOnly: true]) as? [URL] ?? []
    }

    func draggingEntered(_ sender: NSDraggingInfo) -> NSDragOperation {
        button?.highlight(true)
        return .copy
    }

    func draggingExited(_ sender: NSDraggingInfo?) { button?.highlight(false) }
    func draggingEnded(_ sender: NSDraggingInfo) { button?.highlight(false) }

    func performDragOperation(_ sender: NSDraggingInfo) -> Bool {
        let urls = DropTarget.files(on: sender.draggingPasteboard)
        DispatchQueue.main.async { self.onDrop(urls) }
        return !urls.isEmpty
    }
}
