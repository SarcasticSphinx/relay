import Foundation

// What Keyless does with the words that were heard, before they are typed. All of it is the same as on the phone, where each part is a class of its own
// (Slips.java, Marks.java, Ends.java, Proper.java, Roman.java, English.java, Names.java, Details.java, Words.java, Learned.java); tests/run.sh compares the two. The reasons for
// the rules are told there. Places in a text are counted in UTF-16, as in Java: Swift takes a Bangla letter and its vowel sign for one character.

/// A pattern, with the few things Java does with one.
struct Pat {
    struct Match {
        let text: NSString, found: NSTextCheckingResult
        var start: Int { found.range.location }
        var end: Int { found.range.location + found.range.length }
        func start(_ i: Int) -> Int { found.range(at: i).location }
        func end(_ i: Int) -> Int { found.range(at: i).location + found.range(at: i).length }
        func group(_ i: Int = 0) -> String { found.range(at: i).location == NSNotFound ? "" : text.substring(with: found.range(at: i)) }
    }
    let pattern: String
    private let r: NSRegularExpression
    init(_ pattern: String, _ anyCase: Bool = false) {
        self.pattern = pattern
        r = try! NSRegularExpression(pattern: pattern, options: anyCase ? .caseInsensitive : [])
    }
    func find(_ s: String, _ from: Int = 0) -> Match? {
        let n = s as NSString
        return r.firstMatch(in: s, options: [.withTransparentBounds, .withoutAnchoringBounds], range: NSRange(location: from, length: n.length - from)).map { Match(text: n, found: $0) }
    }
    func all(_ s: String) -> [Match] {
        let n = s as NSString
        return r.matches(in: s, range: NSRange(location: 0, length: n.length)).map { Match(text: n, found: $0) }
    }
    func replace(_ s: String, _ with: String) -> String { r.stringByReplacingMatches(in: s, range: NSRange(location: 0, length: (s as NSString).length), withTemplate: with) }
    /// Whether it fits the text as a whole.
    func whole(_ s: String) -> Match? { Pat("(?:" + pattern + ")\\z", r.options.contains(.caseInsensitive)).r.firstMatch(in: s, options: .anchored, range: NSRange(location: 0, length: (s as NSString).length)).map { Match(text: s as NSString, found: $0) } }
    func split(_ s: String) -> [String] {
        var o: [String] = [], at = 0
        for m in all(s) { o.append(s.sub(at, m.start)); at = m.end }
        o.append(s.from(at))
        while let l = o.last, l.isEmpty, o.count > 1 { o.removeLast() }
        return o
    }
}

extension String {
    var count16: Int { utf16.count }
    func sub(_ a: Int, _ b: Int) -> String { (self as NSString).substring(with: NSRange(location: a, length: b - a)) }
    func from(_ a: Int) -> String { (self as NSString).substring(from: a) }
    func ends(_ s: String) -> Bool { Array(utf16.suffix(s.count16)) == Array(s.utf16) }
    func starts(_ s: String) -> Bool { Array(utf16.prefix(s.count16)) == Array(s.utf16) }
    func swap(_ a: String, _ b: String) -> String { replacingOccurrences(of: a, with: b, options: .literal) }
    var strip: String { trimmingCharacters(in: .whitespacesAndNewlines) }
    var stripEnd: String { var v = Substring(self).unicodeScalars; while let l = v.last, CharacterSet.whitespacesAndNewlines.contains(l) { v.removeLast() }; return String(v) }
    var stripStart: String { var v = Substring(self).unicodeScalars; while let l = v.first, CharacterSet.whitespacesAndNewlines.contains(l) { v.removeFirst() }; return String(v) }
    var first1: Unicode.Scalar? { unicodeScalars.first }
    var startsUpper: Bool { first1?.properties.isUppercase ?? false }
    var startsLower: Bool { first1?.properties.isLowercase ?? false }
    /// With a capital letter at its start.
    var capital: String { guard let f = first1, f.properties.isLowercase else { return self }; return f.properties.titlecaseMapping + String(unicodeScalars.dropFirst()) }
}

func same(_ s: String) -> String { s.precomposedStringWithCanonicalMapping.swap("\u{200c}", "").swap("\u{200d}", "") }
private func words(_ s: String) -> Set<String> { Set(same(s).lowercased().split(whereSeparator: { $0 == " " || $0 == "|" }).map(String.init)) }

// MARK: - What slips in while somebody thinks

enum Slips {
    static let START: String = "(?<![\\p{L}\\p{M}\\p{N}'’@._-])"
    static let END: String = "(?![\\p{L}\\p{M}\\p{N}'’@_-])"
    static let GAP: String = "(?:\\s*,)?\\s+"
    static let MORE: String = "(?=\\s*,?\\s+[\\p{L}\\p{N}])"
    static let WHO: String = "আমি|আমার|আমরা|আমাদের|আমাকে|আমারে|তুমি|তোমার|তোমরা|তোমাকে|তোমাদের|তুই|তোর|তোকে|আপনি|আপনার|আপনারা|আপনাকে|তার|তাকে|তারা|ওর|এরা|ওরা|I|we|he|she|they"
    static let LITTLE: String = "কিন্তু|মানে|তো|যদি|তাহলে|তাইলে|কারণ|এবং|তারপর|তারপরে|এখন|তখন|যখন|the|a|an|to|and|but|of|my|your|our|their|if|with|from|for|at|because|I'm|we're|I've|I'll"
    static let NEXT: String = "একটু|একটা|কালকে|কাল|আজকে|আজ|এই|ওই|যে|না|কি|আর|it|you|this|that|is|was|were|are|can|could|will|would|should|have|had|has|do|did|think|want|need|mean|am|in|on|not|just"
    static let FIRST: String = "it|you|this|that|can|could|will|would|should|do|did|is|was|are|have|in|on|there"
    static let PAUSED: String = "এই|ওই|আর|একটা"
    static let AGAIN: Pat = Pat(START + "(" + same("(?:" + WHO + "|" + LITTLE + "|" + FIRST + ")(?:\\s+(?:" + WHO + "|" + LITTLE + "|" + NEXT + ")){0,3}?") + ")((?:" + GAP + "\\1)+)" + END + MORE, true)
    static let PAUSE: Pat = Pat(START + "(" + same(PAUSED) + ")(?:\\s*,\\s+\\1)+" + END + MORE, true)
    static let WHOM: Set<String> = words(WHO)
    static let ONE: Set<String> = words(FIRST)
    static let LINKS: Set<String> = words("কিন্তু|মানে|তো|যদি|তাহলে|তাইলে|কারণ|এবং|আর|যে|হ্যাঁ|না|but|and|so|because|if|that|then")
    static let SOUND: String = same("(?:u+m+|u+h+m*|erm+|উ+ম+্?|উম্ম+|উহ্?ম)")
    static let ALONE: Pat = Pat("(^|[।.?!]\\s*)" + SOUND + "\\s*[।.?!]+\\s*", true)
    static let UM: Pat = Pat("\\s*,?\\s*" + START + SOUND + "(?![\\p{L}\\p{M}\\p{N}'’@_-]|\\s+h[ua]h?\\b)\\s*,?", true)
    static let AH: Pat = Pat("(?<=[\\p{L}\\p{M}\\p{N}]{2}),?\\s+(?:a+h+|আহ?)\\s*,", true)
    private static let space = Pat("\\s+([,।.?!])"), stray = Pat("(^|[।?!.]\\s)[,।.]\\s*"), wide = Pat(" {2,}"), any = Pat("[\\p{L}\\p{N}]"), lone = Pat("^[\\s,]*\\p{L}(?!\\p{L})"), gaps = Pat("\\s+")

    static func clean(_ text: String) -> String {
        var t = same(text)
        let capital = t.startsUpper
        t = ALONE.replace(t, "$1")
        t = AH.replace(UM.replace(t, " "), " ")
        t = wide.replace(stray.replace(space.replace(t, "$1"), "$1"), " ").strip
        var at = 0
        while let m = AGAIN.find(t, at) {
            if slip(t, m) {
                t = t.sub(0, m.end(1)) + t.from(m.end)
                at = m.start
            } else { at = m.end(1) }
        }
        t = PAUSE.replace(t, "$1")
        if any.find(t) == nil { return "" }
        return capital ? t.capital : t
    }

    private static func slip(_ t: String, _ m: Pat.Match) -> Bool {
        let said = m.group(1).lowercased(), before = t.sub(0, m.start).stripEnd, word = gaps.split(said)[0]
        let begins = before.isEmpty || ",।.?!\n".unicodeScalars.contains(before.unicodeScalars.last!)
        if word == "a", lone.find(t.from(m.end)) != nil { return false }
        if ONE.contains(word) { return begins && said.contains(" ") }
        if begins || !WHOM.contains(word) || !m.group(2).contains(",") { return true }
        return LINKS.contains((before.components(separatedBy: " ").last ?? "").lowercased())
    }
}

// MARK: - Question marks, new lines and numbered lists

