import Foundation

func hex(_ d: Data) -> String { d.map { String(format: "%02x", $0) }.joined() }
func unhex(_ s: Substring) -> Data {
    let b = Array(s.utf8), v = { (c: UInt8) -> UInt8 in c < 58 ? c - 48 : c - 87 }
    return Data(stride(from: 0, to: b.count, by: 2).map { v(b[$0]) << 4 | v(b[$0 + 1]) })
}

final class Rig: LinkHost {
    let java = Process(), toJava = Pipe(), fromJava = Pipe()
    var input = Data(), queue: [Data] = [], recorded: [Data] = []
    var tamper: ((Data) -> Data)?
    var frames = Frames()
    lazy var link = Link(host: self)
    var pairingKey: Data?
    var macCode: String?, phoneCode: String?, macClip: String?, phoneClip: String?
    var gotCode: String?, status: [Int] = [], statusCount = 0, rang: [String] = []
    var ended: Bool?, notReady = 0, authFailed = 0

    init() throws {
        java.executableURL = URL(fileURLWithPath: "/usr/bin/java")
        java.arguments = ["-cp", CommandLine.arguments[1], "dev.relayapp.TestPeer"]
        java.standardInput = toJava; java.standardOutput = fromJava
        try java.run()
    }

    func send(_ m: Data) { queue += Frames.split(m, packetSize: 200) }
    func applyClip(_ t: String) { macClip = t }
    var macPicture: Data?, phonePicture: Data?, delivered: [String] = [], codeDuringPicture = false
    func applyPicture(_ p: Data) { macPicture = p }
    func pictureDelivered(bytes: Int, seconds: Double) { delivered.append("mac \(bytes)") }
    var fileMessage: (UInt8, Data)?, phoneFileMessage: String?
    func onFileMessage(_ type: UInt8, _ body: Data) { fileMessage = (type, body) }
    func applyCode(_ c: String) { gotCode = c }
    var findable: [Bool] = []
    var deviceName = "Sam’s MacBook Air", gotPhoneName: String?, gotMacName: String?
    func phoneName(_ n: String) { gotPhoneName = n }
    func beFindable(_ on: Bool) { findable.append(on) }
    func phoneStatus(battery: Int, charging: Bool, ringing: Bool) {
        status = [battery, charging ? 1 : 0, ringing ? 1 : 0]; statusCount += 1
    }
    func showCode(_ c: String) { macCode = c }
    func pairingEnded(success: Bool) { ended = success }
    func phoneNotReady() { notReady += 1 }
    func authenticationFailed() { authFailed += 1 }
    func stateChanged() {}

    @discardableResult func command(_ s: String) -> [String] {
        toJava.fileHandleForWriting.write(Data((s + "\n").utf8))
        var other: [String] = []
        while true {
            while let nl = input.firstIndex(of: 10) {
                let line = String(decoding: input[input.startIndex..<nl], as: UTF8.self)
                input = Data(input[(nl + 1)...])
                if line == "DONE" { return other }
                let w = line.split(separator: " ", maxSplits: 1)
                switch w[0] {
                case "P": if let m = frames.add(unhex(w[1])) { recorded.append(m); link.onMessage(tamper?(m) ?? m) }
                case "CODE": phoneCode = String(w[1])
                case "NAME": gotMacName = String(decoding: unhex(w[1]), as: UTF8.self)
                case "PIC": phonePicture = unhex(w[1])
                case "DELIVERED": delivered.append("phone " + w[1])
                case "FILE": phoneFileMessage = String(w[1])
                case "RING": rang.append(String(w[1]))
                case "CLIP": phoneClip = String(decoding: unhex(w[1]), as: UTF8.self)
                default: other.append(line)
                }
            }
            let more = fromJava.fileHandleForReading.availableData
            if more.isEmpty { fatalError("phone side stopped") }
            input += more
        }
    }

    func settle() { while !queue.isEmpty { command("P " + hex(queue.removeFirst())) } }
    /// Lets both sides send the rest of a picture, as Bluetooth does when it has room.
    func more(_ times: Int = 100) { for _ in 0..<times { link.sendMore(); settle(); command("MORE"); settle() } }
    func phoneSends(_ p: Data) { command("PICTURE " + hex(p)); settle() }
    func macSends(_ p: Data) { link.localPicture(p); settle() }
    /// Ages are whole milliseconds, so two things in the same one could seem to be the other way round.
    func later() { usleep(3000) }
    func phoneCopies(_ t: String) { later(); command("COPY " + hex(Data(t.utf8))); settle() }
    func phoneGetsCode(_ c: String) { later(); command("CODE " + c); settle() }
    func macCopies(_ t: String) { link.localCopy(t); settle() }
    func disconnect() { queue = []; frames.reset(); link.disconnected(); command("DISCONNECT") }
    func connect() { link.startSession(); settle() }
    var phoneSecure: Bool { command("SECURE") == ["SECURE true"] }
}

var failures = 0
func check(_ name: String, _ ok: Bool) { print(ok ? "PASS" : "FAIL", name); if !ok { failures += 1 } }

let r = try Rig()

