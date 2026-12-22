import Foundation
import CryptoKit
import zlib

enum PairError: Error {
    case invalid, mixed, damaged, unavailable
}

struct Panel: Codable, Identifiable {
    let name, host: String
    let port: Int
    let path, version, username: String
    let password: String?
    let node: Bool

    var address: String { "\(host):\(port)" }
    var id: String { endpoint?.absoluteString ?? "" }
    var endpoint: URL? {
        let segments = path.split(separator: "/")
        guard (1...65535).contains(port), !host.isEmpty, host.utf8.count <= 255,
              host.utf8.allSatisfy({ (45...46).contains($0) || (48...58).contains($0)
                || (65...90).contains($0) || (97...122).contains($0) }),
              !segments.contains("."), !segments.contains(".."), !path.contains("\\") else { return nil }
        var c = URLComponents()
        c.scheme = "https"
        c.host = host.contains(":") ? "[\(host)]" : host.lowercased()
        c.port = port
        c.path = "/" + segments.map { String($0) + "/" }.joined()
        return c.url
    }

    static func parse(_ data: Data) throws -> [Panel] {
        struct Export: Decodable {
            let format: String
            let profiles: [Panel]
        }
        let bundle = try JSONDecoder().decode(Export.self, from: data)
        guard bundle.format == "xuimac1", !bundle.profiles.isEmpty,
              bundle.profiles.allSatisfy({ $0.endpoint?.host != nil }) else { throw PairError.invalid }
        var seen = Set<String>()
        return bundle.profiles.filter { seen.insert($0.id).inserted }
    }
}

struct Collector {
    private var session = ""
    private var key = ""
    private var parts = [Int:String]()
    private(set) var total = 0
    var received: Int { parts.count }

    mutating func scan(_ code: String) throws -> [Panel]? {
        let f = code.split(separator: ":", omittingEmptySubsequences: false).map(String.init)
        guard f.count == 6, f[0] == "xuimac1", f[1].count == 6,
              let index = Int(f[2]), let count = Int(f[3]), (1...999).contains(count),
              (1...count).contains(index), f[4].count == 43, decode(f[4])?.count == 32,
              (1...500).contains(f[5].utf8.count) else { throw PairError.invalid }
        if total == 0 {
            session = f[1]
            key = f[4]
            total = count
        }
        guard session == f[1], key == f[4], total == count else { throw PairError.mixed }
        if let old = parts[index], old != f[5] { throw PairError.damaged }
        parts[index] = f[5]
        guard received == total else { return nil }
        guard let data = decode((1...total).compactMap { parts[$0] }.joined()),
              let secret = decode(key) else { throw PairError.damaged }
        // Android TransferCodec.sealBytes uses the existing xuim1 envelope.
        let compressed = try AES.GCM.open(AES.GCM.SealedBox(combined: data),
            using: SymmetricKey(data: secret), authenticating: Data("xuim1".utf8))
        var size: uLong = 1 << 20
        var buffer = [UInt8](repeating: 0, count: Int(size))
        let status = compressed.withUnsafeBytes {
            uncompress(&buffer, &size, $0.bindMemory(to: UInt8.self).baseAddress, uLong($0.count))
        }
        guard status == Z_OK else { throw PairError.damaged }
        return try Panel.parse(Data(buffer.prefix(Int(size))))
    }

    private func decode(_ text: String) -> Data? {
        let base = text.replacingOccurrences(of: "-", with: "+").replacingOccurrences(of: "_", with: "/")
        return Data(base64Encoded: base + String(repeating: "=", count: (4 - base.count % 4) % 4))
    }
}
