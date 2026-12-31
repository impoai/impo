package ai.impo.client

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder

@Serializable data class GroupTemplate(
    val id: String,
    val name: String,
    val description: String,
    val icon: String,
    val instructions: String,
    val skills: List<GroupTemplateSkill>,
    val googleDrive: Boolean,
    /** The picture a Group set up from this template gets; null draws the default card art. */
    @Serializable(with = GroupPictureOrNull::class) val picture: GroupPicture? = null,
    /** Suggested Group names, the first one preferred; empty on a catalog before the field. */
    @Serializable(with = TemplateNames::class) val names: List<String> = emptyList(),
    /** App connections the Group would use, as toolkit slugs (e.g. "googlecalendar"). */
    @Serializable(with = TemplateNames::class) val connectors: List<String> = emptyList(),
    /** The Triggers the template offers; they run in the Group's time zone. */
    @Serializable(with = TemplateSchedules::class) val schedules: List<GroupTemplateSchedule> = emptyList(),
    val section: GroupTemplateSection? = null,
    val help: String? = null,
    @Serializable(with = TemplateNames::class) val openers: List<String> = emptyList(),
)

@Serializable data class GroupTemplateSection(val id: String, val name: String)

@Serializable data class GroupTemplateSkill(val id: String, val file: String, val command: String, val description: String)

/** A Trigger a template offers. [action] is "run" (Impo does the goal and posts to the Feed) or "notify" (a reminder). */
@Serializable data class GroupTemplateSchedule(
    val id: String,
    val title: String,
    val goal: String,
    val action: String,
    val schedule: GroupTemplateWhen,
)

/** [frequency] is "daily" or "weekly"; [time] is local "HH:mm"; [weekdays] are ISO, Monday 1 through Sunday 7, empty for daily. */
@Serializable data class GroupTemplateWhen(val frequency: String, val time: String, val weekdays: List<Int> = emptyList())

@Serializable data class GroupTemplateSelection(val id: String, val instructions: String? = null, val skills: List<String>? = null)

@Serializable data class InitialInvite(val userId: String? = null, val email: String? = null, val phone: String? = null, val awaitAccount: Boolean? = null)
@Serializable data class GroupCreateRequest(val name: String, val template: GroupTemplateSelection? = null, val initialInvite: InitialInvite? = null)
@Serializable data class CreatedGroup(val family: Family, val initialInvite: FamilyMember? = null)

@Serializable internal data class GroupTemplateCatalog(val templates: List<GroupTemplate>)

/** Reads a template's optional list so that a missing, null or malformed value is empty and never fails the catalog. */
internal open class EmptyWhenMalformed<T>(item: KSerializer<T>) : KSerializer<List<T>> {
    private val list = ListSerializer(item)
    override val descriptor: SerialDescriptor = list.descriptor
    override fun serialize(encoder: Encoder, value: List<T>) = list.serialize(encoder, value)
    override fun deserialize(decoder: Decoder): List<T> {
        val json = decoder as? JsonDecoder ?: return list.deserialize(decoder)
        val element = json.decodeJsonElement()
        return runCatching { json.json.decodeFromJsonElement(list, element) }.getOrDefault(emptyList())
    }
}

internal object TemplateNames : EmptyWhenMalformed<String>(String.serializer())
internal object TemplateSchedules : EmptyWhenMalformed<GroupTemplateSchedule>(GroupTemplateSchedule.serializer())
