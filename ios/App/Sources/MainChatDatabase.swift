import CryptoKit
import Foundation
import InstantClient
import SQLite3

final class MainChatDatabase {
    struct Checkpoint {
        let version: Int
        let cursor: String?
        let ready: Bool
    }

    struct History {
        let messages: [ConversationMessage]
        let activeSubmissions: [ActiveSubmission]
        let gaps: [MessageSyncGap]
        var gap: MessageSyncGap? { gaps.last }
        let hasOlder: Bool
    }

    struct StorageError: Error {
        let status: Int32
    }

    struct BodyRetry {
        let id: String
        let sequence: Int
        let attempt: Int
        let due: Date
    }

    struct FilePurge {
        let scopeOwner: String
        let fileID: String
    }

    private enum Parameter {
        case text(String)
        case integer(Int)
        case blob(Data)
        case null
    }

    private let db: OpaquePointer
    let file: URL
    private let encoder = JSONEncoder()
    private let decoder = JSONDecoder()

    static var root: URL {
        FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("MainChatSync-1", isDirectory: true)
    }

    init(scope: String, root: URL? = nil) throws {
        let hash = SHA256.hash(data: Data(scope.utf8)).map { String(format: "%02x", $0) }.joined()
        var directory = (root ?? Self.root).appendingPathComponent(hash, isDirectory: true)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true,
                                                attributes: [.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication])
        var values = URLResourceValues()
        values.isExcludedFromBackup = true
        try directory.setResourceValues(values)
        file = directory.appendingPathComponent("messages.sqlite")
        db = try Self.open(file, flags: SQLITE_OPEN_READWRITE | SQLITE_OPEN_CREATE)
        try execute("""
            PRAGMA foreign_keys = ON;
            PRAGMA journal_mode = WAL;
            CREATE TABLE IF NOT EXISTS sync (id INTEGER PRIMARY KEY CHECK(id = 1), version INTEGER NOT NULL, cursor TEXT, ready INTEGER NOT NULL DEFAULT 0);
            INSERT OR IGNORE INTO sync (id, version) VALUES (1, 0);
            CREATE TABLE IF NOT EXISTS spaces (owner TEXT PRIMARY KEY, conversation TEXT, membership TEXT, inventory BLOB, active BLOB, position INTEGER, covered_from INTEGER);
            CREATE TABLE IF NOT EXISTS messages (
                owner TEXT NOT NULL REFERENCES spaces(owner) ON DELETE CASCADE,
                sequence INTEGER NOT NULL, id TEXT NOT NULL, raw BLOB NOT NULL, confirmed INTEGER NOT NULL,
                PRIMARY KEY(owner, sequence), UNIQUE(owner, id)
            );
            CREATE TABLE IF NOT EXISTS gaps (
                owner TEXT NOT NULL REFERENCES spaces(owner) ON DELETE CASCADE,
                lower INTEGER NOT NULL, upper INTEGER NOT NULL,
                PRIMARY KEY(owner, upper), CHECK(lower < upper)
            );
            CREATE TABLE IF NOT EXISTS tombstones (
                owner TEXT NOT NULL REFERENCES spaces(owner) ON DELETE CASCADE,
                sequence INTEGER NOT NULL, id TEXT NOT NULL,
                PRIMARY KEY(owner, sequence)
            );
            CREATE TABLE IF NOT EXISTS migrated (owner TEXT PRIMARY KEY, conversation TEXT NOT NULL);
            CREATE TABLE IF NOT EXISTS body_retries (
                owner TEXT NOT NULL, sequence INTEGER NOT NULL, id TEXT NOT NULL, attempt INTEGER NOT NULL, due INTEGER NOT NULL,
                PRIMARY KEY(owner, sequence), FOREIGN KEY(owner, sequence) REFERENCES messages(owner, sequence) ON DELETE CASCADE
            );
            CREATE INDEX IF NOT EXISTS body_retries_due ON body_retries(owner, due, sequence);
            CREATE TABLE IF NOT EXISTS delivered_purges (
                scope_owner TEXT NOT NULL, file_id TEXT NOT NULL, pending INTEGER NOT NULL,
                PRIMARY KEY(scope_owner, file_id)
            );
            CREATE TABLE IF NOT EXISTS delivered_links (
                scope_owner TEXT NOT NULL, message_id TEXT NOT NULL, file_id TEXT NOT NULL,
                PRIMARY KEY(scope_owner, message_id, file_id)
            );
            CREATE INDEX IF NOT EXISTS delivered_links_file ON delivered_links(scope_owner, file_id);
            CREATE TABLE IF NOT EXISTS drive_pages (owner TEXT NOT NULL, list TEXT NOT NULL, raw BLOB NOT NULL, PRIMARY KEY(owner, list));
            """)
    }

    private init(reading file: URL) throws {
        self.file = file
        db = try Self.open(file, flags: SQLITE_OPEN_READONLY)
    }

    private static func open(_ file: URL, flags: Int32) throws -> OpaquePointer {
        var opened: OpaquePointer?
        let status = sqlite3_open_v2(file.path, &opened, flags | SQLITE_OPEN_FULLMUTEX, nil)
        guard status == SQLITE_OK, let opened else {
            sqlite3_close(opened)
            throw StorageError(status: status)
        }
        sqlite3_busy_timeout(opened, 2_000)
        return opened
    }

    deinit { sqlite3_close(db) }

    static func removeAll() { try? FileManager.default.removeItem(at: root) }

    func checkpoint() throws -> Checkpoint {
        try query("SELECT version, cursor, ready FROM sync WHERE id = 1") { row in
            Checkpoint(version: Int(sqlite3_column_int64(row, 0)), cursor: string(row, 1), ready: sqlite3_column_int(row, 2) != 0)
        }.first ?? Checkpoint(version: 0, cursor: nil, ready: false)
    }

    func clearContinuation() throws { try execute("UPDATE sync SET cursor = NULL WHERE id = 1") }

    func restartFromZero() throws { try execute("UPDATE sync SET version = 0, cursor = NULL WHERE id = 1") }

    func inventory() throws -> [MessageSyncSpace] {
        try query("SELECT inventory FROM spaces WHERE inventory IS NOT NULL ORDER BY position") { row in
            try decoder.decode(MessageSyncSpace.self, from: blob(row, 0))
        }
    }

    func conversation(owner: String) throws -> String? {
        try query("SELECT conversation FROM spaces WHERE owner = ?", [.text(owner)]) { string($0, 0) }.first ?? nil
    }

    func isDeleted(owner: String, id: String) throws -> Bool {
        try query("SELECT 1 FROM tombstones WHERE owner = ? AND id = ?", [.text(owner), .text(id)]) { _ in true }.first == true
    }

    func deletedMessages(owner: String) throws -> Set<String> {
        Set(try query("SELECT id FROM tombstones WHERE owner = ?", [.text(owner)]) { string($0, 0)! })
    }

    func deleteMessage(owner: String, scopeOwner: String, id: String, sequence: Int) throws {
        try transaction { try applyDeletion(owner: owner, scopeOwner: scopeOwner, id: id, sequence: sequence) }
    }

    private func applyDeletion(owner: String, scopeOwner: String, id: String, sequence: Int) throws {
        let key: [Parameter] = [.text(owner), .integer(sequence), .text(id)]
        try queueMessagePurge(owner: owner, scopeOwner: scopeOwner, id: id, sequence: sequence)
        try statement("INSERT OR REPLACE INTO tombstones (owner, sequence, id) VALUES (?, ?, ?)", key)
        try statement("DELETE FROM messages WHERE owner = ? AND sequence = ? AND id = ?", key)
    }

    func apply(_ page: MessageSyncPage) throws {
        try transaction {
            let checkpoint = try checkpoint()
            let base = checkpoint.version
            let initialImport = base == 0 && !checkpoint.ready
            let existing = try query("SELECT owner, conversation, membership, inventory IS NOT NULL, json_extract(CAST(inventory AS TEXT), '$.kind') FROM spaces") { row in
                (owner: string(row, 0)!, conversation: string(row, 1), membership: string(row, 2), confirmed: sqlite3_column_int(row, 3) != 0, kind: string(row, 4))
            }
            let incoming = Dictionary(page.spaces.map { ($0.ownerId, $0) }, uniquingKeysWith: { _, latest in latest })
            for old in existing {
                let space = incoming[old.owner]
                let accessChanged = space == nil || (old.confirmed && space?.membershipId != old.membership)
                if accessChanged || space?.conversationId != old.conversation {
                    let scopeOwner = (old.kind ?? space?.kind) == "personal" ? "" : old.owner
                    if accessChanged { try queueSpacePurge(scopeOwner: scopeOwner) }
                    else if old.conversation != nil {
                        let prior = try query("SELECT id, sequence FROM messages WHERE owner = ?", [.text(old.owner)]) {
                            (id: string($0, 0)!, sequence: Int(sqlite3_column_int64($0, 1)))
                        }
                        for row in prior { try queueMessagePurge(owner: old.owner, scopeOwner: scopeOwner, id: row.id, sequence: row.sequence) }
                    }
                    try statement("DELETE FROM spaces WHERE owner = ?", [.text(old.owner)])
                }
            }
            for (position, space) in page.spaces.enumerated() {
                try statement("""
                    INSERT INTO spaces (owner, conversation, membership, inventory, position) VALUES (?, ?, ?, ?, ?)
                    ON CONFLICT(owner) DO UPDATE SET inventory = excluded.inventory, membership = excluded.membership, position = excluded.position
                    """, [.text(space.ownerId), space.conversationId.map(Parameter.text) ?? .null,
                          space.membershipId.map(Parameter.text) ?? .null, .blob(try encoder.encode(space)), .integer(position)])
            }
            for change in page.changes where incoming[change.ownerId]?.conversationId == change.conversationId {
                let owner = Parameter.text(change.ownerId)
                let scopeOwner = incoming[change.ownerId]?.kind == "personal" ? "" : change.ownerId
                let covered = change.gap?.beforeSequence ?? 0
                let firstSnapshot = if initialImport {
                    try query("SELECT covered_from IS NULL FROM spaces WHERE owner = ?", [owner]) { sqlite3_column_int($0, 0) != 0 }.first == true
                } else { false }
                if firstSnapshot {
                    try statement("DELETE FROM gaps WHERE owner = ?", [owner])
                    try statement("UPDATE spaces SET covered_from = ? WHERE owner = ?", [.integer(covered), owner])
                }
                for deleted in change.deleted {
                    try applyDeletion(owner: change.ownerId, scopeOwner: scopeOwner, id: deleted.id, sequence: deleted.sequence)
                }
                for (message, raw) in zip(change.messages, change.rawMessages) {
                    let body = try keepingCachedBody(message, raw: raw, owner: change.ownerId)
                    try store(owner: change.ownerId, message: message, raw: body, replaceConfirmed: true)
                }
                if firstSnapshot {
                    try statement("DELETE FROM messages WHERE owner = ? AND confirmed = 0 AND sequence >= ?",
                                  [owner, .integer(covered)])
                }
                try statement("UPDATE spaces SET active = ? WHERE owner = ?", [.blob(try encoder.encode(change.activeSubmissions)), owner])
                if let gap = change.gap {
                    let older = checkpoint.ready && base == 0 && gap.afterSequence == 0
                        ? try query("SELECT sequence FROM messages WHERE owner = ? AND sequence < ? ORDER BY sequence DESC LIMIT 1",
                                    [owner, .integer(gap.beforeSequence)]) { Int(sqlite3_column_int64($0, 0)) }.first : nil
                    try merge(.init(afterSequence: older ?? gap.afterSequence, beforeSequence: gap.beforeSequence), owner: change.ownerId)
                }
            }
            try statement("UPDATE sync SET version = ?, cursor = ?, ready = CASE WHEN ? THEN 1 ELSE ready END WHERE id = 1",
                          [.integer(page.nextCursor == nil ? page.version : base), page.nextCursor.map(Parameter.text) ?? .null, .integer(page.nextCursor == nil ? 1 : 0)])
        }
    }

    func rememberDeliveredFile(scopeOwner: String, messageID: String, fileID: String) throws {
        try statement("INSERT OR IGNORE INTO delivered_links (scope_owner, message_id, file_id) VALUES (?, ?, ?)",
                      [.text(scopeOwner), .text(messageID), .text(fileID)])
    }

    func pendingFilePurges() throws -> [FilePurge] {
        try query("SELECT scope_owner, file_id FROM delivered_purges WHERE pending = 1 ORDER BY scope_owner, file_id") {
            FilePurge(scopeOwner: string($0, 0)!, fileID: string($0, 1)!)
        }
    }

    func finishFilePurge(_ purge: FilePurge, stillReadable: Bool) throws {
        let key: [Parameter] = [.text(purge.scopeOwner), .text(purge.fileID)]
        if purge.fileID.isEmpty || stillReadable {
            try statement("DELETE FROM delivered_purges WHERE scope_owner = ? AND file_id = ?", key)
        } else {
            try statement("UPDATE delivered_purges SET pending = 0 WHERE scope_owner = ? AND file_id = ?", key)
        }
    }

    func permitsDeliveredFile(scopeOwner: String, fileID: String) throws -> Bool {
        let purges = try query("SELECT file_id, pending FROM delivered_purges WHERE scope_owner = ? AND file_id IN ('', ?)",
                               [.text(scopeOwner), .text(fileID)]) { (id: string($0, 0)!, pending: sqlite3_column_int($0, 1) != 0) }
        if purges.isEmpty { return true }
        if purges.contains(where: { $0.id.isEmpty || $0.pending }) { return false }
        return try hasFileReference(scopeOwner: scopeOwner, fileID: fileID)
    }

    func hasFileReference(scopeOwner: String, fileID: String) throws -> Bool {
        try query("""
            SELECT 1 FROM delivered_links WHERE scope_owner = ? AND file_id = ?
            UNION ALL
            SELECT 1 FROM spaces s JOIN messages m ON m.owner = s.owner
            JOIN json_each(CAST(m.raw AS TEXT), '$.parts') AS part
            WHERE (s.owner = ? OR (? = '' AND json_extract(CAST(s.inventory AS TEXT), '$.kind') = 'personal'))
              AND CASE WHEN part.type = 'object' THEN part.value ->> '$.type' = 'data-instant-file'
                AND ? IN (part.value ->> '$.data.fileId', part.value ->> '$.data.preview.fileId') ELSE 0 END
            LIMIT 1
            """, [.text(scopeOwner), .text(fileID), .text(scopeOwner), .text(scopeOwner), .text(fileID)]) { _ in true }.first == true
    }

    private func queueSpacePurge(scopeOwner: String) throws {
        try statement("DELETE FROM delivered_links WHERE scope_owner = ?", [.text(scopeOwner)])
        try statement("DELETE FROM delivered_purges WHERE scope_owner = ?", [.text(scopeOwner)])
        try queueFilePurge(scopeOwner: scopeOwner, fileID: "")
    }

    private func queueMessagePurge(owner: String, scopeOwner: String, id: String, sequence: Int) throws {
        let raw = try query("SELECT raw FROM messages WHERE owner = ? AND sequence = ? AND id = ?",
                            [.text(owner), .integer(sequence), .text(id)], { blob($0, 0) }).first
        let files = try raw.map { try decoder.decode(ConversationMessage.self, from: $0).files } ?? []
        let key: [Parameter] = [.text(scopeOwner), .text(id)]
        let downloaded = try query("SELECT file_id FROM delivered_links WHERE scope_owner = ? AND message_id = ?", key) { string($0, 0)! }
        try statement("DELETE FROM delivered_links WHERE scope_owner = ? AND message_id = ?", key)
        for fileID in Set(downloaded + files.flatMap { [$0.fileId] + ($0.preview.map { [$0.fileId] } ?? []) }) where !fileID.isEmpty {
            try queueFilePurge(scopeOwner: scopeOwner, fileID: fileID)
        }
    }

    private func queueFilePurge(scopeOwner: String, fileID: String) throws {
        try statement("INSERT OR REPLACE INTO delivered_purges (scope_owner, file_id, pending) VALUES (?, ?, 1)", [.text(scopeOwner), .text(fileID)])
    }

    private func keepingCachedBody(_ message: ConversationMessage, raw: Data, owner: String) throws -> Data {
        guard message.bodyUnavailable || (message.text.isEmpty && !message.hasPartContent),
              let previous = try query("SELECT raw FROM messages WHERE owner = ? AND sequence = ? AND id = ?",
                                       [.text(owner), .integer(message.sequence), .text(message.id)], { blob($0, 0) }).first else { return raw }
        return try mergingBody(from: previous, into: raw)
    }

    private func mergingBody(from source: Data, into destination: Data) throws -> Data {
        guard case .object(let saved) = try decoder.decode(JSONValue.self, from: source),
              case .object(var incoming) = try decoder.decode(JSONValue.self, from: destination) else { return destination }
        if let text = saved["text"]?.string, !text.isEmpty { incoming["text"] = .string(text) }
        incoming["sticker"] = saved["sticker"] ?? incoming["sticker"]
        incoming["spoken"] = saved["spoken"] ?? incoming["spoken"]
        if case .array(let oldParts) = saved["parts"] {
            let parts: [JSONValue] = if case .array(let recent) = incoming["parts"] { recent } else { [] }
            incoming["parts"] = .array(parts + oldParts.filter { !parts.contains($0) })
        }
        return try encoder.encode(JSONValue.object(incoming))
    }

    static func toymixHistory(file: URL, space: MessageSyncSpace) async throws -> ToymixHistory {
        var history = ToymixHistory()
        guard space.kind == "family", let membership = space.membershipId, let conversation = space.conversationId else { return history }
        let reader = try MainChatDatabase(reading: file)
        let owner = Parameter.text(space.ownerId)
        try reader.execute("BEGIN")
        defer { try? reader.execute("ROLLBACK") }
        let valid = try reader.query("SELECT 1 FROM spaces WHERE owner = ? AND membership = ? AND conversation = ?",
                                     [owner, .text(membership), .text(conversation)]) { _ in true }
        guard !valid.isEmpty else { return history }
        history.gap = try reader.query("SELECT lower, upper FROM gaps WHERE owner = ? ORDER BY upper DESC LIMIT 1",
                                       [owner], reader.readGap).first
        _ = try reader.query("""
            SELECT raw FROM messages WHERE owner = ? AND confirmed = 1 AND
                (instr(raw, 'data-impo-mini-game') OR CAST(raw AS TEXT) LIKE '%toymix.app%' OR CAST(raw AS TEXT) LIKE '%impo.ai%fiddle%')
            ORDER BY sequence DESC
            """, [owner]) { row in
            try Task.checkCancellation()
            if let message = try? reader.decoder.decode(ConversationMessage.self, from: reader.blob(row, 0)) {
                history.add(message)
            }
        }
        return history
    }

    func omittedHistory(owner: String, after: Int, before: Int, limit: Int = 50) throws -> MessageSyncGap? {
        let page = try query("SELECT sequence FROM messages WHERE owner = ? AND sequence > ? AND sequence < ? ORDER BY sequence LIMIT ?",
                             [.text(owner), .integer(after), .integer(before), .integer(limit + 1)]) { Int(sqlite3_column_int64($0, 0)) }
        guard limit > 0, page.count > limit else { return nil }
        return MessageSyncGap(afterSequence: page[limit - 1], beforeSequence: before)
    }

    func history(owner: String, from: Int? = nil, before: Int = Int.max, limit: Int = 50, omitted: MessageSyncGap? = nil) throws -> History {
        var gaps = try query("SELECT lower, upper FROM gaps WHERE owner = ? AND upper <= ? ORDER BY upper",
                             [.text(owner), .integer(before)], readGap)
        let gap = gaps.last
        let first = from ?? gap?.beforeSequence ?? 0
        let readLimit = from == nil ? limit + 1 : -1
        func read(_ lower: Int, _ upper: Int) throws -> [ConversationMessage] {
            try query("SELECT raw FROM messages WHERE owner = ? AND sequence < ? AND sequence >= ? ORDER BY sequence DESC LIMIT ?",
                      [.text(owner), .integer(upper), .integer(lower), .integer(readLimit)]) { row in
                try decoder.decode(ConversationMessage.self, from: blob(row, 0))
            }
        }
        var rows = try read(from == nil ? first : max(first, omitted?.beforeSequence ?? 0), before)
        if let omitted, from != nil {
            rows += try read(first, min(before, omitted.afterSequence + 1))
            gaps.removeAll { $0.afterSequence >= omitted.afterSequence && $0.beforeSequence <= omitted.beforeSequence }
            gaps.append(omitted)
            gaps.sort { $0.beforeSequence < $1.beforeSequence }
        }
        let active = try query("SELECT active FROM spaces WHERE owner = ? AND active IS NOT NULL", [.text(owner)]) { row in
            try decoder.decode([ActiveSubmission].self, from: blob(row, 0))
        }.first ?? []
        var visible = from == nil ? Array(rows.prefix(limit).reversed()) : Array(rows.reversed())
        if from == nil, let gap, gap.afterSequence > 0 {
            let earlier = try query("SELECT raw FROM messages WHERE owner = ? AND sequence <= ? ORDER BY sequence DESC LIMIT ?",
                                    [.text(owner), .integer(gap.afterSequence), .integer(limit)]) { row in
                try decoder.decode(ConversationMessage.self, from: blob(row, 0))
            }
            visible.insert(contentsOf: earlier.reversed(), at: 0)
        }
        let older = try query("SELECT 1 FROM messages WHERE owner = ? AND sequence < ? LIMIT 1",
                              [.text(owner), .integer(visible.first?.sequence ?? before)]) { _ in true }.first == true
        return History(messages: visible, activeSubmissions: active, gaps: gaps, hasOlder: older || !gaps.isEmpty)
    }

    func recoverBodies(_ page: ConversationPage, owner: String, membership: String?) throws {
        try transaction {
            let current = try inventory().first { $0.ownerId == owner }
            guard current?.conversationId == page.conversationId, current?.membershipId == membership else { return }
            for (message, raw) in zip(page.messages, page.rawMessages) where !message.bodyUnavailable && (message.hasPartContent || !message.text.isEmpty) {
                let key: [Parameter] = [.text(owner), .integer(message.sequence), .text(message.id)]
                guard let previous = try query("SELECT raw FROM messages WHERE owner = ? AND sequence = ? AND id = ?", key, { blob($0, 0) }).first else { continue }
                let stored = try decoder.decode(ConversationMessage.self, from: previous)
                guard stored.status == message.status, !stored.bodyUnavailable, !stored.hasPartContent, stored.text.isEmpty else { continue }
                try store(owner: owner, message: message, raw: try mergingBody(from: raw, into: previous), replaceConfirmed: true)
            }
        }
    }

    func nextBodyRetry(owner: String) throws -> BodyRetry? {
        try query("SELECT id, sequence, attempt, due FROM body_retries WHERE owner = ? ORDER BY due, sequence LIMIT 1", [.text(owner)]) { row in
            BodyRetry(id: string(row, 0)!, sequence: Int(sqlite3_column_int64(row, 1)), attempt: Int(sqlite3_column_int64(row, 2)),
                      due: Date(timeIntervalSince1970: TimeInterval(sqlite3_column_int64(row, 3))))
        }.first
    }

    func applyBodyRetry(_ retry: BodyRetry, page: ConversationPage?, space: MessageSyncSpace, now: Date = Date()) throws -> Bool {
        var changed = false
        try transaction {
            let key: [Parameter] = [.text(space.ownerId), .integer(retry.sequence), .text(retry.id)]
            guard try inventory().contains(where: { $0.ownerId == space.ownerId && $0.conversationId == space.conversationId && $0.membershipId == space.membershipId }),
                  let previous = try query("SELECT raw FROM messages WHERE owner = ? AND sequence = ? AND id = ?", key, { blob($0, 0) }).first,
                  let attempt = try query("SELECT attempt FROM body_retries WHERE owner = ? AND sequence = ? AND id = ?", key, { Int(sqlite3_column_int64($0, 0)) }).first,
                  attempt == retry.attempt else { return }
            let stored = try decoder.decode(ConversationMessage.self, from: previous)
            if let page, page.conversationId == space.conversationId,
               let index = page.messages.firstIndex(where: { $0.id == retry.id && $0.sequence == retry.sequence && $0.status == stored.status }),
               !page.messages[index].bodyRetryable,
               case .object(let returned) = try decoder.decode(JSONValue.self, from: page.rawMessages[index]),
               case .object(var current) = try decoder.decode(JSONValue.self, from: previous) {
                let resolved = page.messages[index]
                current["body"] = returned["body"]
                current["retryable"] = returned["retryable"]
                let metadata = try encoder.encode(JSONValue.object(current))
                let raw = try mergingBody(from: page.rawMessages[index], into: metadata)
                try store(owner: space.ownerId, message: resolved, raw: raw, replaceConfirmed: true)
                changed = true
            } else {
                let attempt = min(retry.attempt + 1, 8)
                let due = Int(now.timeIntervalSince1970.rounded(.up)) + (1 << attempt)
                try statement("UPDATE body_retries SET attempt = ?, due = ? WHERE owner = ? AND sequence = ? AND id = ?",
                              [.integer(attempt), .integer(due)] + key)
            }
        }
        return changed
    }

    func fill(_ gap: MessageSyncGap, page: ConversationPage, owner: String, membership: String?, after: Int? = nil) throws {
        try transaction {
            let current = try inventory().first { $0.ownerId == owner }
            guard current?.conversationId == page.conversationId, current?.membershipId == membership,
                  after != nil || !page.hasMore || page.nextBeforeSequence < gap.beforeSequence else { return }
            let lower = after ?? (page.hasMore ? max(gap.afterSequence + 1, page.nextBeforeSequence) - 1 : gap.afterSequence)
            guard after == nil || !page.hasMore || page.nextAfterSequence > lower else { throw InstantClientError.invalidResponse }
            let upper = after != nil && page.hasMore ? min(gap.beforeSequence - 1, page.nextAfterSequence) + 1 : gap.beforeSequence
            guard lower >= gap.afterSequence, upper - 1 > lower,
                  after == nil || !page.hasMore || page.messages.last?.sequence == page.nextAfterSequence else {
                throw InstantClientError.invalidResponse
            }
            let existing = try query("SELECT 1 FROM gaps WHERE owner = ? AND lower = ? AND upper = ?",
                                     [.text(owner), .integer(gap.afterSequence), .integer(gap.beforeSequence)]) { _ in true }
            guard !existing.isEmpty else { return }
            try statement("UPDATE spaces SET covered_from = ? WHERE owner = ? AND covered_from = ?",
                          [.integer(lower + 1), .text(owner), .integer(upper)])
            for (message, raw) in zip(page.messages, page.rawMessages) where message.sequence > lower && message.sequence < upper {
                try store(owner: owner, message: message, raw: try keepingCachedBody(message, raw: raw, owner: owner), replaceConfirmed: false)
            }
            try statement("DELETE FROM messages WHERE owner = ? AND confirmed = 0 AND sequence >= ? AND sequence < ?",
                          [.text(owner), .integer(lower + 1), .integer(upper)])
            try statement("DELETE FROM gaps WHERE owner = ? AND lower = ? AND upper = ?",
                          [.text(owner), .integer(gap.afterSequence), .integer(gap.beforeSequence)])
            try merge(.init(afterSequence: gap.afterSequence, beforeSequence: lower + 1), owner: owner)
            try merge(.init(afterSequence: upper - 1, beforeSequence: gap.beforeSequence), owner: owner)
        }
    }

    func imported(owner: String, conversation: String) throws -> Bool {
        try query("SELECT 1 FROM migrated WHERE owner = ? AND conversation = ?", [.text(owner), .text(conversation)]) { _ in true }.first == true
    }

    func updateAuthors(_ page: MainChatAuthorsPage, owner: String, membership: String?) throws -> Bool {
        guard let conversation = page.conversationId, try inventory().contains(where: {
            $0.ownerId == owner && $0.conversationId == conversation && $0.membershipId == membership
        }) else { return false }
        var changed = false
        try transaction {
            for entry in page.messages {
                let key: [Parameter] = [.text(owner), .integer(entry.sequence), .text(entry.id)]
                guard let raw = try query("SELECT raw FROM messages WHERE owner = ? AND sequence = ? AND id = ?", key, { blob($0, 0) }).first,
                      case .object(var fields) = try decoder.decode(JSONValue.self, from: raw),
                      try decoder.decode(ConversationMessage.self, from: raw).author != entry.author else { continue }
                fields["author"] = try decoder.decode(JSONValue.self, from: encoder.encode(entry.author))
                try statement("UPDATE messages SET raw = ? WHERE owner = ? AND sequence = ? AND id = ?",
                              [.blob(try encoder.encode(JSONValue.object(fields)))] + key)
                changed = true
            }
        }
        return changed
    }

    func revoke(owner: String) throws {
        try transaction {
            try queueSpacePurge(scopeOwner: owner)
            try statement("DELETE FROM spaces WHERE owner = ?", [.text(owner)])
            try statement("DELETE FROM migrated WHERE owner = ?", [.text(owner)])
            try statement("DELETE FROM drive_pages WHERE owner = ?", [.text(owner)])
        }
    }

    func keptDrivePage(owner: String, list: String) throws -> Data? {
        try query("SELECT raw FROM drive_pages WHERE owner = ? AND list = ?", [.text(owner), .text(list)]) { blob($0, 0) }.first
    }

    func keptDriveItem(owner: String, id: String) throws -> DriveItem? {
        try keptDriveItem(owner: owner, field: "$.id", value: id)
    }

    func keptDriveUpload(owner: String, fileID: String) throws -> DriveItem? {
        try keptDriveItem(owner: owner, field: "$.fileId", value: fileID)
    }

    private func keptDriveItem(owner: String, field: String, value: String) throws -> DriveItem? {
        let rows = try query("""
            SELECT item.value FROM drive_pages AS page
            JOIN json_each(CAST(page.raw AS TEXT), '$.items') AS item
            WHERE page.owner = ? AND json_extract(item.value, ?) = ?
            ORDER BY json_extract(item.value, '$.updatedAt') DESC LIMIT 1
            """, [.text(owner), .text(field), .text(value)]) { string($0, 0) }
        guard let raw = rows.first ?? nil else { return nil }
        return try decoder.decode(DriveItem.self, from: Data(raw.utf8))
    }

    func keepDrivePage(owner: String, list: String, raw: Data) throws {
        try statement("INSERT OR REPLACE INTO drive_pages (owner, list, raw) VALUES (?, ?, ?)", [.text(owner), .text(list), .blob(raw)])
    }

    func importHistory(owner: String, conversation: String, rows: [(ConversationMessage, Data)], gap: MessageSyncGap?, complete: Bool) throws {
        try transaction {
            guard try !imported(owner: owner, conversation: conversation) else { return }
            let current = try self.conversation(owner: owner)
            guard current == nil || current == conversation else { return }
            try statement("INSERT OR IGNORE INTO spaces (owner, conversation) VALUES (?, ?)", [.text(owner), .text(conversation)])
            let covered = try query("SELECT covered_from FROM spaces WHERE owner = ? AND covered_from IS NOT NULL", [.text(owner)]) {
                Int(sqlite3_column_int64($0, 0))
            }.first
            for (message, raw) in rows where covered.map({ message.sequence < $0 }) ?? true {
                try store(owner: owner, message: message, raw: raw, replaceConfirmed: false, confirmed: false)
            }
            if let gap, covered == nil { try merge(gap, owner: owner) }
            if complete { try statement("INSERT OR REPLACE INTO migrated (owner, conversation) VALUES (?, ?)", [.text(owner), .text(conversation)]) }
        }
    }

    func preview<T>(owner: String, project: (ConversationMessage) -> T?) throws -> T? {
        var before = Int.max
        while true {
            let rows = try query("SELECT raw FROM messages WHERE owner = ? AND sequence < ? ORDER BY sequence DESC LIMIT 12",
                                 [.text(owner), .integer(before)]) { row in
                try decoder.decode(ConversationMessage.self, from: blob(row, 0))
            }
            for row in rows { if let value = project(row) { return value } }
            guard rows.count == 12, let last = rows.last else { return nil }
            before = last.sequence
        }
    }

    private func store(owner: String, message: ConversationMessage, raw: Data, replaceConfirmed: Bool, confirmed: Bool = true) throws {
        let saved = try query("""
            INSERT INTO messages (owner, sequence, id, raw, confirmed)
            SELECT ?, ?, ?, ?, ? WHERE NOT EXISTS (SELECT 1 FROM tombstones WHERE owner = ? AND sequence = ? AND id = ?)
            ON CONFLICT(owner, sequence) DO UPDATE SET id = excluded.id, raw = excluded.raw, confirmed = excluded.confirmed
            WHERE ? OR messages.confirmed = 0
            RETURNING id
            """, [.text(owner), .integer(message.sequence), .text(message.id), .blob(raw), .integer(confirmed ? 1 : 0),
                  .text(owner), .integer(message.sequence), .text(message.id), .integer(replaceConfirmed ? 1 : 0)]) { _ in true }
        guard !saved.isEmpty else { return }
        let key: [Parameter] = [.text(owner), .integer(message.sequence)]
        if message.bodyRetryable {
            try statement("""
                INSERT INTO body_retries (owner, sequence, id, attempt, due) VALUES (?, ?, ?, 0, 0)
                ON CONFLICT(owner, sequence) DO UPDATE SET id = excluded.id, attempt = 0, due = 0 WHERE id <> excluded.id
                """, key + [.text(message.id)])
        } else {
            try statement("DELETE FROM body_retries WHERE owner = ? AND sequence = ?", key)
        }
    }

    private func merge(_ gap: MessageSyncGap, owner: String) throws {
        guard gap.afterSequence >= 0, gap.beforeSequence - gap.afterSequence > 1 else { return }
        let bounds: [Parameter] = [.text(owner), .integer(gap.beforeSequence), .integer(gap.afterSequence)]
        let intersections = try query("SELECT lower, upper FROM gaps WHERE owner = ? AND lower < ? AND upper > ?", bounds, readGap)
        let lower = min(gap.afterSequence, intersections.map(\.afterSequence).min() ?? gap.afterSequence)
        let upper = max(gap.beforeSequence, intersections.map(\.beforeSequence).max() ?? gap.beforeSequence)
        try statement("DELETE FROM gaps WHERE owner = ? AND lower < ? AND upper > ?", bounds)
        try statement("INSERT OR REPLACE INTO gaps (owner, lower, upper) VALUES (?, ?, ?)", [.text(owner), .integer(lower), .integer(upper)])
    }

    private func readGap(_ row: OpaquePointer) -> MessageSyncGap {
        .init(afterSequence: Int(sqlite3_column_int64(row, 0)), beforeSequence: Int(sqlite3_column_int64(row, 1)))
    }

    private func string(_ row: OpaquePointer, _ column: Int32) -> String? {
        sqlite3_column_text(row, column).map { String(cString: $0) }
    }

    private func blob(_ row: OpaquePointer, _ column: Int32) -> Data {
        guard let bytes = sqlite3_column_blob(row, column) else { return Data() }
        return Data(bytes: bytes, count: Int(sqlite3_column_bytes(row, column)))
    }

    private func execute(_ sql: String) throws {
        let status = sqlite3_exec(db, sql, nil, nil, nil)
        if status != SQLITE_OK { throw StorageError(status: status) }
    }

    private func transaction(_ body: () throws -> Void) throws {
        try execute("BEGIN IMMEDIATE")
        do {
            try body()
            try execute("COMMIT")
        } catch {
            try? execute("ROLLBACK")
            throw error
        }
    }

    private func statement(_ sql: String, _ parameters: [Parameter]) throws {
        _ = try query(sql, parameters) { _ in () }
    }

    private func query<T>(_ sql: String, _ parameters: [Parameter] = [], _ read: (OpaquePointer) throws -> T) throws -> [T] {
        var prepared: OpaquePointer?
        let status = sqlite3_prepare_v2(db, sql, -1, &prepared, nil)
        guard status == SQLITE_OK, let prepared else { throw StorageError(status: status) }
        defer { sqlite3_finalize(prepared) }
        let copy = unsafeBitCast(-1, to: sqlite3_destructor_type.self)
        for (index, value) in parameters.enumerated() {
            let key = Int32(index + 1)
            let bound: Int32
            switch value {
            case .integer(let integer): bound = sqlite3_bind_int64(prepared, key, Int64(integer))
            case .text(let text): bound = sqlite3_bind_text(prepared, key, text, -1, copy)
            case .blob(let data): bound = data.withUnsafeBytes { sqlite3_bind_blob(prepared, key, $0.baseAddress, Int32($0.count), copy) }
            case .null: bound = sqlite3_bind_null(prepared, key)
            }
            if bound != SQLITE_OK { throw StorageError(status: bound) }
        }
        var result: [T] = []
        while true {
            switch sqlite3_step(prepared) {
            case SQLITE_ROW: result.append(try read(prepared))
            case SQLITE_DONE: return result
            case let failure: throw StorageError(status: failure)
            }
        }
    }
}