/// Stands for a Bluetooth channel, which is not a socket.
final class Air: ByteChannel {
    let c: Int32
    private let lock = NSLock()
    private var closed = false
    init(_ c: Int32) { self.c = c; Wire.prepare(c, seconds: 0) }
    func read() -> Data? {
        var b = [UInt8](repeating: 0, count: 700)
        let n = recv(c, &b, b.count, 0)
        return n > 0 ? Data(b[0..<n]) : nil
    }
    func write(_ d: Data) -> Bool { (try? Wire.write(c, d)) != nil }
    func close() { lock.withLock { if !closed { closed = true; shutdown(c, SHUT_RDWR) } } }
}
r.command("ALLOW 0"); r.link.startPairing(); r.settle()
check("phone refuses pairing unless its pairing screen is open", r.notReady == 1 && r.macCode == nil)
r.command("ALLOW 1"); r.link.startPairing(); r.settle()
check("both show the same 6-digit code", r.macCode?.count == 6 && r.macCode == r.phoneCode)
r.link.confirmPairing(matches: true); r.settle()
check("Mac waits until the phone confirms too", !r.link.secure && r.notReady == 2)
r.command("CONFIRM 1"); r.connect()
check("each device learns the other's name", r.gotPhoneName == "Sam's Pixel" && r.gotMacName == "Sam’s MacBook Air")
check("connected after both confirm", r.link.secure && r.phoneSecure && r.ended == true)

let mixed = "আমার সোনার বাংলা 👨‍👩‍👧 “quotes”\n\ttabs\r\nend"
r.macCopies(mixed); check("Mac to phone, Bengali, emoji and line breaks", r.phoneClip == mixed)
r.phoneCopies("ফোন থেকে 📋"); check("phone to Mac", r.macClip == "ফোন থেকে 📋")
r.macClip = nil; r.phoneClip = nil
r.phoneCopies("ফোন থেকে 📋"); r.macCopies("ফোন থেকে 📋")
check("no echo or loop", r.macClip == nil && r.phoneClip == nil)
let big = String(repeating: "0123456789abcdeঅ", count: 6000)
r.macCopies(big); check("large text to phone", r.phoneClip == big)
r.phoneCopies(big + "!"); check("large text to Mac", r.macClip == big + "!")

r.phoneClip = nil; r.phoneCopies("text"); r.macClip = nil; r.phoneGetsCode("482913")
check("login code reaches the Mac, phone clipboard untouched", r.gotCode == "482913" && r.macClip == nil && r.phoneClip == nil)
r.phoneCopies("text"); check("copying the same text again after a code still arrives", r.macClip == "text")
r.gotCode = nil; r.disconnect(); r.connect(); check("a delivered code is not sent twice", r.gotCode == nil)
r.disconnect(); r.phoneGetsCode("7741"); r.connect(); check("code received while apart arrives on reconnect", r.gotCode == "7741")
r.disconnect(); r.gotCode = nil; r.phoneGetsCode("1111"); usleep(300_000); r.macCopies("newer than code"); r.connect()
check("a newer Mac copy is not replaced by an older code", r.gotCode == nil)
r.command("STATUS 42 1 0"); r.settle(); check("battery level reaches the Mac", r.status == [42, 1, 0])
let seen = r.statusCount; r.command("STATUS 42 1 0"); r.settle()
check("unchanged battery level is not sent again", r.statusCount == seen)
r.status = []; r.disconnect(); r.connect(); check("battery level is sent on connecting", r.status == [42, 1, 0])
r.command("FINDABLE 1"); r.settle(); r.command("FINDABLE 0"); r.settle(); check("phone can ask the Mac to be findable", r.findable == [true, false])
r.link.ring(true); r.settle(); r.link.ring(false); r.settle(); check("ring starts and stops", r.rang == ["true", "false"])
r.disconnect(); r.link.ring(true); r.settle(); r.connect(); check("no late ringing after reconnecting", r.rang.count == 2)

r.disconnect(); r.phoneClip = nil; r.macCopies("copied while apart"); r.connect()
check("Mac copy made while apart arrives on reconnect", r.phoneClip == "copied while apart")
r.disconnect(); r.phoneCopies("older, phone"); usleep(300_000); r.macCopies("newer, Mac")
r.macClip = nil; r.phoneClip = nil; r.connect()
check("newest wins (Mac)", r.phoneClip == "newer, Mac" && r.macClip == nil)
r.disconnect(); r.macCopies("older, Mac"); usleep(300_000); r.phoneCopies("newer, phone")
r.macClip = nil; r.phoneClip = nil; r.connect()
check("newest wins (phone)", r.macClip == "newer, phone" && r.phoneClip == nil)

