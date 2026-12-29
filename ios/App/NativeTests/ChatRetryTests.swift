import Foundation
import InstantClient
import SwiftUI
import UIKit
import XCTest
@testable import Instant

@MainActor
final class ChatRetryTests: XCTestCase {
    private let family = "7d0c2a8e-4a51-4d0e-9a55-0d7c7f1b2a10"

    func testASentMessageKeepsOneListRowFromSendingToTheServerRow() {
        let scope = "alice|personal"
        var local = ChatMessage(id: "c1", role: "user", text: "Hi")
        local.delivery = OutgoingDelivery(scope: scope, clientId: "c1", text: "Hi")
        var copy = StoreMessage(id: "m2", role: "user", sequence: 2, text: "Hi", status: "completed", createdAt: nil)
        copy.clientMessageId = "c1"
        var store = MessageStore()
        var feed = ChatTimelineFeed()
        func drawn() -> [ChatMessage] {
            _ = feed.read(store)
            feed.send([local], store)
            let shown = feed.rows()
            return ChatTimelineRows.rows(shown.messages, slots: shown.slots)
        }
        XCTAssertEqual(ChatRowIdentity.rowIDs(drawn()), ["c1"])
        store.restored([copy, StoreMessage(id: "m3", role: "assistant", sequence: 3, text: "Sure", status: "completed", createdAt: nil)])
        let projected = drawn()
        XCTAssertEqual(projected.map(\.id), ["m2", "m3"])
        XCTAssertEqual(ChatRowIdentity.rowIDs(projected), ["c1", "m3"])
        let server = ChatMessage(copy)
        var repeated = server
        repeated.id = "m4"
        XCTAssertEqual(ChatRowIdentity.rowIDs([server, repeated]), ["c1", "m4"])
    }

    func testAGroupMessageTheServerSavedKeepsTheRowOfItsLocalCopy() {
        let scope = "alice|owner:family"
        var local = ChatMessage(id: "c1", role: "user", text: "Hi all")
        local.delivery = OutgoingDelivery(scope: scope, clientId: "c1", text: "Hi all")
        var timeline = ChatTimeline<ChatMessage>()
        func drawn() -> [ChatMessage] {
            let shown = ChatTimelineRows.shown(timeline.entries)
            return ChatTimelineRows.rows(shown.messages, slots: shown.slots)
        }
        timeline.send(TimelineSend(clientId: "c1", phase: .sending, wantsReply: false, local: local))
        XCTAssertEqual(ChatRowIdentity.rowIDs(drawn()), ["c1"])
        local.delivery?.apply(.receiptAccepted, receiptKey: "m7", serverMessageId: "m7")
        timeline.send(TimelineSend(clientId: "c1", phase: .sent, wantsReply: false, local: local, serverMessageId: "m7"))
        timeline.rows([])
        XCTAssertEqual(ChatRowIdentity.rowIDs(drawn()), ["c1"], "A page of the device record without the message does not remove the row")
        XCTAssertEqual(drawn().map(\.id), ["c1"])
        var stored = StoreMessage(id: "m7", role: "user", sequence: 7, text: "Hi all", status: "completed", createdAt: "2026-12-07T10:00:00Z")
        stored.clientMessageId = "c1"
        timeline.rows([TimelineRow(stored)])
        XCTAssertEqual(drawn().map(\.id), ["m7"], "The server copy fills the row")
        XCTAssertEqual(ChatRowIdentity.rowIDs(drawn()), ["c1"])
        XCTAssertEqual(drawn().first?.delivery?.phase, .accepted)
        timeline.delivered("c1")
        XCTAssertEqual(ChatRowIdentity.rowIDs(drawn()), ["c1"], "The row keeps its identity after the accepted copy is dropped")
        XCTAssertNil(drawn().first?.delivery)
        timeline.rows([TimelineRow(StoreMessage(id: "m7", role: "user", sequence: 7, text: "Hi all", status: "completed", createdAt: nil))])
        XCTAssertEqual(ChatRowIdentity.rowIDs(drawn()), ["c1"])
        XCTAssertEqual(timeline.entries.first?.server?.clientMessageId, "c1", "A history copy without the client id keeps it")
    }

    func testTheEndOfAReplyDoesNotMakeItsRowShorter() async throws {
        let host = try ReplyRowHost()
        defer { host.close() }
        var traced = false
        func reply(_ status: String, _ text: String = "One line of a reply.", open: Bool = false) -> ChatMessage {
            var message = ChatMessage(id: "a1", role: "assistant", text: text, status: status)
            message.replyOpen = open
            if traced { message.trace = MessageTrace(turnId: nil, submissionId: "sub_1") }
            return message
        }
        for (debug, family) in [(false, false), (false, true), (true, false), (true, true)] {
            host.model.debugMode = debug
            traced = debug
            let writing = try await host.height(reply("streaming", open: true), family: family)
            let finished = try await host.height(reply("completed"), family: family)
            let passed = try await host.height(reply("streaming"), family: family)
            let stopped = try await host.height(reply("cancelled"), family: family)
            let failed = try await host.height(reply("failed"), family: family)
            XCTAssertGreaterThan(writing, 0)
            XCTAssertEqual(finished, writing, accuracy: 0.5, "The action row takes the place of the activity line")
            XCTAssertEqual(passed, writing, accuracy: 0.5, "A reply that is no longer the newest keeps its footer")
            XCTAssertGreaterThanOrEqual(stopped, writing - 0.5, "A stopped reply is not shorter")
            XCTAssertGreaterThanOrEqual(failed, writing - 0.5, "A failed reply is not shorter")

            let waiting = try await host.height(reply("streaming", "", open: true), family: family)
            let stoppedEarly = try await host.height(reply("cancelled", ""), family: family)
            XCTAssertGreaterThan(waiting, 0)
            XCTAssertGreaterThanOrEqual(stoppedEarly, waiting - 0.5, "Thinking that ends in a stop is not shorter")
            XCTAssertGreaterThanOrEqual(writing, waiting, "The first words do not make the row shorter")
        }
        let line = try await host.height(ReplyFooterLine(footer: .activity))
        let kept = try await host.height(ReplyFooterLine(footer: .reserved))
        let ended = try await host.height(ReplyFooterLine(footer: .ended("Reply stopped")))
        XCTAssertGreaterThan(line, 0)
        XCTAssertEqual(kept, line, accuracy: 0.5, "A reply without text keeps the place of its activity line")
        XCTAssertGreaterThanOrEqual(ended, line - 0.5)
    }

    func testTheDeliveryStateDoesNotChangeTheHeightOfAnOwnMessage() async throws {
        let host = try ReplyRowHost()
        defer { host.close() }
        func own(_ phase: OutgoingDelivery.Phase?, text: String = "One line.", spoken: Bool = false, code: String? = nil) -> ChatMessage {
            var message = ChatMessage(id: "c1", role: "user", text: text)
            message.clientMessageId = "c1"
            message.spoken = spoken
            if let phase {
                var delivery = OutgoingDelivery(scope: "scope", clientId: "c1", text: text)
                delivery.phase = phase
                delivery.failureCode = code
                delivery.retryable = phase == .failed
                message.delivery = delivery
            }
            return message
        }
        for family in [false, true] {
            let sent = try await host.height(own(nil), family: family)
            XCTAssertGreaterThan(sent, 0)
            for phase in [OutgoingDelivery.Phase.preparing, .sending, .failed, .accepted] {
                let height = try await host.height(own(phase), family: family)
                XCTAssertEqual(height, sent, accuracy: 0.5, "\(phase.rawValue) has the height of the sent message")
            }
            let speaking = try await host.height(own(.sending, text: "", spoken: true), family: family)
            let silent = try await host.height(own(.failed, text: "", spoken: true, code: "empty_transcript"), family: family)
            XCTAssertGreaterThan(speaking, 0)
            XCTAssertEqual(silent, speaking, accuracy: 0.5, "A voice message that failed keeps its bubble")
            XCTAssertEqual(sent, speaking, accuracy: 0.5, "One line of transcript has the height of the bubble that waited for it")
        }
    }

    func testAFailedSendAndItsRetryKeepTheRowAndItsHeight() async throws {
        let host = try ReplyRowHost()
        defer { host.close() }
        let scope = "alice|owner:family"
        let id = UUID().uuidString
        var queue = ChatSendQueue()
        XCTAssertTrue(queue.append(ChatSend(delivery: .init(scope: scope, clientId: id, text: "Hold this"), context: .current(), files: []), scope: scope))
        var steps: [(String, OutgoingDelivery)] = [("queued", queue.entries[0].delivery)]
        queue.entries[0].delivery.apply(.attemptStarted, attempt: 1)
        steps.append(("first attempt", queue.entries[0].delivery))
        queue.entries[0].delivery.apply(.attemptFailed, attempt: 1, code: "unconfirmed", retryable: true)
        steps.append(("failed", queue.entries[0].delivery))
        XCTAssertTrue(queue.retry(id, scope: scope))
        steps.append(("retry", queue.entries[0].delivery))
        queue.entries[0].delivery.apply(.attemptStarted, attempt: 2)
        steps.append(("second attempt", queue.entries[0].delivery))
        queue.entries[0].delivery.apply(.receiptAccepted, receiptKey: "sub_1", serverMessageId: "m1")
        steps.append(("accepted", queue.entries[0].delivery))
        XCTAssertEqual(steps.map(\.1.phase), [.preparing, .sending, .failed, .preparing, .sending, .accepted])

        for family in [false, true] {
            var heights: [CGFloat] = []
            var keys: Set<String> = []
            for (_, delivery) in steps {
                var message = ChatMessage(id: id, role: "user", text: delivery.text)
                message.clientMessageId = id
                message.delivery = delivery
                keys.insert(ChatRowIdentity.preferred(message))
                heights.append(try await host.height(message, family: family))
            }
            XCTAssertEqual(keys, [id], "The row keeps one identity from the tap to the receipt")
            XCTAssertGreaterThan(heights[0], 0)
            for (index, height) in heights.enumerated() {
                XCTAssertEqual(height, heights[0], accuracy: 0.5, "\(steps[index].0) has the height the row had when it was queued")
            }
        }

        struct Replay {
            var store = MessageStore()
            var feed = ChatTimelineFeed()
            init() {
                store.restored([StoreMessage(id: "e1", role: "user", sequence: 1, text: "Earlier", status: "completed", createdAt: nil),
                                StoreMessage(id: "e2", role: "assistant", sequence: 2, text: "Earlier answer", status: "completed", createdAt: nil)])
            }
            mutating func rows(_ local: [ChatMessage]) -> [String] {
                _ = feed.read(store)
                feed.send(local, store)
                let shown = feed.rows()
                return ChatRowIdentity.rowIDs(ChatTimelineRows.rows(shown.messages, slots: shown.slots))
            }
            mutating func apply(_ delivery: OutgoingDelivery, asks: Bool) -> [String] {
                var local = ChatMessage(id: delivery.clientId, role: "user", text: delivery.text)
                local.clientMessageId = delivery.clientId
                local.startsAgentTurn = asks
                local.delivery = delivery
                if delivery.phase == .accepted, let run = delivery.receiptKey { _ = store.followed(run) }
                return rows([local])
            }
        }
        for asks in [false, true] {
            var replay = Replay()
            var drawn = ["e1", "e2"]
            for (name, delivery) in steps {
                let rows = replay.apply(delivery, asks: asks)
                XCTAssertEqual(Array(rows.prefix(drawn.count)), drawn, "\(name): a row that was drawn does not leave or move")
                XCTAssertEqual(rows.contains("reply:" + id), asks && delivery.phase == .accepted, "\(name): Thinking shows from the receipt, not before")
                drawn = rows
            }
            XCTAssertEqual(drawn, asks ? ["e1", "e2", id, "reply:" + id] : ["e1", "e2", id])

            var deleted = Replay()
            var rejected: [String] = []
            for (_, delivery) in steps.prefix(3) { rejected = deleted.apply(delivery, asks: asks) }
            XCTAssertEqual(rejected, ["e1", "e2", id], "A rejected send has its own row and nothing under it")
            XCTAssertEqual(deleted.rows([]), ["e1", "e2"], "Delete removes the failed message and nothing else")
        }
    }