final class Marks {
    static let WORD: Pat = Pat("[\\u0980-\\u09e5\\u09f0-\\u09ff]+|[a-z]+")
    static let ASK: Set<String> = words("কি কী কখন কবে কোথায় কোথা কই কেন কেনো ক্যান ক্যানো কেমন কেমনে ক্যামনে ক্যামন কেম্নে কিভাবে কীভাবে কত কতো কতটা কতটুকু কতটুক কতক্ষণ কতক্ষন কতদিন কতদূর "
            + "কতজন কতগুলা কতগুলো কয়টা কয়টায় কয়টার কয়জন কয়দিন কার কাকে কারে কাদের কোন কোনটা কোনটার কোনটি কোনদিন কিসের কিসে কে কেডা নাকি")
    static let TELLS: Pat = Pat("(?<![\\u0980-\\u09ff])(" + same("জানি না|জানিনা|জানতাম না|জানে না|জানেনা|বুঝি না|বুঝিনা|বুঝলাম না|বুঝতে পার\\S* না|বুঝতেছি না|বুঝতেসি না|মনে নাই|মনে নেই|"
            + "মনে পড়ছে না|(কেন|কেনো|কেমন) (জানি|যেন)|(কি|কী) (যে|যেন)|(কোথায়|কবে|কে|কোন) যেন|দেখি (কি|কী)|দেখা যাক|(জিজ্ঞেস|জিজ্ঞাসা) কর\\S*|জিগাও|জানাবা|জানাবেন|জানাইয়ো|জানাইও|জানিও|জানায়ো|জানাবো|"
            + "জানাচ্ছি|জানার জন্য|সেটা|সেইটা|সেটাই|তাতে|তা নিয়ে|বলে (দিব|দেব)\\S*|বলতে (কি|কী)|দেখাবো|দেখাব|শিখাবো|বুঝাবো|আর (কি|কী)|আরকি|আমাকে (বলো|বইলো|বলবা)") + ")(?![\\u0980-\\u09ff])")
    static let NOT: Set<String> = words("না নাই নেই নাহ নয়")
    static let MUCH: Set<String> = words("সুন্দর ভালো মজা মজার কষ্ট কষ্টের বড় ছোট কিছু মানুষ কথা দিন বার রকম সহজ")
    static let SINCE: Set<String> = words("ধরে থেকে যাবৎ")
    static let STOP: Pat = Pat("([^।.?!\\n]+)[।.](?=\\s|$)")
    static let NUMBERS: [[String]] = [["এক", "ওয়ান", "one", "1", "১"], ["দুই", "টু", "two", "2", "২"], ["তিন", "থ্রি", "three", "3", "৩"], ["চার", "ফোর", "four", "4", "৪"], ["পাঁচ", "ফাইভ", "five", "5", "৫"],
            ["ছয়", "সিক্স", "six", "6", "৬"], ["সাত", "সেভেন", "seven", "7", "৭"], ["আট", "এইট", "eight", "8", "৮"], ["নয়", "নাইন", "nine", "9", "৯"], ["দশ", "টেন", "ten", "10", "১০"]]
    static let END: String = "(?![\\p{L}\\p{M}\\p{N}])[,:।.]?\\s*"
    static let START: String = "(?<![\\p{L}\\p{M}\\p{N}])"
    static let LINE: Pat = Pat("\\s*" + START + "(?:নিউ লাইন|নেক্সট লাইন|new line|next line|(?<!র )নতুন লাইন(?!\\s+(?:লাগ|নি|নে|দি|দে|টান|এর|আন|চা|কর|হ)))" + END, true)
    static let MARKS: [Pat] = NUMBERS.map { l in
        let n = "(?:" + same(l.joined(separator: "|")) + ")", mark = "(?:নম্বর|নাম্বার|number)"
        return Pat(START + "(?:" + n + "\\s+" + mark + "|" + mark + "\\s+" + n + ")" + END, true)
    }
    private static let marked = Pat("[।.?!,\\n]"), gaps = Pat("\\s+"), cuts = Pat("[\\s।.,]+"), ended = Pat("[।.?!\\n]\\z")

    static func asks(_ sentence: String) -> Bool {
        let t = same(sentence).lowercased(), w = WORD.all(t).map { $0.group() }
        if w.isEmpty || TELLS.find(t) != nil { return false }
        let n = w.count, not = NOT.contains(w[n - 1])
        for i in 0..<n {
            let now = w[i], next = i + 1 < n ? w[i + 1] : ""
            guard ASK.contains(now) else { continue }
            switch now {
            case same("নাকি"): if n == 1 || i < n - 2 { continue }
            case same("কে"): if n == 1 || not || i > 0 && w[i - 1] != now { continue }
            case same("কোন"): if i > 1 || n == 1 || w[(i + 1)...].contains(where: { NOT.contains($0) || $0.count16 > 2 && $0.ends("লে") }) { continue }
            case same("কত"), same("কতো"): if MUCH.contains(next) { continue }
            default: if SINCE.contains(next) { continue }
            }
            return true
        }
        return false
    }

    static func questions(_ text: String) -> String {
        if !text.strip.isEmpty, marked.find(text) == nil, gaps.split(text.strip).count <= 6, asks(text) { return text + "?" }
        let b = NSMutableString(string: text)
        for m in STOP.all(text) where asks(m.group(1)) { b.replaceCharacters(in: NSRange(location: m.end - 1, length: 1), with: "?") }
        return b as String
    }

    private var point = 0, held = ""

    func next(_ sentence: String) -> String {
        let now = sentence.precomposedStringWithCanonicalMapping
        var all = Marks.LINE.replace(held.isEmpty ? now : held + " " + now, "\n"), b = ""
        let waited = !held.isEmpty
        held = ""
        while point < Marks.MARKS.count, let m = Marks.MARKS[point].find(all) {
            let behind = all.from(m.end), lead = all.sub(0, m.start)
            if point == 0 {
                guard let two = Marks.MARKS[1].find(behind) else {
                    if waited || m.start > 0 && !Marks.ends(lead) { break }
                    held = all.from(m.start)
                    return (b + lead).stripEnd
                }
                if !Marks.points(behind.sub(0, two.start), behind.from(two.end)) { break }
            } else if behind.strip.isEmpty { break }
            let before = lead.stripEnd
            point += 1
            b += before + (before.isEmpty || Marks.ends(before) ? "\n" : "।\n") + "\(point). "
            all = behind.capital
        }
        return b + all
    }

    func rest() -> String { defer { held = "" }; return held }
    private static func ends(_ before: String) -> Bool { ended.find(before.stripEnd) != nil }
    private static func points(_ one: String, _ two: String) -> Bool {
        let a = cuts.split(one.strip), b = cuts.split(two.strip), last = a[a.count - 1]
        return a.count > 1 && !b[0].isEmpty && a[0] != b[0] && !["আর", "ও", "এবং", "and", "or", "বা"].contains(last)
    }
}

// MARK: - The mark at the end of a sentence, which waits until the next one is heard

final class Ends {
    private static let end = Pat("[।.?!,;:]+\\z"), last = Pat("[।.?!]\\s|\\n")
    /// The sentence as far as it was said, and the mark that waits behind it.
    private var so = "", nothing = false
    private(set) var mark = ""

    /// `behind` is the mark that both have between them when they are heard together; nil if nobody can tell.
    func know(_ behind: String?) {
        guard let behind, !own else { return }
        let ends = Ends.ends(behind), plain = behind == "." || behind == "।"
        if nothing ? ends && !Ends.ends(mark) : !ends || !Ends.ends(mark) || !plain { mark = behind }
    }

    /// The same for what was said a while later, but right behind the last sentence. `typed` is the mark that went in there, and `now` the one it has: whoever
    /// changed it wants it so. If nobody can tell, the sentence was over.
    func later(_ typed: String, _ now: String, _ behind: String?) {
        if now != typed { mark = now } else if behind != nil { know(behind) } else if mark.isEmpty, !so.isEmpty, !own { mark = stop }
    }
    private var stop: String { so.unicodeScalars.last { $0.properties.isAlphabetic }.map { $0.value >= 0x980 && $0.value <= 0x9ff } ?? false ? "।" : "." }

    /// What a field has between the words that went in last and the cursor: their mark, a space or nothing. Nil once there is anything else.
    static func between(_ field: String, _ words: String) -> String? {
        let f = bare(field), w = bare(words)
        return w > 0 && plain(field.sub(0, f)).ends(plain(words.sub(0, w))) ? field.from(f) : nil
    }
    /// Some apps turn a space or an apostrophe into one of their own.
    private static func plain(_ text: String) -> String { text.swap("\u{a0}", " ").swap("’", "'") }
    private static let marks = Set("।.?!,;:… \u{a0}".utf16)
    private static func bare(_ text: String) -> Int { text.count16 - text.utf16.reversed().prefix { marks.contains($0) }.count }

    /// A sentence of its own starts with a capital letter, also one that was heard together with the last one.
    func first(_ sentence: String) -> String { on ? sentence : sentence.prefix(1).uppercased() + sentence.dropFirst() }

    /// Whether what is said now goes on with the last sentence.
    var on: Bool { !so.isEmpty && !Ends.ends(mark) && !own }

    /// The next sentence, without the mark at its end. Whether it asks something is told from all of it.
    func next(_ sentence: String) -> String {
        let before = on && !sentence.starts("\n") ? so + mark + " " : "", all = Marks.questions(before + sentence)
        let end = Ends.end.find(all).map { max($0.start, before.count16) } ?? all.count16
        mark = all.from(end)
        so = all.sub(0, end)
        if let l = Ends.last.all(so).last { so = so.from(l.end) }
        nothing = false
        return all.sub(before.count16, end)
    }

    /// Nothing came of what was heard: it was only an "um".
    func skip() { nothing = true }

    /// Whether the sentence is over with it. After a comma it isn't.
    private static func ends(_ mark: String) -> Bool { mark.contains { "।.?!".contains($0) } }
    /// The user's address or number, said alone. It stands there without a mark.
    private var own: Bool { mark.isEmpty && so.unicodeScalars.last.map { $0.value >= 0xe000 && $0.value <= 0xf8ff } ?? false }
}

// MARK: - English as it is written