func picture(_ n: Int, _ seed: Int) -> Data { Data((0..<n).map { UInt8(truncatingIfNeeded: $0 &* 31 &+ $0 >> 8 &+ seed) }) }
r.phoneCopies("quick 0"); r.macCopies("quick 0")
for i in 1...40 { r.phoneCopies("quick \(i)") }
check("copies made right after each other all arrive (phone)", r.macClip == "quick 40")
for i in 41...80 { r.macCopies("quick \(i)") }
check("copies made right after each other all arrive (Mac)", r.phoneClip == "quick 80")
let shot = picture(150_000, 1), shot2 = picture(90_000, 2), small = picture(500, 3)
r.phoneSends(shot); check("picture isn't complete after one part", r.macPicture == nil)
r.more(12); check("picture reaches the Mac whole", r.macPicture == shot && r.delivered == ["phone 150000"])
r.macSends(shot2); r.more(12); check("picture reaches the phone whole", r.phonePicture == shot2 && r.delivered.last == "mac 90000")
r.macSends(small); check("a small picture goes in one part", r.phonePicture == small)
r.macPicture = nil; r.gotCode = nil; r.phoneSends(shot); r.more(2); r.command("STATUS 7 0 0"); r.settle()
check("other messages pass during a picture", r.status == [7, 0, 0] && r.macPicture == nil)
r.more(12); check("the picture still arrives after them", r.macPicture == shot)
r.macPicture = nil; r.phoneSends(shot2); r.more(1); r.phoneCopies("newer than picture"); r.more(12)
check("a newer copy replaces a picture on its way", r.macPicture == nil && r.macClip == "newer than picture")
r.phoneSends(shot2); r.more(1); usleep(300_000); r.macCopies("newer on Mac"); r.more(12)
check("a newer copy on the other device wins too", r.macPicture == nil && r.phoneClip == "newer on Mac")
r.phoneSends(shot); r.more(3); r.disconnect(); r.connect(); r.more(12)
check("an interrupted picture is sent again on reconnecting", r.macPicture == shot)
r.macPicture = nil; r.disconnect(); r.connect(); r.more(3); check("a delivered picture is not sent twice", r.macPicture == nil)
r.command("SHARE " + hex(shot)); r.more(12); check("a picture shared on purpose is sent again", r.macPicture == shot)
r.phoneCopies("after pictures"); check("text still works after pictures", r.macClip == "after pictures")

// Files: the real Mac server against the phone's real client, over a local connection
// In tests/build, where run.sh clears away what a run that was stopped has left.
let folder = URL(fileURLWithPath: "files-\(getpid())", isDirectory: true).absoluteURL
try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
let fid = Link.random(4), fkey = Link.random(32), a = folder.appendingPathComponent("a"), b = folder.appendingPathComponent("b")
var connections = 0
/// What the sender showed as sent: how much of it wasn't there yet at most, what it showed last, and in how many steps.
var shown = (ahead: 0, last: 0, steps: 0)
/// Moves a file and returns what each side reported. `change` alters the port, id, key or size the phone uses.
func transfer(_ content: Data, toMac: Bool, size: Int? = nil, phoneKey: Data? = nil, network: String = "good", before: (UInt16) -> Void = { _ in }) -> (phone: String, mac: Bool, same: Bool) {
    try! content.write(to: a); FileManager.default.createFile(atPath: b.path, contents: nil)
    var saved = false, port: UInt16 = 0, macOK: Bool?
    let job: FileServer.Job = toMac ? .receive(try! FileHandle(forWritingTo: b), save: { check("a file is saved only once", !saved); saved = true }) : .send(try! FileHandle(forReadingFrom: a))
    let s = FileServer(id: fid, key: fkey, size: UInt64(size ?? content.count), job: job)
    let ready = DispatchSemaphore(value: 0), over = DispatchSemaphore(value: 0)
    s.onEnd = { macOK = $0 == nil; over.signal() }
    s.patience = 2
    var mine = (ahead: 0, last: 0, steps: 0)
    s.onProgress = { n in
        let there = (try? FileManager.default.attributesOfItem(atPath: b.path)[.size] as? Int) ?? 0
        mine = (max(mine.ahead, Int(n) - there), Int(n), mine.steps + (Int(n) > mine.last ? 1 : 0))
    }
    s.listen { port = $0; ready.signal() }
    ready.wait(); before(port)
    let said = r.command("\(toMac ? "PUT" : "GET") \(port) \(hex(fid)) \(hex(phoneKey ?? fkey)) \(content.count) \((toMac ? a : b).path) \(network) \(b.path)")
    connections = said.first { $0.hasPrefix("CONNECTIONS") }.map { Int($0.dropFirst(12)) ?? 0 } ?? 0
    let numbers = said.last.map { $0.split(separator: " ").dropFirst().compactMap { Int($0) } } ?? []
    let phone = said.first ?? "?"
    if over.wait(timeout: .now() + (phoneKey == nil ? 5 : 0.3)) == .timedOut { s.cancel(); over.wait() }
    shown = !toMac ? mine : numbers.count == 3 ? (numbers[0], numbers[1], numbers[2]) : (-1, -1, 0)
    return (phone, macOK == true && (saved || !toMac), (try? Data(contentsOf: b)) == content)
}
let film = Data((0..<3_000_001).map { UInt8(truncatingIfNeeded: $0 &* 7 &+ $0 >> 9) })
let long = Data((0..<30_000_001).map { UInt8(truncatingIfNeeded: $0 &* 13 &+ $0 >> 11) })
let one1 = folder.appendingPathComponent("one.bin"), two = folder.appendingPathComponent("two.txt"); try long.write(to: one1); try Data("hello".utf8).write(to: two)

// The parts below don't depend on each other, so run.sh runs them at the same time. Without a part, everything runs.
let part = CommandLine.arguments.dropFirst(2).first
func runs(_ name: String) -> Bool { part == nil || part == name }

func large(_ network: String) {
    let up = transfer(long, toMac: true, network: network), c1 = connections, down = transfer(long, toMac: false, network: network), c2 = connections
    check("a large file reaches the Mac whole, network \(network), \(c1) connections", up == ("OK", true, true) && (network == "good" ? c1 == 3 : c1 > 8))
    check("a large file reaches the phone whole, network \(network), \(c2) connections", down == ("OK", true, true) && (network == "good" ? c2 == 1 : c2 > 8))
}
if runs("difficult files") {
large("cut"); large("freeze")
let gone = transfer(long, toMac: false, network: "cut") // sanity: the same again after everything above
check("transfers don't disturb each other", gone == ("OK", true, true))
}

