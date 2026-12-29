package ai.impo.ui

import ai.impo.AppLocale
import ai.impo.TestAppCatalog
import ai.impo.client.ApiException
import ai.impo.client.DriveFilter
import ai.impo.client.DriveFolderStep
import ai.impo.client.DriveItem
import ai.impo.client.DriveVersion
import ai.impo.client.DriveWriting
import ai.impo.client.MessageAuthor
import java.io.IOException
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule

class DriveTextTest {
    @get:Rule val translations: TestRule = TestAppCatalog()

    private val justNow = "Just now"
    private val wang = MessageAuthor("Wang", self = false, kind = "member", userId = "u-wang")
    private val me = MessageAuthor("Alice", self = true, kind = "member", userId = "u-alice")
    private val former = MessageAuthor("Former member", self = false, kind = "member", userId = null)
    private fun version(number: Int, author: MessageAuthor? = wang, impo: Boolean = false, requestedBy: MessageAuthor? = null, restored: String? = null) =
        DriveVersion("v$number", number, if (number > 1) "v${number - 1}" else null, restored, "upload_v$number", "Plan.md", "text/markdown", 10,
            author = author, impo = impo, requestedBy = requestedBy, createdAt = "2026-12-08T12:00:00Z")
    private fun file(by: MessageAuthor?, versions: Int = 1, updated: String = "2026-12-08T12:00:00Z") = DriveItem("i", kind = "file", name = "Plan.md",
        createdBy = by, createdAt = updated, updatedAt = updated, currentVersion = version(versions), versionCount = versions)
    private val chatFiles = DriveItem("c", kind = "folder", name = "Chat files", system = "chatFiles", createdAt = "2026-12-01T08:00:00Z", updatedAt = "2026-12-01T08:00:00Z", childCount = 9)
    private val trip = DriveItem("t", kind = "folder", name = "Trip", createdAt = "2026-12-07T08:00:00Z", updatedAt = "2026-12-07T08:00:00Z", childCount = 1)

    @Test fun theEditorKeepsTheFirstChangeAndOpensOnlyWholeVerifiedText() {
        val text = "---\n\"Straight quotes\"\n---"
        val bytes = text.toByteArray()
        val shown = version(1).copy(sha256 = DriveWriting.hash(bytes))
        assertEquals(text, editableDriveText(bytes, shown))
        assertEquals(null, editableDriveText(bytes, shown.copy(sha256 = "different")))
        val longText = "a".repeat(DRIVE_SHOWN_CHARACTERS + 1).toByteArray()
        assertEquals(null, editableDriveText(longText, shown.copy(sha256 = DriveWriting.hash(longText))))
        assertTrue(driveDraftDue(null, 10))
        assertFalse(driveDraftDue(10, 309))
        assertTrue(driveDraftDue(10, 310))
        assertEquals("Story.md", driveDocumentName(" Story "))
        assertEquals("Story.txt", driveDocumentName("Story.txt"))
    }

    @Test fun rowsSayWhoWhenSizeAndWhichVersion() {
        assertEquals("Everything sent in chat", driveDetail(chatFiles, "Impo", justNow))
        assertEquals("Chat files", driveItemName(chatFiles.copy(name = "stored name")))
        assertEquals("Chat files", driveStepName(DriveFolderStep("c", "stored name", "chatFiles")))
        assertEquals("1 item · Yesterday", driveDetail(trip, "Impo", "Yesterday"))
        assertEquals("3 items · Yesterday", driveDetail(trip.copy(childCount = 3), "Impo", "Yesterday"))
        assertEquals("Wang · $justNow · 10 B", driveDetail(file(wang), "Impo", justNow))
        assertEquals("Me · $justNow · 10 B · version 3", driveDetail(file(me, versions = 3), "Impo", justNow))
        assertEquals("Impo made it, nobody asked", "Coco · $justNow · 10 B", driveDetail(file(null), "Coco", justNow))
        assertEquals("Former member · $justNow · 10 B", driveDetail(file(former), "Impo", justNow))
        assertEquals("a time that does not parse is left out", "Wang · 10 B", driveDetail(file(wang, updated = "soon"), "Impo"))
        assertEquals("All", driveFilterLabel(DriveFilter.All))
        assertEquals("Wang", driveFilterLabel(DriveFilter.Person("u-wang", "Wang")))
    }

    @Test fun versionsNameImpoForTheMemberWhoAskedAndUndos() {
        assertEquals("Wang", driveVersionAuthor(version(1), "Impo"))
        assertEquals("Impo for Wang", driveVersionAuthor(version(2, author = null, impo = true, requestedBy = wang), "Impo"))
        assertEquals("Impo", driveVersionAuthor(version(2, author = null, impo = true), "Impo"))
        assertEquals("Me · Undid a change", driveVersionAuthor(version(3, author = me, restored = "v1"), "Impo"))
    }

