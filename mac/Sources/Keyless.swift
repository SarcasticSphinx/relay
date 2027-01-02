import AppKit

/// Speaking instead of typing: hold a key, speak, and the words appear at the cursor of any app. Main thread only.
final class Keyless {
    /// How the user wants it. The same choices as on the phone.
    enum Wish {
        static let on = "keyless", key = "keylessKey", speak = "keylessSpeak", roman = "keylessRoman", sign = "keylessSign", spoken = "keylessSpoken", brief = "keylessBrief", near = "keylessNear", level = "keylessLevel"
    }
    enum State: Equatable { case off, idle, listening, writing }

    private(set) var state = State.off { didSet { if state != oldValue { changed(state) } } }
    /// For what is shown: the state, how loud the voice is from 0 to 1, and what the user should know.
    var changed: (State) -> Void = { _ in }, voice: (Float) -> Void = { _ in }, says: (_ what: String, _ words: String) -> Void = { _, _ in }

    let packs: KeylessPacks
    private let wishes: UserDefaults, lists: URL
    private let mic = KeylessMic(), watch = HoldKeyWatch(.rightOption), loudness = Loudness()
    private let writing = DispatchQueue(label: "Keyless words", qos: .userInteractive)
    private lazy var ear = makeEar()
    /// The lists of Bangla and English words, and the same where Bangla is to be written in English letters, or else nil.
    private var known: Roman?, roman: Roman?
    private var everyday: Set<String> = [], english: Words?, learned = Learned([]), details = Details()
    /// Leaves out quieter voices; used by the sound system's thread as well.
    private var near = KeylessNear(usual: nil, only: true)
    private let nearLock = NSLock()
    /// Whether the next sentence is the first one, and whether it comes right behind what was said the last time, so that it may go on with that.
    private var first = true, goesOn = false
    private var unwanted = false, next: Timer?, longest: Timer?
    /// Where it typed last, as long as the user did nothing else since: for the space, in apps that don't tell what is before the cursor.
    private var last: (app: pid_t, presses: UInt32)?
    /// The mark at the end of the last sentence, until it is clear that it belongs there; the last letters that went in, and the mark behind them.
    private var ends = Ends(), letters = "", stood = ""
    /// All that was said this time, what the field held before, and whether some of it had nowhere to go, or went where nobody can look.
    private var said = "", before: String?, lost = false, unsure = false
    private var typed = "", held = "", looks = 0, still = 0, edited = false

    /// `lists` is where the small lists of words are, in the app.
    init(_ packs: KeylessPacks, lists: URL, wishes: UserDefaults = .standard) {
        self.packs = packs
        self.lists = lists
        self.wishes = wishes
        watch.act = { [weak self] in
            switch $0 { case .start: self?.listen(); case .stop: self?.stop(); case .forget: self?.forget() }
        }
    }

    private func makeEar() -> KeylessEar {
        let ear = KeylessEar(packs.folder)
        ear.onText = { [weak self] in self?.heard($0, $1, $2) }
        ear.onDone = { [weak self] in self?.done($0) }
        return ear
    }

    private var language: String { wishes.string(forKey: Wish.speak) ?? "auto" }