if runs("files") {
for (what, data) in [("a file", film), ("an empty file", Data()), ("exactly one chunk", film.prefix(FileServer.chunk))] {
    let up = transfer(Data(data), toMac: true), down = transfer(Data(data), toMac: false)
    check("\(what) reaches the Mac whole", up == ("OK", true, true)); check("\(what) reaches the phone whole", down == ("OK", true, true))
}
check("a file reaches the Mac whole when the network freezes at its very end", transfer(long.prefix(2_000_000), toMac: true, network: "end") == ("OK", true, true) && connections == 2)
for toMac in [true, false] {
    let slow = transfer(film, toMac: toMac, network: "slow"), where_ = toMac ? "Mac" : "phone"
    check("what is shown as sent is already on the \(where_), \(shown)", slow == ("OK", true, true) && shown.ahead == 0 && shown.steps >= 10 && shown.last >= film.count * 9 / 10)
    check("a file reaches the \(where_) if the other side has an older Relay", transfer(film, toMac: toMac, network: "old") == ("OK", true, true) && connections == 2)
}
large("good")
check("a Mac that can't be reached is reported at once", transfer(film, toMac: true, phoneKey: fkey, network: "nowhere").phone == "NONE")
for (size, count) in [(0, 1), (1, 3), (131072, 3), (30_000_001, 3), (400_000, 8)] {
    let p = FileServer.split(UInt64(size), count)
    check("parts of \(size) bytes in \(count) fit together", p.count == count && p[0].0 == 0 && p.last!.0 + p.last!.1 == UInt64(size) && zip(p, p.dropFirst()).allSatisfy { $0.0 + $0.1 == $1.0 })
}
let stranger = transfer(film, toMac: true, phoneKey: Link.random(32))
check("a device without the key can't send a file", stranger.phone == "ERR" && !stranger.mac && !stranger.same)
let thief = transfer(film, toMac: false, phoneKey: Link.random(32))
check("a device without the key gets nothing", thief.phone == "ERR" && !thief.mac && (try! Data(contentsOf: b)).isEmpty)
var noise: [Process] = []
let disturbed = transfer(film, toMac: true, before: { port in
    let p = Process(); p.executableURL = URL(fileURLWithPath: "/usr/bin/nc"); p.arguments = ["127.0.0.1", "\(port)"]
    let i = Pipe(); p.standardInput = i; p.standardOutput = Pipe(); try! p.run(); i.fileHandleForWriting.write(Data(repeating: 65, count: 64)); noise.append(p); usleep(200_000) })
noise.forEach { $0.terminate() }
check("a stranger connecting first doesn't block the phone", disturbed == ("OK", true, true))
check("a file larger than announced is refused", !transfer(film, toMac: true, size: 1000).mac)
check("a file shorter than announced is refused", !transfer(film, toMac: true, size: 4_000_000).mac)
for (bad, good) in [("../../.zshrc", "_.._.zshrc"), (".hidden", "hidden"), ("a/b:c.txt", "a_b_c.txt"), ("ছবি ১.jpg", "ছবি ১.jpg"), ("", "File"), ("photo\u{202E}gpj.app", "photo_gpj.app"), ("x\ny", "x_y")] {
    let phone = r.command("NAME_OF " + hex(Data(bad.utf8))).first.map { String(decoding: unhex($0.dropFirst(5)), as: UTF8.self) }
    check("safe file name for \(bad.debugDescription)", FileServer.safeName(bad) == good && (bad.isEmpty || phone == good))
}
}

