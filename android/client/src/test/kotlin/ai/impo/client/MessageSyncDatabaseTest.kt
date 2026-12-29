package ai.impo.client

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.sql.Connection
import java.sql.DriverManager
import java.sql.PreparedStatement

/** The store's SQL on a real SQLite engine: the JDBC driver the tests carry. */
class JdbcSqlDriver(url: String = "jdbc:sqlite::memory:") : SqlDriver {
    private val connection: Connection = DriverManager.getConnection(url)
    override fun execute(sql: String, args: List<Any?>) { connection.prepareStatement(sql).use { bind(it, args); it.execute() } }
    override fun <T> query(sql: String, args: List<Any?>, read: (SqlRow) -> T): List<T> = connection.prepareStatement(sql).use { statement ->
        bind(statement, args)
        statement.executeQuery().use { result ->
            val row = object : SqlRow {
                override fun text(column: Int): String? = result.getString(column + 1)
                override fun long(column: Int): Long = result.getLong(column + 1)
                override fun isNull(column: Int): Boolean = result.getObject(column + 1) == null
            }
            val rows = mutableListOf<T>()
            while (result.next()) rows += read(row)
            rows
        }
    }
    override fun begin() { connection.autoCommit = false }
    override fun commit() { connection.commit(); connection.autoCommit = true }
    override fun rollback() { connection.rollback(); connection.autoCommit = true }
    override fun close() = connection.close()
    private fun bind(statement: PreparedStatement, args: List<Any?>) = args.forEachIndexed { index, value ->
        when (value) {
            null -> statement.setObject(index + 1, null)
            is Int -> statement.setLong(index + 1, value.toLong())
            is Long -> statement.setLong(index + 1, value)
            is String -> statement.setString(index + 1, value)
            else -> error("Unsupported argument")
        }
    }
}

fun syncRow(sequence: Int, text: String = "Message $sequence", role: String = "assistant", status: String = "completed", id: String = "m$sequence",
            fileId: String? = null, body: String? = null, retryable: Boolean? = null, createdAt: String = "2026-12-08T10:00:00Z"): JsonObject = buildJsonObject {
    put("id", id); put("role", role); put("sequence", sequence); put("text", text); put("status", status); put("createdAt", createdAt)
    if (fileId != null) put("parts", buildJsonArray { add(DeliveredFile(fileId, "photo.jpg", "image/jpeg", 10).part()) })
    if (body != null) put("body", body)
    if (retryable != null) put("retryable", retryable)
}

const val PERSONAL_OWNER = "personal-owner"
const val GROUP_OWNER = "group-owner"

fun personalSpace(conversation: String = "conversation-p") = SyncSpace(PERSONAL_OWNER, "personal", conversationId = conversation)
fun groupSpace(membership: String = "membership-1", conversation: String = "conversation-g") =
    SyncSpace(GROUP_OWNER, "family", name = "Family", role = "member", membershipId = membership, conversationId = conversation)

class MessageSyncDatabaseTest {
    private val database = MessageSyncDatabase(JdbcSqlDriver())

    @After fun close() = database.close()

    private fun page(version: Long, vararg changes: SpaceChanges, spaces: List<SyncSpace> = listOf(personalSpace(), groupSpace()), cursor: String? = null) =
        MessageSyncPage(version, cursor, spaces, changes.toList())

    @Test fun theInventoryRetainsTheNewestUnreadPositionWithoutAnyHistoryRows() {
        val group = groupSpace().copy(lastReadSequence = 6, unreadCount = 3, newestUnreadSequence = 77)
        database.apply(page(7, spaces = listOf(personalSpace(), group)))
        assertEquals(group, database.inventory().last())
        assertTrue(database.history(GROUP_OWNER).messages.isEmpty())
        val read = group.copy(lastReadSequence = 77, unreadCount = 0, newestUnreadSequence = 0)
        database.apply(page(8, spaces = listOf(personalSpace(), read)))
        assertEquals(listOf(personalSpace(), read), database.inventory())
    }

