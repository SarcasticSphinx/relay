import AVFoundation

/// The Mac's microphone, as the ear wants it: 16,000 values a second, one channel. Open only while the user speaks.
final class KeylessMic {
    enum Problem: Error { case none, format }
    private var engine: AVAudioEngine?
    private var changed: NSObjectProtocol?

    static var allowed: Bool { AVCaptureDevice.authorizationStatus(for: .audio) == .authorized }
    static var refused: Bool { [.denied, .restricted].contains(AVCaptureDevice.authorizationStatus(for: .audio)) }
    static func ask(_ then: @escaping (Bool) -> Void) { AVCaptureDevice.requestAccess(for: .audio) { ok in DispatchQueue.main.async { then(ok) } } }

    /// `heard` comes on a thread of the sound system; `lost` on the main one, when the microphone was unplugged.
    func open(_ heard: @escaping ([Float]) -> Void, lost: @escaping () -> Void) throws {
        let engine = AVAudioEngine(), from = engine.inputNode.outputFormat(forBus: 0)
        guard from.sampleRate > 0, from.channelCount > 0 else { throw Problem.none }
        guard let to = AVAudioFormat(commonFormat: .pcmFormatFloat32, sampleRate: Double(KeylessEar.rate), channels: 1, interleaved: false), let c = AVAudioConverter(from: from, to: to) else { throw Problem.format }
        engine.inputNode.installTap(onBus: 0, bufferSize: AVAudioFrameCount(from.sampleRate / 20), format: from) { b, _ in
            guard let out = AVAudioPCMBuffer(pcmFormat: to, frameCapacity: AVAudioFrameCount(Double(b.frameLength) * to.sampleRate / from.sampleRate) + 64) else { return }
            var given = false
            c.convert(to: out, error: nil) { _, status in
                status.pointee = given ? .noDataNow : .haveData
                defer { given = true }
                return given ? nil : b
            }
            if let x = out.floatChannelData?[0], out.frameLength > 0 { heard(Array(UnsafeBufferPointer(start: x, count: Int(out.frameLength)))) }
        }
        changed = NotificationCenter.default.addObserver(forName: .AVAudioEngineConfigurationChange, object: engine, queue: .main) { _ in lost() }
        self.engine = engine
        try engine.start()
    }

    func close() {
        if let changed { NotificationCenter.default.removeObserver(changed) }
        changed = nil
        engine?.inputNode.removeTap(onBus: 0)
        engine?.stop()
        engine = nil
    }
}
