package ai.impo.client

fun ReadState.muting(mutes: Map<String, Boolean>): ReadState {
    if (mutes.isEmpty()) return this
    val next = spaces.map { space -> mutes[space.ownerId.lowercase()]?.takeIf { it != space.muted }?.let { space.copy(muted = it) } ?: space }
    return if (next == spaces) this else copy(spaces = next)
}

fun Map<String, Boolean>.unconfirmedBy(read: ReadState): Map<String, Boolean> =
    filter { (owner, muted) -> read.spaces.none { it.ownerId.equals(owner, ignoreCase = true) && it.muted == muted } }

fun groupMuted(ownerId: String?, mutes: Map<String, Boolean>, spaces: List<SpaceUnread>, family: Family?): Boolean {
    val id = ownerId ?: return false
    return mutes[id.lowercase()] ?: spaces.firstOrNull { it.ownerId.equals(id, ignoreCase = true) }?.muted
        ?: family?.takeIf { it.id.equals(id, ignoreCase = true) }?.muted ?: false
}
