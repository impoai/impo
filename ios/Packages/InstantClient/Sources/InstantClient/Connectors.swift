import Foundation

public enum ConnectionStatus: String, Codable, Sendable {
    case disconnected, pending, connected, expired
}

/// Connection status is verified by Instant's server, never inferred from OAuth UI dismissal.
public struct ConnectorStatus: Decodable, Equatable, Sendable {
    public let status: ConnectionStatus
    public let email: String?
    public let expiresAt: String?
    public let author: FamilyAuthor?

    public init(status: ConnectionStatus, email: String? = nil, expiresAt: String? = nil, author: FamilyAuthor? = nil) {
        self.status = status
        self.email = email
        self.expiresAt = expiresAt
        self.author = author
    }
}

/// A tool of a custom MCP server that Impo cannot use.
public struct SkippedTool: Codable, Equatable, Sendable {
    public let name: String
    public init(name: String) { self.name = name }
}

/// One app on the server's connector shelf, with this user's connection state.
public struct ConnectorSummary: Codable, Equatable, Identifiable, Sendable {
    public let toolkit: String
    public let name: String
    public let description: String?
    public let logoURL: String?
    public let featured: Bool
    public let status: ConnectionStatus
    public let email: String?
    public let expiresAt: String?
    public let customID: String?
    public let kind: String?
    public let revision: Int?
    public let url: String?
    public let authType: String?
    public let headerNames: [String]?
    public let toolCount: Int?
    public let skippedTools: [SkippedTool]?
    public let testedAt: String?
    public let pendingEdit: Bool?
    public let error: String?
    public let author: FamilyAuthor?
    public var id: String { toolkit }
    public var isCustom: Bool { kind == "custom_mcp" }
    enum CodingKeys: String, CodingKey {
        case toolkit, name, description, logoURL, featured, status, email, expiresAt
        case customID = "id"
        case kind, revision, url, authType, headerNames, toolCount, skippedTools, testedAt, pendingEdit, error, author
    }

    public var connection: ConnectorStatus { ConnectorStatus(status: status, email: email, expiresAt: expiresAt, author: author) }

    public func with(_ connection: ConnectorStatus) -> ConnectorSummary {
        ConnectorSummary(toolkit: toolkit, name: name, description: description, logoURL: logoURL, featured: featured, status: connection.status, email: connection.email, expiresAt: connection.expiresAt, customID: customID, kind: kind, revision: revision, url: url, authType: authType, headerNames: headerNames, toolCount: toolCount, skippedTools: skippedTools, testedAt: testedAt, pendingEdit: pendingEdit, error: error, author: connection.status == .disconnected ? nil : (connection.author ?? author))
    }

    public init(toolkit: String, name: String, description: String? = nil, logoURL: String? = nil, featured: Bool = false, status: ConnectionStatus, email: String? = nil, expiresAt: String? = nil, customID: String? = nil, kind: String? = nil, revision: Int? = nil, url: String? = nil, authType: String? = nil, headerNames: [String]? = nil, toolCount: Int? = nil, skippedTools: [SkippedTool]? = nil, testedAt: String? = nil, pendingEdit: Bool? = nil, error: String? = nil, author: FamilyAuthor? = nil) {
        self.toolkit = toolkit
        self.name = name
        self.description = description
        self.logoURL = logoURL
        self.featured = featured
        self.status = status
        self.email = email
        self.expiresAt = expiresAt
        self.customID = customID; self.kind = kind; self.revision = revision; self.url = url
        self.authType = authType; self.headerNames = headerNames; self.toolCount = toolCount; self.skippedTools = skippedTools
        self.testedAt = testedAt; self.pendingEdit = pendingEdit; self.error = error
        self.author = author
    }
}

public struct ConnectorList: Codable, Equatable, Sendable {
    /// Connections that need reconnecting come first (contracts/client-protocol.md, Needs attention).
    public let connectors: [ConnectorSummary]
    /// How many connections need reconnecting; the server's count, which the sidebar shows.
    public let expired: Int
    public let customAvailable: Bool?
    public let catalogUnavailable: Bool?

    public init(connectors: [ConnectorSummary], expired: Int, customAvailable: Bool?, catalogUnavailable: Bool?) {
        self.connectors = connectors
        self.expired = expired
        self.customAvailable = customAvailable
        self.catalogUnavailable = catalogUnavailable
    }
}

public struct ConnectorConnectResponse: Decodable, Equatable, Sendable {
    public let redirectURL: String
    public let expiresAt: String
}

/// Write-only request. Never persist this draft or include it in diagnostics.
public struct CustomConnectorDraft: Sendable {
    public var name: String
    public var url: String?
    public var authType: String
    public var bearer: String?
    public var headers: [String: String]?
    public init(name: String, url: String? = nil, authType: String, bearer: String? = nil, headers: [String: String]? = nil) {
        self.name = name; self.url = url; self.authType = authType; self.bearer = bearer; self.headers = headers
    }
    func body(requestID: String, revision: Int?) -> JSONValue {
        var fields: [String: JSONValue] = ["requestId": .string(requestID), "name": .string(name), "authType": .string(authType)]
        if let revision { fields["expectedRevision"] = .number(Double(revision)) }
        if let url { fields["url"] = .string(url) }
        if let bearer { fields["bearer"] = .string(bearer) }
        if let headers { fields["headers"] = .object(headers.mapValues { .string($0) }) }
        return .object(fields)
    }
}
public struct CustomConnectorControl: Decodable, Sendable {
    public let connector: ConnectorSummary
    public let redirectURL: String?
}