    @Test fun aBootstrapStoresTheNewestWindowWithItsGapAndAdvancesOnlyOnTheLastPage() {
        database.apply(page(7, SpaceChanges(PERSONAL_OWNER, "conversation-p", (130 downTo 121).map { syncRow(it) }, gap = SyncGap(0, 121)), cursor = "next"))
        assertEquals("a continuation keeps the old version", MessageSyncDatabase.Checkpoint(0, "next", false), database.checkpoint())
        database.apply(page(7, SpaceChanges(GROUP_OWNER, "conversation-g", listOf(syncRow(4, role = "user")))))
        assertEquals(MessageSyncDatabase.Checkpoint(7, null, true), database.checkpoint())
        val history = database.history(PERSONAL_OWNER)
        assertEquals("ascending, newest window", (121..130).toList(), history.messages.map { it.sequence })
        assertEquals(listOf(SyncGap(0, 121)), history.gaps)
        assertTrue("the gap means older history exists", history.hasOlder)
        assertEquals(listOf(PERSONAL_OWNER, GROUP_OWNER), database.inventory().map { it.ownerId })
        assertEquals(listOf(4), database.history(GROUP_OWNER).messages.map { it.sequence })
    }

    @Test fun aTombstoneRemovesTheRowAndNothingBringsItBack() {
        database.apply(page(1, SpaceChanges(PERSONAL_OWNER, "conversation-p", listOf(syncRow(2, fileId = "file-2"), syncRow(1)))))
        database.apply(page(2, SpaceChanges(PERSONAL_OWNER, "conversation-p", deleted = listOf(SyncTombstone("m2", 2)))))
        assertEquals(listOf(1), database.history(PERSONAL_OWNER).messages.map { it.sequence })
        assertEquals(setOf("m2"), database.deletedMessages(PERSONAL_OWNER))
        assertEquals("its downloaded file is purged", listOf(MessageSyncDatabase.FilePurge("", "file-2")), database.pendingFilePurges())
        database.apply(page(3, SpaceChanges(PERSONAL_OWNER, "conversation-p", listOf(syncRow(2, fileId = "file-2")))))
        database.fill(SyncGap(0, 3), SyncedHistoryPage("conversation-p", listOf(syncRow(2))), PERSONAL_OWNER, null)
        assertEquals("a late upsert or history read does not restore it", listOf(1), database.history(PERSONAL_OWNER).messages.map { it.sequence })
    }

    @Test fun aSpaceLeftOrRejoinedLosesItsOldWindow() {
        database.apply(page(1, SpaceChanges(GROUP_OWNER, "conversation-g", listOf(syncRow(9)), gap = SyncGap(0, 9))))
        database.apply(page(2, spaces = listOf(personalSpace(), groupSpace(membership = "membership-2"))))
        assertTrue("a new membership starts from nothing", database.history(GROUP_OWNER).messages.isEmpty())
        assertTrue(database.history(GROUP_OWNER).gaps.isEmpty())
        database.apply(page(3, SpaceChanges(GROUP_OWNER, "conversation-g", listOf(syncRow(10))), spaces = listOf(personalSpace(), groupSpace(membership = "membership-2"))))
        database.apply(page(4, spaces = listOf(personalSpace())))
        assertEquals(listOf(PERSONAL_OWNER), database.inventory().map { it.ownerId })
        assertTrue("a space no longer listed leaves with its rows", database.history(GROUP_OWNER).messages.isEmpty())
        assertTrue("and its downloads", MessageSyncDatabase.FilePurge(GROUP_OWNER, "") in database.pendingFilePurges())
        assertFalse(database.permitsDeliveredFile(GROUP_OWNER, "any-file"))
    }

