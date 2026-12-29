import Foundation
import InstantClient
import UIKit
import XCTest
@testable import Instant

final class DriveTests: XCTestCase {
    private var root: URL!

    @MainActor func testChatFileSizeUsesDecimalThresholdsAndLocalizedPrecision() throws {
        struct Fixtures: Decodable {
            struct ChatSizeCase: Decodable {
                let bytes: Int
                let english: String

                enum CodingKeys: String, CodingKey { case bytes, english = "en-US" }
            }

            let chatSizeCases: [ChatSizeCase]
        }

        let path = URL(fileURLWithPath: #filePath).deletingLastPathComponent()
            .appendingPathComponent("../../../contracts/fixtures/file-types.json").standardizedFileURL
        let fixtures = try JSONDecoder().decode(Fixtures.self, from: Data(contentsOf: path))
        let english = Locale(identifier: "en-US")
        let french = Locale(identifier: "fr-FR")
        for fixture in fixtures.chatSizeCases {
            let label = DeliveredFilesView.size(fixture.bytes, locale: english)
            XCTAssertEqual(label.split(whereSeparator: \.isWhitespace).joined(separator: " "), fixture.english, "\(fixture.bytes) bytes")
        }
        XCTAssertTrue(DeliveredFilesView.size(1_024, locale: french).hasPrefix("1,0"))
    }

    func testSkillCommandsCompleteAndRouteAGroupMessage() throws {
        let listing = try JSONDecoder().decode(DriveSkillListing.self, from: Data("""
            {
              "folder": {"id":"skills","parentId":"docs","kind":"folder","name":"skills","source":"impo","createdAt":"","updatedAt":"","canHide":false},
              "skills": [
                {
                  "item":{"id":"notes","parentId":"skills","kind":"file","name":"Meeting notes.md","source":"impo","createdAt":"","updatedAt":"","canHide":true},
                  "command":"/meeting-notes","description":"Summarize the discussion."
                },
                {
                  "item":{"id":"script","parentId":"skills","kind":"file","name":"\u{4E00}\u{8D77}\u{5BEB}\u{5267}\u{672C}.md","source":"impo","createdAt":"","updatedAt":"","canHide":true},
                  "command":"/\u{4E00}\u{8D77}\u{5BEB}\u{5267}\u{672C}","description":""
                }
              ]
            }
            """.utf8))
        XCTAssertEqual(listing.folder.parentId, "docs")

        let input = "/ME"
        XCTAssertEqual(SkillCommands.query(in: input, caret: NSRange(location: 2, length: 0)), input)
        XCTAssertNil(SkillCommands.query(in: input, caret: NSRange(location: 0, length: 0)))
        XCTAssertNil(SkillCommands.query(in: input, caret: NSRange(location: 1, length: 2)))
        XCTAssertNil(SkillCommands.query(in: "/ME ", caret: NSRange(location: 3, length: 0)))
        let skill = try XCTUnwrap(SkillCommands.choices(for: input, in: listing.skills).first)
        XCTAssertEqual(skill.description, "Summarize the discussion.")
        let draft = SkillCommands.completing(input, with: skill.command)
        XCTAssertEqual(draft, "/meeting-notes ")
        XCTAssertTrue(SkillCommands.matches(skill.command, in: listing.skills))
        XCTAssertTrue(SkillCommands.matches("/MEETING-NOTES Last Friday", in: listing.skills))
        XCTAssertTrue(SkillCommands.matches(listing.skills[1].command + "\tNext scene", in: listing.skills))
        XCTAssertFalse(SkillCommands.matches(skill.command + "-extra", in: listing.skills))
        XCTAssertFalse(SkillCommands.matches("Please use " + skill.command, in: listing.skills))

        func route(_ message: String) -> MainChatRoute {
            GroupAskAgentState.route(family: true, explicit: false, text: message, hasGadget: false,
                                     matchesSkill: SkillCommands.matches(message, in: listing.skills))
        }
        XCTAssertEqual(route(draft + "Last Friday"), route("@Impo Take notes"))
        XCTAssertEqual(route(draft), .familyAgent)
        XCTAssertEqual(route("/unknown"), .members)
    }

    override func setUpWithError() throws {
        root = FileManager.default.temporaryDirectory.appendingPathComponent("drive-" + UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
    }

    override func tearDownWithError() throws {
        try? FileManager.default.removeItem(at: root)
    }

    private func version(_ id: String, number: Int, base: String? = nil, name: String = "beach.jpg", mediaType: String = "image/jpeg",
                         fileId: String? = nil, impo: Bool = false, requestedBy: FamilyAuthor? = nil,
                         restoredFrom: String? = nil) -> DriveVersion {
        DriveVersion(id: id, number: number, baseVersionId: base, restoredFromVersionId: restoredFrom, fileId: fileId ?? "upload_" + id,
                     name: name, mediaType: mediaType, sizeBytes: 1200, sha256: String(repeating: "a", count: 64),
                     author: FamilyAuthor(userId: "u-wang", name: "Wang"), impo: impo, requestedBy: requestedBy,
                     createdAt: "2026-12-06T10:00:00.000Z")
    }

    private func file(_ id: String, version: DriveVersion, count: Int = 1, canHide: Bool = false,
                      author: FamilyAuthor? = FamilyAuthor(userId: "u-wang", name: "Wang")) -> DriveItem {
        DriveItem(id: id, kind: "file", name: version.name, source: "chat", createdBy: author, createdAt: "2026-12-06T10:00:00.000Z",
                  updatedAt: "2026-12-06T10:00:00.000Z", canHide: canHide, fileId: version.fileId, currentVersion: version,
                  versionCount: count)
    }

    private func folder(_ id: String, parentId: String? = nil, system: String? = nil, children: Int = 0, canHide: Bool = true) -> DriveItem {
        DriveItem(id: id, parentId: parentId, kind: "folder", name: system == nil ? "Trip 2027" : "Chat files", system: system, createdAt: "2026-12-05T10:00:00.000Z",
                  updatedAt: "2026-12-05T10:00:00.000Z", canHide: canHide, childCount: children)
    }

    @MainActor func testKeptPageShowsAtOnceAndTheRefreshReplacesAndKeepsIt() async {
        let drive = DriveModel()
        let kept = DriveListing(items: [folder("f1")], nextCursor: nil)
        let fresh = DriveListing(items: [folder("f1"), file("i1", version: version("v1", number: 1))], nextCursor: "c2")
        let location = DriveLocation(parentId: nil, filter: .all)
        drive.show(location, kept: kept)
        XCTAssertEqual(drive.items.map(\.id), ["f1"])
        XCTAssertFalse(drive.answered)

        var saved: [(String, DriveListing)] = []
        var asked: [DriveListQuery] = []
        await drive.refresh(fetch: { asked.append($0); return fresh }, keep: { saved.append(($0, $1)) })
        XCTAssertEqual(asked, [DriveListQuery()])
        XCTAssertEqual(drive.items.map(\.id), ["f1", "i1"])
        XCTAssertEqual(drive.nextCursor, "c2")
        XCTAssertTrue(drive.answered)
        XCTAssertEqual(saved.map(\.0), [location.key])
        XCTAssertEqual(saved.first?.1, fresh)
    }

    @MainActor func testAFailedRefreshKeepsTheKeptRows() async {
        let drive = DriveModel()
        drive.show(DriveLocation(), kept: DriveListing(items: [folder("f1")]))
        await drive.refresh(fetch: { _ in throw URLError(.notConnectedToInternet) }, keep: { _, _ in XCTFail("Nothing to keep") })
        XCTAssertEqual(drive.items.map(\.id), ["f1"])
        XCTAssertTrue(drive.failed)
        XCTAssertFalse(drive.answered)
    }

    @MainActor func testAnAnswerForAFolderLeftMeanwhileIsDropped() async {
        let drive = DriveModel()
        let other = DriveLocation(parentId: "f1", filter: .all)
        drive.show(DriveLocation(), kept: nil)
        await drive.refresh(fetch: { _ in
            drive.show(other, kept: DriveListing(items: [self.file("inside", version: self.version("v9", number: 1))]))
            return DriveListing(items: [self.folder("f1")])
        }, keep: { _, _ in XCTFail("A left folder is not kept") })
        XCTAssertEqual(drive.location, other)
        XCTAssertEqual(drive.items.map(\.id), ["inside"])
        XCTAssertFalse(drive.answered)
    }

    @MainActor func testMorePagesAppendWithoutRepeats() async {
        let drive = DriveModel()
        drive.show(DriveLocation(), kept: nil)
        await drive.refresh(fetch: { _ in DriveListing(items: [self.folder("f1")], nextCursor: "c2") }, keep: { _, _ in })
        var asked: [DriveListQuery] = []
        await drive.loadMore(fetch: { query in
            asked.append(query)
            return DriveListing(items: [self.folder("f1"), self.file("i1", version: self.version("v1", number: 1))])
        })
        XCTAssertEqual(asked.map(\.cursor), ["c2"])
        XCTAssertEqual(drive.items.map(\.id), ["f1", "i1"])
        XCTAssertNil(drive.nextCursor)
    }

    func testTheDatabaseKeepsDrivePagesPerSpaceUntilTheSpaceIsRevoked() throws {
        let database = try MainChatDatabase(scope: "account", root: root)
        let listing = DriveListing(items: [file("i1", version: version("v2", number: 2, base: "v1"), count: 2, canHide: true,
                                                author: FamilyAuthor(userId: "u-me", name: "Me", isSelf: true))],
                                   nextCursor: "c2", usage: DriveUsage(bytes: 4096))
        let raw = try JSONEncoder().encode(listing)
        try database.keepDrivePage(owner: "", list: "top|all", raw: raw)
        try database.keepDrivePage(owner: "group-1", list: "top|all", raw: raw)

        let kept = try XCTUnwrap(try database.keptDrivePage(owner: "", list: "top|all"))
        XCTAssertEqual(try JSONDecoder().decode(DriveListing.self, from: kept), listing)
        XCTAssertNil(try database.keptDrivePage(owner: "", list: "top|photo"))
        XCTAssertNil(try database.keptDrivePage(owner: "group-2", list: "top|all"))
        XCTAssertEqual(try database.keptDriveItem(owner: "group-1", id: "i1"), listing.items.first)
        XCTAssertNil(try database.keptDriveItem(owner: "group-2", id: "i1"))

        try database.revoke(owner: "group-1")
        XCTAssertNil(try database.keptDrivePage(owner: "group-1", list: "top|all"))
        XCTAssertNil(try database.keptDriveItem(owner: "group-1", id: "i1"))
        XCTAssertNotNil(try database.keptDrivePage(owner: "", list: "top|all"))
    }

    func testDriveLinkAcceptsOnlyAnItemAndAnOptionalVersion() throws {
        let itemID = "1a671a91-ada4-4ab6-8ccf-ad0c3340494f"
        let versionID = "c1da03dc-b4b1-4228-9683-25405c56550d"
        let root = DriveLink.prefix + itemID
        let plain = try XCTUnwrap(DriveLink(XCTUnwrap(URL(string: root))))
        let version = try XCTUnwrap(DriveLink(XCTUnwrap(URL(string: root.uppercased() + "?v=" + versionID.uppercased()))))
        XCTAssertEqual(plain.itemID, itemID)
        XCTAssertNil(plain.versionID)
        XCTAssertEqual(version.itemID, itemID)
        XCTAssertEqual(version.versionID, versionID)
        for address in [root + "/", root + "?v", root + "?v=bad", root + "?v=\(versionID)&v=\(versionID)",
                        root + "?owner=group", root + "#fragment", "ai.impo://files/../\(itemID)",
                        "ai.impo://other/\(itemID)", "ai.impo://owner@files/\(itemID)", "https://files/\(itemID)"] {
            XCTAssertNil(DriveLink(try XCTUnwrap(URL(string: address))), address)
        }
    }

    func testDriveLinkRoutesToCurrentVersionHistoricalVersionOrParent() throws {
        let itemID = "1a671a91-ada4-4ab6-8ccf-ad0c3340494f"
        let old = version("c1da03dc-b4b1-4228-9683-25405c56550d", number: 1)
        let current = version("04d4cdb7-94c0-4b4a-9c35-a5f689073ec2", number: 2)
        let item = file(itemID, version: current, count: 2)
        let url = DriveLink.prefix + itemID
        let latest = try XCTUnwrap(DriveLink(XCTUnwrap(URL(string: url))))
        let exact = try XCTUnwrap(DriveLink(XCTUnwrap(URL(string: url + "?v=" + old.id))))
        XCTAssertEqual(latest.destination(item: item, path: nil, showInFiles: false), .document(current.deliveredFile))
        XCTAssertNil(exact.destination(item: item, path: nil, showInFiles: false))
        XCTAssertEqual(exact.destination(item: item, path: [], versions: [current, old], showInFiles: false), .document(old.deliveredFile))
        XCTAssertEqual(exact.destination(item: item, path: [], showInFiles: true), .folder(.init(path: [], highlighted: item)))
        XCTAssertNil(latest.destination(item: file("unrelated", version: current), path: [], showInFiles: false))
    }

    func testDriveFolderLinkOpensTheFolderWithItsKeptParents() throws {
        let itemID = "1a671a91-ada4-4ab6-8ccf-ad0c3340494f"
        let link = try XCTUnwrap(DriveLink(XCTUnwrap(URL(string: DriveLink.prefix + itemID))))
        let parent = folder("parent", system: "chatFiles")
        let item = folder(itemID, parentId: parent.id)
        let step = DriveFolderStep(id: parent.id, name: parent.name, system: parent.system)
        let path = DriveRules.keptPath(to: parent.id) { $0 == parent.id ? parent : nil }
        XCTAssertEqual(path, [step])
        XCTAssertEqual(link.destination(item: item, path: path, showInFiles: false),
                       .folder(.init(path: [step, DriveFolderStep(id: item.id, name: item.name)])))
        XCTAssertEqual(link.destination(item: item, path: path, showInFiles: true), .folder(.init(path: [step], highlighted: item)))
        XCTAssertNil(link.destination(item: item, path: nil, showInFiles: false))
        XCTAssertNil(DriveRules.keptPath(to: "missing") { _ in nil })
    }

    func testUnavailableDriveLinksAreDistinctFromConnectionFailures() throws {
        let missing = try JSONDecoder().decode(InstantAPIError.self, from: Data("""
            {"statusCode":404,"code":"not_found","message":"Not found","retryable":false}
            """.utf8))
        XCTAssertTrue(DriveRules.isUnavailable(missing))
        XCTAssertTrue(DriveRules.isUnavailable(InstantClientError.unexpectedHTTPStatus(403)))
        XCTAssertFalse(DriveRules.isUnavailable(URLError(.notConnectedToInternet)))
    }

    func testFiltersAskTheContractQueries() {
        XCTAssertEqual(DriveLocation(parentId: nil, filter: .all).query.queryItems, [])
        XCTAssertEqual(DriveLocation(parentId: nil, filter: .photos).query.queryItems, [URLQueryItem(name: "kind", value: "photo")])
        XCTAssertEqual(DriveLocation(parentId: "f1", filter: .files).query.queryItems,
                       [URLQueryItem(name: "parentId", value: "f1"), URLQueryItem(name: "kind", value: "file")])
        XCTAssertEqual(DriveLocation(parentId: nil, filter: .person(id: "u-wang", name: "Wang")).query.queryItems,
                       [URLQueryItem(name: "author", value: "u-wang")])
        let keys = [DriveLocation(), DriveLocation(filter: .photos), DriveLocation(filter: .files),
                    DriveLocation(filter: .person(id: "u-wang", name: "Wang")), DriveLocation(parentId: "f1")].map(\.key)
        XCTAssertEqual(Set(keys).count, keys.count)
    }

    func testPhotosSwipeOnlyThroughListedPicturesOnce() {
        let beach = version("v1", number: 1)
        let items = [folder("f1"), file("i1", version: beach), file("i2", version: version("v2", number: 1, name: "plan.pdf", mediaType: "application/pdf")),
                     file("i3", version: version("v3", number: 1, fileId: beach.fileId)), file("i4", version: version("v4", number: 2, base: "v0", name: "dog.png", mediaType: "image/png"))]
        XCTAssertEqual(DriveRules.photos(in: items).map(\.fileId), ["upload_v1", "upload_v4"])
    }

    func testPeopleListMembersFirstThenOtherAuthorsOnce() {
        let members = [FamilyPerson(userId: "u-me", name: "Me", isSelf: true), FamilyPerson(userId: "u-wang", name: "Wang")]
        let items = [file("i1", version: version("v1", number: 1)),
                     file("i2", version: version("v2", number: 1), author: FamilyAuthor(userId: "u-li", name: "Li")),
                     file("i3", version: version("v3", number: 1), author: nil)]
        XCTAssertEqual(DriveRules.people(members: members, items: items).map(\.id), ["u-me", "u-wang", "u-li"])
    }

    func testFilesOpenByType() {
        func kind(_ name: String, _ type: String) -> DriveDocumentKind {
            DriveDocumentKind.of(DeliveredFile(fileId: "upload_1", name: name, mediaType: type, sizeBytes: 10))
        }
        XCTAssertEqual(kind("beach.jpg", "image/jpeg"), .image)
        XCTAssertEqual(kind("plan.pdf", "application/pdf"), .pdf)
        XCTAssertEqual(kind("recipe.md", "text/markdown"), .markdown)
        XCTAssertEqual(kind("notes.md", "application/octet-stream"), .markdown)
        XCTAssertEqual(kind("notes.txt", "text/plain"), .text)
        XCTAssertEqual(kind("data.json", "application/json"), .text)
        XCTAssertEqual(kind("chapter-01.html", "text/html"), .html)
        XCTAssertEqual(kind("report.docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document"), .other)
        XCTAssertEqual(kind("archive.zip", "application/zip"), .other)
    }

    func testUndoAddsTheEarlierContentOnTopOfTheCurrentVersion() {
        let first = version("v1", number: 1), second = version("v2", number: 2, base: "v1"), third = version("v3", number: 3, base: "v2")
        XCTAssertNil(DriveRules.undo(first, current: third))
        XCTAssertEqual(DriveRules.undo(third, current: third).map { [$0.baseVersionId, $0.fromVersionId] }, ["v3", "v2"])
        XCTAssertEqual(DriveRules.undo(second, current: third).map { [$0.baseVersionId, $0.fromVersionId] }, ["v3", "v1"])
        XCTAssertNil(DriveRules.undo(second, current: nil))
    }

    func testAStaleBaseVersionIsTheConflictThatRefreshes() throws {
        let conflict = try JSONDecoder().decode(InstantAPIError.self, from: Data("""
            {"statusCode":409,"code":"drive_version_conflict","message":"Changed","retryable":false}
            """.utf8))
        let other = try JSONDecoder().decode(InstantAPIError.self, from: Data("""
            {"statusCode":409,"code":"drive_invalid_move","message":"You can't move a folder into itself.","retryable":false}
            """.utf8))
        XCTAssertTrue(DriveRules.isConflict(conflict))
        XCTAssertFalse(DriveRules.isConflict(other))
        XCTAssertEqual(DriveRules.failure(other, fallback: "Fallback"), "You can't move a folder into itself.")
        XCTAssertEqual(DriveRules.failure(URLError(.timedOut), fallback: "Fallback"), "Fallback")
    }

    func testHideShowsOnlyWhereTheServerAllowsItAndNeverOnChatFiles() {
        let mine = file("i1", version: version("v1", number: 1), canHide: true)
        let theirs = file("i2", version: version("v2", number: 1), canHide: false)
        XCTAssertTrue(DriveRules.showsHide(mine))
        XCTAssertFalse(DriveRules.showsHide(theirs))
        XCTAssertFalse(DriveRules.showsHide(folder("chat", system: "chatFiles", canHide: true)))
        XCTAssertFalse(DriveRules.showsHide(folder("f1", children: 2, canHide: true)))
        XCTAssertTrue(DriveRules.showsHide(folder("f2", children: 0, canHide: true)))
        XCTAssertFalse(DriveRules.changesPlace(folder("chat", system: "chatFiles")))
        XCTAssertTrue(DriveRules.changesPlace(theirs))
    }

    @MainActor func testADraftKeptOnceIsOnTheDeviceAfterARestart() throws {
        let folder = FileManager.default.temporaryDirectory.appendingPathComponent("drive-writing-" + UUID().uuidString, isDirectory: true)
        defer { try? FileManager.default.removeItem(at: folder) }
        let space = DriveWritingStore.Space(account: "account-1", owner: "0f8fad5b-d9cb-469f-a165-70867728950e")
        let id = DriveWritingStore.newId()
        let shown = version("7c9e6679-7425-40de-944b-e07fc1f90ae7", number: 7, name: "Story.md", mediaType: "text/markdown")
        DriveWritingStore(root: folder).keep(draft: "One.\nUnfinished", for: DriveWriting(itemId: id, name: "Story.md", parentId: nil, base: nil),
                                             shown: shown, in: space)

        let restarted = DriveWritingStore(root: folder)
        restarted.restore("account-1")
        let kept = try XCTUnwrap(restarted.writing(id, in: space))
        XCTAssertEqual(kept.draft, "One.\nUnfinished")
        XCTAssertEqual(kept.base?.versionId, shown.id)
        XCTAssertEqual(DriveText.state(kept, sending: false), String(localized: "Unfinished changes"))
        XCTAssertEqual(DriveText.status(kept, sending: false) { _ in nil }?.action, .continueEditing)
    }

    @MainActor func testADraftIsWrittenAtTheFirstChangeAndAtIntervalsWhileTyping() {
        let clock = DriveDraftClock()
        let start = Date()
        XCTAssertTrue(clock.isDue(after: DriveEditorView.keepSeconds, now: start), "the first change is written at once")
        clock.at = start
        XCTAssertFalse(clock.isDue(after: DriveEditorView.keepSeconds, now: start.addingTimeInterval(DriveEditorView.keepSeconds / 2)))
        XCTAssertTrue(clock.isDue(after: DriveEditorView.keepSeconds, now: start.addingTimeInterval(DriveEditorView.keepSeconds + 0.001)))
    }

    @MainActor func testTheEditorLeavesTypedCharactersAsTheyAre() {
        let view = DriveTextEditor.textView(focuses: false)
        XCTAssertEqual(view.smartDashesType, .no, "three hyphens stay three hyphens")
        XCTAssertEqual(view.smartQuotesType, .no)
        XCTAssertEqual(view.smartInsertDeleteType, .no)
    }

    func testAMessageRefusedForItsFileGoesAgainWithoutTheFile() throws {
        let file = DriveFileReference(itemId: "0f8fad5b-d9cb-469f-a165-70867728950e", name: "Story.md")
        func entry(_ id: String, code: String) -> ChatSend {
            var delivery = OutgoingDelivery(scope: "scope", clientId: id, text: "Make it shorter.")
            delivery.phase = .failed
            delivery.failureCode = code
            delivery.retryable = code != DriveFileReference.unavailableCode
            return ChatSend(delivery: delivery, context: MessageClientContext(timeZone: "UTC", currentDate: "2026-12-09T08:00:00Z", file: file),
                            files: [], mainRoute: .familyAskAgent)
        }
        var queue = ChatSendQueue(entries: [entry("a", code: DriveFileReference.unavailableCode), entry("b", code: "unconfirmed")])
        XCTAssertFalse(queue.retry("a", scope: "scope"), "the same request would be refused again")
        XCTAssertFalse(queue.sendWithoutFile("b", scope: "scope"), "another failure keeps its file and its Retry")
        XCTAssertFalse(queue.sendWithoutFile("a", scope: "other"))
        XCTAssertTrue(queue.sendWithoutFile("a", scope: "scope"))
        XCTAssertEqual(queue.entries.map(\.id), ["b", "a"], "Send without the file moves the message to the end")
        let sent = try XCTUnwrap(queue.entries.first { $0.id == "a" })
        XCTAssertNil(sent.context.file)
        XCTAssertEqual(sent.delivery.phase, .preparing)
        XCTAssertNil(sent.delivery.failureCode)
        XCTAssertEqual(sent.delivery.text, "Make it shorter.")
        XCTAssertEqual(queue.next(scope: "scope")?.id, "a")
        XCTAssertEqual(queue.entries.first { $0.id == "b" }?.context.file, file)
    }

    func testNamesAndRowDetails() throws {
        XCTAssertEqual(DriveRules.validName("  Trip 2027  "), "Trip 2027")
        XCTAssertNil(DriveRules.validName("   "))
        XCTAssertNil(DriveRules.validName("a/b"))
        XCTAssertNil(DriveRules.validName("a\\b"))
        XCTAssertNil(DriveRules.validName(String(repeating: "x", count: 201)))
        XCTAssertEqual(DriveText.name(folder("chat", system: "chatFiles")), DriveText.chatFiles)

        let now = try XCTUnwrap(ServerDate.parse("2026-12-06T12:00:00.000Z"))
        let edited = DriveText.detail(file("i1", version: version("v2", number: 2, base: "v1"), count: 2), agent: "Impo", now: now)
        let single = DriveText.detail(file("i2", version: version("v1", number: 1)), agent: "Impo", now: now)
        XCTAssertTrue(edited.hasPrefix("Wang · "))
        XCTAssertTrue(edited.hasSuffix(String(localized: "version \(2)")))
        XCTAssertFalse(single.contains(String(localized: "version \(1)")))
        XCTAssertTrue(DriveText.detail(file("i3", version: version("v3", number: 1), author: nil), agent: "Impo", now: now).hasPrefix("Impo · "))

        let asked = version("v3", number: 3, base: "v2", impo: true, requestedBy: FamilyAuthor(userId: "u-li", name: "Li"))
        XCTAssertEqual(DriveText.author(asked, agent: "Impo"), String(localized: "\("Impo") for \("Li")"))
        XCTAssertEqual(DriveText.author(version("v4", number: 4, base: "v3", impo: true), agent: "Impo"), "Impo")
        XCTAssertEqual(DriveText.author(version("v5", number: 5, base: "v4", restoredFrom: "v2"), agent: "Impo"),
                       "Wang · " + String(localized: "Undid a change"))
    }
}
