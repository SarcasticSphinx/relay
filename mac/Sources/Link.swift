import CryptoKit
import Foundation

protocol LinkHost: AnyObject {
    func send(_ message: Data)
    func applyClip(_ text: String)
    /// A picture from the phone, as a compressed image file.
    func applyPicture(_ picture: Data)
    /// The phone has the picture.
    func pictureDelivered(bytes: Int, seconds: Double)
    /// Something about a file being shared; see FileSharing.
    func onFileMessage(_ type: UInt8, _ body: Data)
    func applyCode(_ code: String)
    /// The phone asks this Mac to be visible to its device picker, or to stop.
    func beFindable(_ on: Bool)
    /// This Mac's name, shown on the phone.
    var deviceName: String { get }
    func phoneName(_ name: String)
    func phoneStatus(battery: Int, charging: Bool, ringing: Bool)
    var pairingKey: Data? { get set }
    /// The 6-digit code to compare.
    func showCode(_ code: String)
    func pairingEnded(success: Bool)
    /// The phone did not start pairing or has not confirmed yet; try again shortly.
    func phoneNotReady()
    /// The saved key was not accepted by this device.
    func authenticationFailed()
    func stateChanged()
}

/// The Mac's half of the protocol (see PROTOCOL.md). It starts every handshake.
final class Link {
    enum Kind { static let commit: UInt8 = 1, phone: UInt8 = 2, reveal: UInt8 = 3, reject: UInt8 = 5
        static let hello: UInt8 = 0x10, notReady: UInt8 = 0x11, sealed: UInt8 = 0x20 }
    enum Inner { static let auth: UInt8 = 1, clip: UInt8 = 2, ack: UInt8 = 3, code: UInt8 = 4, codeAck: UInt8 = 5,
        status: UInt8 = 6, ring: UInt8 = 7, findable: UInt8 = 8, name: UInt8 = 9, picture: UInt8 = 10, part: UInt8 = 11,
        file: UInt8 = 12, place: UInt8 = 13, fileResult: UInt8 = 14, filePart: UInt8 = 15,
        network: UInt8 = 16, networkIs: UInt8 = 17 }
    static let version: UInt8 = 1
    static let maxAge: TimeInterval = 3600
    static let maxTextBytes = 512 * 1024, maxPictureBytes = 4 << 20
    /// Pictures go in parts, so that other messages can pass in between.
    static let partBytes = 16 * 1024
    struct ProtocolError: Error {}

    unowned let host: LinkHost
    private(set) var secure = false

    // Pairing in progress
    private var pairKey: P256.KeyAgreement.PrivateKey?
    private var pairNonce = Data()
    private var candidateKey: Data?
    /// This Mac's user confirmed, the phone's user has not yet.
    private(set) var awaitingPhone = false

    // Current encrypted session
    private var helloNonce: Data?
    private var sendKey: SymmetricKey?, receiveKey: SymmetricKey?
    private var sendCounter: UInt64 = 0, receiveCounter: UInt64 = 0

    // Newest copy known to this device: a text or a picture
    private var lastText: String?
    private var lastPicture: Data?
    private var lastAt = Date.distantPast
    private var clipId: UInt32 = 0
    private var unsent = false
    /// The number of the newest copy if it came from the phone.
    private var phoneClipId: UInt32?
    private var codeAt = Date.distantPast
    /// How much of the picture has been sent; nil when none is on its way.
    private var pictureAt: Int?
    private var pictureStarted = Date.distantPast
    /// A picture arriving from the phone.
    private var incoming: (id: Data, at: Date, size: Int, data: Data)?

    init(host: LinkHost) { self.host = host }

    /// Call when the Bluetooth connection drops. A copy that was not confirmed is kept and sent next time.
    func disconnected() {
        let wasPairing = pairKey != nil
        endPairing()
        endSession()
        if wasPairing { host.pairingEnded(success: false) }
        host.stateChanged()
    }

    func startPairing() {
        endSession()
        let key = P256.KeyAgreement.PrivateKey()
        pairKey = key
        pairNonce = Link.random(16)
        candidateKey = nil
        host.send(Data([Kind.commit]) + Data(SHA256.hash(data: key.publicKey.x963Representation + pairNonce)))
    }

    func confirmPairing(matches: Bool) {
        guard let key = candidateKey else { return }
        endPairing()
        if matches {
            host.pairingKey = key
            awaitingPhone = true
            startSession()
        } else {
            host.send(Data([Kind.reject]))
            host.pairingEnded(success: false)
        }
    }

    func startSession() {
        guard host.pairingKey != nil else { return }
        endSession()
        let nonce = Link.random(16)
        helloNonce = nonce
        host.send(Data([Kind.hello, Link.version]) + nonce)
    }

    func localCopy(_ text: String) {
        guard !text.isEmpty, text != lastText, text.utf8.count <= Link.maxTextBytes else { return }
        newCopy(text: text)
    }

    func localPicture(_ picture: Data) {
        guard !picture.isEmpty, picture.count <= Link.maxPictureBytes, picture != lastPicture else { return }
        newCopy(picture: picture)
    }

