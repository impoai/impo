package ai.impo.nativebridge

import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.serialization.json.*

/** Health metrics from the native device tool contract, version 4: raw records, delivered as CSV files. */
object HealthMetrics {
    val names: List<String> = listOf(
        "steps", "active_energy", "basal_energy", "distance", "flights_climbed", "exercise_minutes", "stand_minutes", "water", "dietary_energy",
        "heart_rate", "resting_heart_rate", "walking_heart_rate_average", "heart_rate_variability", "respiratory_rate", "oxygen_saturation",
        "body_temperature", "wrist_temperature", "walking_speed", "environmental_audio_exposure", "headphone_audio_exposure",
        "blood_pressure", "blood_glucose", "body_mass", "body_fat_percentage", "vo2_max", "cardio_recovery",
        "sleep", "workouts", "mindful_sessions", "heart_rate_events",
    )
    val units: Map<String, String> = mapOf(
        "steps" to "count", "active_energy" to "kcal", "basal_energy" to "kcal/day", "distance" to "m", "flights_climbed" to "count",
        "exercise_minutes" to "min", "stand_minutes" to "min", "water" to "mL", "dietary_energy" to "kcal",
        "heart_rate" to "beats/min", "resting_heart_rate" to "beats/min", "walking_heart_rate_average" to "beats/min",
        "heart_rate_variability" to "ms", "respiratory_rate" to "breaths/min", "oxygen_saturation" to "%",
        "body_temperature" to "°C", "wrist_temperature" to "°C", "walking_speed" to "m/s",
        "environmental_audio_exposure" to "dBASPL", "headphone_audio_exposure" to "dBASPL",
        "blood_pressure" to "mmHg", "blood_glucose" to "mg/dL", "body_mass" to "kg", "body_fat_percentage" to "%",
        "vo2_max" to "mL/kg/min", "cardio_recovery" to "beats/min",
    )
    /** Health Connect has no record type for these; they answer `unavailable` with empty data. */
    val androidUnavailable: Set<String> = setOf("stand_minutes", "walking_heart_rate_average", "wrist_temperature",
        "environmental_audio_exposure", "headphone_audio_exposure", "cardio_recovery", "mindful_sessions", "heart_rate_events")
}

