import Foundation

/// Codes Impo texts to mainland China numbers itself (contracts/china-sms.md).
public enum ChinaSms {
    /// Whether this E.164 number takes the China route instead of Clerk's own SMS.
    public static func isChinaMobile(_ phone: String) -> Bool {
        phone.range(of: #"^\+861[3-9]\d{9}$"#, options: .regularExpression) != nil
    }

    /// The server has no China SMS (404 or 503 `china_sms_unavailable`): use Clerk's own SMS for this number.
    public struct Unavailable: Error, Sendable {}

    /// Texts a sign-in code. No session is sent.
    public static func sendSignInCode(phone: String, baseURL: URL, session: URLSession = .shared) async throws {
        _ = try await post(["sign-in", "china-sms", "codes"], ["phone": phone], token: nil, baseURL: baseURL, session: session)
    }

    /// Checks a sign-in code and returns a one-time Clerk sign-in ticket.
    public static func signInTicket(phone: String, code: String, baseURL: URL, session: URLSession = .shared) async throws -> String {
        struct Response: Decodable { let ticket: String }
        let data = try await post(["sign-in", "china-sms", "tickets"], ["phone": phone, "code": code], token: nil, baseURL: baseURL, session: session)
        return try JSONDecoder().decode(Response.self, from: data).ticket
    }

    /// Texts a code to a number the signed-in account adds.
    public static func sendAddPhoneCode(phone: String, token: String, baseURL: URL, session: URLSession = .shared) async throws {
        _ = try await post(["account", "china-phone", "codes"], ["phone": phone], token: token, baseURL: baseURL, session: session)
    }

    /// Checks the code and adds the number to the signed-in account as verified.
    public static func addPhone(phone: String, code: String, token: String, baseURL: URL, session: URLSession = .shared) async throws {
        _ = try await post(["account", "china-phone"], ["phone": phone, "code": code], token: token, baseURL: baseURL, session: session)
    }

    private static func post(_ path: [String], _ body: [String: String], token: String?, baseURL: URL, session: URLSession) async throws -> Data {
        var url = baseURL.appendingPathComponent("api/v1")
        for part in path { url.appendPathComponent(part) }
        var request = URLRequest(url: url)
        request.httpMethod = "POST"
        request.timeoutInterval = 20
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.setValue(InterfaceLanguage.current, forHTTPHeaderField: InterfaceLanguage.header)
        if let token { request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization") }
        request.httpBody = try JSONEncoder().encode(body)
        let (data, response) = try await session.impoData(for: request)
        guard let http = response as? HTTPURLResponse else { throw InstantClientError.invalidResponse }
        if (200..<300).contains(http.statusCode) { return data }
        struct Envelope: Decodable { struct Detail: Decodable { let code: String; let message: String; let retryable: Bool? }; let error: Detail; let requestId: String? }
        let body = try? JSONDecoder().decode(Envelope.self, from: data)
        if http.statusCode == 404 || body?.error.code == "china_sms_unavailable" { throw Unavailable() }
        guard let body else { throw InstantClientError.unexpectedHTTPStatus(http.statusCode) }
        throw InstantAPIError(statusCode: http.statusCode, code: body.error.code, message: body.error.message, retryable: body.error.retryable ?? false, requestId: body.requestId)
    }
}