enum Proper {
    static let LIST: [String] = [
        "I I'm I've I'd I'll don't can't won't didn't doesn't isn't aren't wasn't weren't couldn't wouldn't shouldn't hasn't haven't hadn't mustn't ain't that's what's there's here's where's who's how's",
        "you're they're we've you've they've you'll they'll it'll that'll he's she's let's it's could've would've should've",
        "Monday Tuesday Wednesday Thursday Friday Saturday Sunday January February March April May June July August September October November December Christmas Ramadan Eid",
        "Dhaka Bangladesh Chattogram Chittagong Sylhet Khulna Rajshahi Barishal Barisal Rangpur Mymensingh Cumilla Comilla Gazipur Narayanganj Uttara Gulshan Banani Dhanmondi Mirpur Mohammadpur Farmgate Motijheel Bashundhara",
        "India Pakistan Nepal Bhutan Myanmar China Japan Korea Malaysia Singapore Thailand Indonesia Vietnam Dubai Qatar Oman Kuwait Bahrain Iran Iraq Israel Palestine Egypt Turkey Russia Ukraine Germany France Italy Spain",
        "Portugal England London Britain Ireland Europe Asia Africa America Canada Australia Brazil Argentina Mexico Kolkata Delhi Mumbai Saudi Arabia",
        "English Bangla Bengali Hindi Urdu Arabic Spanish French German Chinese Japanese Korean Indian Pakistani Bangladeshi American British European Asian Muslim Islam Islamic Hindu Christian Buddhist",
        "Facebook YouTube Google Gmail WhatsApp Instagram Messenger Telegram LinkedIn TikTok Twitter Snapchat Pinterest Reddit Discord Slack Zoom Netflix Spotify Amazon Microsoft Windows Android iPhone iPad iOS MacBook",
        "Samsung Xiaomi Redmi Nokia Huawei Pixel Chrome Wikipedia ChatGPT OpenAI Claude Gemini Canva Figma Photoshop PowerPoint GitHub WordPress Shopify PayPal Uber Foodpanda Pathao Daraz bKash Nagad Bluetooth Wi-Fi",
        "PDF SMS USB TV PC OTP GPS VPN ATM CEO HR CV API URL UK USA NID SSC HSC GPA CGPA BCS VIP DVD CD AC AI UI OK BBA MBA BSc MSc PhD FAQ QR"
    ]
    static let APART: [String] = ["its", "lets", "wont", "ill", "id", "ac", "ok", "turkey", "chrome", "pixel", "windows", "ai", "nagad", "amazon", "zoom", "slack", "discord", "messenger"]
    static let BOTH: Set<String> = Set<String>(["may", "march", "august"])
    static let IS: Set<String> = Set<String>(["a", "an", "the", "not", "ok", "okay", "my", "your", "our", "his", "their", "so", "too", "really", "just", "been", "going", "like", "me", "you", "now", "here", "there", "true", "raining",
            "possible", "because"])
    static let WILL: Set<String> = Set<String>(["be", "go", "do", "call", "send", "let", "see", "get", "come", "take", "try", "check", "tell", "give", "make", "pay", "wait", "meet", "text", "have", "need", "ask", "buy", "bring", "start", "finish",
            "talk", "think", "find", "help", "show", "write", "never", "just", "also"])
    static let NOT: Set<String> = Set<String>(["pathao", "nid", "ok"])
    static let END: Pat = Pat("(|y|r|e|te|er|ke|i|o)( .*)?")
    static let WORD: Pat = Pat("(?<![\\p{L}\\p{M}\\p{N}'\u{2019}@./_\\-])[A-Za-z]+(?:['\u{2019}][A-Za-z]+)?(?![\\p{L}\\p{M}\\p{N}'\u{2019}@/_\\-]|\\.[\\p{L}\\p{N}])")
    static let TIME: Pat = Pat("^ time (to|for)\\b")
    static let NEXT: Pat = Pat("^ ([A-Za-z]+)")
    static let BEFORE: Pat = Pat("(?:\\b(?:in|on|since|by|until|till|from|of|last|next|this|every|early|late|mid)|\\d(?:st|nd|rd|th)?) $", true)
    static let DAY: Pat = Pat("^ \\d")
    static let SOUNDS: [String] = ["আই", "I", "আইম", "I'm", "আ'ম", "I'm", "আইভ", "I've", "আইল", "I'll", "আই'ল", "I'll", "ডোন্ট", "don't", "ডোন্ড", "don't", "ডন্ট", "don't", "ক্যান্ট", "can't", "কান্ট", "can't", "ওন্ট", "won't", "ওয়ান্ট", "want", "ডিডন্ট", "didn't", "ডিডেন্ট", "didn't", "ডাজন্ট", "doesn't", "ডাজেন্ট", "doesn't", "ডাসেন্ট", "doesn't", "ডাজ্ন্ট", "doesn't", "ইজন্ট", "isn't", "ইজেন্ট", "isn't", "আরন্ট", "aren't", "ওয়াজন্ট", "wasn't", "ওয়াজেন্ট", "wasn't", "কুডন্ট", "couldn't", "উডন্ট", "wouldn't", "উডেন্ট", "wouldn't", "শুডন্ট", "shouldn't", "হ্যাভেন্ট", "haven't", "হ্যাভন্ট", "haven't", "হ্যাজেন্ট", "hasn't", "দ্যাটস", "that's", "দ্যাটস্", "that's", "হোয়াটস", "what's", "হোয়াটস্", "what's", "হোয়াট্স", "what's", "ইটস", "it's", "ইট্স", "it's", "ইটস্", "it's", "লেটস", "let's", "লেট্স", "let's", "লেটস্", "let's", "দেয়ারস", "there's", "ইউর", "your", "ইউ'র", "you're", "ইউআর", "you're", "দেয়ার", "there", "টুয়েসডে", "Tuesday", "টিউসডে", "Tuesday", "টুইসডে", "Tuesday", "ওয়েডনেসডে", "Wednesday", "ওয়েনসডে", "Wednesday", "ওয়েন্সডে", "Wednesday", "স্যাটারডে", "Saturday", "সাটারডে", "Saturday", "থার্সডে", "Thursday", "হোয়াটসঅ্যাপ", "WhatsApp", "হোয়াটসএপ", "WhatsApp", "হোয়াটস্যাপ", "WhatsApp", "ওয়াটসঅ্যাপ", "WhatsApp", "হোয়াটসআপ", "WhatsApp", "ইউকে", "UK", "এআই", "AI", "সিভি", "CV", "এটিএম", "ATM", "ভিপিএন", "VPN", "এপিআই", "API", "এসি", "AC", "এনআইডি", "NID", "টিকটক", "TikTok", "চ্যাটজিপিটি", "ChatGPT", "ওয়াইফাই", "Wi-Fi", "আইওএস", "iOS", "আইপ্যাড", "iPad", "গিটহাব", "GitHub", "উইন্ডোজ", "Windows"]
    static let WORDS: [String: String] = {
        var w: [String: String] = [:]
        for l in LIST { for x in l.split(separator: " ") { w[x.replacingOccurrences(of: "'", with: "").replacingOccurrences(of: "-", with: "").lowercased()] = String(x) } }
        for x in APART { w[x] = nil }
        w["ok"] = "OK"
        w["wont"] = "won't"
        return w
    }()
    static let CAPITALS = Set(LIST.flatMap { $0.split(separator: " ") }.filter { $0.count > 1 && $0 == $0.uppercased() }.map { $0.lowercased() })
    static let HEARD: [String: String] = Dictionary(stride(from: 0, to: SOUNDS.count, by: 2).map { (same(SOUNDS[$0]), SOUNDS[$0 + 1]) }, uniquingKeysWith: { $1 })
    private static let people: Set<String> = ["me", "you", "him", "her", "us", "them", "people", "users"]

    static func heard(_ word: String) -> String? { HEARD[word] }
    static func word(_ english: String) -> String { WORDS[english.swap("'", "").swap("\u{2019}", "").lowercased()] ?? english }
    static func always(_ low: String) -> String { BOTH.contains(low) ? low : word(low) }

    static func name(_ roman: String) -> String? {
        if roman == "i" { return "I" }
        if !NOT.contains(roman), let w = WORDS[roman] { return w }
        for at in min(roman.count16, 4)...roman.count16 {
            let head = roman.sub(0, at)
            if !NOT.contains(head), let w = WORDS[head], !w.contains("'"), END.whole(roman.from(at)) != nil { return w + roman.from(at) }
        }
        return nil
    }

    static func text(_ t: String) -> String {
        let b = NSMutableString(string: t)
        for m in WORD.all(t).reversed() {
            let w = m.group(), low = w.lowercased(), behind = t.from(m.end), before = t.sub(0, m.start), next = NEXT.find(behind)?.group(1).lowercased() ?? ""
            var now = word(w)
            if BOTH.contains(low) { now = BEFORE.find(before) != nil && next != "be" || DAY.find(behind) != nil ? WORDS[low]! : w }
            else if low == "i", next == "phone" { now = w }
            else if low == "its", IS.contains(next) || TIME.find(behind) != nil { now = "it's" }
            else if low == "lets", !next.isEmpty, !people.contains(next) { now = "let's" }
            else if low == "ill", WILL.contains(next) { now = "I'll" }
            if w.count16 > 1 && w == w.uppercased() || now == w.swap("\u{2019}", "'") { now = w }
            if w.startsUpper, now.contains("'") { now = now.capital }
            b.replaceCharacters(in: m.found.range, with: now)
        }
        return b as String
    }
}

// MARK: - Bangla in English letters

final class Roman {
    static let WORD: Pat = Pat("[\\u0980-\\u09e5\\u09f0-\\u09ff]+")
    static let START: Pat = Pat("(^|\n|[.?!]\\s+)([a-z])")
    static let ENDS: [[String]] = [["গুলোতে", "gulote"], ["গুলোর", "gulor"], ["গুলোকে", "guloke"], ["গুলো", "gulo"], ["গুলির", "gulir"], ["গুলি", "guli"],
            ["টাতে", "tate"], ["টার", "tar"], ["টাকে", "take"], ["টা", "ta"], ["টির", "tir"], ["টি", "ti"], ["দের", "der"], ["ের", "er"], ["তে", "te"], ["কে", "ke"],
            ["র", "r"], ["ে", "e"], ["ও", "o"], ["ই", "i"]]
    static let WHO: [[String]] = [["িলাম", "ilam"], ["িলেন", "ilen"], ["িলে", "ila"], ["িলি", "ili"], ["িলো", "ilo"], ["িল", "ilo"], ["িস", "os"], ["েন", "en"], ["ি", "i"], ["ে", "e"], ["ো", "o"], ["", "o"]]
    static let BRIEF: [String: String] = ["amar": "amr", "tomar": "tmr", "tumi": "tmi", "amake": "amk", "tomake": "tmk", "onek": "onk", "ekhon": "ekhn", "abar": "abr", "hobe": "hbe", "valo": "vlo", "keno": "kno", "kemon": "kmn", "koto": "kto", "emon": "emn", "please": "pls", "message": "msg", "problem": "prblm", "friend": "frnd", "phone": "phn"]
    static let VERB: [String] = ["হয়ে", "hoi", "গিয়ে", "ge", "গে", "ge", "দিয়ে", "di", "নিয়ে", "ni", "খেয়ে", "khai", "পেয়ে", "pai", "চেয়ে", "chai", "গেয়ে", "gai", "এসে", "ai", "শুয়ে", "shui", "ধুয়ে", "dhui", "রয়ে", "roi", "হই", "hoi", "দি", "di", "নি", "ni", "খাই", "khai", "পাই", "pai", "চাই", "chai", "আই", "ai", "গেয়ে", "gai", "বয়ে", "boi", "সয়ে", "shoi", "কয়ে", "koi", "কই", "koi"]
    static let VERBS: [String: String] = Dictionary(stride(from: 0, to: VERB.count, by: 2).map { (same(VERB[$0]), VERB[$0 + 1]) }, uniquingKeysWith: { $1 })
    private static let ENGLISH: Character = "\u{1}"
    /// An ending, as Java would compare it, and how it is written.
    private static let ending: [(String, String)] = ENDS.map { (same($0[0]), $0[1]) }
    private let list: [UInt8], lines: [Int32]
    private var letters: [String: [String: Int]] = [:], seen: [String: Int] = [:], ways: [UInt16: [(out: String, key: String)]] = [:]
    private let english: English
    var sign = "ch", spoken = true, brief = false

    init(list: Data, letters: Data, english: Data) {
        self.list = [UInt8](list)
        self.english = English(english)
        var l: [Int32] = [0]
        for (i, b) in self.list.enumerated() where b == 10 { l.append(Int32(i + 1)) }
        l.append(Int32(self.list.count + 1))
        lines = l
        for line in String(decoding: letters, as: UTF8.self).components(separatedBy: "\n") where !line.isEmpty {
            let p = line.components(separatedBy: "\t"), n = Int(p[3])!
            self.letters[p[0], default: [:]][p[1] + p[2]] = n
            seen[p[0], default: 0] += n
            if p[0].isEmpty { ways[p[1].utf16.first!, default: []].append((p[2], p[1] + p[2])) }
        }
    }

