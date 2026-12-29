import Foundation

public extension InstantClient {
    func replyMap(messageID: String, places: [String], dark: Bool = false) async throws -> Data {
        var request = try await makeRequest("POST", ["messages", messageID, "map"])
        request.httpBody = try JSONEncoder().encode(["places": places])
        request.setValue("image/png", forHTTPHeaderField: "Accept")
        request.setValue(dark ? "dark" : "light", forHTTPHeaderField: "Impo-Map-Appearance")
        let (data, response) = try await authorizedData(for: request)
        guard let http = response as? HTTPURLResponse else { throw InstantClientError.invalidResponse }
        guard http.statusCode == 200 else { throw decodeError(data: data, statusCode: http.statusCode) }
        guard http.mimeType == "image/png", data.count <= 2 * 1024 * 1024 else { throw InstantClientError.invalidResponse }
        return data
    }
}
