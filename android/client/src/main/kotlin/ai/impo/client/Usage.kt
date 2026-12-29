package ai.impo.client

import kotlinx.serialization.Serializable

/**
 * One space's usage this week (contracts/usage.md, version 8): Personal without the owner header, a Group with it.
 * [boosts] comes only for a Group: the Boosts that count on it now, 0 when it is Not boosted. [boostOutlook] is null
 * for Personal and from an older server.
 */
@Serializable data class Usage(val percent: Int, val resetsAt: String, val boosts: Int? = null,
    @Serializable(with = BoostOutlookOrNull::class) val boostOutlook: BoostOutlook? = null) {
    val usesLighterModel: Boolean get() = percent >= 100
}
