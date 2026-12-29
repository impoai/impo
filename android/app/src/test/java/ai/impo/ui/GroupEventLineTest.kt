package ai.impo.ui

import ai.impo.AppLocale
import ai.impo.R
import ai.impo.TestAppCatalog
import ai.impo.appString
import ai.impo.client.GroupEvent
import ai.impo.client.MessageAuthor
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class GroupEventLineTest {
    @get:Rule val translations: org.junit.rules.TestRule = TestAppCatalog()
    private val bea = MessageAuthor("Bea", self = false, kind = "member", userId = "u-bea")
    private val me = MessageAuthor("Ada", self = true, kind = "member", userId = "u-ada")
    private val former = MessageAuthor("", self = false, kind = "member", userId = null)

    @Test fun linesFollowTheIosWording() {
        val joined = GroupEvent(GroupEvent.Kind.Joined, "u")
        val owner = GroupEvent(GroupEvent.Kind.OwnerChanged, "u")
        val renamed = GroupEvent(GroupEvent.Kind.Renamed, "u", "Cedar")
        assertEquals("You joined the group", groupEventLine(joined, me, "Impo"))
        assertEquals("Bea joined the group", groupEventLine(joined, bea, "Impo"))
        assertEquals("You are now the group owner", groupEventLine(owner, me, "Impo"))
        assertEquals("Bea is now the group owner", groupEventLine(owner, bea, "Impo"))
        val boosted = GroupEvent(GroupEvent.Kind.Boosted, "u")
        assertEquals("You boosted this group", groupEventLine(boosted, me, "Impo"))
        assertEquals("Bea boosted this group", groupEventLine(boosted, bea, "Impo"))
        assertEquals("You renamed the group to “Cedar”", groupEventLine(renamed, me, "Impo"))
        assertEquals("Bea renamed the group to “Cedar”", groupEventLine(renamed, bea, "Impo"))
        assertEquals("Mochi renamed the group to “Cedar”", groupEventLine(GroupEvent(GroupEvent.Kind.Renamed, null, "Cedar"), null, "Mochi"))
    }

    @Test fun aMissingOrDeletedPersonIsAFormerMember() {
        assertEquals("Former member joined the group", groupEventLine(GroupEvent(GroupEvent.Kind.Joined, "u"), null, "Impo"))
        assertEquals("Former member is now the group owner", groupEventLine(GroupEvent(GroupEvent.Kind.OwnerChanged, "u"), former, "Impo"))
    }

    @Test fun chineseKeepsTheNameBeforeTheTitle() {
        AppLocale.catalog = TestAppCatalog(Locale.forLanguageTag("zh-CN"))
        assertEquals("Bea 把群名改为“Cedar”", groupEventLine(GroupEvent(GroupEvent.Kind.Renamed, "u", "Cedar"), bea, "应诺"))
        assertEquals("你加入了群", groupEventLine(GroupEvent(GroupEvent.Kind.Joined, "u"), me, "应诺"))
        assertEquals("举报", appString(R.string.report_action))
    }
}
