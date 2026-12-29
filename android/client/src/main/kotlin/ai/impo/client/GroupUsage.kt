package ai.impo.client

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.nullable
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import java.time.Duration
import java.time.Instant

/** What one more Boost would change for a Group (contracts/usage.md, version 8). */
@Serializable data class BoostOutlook(
    /** The Group's saved mode is Power. */
    val power: Boolean,
    val now: Works,
    val next: Next,
    /** How many more Boosts bring back what the Group misses. */
    val needed: Int,
) {
    @Serializable data class Works(val power: Boolean, val images: Boolean)

    /** [percent] is the used percent with one more Boost; [times] is the weekly total then, as a multiple of the total now. */
    @Serializable data class Next(val power: Boolean, val images: Boolean, val percent: Int, val times: Double)
}

@Serializable data class SpentUsage(val lighterModel: Boolean, val resetsAt: String, val action: String? = null) {
    fun applies(inGroup: Boolean): Boolean = if (inGroup) action == null || action == "boost" else action == "upgrade"
}

/** An optional part of an answer: a value this version cannot read counts as absent, and the rest of the answer stays. */
abstract class AbsentWhenUnreadable<T : Any>(private val value: KSerializer<T>) : KSerializer<T?> {
    override val descriptor: SerialDescriptor = value.descriptor.nullable
    override fun serialize(encoder: Encoder, value: T?) {
        if (value == null) encoder.encodeNull() else encoder.encodeSerializableValue(this.value, value)
    }
    override fun deserialize(decoder: Decoder): T? {
        val json = decoder as? JsonDecoder ?: return value.deserialize(decoder)
        val element = json.decodeJsonElement()
        return try { json.json.decodeFromJsonElement(value, element) } catch (_: IllegalArgumentException) { null }
    }
}
object BoostOutlookOrNull : AbsentWhenUnreadable<BoostOutlook>(BoostOutlook.serializer())
object SpentUsageOrNull : AbsentWhenUnreadable<SpentUsage>(SpentUsage.serializer())

/** The numbers a person confirmed a Boost on; null from a server that does not take `expected`. */
@Serializable data class ExpectedBoosts(val boosts: Int, val resetsAt: String) {
    companion object {
        fun of(usage: Usage): ExpectedBoosts? = usage.boosts?.takeIf { usage.boostOutlook != null }?.let { ExpectedBoosts(it, usage.resetsAt) }
    }
}

/** The person's own question to the agent that the server just took, with what its receipt said about the week. */
data class AcceptedQuestion(val submissionId: String, val spentUsage: SpentUsage? = null)

/** What the first Boost gives a Group that is Not boosted; [powerChosen] is false when the owner or an admin can choose Power. */
data class FirstBoost(val times: Double, val powerChosen: Boolean)

/** The box on the Boost page (contracts/family.md, rule 10). */
sealed interface BoostEffect {
    enum class Regained { Both, Power, Images }
    data class First(val first: FirstBoost) : BoostEffect
    data class Available(val what: Regained, val left: Int) : BoostEffect
    data class Soon(val minutes: Int) : BoostEffect
    data class One(val what: Regained, val left: Int, val first: FirstBoost? = null) : BoostEffect
    data class More(val what: Regained, val needed: Int, val powerOnly: Boolean) : BoostEffect
}

/** The line under the usage bar of a Group. */
enum class UsageWhy { Lighter, Images, NoRoom }

/** What the Boost page does after a POST that did not return 2xx. */
enum class BoostAnswer { Placed, Changed, Error }

/** What a Group's usage draws (contracts/family.md, rules 8 to 10; cases in contracts/fixtures/group-usage.json). */
object GroupUsageRules {
    val freshFor: Duration = Duration.ofMinutes(5)
    private val hour: Duration = Duration.ofHours(1)
    private val minute: Duration = Duration.ofMinutes(1)

    /** The instant an ISO 8601 timestamp of the server names. */
    fun instant(value: String?): Instant? = value?.let { runCatching { Instant.parse(it) }.getOrNull() }

    private fun ahead(at: String, now: Instant): Boolean = instant(at)?.isAfter(now) == true

    fun lightMode(usage: Usage?, now: Instant): Boolean = usage != null && usage.percent >= 100 && ahead(usage.resetsAt, now)

    /** The answer to the person's own question and the header disagree: read the usage once. */
    fun receiptCallsForRead(usage: Usage?, spent: SpentUsage?, now: Instant): Boolean =
        if (spent != null) !lightMode(usage, now) else usage?.boostOutlook != null && lightMode(usage, now)