    func testTheEndOfATaskReplyDoesNotMakeItsRowShorter() async throws {
        let host = try ReplyRowHost()
        defer { host.close() }
        var traced = false
        func reply(_ status: String, _ text: String = "One line of a reply.", open: Bool = false) -> ChatMessage {
            var message = ChatMessage(id: "a1", role: "assistant", text: text, status: status)
            message.replyOpen = open
            if traced { message.trace = MessageTrace(turnId: nil, submissionId: "sub_1") }
            return message
        }
        for debug in [false, true] {
            host.model.debugMode = debug
            traced = debug
            let writing = try await host.taskHeight(reply("streaming", open: true))
            let finished = try await host.taskHeight(reply("completed"))
            let passed = try await host.taskHeight(reply("streaming"))
            let stopped = try await host.taskHeight(reply("cancelled"))
            let failed = try await host.taskHeight(reply("failed"))
            XCTAssertGreaterThan(writing, 0)
            XCTAssertEqual(finished, writing, accuracy: 0.5, "The action row takes the place of the activity line")
            XCTAssertEqual(passed, writing, accuracy: 0.5, "A reply that is no longer the newest keeps its footer")
            XCTAssertGreaterThanOrEqual(stopped, writing - 0.5, "A stopped reply is not shorter")
            XCTAssertGreaterThanOrEqual(failed, writing - 0.5, "A failed reply is not shorter")

            let waiting = try await host.taskHeight(reply("streaming", "", open: true))
            let stoppedEarly = try await host.taskHeight(reply("cancelled", ""))
            XCTAssertGreaterThan(waiting, 0)
            XCTAssertGreaterThanOrEqual(stoppedEarly, waiting - 0.5, "Thinking that ends in a stop is not shorter")
            XCTAssertGreaterThanOrEqual(writing, waiting, "The first words do not make the row shorter")
        }
    }

    func testTheDeliveryStateDoesNotChangeTheHeightOfAnOwnTaskMessage() async throws {
        let host = try ReplyRowHost()
        defer { host.close() }
        var delivery = OutgoingDelivery(scope: "alice|task|task", clientId: "c1", text: "Hold this")
        var heights: [(String, CGFloat)] = []
        func measure(_ name: String) async throws {
            var message = ChatMessage(id: "c1", role: "user", text: delivery.text)
            message.clientMessageId = "c1"
            message.delivery = delivery
            heights.append((name, try await host.taskHeight(message)))
        }
        try await measure("queued")
        delivery.apply(.attemptStarted, attempt: 1)
        try await measure("sending")
        delivery.apply(.attemptFailed, attempt: 1, code: "unconfirmed", retryable: true)
        try await measure("failed")
        delivery.apply(.attemptStarted, attempt: 2)
        try await measure("retry")
        delivery.apply(.receiptAccepted, receiptKey: "sub_1", serverMessageId: "m1")
        try await measure("accepted")
        XCTAssertGreaterThan(heights[0].1, 0)
        for (name, height) in heights {
            XCTAssertEqual(height, heights[0].1, accuracy: 0.5, "\(name) has the height the row had when it was queued")
        }
    }

    func testTheReplyIsOneRowFromThinkingToItsText() {
        var local = ChatMessage(id: "c1", role: "user", text: "Ask")
        local.delivery = OutgoingDelivery(scope: "alice|personal", clientId: "c1", text: "Ask")
        var timeline = ChatTimeline<ChatMessage>()
        func drawn() -> [ChatMessage] {
            let shown = ChatTimelineRows.shown(timeline.entries)
            return ChatTimelineRows.rows(shown.messages, slots: shown.slots)
        }
        timeline.rows([TimelineRow(StoreMessage(id: "m1", role: "assistant", sequence: 1, text: "Earlier", status: "completed", createdAt: nil))])
        timeline.send(TimelineSend(clientId: "c1", phase: .sending, wantsReply: true, local: local))
        XCTAssertEqual(ChatRowIdentity.rowIDs(drawn()), ["m1", "c1"], "Thinking does not show before the receipt")
        timeline.send(TimelineSend(clientId: "c1", phase: .sent, wantsReply: true, local: local, serverMessageId: "m2", submissionId: "run"))
        XCTAssertEqual(ChatRowIdentity.rowIDs(drawn()), ["m1", "c1", "reply:c1"])
        XCTAssertEqual(drawn().map(\.isReplyPlaceholder), [false, false, true], "Thinking is the reply's own row")
        XCTAssertEqual(ChatTimelineRows.shown(timeline.entries).messages.map(\.id), ["m1", "c1"], "A reply with nothing to show is not a message yet")
        timeline.runs(["run"])
        timeline.rows([TimelineRow(StoreMessage(id: "m3", role: "assistant", sequence: 9, text: "Sure", status: "streaming", createdAt: nil), placed: false, submissionId: "run")])
        XCTAssertEqual(ChatRowIdentity.rowIDs(drawn()), ["m1", "c1", "reply:c1"], "The first words fill the same row")
        XCTAssertEqual(drawn().last?.id, "m3")
        XCTAssertEqual(drawn().last?.replyOpen, true)
        XCTAssertEqual(drawn().last?.isReplyPlaceholder, false)
        timeline.rows([TimelineRow(StoreMessage(id: "m3", role: "assistant", sequence: 3, text: "Sure.", status: "completed", createdAt: nil))])
        XCTAssertEqual(ChatRowIdentity.rowIDs(drawn()), ["m1", "c1", "reply:c1"])
        XCTAssertEqual(drawn().last?.replyOpen, false)
        XCTAssertEqual(drawn().last?.sequence, 3)
    }

    func testAnAcceptedMessageStaysAboveTheReplyOfItsOwnRunBeforeHistoryHasIt() {
        func accepted(_ id: String, run: String) -> ChatMessage {
            var message = ChatMessage(id: id, role: "user", text: id)
            message.delivery = OutgoingDelivery(scope: "alice|personal", clientId: id, text: id)
            message.delivery?.apply(.receiptAccepted, receiptKey: run, serverMessageId: "m-" + id)
            message.startsAgentTurn = true
            return message
        }
        func words(_ id: String, _ text: String) -> StreamSnapshot {
            StreamSnapshot(messageId: id, text: text, status: nil, finished: false, failed: false)
        }
        var store = MessageStore()
        store.restored([StoreMessage(id: "older", role: "assistant", sequence: 1, text: "Earlier", status: "completed", createdAt: nil)])
        var feed = ChatTimelineFeed()
        func keys(_ local: [ChatMessage]) -> [String] {
            _ = feed.read(store)
            feed.send(local, store)
            let shown = feed.rows()
            return ChatRowIdentity.rowIDs(ChatTimelineRows.rows(shown.messages, slots: shown.slots))
        }
        let question = accepted("a", run: "run-a"), steer = accepted("b", run: "run-b")
        _ = store.followed("run-a")
        XCTAssertEqual(keys([question]), ["older", "a", "reply:a"])
        store.streamOpened("run-a")
        store.streamUpdated("run-a", now: "2026-12-08T00:00:00Z", snapshot: words("reply-a", "First answer"))
        XCTAssertEqual(keys([question]), ["older", "a", "reply:a"], "The reply fills the place under its question")
        _ = store.followed("run-b")
        XCTAssertEqual(keys([question, steer]), ["older", "a", "reply:a", "b", "reply:b"], "A steer is its own run: it stays below the earlier reply")
        store.streamOpened("run-b")
        store.streamUpdated("run-b", now: "2026-12-08T00:00:01Z", snapshot: words("reply-b", "Second answer"))
        XCTAssertEqual(keys([question, steer]), ["older", "a", "reply:a", "b", "reply:b"])
    }

    func testAReplyAStreamNamesBeforeItsRunWasShownGoesUnderItsQuestion() {
        var question = ChatMessage(id: "a", role: "user", text: "a")
        question.delivery = OutgoingDelivery(scope: "alice|personal", clientId: "a", text: "a")
        question.delivery?.apply(.receiptAccepted, receiptKey: "run-a", serverMessageId: "m-a")
        question.startsAgentTurn = true
        func words(_ text: String) -> StreamSnapshot {
            StreamSnapshot(messageId: "reply-a", text: text, status: nil, finished: false, failed: false)
        }
        var store = MessageStore()
        store.restored([StoreMessage(id: "older", role: "assistant", sequence: 1, text: "Earlier", status: "completed", createdAt: nil)])
        var feed = ChatTimelineFeed()
        func keys() -> [String] {
            _ = feed.read(store)
            feed.send([question], store)
            let shown = feed.rows()
            return ChatRowIdentity.rowIDs(ChatTimelineRows.rows(shown.messages, slots: shown.slots))
        }
        XCTAssertEqual(keys(), ["older", "a"], "The receipt is shown before its run is followed")
        _ = store.followed("run-a")
        store.streamOpened("run-a")
        store.streamUpdated("run-a", now: "2026-12-08T00:00:00Z", snapshot: words(""))
        XCTAssertEqual(keys(), ["older", "a", "reply:a"], "The reply is one row, under its question")
        store.streamUpdated("run-a", now: "2026-12-08T00:00:01Z", snapshot: words("Answer"))
        XCTAssertEqual(keys(), ["older", "a", "reply:a"])
    }

    func testSendsWaitingForAccountRecoveryResumeOnlyInTheirOwnScope() throws {
        let scope = "alice|owner:family"
        let entry = ChatSend(delivery: .init(scope: scope, clientId: UUID().uuidString, text: "Keep this"),
                             context: .current(), files: [], waitsForAccount: true)
        let stored = try JSONEncoder().encode(ChatSendQueue(entries: [entry]))
        var queue = try JSONDecoder().decode(ChatSendQueue.self, from: stored)
        queue.restore(scope: scope)
        XCTAssertNil(queue.next(scope: "alice|owner:other"))
        XCTAssertEqual(queue.next(scope: scope), entry)
        queue.entries[0].delivery.apply(.attemptStarted, attempt: 1)
        queue.restore(scope: scope)
        XCTAssertNil(queue.next(scope: scope))
        XCTAssertTrue(queue.entries.first?.delivery.canRetry == true)
    }

    func testSendsQueuedOfflineSurviveARelaunchAndOnlyOfflineErrorsQueue() throws {
        let scope = "alice|personal"
        let entry = ChatSend(delivery: .init(scope: scope, clientId: UUID().uuidString, text: "Sent on the train"),
                             context: .current(), files: [], waitsForNetwork: true)
        var queue = try JSONDecoder().decode(ChatSendQueue.self, from: JSONEncoder().encode(ChatSendQueue(entries: [entry])))
        queue.restore(scope: scope)
        XCTAssertEqual(queue.next(scope: scope), entry)
        XCTAssertTrue(ChatOutbox.isOffline(URLError(.notConnectedToInternet)))
        XCTAssertFalse(ChatOutbox.isOffline(URLError(.timedOut)))
        XCTAssertFalse(ChatOutbox.isOffline(CancellationError()))
    }

    func testAFailedPhotoNeverHoldsBackLaterTextAndRetryMovesItToTheEnd() throws {
        let scope = "alice|owner:family"
        let photo = ChatUpload(id: UUID().uuidString, name: "photo.jpg", mediaType: "image/jpeg", previewID: UUID().uuidString)
        var first = ChatSend(delivery: .init(scope: scope, clientId: UUID().uuidString, text: ""), context: .current(), files: [.local(photo)])
        var second = ChatSend(delivery: .init(scope: scope, clientId: UUID().uuidString, text: "After the photo"), context: .current(), files: [])
        var queue = ChatSendQueue()
        XCTAssertTrue(queue.append(first, scope: scope))
        XCTAssertTrue(queue.append(second, scope: scope))
        XCTAssertFalse(queue.append(first, scope: scope))
        XCTAssertNil(queue.next(scope: "alice"))
        XCTAssertEqual(queue.next(scope: scope)?.id, first.id)

        first.delivery.apply(.attemptStarted, attempt: 1)
        queue.entries[0] = first
        XCTAssertNil(queue.next(scope: scope), "one message leaves at a time")
        first.delivery.apply(.attemptFailed, attempt: 1, code: "upload", retryable: true)
        queue.entries[0] = first
        XCTAssertEqual(queue.next(scope: scope)?.id, second.id, "a failed message is set aside")
        XCTAssertFalse(queue.retry(first.id, scope: "alice"))
        XCTAssertFalse(queue.retry(second.id, scope: scope))

        second.delivery.apply(.attemptStarted, attempt: 1)
        second.delivery.apply(.receiptAccepted, receiptKey: "sub_text", serverMessageId: "m1")
        queue.entries[1] = second
        XCTAssertNil(queue.next(scope: scope))
        XCTAssertTrue(queue.retry(first.id, scope: scope, after: 40))
        XCTAssertEqual(queue.entries.map(\.id), [second.id, first.id], "Retry moves the message to the end")
        XCTAssertEqual(queue.entries.last?.afterSequence, 40)
        XCTAssertEqual(queue.next(scope: scope)?.files, [.local(photo)])
        XCTAssertEqual(queue.next(scope: scope)?.id, first.id)

        var failed = queue.entries[1]
        failed.delivery.apply(.attemptStarted, attempt: 2)
        failed.delivery.apply(.attemptFailed, attempt: 2, code: "unconfirmed", retryable: true)
        queue.entries[1] = failed
        XCTAssertFalse(queue.removeFailure(first.id, scope: "alice"))
        XCTAssertFalse(queue.removeFailure(second.id, scope: scope), "Delete removes only a failed message")
        XCTAssertTrue(queue.removeFailure(first.id, scope: scope))
        XCTAssertEqual(queue.entries.map(\.id), [second.id])
        XCTAssertNil(queue.next(scope: scope))
    }

