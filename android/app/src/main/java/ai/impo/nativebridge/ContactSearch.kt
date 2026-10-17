package ai.impo.nativebridge

import java.text.Normalizer
import java.time.Instant
import java.time.LocalDate
import java.time.MonthDay
import java.util.Locale
import kotlinx.serialization.json.*

/** The same bounded read-only request accepted by the Impo device-tool protocol. */
internal data class ContactSearchInput(val query: String, val limit: Int) {
    private val folded = fold(query)
    private val digits = phoneDigits(query)
    fun matchesText(value: String?) = !value.isNullOrBlank() && fold(value).contains(folded)
    fun matchesPhone(value: String?) = digits.length >= 4 && phoneDigits(value.orEmpty()).contains(digits)

    companion object {
        const val MAXIMUM_LIMIT = 50
        fun parse(input: JsonElement): ContactSearchInput {
            val fields = input as? JsonObject ?: error("invalid_arguments")
            require(fields.keys == setOf("query", "limit")) { "invalid_arguments" }
            val query = (fields["query"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
                ?: error("invalid_query")
            require(query.length in 1..100 && !query.contains('\u0000')) { "invalid_query" }
            val limit = (fields["limit"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
                ?: error("invalid_limit")
            require(limit in 1..MAXIMUM_LIMIT) { "invalid_limit" }
            return ContactSearchInput(query, limit)
        }
        private fun fold(value: String) = Normalizer.normalize(value, Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "").lowercase(Locale.ROOT)
        private fun phoneDigits(value: String) = buildString {
            value.forEach { character -> Character.digit(character, 10).takeIf { it >= 0 }?.let(::append) }
        }
    }
}

/** Accumulates one provider contact; searches every permitted row but retains bounded fields. */
internal class ContactCandidate(private val input: ContactSearchInput, id: String, displayName: String?) {
    var matches = input.matchesText(displayName)
        private set
    var truncated = false
        private set
    private val id = bounded(id, 512)
    private val name = bounded(displayName, 200)
    private var givenName: String? = null
    private var familyName: String? = null
    private var nickname: String? = null
    private var organization: String? = null
    private var department: String? = null
    private var jobTitle: String? = null
    private var birthday: String? = null
    private val phones = linkedMapOf<String, JsonObject>()
    private val emails = linkedMapOf<String, JsonObject>()
    private val postalAddresses = linkedMapOf<String, JsonObject>()
    private val urls = linkedMapOf<String, JsonObject>()
    private val instantMessages = linkedMapOf<String, JsonObject>()
    private val dates = linkedMapOf<String, JsonObject>()
    private val relations = linkedMapOf<String, JsonObject>()

    fun addName(value: String?, given: String? = null, family: String? = null) {
        matches = matches || input.matchesText(value) || input.matchesText(given) || input.matchesText(family)
        if (givenName == null) givenName = bounded(given, 100)
        if (familyName == null) familyName = bounded(family, 100)
    }
    fun addNickname(value: String?) {
        matches = matches || input.matchesText(value)
        if (nickname == null) nickname = bounded(value, 100)
    }
    fun addOrganization(value: String?, title: String?, departmentName: String? = null) {
        matches = matches || input.matchesText(value) || input.matchesText(title) || input.matchesText(departmentName)
        if (organization == null) organization = bounded(value, 150)
        if (jobTitle == null) jobTitle = bounded(title, 150)
        if (department == null) department = bounded(departmentName, 150)
    }
    fun addPhone(number: String?, label: String?) {
        matches = matches || input.matchesPhone(number)
        addLabeled(phones, "number", number, label, 64, LABELED_LIMIT)
    }
    fun addEmail(address: String?, label: String?) {
        matches = matches || input.matchesText(address)
        addLabeled(emails, "address", address, label, 254, LABELED_LIMIT)
    }
    fun addPostalAddress(label: String?, street: String?, city: String?, state: String?, postalCode: String?, country: String?) {
        val key = listOf(street, city, state, postalCode, country).joinToString("|") { it.orEmpty() }
        if (key.replace("|", "").isBlank() || key in postalAddresses) return
        if (postalAddresses.size >= SMALL_LIMIT) { truncated = true; return }
        postalAddresses[key] = buildJsonObject {
            put("label", optional(bounded(label, 50))); put("street", optional(bounded(street, 300))); put("city", optional(bounded(city, 150)))
            put("state", optional(bounded(state, 150))); put("postal_code", optional(bounded(postalCode, 50))); put("country", optional(bounded(country, 150)))
        }
    }
    fun addUrl(url: String?, label: String?) = addLabeled(urls, "url", url, label, 2000, SMALL_LIMIT)
    fun addInstantMessage(service: String?, username: String?) {
        if (username.isNullOrBlank()) return
        val safe = bounded(username, 200) ?: return
        val key = "${service.orEmpty()}:$safe"
        if (key in instantMessages) return
        if (instantMessages.size >= SMALL_LIMIT) { truncated = true; return }
        instantMessages[key] = buildJsonObject { put("service", optional(bounded(service, 50))); put("username", safe) }
    }
    fun addDate(label: String?, value: String?) {
        val date = normalizedBirthday(value) ?: return
        val key = "${label.orEmpty()}:$date"
        if (key in dates) return
        if (dates.size >= SMALL_LIMIT) { truncated = true; return }
        dates[key] = buildJsonObject { put("label", optional(bounded(label, 50))); put("date", date) }
    }
    fun addRelation(name: String?, label: String?) = addLabeled(relations, "name", name, label, 200, RELATION_LIMIT)
    fun addBirthday(value: String?) {
        if (birthday == null) birthday = normalizedBirthday(value)
    }
    fun toJson() = buildJsonObject {
        put("id", id.orEmpty()); put("name", name ?: nickname.orEmpty())
        put("given_name", optional(givenName)); put("family_name", optional(familyName))
        put("nickname", optional(nickname)); put("organization", optional(organization)); put("department", optional(department)); put("job_title", optional(jobTitle))
        put("phones", JsonArray(phones.values.toList())); put("emails", JsonArray(emails.values.toList()))
        put("postal_addresses", JsonArray(postalAddresses.values.toList())); put("urls", JsonArray(urls.values.toList()))
        // The Contacts Provider has one instant-message kind; Android has no separate social-profile rows.
        put("social_profiles", JsonArray(emptyList())); put("instant_messages", JsonArray(instantMessages.values.toList()))
        put("dates", JsonArray(dates.values.toList())); put("relations", JsonArray(relations.values.toList()))
        put("birthday", optional(birthday))
    }
    private fun addLabeled(target: MutableMap<String, JsonObject>, key: String, value: String?, label: String?, maximum: Int, limit: Int) {
        if (value.isNullOrBlank()) return
        val safe = bounded(value, maximum) ?: return
        if (safe in target) return
        if (target.size >= limit) { truncated = true; return }
        target[safe] = buildJsonObject { put(key, safe); put("label", optional(bounded(label, 50))) }
    }
    private fun bounded(value: String?, maximum: Int): String? {
        if (value.isNullOrBlank()) return null
        val clean = value.replace("\u0000", "")
        var result = clean.take(maximum)
        if (result.lastOrNull()?.isHighSurrogate() == true) result = result.dropLast(1)
        if (result != value) truncated = true
        return result.takeIf { it.isNotBlank() }
    }
    private fun optional(value: String?): JsonElement = value?.let(::JsonPrimitive) ?: JsonNull

    companion object {
        const val LABELED_LIMIT = 10
        const val SMALL_LIMIT = 5
        const val RELATION_LIMIT = 10
    }
}

internal fun normalizedBirthday(value: String?): String? = runCatching {
    when {
        value == null -> null
        value.matches(Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")) -> LocalDate.parse(value).toString()
        value.matches(Regex("--[0-9]{2}-[0-9]{2}")) -> MonthDay.parse(value).toString()
        else -> null
    }
}.getOrNull()

internal class ContactSearchResults(private val input: ContactSearchInput) {
    private val contacts = mutableListOf<JsonObject>()
    private var more = false
    private var fieldsTruncated = false

    /** False means the requested results and one additional matching contact are known. */
    fun accept(contact: ContactCandidate): Boolean {
        if (!contact.matches) return true
        if (contacts.size == input.limit) { more = true; return false }
        contacts += contact.toJson()
        fieldsTruncated = fieldsTruncated || contact.truncated
        return true
    }
    fun envelope(observedAt: Instant = Instant.now()) = DeviceOutputBudget.bound(buildJsonObject {
        put("source", "android.contacts_provider"); put("observed_at", DeviceDataInput.zoneTimestamp(observedAt, java.time.ZoneId.systemDefault()))
        put("contacts", JsonArray(contacts)); put("returned_count", contacts.size)
        put("truncated", more || fieldsTruncated); put("text_fields_truncated", fieldsTruncated)
        put("notes_included", false)
    })
}
