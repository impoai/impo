package ai.impo.client

/**
 * One space a share can go to (contracts/share-to-impo.md, Choosing the space): Personal ([ownerId] null) or a Family,
 * who it is for ([detail], as the switch's menu says it), and whether it is the open one.
 */
data class ShareSpace(val ownerId: String?, val name: String, val people: Int?, val active: Boolean,
    /** The group's newest item, the newer of the context list's and the read state's; the group list orders by it. */
    val lastActivityAt: java.time.Instant? = null,
    /** The group list's Boosted badge ([SwitchFamily.boosted]); pickers show none. */
    val boosted: Boolean? = null) {
    /** What a share carries once this space is chosen. */
    val key: String get() = ShareSpaces.key(ownerId)
}

/** What a waiting share does now. */
enum class ShareStep {
    /** The spaces are not known yet, or the chosen space is still opening. */
    Wait,
    /** The list asks which space. */
    Ask,
    /** The open space's Main Chat composer takes the share. */
    Take,
}

/** The share list's rules; iOS `ShareSpaceRules` follows the same ones. */
object ShareSpaces {
    /** The key of Personal; a Family's key is its owner id in lower case. */
    const val PERSONAL = "personal"

    /** What a share carries once a space is chosen: [PERSONAL], or the Family's owner id in lower case. */
    fun key(ownerId: String?): String = ownerId?.lowercase() ?: PERSONAL

    /**
     * The switch's spaces in the switch's order: Personal unless the person has only a Family, then each Family once
     * (owner ids compare without case). The open space keeps its place and is marked. [familyShown] false (Family is
     * not shown to this account) lists no Family.
     */
    fun list(menu: SwitchMenu, familyShown: Boolean = true): List<ShareSpace> {
        val personal = if (menu.personal) listOf(ShareSpace(null, "", null, menu.personalSelected)) else emptyList()
        val families = if (familyShown) menu.families.distinctBy { key(it.ownerId) } else emptyList()
        return personal + families.map { ShareSpace(it.ownerId, it.name, it.people, it.selected, it.lastActivityAt, it.boosted) }
    }

    /**
     * The spaces are known well enough to choose: this launch's context list answered or failed ([contextsRead]), this
     * device kept a list with a Family from the last launch ([keptFamily]), or Family is off for the account
     * ([familyOff], so there is only Personal).
     */
    fun known(contextsRead: Boolean, keptFamily: Boolean, familyOff: Boolean): Boolean = contextsRead || keptFamily || familyOff

    /**
     * What a waiting share does now. A chosen space ([chosen], a [key]) that is still listed is taken once it is the
     * open space and waited for until then; a choice no longer listed counts as none. Without a choice, a list already
     * showing ([asking]) stays while it lists more than one space, also while the spaces are not known again; a share
     * with nothing usable goes to the open space at once, and otherwise the share waits until the spaces are known,
     * then asks when there are more than one. With only one (a list showing closes) the share goes to it once it is
     * the open space and waits until then, so another space's composer never takes it; with none listed it goes to
     * the open space.
     */
    fun step(usable: Boolean, chosen: String?, spaces: List<ShareSpace>, known: Boolean, activeOwnerId: String?, asking: Boolean = false): ShareStep {
        if (chosen != null && spaces.any { it.key == chosen }) return if (chosen == key(activeOwnerId)) ShareStep.Take else ShareStep.Wait
        if (asking && spaces.size > 1) return ShareStep.Ask
        if (!usable) return ShareStep.Take
        if (!known) return ShareStep.Wait
        if (spaces.size > 1) return ShareStep.Ask
        if (spaces.size == 1 && spaces[0].key != key(activeOwnerId)) return ShareStep.Wait
        return ShareStep.Take
    }
}