data class DeviceDataInput(val start: Instant, val end: Instant, val timeZone: String,
                           val limit: Int = 50, val metrics: List<String> = emptyList()) {
    val zone: ZoneId get() = ZoneId.of(timeZone)
    fun overlaps(sampleStart: Instant, sampleEnd: Instant): Boolean = when {
        sampleEnd < sampleStart -> false
        sampleEnd == sampleStart -> sampleStart >= start && sampleStart < end
        else -> sampleStart < end && sampleEnd > start
    }
    /** ISO8601 with milliseconds in the request zone's offset, so wall-clock reads need no conversion. */
    fun timestamp(instant: Instant): String = zoneTimestamp(instant, zone)
    val range: JsonObject get() = buildJsonObject { put("start", timestamp(start)); put("end", timestamp(end)); put("interval", "[start,end)") }

    companion object {
        private val timestampFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSXXX")
        fun zoneTimestamp(instant: Instant, zone: ZoneId): String = timestampFormatter.format(OffsetDateTime.ofInstant(instant, zone))

        fun parse(input: JsonElement, health: Boolean): DeviceDataInput {
            val fields = input as? JsonObject ?: error("invalid_arguments")
            val allowed = setOf("start", "end", "time_zone") + if (health) setOf("metrics") else setOf("limit")
            require(fields.keys.all { it in allowed }) { "invalid_arguments" }
            fun string(key: String): String? = (fields[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
            fun date(key: String): Instant {
                val raw = string(key) ?: error("invalid_date_range")
                require(raw.length <= 40 && raw.matches(Regex("^[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(?:\\.[0-9]{1,9})?(?:Z|[+-][0-9]{2}:[0-9]{2})$"))) { "invalid_date_range" }
                return runCatching { OffsetDateTime.parse(raw).toInstant() }.getOrElse { error("invalid_date_range") }
            }
            val start = date("start"); val end = date("end")
            require(start < end && Duration.between(start, end) <= Duration.ofDays(31)) { "invalid_date_range" }
            val zone = string("time_zone") ?: error("invalid_timezone")
            require(zone.length <= 100 && (zone in ZoneId.getAvailableZoneIds() || zone in setOf("UTC", "GMT"))) { "invalid_timezone" }
            if (health) {
                val values = fields["metrics"] as? JsonArray ?: error("invalid_metrics")
                val metrics = values.map { (it as? JsonPrimitive)?.takeIf { value -> value.isString }?.content ?: error("invalid_metrics") }
                require(metrics.size in 1..10 && metrics.distinct().size == metrics.size && metrics.all { it in HealthMetrics.names }) { "invalid_metrics" }
                return DeviceDataInput(start, end, zone, metrics = metrics)
            }
            val limit = if (fields.containsKey("limit")) (fields["limit"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
                        ?: error("invalid_limit") else 50
            require(limit in 1..100) { "invalid_limit" }
            return DeviceDataInput(start, end, zone, limit)
        }
    }
}

/** Keep tool envelopes below the 256 KiB device budget, even with multibyte native text. */
object DeviceOutputBudget {
    private const val SHORT_NOTES = 300
    private const val SHORT_ATTENDEES = 10

    fun bound(output: JsonObject, maximumBytes: Int = 256 * 1024): JsonObject {
        fun fits(value: JsonObject) = value.toString().toByteArray(Charsets.UTF_8).size <= maximumBytes
        if (fits(output)) return output
        var result = JsonObject(output + ("truncated" to JsonPrimitive(true)))

        // Calendar: shorten notes, then attendees, then drop events from the end.
        (result["events"] as? JsonArray)?.let { events ->
            result = JsonObject(result + mapOf("events" to JsonArray(events.map { shortenText(it.jsonObject, "notes") }), "text_fields_truncated" to JsonPrimitive(true)))
            if (fits(result)) return result
            result = JsonObject(result + ("events" to JsonArray((result["events"] as JsonArray).map { event ->
                val attendees = event.jsonObject["attendees"] as? JsonArray
                if (attendees == null || attendees.size <= SHORT_ATTENDEES) event
                else JsonObject(event.jsonObject + ("attendees" to JsonArray(attendees.take(SHORT_ATTENDEES))))
            })))
        }
        (result["reminders"] as? JsonArray)?.let { reminders ->
            result = JsonObject(result + ("reminders" to JsonArray(reminders.map { shortenText(it.jsonObject, "notes") })))
        }
        for (key in listOf("events", "reminders", "contacts")) {
            if (fits(result)) return result
            val items = (result[key] as? JsonArray)?.toList() ?: continue
            val kept = largestPrefix(items) { prefix -> fits(JsonObject(result + mapOf(key to JsonArray(prefix), "returned_count" to JsonPrimitive(prefix.size)))) }
            result = JsonObject(result + mapOf(key to JsonArray(kept), "returned_count" to JsonPrimitive(kept.size)))
        }
        if (fits(result)) return result

        // Health results carry files and counts, never samples; nothing else can be trimmed.
        require(fits(result)) { "native_output_too_large" }
        return result
    }

    private fun shortenText(item: JsonObject, key: String): JsonObject {
        val text = (item[key] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return item
        if (text.length <= SHORT_NOTES) return item
        return JsonObject(item + (key to JsonPrimitive(text.take(SHORT_NOTES))))
    }

    /** The longest prefix that fits; empty when even the metadata alone is too large. */
    private fun largestPrefix(values: List<JsonElement>, fits: (List<JsonElement>) -> Boolean): List<JsonElement> {
        var lower = 0; var upper = values.size; var best = 0
        while (lower <= upper) {
            val middle = lower + (upper - lower) / 2
            if (fits(values.take(middle))) { best = middle; lower = middle + 1 } else upper = middle - 1
        }
        return values.take(best)
    }
}
