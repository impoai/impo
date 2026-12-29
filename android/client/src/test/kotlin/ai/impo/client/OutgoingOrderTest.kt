package ai.impo.client

import org.junit.Assert.*
import org.junit.Test

/** The list's rows are the Timeline's entries, one to one (contracts/timeline.md). The order is the reducer's. */
class OutgoingOrderTest {
    private fun message(id: String, role: String, sequence: Int, text: String = id, status: String = "completed", clientId: String? = null) =
        ConversationMessage(id, role, sequence, text, status, "2026-12-08T00:00:0${sequence}Z", clientMessageId = clientId)
    private fun outgoing(clientId: String, phase: String = "sending", run: String? = null, serverId: String? = run?.let { "u-$clientId" }) =
        OutgoingMessage(OutgoingDelivery("alice/main", clientId, "Hi", phase = phase, attempt = 1, receiptKey = run, serverMessageId = serverId), "2026-12-08T00:01:00Z")
    private fun keys(rows: List<ConversationRow>) = rows.map { it.key }

    @Test fun anAskIsOneRowFromTheTapAndItsReplyOneRowFromTheReceipt() {
        val timeline = ChatTimeline<OutgoingMessage>()
        timeline.rows(listOf(TimelineRow(message("old", "assistant", 2))))
        val tapped = outgoing("c1")
        timeline.send(tapped.timelineSend(emptyList()))
        var rows = conversationRows(timeline.entries)
        assertEquals("no reply row before the receipt", listOf("old", "c1"), keys(rows))
        assertEquals(tapped, rows.last().outgoing)
        assertEquals(localConversationMessage(tapped), rows.last().message)
        assertEquals("the time label is the tap's", tapped.createdAt, rows.last().shownAt)
        assertNull(rows.last().sequence)
        assertFalse(rows.any { it.open || it.placeholder })

        val accepted = outgoing("c1", phase = "accepted", run = "run")
        timeline.runs(listOf("run"))
        timeline.send(accepted.timelineSend(listOf("run")))
        rows = conversationRows(timeline.entries)
        assertEquals("the receipt adds the reply's row", listOf("old", "c1", "reply:c1"), keys(rows))
        assertTrue("it is the activity line alone", rows.last().placeholder)
        assertTrue(rows.last().open)
        assertEquals("assistant", rows.last().message.role)

        timeline.rows(listOf(TimelineRow(message("u-c1", "user", 3, "Hi", clientId = "c1")),
            TimelineRow(message("answer", "assistant", 4, "Hel", status = "streaming"), submissionId = "run")))
        rows = conversationRows(timeline.entries)
        assertEquals("the server copies fill the same rows", listOf("old", "c1", "reply:c1"), keys(rows))
        assertEquals("u-c1", rows[1].message.id)
        assertEquals(3, rows[1].sequence)
        assertEquals(accepted, rows[1].outgoing)
        assertEquals("the label does not change when the server copy comes", tapped.createdAt, rows[1].shownAt)
        assertEquals("answer", rows[2].message.id)
        assertEquals(4, rows[2].sequence)
        assertFalse(rows[2].placeholder)
        assertTrue("the activity line is the open reply's footer", rows[2].open)

        timeline.delivered("c1")
        timeline.rows(listOf(TimelineRow(message("answer", "assistant", 4, "Hello."))))
        timeline.runs(emptyList())
        timeline.settle()
        rows = conversationRows(timeline.entries)
        assertEquals(listOf("old", "c1", "reply:c1"), keys(rows))
        assertNull("the saved input leaves the row when the server copy has all of it", rows[1].outgoing)
        assertEquals("Hello.", rows[2].message.text)
        assertFalse(rows[2].open)
    }

