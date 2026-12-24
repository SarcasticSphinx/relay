// Turns a page into a picture, at twice its size: swift store/snap.swift page.html picture.png
import WebKit
let app = NSApplication.shared; app.setActivationPolicy(.accessory)
final class D: NSObject, WKNavigationDelegate { func webView(_ v: WKWebView, didFinish n: WKNavigation!) {
  v.evaluateJavaScript("[document.body.scrollWidth, document.body.offsetHeight]") { r, _ in let a = r as! [Double]; v.frame.size = NSSize(width: a[0], height: a[1])
    DispatchQueue.main.asyncAfter(deadline: .now() + 0.4) { let c = WKSnapshotConfiguration(); c.snapshotWidth = NSNumber(value: a[0] * 2 / Double(NSScreen.main!.backingScaleFactor))
      v.takeSnapshot(with: c) { i, _ in try! NSBitmapImageRep(data: i!.tiffRepresentation!)!.representation(using: .png, properties: [:])!.write(to: URL(fileURLWithPath: CommandLine.arguments[2])); exit(0) } } } } }
let d = D(), v = WKWebView(frame: NSRect(x: 0, y: 0, width: 1300, height: 700)); v.navigationDelegate = d; v.setValue(false, forKey: "drawsBackground")
let u = URL(fileURLWithPath: CommandLine.arguments[1]); v.loadFileURL(u, allowingReadAccessTo: URL(fileURLWithPath: "/")); app.run()
