import Foundation

// The Mac's rules for what was heard have to give what the phone's give. rules.swift <lists> <lines> <what RulesTest.java wrote>
let a = CommandLine.arguments
func list(_ name: String) -> Data { KeylessLists.read(URL(fileURLWithPath: a[1]).appendingPathComponent(name + ".bin"))! }
let everyday = Set(String(decoding: list("everyday"), as: UTF8.self).components(separatedBy: "\n"))
let r = Roman(list: list("roman"), letters: list("letters"), english: list("english"))
let d = Details()
d.all = [("address", "House 7"), ("bank account", "12 34"), ("email", "sam@example.com"), ("name", "Samira Rahmatullah"), ("phone", "0123")]
let english = Words(list("words"))
var l = Learned(everyday), m = Marks(), e = Ends()
l.names.own = d.names
func lines(_ path: String) -> [String] { var x = try! String(contentsOfFile: path, encoding: .utf8).components(separatedBy: "\n"); if x.last == "" { x.removeLast() }; return x }
let said = lines(a[2]), phone = lines(a[3])
var wrong = 0, n = 0
func mix(_ s: String) -> Int { s.utf16.reduce(7) { ($0 * 31 + Int($1)) % 10007 } }
func fit(_ from: Learned.Said, _ until: Learned.Said, _ words: [String]) -> Double? {
    let h = mix(from.text + until.text + words.joined(separator: "\n"))
    return h % 13 == 0 ? nil : -Double(h % 120) / 10
}
let start = Date()
for (i, s) in said.enumerated() {
    r.sign = n % 3 == 0 ? "ch" : n % 3 == 1 ? "s" : "c"
    r.spoken = n % 5 != 0
    r.brief = n % 7 == 0
    if n % 50 == 0 { m = Marks(); e = Ends() }
    let clean = Slips.clean(s), behind = [nil, "", "।", ",", ".", "?"][(n + s.count16) % 6]
    var next = m.next(d.mark(clean))
    if next.isEmpty { e.skip() }
    if n % 7 == 3 {
        e.later(e.mark, n % 4 == 0 ? "?" : e.mark, behind)
        next = e.first(next)
    } else { e.know(behind) }
    let on = e.on, before = e.mark + (on ? "+" : ""), proper = Proper.text(next.isEmpty ? "" : e.next(next)), latin = r.text(proper, on), text = n % 2 == 0 ? proper : latin
    l.english = english
    l.roman = n % 2 == 0 ? nil : r
    if n % 4 > 1 { l.said += l.hear(Pat(" ").split(s).enumerated().map { Learned.Said(text: $1, from: Double($0), until: Double($0 + 1), english: n % 5 == 0) }, fit) }
    let mine = n % 4 < 2 ? l.apply(text) : l.write(text)
    var w = Pat(" ").split(mine)
    let t = Pat(" ").split(text)
    if t.count == w.count { for i in w.indices where (i + n) % 2 == 0 { w[i] = t[i] } }
    for i in w.indices where w[i].count16 > 4 && (w[i].count16 + i + n) % 9 == 0 { w[i] = w[i].sub(0, 3) + (n % 4 == 0 ? "" : "a") + w[i].from(4) }
    let field = w.joined(separator: " ") + (n % 11 == 0 ? " and Karima" : "")
    var now: [String] = []
    if n % 3 == 0 {
        let all = l.changes(mine, field)
        if n % 4 > 1 { l.judge(all, fit) }
        now = l.learn(all)
    }
    let numbers = { (all: [Double]) in all.map { "\($0)" }.joined(separator: ",") }
    let kept = n % 20 != 0 ? 0 : l.words.reduce(0) { $0 + mix("\($1.key)\t\($1.value.word)\t\($1.value.times)" + ($1.value.yes.isEmpty && $1.value.no.isEmpty && !$1.value.same ? "" : "\t\(numbers($1.value.yes))\t\(numbers($1.value.no))" + ($1.value.same ? "\t=" : ""))) }
    l.look(mine, field)
    let there = Ends.between(mine + ["", ".", " ", "। ", "?", "\n", "s"][n % 7], mine.components(separatedBy: " ").last!)
    let all = [clean, next, before, e.mark, proper, latin, mine, d.fill(mine), there ?? "null", now.joined(separator: ","), l.once.joined(separator: ","), String(l.words.count), String(l.names.all.count), String(kept), "\(r.english(s))"].joined(separator: "\t").replacingOccurrences(of: "\n", with: "\\n")
    if Array(all.utf16) != Array(phone[i].utf16) {
        wrong += 1
        if wrong <= 12 {
            let x = all.components(separatedBy: "\t"), y = phone[i].components(separatedBy: "\t"), k = zip(x, y).enumerated().first { Array($0.element.0.utf16) != Array($0.element.1.utf16) }?.offset ?? 0
            print("line \(i + 1), step \(k)\n  said  \(s)\n  Mac   \(x[k])\n  phone \(y[k])")
        }
    }
    n += 1
    if n % 400 == 0 { l = Learned(everyday); l.names.own = d.names }
}
print("rules: \(said.count) lines, \(wrong) different, \(Int(Date().timeIntervalSince(start) * 1e6) / max(1, said.count)) µs a line")
exit(wrong == 0 ? 0 : 1)