    @Test fun onlyTheNewestOpenReplyDrawsTheActivityLine() {
        val active = listOf("run1", "run2")
        val timeline = ChatTimeline<OutgoingMessage>()
        timeline.runs(active)
        timeline.send(outgoing("c1", phase = "accepted", run = "run1").timelineSend(active))
        timeline.rows(listOf(TimelineRow(message("u-c1", "user", 1, "Hi", clientId = "c1")),
            TimelineRow(message("a1", "assistant", 2, "Working", status = "streaming"), submissionId = "run1")))
        timeline.send(outgoing("c2", phase = "accepted", run = "run2").timelineSend(active))
        val rows = conversationRows(timeline.entries)
        assertEquals("a message sent during a reply goes under it", listOf("c1", "reply:c1", "c2", "reply:c2"), keys(rows))
        assertEquals(listOf("reply:c2"), rows.filter { it.open }.map { it.key })
        assertEquals(listOf("run1", "run2"), rows.filter { it.message.role == "assistant" }.map { it.submissionId })
        assertFalse("the older reply keeps its text", rows[1].placeholder)
        assertEquals("Working", rows[1].message.text)
        assertTrue(rows[3].placeholder)
    }

    @Test fun aFailedSendIsItsOwnRowAndNothingElse() {
        val timeline = ChatTimeline<OutgoingMessage>()
        timeline.rows(listOf(TimelineRow(message("old", "assistant", 2))))
        val failed = outgoing("c1", phase = "failed")
        timeline.send(outgoing("c1").timelineSend(emptyList()))
        timeline.send(failed.timelineSend(emptyList()))
        val rows = conversationRows(timeline.entries)
        assertEquals(listOf("old", "c1"), keys(rows))
        assertEquals(OutgoingDelivery.Presentation.Failed, rows.last().outgoing?.delivery?.presentation)
        assertFalse(rows.any { it.open || it.placeholder })
    }

    @Test fun aSendAnotherModelOwnsTakesItsMessagesRowOrTheLastPlace() {
        val timeline = ChatTimeline<OutgoingMessage>()
        timeline.rows(listOf(TimelineRow(message("old", "assistant", 2))))
        val asked = outgoing("p1")
        var rows = conversationRows(timeline.entries, asked)
        assertEquals("before the server has it, it is the last row", listOf("old", "p1"), keys(rows))
        assertEquals(asked, rows.last().outgoing)
        assertEquals(localConversationMessage(asked), rows.last().message)
        assertEquals(listOf("old"), keys(conversationRows(timeline.entries)))

        timeline.rows(listOf(TimelineRow(message("saved", "user", 3, "Hi", clientId = "p1"))))
        rows = conversationRows(timeline.entries, asked)
        assertEquals("the server copy comes under the same key, so the row is not made again", listOf("old", "p1"), keys(rows))
        assertEquals("saved", rows.last().message.id)
        assertEquals(asked, rows.last().outgoing)

        val byReceipt = ChatTimeline<OutgoingMessage>()
        byReceipt.rows(listOf(TimelineRow(message("saved", "user", 3, "Hi"))))
        val accepted = outgoing("p1", phase = "accepted", serverId = "saved")
        rows = conversationRows(byReceipt.entries, accepted)
        assertEquals("a copy without the client id is matched by the receipt's message id", listOf("saved"), keys(rows))
        assertEquals(accepted, rows.single().outgoing)
    }

    @Test fun aPartialHistoryEchoUsesTheSameAttachmentGroupWithoutDuplicates() {
        val photo = DeliveredFile("photo", "photo.jpg", "image/jpeg", 32)
        val pdf = DeliveredFile("pdf", "form.pdf", "application/pdf", 64)
        val local = outgoing("c1", phase = "accepted").copy(files = listOf(photo, pdf))
        val echoed = message("sent", "user", 2, clientId = "c1").copy(parts = listOf(photo.part(), photo.part()))
        val timeline = ChatTimeline<OutgoingMessage>()
        timeline.send(local.timelineSend(emptyList()))
        timeline.rows(listOf(TimelineRow(echoed)))
        val row = conversationRows(timeline.entries).single()
        assertEquals("c1", row.key)
        assertEquals("sent", row.message.id)
        assertEquals(listOf(photo, pdf), conversationFiles(row.message, row.outgoing))
        val complete = echoed.copy(parts = echoed.parts + pdf.part())
        assertEquals(listOf(photo, pdf), conversationFiles(complete, null))
    }
}
