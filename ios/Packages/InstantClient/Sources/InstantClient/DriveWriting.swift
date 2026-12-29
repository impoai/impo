import CryptoKit
import Foundation

/// The text of one file that a person wrote on this device and that the server has not answered yet
/// (contracts/group-drive.md, Writing together: What the client does). It is a value with no I/O: the app keeps one
/// per file on the device, sends what `request` names and reports the answer with `answer`.
///
/// One save is in flight per file. A text finished meanwhile waits, and then names the first save's version and
/// the hash of the text that save sent, so the server combines it from the right text.
public struct DriveWriting: Codable, Equatable, Sendable, Identifiable {
    /// A version and the hash of the text an edit started from.
    public struct Base: Codable, Equatable, Sendable {
        public let versionId: String
        public let sha256: String

        public init(versionId: String, sha256: String) {
            self.versionId = versionId; self.sha256 = sha256
        }
    }

    /// One save handed to the network. It keeps its id and text until the server answers.
    public struct Save: Codable, Equatable, Sendable {
        public let id: String
        public let text: String
        /// The person chose "Use my text": the text goes on top of the current version with no combining.
        public var replace: Bool
    }

    /// A version this device saw saved, with its whole text.
    public struct Saved: Codable, Equatable, Sendable {
        public let versionId: String
        public let number: Int
        public let sha256: String
        public let text: String
    }

    /// Why the server refused the save. The text stays on the device.
    public enum Refusal: Codable, Equatable, Sendable {
        /// 409 `drive_version_conflict`: it could not be combined. "Use my text" is offered.
        case conflict
        /// Any other refusal, with the server's words when it gave any.
        case rejected(String?)
    }

    /// What the last answer did, to tell the person.
    public enum Notice: Codable, Equatable, Sendable {
        /// The save was combined onto this version; both variants were kept in this many places.
        case combined(onto: String, keptBoth: Int)
        /// The file was no longer in Files; the text is now a new document.
        case savedAsNew
    }

    /// What to send now.
    public enum Request: Equatable, Sendable {
        case create(itemId: String, name: String, parentId: String?, text: String)
        case save(itemId: String, id: String, base: Base, text: String)
        /// Read the file's current version, then put the text on top of it.
        case replace(itemId: String, id: String, text: String)
    }

    /// The server's answer to a request.
    public enum Answer: Equatable, Sendable {
        /// The version that now holds the save, and the combined text when the server combined it.
        case saved(DriveVersion, text: String?)
        case conflict
        /// 404: the file, or the folder of a new document, is no longer in Files.
        case gone
        case rejected(String?)
        /// No answer: offline, a timeout or a server error. The same request goes again later.
        case unanswered
    }

    /// What a failed request means for the save. A refusal the server will repeat keeps the text and stops; anything
    /// that may pass later (offline, a timeout, a server error, a sign-in that must be renewed) leaves the save as it is.
    public static func answer(to error: any Error) -> Answer {
        let status: Int, code: String, message: String?, retryable: Bool
        if let api = error as? InstantAPIError {
            status = api.statusCode; code = api.code; message = api.message.isEmpty ? nil : api.message; retryable = api.retryable
        } else if let client = error as? InstantClientError, case .unexpectedHTTPStatus(let answered) = client {
            status = answered; code = ""; message = nil; retryable = false
        } else {
            return .unanswered
        }
        if status == 409 && code == "drive_version_conflict" { return .conflict }
        if status == 404 { return .gone }
        if retryable || !(400..<500).contains(status) || [401, 408, 425, 429].contains(status) { return .unanswered }
        return .rejected(message)
    }

    /// 1 MiB of UTF-8, the server's text limit (a placeholder in the contract).
    public static let maximumTextBytes = 1024 * 1024

    public var itemId: String
    public var name: String
    public var parentId: String?
    /// Where the next save starts from; nil while the document does not exist on the server.
    public var base: Base?
    /// The text in an open editor, kept at every change.
    public var draft: String?
    /// A finished text that waits for the save in flight.
    public var waiting: String?
    public var sending: Save?
    public var refusal: Refusal?
    public var notice: Notice?
    /// The newest version this device saw saved. Its text is shown until the file is read again.
    public var saved: Saved?

    public var id: String { itemId }

    public init(itemId: String, name: String, parentId: String?, base: Base?) {
        self.itemId = itemId; self.name = name; self.parentId = parentId; self.base = base
    }

    /// SHA-256 of the UTF-8 bytes, lower-case hex: how the server names a text.
    public static func hash(_ text: String) -> String {
        SHA256.hash(data: Data(text.utf8)).map { String(format: "%02x", $0) }.joined()
    }

    /// The server takes this text: not empty, no NUL, within the limit.
    public static func accepts(_ text: String) -> Bool {
        !text.isEmpty && text.utf8.count <= maximumTextBytes && !text.unicodeScalars.contains { $0.value == 0 }
    }

    /// A finished text the server does not hold yet, newest first. An open editor's text is `draft`.
    public var unsaved: String? { waiting ?? sending?.text }

