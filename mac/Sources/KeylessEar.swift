import AVFoundation
import TinyASR

/// Turns sound into sentences, the way Ear.java does on the phone: the Bangla pack listens, and a sentence that comes out in English letters is heard
/// once more by the English model, together with what was said right before it. Everything stays on this Mac. The sound is only ever in memory: until the
/// user has put right what they want to, as that depends on how it was said, and the last few seconds for two minutes, as the next words may go on there.
final class KeylessEar {
    static let rate = 16_000
    private static let step = rate / 10, frame = rate / 25, beam: UInt32 = 4

    private struct Word: Decodable { var text: String, start: Double, end: Double, join: Bool?, sure: Double? }
    private struct Event: Decodable { var type: String, text: String?, words: [Word]?, open: [Word]?, tail: [Word]? }
    private typealias Part = (from: Double, until: Double)
    /// What the English model makes of a part of the sound, together with what was said before. It hears that while the user pauses, so that it is there
    /// when they stop.
    private final class Guess {
        let from: Double, until: Double, before: [Part], done = DispatchGroup()
        /// The mark is the one behind what was said before, if that was heard as well. `sure` is near 0 where the model has no doubt.
        var words: [Learned.Said] = [], mark: String?, sure = 0.0
        init(_ from: Double, _ until: Double, _ before: [Part]) { (self.from, self.until, self.before) = (from, until, before) }
        func get() -> Guess { done.wait(); return self }
    }

    /// A sentence that doesn't change any more, with where the user's own words go in it, and the mark that goes behind what was said before it, if that is
    /// known only now; and the end, with whether anything could be heard with. Both on the main thread.
    var onText: (String, [Learned.Place], String?) -> Void = { _, _, _ in }, onDone: (Bool) -> Void = { _ in }

    private let folder: URL
    private let worker = DispatchQueue(label: "Keyless", qos: .userInteractive), second = DispatchQueue(label: "Keyless English", qos: .userInteractive)
    /// Only the second queue uses this one.
    private var english: OpaquePointer?
    // All of these belong to the worker. The session stays for a while once it doesn't listen any more.
    private var bangla: OpaquePointer?, session: OpaquePointer?, language = "auto", on = false
    /// What is still there of the sound, and how much there was before that.
    private var sound: [Float] = [], past = 0, waiting: [Float] = []
    private var cut = 0.0, open = "", opened = 0.0, ended = 0.0, asked = false, guess: Guess?, learned = Learned([]), times = 0
    /// All guesses that were used.
    private var used: [Guess] = []
    /// They tell which words are English. Nil until they are there.
    private var lists: Roman?
    /// The English that was said last, from the start of its last sentence, five seconds at most. What follows is heard together with it: whoever stops to
    /// think goes on with the same sentence.
    private var before: [Part] = []
    private static let most = 5.0, gap = 0.2
    /// How English a sentence in Bangla letters has to be for the English model to hear it as well, and how sure that has to be of it then: the less, the
    /// more English it is.
    private static let maybe = 0.25, sure = -0.25
    /// How much of the sound around a word tells how well another one fits.
    private static let around = 2.0

    /// `folder` has the packs (KeylessPacks.all).
    init(_ folder: URL) { self.folder = folder }
    deinit { tinyasr_session_free(session); tinyasr_free(bangla); keyless_english_free(english) }

    /// Gives the models' memory back.
    func rest() {
        worker.async {
            guard !self.on else { return }
            self.over()
            tinyasr_free(self.bangla)
            self.bangla = nil
            self.second.sync { keyless_english_free(self.english); self.english = nil }
        }
    }

    /// Without the `lists`, English that comes out in Bangla letters stays so. `goesOn` is that the words come right behind the last ones, so it listens as
    /// if the user had only paused, unless that was too long ago.
    func start(_ language: String, _ learned: Learned, _ lists: Roman?, goesOn: Bool = false) {
        worker.async {
            if !goesOn || language != self.language || self.session == nil { self.over() }
            self.letGo()
            (self.language, self.learned, self.lists, self.on) = (language, learned, lists, true)
            self.times += 1
            (self.waiting, self.open, self.opened, self.ended, self.asked, self.guess) = ([], "", 0, 0, false, nil)
            if language != "bn" { self.second.async { _ = self.openEnglish() } }
            if let s = self.session { tinyasr_session_resume(s) } else { self.session = self.openBangla().flatMap { tinyasr_session_new($0, "bn", nil, KeylessEar.beam, 1, nil, 0) } }
            // The model misses a word that begins at once, so it hears a moment of near silence first.
            self.take(KeylessEar.still(0.3))
        }
    }