    @Test fun anUnavailableBodyKeepsTheStoredTextAndIsReadAgain() {
        database.apply(page(1, SpaceChanges(PERSONAL_OWNER, "conversation-p", listOf(syncRow(5, text = "Kept answer", fileId = "file-5")))))
        database.apply(page(2, SpaceChanges(PERSONAL_OWNER, "conversation-p", listOf(syncRow(5, text = "", body = "unavailable", retryable = true)))))
        val kept = database.history(PERSONAL_OWNER).messages.single()
        assertEquals("Kept answer", kept.text)
        assertEquals("the file reference stays", listOf("file-5"), kept.files.map { it.fileId })
        val retry = database.nextBodyRetry(PERSONAL_OWNER)
        assertEquals(5, retry?.sequence)
        assertFalse("a failed read waits longer", database.applyBodyRetry(retry!!, null, personalSpace(), nowSeconds = 100))
        assertEquals(102L, database.nextBodyRetry(PERSONAL_OWNER)?.due)
        val again = database.nextBodyRetry(PERSONAL_OWNER)!!
        assertTrue(database.applyBodyRetry(again, SyncedHistoryPage("conversation-p", listOf(syncRow(5, text = "Read again"))), personalSpace(), nowSeconds = 103))
        assertEquals("Read again", database.history(PERSONAL_OWNER).messages.single().text)
        assertNull("nothing left to retry", database.nextBodyRetry(PERSONAL_OWNER))
    }

    @Test fun aForwardPageAtTheUnreadPositionKeepsBothUncoveredRanges() {
        val gap = SyncGap(0, 451)
        database.apply(page(1, SpaceChanges(GROUP_OWNER, "conversation-g", (500 downTo 451).map { syncRow(it) }, gap = gap)))
        val forward = SyncedHistoryPage("conversation-g", (81..130).map { syncRow(it) }, hasMore = true, nextAfterSequence = 130)
        database.fill(gap, forward, GROUP_OWNER, "old-membership", after = 80)
        assertEquals(listOf(gap), database.history(GROUP_OWNER).gaps)
        database.fill(gap, forward, GROUP_OWNER, "membership-1", after = 80)
        val shown = database.history(GROUP_OWNER, from = 81)
        assertEquals((81..130) + (451..500), shown.messages.map { it.sequence })
        assertEquals(listOf(SyncGap(0, 81), SyncGap(130, 451)), shown.gaps)
        database.fill(gap, forward, GROUP_OWNER, "membership-1", after = 80)
        assertEquals(shown.gaps, database.history(GROUP_OWNER).gaps)
    }

    @Test fun aLocalUnreadWindowKeepsTheLatestPageAndDoesNotWriteAGap() {
        database.apply(page(1, SpaceChanges(GROUP_OWNER, "conversation-g", (500 downTo 1).map { syncRow(it) })))
        val omitted = database.omittedHistory(GROUP_OWNER, after = 80, before = 451)
        val shown = database.history(GROUP_OWNER, from = 81, omitted = omitted)
        assertEquals((81..130) + (451..500), shown.messages.map { it.sequence })
        assertEquals(listOf(SyncGap(130, 451)), shown.gaps)
        assertTrue(database.history(GROUP_OWNER).gaps.isEmpty())
        assertNull(database.omittedHistory(GROUP_OWNER, after = 400, before = 451))
    }

