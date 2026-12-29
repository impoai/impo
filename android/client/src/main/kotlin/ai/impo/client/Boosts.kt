package ai.impo.client

import kotlinx.serialization.Serializable

/** One Boost that counts on a Family now (contracts/family.md, Boost). [endsAt] is null while it goes on. */
@Serializable data class Boost(val id: String, val person: FamilyPerson, val since: String? = null, val endsAt: String? = null)

/** One of the reader's own Boosts in use. [name] is null once its Family was deleted. */
@Serializable data class PlacedBoost(
    val id: String,
    val ownerId: String,
    val name: String? = null,
    @Serializable(with = GroupPictureOrNull::class) val picture: GroupPicture? = null,
    val since: String? = null,
    val endsAt: String? = null,
    val next: BoostMove? = null,
) {
    val stoppable: Boolean get() = endsAt == null
}

@Serializable data class BoostMove(val id: String, val ownerId: String, val name: String? = null)

/** The reader's own Boosts: [total] is 2 on Pro and 0 on Free; [placed] is newest first. */
@Serializable data class MyBoosts(val total: Int = 0, val free: Int = 0, val placed: List<PlacedBoost> = emptyList()) {
    val pro: Boolean get() = total > 0
    fun on(ownerId: String): List<PlacedBoost> = placed.filter { it.ownerId.equals(ownerId, ignoreCase = true) }
}

/** `GET /family/boosts`: the Boosts on the Family the header names, oldest first, and the reader's own. */
@Serializable data class FamilyBoosts(val boosts: List<Boost> = emptyList(), val mine: MyBoosts = MyBoosts())

@Serializable internal data class MyBoostsResponse(val mine: MyBoosts = MyBoosts())

/** One person on a Family's booster list, with how many of their Boosts count on it, and the latest end of an ending one. */
data class Booster(val person: FamilyPerson, val count: Int, val endsAt: String?)

object BoostRules {
    const val PAYWALL_REASON = "boost"

    /** The boosters in the server's order, each person once: two Boosts of one person show as "2 Boosts". */
    fun boosters(boosts: List<Boost>): List<Booster> =
        boosts.groupBy { it.person.userId.lowercase() }.values.map { mine ->
            Booster(mine.first().person, mine.size, mine.takeIf { all -> all.all { it.endsAt != null } }?.mapNotNull { it.endsAt }?.maxOrNull())
        }

    /** What the reader can do on a Group's Boost page, from `mine` ([MyBoosts]). */
    sealed interface Offer {
        /** Free: Boost this group opens the paywall. */
        data object Paywall : Offer
        data class Boost(val free: Int, val total: Int) : Offer
        /** Pro with every Boost in use: the list of where they are. */
        data class AllInUse(val placed: List<PlacedBoost>) : Offer
    }

    fun movable(mine: MyBoosts, ownerId: String): List<PlacedBoost> = mine.placed.filterNot { it.ownerId.equals(ownerId, ignoreCase = true) }

    fun coming(mine: MyBoosts, ownerId: String): PlacedBoost? =
        mine.placed.firstOrNull { it.next?.ownerId.equals(ownerId, ignoreCase = true) }

    fun offer(mine: MyBoosts): Offer = when {
        !mine.pro -> Offer.Paywall
        mine.free > 0 -> Offer.Boost(mine.free, mine.total)
        else -> Offer.AllInUse(mine.placed)
    }

    /** The reader's own Boosts on [ownerId] that go on, which Stop ends at the Group's next reset. */
    fun stoppable(mine: MyBoosts, ownerId: String): List<PlacedBoost> = mine.on(ownerId).filter { it.stoppable }
}