    private func find(_ word: String) -> [String]? {
        let w = Array(word.utf8)
        var low = 0, high = lines.count - 2
        while low <= high {
            let m = (low + high) / 2, at = Int(lines[m]), end = Int(lines[m + 1]) - 1
            var i = 0, c = 0
            while c == 0 {
                let x = at + i < end && list[at + i] != 9 ? Int(list[at + i]) : -1, y = i < w.count ? Int(w[i]) : -1
                if x < 0 && y < 0 { return String(decoding: list[(at + i + 1)..<end], as: UTF8.self).components(separatedBy: "\t") }
                c = x - y
                i += 1
            }
            if c < 0 { low = m + 1 } else { high = m - 1 }
        }
        return nil
    }

    func knows(_ word: String) -> Bool { find(word) != nil }

    /// Whether it is an English word that stands there in Bangla letters, as far as the lists know.
    private func borrowed(_ word: String) -> Bool {
        let f = find(word)
        return f.map { $0.count > 1 } ?? false || Proper.heard(word) != nil || f == nil && open(word).first == Roman.ENGLISH
    }
    /// How English a sentence is, in whichever letters it stands there: 1 where all of its words are, less for each that isn't or that is Bangla.
    func english(_ text: String) -> Double {
        var all = 0, english = 0, bangla = 0
        for w in Learned.split(text) where !w.unicodeScalars.contains(where: { $0.properties.generalCategory == .decimalNumber }) {
            all += 1
            if !Names.bangla(w) || borrowed(w) { english += 1 } else if knows(w) { bangla += 1 }
        }
        return all < 3 ? 0 : Double(english - bangla) / Double(all)
    }

    private static let SIGNS: [UInt8: [[UInt8]]] = ["C": ["ch", "c", "s"], "X": ["s", "ch", "c"], "H": ["ch", "c"], "V": ["v", "bh"], "A": ["e", "a"]].reduce(into: [:]) { $0[Character($1.key).asciiValue!] = $1.value.map { Array($0.utf8) } }
    private var backs: [String: [String]] = [:]
    private let lock = NSLock()

    /// The Bangla words of the list that are written like this, whichever way somebody spells their signs.
    func back(_ written: String) -> [String] {
        lock.withLock {
            let w = written.lowercased()
            if let all = backs[w] { return all }
            let is_ = Array(w.utf8)
            var all: [String] = []
            for i in 0..<(lines.count - 1) where all.count < 12 {
                let at = Int(lines[i]), end = Int(lines[i + 1]) - 1
                var tab = at
                while tab < end, list[tab] != 9 { tab += 1 }
                var stop = min(tab + 1, end)
                while stop < end, list[stop] != 9 { stop += 1 }
                if tab < end, alike(tab + 1, stop, is_, 0) { all.append(String(decoding: list[at..<tab], as: UTF8.self)) }
            }
            backs[w] = all
            return all
        }
    }
    private func alike(_ from: Int, _ end: Int, _ is_: [UInt8], _ start: Int) -> Bool {
        var at = from, j = start
        while at < end {
            guard let ways = Roman.SIGNS[list[at]] else {
                if j == is_.count || (list[at] >= 65 && list[at] <= 90 ? list[at] + 32 : list[at]) != is_[j] { return false }
                j += 1
                at += 1
                continue
            }
            return ways.contains { is_[j...].starts(with: $0) && alike(at + 1, end, is_, j + $0.count) }
        }
        return j == is_.count
    }

    private func verb(_ w: String) -> String? {
        if w == same("নেই") { return "nai" }
        let causes = same("িয়ে")
        for e in Roman.WHO {
            let end = "ছ" + e[0]
            guard w.ends(end) else { continue }
            let stem = w.sub(0, w.count16 - end.count16)
            var now = Roman.VERBS[stem]
            if now == nil, stem.ends(causes), stem.count16 > causes.count16 + 1 { now = open(stem.sub(0, stem.count16 - causes.count16) + "া") + "i" }
            if now == nil, stem.ends("তে"), stem.count16 > 3 { now = open(stem) }
            if now == nil, stem.ends("ে"), stem.count16 > 2, !stem.ends(same("য়ে")) {
                let all = open(w) as NSString, at = all.range(of: "eC", options: [.backwards, .literal])
                if at.location != NSNotFound, at.location > 0 { now = all.substring(to: at.location) }
            }
            return now.map { $0 + "s" + e[1] }
        }
        return nil
    }

    func word(_ w: String) -> String {
        let v = (spoken ? verb(w) : nil) ?? open(w)
        if v.first == Roman.ENGLISH {
            let e = String(v.dropFirst())
            return brief ? Roman.BRIEF[e] ?? e : e
        }
        var b = ""
        for c in v {
            switch c {
            case "C": b += sign
            case "X": b += sign == "s" ? "s" : "c"
            case "H": b += sign == "c" ? "c" : "ch"
            case "V": b += "v"
            case "A": b += "e"
            default: b.append(c)
            }
        }
        return brief ? Roman.BRIEF[b] ?? b : b
    }

    private static let CLOSE: Float = -2
    private static let OF = same("ের")
    private static func joins(_ stem: String, _ end: String) -> Bool {
        let c = stem.utf16.last!, vowel = !(c >= 0x995 && c <= 0x9b9 || c == 0x9bc)
        switch end {
        case "\u{9b0}": return vowel
        case "\u{9c7}", "\u{987}", "\u{993}", "\u{9c7}\u{9b0}": return !vowel
        default: return true
        }
    }
    private static func apart(_ end: String) -> String { end == "r" ? end : " " + end }

    private func open(_ w: String) -> String {
        let mark = String(Roman.ENGLISH)
        if let own = Proper.heard(w) { return mark + own }
        for (end, as_) in Roman.ending where w.ends(end) && w.count16 - end.count16 > 2 {
            let stem = w.sub(0, w.count16 - end.count16)
            if Roman.joins(stem, end), let own = Proper.heard(stem) { return mark + own + Roman.apart(as_) }
        }
        if let f = find(w) { return Proper.name(f[0]).map { mark + $0 } ?? f[0] }
        let way = spell(w), all = english.guess(w, way.p)
        var best = all, behind = ""
        for (end, as_) in Roman.ending where w.ends(end) && w.count16 - end.count16 >= 3 {
            let stem = w.sub(0, w.count16 - end.count16)
            guard Roman.joins(stem, end) else { continue }
            if let f = find(stem) {
                if f.count > 1, all == nil || all!.fits < Roman.CLOSE || end == Roman.OF { return mark + Proper.word(f[1]) + Roman.apart(as_) }
                if let n = Proper.name(f[0]) { return mark + n + as_ }
                if all == nil || all!.sure < 0 ? end.count16 > 1 : all!.fits < Roman.CLOSE { return f[0] + as_ }
                continue
            }
            if let g = english.guess(stem, spell(stem).p), g.sure > 0, best == nil || g.fits - 1 > best!.fits {
                best = g
                behind = Roman.apart(as_)
            }
        }
        return best.map { $0.sure > 0 ? mark + Proper.word($0.word) + behind : way.out } ?? way.out
    }

    private struct Way { var p: Double, out: String, before: String, last: String }

    private func spell(_ w: String) -> Way {
        var best = [Way(p: 0, out: "", before: "^|", last: "^|")]
        for c in Array(w.utf16) + [36] {
            var next: [Way] = []
            let options = ways[c] ?? [("", String(utf16CodeUnits: [c], count: 1))]
            for b in best {
                let tables = ["", b.last, b.before + b.last].map { ($0, letters[$0]) }
                for r in options {
                    var p = 1e-6
                    for (h, x) in tables {
                        guard let x else { break }
                        p = (Double(x[r.key] ?? 0) + Double(x.count) * p) / Double(seen[h]! + x.count)
                    }
                    next.append(Way(p: b.p + Foundation.log(p), out: b.out + r.out, before: b.last, last: r.key + "|"))
                }
            }
            best = Array(next.enumerated().sorted { $0.element.p != $1.element.p ? $0.element.p > $1.element.p : $0.offset < $1.offset }.prefix(8).map(\.element))
        }
        return best[0]
    }

    private static let know = Pat("n't no(?!\\p{L})"), worry = Pat("n't ori(?!\\p{L})")

    func text(_ t: String, _ on: Bool = false) -> String {
        let s = same(t).swap("।", "."), b = NSMutableString(string: s)
        for m in Roman.WORD.all(s).reversed() { b.replaceCharacters(in: m.found.range, with: word(m.group())) }
        for i in 0..<10 { b.replaceOccurrences(of: String(UnicodeScalar(0x9e6 + i)!), with: String(i), options: .literal, range: NSRange(location: 0, length: b.length)) }
        let o = NSMutableString(string: Roman.worry.replace(Roman.know.replace(b as String, "n't know"), "n't worry"))
        for m in Roman.START.all(o as String) where !on || m.start(2) > 0 { o.replaceCharacters(in: m.found.range(at: 2), with: m.group(2).uppercased()) }
        return o as String
    }
}

// MARK: - The English word behind one in Bangla letters

final class English {
    struct Guess { let word: String, fits: Float, sure: Double }
    private struct Match { let word: Int, fits: Float, often: Float }
    private static let NEVER: Float = -11.5, LETTER: Float = -1.5
    private var words: [String] = [], sounds: [[UInt8]] = [], often: [Float] = [], ways: [[UInt16]: [Float]] = [:]
    private let rule: [Double]
    private var kinds = 0, oftenest: Float = -99

    init(_ list: Data) {
        let all = String(decoding: list, as: UTF8.self), a = all.range(of: "\n\n")!, b = all.range(of: "\n\n", range: a.upperBound..<all.endIndex)!
        rule = all[..<a.lowerBound].split(separator: "\t").map { Double($0)! }
        let w = all[a.upperBound..<b.lowerBound].split(separator: "\n").map { $0.components(separatedBy: "\t") }
        for p in w { kinds = max(kinds, Int(p[0].utf8.first!) - 64) }
        for p in w {
            let k = Array(p[1].utf16)
            ways[k, default: [Float](repeating: English.NEVER + English.LETTER * Float(k.count), count: kinds)][Int(p[0].utf8.first!) - 65] = Float(Int(p[2])!) / 100
        }
        for l in all[b.upperBound...].utf8.split(separator: 10) {
            let p = l.split(separator: 9, omittingEmptySubsequences: false), o = Float(Int(String(p[2])!)!) / 100
            sounds.append(p[0].map { $0 - 65 })
            words.append(String(p[1])!)
            often.append(o)
            oftenest = max(oftenest, o)
        }
    }