if runs("from phones") {
// Phones this Mac is not paired with
let nearby = NearbyServer(), keys = NSLock()
var kept: [Data: Data] = [:], inbox: [String: Data] = [:], answerWith = NearbyServer.Answer.accept, asked: [NearbyServer.Request] = [], ended: Bool?, quietly = 0, room = true
nearby.knownKey = { id in keys.withLock { kept[id] } }
nearby.remember = { id, key, _ in keys.withLock { kept[id] = key } }
nearby.hasRoom = { _ in room }
nearby.create = { id in let u = folder.appendingPathComponent("in-" + hex(id)); FileManager.default.createFile(atPath: u.path, contents: nil); return u }
nearby.keep = { u, name in keys.withLock { inbox[name] = try! Data(contentsOf: u) }; return u }
nearby.lostPatience = 2; nearby.patience = 2
var respond = true, stopIt = false
var joined: [String] = [], left = 0
nearby.join = { result, name, password in keys.withLock { joined.append("\(result) \(name) \(password)") }; return result == 0 ? ["127.0.0.1"] : [] }
nearby.leave = { keys.withLock { left += 1 } }
/// Phones that come over Bluetooth.
let (airListener, airDoor) = Wire.listen()!
Thread.detachNewThread { while case let c = accept(airListener, nil, nil), c >= 0 { nearby.welcome(Mux(Air(c))!, 7) } }
nearby.onRequest = { q in asked.append(q); q.onEnd = { _, ok in ended = ok }; if respond { q.answer(answerWith) }; if stopIt { DispatchQueue.main.asyncAfter(deadline: .now() + 0.5) { q.cancel() } } }
nearby.onArriving = { q in q.onEnd = { files, _ in quietly += files.count } }
let door = nearby.start()!
func visit(_ key: String = "-", network: String = "good", says: String = "yes", port: UInt16? = nil) -> [String] {
    inbox = [:]; asked = []; ended = nil; quietly = 0
    var lines: [String]?
    // The Mac asks its user on the main thread, so the phone runs on another one.
    Thread.detachNewThread { let l = r.command("NEARBY \(port ?? door) \(key) \(network) \(says) \(one1.path) \(two.path)"); DispatchQueue.main.async { lines = l } }
    let end = Date().addingTimeInterval(20)
    while lines == nil, Date() < end { RunLoop.main.run(until: Date().addingTimeInterval(0.02)) }
    let settle = Date().addingTimeInterval(3)
    while asked.count > 0, asked[0].count > 0, ended == nil, Date() < settle { RunLoop.main.run(until: Date().addingTimeInterval(0.02)) }
    RunLoop.main.run(until: Date().addingTimeInterval(0.1))
    return lines ?? ["TIMEOUT"]
}
func arrived() -> Bool { keys.withLock { inbox["one.bin"] == long && inbox["two.txt"] == Data("hello".utf8) } }
var v = visit()
check("a new phone's files arrive once accepted", v.last == "OK" && arrived() && ended == true)
check("both screens show the same code", asked.first.map { "NCODE " + $0.code } == v.first && v.first!.count == 12)
check("the Mac's user sees who and how much", asked.first?.phone == "Sam's Pixel" && asked.first?.count == 2 && asked.first?.size == 30_000_006)
check("accepting once keeps no key", kept.isEmpty && !v.contains { $0.hasPrefix("KEEP") })
v = visit(network: "cut"); check("a nearby phone's files survive lost connections", v.last == "OK" && arrived())
// The phone's pauses between such starts can take longer than two seconds together.
nearby.lostPatience = 5; v = visit(network: "late"); nearby.lostPatience = 2
check("a nearby phone's files arrive although every start fails at first", v.last == "OK" && arrived())
v = visit(network: "air", port: airDoor)
check("an older phone without a shared network can still send everything over Bluetooth", v.last == "OK" && v.contains("PLACE ") && arrived() && ended == true)
check("with the same code on both screens", asked.first.map { "NCODE " + $0.code } == v.first && v.first!.count == 12)
check("the Mac knows why there is no faster way, and leaves nothing behind", joined == ["1  "] && left == 1)
do { // Several connections start at once, and the first bytes of a later one can be quicker.
    let (listener, port) = Wire.listen()!
    var pair: [Int32] = [-1, -1]; socketpair(AF_UNIX, SOCK_STREAM, 0, &pair)
    let mux = Mux(Air(pair[1]))!; mux.lead(to: port)
    let packets: [(UInt8, String)] = [(2, "two"), (1, "one"), (2, "!"), (5, "five"), (4, ""), (3, "three"), (3, ""), (3, "late"), (4, "late"), (6, "six")]
    for (n, s) in packets { try! Wire.write(pair[0], Data([n, 0, UInt8(s.utf8.count)]) + Data(s.utf8)) }
    var got: [String] = []
    while true {
        var p = pollfd(fd: listener, events: Int16(POLLIN), revents: 0)
        guard poll(&p, 1, 500) > 0 else { break }
        let c = accept(listener, nil, nil); usleep(100_000); var b = [UInt8](repeating: 0, count: 99)
        got.append(String(decoding: b[0..<max(0, recv(c, &b, 99, MSG_DONTWAIT))], as: UTF8.self)); close(c)
    }
    check("files' connections over Bluetooth may start in any order: \(got)", got.sorted() == ["five", "one", "six", "three", "two!"])
    mux.close(); close(mux.talk); close(pair[0]); close(listener)
}
joined = []; v = visit(network: "airnet", port: airDoor)
check("a phone's own network is used for the files", v.last == "OK" && v.contains("PLACE 127.0.0.1") && arrived() && joined == ["0 DIRECT-ab-Relay secret23"] && left == 2)
v = visit(network: "airlost", says: "watch", port: airDoor)
check("a phone that is gone from Bluetooth ends it on the Mac", v.last == "STOPPED false" && inbox.isEmpty && ended == false)
v = visit(network: "air", says: "no", port: airDoor); check("nothing arrives over Bluetooth if the phone's user stops at the code", inbox.isEmpty && ended == false)
stopIt = true; v = visit(network: "air", says: "watch", port: airDoor); stopIt = false
check("cancelling on the Mac reaches a phone over Bluetooth", v.last == "STOPPED true" && inbox.isEmpty && ended == false)
answerWith = .always; v = visit()
let keepKey = String(v.first { $0.hasPrefix("KEEP") }?.dropFirst(5) ?? "-")
check("an always accepted phone keeps a key", v.last == "OK" && arrived() && kept.count == 1 && kept.values.first.map(hex) == keepKey)
answerWith = .decline; v = visit(keepKey)
check("it is not asked about again, and shows no code", v.last == "OK" && arrived() && asked.isEmpty && v.first == "NCODE null" && quietly == 2)
kept = kept.mapValues { _ in Link.random(32) }; v = visit(keepKey)
check("a phone with the wrong key gets nowhere", v.last == "ERR" && inbox.isEmpty && asked.isEmpty)
kept = [:]; answerWith = .accept; v = visit(keepKey)
check("a Mac that forgot the phone asks again, with a code", asked.count == 1 && v.first!.count == 12 && v.last == "OK")
v = visit(says: "no"); check("nothing arrives if the phone's user stops at the code", inbox.isEmpty && ended == false)
v = visit(says: "lie"); check("no more arrives than was agreed to", v.last == "ERR" && inbox.isEmpty && ended == false)
stopIt = true; v = visit(says: "watch"); stopIt = false
check("cancelling on the Mac reaches the phone", v.last == "STOPPED true" && inbox.isEmpty && ended == false)
v = visit(says: "cancel"); check("cancelling on the phone ends it on the Mac", v.last == "ERR" && inbox.isEmpty && ended == false)
room = false; v = visit(); check("a full Mac says so without asking", v.contains("ANSWER 4") && asked.isEmpty); room = true
respond = false; v = visit(); check("no answer counts as no", v.contains("ANSWER 3") && ended == false && inbox.isEmpty); respond = true
answerWith = .decline; v = visit(); check("a declined phone is told", v.contains("ANSWER 3") && inbox.isEmpty)
v = visit(); check("and can't ask again right away", v.contains("ANSWER 5") && asked.isEmpty)
nearby.stop(); RunLoop.main.run(until: Date().addingTimeInterval(0.6)); check("a stopped Mac takes nothing", visit().last == "ERR")
check("no unfinished files are left", (try! FileManager.default.contentsOfDirectory(atPath: folder.path)).filter { $0.hasPrefix("in-") }.count == 16)
}

