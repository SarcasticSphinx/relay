import dnssd
import Foundation

/// Finds phones with Relay on the same network while the window for sending is open. Used on the main thread.
final class PhoneBrowser {
    struct Phone {
        /// Random; stays the same under another name or address.
        let id: String, name: String
        /// Proves to this Mac alone that it is the paired phone.
        let paired: String?
        let addresses: [sockaddr_in]
    }

    var onChange: () -> Void = {}
    /// By name.
    var phones: [Phone] {
        var seen: Set<String> = []
        return found.values.compactMap(\.phone).sorted { ($0.name.lowercased(), $0.id) < ($1.name.lowercased(), $1.id) }.filter { seen.insert($0.id).inserted }
    }

    private static let type = "_relay-phone._tcp"
    private var browsing: DNSServiceRef?
    /// By name and network.
    private var found: [String: Entry] = [:]

    /// A phone's name comes first. What it says about itself and its address follow.
    private final class Entry {
        let name: String, onChange: () -> Void
        var resolving: DNSServiceRef?, looking: DNSServiceRef?
        var id: String?, paired: String?, port: in_port_t = 0, addresses: [in_addr_t] = []

        init(name: String, onChange: @escaping () -> Void) { self.name = name; self.onChange = onChange }

        var phone: Phone? {
            guard let id, !addresses.isEmpty else { return nil }
            return Phone(id: id, name: name, paired: paired, addresses: addresses.map {
                var a = sockaddr_in()
                a.sin_family = sa_family_t(AF_INET)
                a.sin_port = port
                a.sin_addr.s_addr = $0
                return a
            })
        }

        func stop() {
            for ref in [resolving, looking] { if let ref { DNSServiceRefDeallocate(ref) } }
            resolving = nil
            looking = nil
        }
    }

    func start() {
        guard browsing == nil else { return }
        let problem = DNSServiceBrowse(&browsing, 0, 0, PhoneBrowser.type, nil, { _, flags, network, error, name, type, domain, me in
            guard error == kDNSServiceErr_NoError, let name, let type, let domain, let me else { return }
            Unmanaged<PhoneBrowser>.fromOpaque(me).takeUnretainedValue()
                .changed(flags & kDNSServiceFlagsAdd != 0, String(cString: name), network, type, domain)
        }, Unmanaged.passUnretained(self).toOpaque())
        guard problem == kDNSServiceErr_NoError, let browsing else { return log.error("can't look for phones: \(problem)") }
        DNSServiceSetDispatchQueue(browsing, .main)
    }

    func stop() {
        if let browsing { DNSServiceRefDeallocate(browsing) }
        browsing = nil
        found.values.forEach { $0.stop() }
        found = [:]
    }

    deinit { stop() }

    private func changed(_ here: Bool, _ name: String, _ network: UInt32, _ type: UnsafePointer<CChar>, _ domain: UnsafePointer<CChar>) {
        let key = "\(network) \(name)"
        found.removeValue(forKey: key)?.stop()
        defer { onChange() }
        guard here else { return }
        let entry = Entry(name: PhoneBrowser.clean(name)) { [weak self] in self?.onChange() }
        found[key] = entry
        // The entry outlives its requests, which stop() ends on this same thread.
        let me = Unmanaged.passUnretained(entry).toOpaque()
        let problem = DNSServiceResolve(&entry.resolving, 0, network, name, type, domain, { _, _, network, error, _, host, port, length, text, me in
            guard error == kDNSServiceErr_NoError, let host, let me else { return }
            let entry = Unmanaged<Entry>.fromOpaque(me).takeUnretainedValue()
            func value(_ key: String) -> String? {
                var n: UInt8 = 0
                guard let v = TXTRecordGetValuePtr(length, text, key, &n) else { return nil }
                return String(decoding: UnsafeRawBufferPointer(start: v, count: Int(n)), as: UTF8.self)
            }
            entry.id = value("id").flatMap { $0.range(of: "^[0-9a-f]{16}$", options: .regularExpression) == nil ? nil : $0 }
            entry.paired = value("p")
            entry.port = port
            if let old = entry.looking { DNSServiceRefDeallocate(old) }
            entry.looking = nil
            entry.addresses = []
            let problem = DNSServiceGetAddrInfo(&entry.looking, 0, network, DNSServiceProtocol(kDNSServiceProtocol_IPv4), host, { _, flags, _, error, _, address, _, me in
                guard error == kDNSServiceErr_NoError, let address, let me, address.pointee.sa_family == sa_family_t(AF_INET) else { return }
                let entry = Unmanaged<Entry>.fromOpaque(me).takeUnretainedValue()
                let a = address.withMemoryRebound(to: sockaddr_in.self, capacity: 1) { $0.pointee.sin_addr.s_addr }
                entry.addresses.removeAll { $0 == a }
                if flags & kDNSServiceFlagsAdd != 0 { entry.addresses.append(a) }
                entry.onChange()
            }, me)
            if problem == kDNSServiceErr_NoError, let looking = entry.looking { DNSServiceSetDispatchQueue(looking, .main) }
        }, me)
        if problem == kDNSServiceErr_NoError, let resolving = entry.resolving { DNSServiceSetDispatchQueue(resolving, .main) }
    }

    /// Anyone on the network can choose a name.
    private static func clean(_ name: String) -> String {
        let bad = CharacterSet.controlCharacters.union(CharacterSet(charactersIn: "\u{202A}\u{202B}\u{202C}\u{202D}\u{202E}\u{2066}\u{2067}\u{2068}\u{2069}"))
        let good = String(name.unicodeScalars.map { bad.contains($0) ? " " : Character($0) }).trimmingCharacters(in: .whitespaces)
        return good.isEmpty ? "Phone" : String(good.prefix(60))
    }
}