    /// More sound, in any amount. The Bangla pack hears it so many times louder.
    func hear(_ more: [Float], _ louder: Float = 1) {
        worker.async {
            self.waiting += more
            tinyasr_session_louder(self.session, louder)
            while self.waiting.count >= KeylessEar.step {
                self.take(Array(self.waiting.prefix(KeylessEar.step)))
                self.waiting.removeFirst(KeylessEar.step)
                if self.pause() { self.guess = self.listenAgain(max(self.opened - 0.25, self.cut), self.now) }
            }
        }
    }

    func finish() {
        worker.async {
            if !self.waiting.isEmpty { self.take(self.waiting) }
            // What is clearly English need not wait for the Bangla pack to be done with it. What may be English is heard by both at once.
            var said: Guess?
            let sure = self.sure(self.open)
            if self.session != nil, sure || self.share(self.open) >= KeylessEar.maybe {
                let since = max(self.opened - 0.25, self.cut)
                if self.guess == nil || abs(self.guess!.from - since) >= 0.3 { self.guess = self.listenAgain(since, self.now) }
                if sure { said = self.guess!.get() }
            }
            if let said, let last = said.words.last {
                self.used.append(said)
                self.cut = last.until
                self.keep(said.words, said.mark)
                self.tell(said.words, said.mark)
            } else if let s = self.session {
                self.say(tinyasr_session_finish(s))
                self.sound += [Float](repeating: 0, count: (KeylessEar.frame - (self.past + self.sound.count) % KeylessEar.frame) % KeylessEar.frame) // as it does
            }
            let could = self.session != nil
            (self.on, self.guess) = (false, nil)
            // The user has two minutes to put something right, or to go on. After that the sound is gone in any case.
            let times = self.times
            self.worker.asyncAfter(deadline: .now() + 130) { if self.times == times { self.over() } }
            DispatchQueue.main.async { self.onDone(could) }
        }
    }

    private static let threads: UInt32 = {
        var fast: Int32 = 0, size = MemoryLayout<Int32>.size
        sysctlbyname("hw.perflevel0.physicalcpu", &fast, &size, nil, 0)
        return UInt32(max(1, min(4, fast)))
    }()
    private func openBangla() -> OpaquePointer? {
        if bangla == nil {
            bangla = tinyasr_load_file(folder.appendingPathComponent("bn.tzf").path, folder.appendingPathComponent("vad.onnx").path, nil, 0)
            tinyasr_set_threads(bangla, KeylessEar.threads)
        }
        return bangla
    }
    private func openEnglish() -> OpaquePointer? {
        if english == nil { english = keyless_english_load(folder.appendingPathComponent(KeylessPacks.english).path, KeylessEar.threads) }
        return english
    }

    private var now: Double { Double(past + sound.count) / Double(KeylessEar.rate) }

    private func take(_ s: [Float]) {
        sound += s
        if let session { say(tinyasr_session_push(session, s, s.count)) }
    }

    /// Whether the user has just been quiet for 0.4 seconds. Once they went on, what was guessed before is of no use.
    private func pause() -> Bool {
        guard let session else { return false }
        let quiet = Double(tinyasr_session_quiet(session))
        if let g = guess, now - quiet > g.until - 0.3 || ended > g.until - 0.1 { guess = nil }
        let is_ = quiet >= 0.4 && !asked && (sure(open) || share(open) >= KeylessEar.maybe)
        asked = is_ || asked && quiet >= 0.4
        return is_
    }

