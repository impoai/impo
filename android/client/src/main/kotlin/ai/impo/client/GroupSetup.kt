package ai.impo.client

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** What a Group setup does to the Group's picture: [Keep] leaves it, [To] sets it, or clears it when the value is null. */
sealed interface GroupPictureUpdate {
    data object Keep : GroupPictureUpdate
    data class To(val picture: GroupPicture?) : GroupPictureUpdate
}

/**
 * `POST /family/setup` (contracts/group-templates.md, Setting up a Group): what to apply from [template] to the Group the
 * request names. [skills] and [schedules] are the template's ids the person kept, in the template's order; [timeZone] is the
 * IANA zone the Triggers run in. A [name] only renames the Group when it is set.
 */
data class GroupSetupRequest(
    val clientRequestId: String,
    val template: String,
    val personality: Boolean,
    val skills: List<String>,
    val schedules: List<String>,
    val picture: GroupPictureUpdate = GroupPictureUpdate.Keep,
    val name: String? = null,
    val timeZone: String,
) {
    /** The body as iOS sends it: `picture` only when it changes (null clears it), `name` only when it is set. */
    fun json(): JsonObject = buildJsonObject {
        put("clientRequestId", clientRequestId)
        put("template", template)
        put("personality", personality)
        put("skills", JsonArray(skills.map(::JsonPrimitive)))
        put("schedules", JsonArray(schedules.map(::JsonPrimitive)))
        put("timeZone", timeZone)
        (picture as? GroupPictureUpdate.To)?.let { update ->
            put("picture", update.picture?.let { ProtocolJson.encodeToJsonElement(GroupPicture.serializer(), it) } ?: JsonNull)
        }
        name?.let { put("name", it) }
    }
}

/** What a setup applied. A skill with `added` false was already in the Group's Files under that name. */
@Serializable data class GroupSetupSkill(val id: String, val file: String, val added: Boolean = false)

/** One Trigger the setup tried: [scheduleId] when it was added, else [error] (e.g. "schedule_limit" at 10 upcoming Triggers). */
@Serializable data class GroupSetupSchedule(val id: String, val scheduleId: String? = null, val error: String? = null)

@Serializable data class GroupSetupResult(
    val family: Family,
    val personality: Boolean = false,
    val skills: List<GroupSetupSkill> = emptyList(),
    val schedules: List<GroupSetupSchedule> = emptyList(),
    val connectors: List<String> = emptyList(),
)