    private func newCopy(text: String? = nil, picture: Data? = nil) {
        setCopy(text: text, picture: picture, at: Date())
        clipId &+= 1
        unsent = true
        flush()
    }

    /// The newest copy replaces everything older, including a picture that is still on its way.
    private func setCopy(text: String? = nil, picture: Data? = nil, at: Date) {
        lastText = text
        lastPicture = picture
        lastAt = at
        unsent = false
        pictureAt = nil
        phoneClipId = nil
    }

    /// When a copy from the phone was made, or nil if something newer is known. Bluetooth delays blur the time a
    /// little, so of two copies from the phone the one with the higher number is newer.
    private func newer(_ id: UInt32, age: Data) -> Date? {
        let at = Date().addingTimeInterval(-Double(Link.uint64(age)) / 1000), known = max(lastAt, codeAt)
        if at >= known { return at }
        guard let last = phoneClipId, id > last, known.timeIntervalSince(at) < 5 else { return nil }
        return known
    }

    /// Starts or stops ringing on the phone.
    func ring(_ on: Bool) {
        guard secure else { return }
        do { try sendSealed(Data([Inner.ring, on ? 1 : 0])) } catch { endSession() }
    }

    func onMessage(_ message: Data) {
        let m = Data(message)
        guard let kind = m.first else { return }
        do {
            try handle(kind, Data(m.dropFirst()))
        } catch {
            endSession()
            host.authenticationFailed()
            host.stateChanged()
        }
    }

    private func handle(_ kind: UInt8, _ body: Data) throws {
        switch kind {
        case Kind.phone:
            guard let mine = pairKey, candidateKey == nil, body.count == 81 else { return }
            let phonePub = Data(body.prefix(65)), phoneNonce = Data(body.suffix(16))
            let myPub = mine.publicKey.x963Representation
            let secret = try mine.sharedSecretFromKeyAgreement(with: .init(x963Representation: phonePub))
            candidateKey = secret.withUnsafeBytes {
                Link.hkdf(Data($0), salt: pairNonce + phoneNonce, info: "clipbridge pair v1")
            }
            host.send(Data([Kind.reveal]) + myPub + pairNonce)
            let h = SHA256.hash(data: Data("clipbridge code v1".utf8) + myPub + phonePub + pairNonce + phoneNonce)
            let n = h.prefix(4).reduce(UInt32(0)) { $0 << 8 | UInt32($1) }
            host.showCode(String(format: "%06u", n % 1_000_000))
        case Kind.reject:
            if awaitingPhone {
                awaitingPhone = false
                host.pairingKey = nil
                endSession()
                host.pairingEnded(success: false)
            } else if pairKey != nil {
                let codeWasShown = candidateKey != nil
                endPairing()
                if codeWasShown { host.pairingEnded(success: false) } else { host.phoneNotReady() }
            }
        case Kind.notReady:
            endSession()
            host.phoneNotReady()
        case Kind.hello:
            guard let nonce = helloNonce, let key = host.pairingKey, body.count == 17, body.first == Link.version
            else { return }
            let salt = nonce + body.suffix(16)
            helloNonce = nil
            sendKey = SymmetricKey(data: Link.hkdf(key, salt: salt, info: "mac to phone"))
            receiveKey = SymmetricKey(data: Link.hkdf(key, salt: salt, info: "phone to mac"))
            try sendSealed(Data([Inner.auth]))
        case Kind.sealed:
            guard let key = receiveKey, body.count >= 8 + 16 + 1 else { return }
            let counter = Link.uint64(body.prefix(8))
            guard counter == receiveCounter else { throw ProtocolError() }
            let box = try AES.GCM.SealedBox(nonce: Link.nonce(counter), ciphertext: body.dropFirst(8).dropLast(16),
                                            tag: body.suffix(16))
            let plain = try AES.GCM.open(box, using: key)
            receiveCounter += 1
            if !secure {
                secure = true
                if awaitingPhone { awaitingPhone = false; host.pairingEnded(success: true) }
                host.stateChanged()
                try sendSealed(Data([Inner.name]) + Data(host.deviceName.utf8.prefix(180)))
                flush()
            }
            try handleSealed(plain)
        default: break
        }
    }