    private func say(_ events: UnsafePointer<CChar>?) {
        guard let events, let all = try? JSONDecoder().decode([Event].self, from: Data(bytes: events, count: strlen(events))) else { return }
        var mark: String?
        for e in all {
            if e.type == "mark" { mark = e.text }
            if e.type == "partial" {
                let all = KeylessEar.said((e.open ?? []) + (e.tail ?? []), 0, false)
                open = KeylessEar.text(all)
                guard let first = all.first else { continue }
                opened = first.from
                ended = all.last!.until
            }
            guard e.type == "commit" else { continue }
            open = ""
            var words = KeylessEar.said(e.words ?? [], 0, false), english = false
            guard let first = words.first, let last = words.last else { continue }
            let latin = latin(KeylessEar.text(words)), share = latin ? 1 : share(KeylessEar.text(words))
            if share >= KeylessEar.maybe {
                let from = max(first.from - 0.25, cut)
                if guess == nil || abs(guess!.from - from) >= 0.3 || guess!.until < last.until || guess!.until >= last.until + 1.5 { guess = listenAgain(from, min(last.until + 0.25, now)) }
                let better = guess!.get()
                if !better.words.isEmpty, latin || better.sure > KeylessEar.sure * share {
                    (words, mark, english) = (better.words, better.mark ?? mark, true)
                    used.append(better)
                }
            }
            guess = nil
            cut = last.until
            if english { keep(words, mark) } else { before = [] }
            tell(words, mark)
            mark = nil
        }
    }

    private static let dots = Pat("\\.{2,}|…"), twice = Pat("([।?!])\\.+$")
    private func tell(_ words: [Learned.Said], _ mark: String?) {
        // Three dots are the model's sign for a pause or a sentence that was cut off, and after a Bangla full stop it sets one of its own.
        let s = KeylessEar.twice.replace(KeylessEar.dots.replace(KeylessEar.text(words), ""), "$1").strip
        if s.isEmpty { return }
        let places = learned.hear(words, fit)
        DispatchQueue.main.async { self.onText(s, places, mark) }
    }

    /// What the next sentence is heard together with. `mark` is what there is between this one and what was said before it.
    private func keep(_ words: [Learned.Said], _ mark: String?) {
        let end = words.last!.until
        var i = words.count
        while i > 0, end - words[i - 1].from <= KeylessEar.most, i == words.count || !KeylessEar.ends(words[i - 1].text) { i -= 1 }
        if i == words.count { before = []; return }
        let part = (from: max(0, words[i].from - 0.1), until: end + 0.15)
        before = i == 0 && mark.map { !KeylessEar.ends($0) } ?? false ? before + [part] : [part]
        while before.count > 1, before.reduce(0, { $0 + $1.until - $1.from }) > KeylessEar.most { before.removeFirst() }
    }
    private static func ends(_ word: String) -> Bool { word.last.map { ".?!".contains($0) } ?? false && !word.hasSuffix("..") }

    // MARK: Listening again to a word

    /// Lets go of the sound, and if the next words are not to go on there, of the last seconds as well.
    func forget(all: Bool = false) { worker.async { if all { self.over() } else { self.letGo() } } }
    private func letGo() {
        let end = now, from = session == nil ? end : min(before.first?.from ?? end, end - KeylessEar.around)
        let n = max(0, min(sound.count, Int(from * Double(KeylessEar.rate)) - past))
        sound.removeFirst(n)
        past += n
        used = []
        second.async { if let m = self.english { _ = keyless_english_hear(m, nil, 0) } } // it remembers what it heard last
    }
    /// Nothing goes on with the last words any more.
    private func over() {
        tinyasr_session_free(session)
        (session, before) = (nil, [])
        letGo()
        (past, cut) = (0, 0)
    }

    /// Lets `what` listen again to what was said last, and then lets go of the sound. `then` is on the main thread.
    func again(_ what: @escaping (Learned.Sound) -> Void, then: @escaping () -> Void) {
        worker.async {
            what(self.fit)
            self.letGo()
            DispatchQueue.main.async(execute: then)
        }
    }

    /// See Learned.Sound. What the English model heard is put to it in the same sentence, which takes no time as long as that was the last one. What the
    /// Bangla pack heard is put to both, as the other one knows more about English words.
    private func fit(_ from: Learned.Said, _ until: Learned.Said, _ words: [String]) -> Double? {
        let middle = (from.from + until.until) / 2, start = max(Double(past) / Double(KeylessEar.rate), from.from - KeylessEar.around), end = until.until + KeylessEar.around
        let g = from.english ? used.last { $0.from <= middle && middle <= $0.until } : nil
        let (x, at) = g.map { clip($0.from, $0.until, $0.before) } ?? (part(start, end) + (end >= now ? KeylessEar.still(0.6) : []), start)
        guard !sound.isEmpty, !x.isEmpty else { return nil }
        let a = Float(from.from - at), b = Float(until.until - at)
        func best(_ texts: [String], _ fit: (UnsafePointer<CChar>, UnsafeMutablePointer<Float>) -> Int) -> Double? {
            var fits = [Float](repeating: 0, count: texts.count)
            let n = fit(texts.joined(separator: "\n"), &fits)
            return fits.prefix(n).max().map(Double.init)
        }
        let all = Array(words.prefix(8)), latin = all.filter { !Names.bangla($0) }, done = DispatchGroup()
        var other: Double?
        if !latin.isEmpty { second.async(group: done) { other = self.openEnglish().flatMap { m in best(latin) { keyless_english_fit(m, x, x.count, a, b, $0, $1, latin.count) } } } }
        let one = from.english ? nil : bangla.flatMap { m in best(all) { tinyasr_fit(m, "bn", x, x.count, a, b, $0, $1, all.count) } }
        done.wait()
        return [one, other].compactMap { $0 }.max()
    }

