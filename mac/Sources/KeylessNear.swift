import Foundation

/// Leaves out voices that are much quieter than the user's: other people, a television. In their place comes the noise of the room, as the models hear worse
/// next to dead silence. Sound near the user's voice stays as it is. Someone who whispers all the time is heard as well, as only the difference within one
/// dictation counts.
struct KeylessNear {
    /// How much quieter than the user, in decibels, still counts as the user: before the first word, and then. People get quieter while they think and at
    /// the end of a sentence, but hardly when they begin.
    static var first: Float = 11, depth: Float = 15
    /// 20 ms.
    private static let step = 320
    /// So many steps before and after something loud stay, as words begin and end softly.
    private static let around = 15
    /// And so many as long as the voice doesn't stop, which it does when it is that much quieter than the user for more than a few steps.
    private static let reach = 25, pause = 5, soft: Float = 30
    /// As long as nothing as loud as the user usually is was heard, it waits for so many steps to see whether it comes.
    private static let patience = 200
    /// So many more steps tell how loud the user is today, and so what was before the first word.
    private static let settle = 25

    /// How loud the Bangla pack knows voices best, and how much louder than it was it hears the user's voice at most.
    private static let loud: Float = -10, most: Float = 45

    /// How loud the user is, in decibels; what the next dictation starts with.
    private(set) var near: Float
    private let usual: Float?, only: Bool
    private var waiting: [Float] = [], levels: [Float] = [], recent: [Float] = [], known = false, began = false, came: Int?, seen = 0, rest: [Float] = [], energy: [Float] = []
    /// How many steps ago something was loud, for how many it has been still, whether the voice has stopped since, and how loud the room is.
    private var since = 250, quiet = 0, stopped = false, room: Float = -120, noise: Int32 = 1
    /// The loudest of what was given last.
    private var loudest: Float = -120
    /// How many times louder the Bangla pack should hear what was given last. The first time ever nobody knows yet how loud the user will be.
    var louder: Float { usual == nil ? 1 : pow(10, max(0, min(KeylessNear.most, KeylessNear.loud - max(near, loudest))) / 20) }

    /// `only` the user is heard, or all voices.
    init(usual: Float?, only: Bool) { (self.usual, self.only, near, known) = (usual, only, usual ?? -120, usual == nil) }

    mutating func hear(_ s: [Float]) -> [Float] {
        rest += s
        loudest = -120
        var out: [Float] = [], from = 0
        while rest.count - from >= KeylessNear.step {
            take(Array(rest[from..<(from + KeylessNear.step)]))
            from += KeylessNear.step
            out += give(false)
        }
        rest.removeFirst(from)
        return out
    }

    mutating func finish() -> [Float] {
        let end = rest
        rest = []
        loudest = -120
        return give(true) + end
    }

    private mutating func take(_ x: [Float]) {
        // Over a tenth of a second, so that a click or a single loud sound of someone else doesn't count.
        energy.append(x.reduce(0) { $0 + $1 * $1 } / Float(x.count))
        if energy.count > 5 { energy.removeFirst() }
        let v = 10 * log10(energy.reduce(0, +) / Float(energy.count) + 1e-12)
        waiting += x
        levels.append(v)
        if !recent.isEmpty || v > -100 { recent.append(v) } // before that, the microphone isn't on
        if recent.count > 250 { recent.removeFirst() }
        seen += 1
        // A bang is short: it takes a tenth of a second and more to count as a voice.
        let sorted = recent.sorted(), loud = sorted.isEmpty ? -120 : sorted[max(0, sorted.count - 1 - max(6, sorted.count / 20))]
        room = sorted.count > 1 ? min(sorted[sorted.count / 20], room + 0.01) : loud
        if known { near = max(loud, near - 0.01); return }
        if came == nil, let usual, loud > usual - KeylessNear.first { came = seen }
        if let came, let usual, seen >= came + KeylessNear.settle { (known, near) = (true, max(loud, usual - 6)) } else if seen >= KeylessNear.patience { (known, near) = (true, loud) }
    }

    private mutating func give(_ all: Bool) -> [Float] {
        if !known { guard all else { return [] }; known = true; near = recent.max() ?? -120 }
        var out: [Float] = [], n = 0
        while n < levels.count {
            if levels[n] > near - KeylessNear.first { began = true }
            let least = near - (began ? KeylessNear.depth : KeylessNear.first), low = near - KeylessNear.soft
            let loud = levels[n] > least, soft = levels[n] > low
            var keep = loud || since < KeylessNear.around || since < KeylessNear.reach && !stopped && (soft || quiet < KeylessNear.pause)
            if !keep {
                // It may be how something loud begins.
                var k = n, still = 0, last = n + KeylessNear.reach
                while k < levels.count, k <= last, levels[k] <= least {
                    still = levels[k] > low ? 0 : still + 1
                    if still > KeylessNear.pause { last = n + KeylessNear.around }
                    k += 1
                }
                if k == levels.count, k <= last, !all { break } // that can't be told yet
                keep = k < levels.count && k <= last
            }
            since = loud ? 0 : since + 1
            quiet = loud || soft ? 0 : quiet + 1
            stopped = !loud && (stopped || quiet > KeylessNear.pause)
            loudest = max(loudest, levels[n])
            if keep || !only { out += waiting[(n * KeylessNear.step)..<((n + 1) * KeylessNear.step)] } else { still(&out) }
            n += 1
        }
        levels.removeFirst(n)
        waiting.removeFirst(n * KeylessNear.step)
        return out
    }

    /// A step of nothing but the room.
    private mutating func still(_ out: inout [Float]) {
        let loud = pow(10, room / 20) * Float(3).squareRoot() / 32768
        for _ in 0..<KeylessNear.step {
            noise = noise &* 1103515245 &+ 12345
            out.append(loud * Float(noise / 65536))
        }
    }
}
