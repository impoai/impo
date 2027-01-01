import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

public struct StoryPreviewError: Error, Sendable {
    public let code: String
}

private let storyService = "https://impo-story-internal-26.cctools.workers.dev/v1"

extension InstantClient {
    public func storyPreview(_ data: Data, speech: Bool = false, image: Bool = false) async throws -> Data {
        guard let endpoint = URL(string: "\(storyService)/story") else { throw InstantClientError.invalidResponse }
        return try await storyData(endpoint, body: data, timeout: speech || image ? 82 : 32)
    }

    public static func validStoryAudioID(_ id: String) -> Bool {
        id.utf8.count == 64 && id.utf8.allSatisfy { (48...57).contains($0) || (97...102).contains($0) }
    }

    public func storyVoice(url: String, audioID: String) async throws -> Data {
        guard Self.validStoryAudioID(audioID), url.hasPrefix("\(storyService)/voice/\(audioID)?"),
              let endpoint = URL(string: url), endpoint.fragment == nil, endpoint.query?.isEmpty == false else {
            throw InstantClientError.invalidResponse
        }
        return try await storyData(endpoint, body: nil, timeout: 32)
    }

    private func storyData(_ endpoint: URL, body: Data?, timeout: TimeInterval) async throws -> Data {
        var request = try await makeRequest(body == nil ? "GET" : "POST", ["stories"])
        guard request.url?.scheme == "https", request.url?.host == "api.impo.ai" else {
            throw InstantClientError.invalidResponse
        }
        request.url = endpoint
        request.timeoutInterval = timeout
        request.cachePolicy = .reloadIgnoringLocalCacheData
        request.httpShouldHandleCookies = false
        request.httpBody = body
        if body == nil {
            request.setValue(nil, forHTTPHeaderField: "Content-Type")
            request.setValue("no-store", forHTTPHeaderField: "Cache-Control")
        }
        let (bytes, response) = try await authorizedData(for: request)
        guard let http = response as? HTTPURLResponse, http.url == endpoint else { throw InstantClientError.invalidResponse }
        guard (200..<300).contains(http.statusCode) else {
            struct Failure: Decodable { let error: String }
            throw StoryPreviewError(code: (try? JSONDecoder().decode(Failure.self, from: bytes))?.error ?? "offline")
        }
        if body == nil {
            guard http.statusCode == 200, http.mimeType == "application/octet-stream" else {
                throw InstantClientError.invalidResponse
            }
        }
        return bytes
    }
}
