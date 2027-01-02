import AppKit
// Types into a text view of its own that no one sees, so that nothing on the Mac is touched.
var bad = 0
func check(_ n: String, _ ok: Bool) { print(ok ? "PASS" : "FAIL", n); if !ok { bad += 1 } }
let app = NSApplication.shared
app.setActivationPolicy(.prohibited)
let w = NSWindow(contentRect: NSRect(x: 0, y: 0, width: 300, height: 200), styleMask: .titled, backing: .buffered, defer: true), v = NSTextView(frame: w.contentView!.bounds)
v.isAutomaticQuoteSubstitutionEnabled = false; v.isAutomaticTextReplacementEnabled = false; v.isAutomaticSpellingCorrectionEnabled = false
w.contentView!.addSubview(v); w.makeFirstResponder(v)
for s in ["Ami kalke Dhaka jabo, don't worry.", "আমি কালকে ঢাকায় যাব, ক্ষমতা ও শ্রদ্ধা নিয়ে কথা বলব।", "Mixed মিটিংটা 👨‍👩‍👧 kalke at 5:30 — ok?", "a"] {
    v.string = ""
    Typist.type(s) { if let e = NSEvent(cgEvent: $0), e.type == .keyDown { v.keyDown(with: e) } }
    check("typed whole: \(s.prefix(18))", Array(v.string.utf16) == Array(s.utf16)); if v.string != s { print("   ", v.string) }
}
// A full stop that doesn't belong there after all, as the sentence goes on.
do {
    v.string = "আমি জানি। "; v.setSelectedRange(NSRange(location: v.string.utf16.count, length: 0)); var all: [CGEvent] = []
    Typist.back(2) { all.append($0); if let e = NSEvent(cgEvent: $0), e.type == .keyDown { v.keyDown(with: e) } }
    check("takes back a space and a full stop", v.string == "আমি জানি"); if v.string != "আমি জানি" { print("   ", v.string) }
    check("with keys that are its own, and not part of a shortcut", all.count == 4 && all.allSatisfy { $0.getIntegerValueField(.eventSourceUserData) == Typist.sign && $0.flags.isDisjoint(with: [.maskCommand, .maskAlternate, .maskShift, .maskControl]) })
    Typist.back(0) { _ in check("and nothing if there is nothing", false) }
}
check("no Return and no control signs", Typist.plain("rm -rf\n\u{3}x\r") == "rm -rf x")
check("pieces fit", Typist.pieces(String(repeating: "ক্ষ", count: 40)).allSatisfy { $0.count <= 20 })
var h = HoldKey()
check("held: starts at once", h.key(down: true, others: false, at: 1) == .start); check("held: stops when let go", h.key(down: false, others: false, at: 3) == .stop)
check("press: starts", h.key(down: true, others: false, at: 5) == .start); check("press: goes on", h.key(down: false, others: false, at: 5.1) == nil && h.listening)
check("typing meanwhile is fine", h.other(escape: false) == nil); check("second press", h.key(down: true, others: false, at: 9) == nil); check("second press stops", h.key(down: false, others: false, at: 9.1) == .stop && !h.listening)
_ = h.key(down: true, others: false, at: 11); check("part of a shortcut: forgotten", h.other(escape: false) == .forget); check("and letting go does nothing", h.key(down: false, others: false, at: 12) == nil)
_ = h.key(down: true, others: false, at: 13); _ = h.key(down: false, others: false, at: 13.1); check("Escape forgets", h.other(escape: true) == .forget)
check("with other keys held it is a shortcut", h.key(down: true, others: true, at: 20) == nil && !h.listening)
// Voices, as far as the filter knows them: how loud they are, in decibels, and for how long.
func sound(_ parts: [(Float, Double)]) -> [Float] { parts.flatMap { db, s in (0..<Int(s * 16000)).map { sin(Float($0) * 0.3) * pow(10, db / 20) * 1.414 } } }
func filter(_ x: [Float], usual: Float?, only: Bool = true) -> (out: [Float], near: Float, louder: Float) { var n = KeylessNear(usual: usual, only: only), o: [Float] = []; for i in stride(from: 0, to: x.count, by: 777) { o += n.hear(Array(x[i..<min(i + 777, x.count)])) }; o += n.finish(); return (o, n.near, 20 * log10(n.louder)) }
/// Whether some or all of it was left as it was; else there is only the noise of the room.
func heard(_ x: [Float], _ y: [Float], _ from: Double, _ to: Double) -> Bool { stride(from: Int(from * 16000), to: Int(to * 16000), by: 320).contains { let r = $0..<min($0 + 320, x.count); return x[r] == y[r] } }
func same(_ x: [Float], _ y: [Float], _ from: Double, _ to: Double) -> Bool { let r = Int(from * 16000)..<Int(to * 16000); return x[r] == y[r] }
func loud(_ x: [Float], _ from: Double, _ to: Double) -> Float { let p = x[Int(from * 16000)..<Int(to * 16000)]; return 10 * log10(p.reduce(0) { $0 + $1 * $1 } / Float(p.count)) }
let both = sound([(-70, 1), (-40, 2), (-70, 0.5), (-18, 2), (-70, 0.5), (-40, 2), (-70, 0.5), (-26, 1), (-70, 0.5), (-40, 1)])
for usual in [nil, -18, -10, -30] as [Float?] {
    let r = filter(both, usual: usual), name = usual.map { "usually \(Int($0))" } ?? "first time"
    check("\(name): nothing of the length is lost", r.out.count == both.count)
    check("\(name): the user is heard, softer too", same(both, r.out, 3.5, 5.5) && same(both, r.out, 8.5, 9.5))
    check("\(name): and then louder by the Bangla pack", abs(r.louder - (usual == nil ? 0 : 8)) < 2)
    check("\(name): a quieter voice in a pause is not", !heard(both, r.out, 6, 8)); check("\(name): only the room is left there", abs(loud(r.out, 6, 8) + 70) < 2)
    if usual == -18 { check("nor before the first word", !heard(both, r.out, 1, 3)) }
    check("\(name): remembers how loud", abs(r.near + 18) < 2)
    check("\(name): all voices are heard if the user wants that", same(both, filter(both, usual: usual, only: false).out, 1, 11))
}
for s in [0.01, 1.5, 9] { let x = sound([(-45, s)]), r = filter(x, usual: -18); check("someone who only whispers is heard, \(s) s", r.out == x); check("a whisper louder", s < 1 || abs(r.louder - 35) < 2) }
for db in [-8, -75] as [Float] { check("not less loud than it was, and not without end", filter(sound([(db, 2)]), usual: db).louder.rounded() == (db == -8 ? 0 : 45)) }
for usual in [nil, -18] as [Float?] { let x = [Float](repeating: 0, count: 50000); check("silence stays silence", filter(x, usual: usual).out.elementsEqual(x) { abs($0 - $1) < 1e-5 }) }
check("where the room makes no noise there is none", loud(filter(sound([(-150, 1), (-18, 1), (-150, 1), (-40, 1), (-150, 1)]), usual: -18).out, 3.1, 3.9) < -80)
// Words begin and end softly. What is as soft after a pause is somebody else's.
for soft in [[(-70, 1), (-18, 1), (-42, 0.45), (-70, 1)], [(-70, 1), (-42, 0.45), (-18, 1), (-70, 1)]] as [[(Float, Double)]] { let x = sound(soft); check("words that begin or end softly stay whole", same(x, filter(x, usual: -18).out, 1, 2.45)) }
for (soft, at) in [([(-70, 1), (-18, 1), (-70, 0.35), (-42, 0.45), (-70, 1)], 2.42), ([(-70, 1), (-42, 0.45), (-70, 0.35), (-18, 1), (-70, 1)], 1)] as [([(Float, Double)], Double)] { let x = sound(soft); check("not with a pause in between", !heard(x, filter(x, usual: -18).out, at, at + 0.38)) }
// As loud as the user gets while they think, a voice before their first word is somebody else's.
let soft = sound([(-31, 2), (-70, 0.3), (-18, 2), (-31, 1.5), (-18, 1), (-70, 0.3), (-35, 2)]), kept = filter(soft, usual: -18).out
check("another voice before the first word is not heard", !heard(soft, kept, 0, 1.9)); check("the user, softer in between, is", same(soft, kept, 2.3, 6.8))
check("another voice after the last word is not", !heard(soft, kept, 7.2, 9))
exit(bad == 0 ? 0 : 1)