    /** [shownFor] is the reset this device kept for the account and the Group. */
    fun noteDue(spent: SpentUsage?, shownFor: String?, now: Instant): Boolean {
        val resets = instant(spent?.resetsAt)?.takeIf { it.isAfter(now) } ?: return false
        return instant(shownFor)?.isBefore(resets) ?: true
    }

    /** [readAfter]: [usage] was read after the question was accepted. */
    fun noteShows(resetsAt: String, usage: Usage?, readAfter: Boolean, now: Instant): Boolean =
        ahead(resetsAt, now) && (!readAfter || usage == null || usage.percent >= 100)

    /** [mine] is null when the Boosts could not be read. */
    fun noteLinks(mine: MyBoosts?, resetsAt: String, now: Instant): Boolean {
        val resets = instant(resetsAt) ?: return false
        return mine != null && Duration.between(now, resets) > hour && BoostRules.offer(mine) !is BoostRules.Offer.AllInUse
    }

    /** The completed reply to the question of [submissionId], which a note stands under. */
    fun noteReply(entries: List<TimelineEntry<OutgoingMessage>>, submissionId: String): String? =
        entries.lastOrNull { it.kind == TimelineKind.Reply && it.submissionId == submissionId }?.server?.takeIf { it.status == "completed" }?.id

    fun effect(usage: Usage?, now: Instant): BoostEffect? {
        val outlook = usage?.boostOutlook ?: return null
        val resets = instant(usage.resetsAt)?.takeIf { it.isAfter(now) } ?: return null
        val boosts = usage.boosts ?: 0
        val first = if (boosts == 0 && outlook.next.times > 1) FirstBoost(outlook.next.times, outlook.power) else null
        val left = 100 - outlook.next.percent
        val power = outlook.power && !outlook.now.power && boosts > 0
        val images = !outlook.now.images
        if (!power && !images) return first?.let { BoostEffect.First(it) }
            ?: BoostEffect.Available(if (outlook.now.power) BoostEffect.Regained.Both else BoostEffect.Regained.Images, left)
        val wait = Duration.between(now, resets)
        if (wait <= hour) return BoostEffect.Soon(((wait.toMillis() + minute.toMillis() - 1) / minute.toMillis()).toInt().coerceAtLeast(1))
        val what = if (power && images) BoostEffect.Regained.Both else if (power) BoostEffect.Regained.Power else BoostEffect.Regained.Images
        return if (outlook.needed <= 1) BoostEffect.One(what, left, first)
            else BoostEffect.More(what, outlook.needed, powerOnly = outlook.next.power && !outlook.next.images)
    }

    /** Boost this group is the page's main action unless a Boost would bring nothing back now. */
    fun boostIsMain(effect: BoostEffect?): Boolean = effect !is BoostEffect.Available && effect !is BoostEffect.Soon

    fun why(usage: Usage, now: Instant): UsageWhy? {
        if (!ahead(usage.resetsAt, now)) return null
        val outlook = usage.boostOutlook
        if (usage.percent < 100) return UsageWhy.NoRoom.takeIf { outlook?.now?.images == false }
        return if (outlook != null && !(outlook.power && (usage.boosts ?: 0) > 0)) UsageWhy.Images else UsageWhy.Lighter
    }

    /** [status] 0 is no answer; [ownAfter] is null when the second read failed. */
    fun answer(status: Int, code: String?, ownBefore: Int, ownAfter: Int?): BoostAnswer {
        val changed = status == 409 && code == "boost_changed"
        if ((changed || status == 0 || status >= 500) && ownAfter != null && ownAfter > ownBefore) return BoostAnswer.Placed
        return if (changed) BoostAnswer.Changed else BoostAnswer.Error
    }

    /** The same rule for a thrown error; anything that is not an answer of the server counts as none. */
    fun answer(error: Throwable, ownBefore: Int, ownAfter: Int?): BoostAnswer {
        val refusal = error as? ApiException
        return answer(refusal?.statusCode ?: 0, refusal?.code, ownBefore, ownAfter)
    }

    /** How long until what [resetsAt] draws can change: at the reset, and each minute before it; null once the reset passed. */
    fun nextLook(resetsAt: String?, now: Instant): Duration? =
        instant(resetsAt)?.takeIf { it.isAfter(now) }?.let { minOf(Duration.between(now, it), minute).coerceAtLeast(Duration.ofMillis(50)) }
}