    /// Turns it on or off as the user wishes, and again whenever a wish changed.
    func refresh() {
        guard wishes.bool(forKey: Wish.on), packs.ready else {
            forget()
            learn()
            next?.invalidate()
            watch.stop()
            (known, roman) = (nil, nil)
            if state != .off { ear.rest() }
            state = .off
            return
        }
        watch.key = wishes.string(forKey: Wish.key).flatMap(HoldKeyWatch.Key.init) ?? .rightOption
        watch.start()
        if state == .off { state = .idle }
        if everyday.isEmpty {
            everyday = Set(String(decoding: list("everyday"), as: UTF8.self).components(separatedBy: "\n"))
            english = Words(list("words"))
        }
        // Where both languages are spoken, the lists are needed in any case: they tell them apart.
        let wants = wishes.bool(forKey: Wish.roman) && language != "en", needs = wants || language == "auto"
        if !needs { known = nil }
        roman = wants ? known : nil
        style()
        guard needs, known == nil else { return }
        let (a, b, c) = (list("roman"), list("letters"), list("english"))
        writing.async {
            let r = Roman(list: a, letters: b, english: c)
            _ = r.text("করছি। ট্রান্সপন্ডারের হাইপোথিসিসটা ডিকম্প্রেশনে।") // the first ones are slow
            DispatchQueue.main.async { if self.state != .off { self.known = r; self.refresh() } }
        }
    }
    private func style() {
        roman?.sign = wishes.string(forKey: Wish.sign) ?? "ch"
        roman?.spoken = wishes.object(forKey: Wish.spoken) as? Bool ?? true
        roman?.brief = wishes.bool(forKey: Wish.brief)
    }
    /// What it learned, as it was heard and as the user writes it.
    var words: [[String]] { packs.learned([]).words.map { [$0.key, $0.value.word] }.sorted { $0[1].lowercased() < $1[1].lowercased() } }
    func forget(_ heard: String) {
        let l = packs.learned([])
        l.forget(heard)
        packs.keep(l)
        learned.forget(heard)
    }

    private func list(_ name: String) -> Data { KeylessLists.read(lists.appendingPathComponent(name + ".bin")) ?? Data() }

    // MARK: Listening

    private func listen() {
        guard state == .idle else { watch.ended(); return }
        // Asked for here, where it is plain what for.
        guard KeylessMic.allowed else { watch.ended(); KeylessMic.ask { [weak self] ok in if !ok { self?.says("Allow Microphone for Relay in System Settings", "") } }; return }
        guard !secret() else { watch.ended(); says("Keyless doesn’t type into password fields", ""); return }
        log.notice("Keyless: listens, may type here: \(self.mayType())")
        Typist.wake(NSWorkspace.shared.frontmostApplication)
        begin()
        open(3)
    }

    /// Headphones change how they work once their microphone is in use, and one can be unplugged: then it goes on with what is there now.
    private func open(_ tries: Int) {
        do { try mic.open({ [weak self] in self?.sound($0) }, lost: { [weak self] in
            guard let self, state == .listening else { return }
            mic.close()
            if tries > 0 { open(tries - 1) } else { stop() }
        }) } catch {
            log.error("Keyless: no microphone: \(String(describing: error), privacy: .public)")
            mic.close()
            forget()
            says("No microphone found", "")
        }
    }

    /// Everything but the microphone.
    func begin() {
        learn()
        next?.invalidate()
        learned = packs.learned(everyday)
        (learned.english, learned.roman) = (english, roman)
        details = Details()
        details.all = packs.details.sorted { $0.key < $1.key }.map { ($0.key, $0.value) }
        learned.names.own = details.names
        goesOn = !lost && there(around()) != nil
        if !goesOn { ends = Ends() }
        let on = goesOn && !unwanted // what was heard last, nobody wanted
        (first, unwanted, said, before, lost, unsure) = (true, false, "", nil, false, false)
        let usual = wishes.object(forKey: Wish.level) as? Double
        nearLock.withLock { near = KeylessNear(usual: usual.map(Float.init), only: wishes.object(forKey: Wish.near) as? Bool ?? true) }
        ear.start(language, learned, known, goesOn: on)
        state = .listening
        longest = .scheduledTimer(withTimeInterval: 600, repeats: false) { [weak self] _ in self?.stop() }
    }

    /// From the sound system's thread.
    func sound(_ s: [Float]) {
        nearLock.withLock { let x = near.hear(s); if !x.isEmpty { ear.hear(x, near.louder) } }
        let v = loudness.of(s)
        DispatchQueue.main.async { if self.state == .listening { self.voice(v) } }
    }

    func stop() {
        guard state == .listening else { return }
        longest?.invalidate()
        mic.close()
        watch.ended()
        state = .writing
        nearLock.withLock { let rest = near.finish(); if !rest.isEmpty { ear.hear(rest, near.louder) } }
        ear.finish()
    }