    private static let yaa = Pat("[\u{985}\u{98f}\u{986}]?\u{9cd}\u{9af}\u{9be}")
    static func sound(_ word: String) -> [UInt16] {
        var w = same(word)
        for (a, b) in [("\u{9a1}\u{9bc}", "\u{9f1}"), ("\u{9a2}\u{9bc}", "\u{9f1}"), ("\u{9dc}", "\u{9f1}"), ("\u{9dd}", "\u{9f1}"), ("\u{9af}\u{9bc}", "\u{9f0}"), ("\u{9df}", "\u{9f0}")] { w = w.swap(a, b) }
        w = yaa.replace(w, "\u{98c}").swap("\u{9cd}\u{9af}", "")
        var b: [UInt16] = [], joined = false
        for c in w.utf16 {
            let s: UInt16
            switch c {
            case 0x986: s = 0x9be
            case 0x987, 0x988, 0x9c0: s = 0x9bf
            case 0x989, 0x98a, 0x9c2: s = 0x9c1
            case 0x98b: s = 0x9c3
            case 0x98f: s = 0x9c7
            case 0x990: s = 0x9c8
            case 0x993: s = 0x9cb
            case 0x994: s = 0x9cc
            case 0x9a3, 0x99e: s = 0x9a8
            case 0x9b7: s = 0x9b6
            case 0x9af: s = 0x99c
            case 0x9ce: s = 0x9a4
            case 0x999: s = 0x982
            case 0x9cd: s = 1
            case 0x983, 0x981: s = 0
            default: s = c
            }
            if s == 1 { joined = true }
            if s < 2 { continue }
            var last = b.last ?? 0
            if consonant(s), consonant(last), !joined { last = 0x985; b.append(last) }
            joined = false
            if last != s { b.append(s) }
        }
        return b
    }
    private static func consonant(_ c: UInt16) -> Bool { c >= 0x995 && c <= 0x9b9 || c == 0x9f1 }

    /// The best word for this sound, at least as good as `least`.
    private func find(_ s: [UInt16], _ most: Float) -> Match? {
        let m = s.count
        if m == 0 || m > 30 { return nil }
        var least = most, best: Match?
        var fit = [Float](repeating: 0, count: 4 * (m + 1) * kinds)
        for j in 0...m { for k in 0...min(3, j) {
            let x = ways[Array(s[(j - k)..<j])], none = English.NEVER + English.LETTER * Float(k)
            for z in 0..<kinds { fit[(4 * j + k) * kinds + z] = x?[z] ?? none }
        } }
        let wide = m + 1
        var rows = [Float](repeating: -1e9, count: 64 * wide)
        rows[0] = 0
        var before: [UInt8] = [], dead = 99
        rows.withUnsafeMutableBufferPointer { rows in fit.withUnsafeBufferPointer { fit in
            for i in 0..<words.count {
                let w = sounds[i]
                var eq = 0
                while eq < before.count, eq < w.count, w[eq] == before[eq] { eq += 1 }
                before = w
                if eq >= dead { continue }
                dead = 99
                for d in eq..<max(eq, w.count) {
                    let from = d * wide, to = from + wide, z = Int(w[d])
                    var top: Float = -1e9
                    for j in 0...m {
                        var b = rows[from + j] + fit[4 * j * kinds + z]
                        var k = 1
                        while k <= 3, k <= j { b = max(b, rows[from + j - k] + fit[(4 * j + k) * kinds + z]); k += 1 }
                        rows[to + j] = b
                        top = max(top, b)
                    }
                    if top < least { dead = d + 1; break }
                }
                if dead != 99 { continue }
                let fits = rows[w.count * wide + m]
                if fits < least { continue }
                let found = Match(word: i, fits: fits, often: often[i])
                if let b = best, b.fits + b.often >= fits + often[i] { continue }
                best = found
                least = max(least, fits + often[i] - oftenest)
            }
        } }
        return best
    }

    func guess(_ w: String, _ likely: Double) -> Guess? {
        let s = English.sound(w), n = Double(s.count + 1)
        guard let m = find(s, -1.6 * Float(s.count + 3)) else { return nil }
        let odd: Set<UInt16> = [0x983, 0x981, 0x9a3, 0x9b7, 0x999, 0x99e, 0x9a2, 0x9c3, 0x9c8, 0x9cc]
        let bangla = w.utf16.contains { odd.contains($0) }, english = w.utf16.contains { $0 == 0x9a1 || $0 == 0x99f }
        let v: [Double] = [Double(m.fits / Float(n)), Double(m.fits), Double(m.often), likely / n, likely, n, Double(m.fits) - likely, bangla ? 1 : 0, english ? 1 : 0, 1]
        return Guess(word: words[m.word], fits: m.fits, sure: zip(rule, v).reduce(0) { $0 + $1.0 * $1.1 })
    }
}

// MARK: - The user's own names

final class Names {
    static let BANGLA: [String] = ["ক", "k", "খ", "k", "গ", "g", "ঘ", "g", "ঙ", "n", "চ", "c", "ছ", "c", "জ", "j", "ঝ", "j", "ঞ", "n", "ট", "t", "ঠ", "t", "ড", "d", "ঢ", "d", "ণ", "n", "ত", "t", "থ", "t", "দ", "d",
            "ধ", "d", "ন", "n", "প", "p", "ফ", "f", "ব", "b", "ভ", "v", "ম", "m", "য", "j", "র", "r", "ল", "l", "শ", "s", "ষ", "s", "স", "s", "হ", "h", "ৎ", "t", "ং", "n", "া", "a", "ি", "i", "ী", "i", "ু", "u", "ূ", "u",
            "ৃ", "ri", "ে", "e", "ৈ", "oi", "ো", "o", "ৌ", "ou", "অ", "o", "আ", "a", "ই", "i", "ঈ", "i", "উ", "u", "ঊ", "u", "ঋ", "ri", "এ", "e", "ঐ", "oi", "ও", "o", "ঔ", "ou"]
    static let ALIKE: [[String]] = [["chh", "c"], ["ch", "c"], ["sh", "s"], ["ph", "f"], ["bh", "v"], ["kh", "k"], ["gh", "g"], ["th", "t"], ["dh", "d"], ["jh", "j"], ["ck", "k"], ["oo", "u"], ["ee", "i"], ["q", "k"], ["z", "j"],
            ["w", "o"], ["y", "i"], ["x", "ks"]]
    static let ENDS: [String] = ["er", "ke", "der", "ta", "r"]
    static let SIGNED: [String] = ["ের", "কে", "দের", "টা", "তে", "র"]
    static let OFTEN = 3, SURE = 9
    private static let signs: [UInt16: String] = Dictionary(stride(from: 0, to: BANGLA.count, by: 2).map { (BANGLA[$0].utf16.first!, BANGLA[$0 + 1]) }, uniquingKeysWith: { $1 })
    private static let whose = Pat("['’]s$"), soft = Pat("c(?=[eiy])"), twice = Pat("(.)\\1+"), word = Pat("[\\p{L}\\p{M}]+")
    private let everydayWords: Set<String>
    /// The name as the user writes it, and how often they typed it, the oldest first.
    private(set) var order: [String] = [], all: [String: Int] = [:]
    var own: [String] = [], english: Words?
    private var sounds: [String: String] = [:]

    init(_ everyday: Set<String>) { everydayWords = everyday }
    func set(_ name: String, _ times: Int) { if all.updateValue(times, forKey: name) == nil { order.append(name) } }

    static func bangla(_ w: String) -> Bool { w.utf16.contains { $0 >= 0x980 && $0 <= 0x9ff } }

    static func sound(_ word: String) -> String {
        var w = whose.replace(same(word).lowercased(), "")
        for a in ["অ্যা", "এ্যা", "্যা"] { w = w.swap(a, "a") }
        w = soft.replace(w.swap("্য", ""), "s").swap("\u{9af}\u{9bc}", "i").swap("\u{9a1}\u{9bc}", "r").swap("\u{9a2}\u{9bc}", "r")
        var b = ""
        for c in w.utf16 { if let s = signs[c] { b += s } else if c >= 97 && c <= 122 { b.unicodeScalars.append(UnicodeScalar(c)!) } }
        for a in ALIKE { b = b.swap(a[0], a[1]) }
        return twice.replace(b, "$1")
    }
    private func known(_ name: String) -> String {
        if let s = sounds[name] { return s }
        let s = Names.sound(name)
        sounds[name] = s
        return s
    }

    static func bones(_ word: String) -> String { String(String.UnicodeScalarView(sound(word).unicodeScalars.filter { !"aeiou".unicodeScalars.contains($0) })).swap("s", "c") }

    private static func vowel(_ c: UInt8) -> Bool { c == 97 || c == 101 || c == 105 || c == 111 || c == 117 }

    static func far(_ one: String, _ two: String) -> Double {
        let a = Array(one.utf8), b = Array(two.utf8)
        var p = [0.0]
        for y in b { p.append(p.last! + (vowel(y) ? 0.5 : 1)) }
        for x in a {
            var left = p[0]
            let cost = vowel(x) ? 0.5 : 1
            p[0] += cost
            for j in 1..<max(1, p.count) {
                let y = b[j - 1], up = p[j]
                p[j] = min(min(up + cost, p[j - 1] + (vowel(y) ? 0.5 : 1)), left + (x == y ? 0 : vowel(x) && vowel(y) ? 0.5 : 1))
                left = up
            }
        }
        return p[b.count]
    }

    private static func near(_ heard: String, _ name: String, _ wide: Bool) -> Bool {
        let n = min(heard.utf8.count, name.utf8.count)
        if wide { return n >= 4 && far(heard, name) <= max(1.5, 0.4 * Double(max(heard.utf8.count, name.utf8.count))) }
        if n < 5 || heard.utf8.first != name.utf8.first { return heard == name && n > 2 }
        if heard != name, only(heard, name) || only(name, heard) || n < 6 && heard.dropLast() == name.dropLast() { return false }
        return far(heard, name) <= (n >= 7 ? 1 : 0.5)
    }
    private static func only(_ one: String, _ longer: String) -> Bool { longer.utf8.count == one.utf8.count + 1 && longer.hasPrefix(one) && vowel(longer.utf8.last!) }

    func everyday(_ word: String) -> Bool { everydayWords.contains(same(word).lowercased()) }
    func fits(_ word: String) -> Bool { word.count16 >= 3 && word.count16 <= 24 && Names.word.whole(word) != nil && !everyday(word) }
    func sure(_ name: String) { if fits(name) { set(name, Names.SURE) } }
    func seen(_ name: String) { if fits(name) { set(name, max(all[name] ?? 0, min(Names.OFTEN, (all[name] ?? 0) + 1))) } }
    private func counts(_ name: String) -> Bool { all[name]! >= (english?.often(name.lowercased()) ?? false ? Names.SURE : Names.OFTEN) }
    /// Whether the user gave this word its capital letter.
    func theirs(_ name: String) -> Bool { all[name] ?? 0 >= Names.SURE }
    private func candidates(_ heard: String, _ any: Bool) -> [String] {
        let b = Names.bangla(heard)
        return (own + order.filter(counts)).filter { any || Names.bangla($0) == b }
    }