if runs("to phones") {
// Other phones, as receivers
let phoneFolder = folder.appendingPathComponent("phone"); try FileManager.default.createDirectory(at: phoneFolder, withIntermediateDirectories: true)
let phoneDoor = UInt16(r.command("OPEN").first!.dropFirst(5))!
var overAir = false, joins: [String] = [], leaves = 0
func reach() -> PhoneVisit.Way? {
    guard let c = dial() else { return nil }
    guard overAir else { return .init(socket: c, mux: nil) }
    let mux = Mux(Air(c))!
    return .init(socket: mux.talk, mux: mux)
}
func dial() -> Int32? {
    var a = sockaddr_in(); a.sin_family = sa_family_t(AF_INET); a.sin_port = phoneDoor.bigEndian; a.sin_addr.s_addr = inet_addr("127.0.0.1")
    return Wire.connect(to: [a])
}
var said: [String] = [], codeHere: String?, trouble: PhoneVisit.Problem?, keptHere: Data??, progress: [UInt64] = [], started = false
func deliver(_ files: [URL] = [one1, two], kept: Data? = nil, phoneKey: String = "-", answer: Int = 1, network: String = "good", phone: String = "yes", confirms: Bool = true, stop: Double? = nil) -> Bool {
    for f in try! FileManager.default.contentsOfDirectory(at: phoneFolder, includingPropertiesForKeys: nil) { try! FileManager.default.removeItem(at: f) }
    said = []; codeHere = nil; trouble = nil; keptHere = .none; progress = []; started = false
    var lines: [String]?, over = false
    Thread.detachNewThread { let l = r.command("HOST \(phoneKey) \(answer) \(network) \(phone) \(phoneFolder.path)"); DispatchQueue.main.async { lines = l } }
    let visit = PhoneVisit(files: files.map { .init(url: $0, size: UInt64((try? Data(contentsOf: $0).count) ?? 5)) }, kept: kept, name: "Sam’s Mac\u{202E}", connect: reach)
    visit.patience = 1; visit.lostPatience = 3
    overAir = network.hasPrefix("air"); joins = []; leaves = 0
    visit.join = { result, name, password in DispatchQueue.main.async { joins.append("\(result) \(name) \(password)") }; return result == 0 ? ["127.0.0.1"] : [] }
    visit.leave = { DispatchQueue.main.async { leaves += 1 } }
    visit.onCode = { codeHere = $0; if confirms { visit.confirm() } }
    visit.onStart = { started = true }
    visit.onProgress = { n, _ in progress.append(n) }
    visit.remember = { k in DispatchQueue.main.async { keptHere = .some(k) } }
    visit.onEnd = { trouble = $0; over = true }
    visit.start()
    if let stop { DispatchQueue.main.asyncAfter(deadline: .now() + stop) { visit.cancel() } }
    let end = Date().addingTimeInterval(25)
    while !over || lines == nil, Date() < end { RunLoop.main.run(until: Date().addingTimeInterval(0.02)) }
    RunLoop.main.run(until: Date().addingTimeInterval(0.05))
    said = lines ?? ["TIMEOUT"]
    return over && trouble == nil
}
func onPhone(_ name: String) -> Data? { try? Data(contentsOf: phoneFolder.appendingPathComponent(name)) }
func whole() -> Bool { onPhone("one.bin") == long && onPhone("two.txt") == Data("hello".utf8) }
func failed(_ p: String) -> Bool { trouble.map { "\($0)".hasPrefix(p) } ?? false }
check("files reach another phone once accepted", deliver() && said.last == "OK" && whole() && started)
check("both screens show the same code there, too", codeHere.map { "NCODE " + $0 } == said.first && codeHere?.count == 6)
check("the phone's user sees who and how much", said[1] == "OFFER 2 30000006 Sam’s Mac".replacingOccurrences(of: "’", with: "?") || said[1].hasPrefix("OFFER 2 30000006 Sam"))
check("the Mac shows how much has arrived, up to everything", progress.last == 30_000_006 && zip(progress, progress.dropFirst()).allSatisfy { $0 <= $1 })
check("a phone that accepts once is not remembered", keptHere == .some(nil))
for network in ["cut", "freeze", "late"] { check("another phone's files survive a network that is \(network)", deliver(network: network) && whole()) }
check("files never go to a phone over Bluetooth, and the Mac knows what would help", !deliver(network: "air") && failed("noNetwork(1)") && (onPhone("one.bin") ?? Data()).isEmpty && !started && joins == ["1  "] && leaves == 1)
check("with the same code there, too", codeHere.map { "NCODE " + $0 } == said.first && codeHere?.count == 6)
check("its own network is used for the files", deliver(network: "airnet") && whole() && said.contains("PLACE 127.0.0.1") && joins == ["0 DIRECT-ab-Relay secret23"] && leaves == 1)
check("a phone that disappears from Bluetooth on the way is noticed", !deliver(network: "airlost", phone: "watch") && failed("lost") && leaves == 1)
check("cancelling on the way reaches the phone over Bluetooth", !deliver(network: "airnet", phone: "watch", stop: 0.6) && failed("stopped") && said.last == "STOPPED true")
check("cancelling on the phone reaches the Mac over Bluetooth", !deliver(network: "airnet", phone: "cancel") && failed("stopped") && onPhone("two.txt") == nil)
let empty = folder.appendingPathComponent("empty.txt"); try Data().write(to: empty)
check("empty files and many files arrive", deliver([empty, two, one1]) && onPhone("empty.txt") == Data() && whole())
check("a phone can always accept", deliver(answer: 2) && whole())
let phoneKeeps = String(said.first { $0.hasPrefix("KEEP") }?.dropFirst(5) ?? "-"), macKeeps = keptHere ?? nil
check("both keep the same key", macKeeps != nil && macKeeps.map(hex) == phoneKeeps)
check("after that there is no code", deliver(kept: macKeeps, phoneKey: phoneKeeps, confirms: false) && codeHere == nil && said.first == "NCODE null" && whole())
check("a Mac with the wrong key gets nowhere", { // it names the right key but has another one
    let l = { () -> [String] in
        var lines: [String]?
        Thread.detachNewThread { let x = r.command("HOST \(phoneKeeps) 1 good yes \(phoneFolder.path)"); DispatchQueue.main.async { lines = x } }
        let c = dial()!; Wire.prepare(c, seconds: 2)
        var hello = Data("RLP1".utf8) + NearbySession.id(macKeeps!) + Data(count: 32); hello = Data([0, UInt8(hello.count)]) + hello
        try? Wire.write(c, hello); _ = try? Wire.read(c, 84); try? Wire.write(c, Data([0, 81]) + Data(count: 81)); close(c)
        while lines == nil { RunLoop.main.run(until: Date().addingTimeInterval(0.02)) }
        return lines!
    }()
    return l == ["ERR"]
}())
check("a phone that forgot this Mac asks again, with a code", deliver(kept: macKeeps) && codeHere != nil && whole() && keptHere == .some(nil))
check("nothing is sent unless the Mac's user confirms the code", !deliver(confirms: false) && failed("notConfirmed") && onPhone("one.bin") == nil)
for (a, why) in [(3, "declined"), (4, "full"), (5, "busy"), (6, "locked")] { check("a phone that says \(why)", !deliver(answer: a) && failed(why) && !started) }
check("cancelling while the phone's user thinks reaches the phone", !deliver(phone: "think", stop: 0.4) && failed("stopped") && said.last == "GONE true")
check("cancelling on the way reaches the phone", !deliver(phone: "watch", stop: 0.6) && failed("stopped") && said.last == "STOPPED true")
check("cancelling on the phone reaches the Mac", !deliver(phone: "cancel") && failed("stopped") && onPhone("two.txt") == nil)
check("a phone that can't save says so", !deliver(phone: "fail") && failed("notSaved"))
check("a phone that is gone is noticed", !deliver(network: "nowhere") && failed("lost"))
check("a file that disappeared is noticed", !deliver([two, folder.appendingPathComponent("gone.txt")]) && failed("cannotOpen"))
check("a phone takes no more than it was told", {
    var lines: [String]?
    Thread.detachNewThread { let x = r.command("HOST - 1 good yes \(phoneFolder.path)"); DispatchQueue.main.async { lines = x } }
    let c = dial()!; Wire.prepare(c, seconds: 2)
    let s = try! NearbySession(visiting: c, kept: nil)
    try! s.write(Link.bytes(UInt16(1)) + Link.bytes(UInt64(10)) + Data("Liar".utf8)); _ = try! s.read()
    try! s.write(Data(count: 4) + Link.bytes(UInt64(11)) + Data(count: 32) + Data("big.bin".utf8))
    while lines == nil { RunLoop.main.run(until: Date().addingTimeInterval(0.02)) }
    close(c)
    return lines!.last == "ERR"
}())
}