    func testQueuedPhotoBytesSurviveRestartOnlyInTheOriginalConversation() throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let scope = "alice|owner:family|task:123"
        let bytes = Data([1, 2, 3])
        let file = ChatUpload(id: UUID().uuidString, name: "photo.jpg", mediaType: "image/jpeg", previewID: UUID().uuidString)
        let entry = ChatSend(delivery: .init(scope: scope, clientId: UUID().uuidString, text: "Photo"), context: .current(), files: [.local(file)])
        let outbox = ChatOutbox(root: root)
        let picked = ComposerUpload(scope: "alice|owner:family", file: file, bytes: bytes, job: nil)
        XCTAssertThrowsError(try outbox.enqueue(entry, uploads: [picked], scope: scope, uploadScope: "alice|owner:another"))
        try outbox.enqueue(entry, uploads: [picked], scope: scope, uploadScope: "alice|owner:family")

        let restored = ChatOutbox(root: root)
        restored.restore("alice|owner:another|task:123")
        XCTAssertTrue(restored.messages("alice|owner:another|task:123").isEmpty)
        restored.restore(scope)
        let row = try XCTUnwrap(restored.messages(scope).first)
        XCTAssertEqual(row.delivery?.phase, .failed)
        XCTAssertEqual(row.delivery?.canRetry, true)
        let local = try XCTUnwrap(row.localFiles.first)
        XCTAssertFalse(local.waiting)
        XCTAssertEqual(try Data(contentsOf: local.url), bytes)
        XCTAssertTrue(restored.delete(entry.id, scope: scope))
        XCTAssertFalse(FileManager.default.fileExists(atPath: local.url.path))
    }

    func testAFailedUploadIsSetAsideAndTheNextMessageStillGoes() async throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let scope = "account|owner:smiths"
        let outbox = ChatOutbox(root: root)
        let photo = ChatUpload(id: UUID().uuidString, name: "photo.jpg", mediaType: "image/jpeg", previewID: UUID().uuidString)
        let failedUpload = Task<UploadedAttachment, Error> { throw URLError(.networkConnectionLost) }
        let first = ChatSend(delivery: .init(scope: scope, clientId: UUID().uuidString, text: "Photo"), context: .current(), files: [.local(photo)])
        let second = ChatSend(delivery: .init(scope: scope, clientId: UUID().uuidString, text: "Then text"), context: .current(), files: [])
        try outbox.enqueue(first, uploads: [.init(scope: scope, file: photo, bytes: Data([1]), job: failedUpload)], scope: scope, uploadScope: scope)
        try outbox.enqueue(second, uploads: [], scope: scope, uploadScope: scope)
        var posted: [String] = []
        let api = InstantClient(baseURL: try XCTUnwrap(URL(string: "https://chat.invalid")), bearerToken: "fixture", ownerID: "smiths")
        let submit: ChatOutbox.Submit = { entry, client, _ in
            XCTAssertEqual(client.ownerID, "smiths")
            posted.append(entry.id)
            return ChatSend.Receipt(messageID: "m2", submissionID: "sub2")
        }
        outbox.drain(scope, client: api, check: {}, submit: submit, accepted: { _ in })
        try await until("later message accepted") { outbox.entries(scope).last?.delivery.phase == .accepted }
        XCTAssertEqual(posted, [second.id])
        XCTAssertEqual(outbox.entries(scope).first?.delivery.phase, .failed)
        XCTAssertEqual(outbox.messages(scope).first?.localFiles.count, 1)
        XCTAssertTrue(outbox.delete(first.id, scope: scope))
        XCTAssertEqual(outbox.entries(scope).map(\.id), [second.id])
    }

    private func queued(_ text: String, _ scope: String, after sequence: Int? = nil) -> ChatSend {
        ChatSend(delivery: .init(scope: scope, clientId: UUID().uuidString, text: text), context: .current(), files: [], afterSequence: sequence)
    }

    func testAfterAFailedSendANewMessageIsCapturedAndPostedWhileTheFailedOneStaysFailed() async throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let scope = "alice|personal"
        let outbox = ChatOutbox(root: root)
        let api = InstantClient(baseURL: try XCTUnwrap(URL(string: "https://chat.invalid")), bearerToken: "fixture")
        let first = queued("Lost on the way", scope), second = queued("Sent after it", scope)
        var posted: [String] = []
        let submit: ChatOutbox.Submit = { entry, _, _ in
            posted.append(entry.id)
            if entry.id == first.id { throw URLError(.networkConnectionLost) }
            return ChatSend.Receipt(messageID: "m-" + entry.id, submissionID: "s-" + entry.id)
        }
        let phase = { (id: String) in outbox.entries(scope).first { $0.id == id }?.delivery.phase }
        try outbox.enqueue(first, uploads: [], scope: scope, uploadScope: scope)
        outbox.drain(scope, client: api, check: {}, submit: submit, accepted: { _ in })
        try await until("the first failed") { phase(first.id) == .failed }
        XCTAssertNoThrow(try outbox.enqueue(second, uploads: [], scope: scope, uploadScope: scope), "Send works below the cap")
        outbox.drain(scope, client: api, check: {}, submit: submit, accepted: { _ in })
        try await until("the second is accepted") { phase(second.id) == .accepted }
        XCTAssertEqual(posted, [first.id, second.id])
        XCTAssertEqual(phase(first.id), .failed)
        XCTAssertEqual(outbox.entries(scope).first?.delivery.canRetry, true)
        XCTAssertEqual(outbox.messages(scope).first?.delivery?.phase, .failed, "the failed message keeps its row and mark")
    }

    func testThreeQuickSendsLeaveTheOutboxInOrderOneAtATime() async throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let scope = "alice|personal"
        let outbox = ChatOutbox(root: root)
        let api = InstantClient(baseURL: try XCTUnwrap(URL(string: "https://chat.invalid")), bearerToken: "fixture")
        var inFlight = 0, most = 0
        var posted: [String] = []
        let submit: ChatOutbox.Submit = { entry, _, _ in
            inFlight += 1
            most = max(most, inFlight)
            try await Task.sleep(for: .milliseconds(20))
            inFlight -= 1
            posted.append(entry.delivery.text)
            return ChatSend.Receipt(messageID: "m-" + entry.id, submissionID: "s-" + entry.id)
        }
        for text in ["One", "Two", "Three"] {
            try outbox.enqueue(queued(text, scope), uploads: [], scope: scope, uploadScope: scope)
            outbox.drain(scope, client: api, check: {}, submit: submit, accepted: { _ in })
        }
        try await until("all three are accepted") { outbox.entries(scope).allSatisfy { $0.delivery.phase == .accepted } }
        XCTAssertEqual(posted, ["One", "Two", "Three"])
        XCTAssertEqual(most, 1, "one message leaves at a time")
    }

    func testRetryOfAnOlderFailedMessagePostsItAfterTheNewerOnesAndMovesItsRow() async throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let scope = "alice|personal"
        let outbox = ChatOutbox(root: root)
        let api = InstantClient(baseURL: try XCTUnwrap(URL(string: "https://chat.invalid")), bearerToken: "fixture")
        let first = queued("Older", scope, after: 7), second = queued("Newer", scope, after: 7), third = queued("Newest", scope, after: 7)
        var refused: Set<String> = [first.id]
        var posted: [String] = []
        let submit: ChatOutbox.Submit = { entry, _, _ in
            posted.append(entry.id)
            if refused.contains(entry.id) { throw URLError(.networkConnectionLost) }
            return ChatSend.Receipt(messageID: "m-" + entry.id, submissionID: "s-" + entry.id)
        }
        for entry in [first, second, third] { try outbox.enqueue(entry, uploads: [], scope: scope, uploadScope: scope) }
        outbox.drain(scope, client: api, check: {}, submit: submit, accepted: { _ in })
        try await until("the newer ones are accepted") { outbox.entries(scope).filter { $0.delivery.phase == .accepted }.count == 2 }
        XCTAssertEqual(posted, [first.id, second.id, third.id])

        var store = MessageStore()
        store.restored([StoreMessage(id: "earlier", role: "assistant", sequence: 7, text: "Earlier", status: "completed", createdAt: nil)])
        var feed = ChatTimelineFeed()
        func drawn() -> [String] {
            _ = feed.read(store)
            feed.send(outbox.messages(scope), store)
            return ChatRowIdentity.rowIDs(feed.rows().messages)
        }
        XCTAssertEqual(drawn(), ["earlier", first.id, second.id, third.id])
        refused = []
        XCTAssertTrue(outbox.retry(first.id, scope: scope, after: 7))
        XCTAssertEqual(outbox.entries(scope).map(\.id), [second.id, third.id, first.id])
        XCTAssertEqual(drawn(), ["earlier", second.id, third.id, first.id], "its row moves to the end at once")
        outbox.drain(scope, client: api, check: {}, submit: submit, accepted: { _ in })
        try await until("the retry is accepted") { outbox.entries(scope).last?.delivery.phase == .accepted }
        XCTAssertEqual(posted, [first.id, second.id, third.id, first.id], "the same clientMessageId, after the newer ones")
    }

    func testARestartRestoresBothUnsentMessagesAndAnOfflineCaptureKeepsItsTurn() async throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let scope = "alice|personal"
        var sending = queued("On its way when the app closed", scope)
        sending.delivery.apply(.attemptStarted, attempt: 1)
        var offline = queued("Written on the train", scope)
        offline.waitsForNetwork = true
        let outbox = ChatOutbox(root: root)
        try outbox.enqueue(sending, uploads: [], scope: scope, uploadScope: scope)
        try outbox.enqueue(offline, uploads: [], scope: scope, uploadScope: scope)

        let restored = ChatOutbox(root: root)
        restored.restore(scope)
        XCTAssertEqual(restored.entries(scope).map(\.id), [sending.id, offline.id])
        XCTAssertEqual(restored.entries(scope).first?.delivery.phase, .failed, "a message that may have left is never sent again by itself")
        XCTAssertEqual(restored.entries(scope).first?.delivery.canRetry, true)
        XCTAssertEqual(restored.entries(scope).last?.delivery.phase, .preparing)
        XCTAssertEqual(restored.messages(scope).map(\.id), [sending.id, offline.id])
        var posted: [String] = []
        let api = InstantClient(baseURL: try XCTUnwrap(URL(string: "https://chat.invalid")), bearerToken: "fixture")
        restored.drain(scope, client: api, check: {}, submit: { entry, _, _ in
            posted.append(entry.id)
            return ChatSend.Receipt(messageID: "m-" + entry.id, submissionID: "s-" + entry.id)
        }, accepted: { _ in })
        try await until("the offline capture is accepted") { restored.entries(scope).last?.delivery.phase == .accepted }
        XCTAssertEqual(posted, [offline.id])
        XCTAssertEqual(restored.entries(scope).first?.delivery.phase, .failed)
    }

    func testTheFiftyFirstUnsentMessageIsRefusedUntilOneIsConfirmed() async throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let scope = "alice|personal"
        let outbox = ChatOutbox(root: root)
        for index in 0..<50 { try outbox.enqueue(queued("Message \(index)", scope), uploads: [], scope: scope, uploadScope: scope) }
        XCTAssertThrowsError(try outbox.enqueue(queued("One too many", scope), uploads: [], scope: scope, uploadScope: scope)) { error in
            XCTAssertTrue(error is ChatOutboxFull)
        }
        XCTAssertEqual(ChatOutboxFull().errorDescription, "Too many unsent messages here. Retry or delete one first.")
        XCTAssertEqual(outbox.entries(scope).count, 50)
        let api = InstantClient(baseURL: try XCTUnwrap(URL(string: "https://chat.invalid")), bearerToken: "fixture")
        outbox.drain(scope, client: api, check: {}, submit: { entry, _, _ in
            ChatSend.Receipt(messageID: "m-" + entry.id, submissionID: "s-" + entry.id)
        }, accepted: { _ in })
        try await until("the first is confirmed") { outbox.entries(scope).first?.delivery.phase == .accepted }
        XCTAssertNoThrow(try outbox.enqueue(queued("Room again", scope), uploads: [], scope: scope, uploadScope: scope))
    }

    func testOutboxMatchesAFileOnlyMessageEvenWhenTheHistoryRowIsHidden() throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let scope = "alice|main"
        let file = try JSONDecoder().decode(UploadedAttachment.self, from: Data(
            #"{"id":"upload","name":"photo.jpg","mediaType":"image/jpeg","sizeBytes":1,"status":"ready"}"#.utf8))
        let clientID = UUID().uuidString
        var entry = ChatSend(delivery: .init(scope: scope, clientId: clientID, text: ""), context: .current(), files: [.ready(file)], afterSequence: 20)
        entry.delivery.apply(.receiptAccepted, receiptKey: "sub_photo", serverMessageId: "older-receipt")
        entry.receipt = ChatSend.Receipt(messageID: "older-receipt", submissionID: "sub_photo")
        let outbox = ChatOutbox(root: root)
        try outbox.enqueue(entry, uploads: [], scope: scope, uploadScope: scope)

        let older = StoreMessage(id: "old", role: "assistant", sequence: 20, text: "Earlier reply", status: "completed", createdAt: nil)
        let later = StoreMessage(id: "text", role: "user", sequence: 23, text: "Later text", status: "completed", createdAt: nil)
        var hidden = StoreMessage(id: "server-photo", role: "user", sequence: 21, text: "", status: "completed", createdAt: nil)
        hidden.clientMessageId = clientID
        XCTAssertFalse(ChatMessage(hidden).isListed)
        outbox.reconcile([ChatMessage(hidden), ChatMessage(later)], scope: scope)
        var store = MessageStore()
        store.restored([older, hidden, later])
        var feed = ChatTimelineFeed()
        func drawn() -> [ChatMessage] {
            _ = feed.read(store)
            feed.send(outbox.messages(scope), store)
            return feed.rows().messages
        }
        XCTAssertEqual(ChatRowIdentity.rowIDs(drawn()), ["old", clientID, "text"])
        let shown = drawn()
        XCTAssertEqual(ChatRowIdentity.rowIDs(shown), ["old", clientID, "text"])
        XCTAssertEqual(shown.map(\.id), ["old", "server-photo", "text"])
        let shownPhoto = try XCTUnwrap(shown.first { $0.id == "server-photo" })
        XCTAssertEqual(shownPhoto.sequence, 21)
        XCTAssertEqual(shownPhoto.files, [file.deliveredFile])
        XCTAssertEqual(outbox.entries(scope).count, 1)

        var hydrated = ChatMessage(hidden)
        hydrated.files = [file.deliveredFile]
        hydrated.clientMessageId = UUID().uuidString
        outbox.reconcile([hydrated], scope: scope)
        XCTAssertEqual(outbox.entries(scope).count, 1)
        hydrated.clientMessageId = clientID
        outbox.reconcile([hydrated], scope: scope)
        XCTAssertTrue(outbox.entries(scope).isEmpty)
        var copy = hidden
        copy.files = [file.deliveredFile]
        store.readStarted("read")
        _ = store.pageRead("read", messages: [copy], activeSubmissions: [])
        let delivered = drawn()
        XCTAssertEqual(delivered.map(\.id), ["old", "server-photo", "text"])
        XCTAssertEqual(ChatRowIdentity.rowIDs(delivered), ["old", clientID, "text"])
        XCTAssertEqual(delivered[1].files, [file.deliveredFile])
        XCTAssertNil(delivered[1].delivery)
    }

    func testUnconfirmedOutboxRowsAreLastInQueueOrderAndTheServerCopyTakesTheirRow() {
        var store = MessageStore()
        store.restored([StoreMessage(id: "before", role: "assistant", sequence: 20, text: "Earlier", status: "completed", createdAt: nil),
                        StoreMessage(id: "after", role: "user", sequence: 23, text: "Later", status: "completed", createdAt: nil)])
        let outbox = ["photo", "later-outbox"].map { id in
            var row = ChatMessage(id: id, role: "user", text: id, createdAt: .distantFuture)
            row.delivery = OutgoingDelivery(scope: "alice|main", clientId: id, text: id)
            row.outboxPosition = ChatOutboxPosition(afterSequence: 20)
            return row
        }
        var feed = ChatTimelineFeed()
        func drawn() -> [ChatMessage] {
            _ = feed.read(store)
            feed.send(outbox, store)
            return feed.rows().messages
        }
        XCTAssertEqual(ChatRowIdentity.rowIDs(drawn()), ["before", "after", "photo", "later-outbox"])
        XCTAssertEqual(drawn().compactMap(\.sequence), [20, 23])

        var copy = StoreMessage(id: "m-later", role: "user", sequence: 24, text: "later-outbox", status: "completed", createdAt: nil)
        copy.clientMessageId = "later-outbox"
        store.readStarted("read")
        _ = store.pageRead("read", messages: [copy], activeSubmissions: [])
        let shown = drawn()
        XCTAssertEqual(ChatRowIdentity.rowIDs(shown), ["before", "after", "photo", "later-outbox"], "No row moves when the server places one of them")
        XCTAssertEqual(shown.map(\.id), ["before", "after", "photo", "m-later"])
    }

    func testFixtureKeepsItsOwnServerOnInitializationAndReopen() async throws {
        let fixture = ChatFixture(self, scenario: .failedHistory)
        let expected = "http://\(fixture.host)"
        XCTAssertEqual(fixture.model.backendURL, expected)
        XCTAssertEqual(fixture.reopen().backendURL, expected)
        await fixture.model.restoreConversation()
        XCTAssertGreaterThan(ChatRetryProtocol.state(fixture.host).reads, 0)
    }

    func testTraceMovesOnlyForAnExactVisibleSubmissionMatch() {
        let input = ChatMessage(id: "question", role: "user", text: "Question")
        var reply = ChatMessage(id: "reply", role: "assistant", text: "Answer", status: "completed")
        reply.trace = MessageTrace(turnId: "turn_1", submissionId: "sub_match")
        var trigger = ChatMessage(id: "trigger", role: "assistant", text: "Trigger result", status: "completed")
        trigger.trace = MessageTrace(turnId: "turn_2", submissionId: "sub_trigger")
        let receipts = ["question": MessageTrace(turnId: nil, submissionId: "sub_match")]
        let paired = ChatTraceLinks.project([input, reply, trigger], receipts: receipts)
        XCTAssertEqual(paired.map(\.trace), [reply.trace, nil, trigger.trace])
        XCTAssertEqual(ChatTraceLinks.project([reply, trigger], receipts: receipts).map(\.trace), [reply.trace, trigger.trace])
        XCTAssertEqual(ChatTraceLinks.project([input], receipts: receipts).first?.trace?.submissionId, "sub_match")
    }

    func testDebugModeHidesOutgoingTraceAndClientIDUntilEnabled() {
        var sent = ChatMessage(id: "question", role: "user", text: "Question")
        sent.trace = MessageTrace(turnId: "turn_1", submissionId: "sub_1")
        var pending = ChatMessage(id: "pending", role: "user", text: "Waiting to send")
        pending.startsAgentTurn = true
        pending.delivery = OutgoingDelivery(scope: "alice", clientId: "request_1", text: pending.text)

        XCTAssertNil(ReplyTrace.outgoing(for: sent, debugMode: false))
        XCTAssertNil(ReplyTrace.outgoing(for: pending, debugMode: false))
        XCTAssertEqual(ReplyTrace.outgoing(for: sent, debugMode: true)?.copied, "turn_1")
        XCTAssertEqual(ReplyTrace.outgoing(for: pending, debugMode: true)?.copied, "request_1")
    }

    func testMalformedDeliveryNeighborsPreserveHistoryAndOriginalRetryWithoutAutomaticPost() async throws {
        let fixture = ChatFixture(self, scenario: .registrationHeld)
        let key = "instant.pendingLiveInputs"
        let scope = try XCTUnwrap(fixture.model.conversationScope)
        let original = try legacyInput("Original recovery", scope: scope, attempted: true)
        let opaque: [String: Any] = ["clientID": "opaque-original", "text": NSNull()]
        fixture.defaults.set(try JSONSerialization.data(withJSONObject: [scope: original, "unreadable-other-scope": opaque]), forKey: key)
        ChatRetryProtocol.allowRecovery(fixture.host)
        let reopened = fixture.reopen()
        await reopened.restoreConversation()
        XCTAssertNotNil(reopened.deliveryRecovery)
        XCTAssertTrue(reopened.messages.contains { $0.id == "original-assistant" })
        XCTAssertTrue(reopened.messages.contains { $0.text == "Original recovery" && $0.delivery?.canRetry == true })
        XCTAssertTrue(ChatRetryProtocol.state(fixture.host).posts.isEmpty)
        XCTAssertFalse(reopened.send("Must keep this draft"))
        let id = try XCTUnwrap(original["clientID"] as? String)
        reopened.handleQueuedMessage(id)
        try await until("the original is posted") { !ChatRetryProtocol.state(fixture.host).posts.isEmpty && !reopened.hasSendingChatInput }
        try await settled(reopened)
        let posts = ChatRetryProtocol.state(fixture.host).posts
        XCTAssertEqual(posts.count, 1)
        XCTAssertEqual(posts.first?["clientMessageId"] as? String, id)
        let retained = OutgoingStoredJSON.object(try XCTUnwrap(fixture.defaults.data(forKey: key)))
        XCTAssertEqual(retained?["unreadable-other-scope"] as? NSDictionary, opaque as NSDictionary)
        XCTAssertNil(retained?[scope], "the readable message moved to the queue")
    }
    func testAdmissionRemainsAcceptedWhenTheAcceptedLedgerIsUnreadableAndRetryNeverReposts() async throws {
        let fixture = ChatFixture(self, scenario: .registrationHeld)
        XCTAssertTrue(fixture.model.send("Receipt before storage"))
        try await until("registration captured") { ChatRetryProtocol.state(fixture.host).registrations > 0 }
        let id = try XCTUnwrap(unsent(fixture.model).first?.id)
        await fixture.model.drain()
        let raw = Data("{unreadable".utf8)
        fixture.defaults.set(raw, forKey: "instant.acceptedLiveInputs")
        ChatRetryProtocol.allowRecovery(fixture.host)
        let reopened = fixture.reopen()
        await reopened.restoreConversation()
        XCTAssertTrue(ChatRetryProtocol.state(fixture.host).posts.isEmpty)
        reopened.handleQueuedMessage(id)
        try await until("the message is accepted") { ChatRetryProtocol.state(fixture.host).posts.count == 1 && unsent(reopened).isEmpty }
        try await settled(reopened)
        try await until("the server copy is shown") { reopened.messages.contains { $0.id == "new-user" } }
        XCTAssertTrue(reopened.messages.allSatisfy { $0.delivery?.phase != .failed })
        XCTAssertEqual(fixture.defaults.data(forKey: "instant.acceptedLiveInputs"), raw)
        reopened.retry(); try await settled(reopened)
        XCTAssertEqual(ChatRetryProtocol.state(fixture.host).posts.count, 1)
    }

    func testWhollyUnreadableDeliveryStorageKeepsBytesAndNormalHistoryUntilLocalReload() async throws {
        let fixture = ChatFixture(self, scenario: .failedHistory)
        let raw = Data("{unreadable".utf8)
        fixture.defaults.set(raw, forKey: "instant.pendingLiveInputs")
        fixture.defaults.set(raw, forKey: "instant.acceptedLiveInputs")
        let reopened = fixture.reopen()
        await reopened.restoreConversation()
        XCTAssertNotNil(reopened.deliveryRecovery)
        XCTAssertTrue(reopened.messages.contains { $0.id == "original-assistant" })
        XCTAssertFalse(reopened.send("Keep draft"))
        XCTAssertEqual(fixture.defaults.data(forKey: "instant.pendingLiveInputs"), raw)
        XCTAssertEqual(fixture.defaults.data(forKey: "instant.acceptedLiveInputs"), raw)
        fixture.defaults.set(Data("{}".utf8), forKey: "instant.pendingLiveInputs")
        fixture.defaults.set(Data("{}".utf8), forKey: "instant.acceptedLiveInputs")
        reopened.reloadSavedMessages(); try await settled(reopened)
        XCTAssertNil(reopened.deliveryRecovery)
        XCTAssertTrue(ChatRetryProtocol.state(fixture.host).posts.isEmpty)
    }

    func testFailedReplyShowsItsLineAndRetryNeverCreatesInput() async throws {
        let fixture = ChatFixture(self, scenario: .failedHistory)
        let model = fixture.model
        await model.restoreConversation()
        XCTAssertEqual(model.messages.last?.replyNotice, "Reply failed")
        XCTAssertNil(model.connection)
        XCTAssertNil(model.composerNotice)
        model.retry()
        model.retry()
        try await settled(model)
        XCTAssertTrue(ChatRetryProtocol.state(fixture.host).posts.isEmpty, "A failed reply is never resent; the user sends a new message")
    }

    func testLostAcknowledgementRetryKeepsOriginalIdentityAcrossReopen() async throws {
        let fixture = ChatFixture(self, scenario: .lostAcknowledgement)
        XCTAssertTrue(fixture.model.send("看看我的日历"))
        try await until("the message is unconfirmed") { unsent(fixture.model).first?.delivery.canRetry == true }
        let id = try XCTUnwrap(unsent(fixture.model).first?.id)
        XCTAssertNil(fixture.model.connection, "An unconfirmed message is a row problem, not a connection line")
        let first = ChatRetryProtocol.state(fixture.host).posts
        XCTAssertEqual(first.count, 4, "Initial submission and three automatic retries")
        ChatRetryProtocol.allowRecovery(fixture.host)
        await fixture.model.drain()
        let reopened = fixture.reopen()
        defer { reopened.suspendStream() }
        await reopened.restoreConversation()
        XCTAssertEqual(ChatRetryProtocol.state(fixture.host).posts.count, 4, "Reopening never sends an unconfirmed message by itself")
        reopened.handleQueuedMessage(id)
        try await until("the retry is accepted") { ChatRetryProtocol.state(fixture.host).posts.count == 5 && unsent(reopened).isEmpty }
        try await settled(reopened)
        let all = ChatRetryProtocol.state(fixture.host).posts
        XCTAssertEqual(all.count, 5)
        let original = try JSONSerialization.data(withJSONObject: XCTUnwrap(all.first), options: .sortedKeys)
        for post in all.dropFirst() {
            XCTAssertEqual(try JSONSerialization.data(withJSONObject: post, options: .sortedKeys), original,
                           "Automatic retries and a manual retry after reopening must preserve the entire command")
        }
        XCTAssertNil(reopened.connection)
    }

    func testAFailedMessageNeverDisablesSendAndRetryMovesItAfterTheNewerOnes() async throws {
        let fixture = ChatFixture(self, scenario: .lostAcknowledgement)
        let model = fixture.model
        XCTAssertTrue(model.send("First, lost on the way"))
        try await until("the first is unconfirmed") { unsent(model).first?.delivery.canRetry == true }
        let failed = try XCTUnwrap(unsent(model).first?.id)
        XCTAssertEqual(ChatRetryProtocol.state(fixture.host).posts.count, 4)
        ChatRetryProtocol.allowRecovery(fixture.host)
        XCTAssertTrue(model.send("Second"), "Send works while an older message failed")
        try await until("the second is accepted") {
            ChatRetryProtocol.state(fixture.host).posts.count == 5 && unsent(model).map(\.id) == [failed]
        }
        XCTAssertEqual(ChatRetryProtocol.state(fixture.host).posts.last?["text"] as? String, "Second")
        XCTAssertEqual(unsent(model).first?.delivery.phase, .failed, "the failed message keeps its row and mark")
        XCTAssertTrue(model.messages.contains { $0.delivery?.clientId == failed && $0.delivery?.canRetry == true })

        model.handleQueuedMessage(failed)
        XCTAssertEqual(model.chatOutbox.entries(try XCTUnwrap(model.listeningScope)).last?.id, failed, "Retry moves the message to the end")
        XCTAssertEqual(model.messages.filter { $0.role == "user" }.last?.delivery?.clientId, failed, "its row moves to the end at once")
        try await until("the retry is accepted") { ChatRetryProtocol.state(fixture.host).posts.count == 6 && unsent(model).isEmpty }
        let posts = ChatRetryProtocol.state(fixture.host).posts
        XCTAssertEqual(posts.last?["clientMessageId"] as? String, posts.first?["clientMessageId"] as? String, "Retry keeps the clientMessageId")
        XCTAssertEqual(posts.last?["text"] as? String, "First, lost on the way")
    }

    func testThreeQuickSendsLeaveInOrderOneAtATime() async throws {
        let fixture = ChatFixture(self, scenario: .successAfterFailure)
        let model = fixture.model
        await model.restoreConversation()
        for text in ["One", "Two", "Three"] { XCTAssertTrue(model.send(text)) }
        XCTAssertEqual(unsent(model).map(\.delivery.text), ["One", "Two", "Three"])
        XCTAssertLessThanOrEqual(unsent(model).filter { $0.delivery.phase == .sending }.count, 1)
        try await until("all three are accepted") { ChatRetryProtocol.state(fixture.host).posts.count == 3 && unsent(model).isEmpty }
        XCTAssertEqual(ChatRetryProtocol.state(fixture.host).posts.map { $0["text"] as? String }, ["One", "Two", "Three"])
    }

    func testAnOldSingleSavedMessageMovesToTheQueueAndKeepsItsIdentity() async throws {
        let fixture = ChatFixture(self, scenario: .successAfterFailure)
        let key = "instant.pendingLiveInputs"
        let scope = try XCTUnwrap(fixture.model.conversationScope)
        let saved = try legacyInput("Saved by the older app", scope: scope, attempted: true)
        let id = try XCTUnwrap(saved["clientID"] as? String)
        fixture.defaults.set(try JSONSerialization.data(withJSONObject: [scope: saved]), forKey: key)
        let reopened = fixture.reopen()
        await reopened.restoreConversation()
        XCTAssertEqual(unsent(reopened).map(\.id), [id])
        XCTAssertEqual(unsent(reopened).first?.delivery.canRetry, true)
        XCTAssertEqual(reopened.messages.filter { $0.delivery?.clientId == id }.count, 1)
        XCTAssertNil(OutgoingStoredJSON.object(try XCTUnwrap(fixture.defaults.data(forKey: key)))?[scope])
        XCTAssertTrue(ChatRetryProtocol.state(fixture.host).posts.isEmpty, "an attempted message is never sent again by itself")
        XCTAssertTrue(reopened.send("Newer"))
        reopened.handleQueuedMessage(id)
        try await until("both are accepted") { ChatRetryProtocol.state(fixture.host).posts.count == 2 && unsent(reopened).isEmpty }
        XCTAssertEqual(ChatRetryProtocol.state(fixture.host).posts.last?["clientMessageId"] as? String, id)

        let unattempted = try legacyInput("Captured while the account was away", scope: scope, attempted: false)
        fixture.defaults.set(try JSONSerialization.data(withJSONObject: [scope: unattempted]), forKey: key)
        let again = fixture.reopen()
        await again.restoreConversation()
        try await until("the waiting capture goes out") { ChatRetryProtocol.state(fixture.host).posts.count == 3 && unsent(again).isEmpty }
        XCTAssertEqual(ChatRetryProtocol.state(fixture.host).posts.last?["clientMessageId"] as? String, unattempted["clientID"] as? String)
    }

    func testARestartRestoresEveryUnsentMessageInOrder() async throws {
        let fixture = ChatFixture(self, scenario: .registrationHeld)
        XCTAssertTrue(fixture.model.send("First before the restart"))
        XCTAssertTrue(fixture.model.send("Second before the restart"))
        try await until("the first is on its way") { ChatRetryProtocol.state(fixture.host).registrations > 0 }
        let ids = unsent(fixture.model).map(\.id)
        XCTAssertEqual(ids.count, 2)
        await fixture.model.drain()
        ChatRetryProtocol.allowRecovery(fixture.host)
        let reopened = fixture.reopen()
        await reopened.restoreConversation()
        XCTAssertEqual(unsent(reopened).map(\.id), ids)
        XCTAssertTrue(unsent(reopened).allSatisfy { $0.delivery.canRetry })
        XCTAssertEqual(reopened.messages.compactMap { $0.delivery?.clientId }.filter(ids.contains), ids)
        XCTAssertTrue(ChatRetryProtocol.state(fixture.host).posts.isEmpty)
    }

    private func unsent(_ model: AppModel) -> [ChatSend] {
        guard let scope = model.listeningScope else { return [] }
        return model.chatOutbox.entries(scope).filter { $0.delivery.phase != .accepted }
    }

    private func legacyInput(_ text: String, scope: String, attempted: Bool) throws -> [String: Any] {
        let id = UUID().uuidString
        var delivery = OutgoingDelivery(scope: scope, clientId: id, text: text)
        if attempted { delivery.apply(.attemptStarted, attempt: 1) }
        return ["clientID": id, "text": text, "steer": true, "clientContext": try XCTUnwrap(OutgoingStoredJSON.encode(MessageClientContext.current())),
                "delivery": try XCTUnwrap(OutgoingStoredJSON.encode(delivery))]
    }

    func testCatchupShowsNewestThenEachGapPageBeforeTheNextReadFinishes() async throws {
        let fixture = ChatFixture(self, scenario: .catchup)
        let model = fixture.model
        let store = ConversationStore(scope: try XCTUnwrap(model.conversationScope))
        defer { store.reset() }
        let cached = ChatRetryProtocol.catchupHistory(380...380, hasMore: false)
        let cachedPage = try JSONDecoder().decode(ConversationPage.self, from: JSONSerialization.data(withJSONObject: cached))
        store.conversationId = cachedPage.conversationId
        store.store(cachedPage)
        store.reachedStart = true
        model.retry()
        try await until("the new SQLite window is visible") { model.messages.last?.sequence == 500 && !model.isLoadingHistory }
        XCTAssertEqual(ChatRetryProtocol.state(fixture.host).catchupBefore, [])
        model.loadHistoryGap()
        try await until("the newest page appears while the first gap page retries") {
            model.messages.last?.sequence == 500 && ChatRetryProtocol.state(fixture.host).reads >= 2
        }
        XCTAssertEqual(model.messages.compactMap(\.sequence), [380] + Array(451...500))
        XCTAssertEqual(model.chatHistoryGapBefore, 451)
        let database = try XCTUnwrap(model.mainChatSync.database)
        XCTAssertEqual(try database.history(owner: MainChatSyncFixture.personal).gap, .init(afterSequence: 380, beforeSequence: 451))
        XCTAssertEqual(model.mainChatState, .catchingUp)

        try await until("the first gap page commits") { model.chatHistoryGapBefore == 401 && !model.isLoadingOlder }
        model.loadHistoryGap()
        try await until("the previous page stays visible while the next is held") { ChatRetryProtocol.state(fixture.host).catchupBefore.last == 401 }
        XCTAssertEqual(model.messages.compactMap(\.sequence), [380] + Array(401...500))
        XCTAssertEqual(model.mainChatState, .catchingUp)

        ChatRetryProtocol.allowRecovery(fixture.host)
        try await until("the gap closes") { model.chatHistoryGapBefore == nil && !model.isLoadingOlder }
        XCTAssertEqual(model.messages.compactMap(\.sequence), Array(380...500))
        XCTAssertNil(model.chatHistoryGapBefore)
        XCTAssertNil(try database.history(owner: MainChatSyncFixture.personal).gap)
        XCTAssertNil(store.historyGap)
        XCTAssertEqual(model.mainChatState, .chat)
        XCTAssertEqual(ChatRetryProtocol.state(fixture.host).catchupBefore, [451, 451, 401])
        XCTAssertTrue(ChatRetryProtocol.state(fixture.host).posts.isEmpty)
    }

    func testHistoryConnectionFailureShowsReloadThatOnlyReconnects() async throws {
        let fixture = ChatFixture(self, scenario: .historyUnavailable)
        await fixture.model.restoreConversation()
        XCTAssertEqual(fixture.model.connection, .unreachable)
        ChatRetryProtocol.allowRecovery(fixture.host)
        fixture.model.retry()
        XCTAssertEqual(fixture.model.connection, .reconnecting)
        await fixture.model.restoreConversation()
        try await settled(fixture.model)
        XCTAssertTrue(ChatRetryProtocol.state(fixture.host).posts.isEmpty)
        XCTAssertNil(fixture.model.connection)
    }

    func testAMessageRefusedForItsFileGoesAgainWithoutItOrIsDeleted() async throws {
        let fixture = ChatFixture(self, scenario: .fileUnavailable)
        let file = DriveFileReference(itemId: "0f8fad5b-d9cb-469f-a165-70867728950e", name: "Story.md")
        let refusedRow = { fixture.model.messages.first { $0.delivery?.failureCode == DriveFileReference.unavailableCode } }
        XCTAssertTrue(fixture.model.send("Make it shorter.", file: file))
        try await until("the refusal is shown") { refusedRow() != nil }
        let refused = try XCTUnwrap(refusedRow())
        let id = try XCTUnwrap(refused.delivery?.clientId)
        XCTAssertEqual(refused.delivery?.canRetry, false, "the same request would be refused again")
        XCTAssertEqual(refused.driveFile?.itemId, file.itemId)
        XCTAssertFalse(fixture.model.hasSendingChatInput, "a refused message does not hold the composer")
        XCTAssertTrue(fixture.model.canSendWithoutFile(id))
        XCTAssertEqual(ChatRetryProtocol.state(fixture.host).posts.count, 1, "a refusal is not sent again by itself")

        fixture.model.sendWithoutFile(id)
        try await until("the same words are accepted") {
            ChatRetryProtocol.state(fixture.host).posts.count == 2 && unsent(fixture.model).isEmpty
        }
        let again = ChatRetryProtocol.state(fixture.host).posts[1]
        XCTAssertEqual(again["text"] as? String, "Make it shorter.")
        let context = try XCTUnwrap(again["clientContext"] as? [String: Any])
        XCTAssertNil(context["file"])
        XCTAssertNil(refusedRow(), "the refused row is replaced by the new send")

        XCTAssertTrue(fixture.model.send("And this part?", file: file))
        try await until("the second refusal is shown") { refusedRow() != nil }
        let second = try XCTUnwrap(refusedRow()?.delivery?.clientId)
        fixture.model.deleteFailedChat(second)
        XCTAssertNil(refusedRow())
        XCTAssertFalse(fixture.model.messages.contains { $0.text == "And this part?" })
        XCTAssertEqual(ChatRetryProtocol.state(fixture.host).posts.count, 3)
    }

    func testAVoiceClipCarriesTheFileTheComposerShows() async throws {
        let fixture = ChatFixture(self, scenario: .rejectedVoice)
        let file = DriveFileReference(itemId: "0f8fad5b-d9cb-469f-a165-70867728950e", name: "Story.md")
        XCTAssertTrue(fixture.model.sendVoice(VoiceClip(data: Data("voice clip".utf8), mimeType: "audio/mp4"), file: file))
        await fixture.model.restoreConversation()
        try await until("the clip is posted") { !ChatRetryProtocol.state(fixture.host).posts.isEmpty }
        let post = try XCTUnwrap(ChatRetryProtocol.state(fixture.host).posts.first)
        XCTAssertEqual((post["clientContext"] as? [String: Any])?["file"] as? [String: String], ["itemId": file.itemId])
    }

    func testDefinitiveVoiceRefusalKeepsHistoryAndCanBeDeletedAfterReopen() async throws {
        let fixture = ChatFixture(self, scenario: .rejectedVoice)
        XCTAssertTrue(fixture.model.sendVoice(VoiceClip(data: Data("voice clip".utf8), mimeType: "audio/mp4")))
        await fixture.model.restoreConversation()
        try await until("the refusal is saved") { unsent(fixture.model).first?.delivery.phase == .failed }
        try await until("history is read again after the refusal") { !fixture.model.isLoadingHistory }
        try await settled(fixture.model)
        XCTAssertFalse(fixture.model.hasSendingChatInput)
        XCTAssertTrue(fixture.model.messages.contains { $0.id == "new-assistant" && !$0.text.isEmpty }, "A rejected voice send must not block server history")
        XCTAssertNil(fixture.model.connection, "Readable history is not a connection failure")
        XCTAssertEqual(ChatRetryProtocol.state(fixture.host).posts.count, 1, "A permanent send error is not automatically retried")
        XCTAssertGreaterThan(ChatRetryProtocol.state(fixture.host).reads, 0)

        fixture.model.suspendStream()
        let reopened = fixture.reopen()
        await reopened.restoreConversation()
        XCTAssertFalse(reopened.hasSendingChatInput)
        XCTAssertTrue(reopened.messages.contains { $0.id == "new-assistant" && !$0.text.isEmpty })
        let row = try XCTUnwrap(reopened.messages.first { $0.delivery?.failureCode == "invalid_request" })
        let failed = try XCTUnwrap(row.delivery)
        XCTAssertTrue(row.spoken)
        XCTAssertFalse(failed.canRetry)
        XCTAssertTrue(reopened.canDeleteFailedChat(failed.clientId))

        ChatRetryProtocol.allowRecovery(fixture.host)
        reopened.retry()
        await reopened.restoreConversation()
        XCTAssertEqual(ChatRetryProtocol.state(fixture.host).posts.count, 1)
        reopened.deleteFailedChat(failed.clientId)
        XCTAssertFalse(reopened.messages.contains { $0.delivery?.clientId == failed.clientId })
    }

    func testAdmissionFailureKeepsRetryForRecoveryAndUncertainResponses() throws {
        let cases = [(422, false, false), (422, true, true), (401, false, true), (408, false, true),
                     (425, false, true), (429, false, true), (503, false, true)]
        for (status, retryable, expected) in cases {
            let response = Data("""
                {"statusCode":\(status),"code":"refusal","message":"Refused","retryable":\(retryable)}
                """.utf8)
            let failure = OutgoingAdmissionFailure(try JSONDecoder().decode(InstantAPIError.self, from: response))
            XCTAssertEqual(failure.retryable, expected, "HTTP \(status) with retryable = \(retryable)")
        }
        XCTAssertTrue(OutgoingAdmissionFailure(URLError(.networkConnectionLost)).retryable)
    }

    func testAReplyThatReachedItsStepLimitShowsItsNotice() {
        var message = ChatMessage(role: "assistant", text: "Partial answer", status: "failed")
        XCTAssertEqual(message.replyNotice, "Reply failed")
        message.replyError = "max_steps"
        XCTAssertEqual(message.replyNotice, "This reply reached its step limit. Send a message to continue.")
        message.replyError = "content_policy_violation"
        XCTAssertEqual(message.replyNotice, "The model blocked this reply after a content safety check.")
        message.status = "completed"
        XCTAssertNil(message.replyNotice)
    }

    func testOldFailedReplyKeepsItsLineBeforeANewSuccessfulReply() async throws {
        let fixture = ChatFixture(self, scenario: .successAfterFailure)
        await fixture.model.restoreConversation()
        XCTAssertNil(fixture.model.connection)
        XCTAssertEqual(fixture.model.messages.last?.text, "今天没有日历安排。")
        XCTAssertEqual(fixture.model.messages.first(where: { $0.id == "original-assistant" })?.replyNotice, "Reply failed")
        XCTAssertTrue(ChatRetryProtocol.state(fixture.host).posts.isEmpty)
    }

    func testStoppedReplyShowsItsLineAndRetryNeverCreatesInput() async throws {
        let fixture = ChatFixture(self, scenario: .cancelledHistory)
        await fixture.model.restoreConversation()
        XCTAssertEqual(fixture.model.messages.last?.replyNotice, "Reply stopped")
        fixture.model.retry()
        try await settled(fixture.model)
        XCTAssertTrue(ChatRetryProtocol.state(fixture.host).posts.isEmpty)
        XCTAssertNil(fixture.model.connection)
    }

    func testStoppedReplyLineSurvivesReopeningFromTheStore() async throws {
        let fixture = ChatFixture(self, scenario: .cancelledHistory)
        await fixture.model.restoreConversation()
        fixture.model.suspendStream()
        ChatRetryProtocol.disconnectSync(fixture.host)
        let reopened = fixture.reopen()
        defer { reopened.suspendStream() }
        await reopened.restoreConversation()
        XCTAssertEqual(reopened.messages.filter { $0.id == "original-assistant" }.count, 1)
        XCTAssertEqual(reopened.messages.last?.replyNotice, "Reply stopped")
    }

    /// contracts/family.md, Active context: a switch never shows one owner's data in another. A message the Family could
    /// not send yet stays the Family's: a switch to Personal during its retry pause never shows it there, and back in
    /// the Family it is shown and sent again with the same identity.
    func testASwitchDuringASendRetryKeepsTheUnsentMessageInItsOwnContext() async throws {
        let fixture = ChatFixture(self, scenario: .familySendRetry)
        let model = fixture.model
        model.switchContext(to: family)
        try await until("the Family's chat is read") { ChatRetryProtocol.state(fixture.host).familyReads > 0 && !model.isThinking && !model.isLoadingHistory }
        XCTAssertTrue(model.send("family secret", toAgent: true))
        // The first send is lost on the way; the chat waits 1 s before it tries again.
        try await until("the send waits to retry") { ChatRetryProtocol.state(fixture.host).posts.count == 1 && model.connection == .reconnecting }
        let first = ChatRetryProtocol.state(fixture.host)
        let clientID = try XCTUnwrap(first.posts.first?["clientMessageId"] as? String)
        XCTAssertEqual(first.postOwners, [family])
        XCTAssertEqual(first.posts.first?["addressedTo"] as? String, "agent")
        XCTAssertEqual(first.posts.first?["text"] as? String, "family secret")

        model.switchContext(to: nil)
        try await until("Personal is shown") { model.messages.contains { $0.text == "Personal reply" } && !model.isThinking && !model.isLoadingHistory }
        // Longer than the retry pause, so a send that was still waiting has had its turn.
        try await Task.sleep(for: .milliseconds(1500))
        XCTAssertFalse(model.messages.contains { $0.id == clientID || $0.text == "family secret" }, "The Family's unsent message never shows in Personal")
        XCTAssertTrue(unsent(model).isEmpty, "Personal offers no Retry for the Family's message")
        XCTAssertFalse(ChatRetryProtocol.state(fixture.host).postOwners.contains(nil), "Nothing is sent in Personal")

        model.switchContext(to: family)
        try await until("the Family restores its unconfirmed row") {
            unsent(model).first?.id == clientID && unsent(model).first?.delivery.canRetry == true && !model.isLoadingHistory
        }
        XCTAssertEqual(ChatRetryProtocol.state(fixture.host).posts.count, 1)
        model.handleQueuedMessage(clientID)
        try await until("the Family sends it again") { unsent(model).isEmpty && !model.isThinking && model.messages.contains { $0.text == "Family reply" } }
        let all = ChatRetryProtocol.state(fixture.host)
        XCTAssertGreaterThanOrEqual(all.posts.count, 2)
        XCTAssertEqual(Set(all.posts.compactMap { $0["clientMessageId"] as? String }), [clientID], "A resend keeps the message's identity")
        XCTAssertTrue(all.postOwners.allSatisfy { $0 == family }, "Every send carries the Family's Impo-Owner")
        XCTAssertEqual(model.messages.filter { $0.text == "family secret" }.count, 1, "Shown once, in the Family")
        XCTAssertFalse(model.messages.contains { $0.text == "Personal reply" })
    }

    func testAGroupRecordingNeverFollowsASwitchAndRetriesWithTheSameAudio() async throws {
        let fixture = ChatFixture(self, scenario: .familySendRetry)
        let model = fixture.model
        model.switchContext(to: family)
        try await until("the Family's chat is read") { ChatRetryProtocol.state(fixture.host).familyReads > 0 && !model.isThinking && !model.isLoadingHistory }
        let scope = try XCTUnwrap(model.listeningScope), account = try XCTUnwrap(model.accountScope)
        let clip = VoiceClip(data: VoiceTape.wav(Array(repeating: 900, count: 16_000)), mimeType: "audio/wav", durationMs: 1000, text: "family secret")
        XCTAssertFalse(model.sendGroupVoice(clip, scope: scope, account: "another account", attachments: [], file: nil, sends: true))
        XCTAssertTrue(unsent(model).isEmpty, "Another account's recording is not kept")

        model.switchContext(to: nil)
        try await until("Personal is shown") { model.messages.contains { $0.text == "Personal reply" } && !model.isThinking && !model.isLoadingHistory }
        XCTAssertTrue(model.sendGroupVoice(clip, scope: scope, account: account, attachments: [], file: nil, sends: true))
        XCTAssertTrue(unsent(model).isEmpty)
        XCTAssertFalse(model.messages.contains { $0.voiceNote != nil }, "Personal never shows the Family's recording")
        XCTAssertTrue(ChatRetryProtocol.state(fixture.host).posts.isEmpty)

        model.switchContext(to: family)
        try await until("the Family shows it with Retry") { unsent(model).first?.delivery.canRetry == true && !model.isLoadingHistory }
        let entry = try XCTUnwrap(unsent(model).first)
        XCTAssertEqual(entry.mainRoute, .members)
        XCTAssertTrue(ChatRetryProtocol.state(fixture.host).posts.isEmpty, "It waits for the person")
        model.handleQueuedMessage(entry.id)
        try await until("the Family has it") { unsent(model).isEmpty && ChatRetryProtocol.state(fixture.host).posts.count == 2 }
        let sent = ChatRetryProtocol.state(fixture.host)
        XCTAssertEqual(sent.postOwners, [family, family])
        XCTAssertEqual(sent.posts.map { $0["clientMessageId"] as? String }, [entry.id, entry.id])
        XCTAssertEqual(Set(sent.posts.compactMap { $0["audio"] as? String }).count, 1, "The server knows a retry by its audio")
        XCTAssertEqual(sent.posts.last?["mimeType"] as? String, "audio/mp4")
        XCTAssertEqual(sent.posts.last?["keepAudio"] as? Bool, true)
        XCTAssertNil(sent.posts.last?["addressedTo"])
    }

    /// A history read that a switch cancelled belongs to the owner that started it: it is not a failed read of the
    /// next owner's chat (contracts/message-store.md, Connection counts that chat's own reads).
    func testAHistoryReadCancelledByASwitchIsNotAFailedReadOfTheNextContext() async throws {
        let fixture = ChatFixture(self, scenario: .familyReadInFlight)
        let model = fixture.model
        model.switchContext(to: family)
        try await until("the Family has a history gap") { model.chatHistoryGapBefore == 100 && !model.isLoadingHistory }
        model.loadHistoryGap()
        try await until("the Family's history read is in flight") { ChatRetryProtocol.state(fixture.host).familyReads == 1 && model.isLoadingOlder }
        model.switchContext(to: nil)
        try await until("Personal's history read is in flight") { ChatRetryProtocol.state(fixture.host).personalReads == 1 }
        try await until("the Group gap read was cancelled") { ChatRetryProtocol.state(fixture.host).familyReadCancelled }
        XCTAssertNil(model.conversation.connection, "The Family's cancelled read is not a failure of Personal's chat")
        ChatRetryProtocol.allowRecovery(fixture.host)
        try await until("Personal is shown") { model.messages.contains { $0.text == "Personal reply" } && !model.isThinking && !model.isLoadingHistory }
        XCTAssertNil(model.connection)
        XCTAssertNil(model.conversation.connection)
    }

    func testAGroupRemovalPreventsAStagedDownloadFromRecreatingItsCache() async throws {
        let fixture = ChatFixture(self, scenario: .familySendRetry)
        let model = fixture.model
        model.switchContext(to: family)
        try await until("the Group grant is known") {
            model.mainChatSync.ready && model.mainChatSync.inventory.contains(where: { $0.ownerId == family })
        }
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: root) }
        let staged = root.appendingPathComponent("staged")
        try Data([1]).write(to: staged)
        let access = try model.deliveredFileAccess("in-flight")
        let destination = InstantClient.downloadLocation(in: access.folder, fileId: "in-flight", name: "file")
        model.dropGroupCache(family)
        do {
            try await access.publish(staged, destination)
            XCTFail("A download from the ended grant must be discarded")
        } catch is CancellationError { }
        XCTAssertFalse(FileManager.default.fileExists(atPath: destination.path))
    }

    func testOutgoingRowExistsBeforeDevicePreparationAndRestoresWithoutPosting() async throws {
        let fixture = ChatFixture(self, scenario: .registrationHeld)
        XCTAssertTrue(fixture.model.send("Captured before registration"))
        let local = try XCTUnwrap(fixture.model.messages.last)
        XCTAssertEqual(local.text, "Captured before registration")
        XCTAssertNil(local.sequence)
        XCTAssertTrue(local.delivery?.phase == .preparing || local.delivery?.phase == .sending)
        try await until("registration waiting") { ChatRetryProtocol.state(fixture.host).registrations > 0 }
        XCTAssertTrue(ChatRetryProtocol.state(fixture.host).posts.isEmpty)
        await fixture.model.drain()
        let reopened = fixture.reopen()
        ChatRetryProtocol.allowRecovery(fixture.host)
        await reopened.restoreConversation()
        XCTAssertTrue(ChatRetryProtocol.state(fixture.host).posts.isEmpty)
        let restored = try XCTUnwrap(reopened.messages.first { $0.delivery?.clientId == local.delivery?.clientId })
        XCTAssertEqual(restored.delivery?.phase, .failed)
        XCTAssertEqual(restored.delivery?.canRetry, true)
    }

    func testCommittedMessageKeepsInlineAdmissionRecoveryUntilSuccessfulReceipt() async throws {
        let fixture = ChatFixture(self, scenario: .committedSignalFailure)
        XCTAssertTrue(fixture.model.send("Signal recovery"))
        try await until("canonical persistence with failed admission") {
            fixture.model.messages.contains { $0.id == "new-user" && $0.delivery?.canRetry == true } && !fixture.model.hasSendingChatInput
        }
        XCTAssertEqual(fixture.model.messages.filter { $0.text == "Signal recovery" }.count, 1)
        let frozen = try XCTUnwrap(ChatRetryProtocol.state(fixture.host).posts.first)
        XCTAssertEqual(unsent(fixture.model).count, 1)
        ChatRetryProtocol.allowRecovery(fixture.host)
        fixture.model.handleQueuedMessage(try XCTUnwrap(frozen["clientMessageId"] as? String))
        try await until("admission receipt recovered") { unsent(fixture.model).isEmpty && !fixture.model.hasSendingChatInput }
        for request in ChatRetryProtocol.state(fixture.host).posts {
            XCTAssertEqual(NSDictionary(dictionary: request), NSDictionary(dictionary: frozen))
        }
        XCTAssertEqual(fixture.model.messages.filter { $0.id == "new-user" }.count, 1)
        XCTAssertNotEqual(fixture.model.messages.first { $0.id == "new-user" }?.delivery?.phase, .failed)
    }

    func testASendReusesTheHeldRegistrationAndRegistersOnlyWhenItCannot() async throws {
        let fixture = ChatFixture(self, scenario: .successAfterFailure)
        func send(_ text: String) async throws {
            let count = ChatRetryProtocol.state(fixture.host).posts.count
            XCTAssertTrue(fixture.model.send(text))
            try await until("\(text) posted") { ChatRetryProtocol.state(fixture.host).posts.count == count + 1 }
            try await settled(fixture.model)
        }
        try await send("First message")
        let held = try XCTUnwrap(fixture.model.heldDevice, "the first send holds its registration")
        XCTAssertEqual(held.deviceID, "device")
        let registered = ChatRetryProtocol.state(fixture.host).registrations

        try await send("Second message")
        XCTAssertEqual(ChatRetryProtocol.state(fixture.host).registrations, registered, "a send with a held registration makes no registration request")

        fixture.model.heldDevice = HeldDeviceRegistration(scope: held.scope, deviceID: "device", tools: held.tools + ["impo_search_contacts"])
        try await send("After a permission changed")
        XCTAssertEqual(ChatRetryProtocol.state(fixture.host).registrations, registered + 1, "changed capabilities register again")
        XCTAssertEqual(fixture.model.heldDevice?.tools, held.tools)

        fixture.model.heldDevice = HeldDeviceRegistration(scope: "http://other.local|clerk:bob", deviceID: "other-device", tools: held.tools)
        try await send("After another account")
        XCTAssertEqual(ChatRetryProtocol.state(fixture.host).registrations, registered + 2, "another account's registration is not reused")
        XCTAssertEqual(ChatRetryProtocol.state(fixture.host).posts.map { $0["deviceId"] as? String }, ["device", "device", "device", "device"])
    }

    private func until(_ what: String, _ condition: () -> Bool) async throws {
        for _ in 0..<1500 {
            if condition() { return }
            try await Task.sleep(for: .milliseconds(10))
        }
        XCTFail("Timed out: \(what)")
        throw CancellationError()
    }

    private func settled(_ model: AppModel) async throws {
        for _ in 0..<1500 {
            if !model.isThinking { return }
            try await Task.sleep(for: .milliseconds(10))
        }
        XCTFail("Chat did not settle")
    }
}

