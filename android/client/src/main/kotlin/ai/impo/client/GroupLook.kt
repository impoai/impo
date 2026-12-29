package ai.impo.client

/** This launch's read of one Group: `GET /family` and its members, which answer together; [people] as [lookPeople] draws them. */
data class GroupRead(val id: String, val people: List<LookPerson>, val picture: GroupPicture?)

/**
 * The picture a Group draws in the Group list, the share and forward pickers and Group info, as iOS draws it
 * (SpaceLookRules.look). Its own picture comes from this launch's [read] of that same Group, else from the context list
 * ([listed]), else from its [kept] look; a null picture there draws faces. The faces come from the same read, else from the
 * kept look, at most nine, the reader first. With neither, [SwitchPicture.Empty]: the Group mark. Another Group's read is
 * never used.
 */
fun groupLookPicture(ownerId: String, read: GroupRead?, listed: List<OwnerContext>, kept: KeptSpaces): SwitchPicture {
    val own = read?.takeIf { it.id.equals(ownerId, ignoreCase = true) }
    val look = kept.family(ownerId)
    val context = listed.firstOrNull { it.ownerId.equals(ownerId, ignoreCase = true) }
    val picture = when {
        own != null -> own.picture
        context != null -> context.picture
        else -> look?.picture
    }
    val people = own?.people ?: look?.people.orEmpty()
    return picture?.let { SwitchPicture.Sticker(it) } ?: people.takeIf { it.isNotEmpty() }?.let { SwitchPicture.Faces(it.take(GROUP_FACE_LIMIT)) } ?: SwitchPicture.Empty
}