    private func listenAgain(_ start: Double, _ end: Double) -> Guess {
        let g = Guess(start, end, before), (x, at) = clip(start, end, before)
        guard !x.isEmpty else { return g }
        second.async(group: g.done) {
            guard let m = self.openEnglish(), let p = keyless_english_hear(m, x, x.count) else { return }
            let all = (try? JSONDecoder().decode([Word].self, from: Data(bytes: p, count: strlen(p)))) ?? []
            let heard = KeylessEar.said(all, at, true), i = g.before.isEmpty ? 0 : heard.firstIndex { ($0.from + $0.until) / 2 >= start - KeylessEar.gap / 2 } ?? heard.count
            g.words = Array(heard[i...])
            g.sure = all[i...].reduce(0) { $0 + ($1.sure ?? 0) } / Double(max(1, all.count - i))
            if i > 0 { g.mark = KeylessEar.dots.replace(String(heard[i - 1].text.reversed().prefix { ".?!,;:".contains($0) }.reversed()), "") }
        }
        return g
    }
    /// A part of the sound as the English model hears it, and the second at which that begins: behind what was said before it, and between moments of
    /// silence. Without those the model takes the sentence for one that was cut off, and sets no capital or full stop.
    private func clip(_ from: Double, _ until: Double, _ before: [Part]) -> ([Float], Double) {
        let this = part(from, until), head = KeylessEar.still(0.3) + before.flatMap { part($0.from, $0.until) + KeylessEar.still(KeylessEar.gap) }
        return (this.isEmpty ? [] : head + this + KeylessEar.still(0.3), from - Double(head.count) / Double(KeylessEar.rate))
    }
    private func part(_ from: Double, _ until: Double) -> [Float] {
        let a = max(0, Int(from * Double(KeylessEar.rate)) - past), b = min(Int(until * Double(KeylessEar.rate)) - past, sound.count)
        return a < b ? Array(sound[a..<b]) : []
    }
    private static func still(_ seconds: Double) -> [Float] { [Float](repeating: 0, count: Int(seconds * Double(rate))) }

    /// The words of a pack's answer, whose times begin at `shift`.
    private static func said(_ words: [Word], _ shift: Double, _ english: Bool) -> [Learned.Said] {
        words.reduce(into: []) { all, w in
            if w.join == true, let before = all.last { all[all.count - 1] = Learned.Said(text: before.text + w.text, from: before.from, until: w.end + shift, english: english) }
            else { all.append(Learned.Said(text: w.text, from: w.start + shift, until: w.end + shift, english: english)) }
        }
    }
    private static func text(_ words: [Learned.Said]) -> String { words.map(\.text).joined(separator: " ") }

    private static func count(_ text: String) -> (latin: Int, bangla: Int) {
        text.utf16.reduce(into: (0, 0)) { if $1 >= 97 && $1 <= 122 || $1 >= 65 && $1 <= 90 { $0.0 += 1 } else if $1 >= 0x980 && $1 <= 0x9ff { $0.1 += 1 } }
    }
    /// Whether a sentence is English as a whole, or all but a name.
    private func latin(_ text: String) -> Bool { let (a, b) = KeylessEar.count(text); return language == "en" || language == "auto" && a > 0 && b * 10 <= a + b }
    /// How much of it is English all the same.
    private func share(_ text: String) -> Double { language == "auto" ? lists?.english(text) ?? 0 : 0 }
    /// Clearly English: a few words, and next to nothing in Bangla letters.
    private func sure(_ text: String) -> Bool { let (a, b) = KeylessEar.count(text); return language == "en" ? a + b > 0 : language == "auto" && a >= 8 && b * 20 <= a }
}