    func find(_ heard: String, _ any: Bool) -> String? { find(heard, any, false, true) }
    /// The one that is least far from it, though it may be none of them. Only the sound can tell.
    func perhaps(_ heard: String, _ any: Bool, _ ends: Bool) -> String? { find(heard, any, true, ends) }
    private func find(_ heard: String, _ any: Bool, _ wide: Bool, _ ends: Bool) -> String? {
        if own.isEmpty && all.isEmpty || everyday(heard) { return nil }
        let s = Names.sound(heard), low = same(heard).lowercased()
        var best: String?, least = 9.0
        for name in candidates(heard, any) {
            if name.lowercased() == heard.lowercased() { return name }
            let n = known(name)
            if Names.near(s, n, wide), Names.far(s, n) < least { least = Names.far(s, n); best = name }
            for e in !ends ? [] : Names.bangla(heard) ? Names.SIGNED : Names.ENDS where low.ends(e) && low.count16 - e.count16 >= 3 {
                let stem = Names.sound(low.sub(0, low.count16 - e.count16))
                if Names.near(stem, n, wide), Names.far(stem, n) + 0.1 < least {
                    least = Names.far(stem, n) + 0.1
                    best = name + (Names.bangla(e) && !Names.bangla(name) ? " " : "") + e
                }
            }
        }
        return best
    }

    func find(_ one: String, _ two: String, _ any: Bool) -> String? { find(one, two, any, 0.5) }
    /// The same where they may be something else: tidy ASR. Only the sound can tell.
    func perhaps(_ one: String, _ two: String) -> String? { find(one, two, false, 1) }
    private func find(_ one: String, _ two: String, _ any: Bool, _ most: Double) -> String? {
        if everyday(one) && everyday(two) || one.count16 < 2 { return nil }
        let s = Names.sound(one + two)
        return candidates(one, any).first { let n = known($0); return n.utf8.count >= 6 && s.utf8.count >= 6 && s.utf8.first == n.utf8.first && Names.far(s, n) <= most }
    }
}

// MARK: - What the user saved about themself

final class Details {
    static let MY: String = "(?:my[\\s-]+|(?:মাই|আমার)[\\s-]*)"
    static let IS: String = "(?:is|at|on|ইজ|হলো|হল|হচ্ছে|হইলো|হইতেছে|অ্যাট)"
    static let TYPE: String = "(?:(?:type|write|insert|paste|টাইপ|ইনসার্ট)[\\s]+)?"
    static let TYPED: String = "(?:\\s+(?:লেখো|লিখো|লেখ|লিখ|লিখে দাও|বসাও|টাইপ করো))?"
    static let AND: String = "(?:\\s*,\\s*(?:(?:and|আর|এবং|ও)\\s+)?|\\s+(?:and|আর|এবং|ও|অ্যান্ড)\\s+)"
    static let SENTENCE: Pat = Pat("([^।.?!\\n]+)([।.?!]*)")
    static let ASKS: Pat = Pat("^\\s*(?:what|what's|which|where|is|হোয়াট)\\b", true)
    static let SAID: [(String, String)] = [
        ("email", MY + "(?:e[\\s-]?mail|mail|ই[\\s-]?মেইল|ই[\\s-]?মেল|ইমেল|মেইল|মেল|জি[\\s-]?মেইল|gmail)(?:[\\s-]+(?:address|a dress|id|অ্যাড্রেস|এড্রেস|অ্যাড্রেসটা|আইডি|ঠিকানা))?"),
        ("phone", MY + "(?:(?:phone|mobile|cell|contact|ফোন|মোবাইল|কন্টাক্ট|কন্ট্যাক্ট)[\\s-]+)?(?:number|নম্বর|নাম্বার|নাম্বারটা|নম্বরটা)"),
        ("name", MY + "(?:full|ফুল|পুরো|পুরা|সম্পূর্ণ)[\\s-]+(?:name|নেম|নেইম|নাম|নামটা)"),
        ("address", MY + "(?:(?:home|হোম|বাসার|বাড়ির)[\\s-]+)?(?:address|a dress|অ্যাড্রেস|এড্রেস|ঠিকানা|ঠিকানাটা)")
    ]
    private static let said = Dictionary(uniqueKeysWithValues: SAID)
    private static let sign = "[\u{e000}-\u{f8ff}]", first: UInt32 = 0xe000
    private static let only = Pat(TYPE + "(" + sign + "(?:" + same(AND) + sign + ")*)" + same(TYPED), true), last = Pat(".*\\s" + same(IS) + "\\s+(" + sign + ")", true)
    private static let gaps = Pat("[\\s-]+"), signs = Pat(sign), cuts = Pat("[\\s.,]+")
    /// In the order of their keys.
    var all: [(key: String, text: String)] = []

    private static func pattern(_ key: String) -> Pat { Pat(same(said[key] ?? NSRegularExpression.escapedPattern(for: key)), true) }

    func mark(_ text: String) -> String {
        if all.isEmpty { return text }
        var b = "", any = false
        for m in Details.SENTENCE.all(same(text)) {
            let s = m.group(1), lead = String(s.unicodeScalars.prefix(s.unicodeScalars.count - s.stripStart.unicodeScalars.count))
            let now = m.group(2).contains("?") || Details.ASKS.find(s) != nil ? nil : sentence(s.strip)
            if now != nil { any = true }
            b += now.map { lead + $0 } ?? m.group()
        }
        return any ? b : text
    }

    private func sentence(_ s: String) -> String? {
        for (i, d) in all.enumerated() where Details.said[d.key] == nil && Details.close(s, d.key) { return sign(i) }
        var t = s
        for (i, d) in all.enumerated() where Details.said[d.key] != nil { t = Details.pattern(d.key).replace(t, sign(i)) }
        if t == s { return nil }
        if let m = Details.only.whole(t) { return m.group(1) }
        guard Details.last.whole(t) != nil else { return nil }
        for (i, d) in all.enumerated() where Details.said[d.key] != nil {
            if let m = Pat("(.*\\s)" + Details.pattern(d.key).pattern, true).whole(s) { return m.group(1) + sign(i) }
        }
        return nil
    }
    private func sign(_ i: Int) -> String { String(UnicodeScalar(Details.first + UInt32(i))!) }

    private static func close(_ said: String, _ key: String) -> Bool {
        let a = Names.sound(gaps.replace(said, "")), b = Names.sound(gaps.replace(key, ""))
        return said.lowercased() == key.lowercased() || b.count > 3 && !a.isEmpty && a.first == b.first && Names.far(a, b) <= Double(b.count) * 0.12
    }

    func fill(_ text: String) -> String {
        var b = ""
        for c in text.unicodeScalars { if c.value >= Details.first, c.value < Details.first + UInt32(all.count) { b += all[Int(c.value - Details.first)].text } else { b.unicodeScalars.append(c) } }
        return b
    }
    static func without(_ text: String) -> String { signs.replace(text, "") }
    var names: [String] { Details.cuts.split(all.first { $0.key == "name" }?.text ?? "").filter { $0.count16 > 2 } }
}

// MARK: - The English words there are

/// What was heard and is none of them was misheard, so nobody meant it.
final class Words {
    private let list: [UInt8]
    init(_ list: Data) { self.list = [UInt8](list) }

    /// Whether people use it a lot, so that its capital letter says little: Copied, but not Keyless. Those are in the list once more, with a star.
    func often(_ word: String) -> Bool { has("*" + word) }
    func has(_ word: String) -> Bool {
        let w = Array(word.utf8)
        var low = 0, high = list.count
        while low < high {
            var from = (low + high) / 2, to = from
            while from > low, list[from - 1] != 10 { from -= 1 }
            while to < high, list[to] != 10 { to += 1 }
            let x = list[from..<to]
            if x.elementsEqual(w) { return true }
            if x.lexicographicallyPrecedes(w) { low = to + 1 } else { high = from }
        }
        return false
    }
}

// MARK: - The words the user put right

/// Each time the sound decides whether the user's word was said or the other one. The ear's thread uses this, too.
final class Learned {
    private static let WORD = Pat("[\\p{L}\\p{M}\\p{N}][\\p{L}\\p{M}\\p{N}\\u200c\\u200d]*(?:['’-][\\p{L}\\p{M}]+)*"), OF = Pat("['’]s$")
    private static let ENDS = Pat("[।.?!\\n]"), START = Pat("(?:^|[।.?!\\n])[^\\p{L}\\p{N}]*\\z"), CAPITALS = Pat("[^\\p{L}]*\\p{Lu}{2,}[^\\p{L}]*"), CAPITAL = Pat("\\p{Lu}[^\\p{Lu}]*"), INSIDE = Pat("^\\p{Ll}+(?=\\p{Lu})"), TWO = Pat("(?<=\\p{Ll})(?=\\p{Lu})")
    private static let TYPED = Pat("(?<=[\\p{L}\\p{N},] )(\\p{Lu}\\p{Ll}[\\p{L}]+)(?![\\p{L}\\p{N}@._/-]*[@/\\p{N}])")
    static let SURE = 2
    private static let NEAR = -3.5, FAR = -4.0, OTHER = -7.0, NEVER = -9.0, GONE = 1.00001
    /// For the English model: how well a name has to fit where a word was heard, and where none was; and another word where one was heard.
    private static let NAME = -4.0, NONE = -6.0, MEANT = -2.0
    /// What a word can end in and still be the same word.
    private static let FORMS: Set = ["", "s", "es", "'s", "d", "ed", "ing", "e", "r", "er", "y", "ies", "ied", "ly", "n", "en"]

    /// A word as it was heard: from when until when in the sound, in seconds, and whether by the English pack.
    struct Said { var text: String, from: Double, until: Double, english: Bool }
    /// How well the best of these words fits from the one to the other, next to what was heard there: near 0 is as well, and -10 hardly. nil if nobody can tell.
    typealias Sound = (_ from: Said, _ until: Said, _ words: [String]) -> Double?

    /// What a word should have been, how often the user put it right, and how well that fitted the sound; also how well it did where it went in and was wrong.
    /// `same` is only the user's spelling of the same Bangla word, so there is nothing to ask the sound.
    struct Right: Codable, Equatable {
        var word: String, times = 0, yes: [Double] = [], no: [Double] = [], same = false
        init(_ word: String, _ times: Int = 0) { self.word = word; self.times = times }
        init(from d: Decoder) throws {
            let c = try d.container(keyedBy: CodingKeys.self)
            (word, times) = (try c.decode(String.self, forKey: .word), try c.decode(Int.self, forKey: .times))
            (yes, no) = (try c.decodeIfPresent([Double].self, forKey: .yes) ?? [], try c.decodeIfPresent([Double].self, forKey: .no) ?? [])
            same = try c.decodeIfPresent(Bool.self, forKey: .same) ?? false
        }

