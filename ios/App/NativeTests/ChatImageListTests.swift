import XCTest
import InstantClient
@testable import Instant

@MainActor final class ChatImageListTests: XCTestCase {
    private let ana = MessageAuthor(name: "Ana", isSelf: false, kind: "member", userId: "user-ana")
    private let me = MessageAuthor(name: "Lee", isSelf: true, kind: "member", userId: "user-lee")

    private func image(_ id: String) -> DeliveredFile {
        DeliveredFile(fileId: id, name: id + ".jpg", mediaType: "image/jpeg", sizeBytes: 1)
    }

    private func message(_ id: String, _ sequence: Int?, role: String = "user", author: MessageAuthor? = nil, files: [String] = []) -> ChatMessage {
        ChatMessage(id: id, role: role, text: "", files: files.map(image), sequence: sequence, author: author)
    }

    private func ids(_ items: [ChatImageItem]) -> [String] {
        items.map { item in
            switch item {
            case .image(let image): image.file.fileId
            case .earlier: "earlier"
            case .gap(let before, _): "gap<\(before)"
            }
        }
    }

    func testImagesFollowSequenceOrderAcrossMembersAndTheAgent() {
        var withText = message("text", 4, author: ana)
        withText.text = "Look"
        var report = message("ana", 5, author: ana, files: ["ana-1", "ana-2"])
        report.files.append(DeliveredFile(fileId: "ana-pdf", name: "plan.pdf", mediaType: "application/pdf", sizeBytes: 1))
        let messages = [
            message("agent", 3, role: "assistant", files: ["drawn"]),
            report,
            withText,
            message("mine", 7, author: me, files: ["mine"]),
            message("sending", nil, files: ["sending"]),
            message("older", 1, author: ana, files: ["older"])
        ]
        let items = ChatImageList.items(messages, gaps: [], hasOlder: false)
        XCTAssertEqual(ids(items), ["older", "drawn", "ana-1", "ana-2", "mine", "sending"])
        XCTAssertEqual(items.compactMap(\.image?.sender), [.member("Ana"), .agent, .member("Ana"), .member("Ana"), .me, .me])
        XCTAssertEqual(items.compactMap(\.image?.messageID), ["older", "agent", "ana", "ana", "mine", "sending"])
        XCTAssertEqual(Set(items.map(\.id)).count, items.count)
    }

    func testUnloadedHistoryGetsPagesWhereItsImagesWouldBe() {
        let messages = [message("a", 2, files: ["a"]), message("b", 10, files: ["b"]), message("c", 20)]
        XCTAssertEqual(ids(ChatImageList.items(messages, gaps: [], hasOlder: false)), ["a", "b"])
        XCTAssertEqual(ids(ChatImageList.items(messages, gaps: [], hasOlder: true)), ["earlier", "a", "b"])
        XCTAssertEqual(ids(ChatImageList.items(messages, gaps: [.init(afterSequence: 3, beforeSequence: 9)], hasOlder: false)),
                       ["a", "gap<9", "b"])
        XCTAssertEqual(ids(ChatImageList.items(messages, gaps: [.init(afterSequence: 11, beforeSequence: 19)], hasOlder: false)),
                       ["a", "b", "gap<19"])
        XCTAssertEqual(ids(ChatImageList.items(messages, gaps: [.init(afterSequence: 0, beforeSequence: 2)], hasOlder: false)),
                       ["earlier", "a", "b"])
        XCTAssertEqual(ChatImageList.items([message("text", 4)], gaps: [], hasOlder: true), [])
    }

    func testLoadedHistoryExtendsTheListAndContinuesFromTheReadersImage() {
        let newest = message("b", 10, files: ["b"])
        let before = ChatImageList.items([newest], gaps: [], hasOlder: true)
        let origin = before[1].id
        let loaded = ChatImageList.items([message("a", 4, files: ["a"]), newest], gaps: [], hasOlder: true)
        XCTAssertEqual(ids(loaded), ["earlier", "a", "b"])
        XCTAssertEqual(ChatImageList.continuation(page: "chat.images.earlier", origin: origin, previous: before, next: loaded), loaded[1].id)
        let quiet = ChatImageList.items([message("text", 5), newest], gaps: [], hasOlder: true)
        XCTAssertEqual(ChatImageList.continuation(page: "chat.images.earlier", origin: origin, previous: before, next: quiet), "chat.images.earlier")
        let start = ChatImageList.items([message("text", 5), newest], gaps: [], hasOlder: false)
        XCTAssertEqual(ChatImageList.continuation(page: "chat.images.earlier", origin: origin, previous: before, next: start), origin)
        let older = message("a", 2, files: ["a"])
        let gap = ChatImageList.items([older, newest], gaps: [.init(afterSequence: 3, beforeSequence: 9)], hasOlder: false)
        let filled = ChatImageList.items([older, message("c", 7, files: ["c"]), newest],
                                         gaps: [.init(afterSequence: 3, beforeSequence: 6)], hasOlder: false)
        XCTAssertEqual(ids(filled), ["a", "gap<6", "c", "b"])
        XCTAssertEqual(gap[1].id, filled[1].id)
        XCTAssertEqual(ChatImageList.continuation(page: gap[1].id, origin: gap[2].id, previous: gap, next: filled), filled[2].id)
        XCTAssertEqual(ChatImageList.continuation(page: gap[1].id, origin: gap[0].id, previous: gap, next: filled), filled[1].id)
        XCTAssertNil(ChatImageList.continuation(page: gap[0].id, origin: gap[2].id, previous: gap, next: filled))
    }

    func testDeletedMessagesLoseTheirImagesAndTheReaderMovesToTheNearestImage() {
        let messages = [message("a", 1, files: ["a"]), message("b", 2, author: ana, files: ["b1", "b2"]), message("c", 3, files: ["c"])]
        let before = ChatImageList.items(messages, gaps: [], hasOlder: false)
        let after = ChatImageList.items(messages, gaps: [], hasOlder: false, deleted: ["b"])
        XCTAssertEqual(ids(after), ["a", "c"])
        XCTAssertEqual(ChatImageList.nearest(to: before[1].id, in: before, kept: after), after[1].id)
        let onlyOlder = ChatImageList.items(messages, gaps: [], hasOlder: false, deleted: ["b", "c"])
        XCTAssertEqual(ChatImageList.nearest(to: before[3].id, in: before, kept: onlyOlder), onlyOlder[0].id)
        XCTAssertEqual(ChatImageList.items(messages, gaps: [], hasOlder: true, deleted: ["a", "b", "c"]), [])
        XCTAssertNil(ChatImageList.nearest(to: before[0].id, in: before, kept: []))
    }

    func testHeaderTimeMatchesTheChatLabel() throws {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = try XCTUnwrap(TimeZone(identifier: "Asia/Shanghai"))
        let now = try XCTUnwrap(calendar.date(from: DateComponents(year: 2026, month: 12, day: 7, hour: 18)))
        let context = ChatDayContext(now: now, timeZone: calendar.timeZone, hourCycle: .h23)
        let sent = try XCTUnwrap(calendar.date(from: DateComponents(year: 2026, month: 12, day: 7, hour: 9, minute: 5)))
        XCTAssertEqual(context.timeLabel(for: sent), "09:05")
        let chat = ChatMessage(id: "m", role: "user", text: "hi", createdAt: sent)
        XCTAssertEqual(context.timeLabels(for: [chat])["m"], context.timeLabel(for: sent))
    }
}