@MainActor
private final class ChatFixture {
    let host = "chat-" + UUID().uuidString.lowercased() + ".local"
    let suite = "chat-retry-" + UUID().uuidString
    let defaults: UserDefaults
    let session: URLSession
    let model: AppModel
    /// Every model that uses `session`; teardown drains each one before the session closes.
    private var models: [AppModel] = []
    init(_ test: XCTestCase, scenario: ChatRetryProtocol.Scenario) {
        defaults = UserDefaults(suiteName: suite)!
        defaults.set(true, forKey: "instant.live")
        defaults.set("http://\(host)", forKey: "instant.backend")
        let configuration = URLSessionConfiguration.ephemeral
        configuration.protocolClasses = [ChatRetryProtocol.self]
        session = URLSession(configuration: configuration)
        ChatRetryProtocol.prepare(host, scenario: scenario)
        model = AppModel(defaults: defaults, session: session, appliesLaunchServerOverrides: false)
        models = [model]
        test.addTeardownBlock { [self] in await close() }
    }
    /// The same account opened again, as after a relaunch.
    func reopen() -> AppModel {
        let reopened = AppModel(defaults: defaults, session: session, appliesLaunchServerOverrides: false)
        models.append(reopened)
        return reopened
    }
    private func close() async {
        // A held answer (familyReadInFlight) ends even when its test failed before releasing it.
        ChatRetryProtocol.allowRecovery(host)
        for model in models { await model.drain() }
        session.invalidateAndCancel()
        defaults.removePersistentDomain(forName: suite)
    }
}

