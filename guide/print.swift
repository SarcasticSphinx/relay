// Prints an HTML page to an A4 PDF with macOS's own web engine: print in.html out.pdf
import AppKit
import WebKit
final class Printer: NSObject, NSApplicationDelegate, WKNavigationDelegate {
  let from = URL(fileURLWithPath: CommandLine.arguments[1]), to = URL(fileURLWithPath: CommandLine.arguments[2])
  var web: WKWebView!, window: NSWindow!
  func applicationDidFinishLaunching(_ n: Notification) {
    web = WKWebView(frame: NSRect(x: 0, y: 0, width: 595, height: 842))
    window = NSWindow(contentRect: web.frame, styleMask: .borderless, backing: .buffered, defer: false)
    window.contentView = web; web.navigationDelegate = self
    web.loadFileURL(from, allowingReadAccessTo: from.deletingLastPathComponent())
    DispatchQueue.main.asyncAfter(deadline: .now() + 25) { print("took too long"); exit(1) }
  }
  func webView(_ w: WKWebView, didFinish n: WKNavigation!) {
    let i = NSPrintInfo(); i.paperSize = NSSize(width: 595.28, height: 841.89)
    i.topMargin = 45; i.bottomMargin = 45; i.leftMargin = 48; i.rightMargin = 48
    i.isHorizontallyCentered = false; i.isVerticallyCentered = false
    i.jobDisposition = .save; i.dictionary()[NSPrintInfo.AttributeKey.jobSavingURL] = to
    let op = web.printOperation(with: i); op.showsPrintPanel = false; op.showsProgressPanel = false
    op.view?.frame = web.bounds
    op.runModal(for: window, delegate: self, didRun: #selector(done(_:ok:info:)), contextInfo: nil)
  }
  @objc func done(_ op: NSPrintOperation, ok: Bool, info: UnsafeMutableRawPointer?) { exit(ok ? 0 : 1) }
}
let app = NSApplication.shared, p = Printer(); app.setActivationPolicy(.prohibited); app.delegate = p; app.run()
