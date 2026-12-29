package ai.impo.client

data class GroupPermissions(val inGroup: Boolean, val role: String?) {
    val editsAgent: Boolean get() = !inGroup || isManagerRole(role)
    fun editsOwnItem(author: MessageAuthor?): Boolean = !inGroup || author?.self == true
    fun managesItem(author: MessageAuthor?): Boolean = editsAgent || editsOwnItem(author)

    companion object {
        val Personal = GroupPermissions(inGroup = false, role = null)

        fun of(activeOwnerId: String?, family: Family?, contexts: List<OwnerContext>, kept: KeptSpaces): GroupPermissions {
            if (activeOwnerId == null) return Personal
            fun listed(list: List<OwnerContext>) = list.firstOrNull { it.isFamily && it.ownerId.equals(activeOwnerId, ignoreCase = true) }?.role?.takeIf { it.isNotBlank() }
            val role = family?.takeIf { it.id.equals(activeOwnerId, ignoreCase = true) }?.role ?: listed(contexts) ?: listed(kept.contexts)
            return GroupPermissions(inGroup = true, role = role)
        }
    }
}

fun contextsWithRole(contexts: List<OwnerContext>, group: Family): List<OwnerContext> {
    val index = contexts.indexOfFirst { it.ownerId.equals(group.id, ignoreCase = true) }
    if (index < 0 || contexts[index].role == group.role && contexts[index].boosted == group.boosted) return contexts
    return contexts.toMutableList().also { it[index] = it[index].copy(role = group.role, boosted = group.boosted) }
}