    private func handleSealed(_ plain: Data) throws {
        let p = Data(plain)
        switch p.first {
        case Inner.clip where p.count >= 13:
            let id = Data(p[1..<5]), number = UInt32(Link.uint64(id))
            // The most recent copy wins, whichever device it was made on.
            if let at = newer(number, age: p[5..<13]), let text = String(data: p.dropFirst(13), encoding: .utf8), !text.isEmpty {
                let changed = text != lastText
                setCopy(text: text, at: at)
                phoneClipId = number
                if changed { host.applyClip(text) }
            }
            try sendSealed(Data([Inner.ack]) + id)
        case Inner.ack where p.count == 5:
            guard unsent, p.dropFirst().reduce(UInt32(0), { $0 << 8 | UInt32($1) }) == clipId else { break }
            unsent = false
            if let sent = lastPicture { host.pictureDelivered(bytes: sent.count, seconds: Date().timeIntervalSince(pictureStarted)) }
        case Inner.picture where p.count == 17:
            let id = Data(p[1..<5]), at = newer(UInt32(Link.uint64(id)), age: p[5..<13])
            let size = Int(Link.uint64(p[13..<17]))
            incoming = nil
            if let at, size > 0, size <= Link.maxPictureBytes {
                incoming = (id, at, size, Data())
                pictureAt = nil // ours is older; leave the air to the newer one
            } else {
                try sendSealed(Data([Inner.ack]) + id)
            }
        case Inner.part where p.count > 5:
            guard incoming?.id == Data(p[1..<5]) else { break }
            incoming?.data.append(p.dropFirst(5))
            guard let got = incoming, got.data.count >= got.size else { break }
            incoming = nil
            if got.data.count == got.size, got.at >= max(lastAt, codeAt) {
                setCopy(picture: got.data, at: got.at)
                phoneClipId = UInt32(Link.uint64(got.id))
                host.applyPicture(got.data)
            }
            try sendSealed(Data([Inner.ack]) + got.id)
        case Inner.code where p.count > 13:
            let at = Date().addingTimeInterval(-Double(Link.uint64(p[5..<13])) / 1000)
            if at >= max(lastAt, codeAt), let code = String(data: p.dropFirst(13), encoding: .utf8) {
                codeAt = at
                // The clipboard changes, so copying the same text again must be sent again.
                if !unsent { lastText = nil; lastPicture = nil }
                host.applyCode(code)
            }
            try sendSealed(Data([Inner.codeAck]) + p[1..<5])
        case .some(let type) where type >= Inner.file && type <= Inner.networkIs: host.onFileMessage(type, Data(p.dropFirst()))
        case Inner.name where p.count > 1:
            if let name = String(data: p.dropFirst(), encoding: .utf8) { host.phoneName(name) }
        case Inner.findable where p.count == 2: host.beFindable(p[1] == 1)
        case Inner.status where p.count == 3:
            host.phoneStatus(battery: Int(p[1]), charging: p[2] & 1 != 0, ringing: p[2] & 2 != 0)
        default: break
        }
    }

    private func flush() {
        guard secure, unsent else { return }
        let age = max(0, Date().timeIntervalSince(lastAt))
        guard age <= Link.maxAge else { unsent = false; return }
        let label = Link.bytes(clipId) + Link.bytes(UInt64(age * 1000))
        do {
            if let picture = lastPicture {
                pictureAt = 0
                pictureStarted = Date()
                try sendSealed(Data([Inner.picture]) + label + Link.bytes(UInt32(picture.count)))
                sendMore()
            } else if let text = lastText {
                try sendSealed(Data([Inner.clip]) + label + Data(text.utf8))
            }
        } catch { endSession() }
    }

    /// Returns whether the phone is connected and the message was sent.
    func sendFileMessage(_ type: UInt8, _ body: Data) -> Bool {
        guard secure else { return false }
        do { try sendSealed(Data([type]) + body) } catch { endSession() }
        return secure
    }

    /// Sends the next part of a picture, if one is on its way. Called whenever Bluetooth has room again.
    @discardableResult func sendMore() -> Bool {
        guard secure, let from = pictureAt, let picture = lastPicture else { return false }
        let to = min(from + Link.partBytes, picture.count)
        pictureAt = to < picture.count ? to : nil
        do { try sendSealed(Data([Inner.part]) + Link.bytes(clipId) + picture[from..<to]) } catch { endSession() }
        return true
    }

    private func sendSealed(_ plain: Data) throws {
        guard let key = sendKey else { throw ProtocolError() }
        let box = try AES.GCM.seal(plain, using: key, nonce: Link.nonce(sendCounter))
        host.send(Data([Kind.sealed]) + Link.bytes(sendCounter) + box.ciphertext + box.tag)
        sendCounter += 1
    }

    private func endPairing() {
        pairKey = nil
        candidateKey = nil
    }

    private func endSession() {
        helloNonce = nil
        sendKey = nil
        receiveKey = nil
        sendCounter = 0
        receiveCounter = 0
        secure = false
        pictureAt = nil
        incoming = nil
    }

    static func random(_ n: Int) -> Data {
        var g = SystemRandomNumberGenerator()
        return Data((0..<n).map { _ in UInt8.random(in: .min ... .max, using: &g) })
    }

    static func hkdf(_ secret: Data, salt: Data, info: String) -> Data {
        HKDF<SHA256>.deriveKey(inputKeyMaterial: SymmetricKey(data: secret), salt: salt, info: Data(info.utf8),
                               outputByteCount: 32).withUnsafeBytes { Data($0) }
    }

    static func nonce(_ counter: UInt64) throws -> AES.GCM.Nonce { try AES.GCM.Nonce(data: Data(count: 4) + bytes(counter)) }
    static func bytes<T: FixedWidthInteger>(_ v: T) -> Data { withUnsafeBytes(of: v.bigEndian) { Data($0) } }
    static func uint64(_ d: Data) -> UInt64 { d.reduce(0) { $0 << 8 | UInt64($1) } }
}
