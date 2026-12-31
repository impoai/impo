package ai.impo.ui

import ai.impo.R
import ai.impo.appString
import ai.impo.client.Family
import ai.impo.client.FamilyPerson
import ai.impo.client.FAMILY_NAME_LIMIT
import ai.impo.client.FamilyRules
import ai.impo.client.KnownPerson
import ai.impo.client.GroupPicture
import ai.impo.client.GroupPictureOrNull
import ai.impo.client.GroupPictureUpdate
import ai.impo.client.GroupSetupRequest
import ai.impo.client.GroupSetupResult
import ai.impo.client.GroupTemplate
import ai.impo.client.GroupTemplateWhen
import ai.impo.interfaceLocale
import kotlinx.serialization.Serializable
import java.time.DayOfWeek
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.format.TextStyle
import java.util.Locale
import java.util.UUID

@Serializable internal data class GroupSetupDraft(
    val template: GroupTemplate? = null,
    val name: String = "",
    @Serializable(with = GroupPictureOrNull::class) val picture: GroupPicture? = null,
    val personality: Boolean = true,
    val skills: Set<String> = emptySet(),
    val schedules: Set<String> = emptySet(),
) {
    val validName get() = FamilyRules.validName(name)

    fun choose(choice: GroupTemplate): GroupSetupDraft = copy(
        template = choice,
        name = choice.names.firstOrNull()?.takeIf { validName == null } ?: name,
        picture = choice.picture ?: picture,
        personality = true,
        skills = choice.skills.map { it.id }.toSet(),
        schedules = choice.schedules.map { it.id }.toSet(),
    )

    fun togglePersonality(): GroupSetupDraft = copy(personality = !personality)
    fun toggleSkill(id: String): GroupSetupDraft = copy(skills = if (id in skills) skills - id else skills + id)
    fun toggleSchedule(id: String): GroupSetupDraft = copy(schedules = if (id in schedules) schedules - id else schedules + id)

    fun request(requestId: String, name: String?, picture: GroupPictureUpdate, timeZone: String): GroupSetupRequest? {
        val chosen = template ?: return null
        return GroupSetupRequest(requestId, chosen.id, personality,
            skills = chosen.skills.map { it.id }.filter { it in skills },
            schedules = chosen.schedules.map { it.id }.filter { it in schedules },
            picture = picture, name = name, timeZone = timeZone)
    }
}

@Serializable internal data class GroupCreateDraft(
    val scene: CircleScene = CircleScene.Blank,
    val typedName: String = "",
    val people: Set<String> = emptySet(),
    val initialPerson: FamilyPerson? = null,
    val contact: String = "",
    val region: String? = null,
    val invited: InviteOutcome? = null,
    val created: Family? = null,
    val requestId: String = UUID.randomUUID().toString().lowercase(),
) {
    val usesSceneName get() = typedName.isBlank()
    val name: String? get() = if (usesSceneName) scene.title else FamilyRules.validName(typedName)

    fun typing(name: String): GroupCreateDraft = copy(typedName = name.take(FAMILY_NAME_LIMIT).dropLastWhile { it.isHighSurrogate() })

    fun inviteChoices(known: List<KnownPerson>): List<KnownPerson> {
        val person = initialPerson ?: return known
        val first = known.firstOrNull { it.id.equals(person.userId, ignoreCase = true) }
        return listOf(KnownPerson(person, first?.groups.orEmpty())) + known.filterNot { it.id.equals(person.userId, ignoreCase = true) }
    }

    companion object {
        fun withPerson(person: FamilyPerson, suggestedName: String): GroupCreateDraft {
            if (person.self || person.userId.isBlank()) return GroupCreateDraft()
            val draft = GroupCreateDraft(people = setOf(person.userId), initialPerson = person.copy(pro = false))
            return draft.typing(FamilyRules.validName(suggestedName) ?: person.name.trim())
        }
    }
}

internal data class CircleCreation(val requestId: String, val group: Family, val ready: Boolean = false, val invited: List<InviteOutcome> = emptyList())

internal data class GroupSetupOutcome(val groupId: String, val template: GroupTemplate?, val result: GroupSetupResult?,
    val invited: List<InviteOutcome> = emptyList(), val boosted: Boolean = false) {
    val hasNews get() = result != null || invited.isNotEmpty()
}

internal object GroupSetupText {
    private val knownApps = mapOf("googlecalendar" to "Google Calendar", "googledrive" to "Google Drive", "gmail" to "Gmail", "notion" to "Notion",
        "googlesheets" to "Google Sheets", "googledocs" to "Google Docs", "slack" to "Slack", "github" to "GitHub")

    fun whenText(schedule: GroupTemplateWhen, locale: Locale = interfaceLocale()): String {
        val time = clock(schedule.time, locale)
        if (schedule.frequency != "weekly" || schedule.weekdays.isEmpty()) return appString(R.string.group_setup_every_day, time)
        val days = schedule.weekdays.joinToString(", ") { day ->
            val sundayFirst = day.mod(7)
            DayOfWeek.of(if (sundayFirst == 0) 7 else sundayFirst).getDisplayName(TextStyle.SHORT, locale)
        }
        return appString(R.string.group_setup_every_weekdays, days, time)
    }

    fun clock(value: String, locale: Locale = interfaceLocale()): String {
        val parts = value.split(":").mapNotNull { it.trim().toIntOrNull() }
        if (parts.size != 2) return value
        val time = runCatching { LocalTime.of(parts[0], parts[1]) }.getOrNull() ?: return value
        return time.format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale))
    }

    fun appName(toolkit: String): String = knownApps[toolkit] ?: toolkit.replaceFirstChar { it.uppercase() }

    fun summary(template: GroupTemplate, locale: Locale = interfaceLocale()): String? =
        template.schedules.firstOrNull()?.let { "${whenText(it.schedule, locale)} · ${it.title}" }
}