private final class ChatRetryProtocol: URLProtocol, @unchecked Sendable {
    enum Scenario { case registrationHeld, committedSignalFailure, failedHistory, cancelledHistory, lostAcknowledgement, historyUnavailable, successAfterFailure, familySendRetry, familyReadInFlight, rejectedVoice, catchup, fileUnavailable }
    struct State {
        let scenario: Scenario; var posts: [[String:Any]] = []; var reads = 0; var recoveryAllowed = false; var registrations = 0
        /// The `Impo-Owner` of each post (nil is Personal) and the number of Family and Personal history reads.
        var postOwners: [String?] = []; var familyReads = 0; var personalReads = 0
        var catchupBefore: [Int] = []
        var familyReadCancelled = false, syncDisconnected = false
    }
    private final class Storage: @unchecked Sendable { let lock = NSLock(); var values: [String:State] = [:] }
    private static let storage = Storage()
    static func prepare(_ host: String, scenario: Scenario) { storage.lock.withLock { storage.values[host] = State(scenario: scenario) } }
    static func state(_ host: String) -> State { storage.lock.withLock { storage.values[host]! } }
    static func allowRecovery(_ host: String) { storage.lock.withLock { storage.values[host]!.recoveryAllowed = true } }
    static func disconnectSync(_ host: String) { storage.lock.withLock { storage.values[host]!.syncDisconnected = true } }
    override class func canInit(with request: URLRequest) -> Bool { request.url?.host?.hasPrefix("chat-") == true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    /// Set when the client cancels this request; a held answer is then never sent.
    private let stopLock = NSLock()
    private var stopped = false
    private var isStopped: Bool { stopLock.withLock { stopped } }
    override func stopLoading() {
        stopLock.withLock { stopped = true }
        if let url = request.url, let host = url.host, url.path == "/api/v1/conversation",
           request.value(forHTTPHeaderField: "Impo-Owner") != nil {
            Self.storage.lock.withLock { Self.storage.values[host]?.familyReadCancelled = true }
        }
    }
    override func startLoading() {
        let url = request.url!, host = url.host!, path = url.path
        let owner = request.value(forHTTPHeaderField: "Impo-Owner")
        let json: [String:Any]
        if path == "/api/v1/sync", Self.state(host).syncDisconnected {
            client?.urlProtocol(self, didFailWithError: URLError(.notConnectedToInternet)); return
        }
        if ["/api/v1/conversation/messages", "/api/v1/conversation/voice-messages", "/api/v1/family/main-chat/agent", "/api/v1/family/main-chat/voice-messages"].contains(path) {
            let payload = readBody(request)
            let current = Self.storage.lock.withLock {
                Self.storage.values[host]!.posts.append(payload); Self.storage.values[host]!.postOwners.append(owner)
                return Self.storage.values[host]!
            }
            if (current.scenario == .lostAcknowledgement && !current.recoveryAllowed) || (current.scenario == .familySendRetry && current.posts.count == 1) {
                client?.urlProtocol(self, didFailWithError: URLError(.networkConnectionLost)); return
            }
            if current.scenario == .committedSignalFailure && !current.recoveryAllowed {
                respond(url, ["error": ["code": "agent_unavailable", "message": "Workflow signal failed", "retryable": true]], status: 503)
                return
            }
            if current.scenario == .rejectedVoice && !current.recoveryAllowed {
                respond(url, ["error": ["code": "invalid_request", "message": "Invalid message ID or text length", "retryable": false]], status: 400)
                return
            }
            if current.scenario == .fileUnavailable, (payload["clientContext"] as? [String: Any])?["file"] != nil {
                respond(url, ["error": ["code": "drive_file_unavailable", "message": "This item is no longer in Files.", "retryable": false]], status: 404)
                return
            }
            json = path == "/api/v1/family/main-chat/voice-messages" ? ["messageId":"family-user", "sequence":1, "text":"family secret"]
                : current.scenario == .rejectedVoice ? ["messageId":"new-user", "submissionId":"new-submission", "text":"Voice transcript"]
                : current.scenario == .familySendRetry ? ["messageId":"family-user", "submissionId":"family-submission"]
                : ["messageId":"new-user", "submissionId":"new-submission"]
        } else if path.hasSuffix("/stream") {
            let reply = owner == nil ? "new-assistant" : "family-assistant"
            let chunks = ["{\"type\":\"start\",\"messageId\":\"\(reply)\"}",
                          #"{"type":"data-instant-submission","data":{"schemaVersion":1,"submissionId":"run","status":"completed"}}"#,
                          #"{"type":"finish"}"#, "[DONE]"]
            let data = Data(chunks.map { "data: \($0)\n\n" }.joined().utf8)
            client?.urlProtocol(self, didReceive: HTTPURLResponse(url: url, statusCode: 200, httpVersion: nil,
                headerFields: ["Content-Type": "text/event-stream", "x-vercel-ai-ui-message-stream": "v1"])!, cacheStoragePolicy: .notAllowed)
            client?.urlProtocol(self, didLoad: data)
            client?.urlProtocolDidFinishLoading(self)
            return
        } else if path == "/api/v1/conversation", Self.state(host).scenario == .familyReadInFlight, owner != nil {
            Self.storage.lock.withLock { Self.storage.values[host]!.familyReads += 1 }
            return
        } else if path == "/api/v1/sync", Self.state(host).scenario == .familyReadInFlight {
            let first = Self.storage.lock.withLock {
                Self.storage.values[host]!.reads += 1
                if Self.storage.values[host]!.reads == 1 { return true }
                Self.storage.values[host]!.personalReads += 1
                return false
            }
            let payload = MainChatSyncFixture.page(request, personal: Self.history(owner: nil, sent: false),
                group: Self.catchupHistory(100...100, hasMore: true), groupGap: ["afterSequence": 0, "beforeSequence": 100])
            if first { respond(url, payload); return }
            DispatchQueue.global().async { [self] in
                let deadline = Date().addingTimeInterval(15)
                while !isStopped, !Self.state(host).recoveryAllowed, Date() < deadline { usleep(10_000) }
                guard Self.state(host).recoveryAllowed, !isStopped else { return }
                respond(url, MainChatSyncFixture.page(request, personal: Self.history(owner: nil, sent: false),
                    group: Self.catchupHistory(100...100, hasMore: true)))
            }
            return
        } else if path == "/api/v1/sync", Self.state(host).scenario == .familySendRetry {
            let current = Self.storage.lock.withLock {
                Self.storage.values[host]!.familyReads += 1
                return Self.storage.values[host]!
            }
            json = MainChatSyncFixture.page(request, personal: Self.history(owner: nil, sent: false),
                group: Self.history(owner: MainChatSyncFixture.group, sent: current.posts.count >= 2))
        } else if path == "/api/v1/sync", Self.state(host).scenario == .catchup {
            Self.storage.lock.withLock { Self.storage.values[host]!.reads += 1 }
            json = MainChatSyncFixture.page(request, personal: Self.catchupHistory(451...500, hasMore: true),
                                            gap: ["afterSequence": 380, "beforeSequence": 451])
        } else if path == "/api/v1/conversation", Self.state(host).scenario == .catchup {
            let query = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems ?? []
            let before = query.first { $0.name == "beforeSequence" }?.value.flatMap { Int($0) }
            let current = Self.storage.lock.withLock {
                Self.storage.values[host]!.reads += 1
                Self.storage.values[host]!.catchupBefore.append(before ?? 0)
                return Self.storage.values[host]!
            }
            guard query.first(where: { $0.name == "limit" })?.value == "50" else {
                respond(url, [:], status: 400)
                return
            }
            switch before {
            case 451 where current.reads == 2:
                respond(url, ["error": ["code": "history_unavailable", "message": "Retry history", "retryable": true]], status: 503)
                return
            case 451: json = Self.catchupHistory(401...450, hasMore: true)
            case 401:
                DispatchQueue.global().async { [self] in
                    let deadline = Date().addingTimeInterval(15)
                    while !isStopped, !Self.state(host).recoveryAllowed, Date() < deadline { usleep(10_000) }
                    if !isStopped, Self.state(host).recoveryAllowed { respond(url, Self.catchupHistory(380...400, hasMore: false)) }
                }
                return
            default:
                respond(url, [:], status: 400)
                return
            }
        } else if path == "/api/v1/sync" || path == "/api/v1/conversation" {
            let current = Self.storage.lock.withLock { Self.storage.values[host]!.reads += 1; return Self.storage.values[host]! }
            if current.scenario == .historyUnavailable && !current.recoveryAllowed {
                client?.urlProtocol(self, didFailWithError: URLError(.notConnectedToInternet)); return
            }
            let succeeded = current.scenario == .fileUnavailable ? current.posts.count > 1
                : current.scenario == .successAfterFailure || current.scenario == .historyUnavailable || !current.posts.isEmpty
            let cancelled = current.scenario == .cancelledHistory && current.posts.isEmpty
            func message(_ id: String, _ role: String, _ sequence: Int, _ text: String, _ status: String) -> [String:Any] {
                ["id":id,"role":role,"sequence":sequence,"text":text,"status":status,"createdAt":"2026-09-29T01:00:00Z"]
            }
            var messages = [message("original-user","user",1,"看看我的日历","completed"),message("original-assistant","assistant",2,"",cancelled ? "cancelled" : "failed")]
            if succeeded {
                var user = message("new-user", "user", 3, current.scenario == .committedSignalFailure ? "Signal recovery" : "看看我的日历", "completed")
                if current.scenario == .committedSignalFailure { user["clientMessageId"] = current.posts.first?["clientMessageId"] }
                messages += [user, message("new-assistant","assistant",4,"今天没有日历安排。","completed")]
            }
            let history: [String: Any] = ["conversationId":"conversation","messages":messages,"activeSubmissions":[],"hasMore":false,
                                          "nextAfterSequence":succeeded ? 4 : 2]
            json = path == "/api/v1/sync" ? MainChatSyncFixture.page(request, personal: history) : history
        } else if path == "/api/v1/devices/register" {
            Self.storage.lock.withLock { Self.storage.values[host]!.registrations += 1 }
            if Self.state(host).scenario == .registrationHeld && !Self.state(host).recoveryAllowed {
                DispatchQueue.global().async { [self] in
                    let deadline = Date().addingTimeInterval(10)
                    while !isStopped, !Self.state(host).recoveryAllowed, Date() < deadline { usleep(10_000) }
                    if !isStopped, Self.state(host).recoveryAllowed { respond(url, ["deviceId": "device"]) }
                }
                return
            }
            json = ["deviceId":"device"]
        }
        else if path.contains("tool-invocations") { json = ["invocations":[]] }
        else if path == "/api/v1/connectors" { json = ["connectors":[]] }
        else { client?.urlProtocol(self, didFailWithError: URLError(.unsupportedURL)); return }
        respond(url, json)
    }
    static func catchupHistory(_ sequences: ClosedRange<Int>, hasMore: Bool) -> [String: Any] {
        let messages: [[String: Any]] = sequences.map {
            ["id": "catchup-\($0)", "role": "user", "sequence": $0, "text": "Message \($0)",
             "status": "completed", "createdAt": "2026-11-13T01:00:00Z"]
        }
        return ["conversationId": "catchup", "messages": messages, "activeSubmissions": [], "hasMore": hasMore,
                "nextAfterSequence": sequences.upperBound, "nextBeforeSequence": sequences.lowerBound]
    }

    private func respond(_ url: URL, _ json: [String:Any], status: Int = 200) {
        client?.urlProtocol(self, didReceive: HTTPURLResponse(url: url, statusCode: status, httpVersion: nil, headerFields: ["Content-Type":"application/json"])!, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: try! JSONSerialization.data(withJSONObject: json))
        client?.urlProtocolDidFinishLoading(self)
    }
    /// Personal's conversation, or the Family's (empty until a send arrived).
    private static func history(owner: String?, sent: Bool) -> [String:Any] {
        func message(_ id: String, _ role: String, _ sequence: Int, _ text: String) -> [String:Any] {
            ["id":id,"role":role,"sequence":sequence,"text":text,"status":"completed","createdAt":"2026-11-13T01:00:00Z"]
        }
        let messages = owner == nil ? [message("personal-user","user",1,"Personal note"), message("personal-assistant","assistant",2,"Personal reply")]
            : sent ? [message("family-user","user",1,"family secret"), message("family-assistant","assistant",2,"Family reply")] : []
        return ["conversationId": owner == nil ? "personal-conversation" : "family-conversation", "messages":messages,
                "activeSubmissions":[], "hasMore":false, "nextAfterSequence":messages.count]
    }
    private func readBody(_ request: URLRequest) -> [String:Any] {
        var data = request.httpBody ?? Data()
        if data.isEmpty, let stream = request.httpBodyStream {
            stream.open(); defer { stream.close() }
            var buffer = [UInt8](repeating:0,count:4096)
            while true { let n = stream.read(&buffer,maxLength:buffer.count); if n <= 0 { break }; data.append(contentsOf:buffer.prefix(n)) }
        }
        return (try? JSONSerialization.jsonObject(with:data)) as? [String:Any] ?? [:]
    }
}

@MainActor
private final class ReplyRowHost {
    private let window: UIWindow
    private let previous: UIWindow?
    let model: AppModel
    private let tasks = ConversationsModel()
    private lazy var thread = ConversationThreadModel(taskId: "task", title: "Task", backend: .demo(tasks))
    private let listening = ListeningModel(storageRoot: FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString),
                                           observeAudio: false, observeNetwork: false)

    init() throws {
        let scene = try XCTUnwrap(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        previous = scene.windows.first { $0.isKeyWindow }
        model = AppModel(defaults: try XCTUnwrap(UserDefaults(suiteName: "reply-row-\(UUID().uuidString)")))
        window = UIWindow(windowScene: scene)
        window.frame = CGRect(x: 0, y: 0, width: 390, height: 844)
        window.windowLevel = .alert + 1
    }

    func height(_ message: ChatMessage, family: Bool) async throws -> CGFloat {
        try await height(ChatMessageRow(message: message, timeLabel: nil, linksActive: false, familyChat: family, question: nil,
                                        onReply: { _, _ in }, delete: nil, onCall: { _ in }))
    }

    func taskHeight(_ message: ChatMessage) async throws -> CGFloat {
        try await height(TaskMessageRow(thread: thread, message: message, timeLabel: nil, gadgetName: nil, linksActive: false,
                                        onTranscript: { _ in }, onQuote: { _ in }))
    }

    func height(_ view: some View) async throws -> CGFloat {
        let controller = UIHostingController(rootView: view.environment(model).environment(tasks).environment(listening))
        window.rootViewController = controller
        window.makeKeyAndVisible()
        var height: CGFloat = -1
        for _ in 0..<100 {
            window.layoutIfNeeded()
            let next = controller.sizeThatFits(in: CGSize(width: 390, height: 10_000)).height
            if next > 0, next == height { return next }
            height = next
            try await Task.sleep(for: .milliseconds(20))
        }
        XCTFail("The row did not settle")
        return height
    }

    func close() {
        model.debugMode = false
        window.isHidden = true
        window.rootViewController = nil
        previous?.makeKey()
    }
}