    /// Something of the person's exists only on this device.
    public var hasUnsaved: Bool { draft != nil || unsaved != nil }

    /// The document does not exist on the server yet.
    public var isNew: Bool { base == nil }

    /// Nothing is left to keep.
    public var isEmpty: Bool { !hasUnsaved && notice == nil && saved == nil }

    /// The text to show for the file when the reader holds version `number`: the person's own text first, then
    /// the answered version's text until the reader holds a newer version.
    public func text(shown number: Int?) -> String? {
        unsaved ?? answered(shown: number)?.text
    }

    /// The editor's text changed. `shown` is the version whose text the reader holds; it is the base only when
    /// nothing is unsaved and `text(shown:)` is nil, so the editor started from that version's own text.
    public mutating func keep(draft text: String, shown: DriveVersion?) {
        if !hasUnsaved {
            if let saved = answered(shown: shown?.number) {
                base = Base(versionId: saved.versionId, sha256: saved.sha256)
            } else if let shown {
                base = Base(versionId: shown.id, sha256: shown.sha256)
                saved = nil
            }
        }
        draft = text
    }

    private func answered(shown number: Int?) -> Saved? {
        saved.flatMap { saved in number.map { $0 <= saved.number } ?? true ? saved : nil }
    }

    /// Done in the editor. A text equal to what is already saved or on its way starts no save.
    public mutating func finish(_ text: String, id: String) {
        draft = nil
        if let latest = unsaved {
            guard text != latest || refusal != nil else { return }
        } else if let base {
            guard Self.hash(text) != base.sha256 else { return }
        } else if text.isEmpty {
            return
        }
        notice = nil
        if sending == nil || refusal != nil {
            sending = Save(id: id, text: text, replace: false)
            waiting = nil
            refusal = nil
        } else {
            waiting = text
        }
    }

    /// What to send now; nil with nothing to send or after a refusal.
    public var request: Request? {
        guard let sending, refusal == nil else { return nil }
        guard let base else { return .create(itemId: itemId, name: name, parentId: parentId, text: sending.text) }
        return sending.replace ? .replace(itemId: itemId, id: sending.id, text: sending.text)
            : .save(itemId: itemId, id: sending.id, base: base, text: sending.text)
    }

    /// The server answered the save in flight. `newId` gives a fresh lower-case UUID.
    public mutating func answer(_ answer: Answer, newId: () -> String) {
        guard let sent = sending, refusal == nil else { return }
        switch answer {
        case .saved(let version, let text):
            sending = nil
            saved = Saved(versionId: version.id, number: version.number, sha256: version.sha256, text: text ?? sent.text)
            if let merged = version.merged, let onto = version.baseVersionId {
                notice = .combined(onto: onto, keptBoth: merged.keptBoth)
            }
            if let next = waiting {
                base = Base(versionId: version.id, sha256: Self.hash(sent.text))
                waiting = nil
                sending = Save(id: newId(), text: next, replace: false)
            } else if draft != nil {
                base = Base(versionId: version.id, sha256: Self.hash(sent.text))
            } else {
                base = Base(versionId: version.id, sha256: version.sha256)
            }
        case .conflict:
            refuse(.conflict, newId: newId)
        case .rejected(let message):
            refuse(.rejected(message), newId: newId)
        case .gone:
            if base != nil {
                itemId = newId()
                base = nil
                saved = nil
                sending = Save(id: newId(), text: waiting ?? sent.text, replace: false)
                waiting = nil
                notice = .savedAsNew
            } else if parentId != nil {
                parentId = nil
            } else {
                refuse(.rejected(nil), newId: newId)
            }
        case .unanswered:
            break
        }
    }

    /// "Use my text" after a conflict: the same text goes on top of the current version.
    public mutating func useMyText() {
        guard refusal == .conflict, sending != nil, base != nil else { return }
        sending?.replace = true
        refusal = nil
    }

    /// The person asked to send a refused text again as it is.
    public mutating func retry(id: String) {
        guard refusal != nil, let refused = sending else { return }
        sending = Save(id: id, text: refused.text, replace: false)
        refusal = nil
    }

    /// The editor closed without Done: its text is given up. A finished text stays, also a refused one.
    public mutating func closeEditor() {
        draft = nil
        if unsaved == nil, let saved { base = Base(versionId: saved.versionId, sha256: saved.sha256) }
    }

    /// The person gave up what is only on this device: the editor's text, a refused text, and a document that the
    /// server does not have yet. A save on its way to an existing file is not taken back.
    public mutating func discard() {
        if refusal != nil || isNew {
            sending = nil
            waiting = nil
            refusal = nil
            if isNew { notice = nil }
        }
        closeEditor()
    }

    /// The person saw the file after its save: nothing is left to tell.
    public mutating func acknowledge() {
        guard !hasUnsaved else { return }
        notice = nil
        saved = nil
    }

    private mutating func refuse(_ reason: Refusal, newId: () -> String) {
        if let next = waiting {
            sending = Save(id: newId(), text: next, replace: false)
            waiting = nil
        } else {
            sending?.replace = false
        }
        refusal = reason
    }
}
