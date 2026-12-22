import Foundation
import Security

enum Vault {
    private static let query: [String:Any] = [
        kSecClass as String: kSecClassGenericPassword,
        kSecAttrService as String: "dev.autorasqr.xuimanager.mac",
        kSecAttrAccount as String: "PairedPanels"
    ]

    static func load() throws -> [Panel] {
        var request = query
        request[kSecReturnData as String] = true
        var item: CFTypeRef?
        let status = SecItemCopyMatching(request as CFDictionary, &item)
        if status == errSecItemNotFound { return [] }
        guard status == errSecSuccess, let data = item as? Data else { throw PairError.unavailable }
        return try JSONDecoder().decode([Panel].self, from: data)
    }

    static func save(_ panels: [Panel]) throws {
        if panels.isEmpty {
            let status = SecItemDelete(query as CFDictionary)
            guard status == errSecSuccess || status == errSecItemNotFound else { throw PairError.unavailable }
            return
        }
        let changes = [kSecValueData as String: try JSONEncoder().encode(panels)]
        var status = SecItemUpdate(query as CFDictionary, changes as CFDictionary)
        if status == errSecItemNotFound {
            var item = query
            item[kSecValueData as String] = changes[kSecValueData as String]
            item[kSecAttrAccessible as String] = kSecAttrAccessibleWhenUnlockedThisDeviceOnly
            status = SecItemAdd(item as CFDictionary, nil)
        }
        guard status == errSecSuccess else { throw PairError.unavailable }
    }
}

private final class NoRedirect: NSObject, URLSessionTaskDelegate {
    func urlSession(_ session: URLSession, task: URLSessionTask,
                    willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest,
                    completionHandler: @escaping (URLRequest?) -> Void) {
        completionHandler(nil)
    }
}

extension Panel {
    func loginRequest(password: String, csrf: String?) throws -> URLRequest {
        guard let base = endpoint else { throw PairError.invalid }
        var request = URLRequest(url: base.appendingPathComponent("login"))
        request.httpMethod = "POST"
        if let csrf {
            request.setValue("application/json", forHTTPHeaderField: "Content-Type")
            request.setValue(csrf, forHTTPHeaderField: "X-CSRF-Token")
            request.httpBody = try JSONEncoder().encode(["username": username, "password": password])
        } else {
            guard let user = username.addingPercentEncoding(withAllowedCharacters: .alphanumerics),
                  let pass = password.addingPercentEncoding(withAllowedCharacters: .alphanumerics)
            else { throw PairError.invalid }
            request.setValue("application/x-www-form-urlencoded", forHTTPHeaderField: "Content-Type")
            request.httpBody = Data("username=\(user)&password=\(pass)".utf8)
        }
        return request
    }

    func signIn() async throws -> [HTTPCookie] {
        guard let base = endpoint, let password, !password.isEmpty,
              let major = Int(version.drop(while: { $0 == "v" || $0 == "V" }).prefix(while: \.isNumber)),
              major >= 2 else { return [] }
        let config = URLSessionConfiguration.ephemeral
        config.timeoutIntervalForRequest = 15
        config.urlCredentialStorage = nil
        let session = URLSession(configuration: config, delegate: NoRedirect(), delegateQueue: nil)
        defer { session.invalidateAndCancel() }

        struct Reply: Decodable { let success: Bool; let obj: String? }
        func send(_ request: URLRequest) async throws -> Data {
            let (body, response) = try await session.data(for: request)
            guard let http = response as? HTTPURLResponse, (200..<300).contains(http.statusCode)
            else { throw URLError(.badServerResponse) }
            return body
        }
        var csrf: String?
        if major >= 3 {
            let data = try await send(URLRequest(url: base.appendingPathComponent("csrf-token")))
            let result = try JSONDecoder().decode(Reply.self, from: data)
            guard result.success, let token = result.obj, !token.isEmpty else { return [] }
            csrf = token
        }
        let data = try await send(loginRequest(password: password, csrf: csrf))
        struct LoginResult: Decodable { let success: Bool }
        guard try JSONDecoder().decode(LoginResult.self, from: data).success else { return [] }
        return session.configuration.httpCookieStorage?.cookies(for: base.appendingPathComponent("panel/")) ?? []
    }
}