        private static func and(_ all: [Double], _ more: Double?) -> [Double] { (all + (more.map { [($0 * 10 + 0.5).rounded(.down) / 10] } ?? [])).suffix(5) }
        func again(_ fits: Double?, _ same: Bool) -> Right { var r = self; (r.times, r.yes, r.same) = (times + 1, Right.and(yes, fits), same); return r }
        func `as`(_ word: String) -> Right { var r = self; r.word = word; return r }
        func wrong(_ fits: Double) -> Right { var r = self; r.no = Right.and(no, fits); return r }

        func limit(_ least: Double, _ most: Double) -> Double {
            var t = yes.isEmpty ? -5 : yes.reduce(0, +) / Double(yes.count) - 2
            if yes.count > 1 { t = min(t, min(0, yes.min()!) - 0.5) }
            t = max(least, min(most, t))
            if no.isEmpty { return t }
            let all = Set(yes + no).sorted()
            func off(_ x: Double) -> Int { yes.filter { $0 <= x }.count + no.filter { $0 > x }.count }
            var best = t, fewest = off(t)
            for i in 0...all.count {
                let x = i == 0 ? all[0] - 1 : i == all.count ? all[i - 1] + 0.5 : (all[i - 1] + all[i]) / 2, n = off(x)
                if x >= least, n < fewest || n == fewest && best != t && abs(x - t) < abs(best - t) { (fewest, best) = (n, x) }
            }
            return best
        }
    }

    /// A word that was said, and which of the user's goes there.
    final class Place {
        fileprivate let key: String, said: Said?, joined: Bool
        /// `fits` is how well the user's word for it fits, where that didn't go in.
        fileprivate var right: String?, with: Place?, gone = false, fits: Double?
        fileprivate init(_ key: String, _ said: Said?, _ joined: Bool) { (self.key, self.said, self.joined) = (key, said, joined) }
        fileprivate var heard: String { with.map { key + " " + $0.key } ?? key }
        fileprivate func was(_ word: String) -> Bool { right != nil && heard.components(separatedBy: " ").contains(Learned.key(word)) }
        fileprivate var written: String { gone ? "" : right.map(Learned.key) ?? key }
    }

    /// What the user put right, and where that was said. `put` is what Keyless had put in there by itself, if that was wrong; `start` is that a capital letter
    /// says nothing there.
    final class Change {
        let heard: String, right: String, put: String?, from: Said?, until: Said?, real: Bool, start: Bool
        var fits: Double?
        fileprivate init(_ heard: String, _ right: String, _ put: String?, _ from: Said?, _ until: Said?, _ real: Bool, _ start: Bool) {
            (self.heard, self.right, self.put, self.from, self.until, self.real, self.start) = (heard, right, put, from, until, real, start)
        }
    }

    private let everyday: Set<String>
    var words: [String: Right] = [:]
    let names: Names
    private(set) var once: [String] = []
    var english: Words? { didSet { names.english = english } }
    var roman: Roman?
    /// All that was said, and how much of it has been written.
    var said: [Place] = []
    private var written = 0
    /// For the words and names.
    private let lock = NSLock()

    init(_ everyday: Set<String>) {
        self.everyday = everyday
        names = Names(everyday)
    }

    fileprivate static func key(_ w: String) -> String { same(w).lowercased() }
    static func split(_ t: String) -> [String] { WORD.all(t).map { same($0.group()) } }
    private func knows(_ heard: String) -> Bool { Names.bangla(heard) && words.contains { Names.bangla($0.key) && !Names.bangla($0.value.word) } }
    func forget(_ heard: String) { lock.withLock { words[heard] = nil } }

    /// Whether a field has what was said: most of the last words, as an app may write some in its own way.
    static func holds(_ field: String, _ said: String) -> Bool {
        let has = Set(split(field).map(key)), words = split(said).suffix(12)
        return words.filter { has.contains(key($0)) }.count * 2 >= words.count
    }

    /// Without the sound: what the user has put right goes in each time.
    func apply(_ text: String) -> String {
        said += put(Learned.places(text, nil, []), nil)
        return write(text)
    }

    /// Where the user's words go in a sentence. Takes a moment where there may be one, as the sound is heard again there.
    func hear(_ words: [Said], _ sound: @escaping Sound) -> [Place] {
        var b = "", until: [Int] = []
        for w in words {
            let p = Proper.text(w.text)
            b += (roman?.text(p) ?? p) + " "
            until.append(b.count16)
        }
        return put(Learned.places(b, words, until), sound)
    }

    private static func places(_ text: String, _ words: [Said]?, _ until: [Int]) -> [Place] {
        let at = WORD.all(text)
        var i = 0
        return at.indices.map { n in
            if words != nil { while at[n].start >= until[i] { i += 1 } }
            return Place(key(at[n].group()), words?[i], n + 1 < at.count && text.sub(at[n].end, at[n + 1].start) == " ")
        }
    }

    private func put(_ all: [Place], _ sound: Sound?) -> [Place] {
        var i = 0
        while i < all.count {
            if all[i].joined, put(all[i], all[i + 1], sound) {
                i += 1
                all[i].gone = true
            } else { _ = put(all[i], nil, sound) }
            i += 1
        }
        return all
    }

    /// Whether one of the user's words goes in where `a` was heard, or `a` and `b` as one.
    private func put(_ a: Place, _ b: Place?, _ sound: Sound?) -> Bool {
        let k = b.map { a.key + " " + $0.key } ?? a.key
        let real = sound != nil && real(a) && (b.map(real) ?? true), english = a.said?.english ?? false
        let (r, name, far): (Right?, String?, Bool) = lock.withLock {
            if let r = words[k], !Learned.slip(k, r.word) { return (r, nil, false) }
            let any = knows(a.key), one = names.find(a.key, any)
            if let b {
                if words[a.key] != nil || words[b.key] != nil || one != nil { return (nil, nil, false) }
                if let two = names.find(a.key, b.key, any) { return (nil, two, false) }
                let two = english ? names.perhaps(a.key, b.key) : nil
                return (nil, two, two != nil)
            }
            if one == nil, english || !real, sound != nil, let n = names.perhaps(a.key, any, !english) { return (nil, n, true) }
            return (nil, one, false)
        }
        guard let right = r.map({ Learned.key($0.word) == k || a.said.map { Learned.CAPITAL.find($0.text)?.start == 0 } ?? false ? $0.word : small($0.word) }) ?? name else { return false }
        if b != nil, Learned.key(right) == k { return false }
        let known = r.map { ready(k, $0, sound != nil, english) } ?? true
        var fits = known
        if let sound, let from = a.said, far || (known || english) && Learned.key(right) != k && !(r?.same ?? false) && !spelled(right, from) && (r.map { real || $0.no.count >= $0.times } ?? (real && Names.sound(k) != Names.sound(right))) {
            let f = sound(from, b?.said ?? from, ways(right, from))
            if let f { fits = known && f > (r.map { limit(k, $0, english) } ?? (english ? real ? Learned.NAME : Learned.NONE : far ? Learned.FAR : Learned.NEAR)) }
            else { fits = !far && r.map { ready(k, $0, false, english) } ?? true }
            if !fits, r != nil { a.fits = f }
        }
        guard fits else { return false }
        (a.right, a.with) = (right, b)
        return true
    }

    private func ready(_ key: String, _ r: Right, _ hears: Bool, _ english: Bool) -> Bool { r.times >= (both(key, r.word, english) || usual(key) && !hears ? Learned.SURE : 1) }
    /// Where both are words, the other one has to fit about as well. A name can fit worse, and after the second time it is the user's own numbers that count.
    private func limit(_ key: String, _ r: Right, _ english: Bool) -> Double {
        let both = both(key, r.word, english), n = r.yes.count
        if english { return both ? r.limit(Learned.MEANT, -1) : r.limit(n > 2 ? -99 : n > 1 ? -7 : -5, -3) }
        return r.limit(both ? -4 : n > 1 ? -99 : usual(key) ? -4 : -7, both ? -2 : -3)
    }
    /// Whether either of them can have been meant: there and their, or cases and guesses. Nobody means a word where the user has a name.
    private func both(_ heard: String, _ right: String, _ english: Bool) -> Bool {
        let k = Learned.key(right)
        return usual(heard) && usual(k) || english && k != heard && !names.theirs(right) && word(heard) && word(k)
    }
    private func word(_ key: String) -> Bool { usual(key) || english?.has(Learned.OF.replace(key, "")) ?? false }
    /// Whether they are one word with two endings, like signal and signals. Which of them was said is for the model to tell, so there is nothing to learn.
    private static func form(_ a: String, _ b: String) -> Bool {
        let x = Array(a.utf16), y = Array(b.utf16), n = zip(x, y).prefix { $0 == $1 }.count
        return n > 2 && FORMS.contains(a.from(n)) && FORMS.contains(b.from(n))
    }

    /// A word that people use all the time, like "there" and "AI".
    private func usual(_ key: String) -> Bool { everyday.contains(key) || Proper.CAPITALS.contains(key) }
    /// Whether people use it a lot, so that it is no name by itself.
    private func common(_ key: String) -> Bool { everyday.contains(key) || english?.often(key) ?? false }
    /// As the user wrote it, but the capital letter of a common word only when that is theirs: it mostly stood at the start of a sentence.
    private func small(_ right: String) -> String {
        let k = Learned.key(right)
        return Learned.CAPITAL.whole(right) != nil && common(k) && !names.theirs(right) ? Proper.always(k) : right
    }
    /// A slip of the fingers: aAmi, when only a capital letter was to go there.
    private static func slip(_ heard: String, _ right: String) -> Bool { INSIDE.find(right).map { key(right.from($0.end)) == heard } ?? false }

    /// Whether there is such a word at all, so that it may have been meant.
    private func real(_ p: Place) -> Bool {
        if Proper.CAPITALS.contains(p.key) || p.said.map({ Learned.CAPITALS.whole($0.text) != nil }) ?? false { return true }
        if let w = p.said.flatMap({ Learned.split($0.text).first }), Names.bangla(w), roman?.knows(w) ?? true { return true }
        return english == nil || word(p.key)
    }
    /// Whether it is the same Bangla word, and only the user's own way to write it in English letters.
    private func spelled(_ right: String, _ said: Said) -> Bool {
        guard let roman, let w = Learned.split(said.text).first, Names.bangla(w), !Names.bangla(right) else { return false }
        let all = roman.back(right)
        return all.contains(w) || all.isEmpty && right == Learned.key(right) && english.map { !$0.has(right) } ?? false
    }
    /// The same when it looks like another word, as the list has many rare ones and some that are misspelled.
    private func respelled(_ heard: String, _ right: String, _ said: Said) -> Bool {
        guard let roman, let english, !Names.bangla(heard), !Names.bangla(right), Names.bangla(said.text), right == Learned.key(right), !english.has(right) else { return false }
        return !roman.back(right).contains(where: everyday.contains) && Names.bones(heard) == Names.bones(right)
    }
    /// As the models can know it: TinyASR as two words, and the Bangla pack knows Bangla words best in their own letters.
    private func ways(_ right: String, _ said: Said) -> [String] {
        let apart = Learned.TWO.replace(right, " ")
        return [right] + (apart == right ? [] : [apart]) + (said.english || Names.bangla(right) ? [] : roman?.back(right) ?? [])
    }