    /// Stops without typing anything.
    func forget() {
        guard state == .listening else { return }
        unwanted = true
        stop()
    }

    private func done(_ could: Bool) {
        state = .idle
        if !could { says("Keyless couldn’t start", "") }
        let end = waits
        if !first, !end.isEmpty, here {
            type(end)
            typed += end
            stood = end
        }
        if !said.isEmpty {
            said += end
            if lost { copy(said) } else { arrived(said, before, unsure, 3) }
        }
        let level = nearLock.withLock { near.near }
        if !said.isEmpty, level > -70 { wishes.set(Double(level), forKey: Wish.level) }
        // The model's memory goes back when it isn't used for a while.
        next = .scheduledTimer(withTimeInterval: 300, repeats: false) { [weak self] _ in self?.ear.rest() }
        if typed.isEmpty { ear.forget(all: unwanted); return }
        looks = 0
        look()
    }

    // MARK: Writing

    /// The text as it is typed; `on` is that it goes on with a sentence. New lines and lists are left to the keyboard here: a Return sends messages and runs
    /// commands.
    private func written(_ text: String, _ on: Bool) -> String {
        let proper = Proper.text(text)
        return learned.write(roman?.text(proper, on) ?? proper)
    }
    private var waits: String { roman == nil ? ends.mark : ends.mark.swap("।", ".") }

    /// How it gets to the cursor, and to the clipboard; another way in tests.
    var type: (String) -> Void = { Typist.type($0, into: NSWorkspace.shared.frontmostApplication) }
    var back: (Int) -> Void = { Typist.back($0, in: NSWorkspace.shared.frontmostApplication) }
    var copy: (String) -> Void = { _ in }
    var around: () -> (text: String, caret: Int, all: Int)? = Typist.around
    var mayType: () -> Bool = { Typist.allowed(in: NSWorkspace.shared.frontmostApplication) }
    var place: () -> Typist.Place = Typist.place
    var secret: () -> Bool = { Typist.secret }
    var presses: () -> UInt32 = { HoldKeyWatch.presses }