try? FileManager.default.removeItem(at: folder)

if runs("link") {
for (paired, name) in [("00ff10aa22bb33cc", "Sam’s Mac"), (nil, "ম্যাক")] {
    let mac = About(channel: 0x1f3, id: "0123456789abcdef", paired: paired, name: name)
    check("a phone understands what \(name) says about itself", r.command("ABOUT " + hex(mac.bytes)).first == "ABOUT 499 0123456789abcdef \(paired ?? "null") \(hex(Data(name.utf8))) \(hex(mac.bytes))")
    let back = About(mac.bytes)
    check("and so does another Mac", back?.channel == 0x1f3 && back?.id == mac.id && back?.paired == paired && back?.name == name)
}
check("anything else is ignored", r.command("ABOUT 0200").first == "ABOUT null" && About(Data([2, 0])) == nil && About(Data(count: 30)) == nil)
r.command("FILEMSG 12 0a0b0c0d"); r.settle(); check("file messages reach the Mac", r.fileMessage?.0 == 12 && r.fileMessage?.1 == Data([10, 11, 12, 13]))
check("file messages reach the phone", r.link.sendFileMessage(13, Data([1, 2])) && { r.settle(); return r.phoneFileMessage == "13 0102" }())
r.macClip = nil; let before = r.recorded.count
r.phoneCopies("secret text")
let sealed = r.recorded[before]
check("text is not readable on the air", sealed.range(of: Data("secret".utf8)) == nil)
r.macClip = nil; r.link.onMessage(sealed); r.settle()
check("replayed message is rejected", r.macClip == nil && r.authFailed == 1 && !r.link.secure)
r.disconnect(); r.connect(); r.macClip = nil
r.tamper = { var d = $0; d[d.count - 1] ^= 1; return d }; r.phoneCopies("tampered"); r.tamper = nil
check("altered message is rejected", r.macClip == nil && r.authFailed == 2)
r.disconnect(); r.connect()
check("recovers and delivers it after reconnecting", r.link.secure && r.macClip == "tampered")
r.disconnect(); r.command("BADKEY"); r.connect()
check("a phone with the wrong key is refused", !r.link.secure && !r.phoneSecure)

r.disconnect(); r.macCode = nil; r.phoneCode = nil; r.ended = nil
r.link.startPairing(); r.settle(); r.link.confirmPairing(matches: true); r.settle(); r.command("CONFIRM 0")
check("phone saying “different” cancels pairing on the Mac", r.ended == false && r.pairingKey == nil)

let one = Data((0..<1000).map { UInt8($0 % 251) }); var f = Frames(); var joined: Data?
for p in Frames.split(one, packetSize: 20) { joined = f.add(p) ?? joined }
check("splitting and joining packets", joined == one)

// The pop-up for files on their way.
let cards = Cards(), film = NSObject(), photo = NSObject(), here = URL(fileURLWithPath: "/x/film.mp4")
var shown = 0
cards.onChange = { shown += 1 }
cards.start(film, "film.mp4", 200)
let first = cards.card?.id
cards.move(film, "film.mp4", 50, lost: true)
check("a file that arrives has a card", cards.card?.phase == .moving && cards.card?.moved == 50 && cards.card?.lost == true && cards.card?.to == nil)
cards.arrived(film, 200, [here])
check("which says that it is there", cards.card?.phase == .arrived && cards.card?.id == first && cards.card?.files == [here] && cards.card?.moved == 200)
cards.left()
check("and goes", cards.card == nil)
cards.start(film, "film.mp4", 200); cards.left()
let put = cards.card?.id
check("one that was put away stays away", cards.card?.aside == true)
cards.arrived(film, 200, [here, here])
check("until the files are there", cards.card?.phase == .arrived && cards.card?.id != put && cards.card?.aside == false && cards.card?.name == "2 files")
cards.start(film, "a", 1); check("it says what went wrong", cards.fail(film, "No room") && cards.card?.phase == .problem && cards.card?.name == "No room")
cards.start(film, "a", 1); cards.drop(film)
check("but nothing about cancelled files", cards.card?.phase == .gone)
cards.left()

func delivery() -> Delivery {
    let d = Delivery(files: [here], size: 200, phone: "Pixel 8a")
    d.onMove = { [unowned d] in _ = cards.follow(d) }
    return d
}
var d = delivery(); d.become(.waiting("Unlock")); _ = cards.follow(d)
check("files that wait to be sent have no card yet", cards.card == nil)
d.progress(50); d.progress(120, lost: true)
check("files that go have one", cards.card?.phase == .moving && cards.card?.to == "Pixel 8a" && cards.card?.moved == 120 && cards.card?.lost == true)
d.become(.sent); check("which says that they are there", cards.follow(d) && cards.card?.phase == .arrived && cards.card?.files == [])
cards.left()
d = delivery(); d.progress(5); d.become(.failed("Stopped")); check("or what went wrong", cards.follow(d) && cards.card?.name == "Stopped")
cards.left()
d = delivery(); d.become(.failed("Declined")); check("what never started is told elsewhere", !cards.follow(d) && cards.card == nil)
d = delivery(); d.progress(5); cards.start(photo, "a.jpg", 10); d.become(.sent)
check("files that arrive keep their card when others have gone", cards.follow(d) && cards.card?.name == "a.jpg" && cards.card?.phase == .moving)
}
r.java.terminate()
print(failures == 0 ? "ALL PASSED" : "\(failures) FAILED"); exit(failures == 0 ? 0 : 1)