    /// Which of `b` each of `a` is, where as many as can be are in the same order, and the first of them if it could be several.
    private static func align(_ a: [String], _ b: [String]) -> [Int?] {
        var all = [[Int]](repeating: [Int](repeating: 0, count: b.count + 1), count: a.count + 1), of = [Int?](repeating: nil, count: a.count)
        for i in a.indices.reversed() { for j in b.indices.reversed() { all[i][j] = a[i] == b[j] ? all[i + 1][j + 1] + 1 : max(all[i + 1][j], all[i][j + 1]) } }
        var i = 0, j = 0
        while i < a.count, j < b.count {
            if a[i] == b[j] {
                of[i] = j
                i += 1
                j += 1
            } else if all[i + 1][j] >= all[i][j + 1] { i += 1 } else { j += 1 }
        }
        return of
    }

    /// What was heard, with the user's words in it. Some of what was said may be left out of it, and some written in another way.
    func write(_ text: String) -> String {
        let at = Learned.WORD.all(text), first = written, of = Learned.align(at.map { Learned.key($0.group()) }, said[written...].map(\.key))
        var b = "", done = 0, i = 0
        while i < at.count {
            let from = at[i].start, is_ = at[i].group(), p = of[i].map { said[first + $0] }
            var to = at[i].end, now = is_
            if let p, let with = p.with {
                if i + 1 < at.count, of[i + 1] == of[i]! + 1, text.sub(to, at[i + 1].start) == " " {
                    i += 1
                    to = at[i].end
                } else {
                    with.gone = false
                    (p.right, p.with) = (nil, nil)
                }
            }
            if let n = of[i] { written = first + n + 1 }
            if let right = p?.right { now = right }
            if is_.startsUpper, now.startsLower, Learned.START.find(text.sub(0, from)) != nil { now = now.capital }
            b += text.sub(done, from) + now
            done = to
            i += 1
        }
        return b + text.from(done)
    }

    func look(_ typed: String, _ field: String) {
        let was = Set(Learned.split(typed).map(Learned.key)), new = Set(Learned.TYPED.all(field).map { $0.group(1) }.filter { !was.contains(Learned.key($0)) })
        lock.withLock { for n in new { names.seen(n) } }
    }

    /// Which words of a text begin a sentence.
    private static func starts(_ t: String) -> Set<Int> {
        let at = WORD.all(t)
        return Set(at.indices.filter { $0 == 0 || ENDS.find(t.sub(at[$0 - 1].end, at[$0].start)) != nil })
    }

    /// Compares what was typed for the user with what the field holds now: the words that were put right.
    func changes(_ typed: String, _ field: String) -> [Change] {
        let was = Learned.split(typed), now = Learned.split(field), n = was.count, m = now.count
        if n == 0 || m == 0 || n > 400 || m > 3000 { return [] }
        // From the end, as there may be more before it that went into another field.
        let from: [Place?] = Learned.align(was.reversed().map(Learned.key), said.reversed().map(\.written)).reversed().map { $0.map { said[said.count - 1 - $0] } }
        var d = [[Double]](repeating: [Double](repeating: 0, count: m + 1), count: n + 1), costs = d
        for i in 1...n {
            d[i][0] = Double(i) * Learned.GONE
            for j in 1...m {
                costs[i][j] = cost(was[i - 1], now[j - 1], from[i - 1])
                d[i][j] = min(d[i - 1][j - 1] + costs[i][j], min(d[i - 1][j] + Learned.GONE, d[i][j - 1] + 1))
            }
        }
        var j = 0
        for k in 1...m where d[n][k] <= d[n][j] { j = k }
        var same = 0, off = 0.0, changed: [(Int, Int)] = [], left: [Int] = [], gone = Set<Int>(), i = n
        while i > 0, j > 0 {
            let c = costs[i][j]
            if abs(d[i][j] - d[i - 1][j - 1] - c) < 1e-9 {
                if was[i - 1] == now[j - 1] { same += 1; left.append(i - 1) } else if c < 1 { changed.append((i - 1, j - 1)); off += c }
                i -= 1
                j -= 1
            } else if abs(d[i][j] - d[i - 1][j] - Learned.GONE) < 1e-9 { i -= 1; gone.insert(i) } else { j -= 1 }
        }
        let k0 = changed.count, few = (n <= 2 || same * 2 >= n) && k0 <= max(2, n / 3), each = (n - same - k0) * 4 <= n && off <= 0.65 * Double(k0)
        if !few && !each { return [] }
        // Where the user left a word as it was heard, it was meant.
        lock.withLock { for i in left { if let p = from[i], let fits = p.fits, let r = words[p.key] { words[p.key] = r.wrong(fits) } } }
        let starts = Learned.starts(typed)
        return changed.reversed().compactMap { at, to in
            let a = was[at], two = gone.contains(at + 1) ? at : gone.contains(at - 1) ? at - 1 : -1, both = two < 0 ? "" : was[two] + " " + was[two + 1]
            var b = now[to], k = Learned.key(a), put: String?, one = from[at], other = one
            if two >= 0, Names.far(Names.sound(both), Names.sound(b)) < Names.far(Names.sound(a), Names.sound(b)) {
                (k, one, other) = (Learned.key(both), from[two], from[two + 1])
            } else if let p = one, p.right != nil, Learned.key(b) != k {
                k = p.heard
                if p.was(b) { put = p.right }
                if let with = p.with {
                    other = with
                    if put != nil { b = k }
                }
            }
            let start = starts.contains(at) || a.startsUpper && common(Learned.key(b))
            if starts.contains(at) && put == nil && k == Learned.key(b) || Learned.slip(k, b) { return nil } // only a capital letter
            guard let one, let other, one.said != nil else { return Change(k, b, put, nil, nil, false, start) }
            return Change(k, b, put, one.said, other.said, real(one) && real(other), start)
        }
    }

    /// Listens again how well each of them fits what was said there.
    func judge(_ changes: [Change], _ sound: Sound) {
        for c in changes {
            let word = c.put ?? c.right
            if let from = c.from, let until = c.until, Learned.key(word) != c.heard { c.fits = sound(from, until, ways(word, from)) }
        }
    }

    /// Keeps what the user put right; returns the words that are right from now on.
    func learn(_ changes: [Change]) -> [String] {
        lock.lock()
        defer { lock.unlock() }
        var learned: [String] = []
        once = []
        for c in changes {
            let k = c.heard, b = c.right, old = words[k], english = c.from?.english ?? false, wrong = c.put.map { Learned.key($0) == old.map { Learned.key($0.word) } } ?? false
            if let put = c.put, let from = c.from, let old, wrong, old.same || spelled(put, from) {
                // The user doesn't want to spell it that way any more.
                words[k] = nil
                if !learned.contains(b) { learned.append(b) }
                continue
            }
            if let fits = c.fits, let old, wrong {
                let now = old.wrong(fits)
                words[k] = now
                if fits <= limit(k, now, english) { if !learned.contains(b) { learned.append(b) } } else if !once.contains(b) { once.append(b) }
                continue
            }
            let fits = c.put == nil ? c.fits : nil, again = old.map { Learned.key($0.word) == Learned.key(b) } ?? false, maybe = c.from.map { from in fits.map { $0 < Learned.OTHER && respelled(k, b, from) } ?? false } ?? false
            let name = b.startsUpper && !c.start && !everyday.contains(Learned.key(b))
            if name { names.sure(b) }
            // With other vowels it may be another word, so that takes two times as well.
            let own = c.from.map { spelled(b, $0) } ?? false || maybe && (again || Names.sound(k) == Names.sound(b))
            if let fits, c.real, !own, !maybe, !name,
               fits < (english && both(k, b, true) ? Learned.MEANT : Learned.NEVER) || english && word(Learned.key(b)) && Learned.form(k, Learned.key(b)) { continue }
            let now = (again ? old!.as(b) : Right(b)).again(own ? nil : fits, own)
            words[k] = now
            if fits == nil, let back = words[Learned.key(b)], Learned.key(back.word) == k, Learned.key(b) != k { words[Learned.key(b)] = nil }
            if !ready(k, now, fits != nil, english) || fits.map({ c.real && !own && $0 <= limit(k, now, english) }) ?? false {
                if !once.contains(b) { once.append(b) }
                continue
            }
            if !learned.contains(b) { learned.append(b) }
            if Names.bangla(k) != Names.bangla(b) { names.sure(b) }
        }
        return learned
    }

    /// Both without the sound.
    func compare(_ typed: String, _ field: String) -> [String] { learn(changes(typed, field)) }

    private func cost(_ a: String, _ b: String, _ from: Place?) -> Double {
        if a == b { return 0 }
        var x = Learned.key(a), y = Learned.key(b)
        if x == y { return 0.1 }
        if from?.was(b) ?? false { return 0.3 }
        if x.first1?.properties.numericType == .decimal || y.first1?.properties.numericType == .decimal { return 2 }
        if b.startsUpper, names.fits(b), !names.everyday(a) {
            let s = Names.sound(a), t = Names.sound(b), apart = Names.far(s, t) / Double(max(1, s.count, t.count))
            if s.count > 2, apart <= 0.5 { return 0.3 + apart }
        }
        if Names.bangla(x) != Names.bangla(y) {
            x = Names.sound(x)
            y = Names.sound(y)
            if x.count < 3 || y.count < 3 { return 2 }
        }
        let p = Array(x.utf16), q = Array(y.utf16), far = Learned.distance(p, q), len = max(p.count, q.count)
        return far <= max(1, len / 2) && len > 1 ? 0.3 + 0.5 * Double(far) / Double(len) : 2
    }

    private static func distance(_ a: [UInt16], _ b: [UInt16]) -> Int {
        var p = Array(0...b.count)
        for (i, x) in a.enumerated() {
            var left = p[0]
            p[0] = i + 1
            for (j, y) in b.enumerated() {
                let up = p[j + 1]
                p[j + 1] = min(min(up, p[j]) + 1, left + (x == y ? 0 : 1))
                left = up
            }
        }
        return p[b.count]
    }
}
