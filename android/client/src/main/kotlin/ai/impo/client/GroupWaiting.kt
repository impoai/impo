package ai.impo.client

/**
 * Whether a Group still waits for its first member: its owner is its only active member, so nothing starts in it yet
 * (contracts/family-main-chat.md). Pending invites and the agent do not count. Only the owner sees it: a member is a
 * second person. Personal, and a Group whose size is not known yet, never wait. The server does not enforce it.
 *
 * [owner]: the reader owns this Group. [members]: its member list once read, pending rows included or not.
 * [count]: its active members with the owner, from `GET /family` or the kept look, for when the list is not read.
 */
fun groupWaitsForMembers(owner: Boolean, members: List<FamilyMember>?, count: Int?): Boolean {
    if (!owner) return false
    val active = members?.count { !it.isPending } ?: count ?: return false
    return active < 2
}