    @Test fun chineseUsesTheDriveNamesOfIOS() {
        AppLocale.catalog = TestAppCatalog(Locale.forLanguageTag("zh-CN"))
        assertEquals("聊天文件", driveItemName(chatFiles))
        assertEquals("聊天里发的都在这里", driveDetail(chatFiles, "应诺", "昨天"))
        assertEquals("3 项 · 昨天", driveDetail(trip.copy(childCount = 3), "应诺", "昨天"))
        assertEquals("我 · 刚刚 · 10 B · 第 2 版", driveDetail(file(me, versions = 2), "应诺", "刚刚"))
        assertEquals("Wang让应诺修改", driveVersionAuthor(version(2, author = null, impo = true, requestedBy = wang), "应诺"))
        AppLocale.catalog = TestAppCatalog(Locale.forLanguageTag("zh-TW"))
        assertEquals("聊天檔案", driveItemName(chatFiles))
        assertEquals("Wang讓應諾修改", driveVersionAuthor(version(2, author = null, impo = true, requestedBy = wang), "應諾"))
    }

    @Test fun aLinkToAnItemThatIsGoneOrRefusedSaysItIsNoLongerInFiles() {
        assertTrue(driveItemGone(ai.impo.client.ApiException(404, "not_found", "x")))
        assertTrue(driveItemGone(ai.impo.client.ApiException(403, "forbidden", "x")))
        assertFalse(driveItemGone(ai.impo.client.ApiException(500, "internal_error", "x")))
        assertFalse(driveItemGone(java.io.IOException("offline")))
        assertEquals("This file is no longer in Files", ai.impo.appString(ai.impo.R.string.drive_file_gone))
        assertEquals("Show in Files", ai.impo.appString(ai.impo.R.string.drive_show_in_files))
        assertEquals("Group files", driveTitle(inGroup = true))
        assertEquals("Files", driveTitle(inGroup = false))
        AppLocale.catalog = TestAppCatalog(Locale.forLanguageTag("zh-CN"))
        assertEquals("这个文件已不在了", ai.impo.appString(ai.impo.R.string.drive_file_gone))
        assertEquals("在文件夹中显示", ai.impo.appString(ai.impo.R.string.drive_show_in_files))
        assertEquals("群文件", driveTitle(inGroup = true))
        assertEquals("我的文件", driveTitle(inGroup = false))
        AppLocale.catalog = TestAppCatalog(Locale.forLanguageTag("zh-TW"))
        assertEquals("這個檔案已不在了", ai.impo.appString(ai.impo.R.string.drive_file_gone))
        assertEquals("在資料夾中顯示", ai.impo.appString(ai.impo.R.string.drive_show_in_files))
        assertEquals("群檔案", driveTitle(inGroup = true))
        assertEquals("我的檔案", driveTitle(inGroup = false))
    }

    @Test fun replyRevealOnlyRetriesTemporaryLookupFailures() {
        assertEquals(DriveLinkStatus.Unavailable, driveLinkFailure(ApiException(403, "forbidden", "x", retryable = true)))
        assertEquals(DriveLinkStatus.Unavailable, driveLinkFailure(ApiException(404, "not_found", "x")))
        assertEquals(DriveLinkStatus.Failed, driveLinkFailure(ApiException(422, "invalid_item", "x")))
        assertEquals(DriveLinkStatus.TemporaryFailure, driveLinkFailure(ApiException(503, "unavailable", "x")))
        assertEquals(DriveLinkStatus.TemporaryFailure, driveLinkFailure(IOException("offline")))
    }

    @Test fun filesHtmlUsesAnIsolatedFrameAndTreatsTheFileNameAsText() {
        val document = driveHtmlPreview("<p>Report & notes</p>", "Report \"draft\".html")
        assertTrue(document.contains("default-src 'none'; script-src 'none'"))
        assertTrue(document.contains("sandbox=\"\" srcdoc=\""))
        assertTrue(document.contains("title=\"Report &quot;draft&quot;.html\""))
        assertTrue(document.contains("&lt;p&gt;Report &amp; notes&lt;/p&gt;"))
        assertFalse(document.contains("allow-scripts"))
    }

    @Test fun longTextShowsItsBeginningAndHtmlIsWhole() {
        val (short, cut) = driveShownText("hello".toByteArray(), whole = false)
        assertEquals("hello", short)
        assertFalse(cut)
        val (start, shortened) = driveShownText("abcdef".toByteArray(), whole = false, limit = 4)
        assertEquals("abcd", start)
        assertTrue(shortened)
        assertEquals("a cut never splits a character", "a", driveShownText("a😀b".toByteArray(), whole = false, limit = 2).first)
        assertEquals("abcdef" to false, driveShownText("abcdef".toByteArray(), whole = true, limit = 4))
    }
}
