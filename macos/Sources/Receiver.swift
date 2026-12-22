import Foundation
import Network
import Security
import CryptoKit

// The key stays in memory. LibreSSL reads its DER representation on a private pipe.
private func identity() throws -> (sec_identity_t, String) {
    let attributes: [String:Any] = [kSecAttrKeyType as String:kSecAttrKeyTypeRSA,
                                    kSecAttrKeySizeInBits as String:2048]
    guard let key = SecKeyCreateRandomKey(attributes as CFDictionary, nil),
          let der = SecKeyCopyExternalRepresentation(key, nil) else { throw PairError.unavailable }
    let process = Process(), input = Pipe(), output = Pipe()
    process.executableURL = URL(fileURLWithPath: "/usr/bin/openssl")
    process.arguments = ["req","-new","-x509","-sha256","-days","1","-subj","/CN=XUI Manager",
                         "-keyform","DER","-key","/dev/stdin","-outform","DER"]
    process.standardInput = input
    process.standardOutput = output
    process.standardError = FileHandle.nullDevice
    try process.run()
    try input.fileHandleForWriting.write(contentsOf: der as Data)
    try input.fileHandleForWriting.close()
    let bytes = output.fileHandleForReading.readDataToEndOfFile()
    process.waitUntilExit()
    guard process.terminationStatus == 0,
          let cert = SecCertificateCreateWithData(nil, bytes as CFData),
          let result = SecIdentityCreate(nil, cert, key), let tls = sec_identity_create(result)
    else { throw PairError.unavailable }
    return (tls, SHA256.hash(data: bytes).map { String(format:"%02x",$0) }.joined())
}

func localAddresses() -> [String] {
    var head: UnsafeMutablePointer<ifaddrs>?
    guard getifaddrs(&head) == 0 else { return [] }
    defer { freeifaddrs(head) }
    var cursor = head, addresses = [String]()
    while let entry = cursor?.pointee {
        cursor = entry.ifa_next
        guard String(cString: entry.ifa_name).hasPrefix("en"),
              let addr = entry.ifa_addr, addr.pointee.sa_family == AF_INET else { continue }
        var host = [CChar](repeating: 0, count: Int(NI_MAXHOST))
        guard getnameinfo(addr, socklen_t(addr.pointee.sa_len), &host, socklen_t(host.count),
                          nil, 0, NI_NUMERICHOST) == 0 else { continue }
        let ip = String(cString: host)
        let octets = ip.split(separator:".").compactMap { Int($0) }
        if ip.hasPrefix("10.") || ip.hasPrefix("192.168.") ||
            (ip.hasPrefix("172.") && (16...31).contains(octets[1])) { addresses.append(ip) }
    }
    return addresses
}

struct Invite {
    let ip: String
    let port: UInt16
    let token: String
    let pin: String
    var qr: String { "xuimwifi1:\(ip):\(port):\(token):\(pin)" }
}

struct Upload {
    private var data = Data()
    mutating func append(_ chunk: Data, token: String) throws -> [Panel]? {
        data.append(chunk)
        guard data.count <= 1048576 + 8192 else { throw PairError.invalid }
        guard let separator = data.range(of: Data("\r\n\r\n".utf8)) else {
            if data.count > 8192 { throw PairError.invalid }
            return nil
        }
        guard separator.lowerBound <= 8192,
              let header = String(data:data[..<separator.lowerBound], encoding:.ascii)
        else { throw PairError.invalid }
        let lines = header.components(separatedBy:"\r\n")
        let fields = lines.dropFirst().map { $0.lowercased() }
        let sizes = fields.filter { $0.hasPrefix("content-length:") }
        guard lines.first == "POST /\(token) HTTP/1.1",
              !fields.contains(where: { $0.hasPrefix("transfer-encoding:") }),
              sizes.count == 1, let length = Int(sizes[0].dropFirst(15).trimmingCharacters(in:.whitespaces)),
              (1...1048576).contains(length) else { throw PairError.invalid }
        let body = data[separator.upperBound...]
        if body.count < length { return nil }
        guard body.count == length else { throw PairError.invalid }
        return try Panel.parse(body)
    }
}

// All listener state transitions run on the main queue.
final class Receiver {
    enum Event { case ready(Invite), review([Panel]), failed }
    private var listener: NWListener?
    private var connections = [NWConnection]()
    private var pending: NWConnection?
    private let token = UUID().uuidString.replacingOccurrences(of:"-",with:"").lowercased()
    private var callback: ((Event)->Void)?

    func start(ip: String, event: @escaping (Event)->Void) {
        callback = event
        DispatchQueue.global(qos:.userInitiated).async { [weak self] in
            let credentials = try? identity()
            DispatchQueue.main.async {
                guard let self, self.callback != nil else { return }
                guard let (tls,pin) = credentials else { return self.fail() }
                let options = NWProtocolTLS.Options()
                sec_protocol_options_set_local_identity(options.securityProtocolOptions, tls)
                let parameters = NWParameters(tls:options)
                parameters.requiredLocalEndpoint = .hostPort(host:NWEndpoint.Host(ip), port:.any)
                guard let listener = try? NWListener(using:parameters) else { return self.fail() }
                self.listener = listener
                listener.stateUpdateHandler = { [weak self, weak listener] state in
                    guard let self else { return }
                    switch state {
                    case .ready:
                        guard let port = listener?.port else { return self.fail() }
                        self.callback?(.ready(Invite(ip:ip, port:port.rawValue, token:self.token, pin:pin)))
                    case .failed: self.fail()
                    default: break
                    }
                }
                listener.newConnectionHandler = { [weak self] connection in self?.accept(connection) }
                listener.start(queue:.main)
            }
        }
        DispatchQueue.main.asyncAfter(deadline:.now()+120) { [weak self] in self?.fail() }
    }

    private func accept(_ connection: NWConnection) {
        guard callback != nil, pending == nil, connections.count < 4 else { return connection.cancel() }
        connections.append(connection)
        connection.start(queue:.main)
        read(connection, upload:Upload())
        DispatchQueue.main.asyncAfter(deadline:.now()+10) { [weak self, weak connection] in
            if let connection, self?.pending !== connection { self?.drop(connection) }
        }
    }

    private func drop(_ connection: NWConnection) {
        connection.cancel()
        connections.removeAll { $0 === connection }
    }

    private func read(_ connection: NWConnection, upload: Upload) {
        connection.receive(minimumIncompleteLength:1, maximumLength:65536) { [weak self] bytes,_,done,error in
            guard let self, self.callback != nil, self.pending == nil,
                  self.connections.contains(where: { $0 === connection }) else { return }
            var next = upload
            do {
                guard error == nil, let bytes else { return self.drop(connection) }
                if let panels = try next.append(bytes, token:self.token) {
                    self.pending = connection
                    self.listener?.cancel()
                    for other in self.connections where other !== connection { self.drop(other) }
                    self.callback?(.review(panels))
                } else if done { self.drop(connection) }
                else { self.read(connection, upload:next) }
            } catch { self.drop(connection) }
        }
    }

    private func fail() {
        let notify = callback
        stop()
        notify?(.failed)
    }

    func stop(saved: Bool = false) {
        callback = nil
        listener?.cancel()
        listener = nil
        for connection in connections {
            if saved && connection === pending {
                let response = Data("HTTP/1.1 204 No Content\r\nConnection: close\r\n\r\n".utf8)
                connection.send(content:response, completion:.contentProcessed { _ in connection.cancel() })
            } else { connection.cancel() }
        }
        connections.removeAll()
        pending = nil
    }
}