    @Test fun fillingAGapKeepsWhatIsStillMissingAndChecksTheConversation() {
        database.apply(page(1, SpaceChanges(PERSONAL_OWNER, "conversation-p", (200 downTo 151).map { syncRow(it) }, gap = SyncGap(0, 151))))
        database.fill(SyncGap(0, 151), SyncedHistoryPage("other-conversation", listOf(syncRow(150))), PERSONAL_OWNER, null)
        assertEquals("another conversation's page is refused", listOf(SyncGap(0, 151)), database.history(PERSONAL_OWNER).gaps)
        database.fill(SyncGap(0, 151), SyncedHistoryPage("conversation-p", (101..150).map { syncRow(it) }, hasMore = true, nextBeforeSequence = 101), PERSONAL_OWNER, null)
        assertEquals(listOf(SyncGap(0, 101)), database.history(PERSONAL_OWNER).gaps)
        assertEquals(101, database.history(PERSONAL_OWNER, from = 101).messages.first().sequence)
        database.fill(SyncGap(0, 101), SyncedHistoryPage("conversation-p", (1..100).map { syncRow(it) }), PERSONAL_OWNER, null)
        val whole = database.history(PERSONAL_OWNER, from = 1)
        assertTrue(whole.gaps.isEmpty())
        assertEquals((1..200).toList(), whole.messages.map { it.sequence })
        assertFalse(database.history(PERSONAL_OWNER, before = 2).hasOlder)
    }

    @Test fun manyGapsShowOneMarkerEachAndFillingOneKeepsTheOthers() {
        database.apply(page(1, SpaceChanges(PERSONAL_OWNER, "conversation-p", listOf(syncRow(50)), gap = SyncGap(20, 50))))
        database.apply(page(2, SpaceChanges(PERSONAL_OWNER, "conversation-p", listOf(syncRow(120)), gap = SyncGap(80, 120))))
        assertEquals(listOf(SyncGap(20, 50), SyncGap(80, 120)), database.history(PERSONAL_OWNER).gaps)
        database.fill(SyncGap(80, 120), SyncedHistoryPage("conversation-p", (81..119).map { syncRow(it) }), PERSONAL_OWNER, null)
        assertEquals(listOf(SyncGap(20, 50)), database.history(PERSONAL_OWNER).gaps)
    }

    @Test fun theOlderCacheImportsBelowWhatSyncCoversAndSyncReplacesItsWindow() {
        database.importHistory(PERSONAL_OWNER, "conversation-p", (1..30).map { syncRow(it, text = "cached $it") }, gap = null, complete = true)
        assertTrue(database.imported(PERSONAL_OWNER, "conversation-p"))
        assertEquals(30, database.history(PERSONAL_OWNER).messages.size)
        database.apply(page(5, SpaceChanges(PERSONAL_OWNER, "conversation-p", (40 downTo 21).map { syncRow(it) }, gap = SyncGap(0, 21))))
        val rows = database.history(PERSONAL_OWNER, from = 1).messages
        assertEquals("server rows replace imported ones in the window", "Message 25", rows.first { it.sequence == 25 }.text)
        assertEquals("imported rows below stay", "cached 3", rows.first { it.sequence == 3 }.text)
    }

    @Test fun thePreviewIsTheNewestFinishedRowWithSomethingToShow() {
        database.apply(page(1, SpaceChanges(PERSONAL_OWNER, "conversation-p", listOf(
            syncRow(3, text = "", status = "streaming"), syncRow(2, text = "**Done** here"), syncRow(1, role = "user")))))
        val preview = database.preview(PERSONAL_OWNER) { localLastMessage(it, PERSONAL_OWNER, PERSONAL_OWNER, "Impo", "Ada", "System") }
        assertEquals("Done here", preview?.text)
        assertEquals("agent", preview?.sender?.kind)
        assertEquals(2, preview?.seq)
    }

    @Test fun authorsChangeOnlyInTheCurrentMembership() {
        database.apply(page(1, SpaceChanges(GROUP_OWNER, "conversation-g", listOf(syncRow(3, role = "user")))))
        val renamed = MainChatAuthorsPage("conversation-g", listOf(MainChatAuthor("m3", 3, MessageAuthor("Bea", self = false, kind = "member", userId = "u-bea"))))
        assertFalse("another membership changes nothing", database.updateAuthors(renamed, GROUP_OWNER, "membership-9"))
        assertTrue(database.updateAuthors(renamed, GROUP_OWNER, "membership-1"))
        assertEquals("Bea", database.history(GROUP_OWNER).messages.single().author?.name)
    }
}
