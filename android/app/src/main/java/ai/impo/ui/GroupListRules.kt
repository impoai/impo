package ai.impo.ui

import ai.impo.client.ConversationMessage
import ai.impo.client.lastMessageContent
import ai.impo.client.lastMessageLine
import ai.impo.client.ShareSpace
import ai.impo.client.ShareSpaces
import java.text.Normalizer
import java.time.Instant
import java.util.Locale

internal object GroupListRules {
    fun showsInvite(spaces: List<ShareSpace>, known: Boolean, canCreate: Boolean = true): Boolean =
        known && canCreate && spaces.size == 1 && spaces.first().key == ShareSpaces.PERSONAL

    fun showsGadgetShop(spaces: List<ShareSpace>, known: Boolean, hasProducts: Boolean): Boolean =
        known && hasProducts && spaces.size == 1 && spaces.first().key == ShareSpaces.PERSONAL

    fun sort(spaces: List<ShareSpace>): List<ShareSpace> =
        spaces.withIndex().sortedWith { a, b ->
            val x = a.value
            val y = b.value
            when {
                (x.ownerId == null) != (y.ownerId == null) -> if (x.ownerId == null) -1 else 1
                else -> compareValues(y.lastActivityAt, x.lastActivityAt).takeIf { it != 0 } ?: a.index.compareTo(b.index)
            }
        }.map { it.value }

    fun entries(spaces: List<ShareSpace>, shown: (ShareSpace) -> Boolean, invitations: Boolean, inviteFirst: Boolean, stranded: Boolean = false,
        buyGadget: Boolean = false): List<GroupListEntry> {
        val (personal, groups) = sort(spaces).filter(shown).partition { it.ownerId == null }
        val actions = listOfNotNull(GroupListEntry.Invitations.takeIf { invitations }, GroupListEntry.Recovery.takeIf { stranded },
            GroupListEntry.InviteFirst.takeIf { inviteFirst && personal.isNotEmpty() }, GroupListEntry.BuyGadget.takeIf { buyGadget && personal.isNotEmpty() })
        return personal.map(GroupListEntry::Space) + actions + groups.map(GroupListEntry::Space)
    }

    private fun searchKey(value: String): String {
        val normalized = Normalizer.normalize(value, Normalizer.Form.NFC)
        return Normalizer.normalize(normalized.uppercase(Locale.ROOT), Normalizer.Form.NFC)
    }

    fun matches(query: String, name: String, people: List<String>): Boolean {
        val search = searchKey(query.trim { it in '\t'..'\r' || it == '\u0085' || Character.isSpaceChar(it) })
        return search.isEmpty() || search in searchKey(name) || people.any { search in searchKey(it) }
    }
}

internal sealed interface GroupListEntry {
    val key: String
    data class Space(val space: ShareSpace) : GroupListEntry { override val key: String get() = "space:${space.key}" }
    data object Invitations : GroupListEntry { override val key = "invitations" }
    data object Recovery : GroupListEntry { override val key = "recovery" }
    data object InviteFirst : GroupListEntry { override val key = "inviteFirst" }
    data object BuyGadget : GroupListEntry { override val key = "buyGadget" }
}

internal data class GroupPreview(val text: String?, val at: Instant?) {
    companion object {
        fun of(message: ConversationMessage?, kindWord: (String) -> String): GroupPreview? {
            message ?: return null
            val text = lastMessageContent(message)?.let { (kind, words) -> lastMessageLine(kind, words, kindWord) }?.ifEmpty { null }
            val at = message.createdAt?.let { runCatching { Instant.parse(it) }.getOrNull() }
            return if (text == null && at == null) null else GroupPreview(text, at)
        }
    }
}