    /// Nothing that was said gets lost: what isn't in the field is on the clipboard. The app may need a moment to show it, and a message can be sent at once.
    private func arrived(_ words: String, _ field: String?, _ unsure: Bool, _ looks: Int) {
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.2) { [weak self] in
            guard let self else { return }
            let now = around()
            if let now, now.text != field, Learned.holds(now.text, words) { return }
            if now == nil, !unsure { return }
            if looks > 1 { arrived(words, field, unsure, looks - 1) } else { copy(words) }
        }
    }

    /// `behind` is the mark behind what was said before, if that is known only now.
    private func heard(_ sentence: String, _ places: [Learned.Place], _ behind: String?) {
        guard !unwanted else { return }
        learned.said += places
        var s = details.mark(Slips.clean(sentence))
        // What is in the field now counts: the user may have changed the mark there, or gone elsewhere.
        let app = NSWorkspace.shared.frontmostApplication?.processIdentifier, a = first || !here ? around() : nil
        var stands = first ? goesOn ? there(a) : nil : here ? "" : nil
        if first, goesOn {
            if let now = stands { ends.later(stood, now.strip, a == nil && !stood.isEmpty ? nil : behind) } else { ends = Ends() } // a mark that can't be seen isn't taken away
            s = ends.first(s)
        } else { ends.know(behind) }
        if s.isEmpty { ends.skip(); return }
        let on = ends.on, mark = waits, text = written(ends.next(s), on)
        said += (said.isEmpty ? "" : mark + " ") + details.fill(text)
        let to = secret() || !mayType() ? .nowhere : place()
        if first { log.notice("Keyless: the cursor is in \("\(to)", privacy: .public)") }
        if to == .nowhere { (lost, goesOn) = (true, false); return }
        if to == .unclear { unsure = true }
        if first { before = a?.text; if a == nil { unsure = true } } // some apps tell that there is a field, but not what is in it
        var new = mark + " "
        if stands == nil {
            if let a { new = a.caret > 0 && !CharacterSet.whitespacesAndNewlines.contains((a.text as NSString).substring(with: NSRange(location: a.caret - 1, length: 1)).unicodeScalars.first!) ? " " : "" }
            else { new = here ? " " : "" }
        } else if !new.starts(stands!) {
            back(stands!.count)
            stands = ""
        }
        type(new.from(stands?.count16 ?? 0) + details.fill(text))
        (letters, stood) = (String(Typist.plain((stands == nil ? "" : letters) + new + details.fill(text)).suffix(12)), "")
        first = false
        last = app.map { ($0, presses()) }
        typed += (typed.isEmpty ? "" : mark + " ") + Details.without(text)
    }
    /// What is between the last words and the cursor: their mark, a space or nothing. Nil once the cursor isn't behind them any more.
    private func there(_ a: (text: String, caret: Int, all: Int)?) -> String? {
        guard let a else { return here ? stood : nil }
        return Ends.between(a.text.sub(0, a.caret), letters)
    }
    /// Whether the last words went in here, and the user has done nothing since.
    private var here: Bool { last != nil && last?.app == NSWorkspace.shared.frontmostApplication?.processIdentifier && last?.presses == presses() }

    // MARK: Learning the words the user puts right, as on the phone

    private func look() {
        next?.invalidate()
        next = .scheduledTimer(withTimeInterval: 0.5, repeats: true) { [weak self] _ in
            guard let self else { return }
            still += 1
            looks += 1
            if !see() || looks >= 240 || looks >= 60 && !edited || edited && still >= 24 { learn() }
        }
    }

    private var small = true
    /// Keeps what the field holds now. False when it is empty or can't be read: a message that was sent leaves it so, and what it held before counts.
    private func see() -> Bool {
        guard let a = around(), !a.text.strip.isEmpty else { return false }
        small = a.all <= 2000
        if a.text != held {
            still = 0
            edited = edited || !held.isEmpty
            held = a.text
        }
        return true
    }

    /// It goes by how the words were said that were put right, so the ear listens to them again.
    private func learn() {
        next?.invalidate()
        if !typed.isEmpty {
            var changes: [Learned.Change] = []
            if !held.isEmpty {
                changes = learned.changes(typed, held)
                if small { learned.look(typed, held) } // a long document is full of names that nobody will ever say
                packs.keep(learned)
            }
            let by = learned
            if changes.isEmpty { ear.forget() } else { ear.again({ by.judge(changes, $0) }, then: { [weak self] in self?.remember(changes) }) }
        }
        (typed, held, looks, still, edited) = ("", "", 0, 0, false)
        if state == .idle { next = .scheduledTimer(withTimeInterval: 300, repeats: false) { [weak self] _ in self?.ear.rest() } }
    }

    /// By now the user may be speaking already, so this goes to what is used for that.
    private func remember(_ changes: [Learned.Change]) {
        let now = learned.learn(changes)
        packs.keep(learned)
        if !now.isEmpty { says("Keyless will remember", now.joined(separator: ", ")) }
        else if !learned.once.isEmpty { says("Correct it once more to remember", learned.once.joined(separator: ", ")) }
    }
}

/// From the sound to how far the picture moves; see Loudness.java. It gets used to the room and the voice.
final class Loudness {
    private static let still: Float = 8, voice: Float = 20, often = 20
    private var was = [Float](repeating: 34, count: often * 5 / 2), at = 0, even: Float = 34, top: Float = 0
    /// From 0 for the room to 1 for the loudest of the last moments.
    func of(_ s: [Float]) -> Float {
        let sum = s.reduce(0.0) { $0 + Double($1) * Double($1) }, now = Float(20 * log10(sqrt(sum / Double(max(1, s.count))) * 32768 + 1))
        even += (now - even) * 0.6
        at = (at + 1) % was.count
        was[at] = even
        let room = was.min()!
        top = max(max(now, room + Loudness.voice), top - 4 / Float(Loudness.often))
        return max(0, min(1, (now - room - Loudness.still) / (top - 4 - room - Loudness.still)))
    }
}
